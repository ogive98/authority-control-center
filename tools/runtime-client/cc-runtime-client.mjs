#!/usr/bin/env node
// Client runtime de référence L25 (CC-ADR-035) et L28 (CC-ADR-038) : enrôlement avec
// clé protégée par le coffre OS/TPM, état et cache atomiques, tirage du bundle,
// statut hors ligne, consommation des commandes allowlistées signées et télémétrie.
// Aucun secret n'est écrit en clair ni affiché : le jeton vient de l'environnement
// ou d'un fichier, la clé privée reste dans le coffre OS.
import { createPrivateKey, createPublicKey } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { hostname as osHostname } from 'node:os';
import { join, resolve } from 'node:path';
import {
  PURGE_CODES,
  RuntimeBootstrapClient,
  evaluateCache,
  fingerprint,
  generateInstallationKeys,
  instantNanos,
  nowNanos,
  publicKeyBase64,
  readCache,
  sha256Hex,
  verifyEnvelope,
} from '../gate6/runtime-client.mjs';
import { ensurePrivateDir, writeJsonAtomic } from './atomic-store.mjs';
import {
  PROVIDERS,
  KeyStoreError,
  destroyProtectedKey,
  detectProvider,
  protectPrivateKey,
  unprotectPrivateKey,
} from './key-store.mjs';

const STATE_VERSION = 1;
const STATE_FILE = 'client-state.json';
const CACHE_FILE = 'runtime-cache.json';
const LEDGER_FILE = 'commands-ledger.json';
const LEDGER_VERSION = 1;
const DEFAULT_APP_VERSION = '0.1.0';
const ENROLL_PATH = '/control/v1/installations/enroll';
const COMMANDS_PATH = '/control/v1/installations/current/commands';
const TELEMETRY_PATH = '/control/v1/installations/telemetry';
const ALLOWED_COMMAND_TYPES = new Set(['HEALTH_CHECK', 'SYNC_NOW', 'COLLECT_TELEMETRY']);
const SYNC_SCOPES = new Set(['ALL', 'LICENSE', 'ENTITLEMENTS']);

class CliError extends Error {
  constructor(code, message, exit = 2) {
    super(message);
    this.name = 'CliError';
    this.code = code;
    this.exit = exit;
  }
}

function usage() {
  return `Client runtime de référence AUTHORITY (L25, L28)

Usage :
  cc-runtime-client.mjs enroll --base-url <url> --state-dir <dir> [options]
  cc-runtime-client.mjs pull --state-dir <dir> [--json]
  cc-runtime-client.mjs status --state-dir <dir> [--json] [--require-usable]
  cc-runtime-client.mjs fingerprint --state-dir <dir> [--json]
  cc-runtime-client.mjs commands --state-dir <dir> [--json]
  cc-runtime-client.mjs telemetry --state-dir <dir> [--json]

Options enroll :
  --base-url <url>          URL du Control Center (ex. https://control.example)
  --state-dir <dir>         Répertoire privé (0700) pour l'état et le cache
  --token-env <name>        Variable contenant le jeton (défaut CC_ENROLLMENT_TOKEN)
  --token-file <file>       Fichier contenant le jeton (alternative à l'environnement)
  --provider <name>         auto | windows-dpapi | linux-secret-service
  --app-version <value>     Version applicative déclarée (défaut ${DEFAULT_APP_VERSION})
  --hostname <value>        Nom d'hôte déclaré (défaut : hôte local)
  --machine-fingerprint <value>  Empreinte machine explicite (tests)
  --json                    Sortie JSON sans secret

commands : tire les commandes allowlistées signées, vérifie signature, liaison,
expiration et type, exécute localement sans shell, mémorise le résultat dans
commands-ledger.json puis le transmet de façon idempotente.
telemetry : envoie un instantané de télémétrie fermé (santé, version, métriques).

Le jeton n'est jamais affiché. Le client échoue fermé si aucun coffre OS/TPM
n'est disponible : aucun repli vers une clé en clair.
`;
}

