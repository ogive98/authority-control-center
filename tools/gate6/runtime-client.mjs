// Client runtime de référence (L17 / CC-ADR-027) : enrôlement, requêtes signées,
// vérification du bundle de démarrage, cache local atomique et évaluation hors ligne.
// Bibliothèque volontairement sans dépendance ni stockage de clé privée : elle sert
// de modèle exécutable pour les éditions AUTHORITY et de base aux preuves Gate 6.
import { createHash, createPublicKey, generateKeyPairSync, sign, verify } from 'node:crypto';
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { writeJsonAtomic } from '../runtime-client/atomic-store.mjs';

export const BOOTSTRAP_PATH = '/control/v1/installations/current/bootstrap';
export const KEYS_HISTORY_PATH = '/control/v1/keys/history';
export const CACHE_VERSION = 1;
export const PURGE_CODES = new Set([
  'CC.INSTALLATION_REVOKED',
  'CC.INSTALLATION_UNKNOWN',
  'CC.INSTANCE_INACTIVE',
  'CC.CUSTOMER_INACTIVE',
]);

const LICENSE_STATES = new Set(['ACTIVE', 'GRACE', 'EXPIRED', 'REVOKED', 'NONE']);
const ENTITLEMENT_STATES = new Set(['ACTIVE', 'SCHEDULED', 'EXPIRED', 'REVOKED', 'NONE']);
const DAY_NANOS = 86_400n * 1_000_000_000n;

