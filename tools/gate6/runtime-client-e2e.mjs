// Test de bout en bout L17 / CC-ADR-027 : intégration cliente du démarrage runtime
// (client de référence, vérifications, cache atomique, hors ligne, rotation de clé
// opérateur, révocation et purge). Base jetable obligatoire (conteneur cc-gate6-pg).
// Usage : node tools/gate6/runtime-client-e2e.mjs
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  jarPath,
  openSession,
  provisionOperator,
  psql,
  recreateDatabase,
  signedAgentRequest,
  startBackend,
  totp,
} from './lib.mjs';
import {
  BOOTSTRAP_PATH,
  RuntimeBootstrapClient,
  fingerprint,
  generateInstallationKeys,
  instantNanos,
  needsRefresh,
  payloadHash,
  publicKeyBase64,
  readCache,
  verifyBootstrap,
  verifyEnvelope,
} from './runtime-client.mjs';

const database = process.env.CC_GATE6_CLIENT_DATABASE ?? 'authority_cc_gate6_client';
const email = 'runtime-admin@example.test';
const password = 'Runtime-Admin-Password-2026!';
const reason = 'Test client runtime L17';

const t = assertions();
const secrets = disposableSecrets();
const workDir = mkdtempSync(join(tmpdir(), 'cc-runtime-client-'));
const state = {
  base: '', totpSecret: '', customerId: '', instanceId: '', installationId: '', keys: null,
  publicKey: '', expected: null, cachePath: '', client: null, history: null,
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

let admin;
async function openAdmin(ipAddress) {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': ipAddress });
  return admin;
}

async function postAs(path, body, { idem } = {}) {
  const response = await admin.post(path, body, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: idem ?? randomUUID(),
  });
  if (![200, 201, 202].includes(response.status)) {
    throw new Error(`${path} → ${response.status} ${code(response.body)}`);
  }
  return response;
}

function verifyCandidate(candidate, overrides = {}) {
  return verifyBootstrap(candidate, {
    trustedKeys: state.history,
    expected: state.expected,
    now: state.client.now(),
    lastIssuedAt: null,
    ...overrides,
  });
}

function auditCount(action, targetId, filter = '') {
  return Number(psql(database,
    `select count(*) from cc_audit_event where action = '${action}' and target_id = '${targetId}'${filter}`));
}

function operationCount(operationType, idempotencyKey, targetId) {
  return Number(psql(database,
    `select count(*) from cc_operation where operation_type = '${operationType}' `
      + `and idempotency_key = '${idempotencyKey}' and target_id = '${targetId}' and risk_level = 'L2'`));
}