function parseArgs(argv) {
  const [command, ...rest] = argv;
  const options = {};
  for (let index = 0; index < rest.length; index += 1) {
    const item = rest[index];
    if (!item.startsWith('--')) {
      throw new CliError('CLI_USAGE', `Argument inattendu : ${item}`);
    }
    const [name, inline] = item.slice(2).split('=', 2);
    if (['json', 'require-usable', 'help'].includes(name)) {
      options[name] = true;
      continue;
    }
    const value = inline ?? rest[index + 1];
    if (value === undefined || value.startsWith('--')) {
      throw new CliError('CLI_USAGE', `Valeur manquante pour --${name}`);
    }
    options[name] = value;
    if (inline === undefined) {
      index += 1;
    }
  }
  return { command, options };
}

function requireOption(options, name) {
  const value = options[name];
  if (typeof value !== 'string' || value.trim() === '') {
    throw new CliError('CLI_USAGE', `Option --${name} requise.`);
  }
  return value.trim();
}

function readToken(options) {
  const tokenFile = options['token-file'];
  if (typeof tokenFile === 'string' && tokenFile.trim() !== '') {
    try {
      return readFileSync(resolve(tokenFile.trim()), 'utf8').trim();
    } catch {
      throw new CliError('TOKEN_UNREADABLE', 'Fichier de jeton illisible.');
    }
  }
  const envName = typeof options['token-env'] === 'string' && options['token-env'].trim() !== ''
    ? options['token-env'].trim()
    : 'CC_ENROLLMENT_TOKEN';
  const token = process.env[envName];
  if (!token || token.trim() === '') {
    throw new CliError('TOKEN_MISSING', `Jeton absent : renseigner ${envName} ou --token-file.`);
  }
  return token.trim();
}

function statePaths(stateDir) {
  const directory = resolve(stateDir);
  return {
    directory,
    statePath: join(directory, STATE_FILE),
    cachePath: join(directory, CACHE_FILE),
    ledgerPath: join(directory, LEDGER_FILE),
  };
}

function loadState(stateDir) {
  const paths = statePaths(stateDir);
  if (!existsSync(paths.statePath)) {
    throw new CliError('STATE_MISSING', 'État d’enrôlement introuvable.');
  }
  let state;
  try {
    state = JSON.parse(readFileSync(paths.statePath, 'utf8'));
  } catch {
    throw new CliError('STATE_INVALID', 'État d’enrôlement illisible.');
  }
  if (!state || state.v !== STATE_VERSION || typeof state.installationId !== 'string'
    || typeof state.baseUrl !== 'string' || typeof state.publicKey !== 'string'
    || !state.expected || !state.keyProtection) {
    throw new CliError('STATE_INVALID', 'État d’enrôlement incomplet ou incompatible.');
  }
  return { state, paths };
}

function machineFingerprint({ hostname, platform, arch }) {
  return `cc-${sha256Hex(`authority-runtime|${platform}|${arch}|${hostname}`)}`;
}

function assertNoPrivateMaterial(value) {
  const text = JSON.stringify(value);
  if (/privateKey|private_key|BEGIN PRIVATE KEY|BEGIN RSA PRIVATE KEY/i.test(text)) {
    throw new CliError('PRIVATE_KEY_LEAK', 'La réponse serveur contient un matériel de clé privée ; enrôlement refusé.');
  }
}

function verifyPolicy(policy, provider) {
  if (!policy || policy.version !== 1 || policy.keyAlgorithm !== 'ed25519') {
    throw new CliError('POLICY_INVALID', 'Politique client absente ou incompatible.');
  }
  const protection = policy.keyProtection;
  if (!protection || protection.requirement !== 'OS_KEYSTORE_OR_TPM'
    || protection.softwareFallbackAllowed !== false
    || !Array.isArray(protection.acceptedProviders)
    || !protection.acceptedProviders.includes(provider)) {
    throw new CliError('KEY_PROTECTION_NOT_ACCEPTED',
      `Le coffre ${provider} n’est pas accepté par la politique serveur.`);
  }
  const cache = policy.cache;
  if (!cache || cache.version !== 1 || cache.atomic !== true
    || cache.plaintextSecretsAllowed !== false) {
    throw new CliError('POLICY_INVALID', 'Politique de cache absente ou non conforme.');
  }
  if (!policy.enrollment || policy.enrollment.tokenSingleUse !== true
    || policy.enrollment.requiresMachineFingerprint !== true
    || policy.enrollment.publicKeyOnly !== true) {
    throw new CliError('POLICY_INVALID', 'Politique d’enrôlement absente ou non conforme.');
  }
}

