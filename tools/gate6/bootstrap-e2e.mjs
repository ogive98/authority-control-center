// Test de bout en bout L16 / CC-ADR-026 : bundle signé de démarrage automatique
// GET /control/v1/installations/current/bootstrap (authentification agent signée,
// liaison identité/document, refus, refus persistés, rotation de clé, politique
// de fraîcheur/cache hors ligne). Base jetable obligatoire (conteneur cc-gate6-pg).
// Usage : node tools/gate6/bootstrap-e2e.mjs
import { createHash, createPublicKey, randomUUID, sign, verify } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import {
  agentKeys,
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

const database = process.env.CC_GATE6_BOOTSTRAP_DATABASE ?? 'authority_cc_gate6_bootstrap';
const email = 'bootstrap-admin@example.test';
const password = 'Bootstrap-Admin-Password-2026!';
const reason = 'Test bootstrap runtime L16';
const bootstrapPath = '/control/v1/installations/current/bootstrap';

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '', totpSecret: '', customerId: '', instanceId: '', installationId: '', keys: null,
  licenseId: '', entitlementId: '', activeKeyId: '', activePublicKey: '',
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function canonicalJson(value) {
  if (Array.isArray(value)) {
    return `[${value.map(canonicalJson).join(',')}]`;
  }
  if (value && typeof value === 'object') {
    return `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonicalJson(value[key])}`).join(',')}}`;
  }
  return JSON.stringify(value);
}

function sha256Hex(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

function payloadHash(document) {
  return sha256Hex(canonicalJson(document.payload));
}

function publicKeyFromSpki(publicKeyBase64) {
  return createPublicKey({ key: Buffer.from(publicKeyBase64, 'base64'), format: 'der', type: 'spki' });
}

function verifyEnvelope(document, publicKeyBase64) {
  return verify(
    null,
    Buffer.from(canonicalJson(document.payload), 'utf8'),
    publicKeyFromSpki(publicKeyBase64),
    Buffer.from(document.signature, 'base64url'),
  );
}

function signedGet() {
  const timestamp = Date.now();
  const message = `GET\n${bootstrapPath}\n${timestamp}\n${sha256Hex('')}`;
  const signature = sign(null, Buffer.from(message, 'utf8'), state.keys.privateKey).toString('base64');
  return fetch(`${state.base}${bootstrapPath}`, {
    method: 'GET',
    headers: {
      'X-Installation-Id': state.installationId,
      'X-Request-Timestamp': String(timestamp),
      'X-Request-Signature': signature,
    },
  });
}

async function bootstrapRaw() {
  const response = await signedGet();
  const text = await response.text();
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    body = {};
  }
  return { status: response.status, headers: response.headers, text, body };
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

async function getJson(path) {
  const response = await admin.get(path);
  if (response.status !== 200) {
    throw new Error(`${path} → ${response.status} ${code(response.body)}`);
  }
  return response.body;
}

function auditCount(action, targetId, filter = '') {
  return Number(psql(database,
    `select count(*) from cc_audit_event where action = '${action}' and target_id = '${targetId}'${filter}`));
}

console.log(`E2E bootstrap runtime L16 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8109 });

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
  server = await startBackend({ env, label: 'backend bootstrap' });
  state.base = server.baseUrl;
});

