// Preuve L28 / CC-ADR-038 : consommation des commandes allowlistées signées et
// télémétrie par le client runtime de référence, registre local idempotent,
// échec fermé sur commandes forgées et révocation. Base jetable obligatoire
// (conteneur cc-gate6-pg, port 5441).
// Usage : node tools/gate6/runtime-client-commands-e2e.mjs
import { createServer } from 'node:http';
import { randomUUID, sign as edSign, generateKeyPairSync } from 'node:crypto';
import { spawn } from 'node:child_process';
import {
  copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  openSession,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';
import { canonicalJson, publicKeyBase64 } from './runtime-client.mjs';

const database = process.env.CC_GATE6_CLIENT_COMMANDS_DATABASE ?? 'authority_cc_gate6_client_commands';
const email = 'client-commands-admin@example.test';
const password = 'Client-Commands-Password-2026!';
const reason = 'Test commandes client L28';
const root = resolve(import.meta.dirname, '..', '..');
const cli = join(root, 'tools', 'runtime-client', 'cc-runtime-client.mjs');
const workDir = mkdtempSync(join(tmpdir(), 'cc-client-commands-'));
const stateDir = join(workDir, 'client');
const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  customerId: '',
  instanceId: '',
  token: '',
  installationId: '',
  healthCommandId: '',
  expiredCommandId: '',
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

let admin;
async function openAdmin() {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': '198.51.100.128' });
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

function runCli(args, { token, env = {} } = {}) {
  return new Promise((resolvePromise) => {
    const childEnv = { ...process.env, ...env };
    if (token) {
      childEnv.CC_ENROLLMENT_TOKEN = token;
    } else {
      delete childEnv.CC_ENROLLMENT_TOKEN;
    }
    const child = spawn(process.execPath, [cli, ...args], {
      cwd: root,
      env: childEnv,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8');
    child.stderr.setEncoding('utf8');
    child.stdout.on('data', (chunk) => {
      stdout += chunk;
    });
    child.stderr.on('data', (chunk) => {
      stderr += chunk;
    });
    const timer = setTimeout(() => child.kill(), 60_000);
    child.on('close', (status) => {
      clearTimeout(timer);
      resolvePromise({ status, stdout, stderr });
    });
    child.on('error', (error) => {
      clearTimeout(timer);
      resolvePromise({ status: null, stdout, stderr: `${stderr}${error.message}` });
    });
  });
}

function output(result) {
  return `${result.stdout ?? ''}${result.stderr ?? ''}`;
}

function readState() {
  return JSON.parse(readFileSync(join(stateDir, 'client-state.json'), 'utf8'));
}

function readLedger(dir) {
  return JSON.parse(readFileSync(join(dir, 'commands-ledger.json'), 'utf8'));
}

function assertNoSecret(text, label) {
  t.check(`${label} ne contient ni jeton ni clé privée`,
    !text.includes(state.token) && !/BEGIN (RSA )?PRIVATE KEY/.test(text),
    'secret détecté');
}

const mock = { server: null, baseUrl: '', commands: [], posts: [] };
const testKeys = generateKeyPairSync('ed25519');
const testKeyId = 'test-anchor';
const testPublicKey = publicKeyBase64(testKeys);

async function startMock() {
  mock.server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) {
      chunks.push(chunk);
    }
    const raw = Buffer.concat(chunks);
    const path = new URL(req.url, 'http://127.0.0.1').pathname;
    try {
      if (req.method === 'GET' && path === '/control/v1/keys/history') {
        const upstream = await fetch(`${state.base}/control/v1/keys/history`, { headers: { Accept: 'application/json' } });
        const items = await upstream.json();
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify([...items, { keyId: testKeyId, publicKey: testPublicKey, status: 'ACTIVE' }]));
        return;
      }
      if (req.method === 'GET' && path === '/control/v1/installations/current/commands') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ commands: mock.commands }));
        return;
      }
      if (req.method === 'POST' && path.startsWith('/control/v1/installations/current/commands/')) {
        mock.posts.push({ path, body: raw.toString('utf8') });
        const headers = { 'Content-Type': 'application/json' };
        for (const name of ['x-installation-id', 'x-request-timestamp', 'x-request-signature']) {
          if (req.headers[name]) {
            headers[name] = req.headers[name];
          }
        }
        const upstream = await fetch(`${state.base}${path}`, { method: 'POST', headers, body: raw });
        const text = await upstream.text();
        res.writeHead(upstream.status, { 'Content-Type': 'application/json' });
        res.end(text);
        return;
      }
      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ code: 'NOT_FOUND', path }));
    } catch (error) {
      res.writeHead(502, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ code: 'MOCK_UPSTREAM_ERROR', message: error?.message ?? 'error' }));
    }
  });
  await new Promise((resolveListen) => mock.server.listen(0, '127.0.0.1', resolveListen));
  mock.baseUrl = `http://127.0.0.1:${mock.server.address().port}`;
}