async function postEnrollment(baseUrl, body) {
  let response;
  try {
    response = await fetch(`${baseUrl.replace(/\/$/, '')}${ENROLL_PATH}`, {
      method: 'POST',
      headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(15_000),
    });
  } catch (error) {
    throw new CliError('NETWORK_ERROR', `Enrôlement injoignable : ${error.name ?? 'erreur réseau'}.`, 3);
  }
  const text = await response.text();
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    parsed = {};
  }
  return { status: response.status, body: parsed };
}

async function enroll(options) {
  const baseUrl = requireOption(options, 'base-url');
  const stateDir = requireOption(options, 'state-dir');
  const paths = statePaths(stateDir);
  if (existsSync(paths.statePath)) {
    throw new CliError('STATE_EXISTS', 'Un état existe déjà dans ce répertoire ; réutiliser ou supprimer explicitement.');
  }
  const token = readToken(options);
  const requestedProvider = typeof options.provider === 'string' ? options.provider : 'auto';
  const detected = detectProvider();
  const provider = requestedProvider === 'auto'
    ? detected.provider
    : String(requestedProvider).trim().toUpperCase().replaceAll('-', '_');
  if (!provider || !Object.values(PROVIDERS).includes(provider)) {
    throw new CliError('KEY_PROTECTION_UNAVAILABLE', detected.reason ?? 'Coffre OS/TPM indisponible.');
  }
  ensurePrivateDir(paths.directory);
  const keys = generateInstallationKeys();
  const publicKey = publicKeyBase64(keys);
  const privatePem = keys.privateKey.export({ type: 'pkcs8', format: 'pem' });
  let descriptor;
  try {
    descriptor = protectPrivateKey(privatePem, { provider, stateDir: paths.directory });
    const hostname = typeof options.hostname === 'string' && options.hostname.trim() !== ''
      ? options.hostname.trim()
      : osHostname();
    const platform = `${process.platform}-${process.arch}`;
    const appVersion = typeof options['app-version'] === 'string' && options['app-version'].trim() !== ''
      ? options['app-version'].trim()
      : DEFAULT_APP_VERSION;
    const response = await postEnrollment(baseUrl, {
      token,
      machineFingerprint: typeof options['machine-fingerprint'] === 'string' && options['machine-fingerprint'].trim() !== ''
        ? options['machine-fingerprint'].trim()
        : machineFingerprint({ hostname, platform, arch: process.arch }),
      publicKey,
      appVersion,
      platform,
      hostname,
    });
    if (response.status !== 201) {
      throw new CliError('ENROLLMENT_REJECTED',
        `Enrôlement refusé (HTTP ${response.status}, code ${response.body?.code ?? 'inconnu'}).`, 3);
    }
    assertNoPrivateMaterial(response.body);
    verifyPolicy(response.body.clientPolicy, provider);
    if (typeof response.body.installationId !== 'string' || typeof response.body.instanceId !== 'string'
      || typeof response.body.edition !== 'string' || typeof response.body.environment !== 'string') {
      throw new CliError('POLICY_INVALID', 'Réponse d’enrôlement incomplète.');
    }
    const state = {
      v: STATE_VERSION,
      baseUrl: baseUrl.replace(/\/$/, ''),
      installationId: response.body.installationId,
      instanceId: response.body.instanceId,
      client: response.body.client ?? null,
      edition: response.body.edition,
      environment: response.body.environment,
      publicKey,
      appVersion,
      keyFingerprint: fingerprint(publicKey),
      keyProtection: descriptor,
      expected: {
        installationId: response.body.installationId,
        instanceId: response.body.instanceId,
        customerId: response.body.client?.id ?? '',
        edition: response.body.edition,
        environment: response.body.environment,
      },
      cachePath: paths.cachePath,
      enrolledAt: new Date().toISOString(),
    };
    writeJsonAtomic(paths.statePath, state);
    return {
      ok: true,
      installationId: state.installationId,
      instanceId: state.instanceId,
      edition: state.edition,
      environment: state.environment,
      keyProtection: descriptor.provider,
      keyFingerprint: state.keyFingerprint,
      stateDir: paths.directory,
    };
  } catch (error) {
    destroyProtectedKey(descriptor, { stateDir: paths.directory });
    throw error;
  }
}