console.log(`E2E client runtime L17 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8110 });

await t.run('provisionnement (migrations V1–V17 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database, "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V17 appliquées (V17 index de diagnostic)',
    versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17', versions);
  const count = psql(database, 'select count(*) from flyway_schema_history where success');
  t.check('17 migrations réussies, y compris V17', count === '17', count);
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend client runtime' });
  state.base = server.baseUrl;
});

await t.run('enrôlement à usage unique lié à l’installation', async () => {
  await openAdmin('198.51.100.110');
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Runtime L17', reason });
  state.customerId = customer.body.id;
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance Runtime L17',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceId = instance.body.id;
  const token = await postAs(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  state.keys = generateInstallationKeys();
  state.publicKey = publicKeyBase64(state.keys);
  const enrolled = await enroll(state.base, token.body.token, state.keys);
  state.installationId = enrolled.body.installationId ?? '';
  state.expected = {
    installationId: state.installationId,
    instanceId: state.instanceId,
    customerId: state.customerId,
    edition: 'pro',
    environment: 'production',
  };
  state.cachePath = join(workDir, 'runtime-cache.json');
  state.client = new RuntimeBootstrapClient({
    baseUrl: state.base,
    installationId: state.installationId,
    keys: state.keys,
    cachePath: state.cachePath,
    expected: state.expected,
  });
  t.check('enrôlement retourne installationId, instanceId, client, édition et environnement',
    [200, 201].includes(enrolled.status) && /^[0-9a-f-]{36}$/.test(state.installationId)
      && enrolled.body.instanceId === state.instanceId
      && enrolled.body.client?.id === state.customerId && enrolled.body.client?.name === 'Client Runtime L17'
      && enrolled.body.edition === 'pro' && enrolled.body.environment === 'production',
    `${enrolled.status} ${code(enrolled.body)}`);
  const view = await admin.get(`/control/v1/operator/instances/${state.instanceId}`);
  const installation = view.body.installations?.find((entry) => entry.id === state.installationId);
  t.check('installation ACTIVE visible par l’opérateur avec fingerprint SHA-256 de la clé SPKI',
    view.status === 200 && installation?.status === 'ACTIVE'
      && installation?.keyFingerprint === fingerprint(state.publicKey)
      && installation?.machineFingerprint?.startsWith('gate6-fingerprint-'),
    JSON.stringify(installation));
  const replay = await enroll(state.base, token.body.token, generateInstallationKeys());
  t.check('rejeu du jeton d’enrôlement refusé (CC.ENROLLMENT_TOKEN_INVALID)',
    replay.status === 403 && replay.body.code === 'CC.ENROLLMENT_TOKEN_INVALID',
    `${replay.status} ${code(replay.body)}`);
  t.check('aucune clé privée dans la réponse d’enrôlement',
    !/privateKey|private_key/i.test(JSON.stringify(enrolled.body)), 'motif de clé privée détecté');
});

await t.run('premier bootstrap accepté par le client de référence et cache atomique', async () => {
  const first = await state.client.refresh();
  t.check('bundle accepté : clé via /keys/history, signature Ed25519, liaison et sortie NONE',
    first.ok && first.payload.bundleVersion === 1 && first.payload.issuer === 'authority-control-center'
      && first.payload.installationId === state.installationId
      && first.payload.instanceId === state.instanceId
      && first.payload.customerId === state.customerId
      && first.payload.edition === 'pro' && first.payload.environment === 'production'
      && first.license.state === 'NONE' && first.entitlement.state === 'NONE',
    JSON.stringify(first).slice(0, 240));
  const cache = readCache(state.cachePath);
  const leftovers = readdirSync(workDir).filter((name) => name.endsWith('.tmp'));
  const cacheText = readFileSync(state.cachePath, 'utf8');
  t.check('cache local atomique écrit sans clé privée ni secret',
    state.client.cacheExists() && leftovers.length === 0 && cache?.cacheVersion === 1
      && cache?.lastIssuedAt === first.payload.issuedAt
      && cache?.trustedKeys?.some((entry) => entry.keyId === first.bundle.keyId && entry.status === 'ACTIVE')
      && cache?.response?.bundle?.signature === first.bundle.signature
      && !/privateKey|private_key|\"secret\"|masterKey/i.test(cacheText),
    `cache=${Boolean(cache)} tmp=${leftovers.length}`);
  const issued = instantNanos(first.payload.issuedAt);
  t.check('fenêtres : rafraîchissement 15 min, cache hors ligne 24 h, renouvellement conseillé',
    instantNanos(first.payload.refreshAfter) - issued === 900n * 1_000_000_000n
      && instantNanos(first.payload.offlineCacheUntil) - issued === 86_400n * 1_000_000_000n
      && needsRefresh(first.payload, issued) === false
      && needsRefresh(first.payload, instantNanos(first.payload.refreshAfter) + 1_000_000n) === true,
    `${first.payload.issuedAt} / ${first.payload.refreshAfter} / ${first.payload.offlineCacheUntil}`);
  const offline = state.client.evaluateOffline();
  t.check('hors ligne sans droit : échec fermé (LICENSE_REQUIRED)',
    offline.usable === false && offline.reason === 'LICENSE_REQUIRED', JSON.stringify(offline));
});

let second;
let active;
await t.run('anti-rejeu et rejets de vérification cliente', async () => {
  const firstIssuedAt = readCache(state.cachePath)?.lastIssuedAt;
  second = await state.client.refresh();
  state.history = await state.client.fetchKeyHistory();
  t.check('second bootstrap accepté, issuedAt strictement croissant et cache mis à jour',
    second.ok && firstIssuedAt !== undefined && instantNanos(second.payload.issuedAt) > instantNanos(firstIssuedAt)
      && readCache(state.cachePath)?.lastIssuedAt === second.payload.issuedAt
      && state.client.readCache().response.bundle.signature === second.bundle.signature,
    `${firstIssuedAt} → ${second.payload.issuedAt}`);
  const body = second.body;

  const tamperedPayload = structuredClone(body);
  tamperedPayload.bundle.payload.edition = 'enterprise';
  const payloadResult = verifyCandidate(tamperedPayload);
  t.check('payload signé modifié → BUNDLE_SIGNATURE_INVALID',
    payloadResult.ok === false && payloadResult.reason === 'BUNDLE_SIGNATURE_INVALID', payloadResult.reason);

  const tamperedSignature = structuredClone(body);
  tamperedSignature.bundle.signature = 'A'.repeat(tamperedSignature.bundle.signature.length);
  const signatureResult = verifyCandidate(tamperedSignature);
  t.check('signature de bundle altérée → BUNDLE_SIGNATURE_INVALID',
    signatureResult.ok === false && signatureResult.reason === 'BUNDLE_SIGNATURE_INVALID', signatureResult.reason);

  const unknownKey = structuredClone(body);
  unknownKey.bundle.keyId = 'lic-0000000000000000';
  const unknownResult = verifyCandidate(unknownKey);
  t.check('keyId inconnu de l’historique → BUNDLE_KEY_UNKNOWN',
    unknownResult.ok === false && unknownResult.reason === 'BUNDLE_KEY_UNKNOWN', unknownResult.reason);

  const signingMismatch = structuredClone(body);
  signingMismatch.signing = { ...signingMismatch.signing, publicKey: publicKeyBase64(generateInstallationKeys()) };
  const signingResult = verifyCandidate(signingMismatch);
  t.check('clé signing non conforme à l’ancre de confiance → BUNDLE_SIGNING_KEY_MISMATCH',
    signingResult.ok === false && signingResult.reason === 'BUNDLE_SIGNING_KEY_MISMATCH', signingResult.reason);

  const editionMismatch = verifyCandidate(body, { expected: { ...state.expected, edition: 'standard' } });
  t.check('édition attendue divergente → BUNDLE_BINDING_MISMATCH',
    editionMismatch.ok === false && editionMismatch.reason === 'BUNDLE_BINDING_MISMATCH', editionMismatch.reason);

  const installationMismatch = verifyCandidate(body, { expected: { ...state.expected, installationId: randomUUID() } });
  t.check('installation attendue divergente → BUNDLE_BINDING_MISMATCH',
    installationMismatch.ok === false && installationMismatch.reason === 'BUNDLE_BINDING_MISMATCH', installationMismatch.reason);

  const stale = verifyCandidate(body, { now: instantNanos(second.payload.offlineCacheUntil) + 1_000_000n });
  t.check('bundle au-delà de offlineCacheUntil → BUNDLE_STALE',
    stale.ok === false && stale.reason === 'BUNDLE_STALE', stale.reason);

  const replayed = verifyCandidate(body, { lastIssuedAt: instantNanos(second.payload.issuedAt) });
  t.check('issuedAt déjà accepté → BUNDLE_REPLAYED',
    replayed.ok === false && replayed.reason === 'BUNDLE_REPLAYED', replayed.reason);
});

await t.run('licence et entitlement actifs : documents, hashs et évaluation hors ligne', async () => {
  const longExpiry = new Date(Date.now() + 30 * 86_400_000).toISOString();
  const license = await postAs('/control/v1/operator/licenses', {
    instanceId: state.instanceId,
    plan: 'pro',
    expiresAt: longExpiry,
    graceDays: 0,
    reason,
  });
  const entitlement = await postAs('/control/v1/operator/entitlements', {
    instanceId: state.instanceId,
    modules: ['core', 'portal'],
    limits: { users: 100 },
    expiresAt: longExpiry,
    reason,
  });
  active = await state.client.refresh();
  const licenseDoc = active.body?.license?.document;
  const entitlementDoc = active.body?.entitlement?.document;
  const licenseAnchor = state.history.find((entry) => entry.keyId === licenseDoc?.keyId);
  const entitlementAnchor = state.history.find((entry) => entry.keyId === entitlementDoc?.keyId);
  t.check('documents signés valides et hashs canoniques liés au bundle',
    active.ok && license.body?.id && entitlement.body?.id
      && active.license.state === 'ACTIVE' && active.entitlement.state === 'ACTIVE'
      && active.license.payload.licenseId === license.body.id
      && active.license.payload.plan === 'pro'
      && active.entitlement.payload.assignmentId === entitlement.body.id
      && verifyEnvelope(licenseDoc, licenseAnchor?.publicKey)
      && verifyEnvelope(entitlementDoc, entitlementAnchor?.publicKey)
      && active.payload.licenseDocumentHash === payloadHash(licenseDoc)
      && active.payload.entitlementDocumentHash === payloadHash(entitlementDoc),
    JSON.stringify({ state: active.license?.state, reason: active.reason }));
  const offline = state.client.evaluateOffline();
  t.check('évaluation hors ligne utilisable : ACTIVE, modules [core, portal], limite users 100',
    offline.usable === true && offline.licenseState === 'ACTIVE'
      && JSON.stringify(offline.modules) === JSON.stringify(['core', 'portal'])
      && offline.limits.users === 100,
    JSON.stringify(offline).slice(0, 200));

  const swapped = structuredClone(active.body);
  swapped.license.document = structuredClone(swapped.entitlement.document);
  const swappedResult = verifyCandidate(swapped);
  t.check('document de licence remplacé par un autre document signé → LICENSE_HASH_MISMATCH',
    swappedResult.ok === false && swappedResult.reason === 'LICENSE_HASH_MISMATCH', swappedResult.reason);

  const tamperedLicense = structuredClone(active.body);
  tamperedLicense.license.document.payload.plan = 'enterprise';
  const tamperedLicenseResult = verifyCandidate(tamperedLicense);
  t.check('document de licence falsifié → LICENSE_SIGNATURE_INVALID',
    tamperedLicenseResult.ok === false && tamperedLicenseResult.reason === 'LICENSE_SIGNATURE_INVALID',
    tamperedLicenseResult.reason);

  const tamperedEntitlement = structuredClone(active.body);
  tamperedEntitlement.entitlement.document.payload.modules = ['core', 'portal', 'admin'];
  const tamperedEntitlementResult = verifyCandidate(tamperedEntitlement);
  t.check('document d’entitlement falsifié → ENTITLEMENT_SIGNATURE_INVALID',
    tamperedEntitlementResult.ok === false && tamperedEntitlementResult.reason === 'ENTITLEMENT_SIGNATURE_INVALID',
    tamperedEntitlementResult.reason);

  const unknownLicenseKey = structuredClone(active.body);
  unknownLicenseKey.license.document.keyId = 'lic-ffffffffffffffff';
  const unknownLicenseResult = verifyCandidate(unknownLicenseKey);
  t.check('document de licence avec clé inconnue → LICENSE_KEY_UNKNOWN',
    unknownLicenseResult.ok === false && unknownLicenseResult.reason === 'LICENSE_KEY_UNKNOWN',
    unknownLicenseResult.reason);
});

await t.run('réseau indisponible : cache conservé et mode hors ligne maintenu', async () => {
  const offlineClient = new RuntimeBootstrapClient({
    baseUrl: state.base,
    installationId: state.installationId,
    keys: state.keys,
    cachePath: state.cachePath,
    expected: state.expected,
    fetchImpl: async () => {
      throw new Error('offline simulation');
    },
  });
  const failed = await offlineClient.refresh();
  const offline = offlineClient.evaluateOffline();
  t.check('NETWORK_ERROR sans purge, cache hors ligne toujours utilisable',
    failed.ok === false && failed.reason === 'NETWORK_ERROR' && failed.purged === false
      && offlineClient.cacheExists() && offline.usable === true && offline.licenseState === 'ACTIVE',
    JSON.stringify({ failed, offline }).slice(0, 200));
});

await t.run('échec fermé hors ligne : cache, licence, grâce et entitlement', async () => {
  const cacheExpired = state.client.evaluateOffline(instantNanos(active.payload.offlineCacheUntil) + 1_000_000n);
  t.check('cache au-delà de offlineCacheUntil → CACHE_EXPIRED (échec fermé)',
    cacheExpired.usable === false && cacheExpired.reason === 'CACHE_EXPIRED', JSON.stringify(cacheExpired));

  const shortExpiry = () => new Date(Date.now() + 30_000).toISOString();
  await postAs('/control/v1/operator/licenses', {
    instanceId: state.instanceId,
    plan: 'pro',
    expiresAt: shortExpiry(),
    graceDays: 0,
    reason,
  });
  const shortLicense = await state.client.refresh();
  const afterLicenseExpiry = state.client.evaluateOffline(state.client.now() + 31_000n * 1_000_000n);
  t.check('licence expirée sans grâce : échec fermé hors ligne (LICENSE_EXPIRED)',
    shortLicense.ok === true && afterLicenseExpiry.usable === false && afterLicenseExpiry.reason === 'LICENSE_EXPIRED',
    JSON.stringify(afterLicenseExpiry));

  await postAs('/control/v1/operator/licenses', {
    instanceId: state.instanceId,
    plan: 'pro',
    expiresAt: shortExpiry(),
    graceDays: 1,
    reason,
  });
  const graceLicense = await state.client.refresh();
  const inGrace = state.client.evaluateOffline(state.client.now() + 31_000n * 1_000_000n);
  t.check('licence dans la période de grâce : état GRACE, accès maintenu',
    graceLicense.ok === true && inGrace.usable === true && inGrace.licenseState === 'GRACE',
    JSON.stringify(inGrace).slice(0, 200));

  const longExpiry = new Date(Date.now() + 30 * 86_400_000).toISOString();
  await postAs('/control/v1/operator/licenses', {
    instanceId: state.instanceId,
    plan: 'pro',
    expiresAt: longExpiry,
    graceDays: 0,
    reason,
  });
  await postAs('/control/v1/operator/entitlements', {
    instanceId: state.instanceId,
    modules: ['core'],
    limits: { users: 5 },
    expiresAt: shortExpiry(),
    reason,
  });
  const shortEntitlement = await state.client.refresh();
  const afterEntitlementExpiry = state.client.evaluateOffline(state.client.now() + 31_000n * 1_000_000n);
  t.check('entitlement expiré : échec fermé hors ligne (ENTITLEMENT_EXPIRED)',
    shortEntitlement.ok === true && afterEntitlementExpiry.usable === false
      && afterEntitlementExpiry.reason === 'ENTITLEMENT_EXPIRED',
    JSON.stringify(afterEntitlementExpiry));
});

await t.run('rotation de clé d’installation par l’opérateur', async () => {
  const rotatePath = `/control/v1/operator/installations/${state.installationId}/rotate-key`;
  const nextKeys = generateInstallationKeys();
  const nextPublicKey = publicKeyBase64(nextKeys);
  const thirdKeys = generateInstallationKeys();

  const noIdempotency = await admin.post(rotatePath, { publicKey: nextPublicKey, reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: null,
  });
  t.check('rotation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noIdempotency.status === 400 && noIdempotency.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${noIdempotency.status} ${code(noIdempotency.body)}`);

  const invalidKey = await admin.post(rotatePath, { publicKey: 'not-a-valid-key', reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check('rotation avec clé publique invalide → 400 CC.VALIDATION_FAILED',
    invalidKey.status === 400 && invalidKey.body.code === 'CC.VALIDATION_FAILED',
    `${invalidKey.status} ${code(invalidKey.body)}`);

  const sameKey = await admin.post(rotatePath, { publicKey: state.publicKey, reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check('rotation vers la clé déjà utilisée → 409 CC.CONFLICT',
    sameKey.status === 409 && sameKey.body.code === 'CC.CONFLICT', `${sameKey.status} ${code(sameKey.body)}`);

  const unknownInstallation = await admin.post(`/control/v1/operator/installations/${randomUUID()}/rotate-key`, {
    publicKey: nextPublicKey,
    reason,
  }, { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
  t.check('rotation d’une installation inconnue → 404 CC.NOT_FOUND',
    unknownInstallation.status === 404 && unknownInstallation.body.code === 'CC.NOT_FOUND',
    `${unknownInstallation.status} ${code(unknownInstallation.body)}`);

  const noStepUp = await admin.post(rotatePath, { publicKey: nextPublicKey, reason }, {
    idempotencyKey: randomUUID(),
  });
  t.check('rotation sans code de step-up → 403 CC.STEP_UP_REQUIRED',
    noStepUp.status === 403 && noStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${noStepUp.status} ${code(noStepUp.body)}`);

  const previousFingerprint = fingerprint(state.publicKey);
  const nextFingerprint = fingerprint(nextPublicKey);
  const rotateIdem = randomUUID();
  const rotated = await postAs(rotatePath, { publicKey: nextPublicKey, reason }, { idem: rotateIdem });
  t.check('rotation réussie : keyFingerprint = SHA-256 SPKI de la nouvelle clé',
    rotated.status === 200 && rotated.body.keyFingerprint === nextFingerprint
      && rotated.body.keyFingerprint !== previousFingerprint && rotated.body.status === 'ACTIVE',
    `${rotated.status} ${code(rotated.body)}`);

  const audit = psql(database,
    "select (metadata->>'keyFingerprint') || '/' || (metadata->>'previousKeyFingerprint') from cc_audit_event "
      + `where action = 'INSTALLATION_KEY_ROTATED' and target_id = '${state.installationId}' order by sequence desc limit 1`);
  const operations = operationCount('INSTALLATION_KEY_ROTATE', rotateIdem, state.installationId);
  t.check('audit INSTALLATION_KEY_ROTATED et opération INSTALLATION_KEY_ROTATE L2 enregistrés',
    audit === `${nextFingerprint}/${previousFingerprint}` && operations === 1,
    `audit=${audit} operations=${operations}`);

  const auditBefore = auditCount('INSTALLATION_KEY_ROTATED', state.installationId);
  const replayed = await admin.post(rotatePath, { publicKey: nextPublicKey, reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: rotateIdem,
  });
  const auditAfter = auditCount('INSTALLATION_KEY_ROTATED', state.installationId);
  t.check('rejeu idempotent : même résultat, aucun doublon d’audit ni d’opération',
    replayed.status === 200 && replayed.body.keyFingerprint === nextFingerprint
      && auditAfter === auditBefore
      && operationCount('INSTALLATION_KEY_ROTATE', rotateIdem, state.installationId) === 1,
    `${replayed.status} audit ${auditBefore}→${auditAfter}`);

  const oldKeyRequest = await signedAgentRequest(state.base, state.installationId, state.keys, 'GET', BOOTSTRAP_PATH);
  t.check('ancienne clé refusée → 403 CC.SIGNATURE_INVALID',
    oldKeyRequest.status === 403 && oldKeyRequest.body.code === 'CC.SIGNATURE_INVALID',
    `${oldKeyRequest.status} ${code(oldKeyRequest.body)}`);

  const nextCachePath = join(workDir, 'runtime-cache-rotated.json');
  const nextClient = new RuntimeBootstrapClient({
    baseUrl: state.base,
    installationId: state.installationId,
    keys: nextKeys,
    cachePath: nextCachePath,
    expected: state.expected,
  });
  const refreshed = await nextClient.refresh();
  t.check('nouvelle clé acceptée : bootstrap vérifié et liaison inchangée',
    refreshed.ok === true && refreshed.payload.installationId === state.installationId
      && refreshed.payload.instanceId === state.instanceId
      && refreshed.payload.customerId === state.customerId
      && refreshed.payload.edition === 'pro' && refreshed.payload.environment === 'production'
      && nextClient.cacheExists(),
    JSON.stringify(refreshed).slice(0, 200));

  await postAs(`/control/v1/operator/installations/${state.installationId}/revoke`, { reason });
  const revoked = await nextClient.refresh();
  t.check('installation révoquée : refresh → CC.INSTALLATION_REVOKED, cache purgé',
    revoked.ok === false && revoked.reason === 'CC.INSTALLATION_REVOKED'
      && revoked.purged === true && nextClient.cacheExists() === false,
    JSON.stringify(revoked));
  const offlineAfterRevoke = nextClient.evaluateOffline();
  t.check('cache purgé : évaluation hors ligne impossible (NO_CACHE)',
    offlineAfterRevoke.usable === false && offlineAfterRevoke.reason === 'NO_CACHE',
    JSON.stringify(offlineAfterRevoke));

  const rotateRevoked = await admin.post(rotatePath, {
    publicKey: publicKeyBase64(thirdKeys),
    reason,
  }, { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
  t.check('rotation d’une installation révoquée → 409 CC.CONFLICT',
    rotateRevoked.status === 409 && rotateRevoked.body.code === 'CC.CONFLICT',
    `${rotateRevoked.status} ${code(rotateRevoked.body)}`);
});

await t.run('audit de révocation et chaîne d’audit', async () => {
  const revokedAudits = auditCount('INSTALLATION_REVOKED', state.installationId);
  t.check('audit INSTALLATION_REVOKED unique', revokedAudits === 1, `count=${revokedAudits}`);
  const events = psql(database, 'select count(*) from cc_audit_event');
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env, encoding: 'utf8' });
  const chainOutput = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check('chaîne d’audit valide',
    chain.status === 0 && chainOutput.includes('AUDIT_CHAIN_OK') && chainOutput.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`);
});

const ok = t.summary('E2E client runtime L17');
server?.stop();
rmSync(workDir, { recursive: true, force: true });
process.exit(ok ? 0 : 1);