function prepareMockStateDir() {
  const dir = join(workDir, 'mock-client');
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
  for (const name of readdirSync(stateDir)) {
    copyFileSync(join(stateDir, name), join(dir, name));
  }
  const stored = JSON.parse(readFileSync(join(dir, 'client-state.json'), 'utf8'));
  stored.baseUrl = mock.baseUrl;
  stored.cachePath = join(dir, 'runtime-cache.json');
  writeFileSync(join(dir, 'client-state.json'), JSON.stringify(stored, null, 2));
  return dir;
}

function signedCommand(payload, { keyId = testKeyId, privateKey = testKeys.privateKey, tamper = false } = {}) {
  let signature = edSign(null, Buffer.from(canonicalJson(payload), 'utf8'), privateKey).toString('base64url');
  if (tamper) {
    signature = `${signature.slice(0, -4)}AAAA`;
  }
  return { v: 1, alg: 'ed25519', keyId, payload, signature };
}

function basePayload(overrides = {}) {
  const now = Date.now();
  return {
    commandId: randomUUID(),
    operationId: randomUUID(),
    agentId: state.installationId,
    targetInstanceId: state.instanceId,
    commandType: 'HEALTH_CHECK',
    schemaVersion: 1,
    issuedAt: new Date(now - 1000).toISOString(),
    expiresAt: new Date(now + 10 * 60 * 1000).toISOString(),
    nonce: randomUUID().replaceAll('-', ''),
    idempotencyKey: `mock-${randomUUID()}`,
    parameters: {},
    policyContext: {},
    ...overrides,
  };
}

function deliveredOf(payload, document) {
  return {
    commandId: payload.commandId,
    commandType: payload.commandType,
    issuedAt: payload.issuedAt,
    expiresAt: payload.expiresAt,
    document,
  };
}