function openAgent(state, paths) {
  let privatePem;
  try {
    privatePem = unprotectPrivateKey(state.keyProtection, { stateDir: paths.directory });
  } catch (error) {
    if (error instanceof KeyStoreError) {
      throw new CliError(error.code, error.message, 3);
    }
    throw error;
  }
  const privateKey = createPrivateKey(privatePem);
  const keys = { privateKey, publicKey: createPublicKey(privateKey) };
  return new RuntimeBootstrapClient({
    baseUrl: state.baseUrl,
    installationId: state.installationId,
    keys,
    cachePath: state.cachePath,
    expected: state.expected,
  });
}

async function pull(options) {
  const stateDir = requireOption(options, 'state-dir');
  const { state, paths } = loadState(stateDir);
  const client = openAgent(state, paths);
  const result = await client.refresh();
  if (!result.ok) {
    return {
      exit: 3,
      output: {
        ok: false,
        reason: result.reason,
        status: result.status ?? null,
        purged: Boolean(result.purged),
        cachePath: state.cachePath,
      },
      text: `RUNTIME_REFUSED code=${result.reason}${result.status ? ` status=${result.status}` : ''} purged=${Boolean(result.purged)}`,
    };
  }
  const rights = client.evaluateOffline();
  return {
    exit: 0,
    output: {
      ok: true,
      usable: Boolean(rights.usable),
      rights: rights.ok ? rights.licenseState : rights.reason,
      installationId: state.installationId,
      cachePath: state.cachePath,
    },
    text: `RUNTIME_PULLED installation=${state.installationId} usable=${Boolean(rights.usable)} rights=${rights.ok ? rights.licenseState : rights.reason}`,
  };
}

function status(options) {
  const stateDir = requireOption(options, 'state-dir');
  const { state, paths } = loadState(stateDir);
  const cache = readCache(state.cachePath);
  const rights = evaluateCache(cache, { expected: state.expected, now: BigInt(Date.now()) * 1_000_000n });
  const usable = Boolean(rights.usable);
  const result = {
    ok: true,
    cachePresent: Boolean(cache),
    usable,
    reason: rights.ok ? rights.licenseState : rights.reason,
    installationId: state.installationId,
    keyProtection: state.keyProtection.provider,
    keyFingerprint: state.keyFingerprint,
  };
  return {
    exit: options['require-usable'] && !usable ? 3 : 0,
    output: result,
    text: `RUNTIME_STATUS cache=${result.cachePresent ? 'PRESENT' : 'MISSING'} usable=${usable} reason=${result.reason}`,
  };
}

function showFingerprint(options) {
  const stateDir = requireOption(options, 'state-dir');
  const { state } = loadState(stateDir);
  return {
    exit: 0,
    output: {
      installationId: state.installationId,
      keyFingerprint: state.keyFingerprint,
      keyProtection: state.keyProtection.provider,
    },
    text: `RUNTIME_KEY installation=${state.installationId} protection=${state.keyProtection.provider} fingerprint=${state.keyFingerprint}`,
  };
}

function loadLedger(paths) {
  if (!existsSync(paths.ledgerPath)) {
    return { v: LEDGER_VERSION, entries: {} };
  }
  let ledger;
  try {
    ledger = JSON.parse(readFileSync(paths.ledgerPath, 'utf8'));
  } catch {
    throw new CliError('LEDGER_INVALID', 'Registre des commandes illisible.');
  }
  if (!ledger || ledger.v !== LEDGER_VERSION || !ledger.entries
    || typeof ledger.entries !== 'object' || Array.isArray(ledger.entries)) {
    throw new CliError('LEDGER_INVALID', 'Registre des commandes incompatible.');
  }
  return ledger;
}

function saveLedger(paths, ledger) {
  writeJsonAtomic(paths.ledgerPath, ledger);
}

async function safeCall(promise) {
  try {
    return { ok: true, response: await promise };
  } catch (error) {
    return { ok: false, reason: 'NETWORK_ERROR', detail: error?.message ?? 'network error' };
  }
}

