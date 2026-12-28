// Preuve L25 / CC-ADR-035 : protection OS/TPM de la clé d'installation,
// client runtime de référence, cache atomique et UX d'enrôlement.
// Base jetable obligatoire (conteneur cc-gate6-pg, port 5441).
// Usage : node tools/gate6/runtime-client-protection-e2e.mjs
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import {
  copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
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
  startBackend,
  totp,
} from './lib.mjs';
import {
  KeyStoreError, detectProvider, protectPrivateKey, unprotectPrivateKey,
} from '../runtime-client/key-store.mjs';

const database = process.env.CC_GATE6_CLIENT_PROTECTION_DATABASE ?? 'authority_cc_gate6_client_protection';
const email = 'client-protection-admin@example.test';
const password = 'Client-Protection-Password-2026!';
const reason = 'Test protection client L25';
const root = resolve(import.meta.dirname, '..', '..');
const cli = join(root, 'tools', 'runtime-client', 'cc-runtime-client.mjs');
const workDir = mkdtempSync(join(tmpdir(), 'cc-client-protection-'));
const stateDir = join(workDir, 'client');
const t = assertions();
const secrets = disposableSecrets();
const state = { base: '', totpSecret: '', customerId: '', instanceId: '', token: '', installationId: '' };

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

let admin;
async function openAdmin() {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': '198.51.100.120' });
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
  const childEnv = { ...process.env, ...env };
  if (token) {
    childEnv.CC_ENROLLMENT_TOKEN = token;
  } else {
    delete childEnv.CC_ENROLLMENT_TOKEN;
  }
  return spawnSync(process.execPath, [cli, ...args], {
    cwd: root,
    env: childEnv,
    encoding: 'utf8',
    timeout: 60_000,
  });
}

function output(result) {
  return `${result.stdout ?? ''}${result.stderr ?? ''}`;
}

function readState() {
  return JSON.parse(readFileSync(join(stateDir, 'client-state.json'), 'utf8'));
}

function assertNoSecret(text, label) {
  t.check(`${label} ne contient ni jeton ni clé privée`,
    !text.includes(state.token) && !/BEGIN (RSA )?PRIVATE KEY/.test(text),
    'secret détecté');
}

console.log(`E2E protection client runtime L25 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8124 });

await t.run('provisionnement et migrations V1–V19 sans migration L25', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V19 appliquées, aucune V20',
    versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19', versions);
});

let server;
await t.run('démarrage du backend', async () => {
  server = await startBackend({ env, label: 'backend protection client' });
  state.base = server.baseUrl;
});

await t.run('politique client exposée par l’API opérateur', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/runtime-client/policy`);
  t.check('politique anonyme refusée → 401', anonymous.status === 401, String(anonymous.status));
  await openAdmin();
  const before = Number(psql(database, 'select count(*) from cc_audit_event'));
  const response = await admin.get('/control/v1/operator/runtime-client/policy');
  const after = Number(psql(database, 'select count(*) from cc_audit_event'));
  const policy = response.body;
  t.check('politique opérateur en lecture seule : version, Ed25519 et OS/TPM',
    response.status === 200 && policy.version === 1 && policy.keyAlgorithm === 'ed25519'
      && policy.keyProtection?.requirement === 'OS_KEYSTORE_OR_TPM'
      && policy.keyProtection?.softwareFallbackAllowed === false
      && policy.keyProtection?.acceptedProviders?.includes('WINDOWS_DPAPI')
      && policy.keyProtection?.acceptedProviders?.includes('TPM2'),
    `${response.status} ${code(policy)}`);
  t.check('politique : cache atomique 0600/0700 sans secret et jeton à usage unique',
    policy.cache?.atomic === true && policy.cache?.fileMode === '0600'
      && policy.cache?.directoryMode === '0700' && policy.cache?.plaintextSecretsAllowed === false
      && policy.enrollment?.tokenSingleUse === true
      && policy.enrollment?.requiresMachineFingerprint === true
      && policy.enrollment?.publicKeyOnly === true,
    JSON.stringify(policy.cache));
  t.check('lecture de politique sans écriture d’audit', before === after, `${before}→${after}`);
});