console.log(`E2E commandes et télémétrie client runtime L28 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8127 });

await t.run('provisionnement et migrations V1–V21 sans migration L28', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V21 appliquées',
    versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
});

let server;
await t.run('démarrage du backend', async () => {
  server = await startBackend({ env, label: 'backend commandes client' });
  state.base = server.baseUrl;
});

await t.run('préparation client, instance et jeton d’enrôlement', async () => {
  await openAdmin();
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Commands L28', reason });
  state.customerId = customer.body.id;
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance Commands L28',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceId = instance.body.id;
  const token = await postAs(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  state.token = token.body.token;
  t.check('jeton d’enrôlement émis pour l’instance', /^CCENR-/.test(state.token), 'jeton absent');
});

await t.run('enrôlement, version déclarée et premier tirage de commandes vide', async () => {
  if (process.platform !== 'win32') {
    t.check('coffre DPAPI disponible sur cet hôte (preuve Windows)', false, `plateforme ${process.platform}`);
    return;
  }
  const enrolled = await runCli([
    'enroll', '--base-url', state.base, '--state-dir', stateDir,
    '--app-version', '1.2.3', '--hostname', 'l28-client', '--json',
  ], { token: state.token });
  const enrolledText = output(enrolled);
  assertNoSecret(enrolledText, 'la sortie d’enrôlement');
  t.check('enrôlement réussi par le client de référence',
    enrolled.status === 0 && enrolledText.includes('"ok":true'), enrolledText.slice(0, 300));
  state.installationId = JSON.parse(enrolled.stdout).installationId;
  const stored = readState();
  t.check('état client : version applicative déclarée conservée',
    stored.appVersion === '1.2.3' && stored.installationId === state.installationId,
    JSON.stringify(stored).slice(0, 300));
  const pulled = await runCli(['pull', '--state-dir', stateDir, '--json']);
  const pulledJson = JSON.parse(pulled.stdout);
  t.check('bundle accepté, droits licence absents → LICENSE_REQUIRED',
    pulled.status === 0 && pulledJson.ok === true && pulledJson.usable === false
      && pulledJson.rights === 'LICENSE_REQUIRED', output(pulled).slice(0, 200));
  const empty = await runCli(['commands', '--state-dir', stateDir, '--json']);
  const emptyJson = JSON.parse(empty.stdout);
  t.check('première consommation : aucune commande, registre local vide créé',
    empty.status === 0 && emptyJson.ok === true && emptyJson.pulled === 0
      && emptyJson.reported === 0 && emptyJson.skipped.length === 0 && emptyJson.results.length === 0
      && existsSync(join(stateDir, 'commands-ledger.json'))
      && Object.keys(readLedger(stateDir).entries).length === 0,
    output(empty).slice(0, 300));
});

await t.run('commande HEALTH_CHECK : tirage, vérification, exécution et résultat idempotent', async () => {
  if (!state.installationId) {
    return;
  }
  const issuedCommand = await postAs('/control/v1/operator/commands', {
    installationId: state.installationId,
    commandType: 'HEALTH_CHECK',
    parameters: {},
    reason,
  });
  state.healthCommandId = issuedCommand.body.id;
  t.check('commande HEALTH_CHECK émise par l’opérateur',
    /^[0-9a-f-]{36}$/.test(state.healthCommandId) && issuedCommand.body.status === 'ISSUED',
    JSON.stringify(issuedCommand.body).slice(0, 200));
  const consumed = await runCli(['commands', '--state-dir', stateDir, '--json']);
  assertNoSecret(output(consumed), 'la sortie de consommation');
  const consumedJson = JSON.parse(consumed.stdout);
  t.check('commande tirée, exécutée localement et rapportée',
    consumed.status === 0 && consumedJson.pulled === 1 && consumedJson.reported === 1
      && consumedJson.skipped.length === 0 && consumedJson.results.length === 1
      && consumedJson.results[0].commandId === state.healthCommandId
      && consumedJson.results[0].commandType === 'HEALTH_CHECK'
      && consumedJson.results[0].status === 'SUCCEEDED'
      && consumedJson.results[0].reported === true && consumedJson.results[0].replayed === false,
    output(consumed).slice(0, 400));
  const textRun = output(await runCli(['commands', '--state-dir', stateDir]));
  t.check('sortie texte : COMMANDS_PROCESSED pulled=0 reported=0 après traitement',
    textRun.includes('COMMANDS_PROCESSED installation=') && textRun.includes('pulled=0 reported=0 skipped=0'),
    textRun.slice(0, 200));
  const ledger = readLedger(stateDir);
  const entry = ledger.entries[state.healthCommandId];
  t.check('registre local : résultat SUCCEEDED, clé d’idempotence et horodatage de rapport',
    entry?.result?.status === 'SUCCEEDED' && entry?.idempotencyKey
      && typeof entry?.reportedAt === 'string' && entry?.outcome === 'REPORTED',
    JSON.stringify(entry).slice(0, 300));
  const detail = await admin.get(`/control/v1/operator/commands/${state.healthCommandId}`);
  const events = (detail.body.events ?? []).map((event) => event.type);
  t.check('vue opérateur : statut SUCCEEDED, données bornées et événements DELIVERED/SUCCEEDED',
    detail.status === 200 && detail.body.status === 'SUCCEEDED'
      && detail.body.result?.status === 'SUCCEEDED'
      && detail.body.result?.data?.cache_present === true
      && detail.body.result?.data?.usable === false
      && detail.body.result?.data?.rights === 'LICENSE_REQUIRED'
      && detail.body.result?.data?.key_protection === 'WINDOWS_DPAPI'
      && events.includes('DELIVERED') && events.includes('SUCCEEDED'),
    `${detail.status} ${JSON.stringify(detail.body.result)} ${events.join(',')}`);
  const audit = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'COMMAND_SUCCEEDED' and target_id = '${state.healthCommandId}'`));
  t.check('audit COMMAND_SUCCEEDED unique pour la commande', audit === 1, `count=${audit}`);
});