function handleRejected(name, client, response) {
  if (response.status === 403) {
    const reason = typeof response.body?.code === 'string' ? response.body.code : 'FORBIDDEN';
    const purged = PURGE_CODES.has(reason);
    if (purged) {
      client.purgeCache();
    }
    return {
      exit: 3,
      output: { ok: false, reason, status: 403, purged },
      text: `${name}_REFUSED code=${reason} status=403 purged=${purged}`,
    };
  }
  const reason = `HTTP_${response.status}`;
  return {
    exit: 3,
    output: { ok: false, reason, status: response.status, purged: false },
    text: `${name}_REFUSED code=${reason} status=${response.status} purged=false`,
  };
}

function verifyDeliveredCommand(delivered, { trustedKeys, state, now }) {
  const envelope = delivered?.document;
  if (!envelope || typeof envelope !== 'object' || envelope.v !== 1 || envelope.alg !== 'ed25519'
    || typeof envelope.keyId !== 'string' || typeof envelope.signature !== 'string'
    || !envelope.payload || typeof envelope.payload !== 'object') {
    return { ok: false, code: 'COMMAND_FORMAT_INVALID' };
  }
  const anchor = trustedKeys.find((entry) => entry.keyId === envelope.keyId);
  if (!anchor) {
    return { ok: false, code: 'COMMAND_KEY_UNKNOWN' };
  }
  if (!verifyEnvelope(envelope, anchor.publicKey)) {
    return { ok: false, code: 'COMMAND_SIGNATURE_INVALID' };
  }
  const payload = envelope.payload;
  if (typeof payload.commandId !== 'string'
    || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(payload.commandId)
    || payload.commandId !== delivered.commandId
    || payload.agentId !== state.installationId
    || payload.targetInstanceId !== state.expected.instanceId
    || payload.commandType !== delivered.commandType
    || payload.schemaVersion !== 1
    || typeof payload.idempotencyKey !== 'string' || payload.idempotencyKey.trim() === ''
    || (payload.parameters !== undefined && payload.parameters !== null
      && (typeof payload.parameters !== 'object' || Array.isArray(payload.parameters)))) {
    return { ok: false, code: 'COMMAND_BINDING_MISMATCH' };
  }
  if (!ALLOWED_COMMAND_TYPES.has(payload.commandType)) {
    return { ok: false, code: 'COMMAND_UNKNOWN_TYPE' };
  }
  const expiresAt = instantNanos(payload.expiresAt);
  if (expiresAt === null) {
    return { ok: false, code: 'COMMAND_FORMAT_INVALID' };
  }
  if (now >= expiresAt) {
    return { ok: false, code: 'COMMAND_EXPIRED' };
  }
  return { ok: true, payload };
}

function collectTelemetry(state, nowMs = Date.now()) {
  const cache = readCache(state.cachePath);
  const rights = evaluateCache(cache, { expected: state.expected, now: BigInt(nowMs) * 1_000_000n });
  const usable = Boolean(rights.usable);
  const payload = {
    appVersion: String(state.appVersion ?? DEFAULT_APP_VERSION).slice(0, 64),
    health: usable ? 'OK' : 'DEGRADED',
    collectedAt: new Date(nowMs).toISOString(),
    components: [{ name: 'runtime', status: usable ? 'UP' : 'DEGRADED' }],
    metrics: {
      cache_present: cache ? 1 : 0,
      rights_usable: usable ? 1 : 0,
    },
  };
  return {
    payload,
    summary: {
      health: payload.health,
      usable,
      cachePresent: Boolean(cache),
      rights: rights.ok ? rights.licenseState : rights.reason,
    },
  };
}