export function canonicalJson(value) {
  if (Array.isArray(value)) {
    return `[${value.map(canonicalJson).join(',')}]`;
  }
  if (value && typeof value === 'object') {
    return `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonicalJson(value[key])}`).join(',')}}`;
  }
  return JSON.stringify(value);
}

export function sha256Hex(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

export function payloadHash(document) {
  return sha256Hex(canonicalJson(document.payload));
}

export function generateInstallationKeys() {
  return generateKeyPairSync('ed25519');
}

export function publicKeyBase64(keys) {
  return keys.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
}

/** Empreinte SHA-256 hex (minuscules) de la clé publique SPKI encodée. */
export function fingerprint(spkiBase64) {
  return createHash('sha256').update(Buffer.from(spkiBase64, 'base64')).digest('hex');
}

function publicKeyFromSpki(spkiBase64) {
  return createPublicKey({ key: Buffer.from(spkiBase64, 'base64'), format: 'der', type: 'spki' });
}

export function verifyEnvelope(envelope, publicKeyBase64) {
  try {
    if (!envelope || envelope.v !== 1 || envelope.alg !== 'ed25519'
      || typeof envelope.signature !== 'string' || !envelope.payload || typeof envelope.payload !== 'object') {
      return false;
    }
    return verify(
      null,
      Buffer.from(canonicalJson(envelope.payload), 'utf8'),
      publicKeyFromSpki(publicKeyBase64),
      Buffer.from(envelope.signature, 'base64url'),
    );
  } catch {
    return false;
  }
}

/** Instant ISO-8601 en nanosecondes epoch (BigInt), pour comparaison sans perte. */
export function instantNanos(value) {
  if (typeof value !== 'string') {
    return null;
  }
  const match = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:\d{2})$/.exec(value);
  if (!match) {
    return null;
  }
  const millis = Date.parse(`${match[1]}${match[3]}`);
  if (Number.isNaN(millis)) {
    return null;
  }
  const fraction = BigInt((match[2] ?? '').padEnd(9, '0'));
  return BigInt(millis) * 1_000_000n + fraction;
}

export function nowNanos(clock = Date.now) {
  return BigInt(clock()) * 1_000_000n;
}

export function needsRefresh(payload, now) {
  const refreshAfter = instantNanos(payload?.refreshAfter);
  return refreshAfter === null || now >= refreshAfter;
}

function normalizeTrustedKeys(entries) {
  if (!Array.isArray(entries)) {
    return null;
  }
  return entries
    .filter((entry) => entry && typeof entry.keyId === 'string' && typeof entry.publicKey === 'string')
    .map((entry) => ({ keyId: entry.keyId, publicKey: entry.publicKey, status: entry.status ?? null }));
}

async function loadTrustedKeys(fetchImpl, baseUrl) {
  const response = await fetchImpl(`${baseUrl}${KEYS_HISTORY_PATH}`, { headers: { Accept: 'application/json' } });
  if (!response.ok) {
    return null;
  }
  return normalizeTrustedKeys(await response.json().catch(() => null));
}

function fail(reason, detail = '') {
  return { ok: false, usable: false, reason, detail };
}

/**
 * Vérification cliente obligatoire (étapes 1 à 5 de CC-ADR-026 §D-L16-03).
 * `trustedKeys` provient de /keys/history ; `expected` lie l'installation locale.
 */
export function verifyBootstrap(body, { trustedKeys, expected, now, lastIssuedAt = null }) {
  const anchors = new Map((trustedKeys ?? []).map((entry) => [entry.keyId, entry]));
  const bundle = body?.bundle;
  if (!bundle || typeof bundle !== 'object') {
    return fail('BUNDLE_MISSING');
  }
  if (bundle.v !== 1 || bundle.alg !== 'ed25519' || typeof bundle.signature !== 'string') {
    return fail('BUNDLE_FORMAT_INVALID');
  }
  const payload = bundle.payload;
  if (!payload || typeof payload !== 'object') {
    return fail('BUNDLE_FORMAT_INVALID', 'payload missing');
  }
  const anchor = typeof bundle.keyId === 'string' ? anchors.get(bundle.keyId) : undefined;
  if (!anchor) {
    return fail('BUNDLE_KEY_UNKNOWN', String(bundle.keyId));
  }
  if (body.signing?.algorithm !== 'ed25519' || body.signing?.keyId !== bundle.keyId
    || body.signing?.publicKey !== anchor.publicKey) {
    return fail('BUNDLE_SIGNING_KEY_MISMATCH', `${body.signing?.keyId}/${bundle.keyId}`);
  }
  if (!verifyEnvelope(bundle, anchor.publicKey)) {
    return fail('BUNDLE_SIGNATURE_INVALID');
  }
  if (payload.bundleVersion !== 1 || payload.issuer !== 'authority-control-center') {
    return fail('BUNDLE_FORMAT_INVALID', `${payload.bundleVersion}/${payload.issuer}`);
  }
  const bindingError = checkBinding(payload, expected)
    ?? checkResponseConsistency(body, payload);
  if (bindingError) {
    return fail('BUNDLE_BINDING_MISMATCH', bindingError);
  }
  const issuedAt = instantNanos(payload.issuedAt);
  const offlineCacheUntil = instantNanos(payload.offlineCacheUntil);
  const refreshAfter = instantNanos(payload.refreshAfter);
  if (issuedAt === null || offlineCacheUntil === null || refreshAfter === null) {
    return fail('BUNDLE_TIMESTAMP_INVALID');
  }
  if (now > offlineCacheUntil) {
    return fail('BUNDLE_STALE', `now=${now} offlineCacheUntil=${offlineCacheUntil}`);
  }
  if (lastIssuedAt !== null && issuedAt <= lastIssuedAt) {
    return fail('BUNDLE_REPLAYED', `issuedAt=${payload.issuedAt}`);
  }
  const license = checkDocument(body.license, 'licenseDocumentHash', payload, anchors, 'LICENSE', {
    states: LICENSE_STATES,
    documentStates: new Set(['ACTIVE', 'GRACE', 'EXPIRED']),
    stateField: 'licenseState',
    checkPayload: (docPayload, bodyPayload) => {
      if (docPayload.customerId !== bodyPayload.customerId) {
        return 'license customerId';
      }
      if (docPayload.edition !== bodyPayload.edition) {
        return 'license edition';
      }
      return null;
    },
  });
  if (!license.ok) {
    return license;
  }
  const entitlement = checkDocument(body.entitlement, 'entitlementDocumentHash', payload, anchors, 'ENTITLEMENT', {
    states: ENTITLEMENT_STATES,
    documentStates: new Set(['ACTIVE']),
    stateField: 'entitlementState',
    checkPayload: (docPayload, bodyPayload, section) => {
      if (docPayload.assignmentId !== section.assignmentId) {
        return 'entitlement assignmentId';
      }
      if (docPayload.customerId !== bodyPayload.customerId) {
        return 'entitlement customerId';
      }
      if (docPayload.instanceId !== bodyPayload.instanceId) {
        return 'entitlement instanceId';
      }
      return null;
    },
  });
  if (!entitlement.ok) {
    return entitlement;
  }
  return {
    ok: true,
    bundle,
    payload,
    license: { state: body.license.state, payload: license.payload },
    entitlement: { state: body.entitlement.state, assignmentId: body.entitlement.assignmentId ?? null, payload: entitlement.payload },
  };
}

function checkBinding(payload, expected) {
  if (!expected) {
    return 'expected binding missing';
  }
  if (payload.installationId !== expected.installationId) {
    return 'installationId';
  }
  if (payload.instanceId !== expected.instanceId) {
    return 'instanceId';
  }
  if (payload.customerId !== expected.customerId) {
    return 'customerId';
  }
  if (payload.edition !== expected.edition) {
    return 'edition';
  }
  if (payload.environment !== expected.environment) {
    return 'environment';
  }
  return null;
}

function checkResponseConsistency(body, payload) {
  if (body.installation?.id !== payload.installationId) {
    return 'response installation.id';
  }
  if (body.instance?.id !== payload.instanceId) {
    return 'response instance.id';
  }
  if (body.instance?.customerId !== payload.customerId) {
    return 'response instance.customerId';
  }
  if (body.instance?.edition !== payload.edition) {
    return 'response instance.edition';
  }
  if (body.instance?.environment !== payload.environment) {
    return 'response instance.environment';
  }
  if (body.customer?.id !== payload.customerId) {
    return 'response customer.id';
  }
  return null;
}

function checkDocument(section, hashKey, bundlePayload, anchors, label, policy) {
  const state = section?.state;
  if (!policy.states.has(state) || bundlePayload[policy.stateField] !== state) {
    return fail('BUNDLE_DOCUMENT_INCONSISTENT', `${label} state ${state}/${bundlePayload[policy.stateField]}`);
  }
  const document = section.document ?? null;
  const hasHash = Object.hasOwn(bundlePayload, hashKey);
  const expectsDocument = policy.documentStates.has(state);
  if (expectsDocument && (!document || !hasHash)) {
    return fail('BUNDLE_DOCUMENT_INCONSISTENT', `${label} document missing for ${state}`);
  }
  if (!expectsDocument && (document !== null || hasHash)) {
    return fail('BUNDLE_DOCUMENT_INCONSISTENT', `${label} document present for ${state}`);
  }
  if (document === null) {
    return { ok: true, payload: null };
  }
  if (document.v !== 1 || document.alg !== 'ed25519' || typeof document.signature !== 'string'
    || !document.payload || typeof document.payload !== 'object') {
    return fail(`${label}_FORMAT_INVALID`);
  }
  const anchor = typeof document.keyId === 'string' ? anchors.get(document.keyId) : undefined;
  if (!anchor) {
    return fail(`${label}_KEY_UNKNOWN`, String(document.keyId));
  }
  if (!verifyEnvelope(document, anchor.publicKey)) {
    return fail(`${label}_SIGNATURE_INVALID`);
  }
  if (payloadHash(document) !== bundlePayload[hashKey]) {
    return fail(`${label}_HASH_MISMATCH`);
  }
  const bindingError = policy.checkPayload(document.payload, bundlePayload, section);
  if (bindingError) {
    return fail(`${label}_BINDING_MISMATCH`, bindingError);
  }
  return { ok: true, payload: document.payload };
}

function evaluateOfflineRights(bundlePayload, body, now) {
  const license = body.license ?? {};
  if (license.state === 'REVOKED') {
    return fail('LICENSE_REVOKED');
  }
  if (!license.document || !license.document.payload) {
    return fail('LICENSE_REQUIRED');
  }
  const licensePayload = license.document.payload;
  const expiresAt = instantNanos(licensePayload.expiresAt);
  if (expiresAt === null) {
    return fail('LICENSE_DOCUMENT_INVALID');
  }
  const graceDays = Number.isInteger(licensePayload.graceDays) && licensePayload.graceDays >= 0
    ? licensePayload.graceDays
    : 0;
  const graceEnd = expiresAt + BigInt(graceDays) * DAY_NANOS;
  let licenseState;
  if (now <= expiresAt) {
    licenseState = 'ACTIVE';
  } else if (now <= graceEnd) {
    licenseState = 'GRACE';
  } else {
    return fail('LICENSE_EXPIRED');
  }
  const entitlement = body.entitlement ?? {};
  if (entitlement.state !== 'ACTIVE' || !entitlement.document || !entitlement.document.payload) {
    return fail('ENTITLEMENT_INACTIVE', String(entitlement.state));
  }
  const entitlementPayload = entitlement.document.payload;
  const effectiveFrom = instantNanos(entitlementPayload.effectiveFrom);
  const entitlementExpiresAt = instantNanos(entitlementPayload.expiresAt);
  if (effectiveFrom === null || entitlementExpiresAt === null) {
    return fail('ENTITLEMENT_DOCUMENT_INVALID');
  }
  if (now < effectiveFrom) {
    return fail('ENTITLEMENT_NOT_EFFECTIVE');
  }
  if (now > entitlementExpiresAt) {
    return fail('ENTITLEMENT_EXPIRED');
  }
  return {
    ok: true,
    usable: true,
    licenseState,
    license: licensePayload,
    entitlement: entitlementPayload,
    modules: Array.isArray(entitlementPayload.modules) ? entitlementPayload.modules : [],
    limits: entitlementPayload.limits && typeof entitlementPayload.limits === 'object' ? entitlementPayload.limits : {},
    issuedAt: bundlePayload.issuedAt,
    refreshAfter: bundlePayload.refreshAfter,
    offlineCacheUntil: bundlePayload.offlineCacheUntil,
  };
}

/** Évaluation hors ligne du dernier cache accepté (échec fermé au-delà des fenêtres). */
export function evaluateCache(cache, { expected, now }) {
  if (!cache || cache.cacheVersion !== CACHE_VERSION || !cache.response || !Array.isArray(cache.trustedKeys)) {
    return fail('NO_CACHE');
  }
  const verified = verifyBootstrap(cache.response, {
    trustedKeys: cache.trustedKeys,
    expected,
    now,
    lastIssuedAt: null,
  });
  if (!verified.ok) {
    return verified.reason === 'BUNDLE_STALE'
      ? fail('CACHE_EXPIRED', verified.detail)
      : verified;
  }
  return evaluateOfflineRights(verified.payload, cache.response, now);
}

export function readCache(cachePath) {
  try {
    const parsed = JSON.parse(readFileSync(cachePath, 'utf8'));
    if (!parsed || parsed.cacheVersion !== CACHE_VERSION || !parsed.response
      || !Array.isArray(parsed.trustedKeys) || typeof parsed.lastIssuedAt !== 'string') {
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

export function writeCacheAtomic(cachePath, cache) {
  writeJsonAtomic(cachePath, cache);
}

export class RuntimeBootstrapClient {
  constructor({ baseUrl, installationId, keys, cachePath, expected, fetchImpl = fetch, clock = Date.now }) {
    this.baseUrl = baseUrl.replace(/\/$/, '');
    this.installationId = installationId;
    this.keys = keys;
    this.cachePath = cachePath;
    this.expected = expected;
    this.fetchImpl = fetchImpl;
    this.clock = clock;
  }

  now() {
    return BigInt(this.clock()) * 1_000_000n;
  }

  cacheExists() {
    return existsSync(this.cachePath);
  }

  readCache() {
    return readCache(this.cachePath);
  }

  purgeCache() {
    rmSync(this.cachePath, { force: true });
  }

  async fetchKeyHistory() {
    try {
      return await loadTrustedKeys(this.fetchImpl, this.baseUrl);
    } catch {
      return null;
    }
  }

  async signedRequest(method, path, rawBody = '') {
    const upper = method.toUpperCase();
    const timestamp = this.clock();
    const message = `${upper}\n${path}\n${timestamp}\n${sha256Hex(rawBody)}`;
    const signature = sign(null, Buffer.from(message, 'utf8'), this.keys.privateKey).toString('base64');
    const headers = {
      'X-Installation-Id': this.installationId,
      'X-Request-Timestamp': String(timestamp),
      'X-Request-Signature': signature,
    };
    if (upper !== 'GET') {
      headers['Content-Type'] = 'application/json';
    }
    const response = await this.fetchImpl(`${this.baseUrl}${path}`, {
      method: upper,
      headers,
      body: upper === 'GET' ? undefined : rawBody,
    });
    const text = await response.text();
    let body;
    try {
      body = JSON.parse(text);
    } catch {
      body = {};
    }
    return { status: response.status, body };
  }

  async signedGet(path) {
    return this.signedRequest('GET', path);
  }

  async signedPost(path, bodyObject) {
    return this.signedRequest('POST', path, JSON.stringify(bodyObject));
  }

  async refresh() {
    let response;
    try {
      response = await this.signedGet(BOOTSTRAP_PATH);
    } catch (error) {
      return { ok: false, reason: 'NETWORK_ERROR', detail: error.message, purged: false };
    }
    if (response.status === 403) {
      const reason = response.body?.code ?? 'FORBIDDEN';
      const purged = PURGE_CODES.has(reason);
      if (purged) {
        this.purgeCache();
      }
      return { ok: false, reason, status: 403, purged };
    }
    if (response.status !== 200) {
      return { ok: false, reason: `HTTP_${response.status}`, status: response.status, purged: false };
    }
    const trustedKeys = await this.fetchKeyHistory();
    if (!trustedKeys) {
      return { ok: false, reason: 'KEY_HISTORY_UNAVAILABLE', purged: false };
    }
    const existing = this.readCache();
    const lastIssuedAt = existing ? instantNanos(existing.lastIssuedAt) : null;
    const verified = verifyBootstrap(response.body, {
      trustedKeys,
      expected: this.expected,
      now: this.now(),
      lastIssuedAt,
    });
    if (!verified.ok) {
      return { ...verified, purged: false };
    }
    const cache = {
      cacheVersion: CACHE_VERSION,
      acceptedAt: new Date(this.clock()).toISOString(),
      expected: { ...this.expected },
      trustedKeys,
      lastIssuedAt: verified.payload.issuedAt,
      response: response.body,
    };
    writeCacheAtomic(this.cachePath, cache);
    return {
      ok: true,
      body: response.body,
      bundle: verified.bundle,
      payload: verified.payload,
      license: verified.license,
      entitlement: verified.entitlement,
      cachePath: this.cachePath,
    };
  }

  evaluateOffline(now = this.now()) {
    return evaluateCache(this.readCache(), { expected: this.expected, now });
  }
}