await t.run('redélivrance et accusé perdu : registre local idempotent, rejeu serveur replayed', async () => {
  if (!state.healthCommandId) {
    return;
  }
  await startMock();
  const mockDir = prepareMockStateDir();
  const view = await admin.get(`/control/v1/operator/commands/${state.healthCommandId}`);
  mock.commands = [{
    commandId: view.body.id,
    commandType: view.body.commandType,
    issuedAt: view.body.issuedAt,
    expiresAt: view.body.expiresAt,
    document: view.body.document,
  }];
  const redelivered = await runCli(['commands', '--state-dir', mockDir, '--json']);
  const redeliveredJson = JSON.parse(redelivered.stdout);
  t.check('redélivrance d’une commande déjà rapportée : ignorée sans réexécution ni POST',
    redelivered.status === 0 && redeliveredJson.pulled === 1 && redeliveredJson.reported === 0
      && redeliveredJson.results.length === 0 && redeliveredJson.skipped.length === 1
      && redeliveredJson.skipped[0].commandId === state.healthCommandId
      && redeliveredJson.skipped[0].code === 'COMMAND_ALREADY_REPORTED'
      && mock.posts.length === 0,
    `${output(redelivered).slice(0, 300)} posts=${mock.posts.length}`);
  const ledger = readLedger(mockDir);
  const entry = ledger.entries[state.healthCommandId];
  t.check('registre local : clé d’idempotence, résultat mémorisé et horodatage de rapport',
    entry?.idempotencyKey && entry?.result?.status === 'SUCCEEDED'
      && typeof entry?.reportedAt === 'string' && entry?.outcome === 'REPORTED',
    JSON.stringify(entry).slice(0, 300));
  assertNoSecret(readFileSync(join(mockDir, 'commands-ledger.json'), 'utf8'), 'le registre local');
  entry.reportedAt = null;
  entry.outcome = 'PENDING';
  writeFileSync(join(mockDir, 'commands-ledger.json'), JSON.stringify(ledger, null, 2));
  const replay = await runCli(['commands', '--state-dir', mockDir, '--json']);
  const replayJson = JSON.parse(replay.stdout);
  const replayLedger = readLedger(mockDir);
  t.check('accusé perdu simulé : rejeu du résultat mémorisé sans réexécution, serveur replayed=true',
    replay.status === 0 && replayJson.pulled === 1 && replayJson.reported === 1
      && replayJson.results.length === 1 && replayJson.results[0].reported === true
      && replayJson.results[0].replayed === true
      && mock.posts.length === 1
      && replayLedger.entries[state.healthCommandId].outcome === 'REPLAYED'
      && typeof replayLedger.entries[state.healthCommandId].reportedAt === 'string',
    `${output(replay).slice(0, 300)} posts=${mock.posts.length}`);
  const audit = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'COMMAND_SUCCEEDED' and target_id = '${state.healthCommandId}'`));
  t.check('redélivrance et rejeu n’ajoutent aucune écriture d’audit', audit === 1, `count=${audit}`);
});

await t.run('commande SYNC_NOW : rafraîchissement vérifié du bundle et périmètre déclaré', async () => {
  if (!state.installationId) {
    return;
  }
  const issuedSync = await postAs('/control/v1/operator/commands', {
    installationId: state.installationId,
    commandType: 'SYNC_NOW',
    parameters: { scope: 'LICENSE' },
    reason,
  });
  const consumed = await runCli(['commands', '--state-dir', stateDir, '--json']);
  const consumedJson = JSON.parse(consumed.stdout);
  t.check('SYNC_NOW exécuté et rapporté',
    consumed.status === 0 && consumedJson.pulled === 1 && consumedJson.reported === 1
      && consumedJson.results[0].commandId === issuedSync.body.id
      && consumedJson.results[0].commandType === 'SYNC_NOW'
      && consumedJson.results[0].status === 'SUCCEEDED',
    output(consumed).slice(0, 300));
  const detail = await admin.get(`/control/v1/operator/commands/${issuedSync.body.id}`);
  t.check('SYNC_NOW : données scope/LICENSE, NONE, NONE, non utilisable',
    detail.body.status === 'SUCCEEDED'
      && detail.body.result?.data?.scope === 'LICENSE'
      && detail.body.result?.data?.license === 'NONE'
      && detail.body.result?.data?.entitlement === 'NONE'
      && detail.body.result?.data?.usable === false,
    JSON.stringify(detail.body.result));
});

await t.run('commande COLLECT_TELEMETRY et télémétrie autonome : vue opérateur et audit', async () => {
  if (!state.installationId) {
    return;
  }
  const issuedTelemetry = await postAs('/control/v1/operator/commands', {
    installationId: state.installationId,
    commandType: 'COLLECT_TELEMETRY',
    parameters: { includeMetrics: true },
    reason,
  });
  const consumed = await runCli(['commands', '--state-dir', stateDir, '--json']);
  const consumedJson = JSON.parse(consumed.stdout);
  t.check('COLLECT_TELEMETRY exécuté, télémétrie envoyée et rapportée',
    consumed.status === 0 && consumedJson.pulled === 1 && consumedJson.reported === 1
      && consumedJson.results[0].commandId === issuedTelemetry.body.id
      && consumedJson.results[0].status === 'SUCCEEDED',
    output(consumed).slice(0, 300));
  const detail = await admin.get(`/control/v1/operator/commands/${issuedTelemetry.body.id}`);
  t.check('COLLECT_TELEMETRY : données health DEGRADED, sent true, cache présent',
    detail.body.status === 'SUCCEEDED'
      && detail.body.result?.data?.health === 'DEGRADED'
      && detail.body.result?.data?.sent === true
      && detail.body.result?.data?.cache_present === true,
    JSON.stringify(detail.body.result));
  const telemetryView = await admin.get(`/control/v1/operator/instances/${state.instanceId}/telemetry`);
  const row = telemetryView.body.installations?.find((entry) => entry.installationId === state.installationId);
  t.check('vue opérateur : version, santé, métriques et fraîcheur de l’installation',
    telemetryView.status === 200 && row?.telemetry?.appVersion === '1.2.3'
      && row?.telemetry?.health === 'DEGRADED'
      && row?.telemetry?.metrics?.cache_present === 1
      && row?.telemetry?.metrics?.rights_usable === 0
      && row?.freshness === 'FRESH' && row?.installationStatus === 'ACTIVE',
    JSON.stringify(row?.telemetry ?? null).slice(0, 400));
  const afterCommand = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'TELEMETRY_RECEIVED' and target_id = '${state.installationId}'`));
  t.check('audit TELEMETRY_RECEIVED sur l’installation après COLLECT_TELEMETRY',
    afterCommand === 1, `count=${afterCommand}`);
  const standalone = await runCli(['telemetry', '--state-dir', stateDir, '--json']);
  assertNoSecret(output(standalone), 'la sortie de télémétrie');
  const standaloneJson = JSON.parse(standalone.stdout);
  t.check('télémétrie autonome envoyée : santé DEGRADED, cache présent',
    standalone.status === 0 && standaloneJson.ok === true && standaloneJson.health === 'DEGRADED'
      && standaloneJson.usable === false && standaloneJson.cachePresent === true,
    output(standalone).slice(0, 300));
  const afterStandalone = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'TELEMETRY_RECEIVED' and target_id = '${state.installationId}'`));
  t.check('télémétrie autonome : audit TELEMETRY_RECEIVED incrémenté', afterStandalone === 2, `count=${afterStandalone}`);
});

await t.run('commande expirée : non délivrée, expirée côté serveur, jamais exécutée', async () => {
  if (!state.installationId) {
    return;
  }
  const issued = await postAs('/control/v1/operator/commands', {
    installationId: state.installationId,
    commandType: 'HEALTH_CHECK',
    parameters: {},
    expiresAt: new Date(Date.now() + 2000).toISOString(),
    reason,
  });
  state.expiredCommandId = issued.body.id;
  await sleep(3000);
  const consumed = await runCli(['commands', '--state-dir', stateDir, '--json']);
  const consumedJson = JSON.parse(consumed.stdout);
  t.check('commande expirée absente du tirage et du registre local',
    consumed.status === 0 && consumedJson.pulled === 0 && consumedJson.results.length === 0
      && consumedJson.skipped.length === 0
      && !(state.expiredCommandId in readLedger(stateDir).entries),
    output(consumed).slice(0, 300));
  const detail = await admin.get(`/control/v1/operator/commands/${state.expiredCommandId}`);
  t.check('vue opérateur : statut EXPIRED et événement EXPIRED système',
    detail.body.status === 'EXPIRED'
      && (detail.body.events ?? []).some((event) => event.type === 'EXPIRED' && event.actorId === 'system'),
    JSON.stringify(detail.body.events));
  const audit = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'COMMAND_EXPIRED' and target_id = '${state.expiredCommandId}'`));
  t.check('audit COMMAND_EXPIRED pour la commande', audit === 1, `count=${audit}`);
});