async function executeCommand(payload, { client, state }) {
  const parameters = payload.parameters && typeof payload.parameters === 'object' ? payload.parameters : {};
  if (payload.commandType === 'HEALTH_CHECK') {
    const { summary } = collectTelemetry(state);
    return {
      status: 'SUCCEEDED',
      summary: summary.usable ? 'Runtime healthy' : `Runtime degraded: ${summary.rights}`.slice(0, 500),
      data: {
        cache_present: summary.cachePresent,
        usable: summary.usable,
        rights: String(summary.rights).slice(0, 200),
        key_protection: state.keyProtection.provider,
      },
    };
  }
  if (payload.commandType === 'SYNC_NOW') {
    const scope = typeof parameters.scope === 'string' ? parameters.scope : 'ALL';
    if (!SYNC_SCOPES.has(scope)) {
      return {
        status: 'FAILED',
        summary: `Unsupported sync scope: ${String(scope).slice(0, 64)}`,
      };
    }
    const refreshed = await client.refresh();
    if (!refreshed.ok) {
      return {
        status: 'FAILED',
        summary: `Sync refused: ${refreshed.reason}`.slice(0, 500),
        data: { scope },
      };
    }
    const rights = client.evaluateOffline();
    return {
      status: 'SUCCEEDED',
      summary: `Sync completed (scope=${scope})`,
      data: {
        scope,
        license: refreshed.license?.state ?? 'NONE',
        entitlement: refreshed.entitlement?.state ?? 'NONE',
        usable: Boolean(rights.usable),
      },
    };
  }
  if (payload.commandType === 'COLLECT_TELEMETRY') {
    const { payload: telemetryBody, summary } = collectTelemetry(state);
    const posted = await safeCall(client.signedPost(TELEMETRY_PATH, telemetryBody));
    const sent = posted.ok && posted.response.status === 200;
    return {
      status: sent ? 'SUCCEEDED' : 'FAILED',
      summary: sent
        ? 'Telemetry collected'
        : `Telemetry refused${posted.ok ? `: HTTP ${posted.response.status}` : ': NETWORK_ERROR'}`,
      data: {
        health: summary.health,
        sent,
        cache_present: summary.cachePresent,
      },
    };
  }
  return { status: 'FAILED', summary: 'Unsupported command type' };
}

async function commands(options) {
  const stateDir = requireOption(options, 'state-dir');
  const { state, paths } = loadState(stateDir);
  const client = openAgent(state, paths);
  const pulled = await safeCall(client.signedGet(COMMANDS_PATH));
  if (!pulled.ok) {
    return {
      exit: 3,
      output: { ok: false, reason: 'NETWORK_ERROR' },
      text: 'COMMANDS_REFUSED code=NETWORK_ERROR',
    };
  }
  const response = pulled.response;
  if (response.status !== 200) {
    return handleRejected('COMMANDS', client, response);
  }
  const list = Array.isArray(response.body?.commands) ? response.body.commands : [];
  const trustedKeys = await client.fetchKeyHistory();
  if (!trustedKeys) {
    return {
      exit: 3,
      output: { ok: false, reason: 'KEY_HISTORY_UNAVAILABLE' },
      text: 'COMMANDS_REFUSED code=KEY_HISTORY_UNAVAILABLE',
    };
  }
  const ledger = loadLedger(paths);
  const results = [];
  const skipped = [];
  let reported = 0;
  for (const delivered of list) {
    const deliveredId = typeof delivered?.commandId === 'string' ? delivered.commandId : 'unknown';
    const verified = verifyDeliveredCommand(delivered, { trustedKeys, state, now: nowNanos() });
    if (!verified.ok) {
      skipped.push({ commandId: deliveredId, code: verified.code });
      continue;
    }
    const payload = verified.payload;
    let entry = ledger.entries[payload.commandId];
    if (entry && entry.idempotencyKey !== payload.idempotencyKey) {
      skipped.push({ commandId: payload.commandId, code: 'COMMAND_IDEMPOTENCY_MISMATCH' });
      continue;
    }
    if (entry && entry.reportedAt) {
      skipped.push({ commandId: payload.commandId, code: 'COMMAND_ALREADY_REPORTED' });
      continue;
    }
    if (!entry) {
      let result;
      try {
        result = await executeCommand(payload, { client, state });
      } catch (error) {
        result = {
          status: 'FAILED',
          summary: `Execution error: ${error?.message ?? 'unknown'}`.slice(0, 500),
        };
      }
      entry = {
        idempotencyKey: payload.idempotencyKey,
        executedAt: new Date().toISOString(),
        result,
        reportedAt: null,
        outcome: 'PENDING',
      };
      ledger.entries[payload.commandId] = entry;
      saveLedger(paths, ledger);
    }
    const submitted = await safeCall(
      client.signedPost(`${COMMANDS_PATH}/${payload.commandId}/result`, entry.result),
    );
    if (!submitted.ok) {
      results.push({
        commandId: payload.commandId,
        commandType: payload.commandType,
        status: entry.result.status,
        reported: false,
        replayed: false,
        code: 'RESULT_NOT_REPORTED',
      });
      continue;
    }
    const submitResponse = submitted.response;
    const nowIso = new Date().toISOString();
    if (submitResponse.status === 200) {
      const replayed = Boolean(submitResponse.body?.replayed);
      entry.reportedAt = nowIso;
      entry.outcome = replayed ? 'REPLAYED' : 'REPORTED';
      reported += 1;
      results.push({
        commandId: payload.commandId,
        commandType: payload.commandType,
        status: entry.result.status,
        reported: true,
        replayed,
        code: null,
      });
    } else {
      const code = typeof submitResponse.body?.code === 'string'
        ? submitResponse.body.code
        : `HTTP_${submitResponse.status}`;
      if (submitResponse.status === 409 && (code === 'CC.COMMAND_EXPIRED' || code === 'CC.CONFLICT')) {
        entry.reportedAt = nowIso;
        entry.outcome = code;
      } else {
        entry.outcome = 'RESULT_REJECTED';
      }
      results.push({
        commandId: payload.commandId,
        commandType: payload.commandType,
        status: entry.result.status,
        reported: false,
        replayed: false,
        code,
      });
    }
    saveLedger(paths, ledger);
  }
  saveLedger(paths, ledger);
  return {
    exit: 0,
    output: {
      ok: true,
      installationId: state.installationId,
      pulled: list.length,
      reported,
      skipped,
      results,
    },
    text: `COMMANDS_PROCESSED installation=${state.installationId} pulled=${list.length} reported=${reported} skipped=${skipped.length}`,
  };
}