await t.run('préparation client, instance et jeton d’enrôlement', async () => {
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Protection L25', reason });
  state.customerId = customer.body.id;
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance Protection L25',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceId = instance.body.id;
  const token = await postAs(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  state.token = token.body.token;
  t.check('jeton d’enrôlement émis pour l’instance', /^CCENR-/.test(state.token), 'jeton absent');
});

await t.run('enrôlement outillé : clé protégée par DPAPI et état atomique', async () => {
  if (process.platform !== 'win32') {
    t.check('coffre DPAPI disponible sur cet hôte (preuve Windows)', false, `plateforme ${process.platform}`);
    return;
  }
  const result = runCli([
    'enroll', '--base-url', state.base, '--state-dir', stateDir,
    '--app-version', '1.0.0', '--hostname', 'l25-client', '--json',
  ], { token: state.token });
  const text = output(result);
  assertNoSecret(text, 'la sortie d’enrôlement');
  t.check('enrôlement réussi par le client de référence', result.status === 0 && text.includes('"ok":true'), text.slice(0, 300));
  const outputJson = JSON.parse((result.stdout ?? '').trim());
  state.installationId = outputJson.installationId;
  t.check('sortie : installation, édition, environnement et fournisseur OS',
    /^[0-9a-f-]{36}$/.test(state.installationId) && outputJson.edition === 'pro'
      && outputJson.environment === 'production' && outputJson.keyProtection === 'WINDOWS_DPAPI',
    JSON.stringify(outputJson));
  const stored = readState();
  t.check('état client atomique : clé publique, empreinte et liaison, aucune clé privée',
    stored.installationId === state.installationId && stored.keyProtection?.provider === 'WINDOWS_DPAPI'
      && stored.keyProtection?.blob?.startsWith('installation-key-')
      && stored.publicKey && stored.keyFingerprint
      && !JSON.stringify(stored).match(/BEGIN (RSA )?PRIVATE KEY/),
    JSON.stringify(stored).slice(0, 300));
  const blobPath = join(stateDir, stored.keyProtection.blob);
  const blob = readFileSync(blobPath);
  t.check('blob de clé présent, non PEM, taille non nulle',
    existsSync(blobPath) && blob.length > 0 && !blob.toString('utf8').includes('PRIVATE KEY')
      && statSync(blobPath).size === blob.length,
    `${blob.length} octets`);
  const view = await admin.get(`/control/v1/operator/instances/${state.instanceId}`);
  const installation = view.body.installations?.find((entry) => entry.id === state.installationId);
  t.check('empreinte SHA-256 SPKI visible par l’opérateur et identique au client',
    view.status === 200 && installation?.keyFingerprint === stored.keyFingerprint
      && installation?.status === 'ACTIVE',
    `${installation?.keyFingerprint}/${stored.keyFingerprint}`);
  assertNoSecret(readFileSync(join(stateDir, 'client-state.json'), 'utf8'), 'l’état client');
});

await t.run('gardes d’enrôlement : état existant et jeton invalide', async () => {
  if (!state.installationId) {
    return;
  }
  const replay = runCli(['enroll', '--base-url', state.base, '--state-dir', stateDir], { token: state.token });
  t.check('second enrôlement dans le même état refusé (STATE_EXISTS)',
    replay.status === 2 && output(replay).includes('code=STATE_EXISTS'), output(replay).slice(0, 200));
  const invalidDir = join(workDir, 'invalid-token-client');
  const invalid = runCli(['enroll', '--base-url', state.base, '--state-dir', invalidDir], { token: 'CCENR-INVALID-TOKEN' });
  t.check('jeton invalide refusé, aucun état ni clé conservés',
    invalid.status === 3 && output(invalid).includes('code=ENROLLMENT_REJECTED')
      && !existsSync(join(invalidDir, 'client-state.json'))
      && readdirSync(invalidDir).every((name) => !name.endsWith('.dpapi')),
    output(invalid).slice(0, 200));
});

await t.run('statut avant tirage, tirage vérifié et cache atomique sans secret', async () => {
  if (!state.installationId) {
    return;
  }
  const empty = runCli(['status', '--state-dir', stateDir, '--json']);
  t.check('statut sans cache : MISSING / NO_CACHE',
    empty.status === 0 && JSON.parse(empty.stdout).cachePresent === false
      && JSON.parse(empty.stdout).reason === 'NO_CACHE', output(empty).slice(0, 200));
  const pulled = runCli(['pull', '--state-dir', stateDir, '--json']);
  assertNoSecret(output(pulled), 'la sortie de tirage');
  const pulledJson = JSON.parse(pulled.stdout);
  t.check('bundle accepté, droits licence absents → LICENSE_REQUIRED',
    pulled.status === 0 && pulledJson.ok === true && pulledJson.usable === false
      && pulledJson.rights === 'LICENSE_REQUIRED', output(pulled).slice(0, 200));
  const cachePath = join(stateDir, 'runtime-cache.json');
  t.check('cache présent, atomique et sans clé privée',
    existsSync(cachePath) && readdirSync(stateDir).every((name) => !name.endsWith('.tmp'))
      && !readFileSync(cachePath, 'utf8').match(/BEGIN (RSA )?PRIVATE KEY|CCENR-/),
    'cache manquant ou secret détecté');
  const status = runCli(['status', '--state-dir', stateDir, '--json']);
  const statusJson = JSON.parse(status.stdout);
  t.check('statut hors ligne : cache présent, raison LICENSE_REQUIRED',
    status.status === 0 && statusJson.cachePresent === true && statusJson.usable === false
      && statusJson.reason === 'LICENSE_REQUIRED', output(status).slice(0, 200));
  t.check('empreinte et fournisseur visibles par la commande fingerprint',
    output(runCli(['fingerprint', '--state-dir', stateDir])).includes('protection=WINDOWS_DPAPI'),
    output(runCli(['fingerprint', '--state-dir', stateDir])).slice(0, 200));
});

await t.run('échec fermé si le coffre ou le blob est altéré', async () => {
  if (!state.installationId) {
    return;
  }
  const stored = readState();
  const blobPath = join(stateDir, stored.keyProtection.blob);
  const backup = join(workDir, 'blob-backup.dpapi');
  copyFileSync(blobPath, backup);
  rmSync(blobPath);
  const missing = runCli(['pull', '--state-dir', stateDir]);
  t.check('blob absent → arrêt fail-closed KEY_BLOB_MISSING',
    missing.status === 3 && output(missing).includes('code=KEY_BLOB_MISSING'), output(missing).slice(0, 200));
  copyFileSync(backup, blobPath);
  const bytes = readFileSync(blobPath);
  bytes[bytes.length - 1] ^= 0xff;
  writeFileSync(blobPath, bytes);
  const tampered = runCli(['pull', '--state-dir', stateDir]);
  t.check('blob altéré → arrêt fail-closed KEY_UNPROTECT_FAILED',
    tampered.status === 3 && output(tampered).includes('code=KEY_UNPROTECT_FAILED'), output(tampered).slice(0, 200));
  copyFileSync(backup, blobPath);
  const restored = runCli(['pull', '--state-dir', stateDir]);
  t.check('blob restauré → tirage à nouveau accepté', restored.status === 0, output(restored).slice(0, 200));
});

await t.run('révocation : cache purgé par le client outillé', async () => {
  if (!state.installationId) {
    return;
  }
  await postAs(`/control/v1/operator/installations/${state.installationId}/revoke`, { reason });
  const refused = runCli(['pull', '--state-dir', stateDir, '--json']);
  const refusedJson = JSON.parse(refused.stdout);
  t.check('révocation → RUNTIME_REFUSED CC.INSTALLATION_REVOKED et cache purgé',
    refused.status === 3 && refusedJson.ok === false
      && refusedJson.reason === 'CC.INSTALLATION_REVOKED' && refusedJson.purged === true
      && !existsSync(join(stateDir, 'runtime-cache.json')),
    output(refused).slice(0, 300));
  const status = JSON.parse(runCli(['status', '--state-dir', stateDir, '--json']).stdout);
  t.check('après purge : statut cache MISSING / NO_CACHE',
    status.cachePresent === false && status.reason === 'NO_CACHE', JSON.stringify(status));
  const audit = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'INSTALLATION_REVOKED' and target_id = '${state.installationId}'`));
  t.check('audit INSTALLATION_REVOKED unique', audit === 1, `count=${audit}`);
});

await t.run('réponse d’enrôlement et politique client liées', async () => {
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Policy L25', reason });
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: customer.body.id,
    name: 'Instance Policy L25',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  const token = await postAs(`/control/v1/operator/instances/${instance.body.id}/enrollment-tokens`, { reason });
  const { generateInstallationKeys } = await import('./runtime-client.mjs');
  const enrolled = await enroll(state.base, token.body.token, generateInstallationKeys());
  const policy = enrolled.body.clientPolicy;
  t.check('réponse d’enrôlement : clientPolicy OS/TPM, cache atomique, jeton unique',
    enrolled.status === 201 && policy?.version === 1
      && policy.keyProtection?.requirement === 'OS_KEYSTORE_OR_TPM'
      && policy.keyProtection?.acceptedProviders?.includes('TPM2')
      && policy.cache?.atomic === true && policy.cache?.plaintextSecretsAllowed === false
      && policy.enrollment?.tokenSingleUse === true,
    `${enrolled.status} ${code(enrolled.body)}`);
  t.check('réponse d’enrôlement sans clé privée',
    !/privateKey|private_key|BEGIN PRIVATE KEY/i.test(JSON.stringify(enrolled.body)),
    'matériel privé détecté');
});

await t.run('coffres non-Windows : chemins exercés sans coffre réel', async () => {
  const { generateInstallationKeys } = await import('./runtime-client.mjs');
  const pem = generateInstallationKeys().privateKey.export({ type: 'pkcs8', format: 'pem' });
  const secretsStore = new Map();
  const seen = [];
  function fakeSecretTool(command, args, options = {}) {
    seen.push({ command, args, input: options.input });
    if (command === 'sh') {
      return { status: 0, stdout: '/usr/bin/secret-tool\n', stderr: '' };
    }
    if (command !== 'secret-tool') {
      return { status: 1, stdout: '', stderr: '' };
    }
    const account = args[args.indexOf('account') + 1];
    if (args[0] === 'store') {
      if (!options.input?.includes('BEGIN PRIVATE KEY')) {
        return { status: 2, stdout: '', stderr: '' };
      }
      secretsStore.set(account, options.input);
      return { status: 0, stdout: '', stderr: '' };
    }
    if (args[0] === 'lookup') {
      return secretsStore.has(account)
        ? { status: 0, stdout: secretsStore.get(account), stderr: '' }
        : { status: 1, stdout: '', stderr: '' };
    }
    if (args[0] === 'clear') {
      secretsStore.delete(account);
      return { status: 0, stdout: '', stderr: '' };
    }
    return { status: 1, stdout: '', stderr: '' };
  }

  t.check('Linux : détection du Secret Service et absence de repli si secret-tool manque',
    detectProvider({ platform: 'linux', runner: fakeSecretTool }).provider === 'LINUX_SECRET_SERVICE'
      && detectProvider({ platform: 'linux', runner: () => ({ status: 1, stdout: '', stderr: '' }) }).reason === 'SECRET_SERVICE_UNAVAILABLE',
    'détection Linux incorrecte');
  t.check('macOS : Keychain natif requis, aucun repli CLI',
    detectProvider({ platform: 'darwin' }).reason === 'KEYCHAIN_NATIVE_ADAPTER_REQUIRED',
    'macOS ne signale pas l’adaptateur natif');
  t.check('plateforme inconnue : coffre refusé',
    detectProvider({ platform: 'freebsd' }).reason === 'UNSUPPORTED_PLATFORM',
    'plateforme inconnue acceptée');

  const linuxDir = join(workDir, 'linux-client');
  mkdirSync(linuxDir, { recursive: true, mode: 0o700 });
  const descriptor = protectPrivateKey(pem, {
    provider: 'linux-secret-service', stateDir: linuxDir, runner: fakeSecretTool, platform: 'linux',
  });
  const storeCall = seen.find((entry) => entry.command === 'secret-tool' && entry.args[0] === 'store');
  t.check('Linux : clé remise à secret-tool par stdin, jamais en argument',
    descriptor.provider === 'LINUX_SECRET_SERVICE' && storeCall?.input?.includes('BEGIN PRIVATE KEY')
      && !storeCall.args.join(' ').includes('BEGIN PRIVATE KEY')
      && readdirSync(linuxDir).length === 0,
    JSON.stringify(descriptor));
  const restored = unprotectPrivateKey(descriptor, { stateDir: linuxDir, runner: fakeSecretTool });
  t.check('Linux : aller-retour Secret Service restitue la même clé', restored === pem, 'clé restituée différente');
  t.check('Linux : compte inconnu → échec fermé',
    (() => {
      try {
        unprotectPrivateKey({ ...descriptor, account: 'inconnu' }, { stateDir: linuxDir, runner: fakeSecretTool });
        return false;
      } catch (error) {
        return error instanceof KeyStoreError && error.code === 'KEY_UNPROTECT_FAILED';
      }
    })(),
    'compte inconnu non refusé');

  function refusal(provider) {
    try {
      protectPrivateKey(pem, { provider, stateDir: linuxDir, runner: fakeSecretTool, platform: 'linux' });
      return null;
    } catch (error) {
      return error instanceof KeyStoreError ? error.code : 'AUTRE';
    }
  }
  t.check('macOS et TPM2 : refus explicite d’adaptateur natif, aucun fichier de clé',
    refusal('macos-keychain') === 'KEYCHAIN_NATIVE_ADAPTER_REQUIRED'
      && refusal('tpm2') === 'TPM_ADAPTER_REQUIRED'
      && readdirSync(linuxDir).length === 0,
    `${refusal('macos-keychain')}/${refusal('tpm2')}`);
});

await t.run('documentation, contrat et absence d’application aux dépôts clients', async () => {
  const adr = join(root, 'docs', 'adr', 'CC-ADR-035-protection-cle-client-runtime.md');
  const impact = join(root, 'docs', 'blueprint', 'ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md');
  const runbook = join(root, 'docs', 'runbooks', 'RUNTIME-CLIENT.md');
  t.check('CC-ADR-035, ADR d’impact et runbook présents',
    existsSync(adr) && existsSync(impact) && existsSync(runbook),
    'document manquant');
  const impactText = existsSync(impact) ? readFileSync(impact, 'utf8') : '';
  t.check('ADR d’impact marqué non appliqué pour authority-pro et legacy',
    /non appliqu/i.test(impactText) && /authority-pro/.test(impactText) && /legacy/.test(impactText)
      && /aucun fichier/i.test(impactText),
    impactText.slice(0, 200));
  const keyStore = readFileSync(join(root, 'tools', 'runtime-client', 'key-store.mjs'), 'utf8');
  t.check('coffre de référence : DPAPI, Secret Service, refus des replis et adaptateurs natifs',
    keyStore.includes('WINDOWS_DPAPI') && keyStore.includes('LINUX_SECRET_SERVICE')
      && keyStore.includes('KEY_PROTECTION_UNAVAILABLE') && keyStore.includes('TPM_ADAPTER_REQUIRED')
      && !/writeFileSync\([^)]*private/i.test(keyStore),
    'garde de coffre incomplète');
  const instances = readFileSync(join(root, 'frontend', 'src', 'app', 'pages', 'instances-page.ts'), 'utf8');
  t.check('console Instances : carte de politique client runtime',
    instances.includes('Client runtime — protection de clé')
      && instances.includes('runtimeClientPolicy()'),
    'carte console absente');
});

const ok = t.summary('E2E protection client runtime L25');
server?.stop();
rmSync(workDir, { recursive: true, force: true });
process.exitCode = ok ? 0 : 1;