await t.run('échec fermé sur commandes forgées : clé, signature, liaison, type, expiration', async () => {
  if (!state.installationId || !mock.server) {
    return;
  }
  const mockDir = join(workDir, 'mock-client');
  const attacker = generateKeyPairSync('ed25519');
  const cases = [];
  const unknownPayload = basePayload();
  cases.push({
    expected: 'COMMAND_KEY_UNKNOWN',
    payload: unknownPayload,
    document: signedCommand(unknownPayload, { keyId: 'lic-unknown', privateKey: attacker.privateKey }),
  });
  const tamperedPayload = basePayload();
  cases.push({
    expected: 'COMMAND_SIGNATURE_INVALID',
    payload: tamperedPayload,
    document: signedCommand(tamperedPayload, { tamper: true }),
  });
  const bindingPayload = basePayload({ targetInstanceId: randomUUID() });
  cases.push({
    expected: 'COMMAND_BINDING_MISMATCH',
    payload: bindingPayload,
    document: signedCommand(bindingPayload),
  });
  const typePayload = basePayload({ commandType: 'EXEC_SHELL' });
  cases.push({
    expected: 'COMMAND_UNKNOWN_TYPE',
    payload: typePayload,
    document: signedCommand(typePayload),
  });
  const expiredPayload = basePayload({
    issuedAt: new Date(Date.now() - 120_000).toISOString(),
    expiresAt: new Date(Date.now() - 60_000).toISOString(),
  });
  cases.push({
    expected: 'COMMAND_EXPIRED',
    payload: expiredPayload,
    document: signedCommand(expiredPayload),
  });
  mock.commands = cases.map((item) => deliveredOf(item.payload, item.document));
  const postsBefore = mock.posts.length;
  const consumed = await runCli(['commands', '--state-dir', mockDir, '--json']);
  const consumedJson = JSON.parse(consumed.stdout);
  const skipped = new Map(consumedJson.skipped.map((entry) => [entry.commandId, entry.code]));
  t.check('cinq commandes forgées refusées avant exécution, aucun rapport ni POST',
    consumed.status === 0 && consumedJson.pulled === 5 && consumedJson.reported === 0
      && consumedJson.results.length === 0 && consumedJson.skipped.length === 5
      && cases.every((item) => skipped.get(item.payload.commandId) === item.expected)
      && mock.posts.length === postsBefore,
    `${JSON.stringify(consumedJson.skipped)} posts=${mock.posts.length - postsBefore}`);
  const ledgerText = readFileSync(join(mockDir, 'commands-ledger.json'), 'utf8');
  const ledger = JSON.parse(ledgerText);
  t.check('aucune trace d’exécution des commandes forgées dans le registre local',
    cases.every((item) => !(item.payload.commandId in ledger.entries))
      && !ledgerText.includes('EXEC_SHELL'),
    ledgerText.slice(0, 200));
});