async function telemetry(options) {
  const stateDir = requireOption(options, 'state-dir');
  const { state, paths } = loadState(stateDir);
  const client = openAgent(state, paths);
  const snapshot = collectTelemetry(state);
  const posted = await safeCall(client.signedPost(TELEMETRY_PATH, snapshot.payload));
  if (!posted.ok) {
    return {
      exit: 3,
      output: { ok: false, reason: 'NETWORK_ERROR' },
      text: 'TELEMETRY_REFUSED code=NETWORK_ERROR',
    };
  }
  const response = posted.response;
  if (response.status !== 200) {
    return handleRejected('TELEMETRY', client, response);
  }
  return {
    exit: 0,
    output: {
      ok: true,
      installationId: state.installationId,
      health: snapshot.summary.health,
      usable: snapshot.summary.usable,
      cachePresent: snapshot.summary.cachePresent,
      collectedAt: snapshot.payload.collectedAt,
    },
    text: `TELEMETRY_SENT installation=${state.installationId} health=${snapshot.summary.health}`,
  };
}

function print(result, json) {
  if (json) {
    process.stdout.write(`${JSON.stringify(result.output)}\n`);
  } else {
    process.stdout.write(`${result.text}\n`);
  }
}

async function main() {
  const argv = process.argv.slice(2);
  if (argv.length === 0 || ['help', '--help', '-h'].includes(argv[0])) {
    process.stdout.write(usage());
    return 0;
  }
  const { command, options } = parseArgs(argv);
  if (options.help) {
    process.stdout.write(usage());
    return 0;
  }
  let result;
  if (command === 'enroll') {
    result = { exit: 0, output: await enroll(options), text: '' };
    result.text = `ENROLLED installation=${result.output.installationId} instance=${result.output.instanceId} edition=${result.output.edition} environment=${result.output.environment} protection=${result.output.keyProtection} fingerprint=${result.output.keyFingerprint} stateDir=${result.output.stateDir}`;
  } else if (command === 'pull') {
    result = await pull(options);
  } else if (command === 'status') {
    result = status(options);
  } else if (command === 'fingerprint') {
    result = showFingerprint(options);
  } else if (command === 'commands') {
    result = await commands(options);
  } else if (command === 'telemetry') {
    result = await telemetry(options);
  } else {
    throw new CliError('CLI_USAGE', `Commande inconnue : ${command}`);
  }
  print(result, Boolean(options.json));
  return result.exit;
}

main()
  .then((code) => {
    process.exitCode = code;
  })
  .catch((error) => {
    const code = error instanceof CliError ? error.code : 'UNEXPECTED';
    const exit = error instanceof CliError ? error.exit : 1;
    const message = error instanceof KeyStoreError ? error.message : (error.message ?? 'Erreur inattendue');
    process.stdout.write(`CC_RUNTIME_CLIENT_FAILED code=${code} exit=${exit} message=${message}\n`);
    process.exitCode = exit;
  });