await t.run('préparation client, instance et installation enrôlée', async () => {
  await openAdmin('198.51.100.90');
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Bootstrap L16', reason });
  state.customerId = customer.body.id;
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance Bootstrap L16',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceId = instance.body.id;
  const token = await postAs(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  state.keys = agentKeys();
  const enrolled = await enroll(state.base, token.body.token, state.keys);
  state.installationId = enrolled.body.installationId ?? '';
  t.check('installation enrôlée et instance activée',
    [200, 201].includes(enrolled.status) && /^[0-9a-f-]{36}$/.test(state.installationId)
      && psql(database, `select status from cc_managed_instance where id = '${state.instanceId}'`) === 'ACTIVE',
    `${enrolled.status} ${code(enrolled.body)}`);
});

await t.run('bootstrap initial sans licence ni entitlement', async () => {
  const res = await bootstrapRaw();
  t.check('réponse 200 et Cache-Control no-store',
    res.status === 200 && res.headers.get('cache-control') === 'no-store',
    `${res.status} ${res.headers.get('cache-control')}`);
  const body = res.body;
  t.check('identité liée : installation, instance, client ACTIVE',
    body.installation?.id === state.installationId
      && body.installation?.instanceId === state.instanceId
      && body.installation?.status === 'ACTIVE'
      && body.installation?.appVersion === '1.0.0'
      && body.installation?.platform === 'WINDOWS'
      && body.installation?.hostname === 'gate6-host'
      && body.instance?.id === state.instanceId
      && body.instance?.customerId === state.customerId
      && body.instance?.status === 'ACTIVE'
      && body.instance?.edition === 'pro'
      && body.instance?.environment === 'production'
      && body.customer?.id === state.customerId
      && body.customer?.name === 'Client Bootstrap L16',
    JSON.stringify({ installation: body.installation, instance: body.instance, customer: body.customer }));
  t.check('champs nuls présents explicitement dans la réponse',
    Object.hasOwn(body.installation ?? {}, 'lastSeenAt') && body.installation.lastSeenAt === null
      && Object.hasOwn(body.installation ?? {}, 'lastHealth') && body.installation.lastHealth === null
      && Object.hasOwn(body.instance ?? {}, 'tenantId') && body.instance.tenantId === null
      && Object.hasOwn(body.license ?? {}, 'document') && body.license.document === null
      && Object.hasOwn(body.entitlement ?? {}, 'assignmentId') && body.entitlement.assignmentId === null
      && Object.hasOwn(body.entitlement ?? {}, 'document') && body.entitlement.document === null,
    JSON.stringify({ installation: body.installation, license: body.license, entitlement: body.entitlement }));
  t.check('états NONE sans document',
    body.license?.state === 'NONE' && body.entitlement?.state === 'NONE',
    `${body.license?.state}/${body.entitlement?.state}`);
  const payload = body.bundle?.payload ?? {};
  t.check('payload signé sans hash de document absent',
    !Object.hasOwn(payload, 'licenseDocumentHash') && !Object.hasOwn(payload, 'entitlementDocumentHash')
      && payload.licenseState === 'NONE' && payload.entitlementState === 'NONE',
    JSON.stringify(Object.keys(payload)));
  t.check('payload lié à installation, instance, client et édition',
    payload.bundleVersion === 1 && payload.issuer === 'authority-control-center'
      && payload.installationId === state.installationId
      && payload.instanceId === state.instanceId
      && payload.customerId === state.customerId
      && payload.edition === 'pro' && payload.environment === 'production',
    JSON.stringify(payload));
  t.check('fenêtres par défaut : rafraîchissement 15 min, cache hors ligne 24 h',
    Date.parse(payload.refreshAfter) - Date.parse(payload.issuedAt) === 15 * 60_000
      && Date.parse(payload.offlineCacheUntil) - Date.parse(payload.issuedAt) === 24 * 60 * 60_000
      && body.serverTime === payload.issuedAt,
    `${payload.issuedAt} / ${payload.refreshAfter} / ${payload.offlineCacheUntil}`);
  const key = await (await fetch(`${state.base}/control/v1/keys/license`)).json();
  state.activeKeyId = key.keyId;
  state.activePublicKey = key.publicKey;
  t.check('clé publique de signature exposée et cohérente',
    body.signing?.algorithm === 'ed25519' && body.signing?.keyId === key.keyId
      && body.signing?.publicKey === key.publicKey && body.bundle?.keyId === key.keyId
      && body.bundle?.alg === 'ed25519' && body.bundle?.v === 1,
    JSON.stringify({ signing: body.signing, keyId: key.keyId, bundleKeyId: body.bundle?.keyId }));
  t.check('signature Ed25519 du bundle vérifiée avec la clé publiée',
    typeof body.bundle?.signature === 'string' && verifyEnvelope(body.bundle, key.publicKey),
    'signature de bundle invalide');
  t.check('aucun secret privé dans la réponse',
    !/privateKey|private_key|secret|masterKey/i.test(res.text), 'motif secret détecté');
  const audit = psql(database,
    "select (metadata->>'licenseState') || '/' || (metadata->>'entitlementState') || '/' || (metadata->>'keyId') from cc_audit_event "
      + `where action = 'RUNTIME_BOOTSTRAP_PULLED' and target_id = '${state.installationId}' order by sequence desc limit 1`);
  t.check('audit RUNTIME_BOOTSTRAP_PULLED avec métadonnées',
    audit === `NONE/NONE/${key.keyId}`, audit);
});

await t.run('authentification agent refusée', async () => {
  const noHeaders = await fetch(`${state.base}${bootstrapPath}`);
  const noBody = await noHeaders.json().catch(() => ({}));
  t.check('en-têtes absents → 403 CC.SIGNATURE_INVALID',
    noHeaders.status === 403 && noBody.code === 'CC.SIGNATURE_INVALID', `${noHeaders.status} ${code(noBody)}`);
  const forged = await signedAgentRequest(state.base, state.installationId, agentKeys(), 'GET', bootstrapPath);
  t.check('signature d’une autre clé → 403 CC.SIGNATURE_INVALID',
    forged.status === 403 && forged.body.code === 'CC.SIGNATURE_INVALID', `${forged.status} ${code(forged.body)}`);
  const stale = await signedAgentRequest(state.base, state.installationId, state.keys, 'GET', bootstrapPath,
    undefined, Date.now() - 10 * 60_000);
  t.check('horodatage hors fenêtre → 403 CC.SIGNATURE_TIMESTAMP_SKEW',
    stale.status === 403 && stale.body.code === 'CC.SIGNATURE_TIMESTAMP_SKEW', `${stale.status} ${code(stale.body)}`);
  const unknown = await signedAgentRequest(state.base, randomUUID(), state.keys, 'GET', bootstrapPath);
  t.check('installation inconnue → 403 CC.INSTALLATION_UNKNOWN',
    unknown.status === 403 && unknown.body.code === 'CC.INSTALLATION_UNKNOWN', `${unknown.status} ${code(unknown.body)}`);
});

await t.run('licence et entitlement actifs liés par hash et signature', async () => {
  const license = await postAs('/control/v1/operator/licenses', {
    instanceId: state.instanceId,
    plan: 'pro',
    expiresAt: new Date(Date.now() + 30 * 86_400_000).toISOString(),
    graceDays: 0,
    reason,
  });
  state.licenseId = license.body.id;
  const entitlement = await postAs('/control/v1/operator/entitlements', {
    instanceId: state.instanceId,
    modules: ['core', 'portal'],
    limits: { users: 100 },
    expiresAt: new Date(Date.now() + 30 * 86_400_000).toISOString(),
    reason,
  });
  state.entitlementId = entitlement.body.id;
  const res = await bootstrapRaw();
  const body = res.body;
  const payload = body.bundle?.payload ?? {};
  t.check('réponse 200, licence et entitlement ACTIVE',
    res.status === 200 && body.license?.state === 'ACTIVE' && body.entitlement?.state === 'ACTIVE'
      && body.entitlement?.assignmentId === state.entitlementId,
    `${res.status} ${body.license?.state}/${body.entitlement?.state}`);
  t.check('documents signés présents et signés par la clé active',
    typeof body.license?.document?.signature === 'string'
      && typeof body.entitlement?.document?.signature === 'string'
      && verifyEnvelope(body.license.document, state.activePublicKey)
      && verifyEnvelope(body.entitlement.document, state.activePublicKey),
    'signature de document invalide');
  t.check('hash SHA-256 canonique des documents lié dans le payload signé',
    payload.licenseState === 'ACTIVE' && payload.entitlementState === 'ACTIVE'
      && payload.licenseDocumentHash === payloadHash(body.license.document)
      && payload.entitlementDocumentHash === payloadHash(body.entitlement.document),
    `${payload.licenseDocumentHash} / ${payload.entitlementDocumentHash}`);
  t.check('bundle toujours vérifiable et Cache-Control no-store',
    verifyEnvelope(body.bundle, state.activePublicKey) && res.headers.get('cache-control') === 'no-store');
  const audit = psql(database,
    "select (metadata->>'licenseState') || '/' || (metadata->>'entitlementState') || '/' || (metadata->>'edition') from cc_audit_event "
      + `where action = 'RUNTIME_BOOTSTRAP_PULLED' and target_id = '${state.installationId}' order by sequence desc limit 1`);
  t.check('audit de succès ACTIVE/ACTIVE/pro',
    audit === 'ACTIVE/ACTIVE/pro', audit);
});

let clampEnv = null;
await t.run('plafonnement de refreshAfter par offlineCacheUntil', async () => {
  server.stop();
  clampEnv = backendEnv({
    database,
    secrets,
    port: 8109,
    extra: { CC_RUNTIME_BOOTSTRAP_REFRESH_AFTER: 'PT48H', CC_RUNTIME_BOOTSTRAP_OFFLINE_TTL: 'PT1H' },
  });
  server = await startBackend({ env: clampEnv, label: 'backend bootstrap plafond' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.91');
  const res = await bootstrapRaw();
  const payload = res.body.bundle?.payload ?? {};
  t.check('refreshAfter plafonné à offlineCacheUntil (1 h)',
    res.status === 200
      && payload.refreshAfter === payload.offlineCacheUntil
      && Date.parse(payload.offlineCacheUntil) - Date.parse(payload.issuedAt) === 3_600_000,
    JSON.stringify({ issuedAt: payload.issuedAt, refreshAfter: payload.refreshAfter, offlineCacheUntil: payload.offlineCacheUntil }));
});

await t.run('rotation de clé de signature', async () => {
  const previous = await bootstrapRaw();
  const oldKeyId = state.activeKeyId;
  const oldPublicKey = state.activePublicKey;
  const rotated = await postAs('/control/v1/operator/signing-keys/rotate', { reason });
  t.check('rotation → nouvelle clé ACTIVE, ancienne retirée',
    rotated.status === 200 && rotated.body.previousKeyId === oldKeyId
      && rotated.body.newKeyId !== oldKeyId && rotated.body.status === 'ACTIVE',
    `${rotated.status} ${code(rotated.body)}`);
  const res = await bootstrapRaw();
  const body = res.body;
  const history = await getJson('/control/v1/keys/history');
  const oldEntry = history.find((entry) => entry.keyId === oldKeyId);
  const newKey = await (await fetch(`${state.base}/control/v1/keys/license`)).json();
  state.activeKeyId = newKey.keyId;
  state.activePublicKey = newKey.publicKey;
  t.check('bundle signé par la nouvelle clé active',
    res.status === 200 && body.signing?.keyId === newKey.keyId && body.bundle?.keyId === newKey.keyId
      && verifyEnvelope(body.bundle, newKey.publicKey),
    `${body.signing?.keyId} / ${body.bundle?.keyId}`);
  t.check('ancienne clé conservée RETIRED dans l’historique, ancien bundle toujours vérifiable',
    oldEntry?.status === 'RETIRED' && oldEntry?.publicKey === oldPublicKey
      && verifyEnvelope(previous.body.bundle, oldEntry.publicKey),
    JSON.stringify(oldEntry));
});

await t.run('révocation licence puis entitlement : états et documents retirés', async () => {
  await postAs(`/control/v1/operator/licenses/${state.licenseId}/revoke`, { reason });
  const afterLicense = await bootstrapRaw();
  const payloadLicense = afterLicense.body.bundle?.payload ?? {};
  t.check('licence révoquée : état REVOKED, document null, hash omis',
    afterLicense.status === 200 && afterLicense.body.license?.state === 'REVOKED'
      && afterLicense.body.license?.document === null
      && !Object.hasOwn(payloadLicense, 'licenseDocumentHash')
      && payloadLicense.entitlementState === 'ACTIVE'
      && Object.hasOwn(payloadLicense, 'entitlementDocumentHash')
      && afterLicense.body.entitlement?.document !== null,
    `${afterLicense.status} ${afterLicense.body.license?.state}`);
  await postAs(`/control/v1/operator/entitlements/${state.entitlementId}/revoke`, { reason });
  const afterEntitlement = await bootstrapRaw();
  const payloadEntitlement = afterEntitlement.body.bundle?.payload ?? {};
  t.check('entitlement révoqué : état NONE, affectation et document nuls, hash omis',
    afterEntitlement.status === 200 && afterEntitlement.body.entitlement?.state === 'NONE'
      && afterEntitlement.body.entitlement?.document === null
      && afterEntitlement.body.entitlement?.assignmentId === null
      && !Object.hasOwn(payloadEntitlement, 'entitlementDocumentHash')
      && payloadEntitlement.licenseState === 'REVOKED'
      && !Object.hasOwn(payloadEntitlement, 'licenseDocumentHash'),
    `${afterEntitlement.status} ${afterEntitlement.body.entitlement?.state}/${afterEntitlement.body.entitlement?.assignmentId}`);
});

await t.run('instance désactivée : refus CC.INSTANCE_INACTIVE persisté', async () => {
  await postAs(`/control/v1/operator/instances/${state.instanceId}/status`, { status: 'DISABLED', reason });
  const before = auditCount('RUNTIME_BOOTSTRAP_REFUSED', state.installationId,
    " and metadata->>'reason' = 'INSTANCE_INACTIVE'");
  const res = await bootstrapRaw();
  const after = auditCount('RUNTIME_BOOTSTRAP_REFUSED', state.installationId,
    " and metadata->>'reason' = 'INSTANCE_INACTIVE'");
  t.check('instance DISABLED → 403 CC.INSTANCE_INACTIVE',
    res.status === 403 && res.body.code === 'CC.INSTANCE_INACTIVE', `${res.status} ${code(res.body)}`);
  t.check('refus journalisé RUNTIME_BOOTSTRAP_REFUSED (INSTANCE_INACTIVE)',
    after === before + 1, `${before} → ${after}`);
  await postAs(`/control/v1/operator/instances/${state.instanceId}/status`, { status: 'ACTIVE', reason });
  const reenabled = await bootstrapRaw();
  t.check('instance réactivée → bootstrap 200',
    reenabled.status === 200 && reenabled.body.instance?.status === 'ACTIVE', `${reenabled.status}`);
});

await t.run('client désactivé : refus CC.CUSTOMER_INACTIVE persisté', async () => {
  await postAs(`/control/v1/operator/customers/${state.customerId}/status`, { status: 'DISABLED', reason });
  const before = auditCount('RUNTIME_BOOTSTRAP_REFUSED', state.installationId,
    " and metadata->>'reason' = 'CUSTOMER_INACTIVE'");
  const res = await bootstrapRaw();
  const after = auditCount('RUNTIME_BOOTSTRAP_REFUSED', state.installationId,
    " and metadata->>'reason' = 'CUSTOMER_INACTIVE'");
  t.check('client DISABLED → 403 CC.CUSTOMER_INACTIVE',
    res.status === 403 && res.body.code === 'CC.CUSTOMER_INACTIVE', `${res.status} ${code(res.body)}`);
  t.check('refus journalisé RUNTIME_BOOTSTRAP_REFUSED (CUSTOMER_INACTIVE)',
    after === before + 1, `${before} → ${after}`);
  await postAs(`/control/v1/operator/customers/${state.customerId}/status`, { status: 'ACTIVE', reason });
  const reenabled = await bootstrapRaw();
  t.check('client réactivé → bootstrap 200',
    reenabled.status === 200 && reenabled.body.customer?.id === state.customerId, `${reenabled.status}`);
});

await t.run('installation révoquée et chaîne d’audit', async () => {
  await postAs(`/control/v1/operator/installations/${state.installationId}/revoke`, { reason });
  const before = auditCount('INSTALLATION_AUTH_REJECTED', state.installationId,
    " and metadata->>'reason' = 'REVOKED'");
  const res = await bootstrapRaw();
  const after = auditCount('INSTALLATION_AUTH_REJECTED', state.installationId,
    " and metadata->>'reason' = 'REVOKED'");
  t.check('installation révoquée → 403 CC.INSTALLATION_REVOKED',
    res.status === 403 && res.body.code === 'CC.INSTALLATION_REVOKED', `${res.status} ${code(res.body)}`);
  t.check('refus d’authentification journalisé INSTALLATION_AUTH_REJECTED (REVOKED)',
    after === before + 1, `${before} → ${after}`);
  const events = psql(database, 'select count(*) from cc_audit_event');
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env, encoding: 'utf8' });
  const chainOutput = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check('chaîne d’audit valide',
    chain.status === 0 && chainOutput.includes('AUDIT_CHAIN_OK') && chainOutput.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`);
});

const ok = t.summary('E2E bootstrap runtime L16');
server?.stop();
process.exit(ok ? 0 : 1);