await t.run('révocation : commandes et télémétrie refusées, cache purgé', async () => {
  if (!state.installationId) {
    return;
  }
  await postAs(`/control/v1/operator/installations/${state.installationId}/revoke`, { reason });
  const refused = await runCli(['commands', '--state-dir', stateDir, '--json']);
  const refusedJson = JSON.parse(refused.stdout);
  t.check('révocation → COMMANDS_REFUSED CC.INSTALLATION_REVOKED, cache purgé',
    refused.status === 3 && refusedJson.ok === false
      && refusedJson.reason === 'CC.INSTALLATION_REVOKED' && refusedJson.status === 403
      && refusedJson.purged === true
      && !existsSync(join(stateDir, 'runtime-cache.json')),
    output(refused).slice(0, 300));
  const refusedText = output(await runCli(['commands', '--state-dir', stateDir]));
  t.check('sortie texte : COMMANDS_REFUSED code=CC.INSTALLATION_REVOKED purged=true',
    refusedText.includes('COMMANDS_REFUSED code=CC.INSTALLATION_REVOKED status=403 purged=true'),
    refusedText.slice(0, 200));
  const telemetryRefused = await runCli(['telemetry', '--state-dir', stateDir, '--json']);
  const telemetryJson = JSON.parse(telemetryRefused.stdout);
  t.check('télémétrie refusée après révocation, cache déjà purgé',
    telemetryRefused.status === 3 && telemetryJson.ok === false
      && telemetryJson.reason === 'CC.INSTALLATION_REVOKED' && telemetryJson.purged === true
      && !existsSync(join(stateDir, 'runtime-cache.json')),
    output(telemetryRefused).slice(0, 300));
});

await t.run('documentation, contrats et absence d’application aux dépôts clients', async () => {
  const adr = join(root, 'docs', 'adr', 'CC-ADR-038-commandes-telemetrie-client-runtime.md');
  const impact = join(root, 'docs', 'blueprint', 'ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md');
  const runbook = join(root, 'docs', 'runbooks', 'RUNTIME-CLIENT.md');
  const plan = join(root, 'docs', 'PLAN-LOTS.md');
  const risk = join(root, 'docs', 'RISK-REGISTER.md');
  t.check('CC-ADR-038, ADR d’impact, runbook, plan et registre des risques présents',
    [adr, impact, runbook, plan, risk].every((file) => existsSync(file)),
    'document manquant');
  const adrText = existsSync(adr) ? readFileSync(adr, 'utf8') : '';
  t.check('CC-ADR-038 : allowlist, signature, liaison, expiration, idempotence et télémétrie',
    /Accepted/.test(adrText) && /HEALTH_CHECK/.test(adrText) && /SYNC_NOW/.test(adrText)
      && /COLLECT_TELEMETRY/.test(adrText) && /commands-ledger/.test(adrText),
    'ADR L28 incomplet');
  const runbookText = existsSync(runbook) ? readFileSync(runbook, 'utf8') : '';
  t.check('runbook : commandes, télémétrie, registre local et codes de refus',
    /commands --state-dir/.test(runbookText) && /telemetry --state-dir/.test(runbookText)
      && runbookText.includes('commands-ledger.json')
      && runbookText.includes('COMMAND_SIGNATURE_INVALID') && runbookText.includes('COMMAND_UNKNOWN_TYPE')
      && runbookText.includes('COMMAND_EXPIRED') && runbookText.includes('COMMAND_BINDING_MISMATCH'),
    'runbook L28 incomplet');
  const impactText = existsSync(impact) ? readFileSync(impact, 'utf8') : '';
  t.check('ADR d’impact : consommation commandes/télémétrie, toujours non appliqué',
    /non appliqu/i.test(impactText) && /commandes/i.test(impactText) && /télémétrie/i.test(impactText)
      && /authority-pro/.test(impactText) && /legacy/.test(impactText),
    impactText.slice(0, 200));
  const planText = existsSync(plan) ? readFileSync(plan, 'utf8') : '';
  const riskText = existsSync(risk) ? readFileSync(risk, 'utf8') : '';
  t.check('PLAN-LOTS et RISK-REGISTER mentionnent la livraison L28',
    /L28/.test(planText) && /CC-ADR-038/.test(planText)
      && /R-09/.test(riskText) && /L28/.test(riskText),
    'plan ou registre des risques non mis à jour');
  const cliSource = readFileSync(join(root, 'tools', 'runtime-client', 'cc-runtime-client.mjs'), 'utf8');
  const libSource = readFileSync(join(root, 'tools', 'gate6', 'runtime-client.mjs'), 'utf8');
  t.check('client de référence : tirage signé, commandes allowlistées, télémétrie et registre',
    cliSource.includes('/control/v1/installations/current/commands')
      && cliSource.includes('/control/v1/installations/telemetry')
      && cliSource.includes('COMMANDS_PROCESSED') && cliSource.includes('TELEMETRY_SENT')
      && cliSource.includes('COMMAND_SIGNATURE_INVALID') && cliSource.includes('COMMAND_UNKNOWN_TYPE')
      && cliSource.includes('COMMAND_EXPIRED') && cliSource.includes('COMMAND_BINDING_MISMATCH')
      && cliSource.includes('commands-ledger.json')
      && !/exec\(|spawn\(|execSync\(|spawnSync\(/.test(cliSource)
      && libSource.includes('signedPost(') && libSource.includes('signedRequest(method, path'),
    'garde client L28 incomplète');
});

const ok = t.summary('E2E commandes et télémétrie client runtime L28');
mock.server?.close();
server?.stop();
rmSync(workDir, { recursive: true, force: true });
process.exitCode = ok ? 0 : 1;
