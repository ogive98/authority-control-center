// Preuve E2E L22 / CC-ADR-032 : coffre de secrets —
// références opaques file:/env:, statut ADMIN sans révélation de secret, rotation en ligne
// des clés MFA / défi MFA / maître de signature (fichier atomique, rechiffrement, audit
// empreintes uniquement, idempotence, rejeu, conflit), invalidation des défis MFA,
// signature Ed25519 toujours exploitable, refus des providers lecture seule, garde-fou
// de production CC_SECRET_REQUIRE_OPAQUE, persistance après redémarrage.
// Usage : node tools/gate6/secret-vault-e2e.mjs
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  jarPath,
  openSession,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  startBackendExpectingFailure,
  totp,
} from './lib.mjs';
import { verifyAnchors } from './audit-anchor-verify.mjs';

const database = process.env.CC_GATE6_SECRET_DATABASE ?? 'authority_cc_gate6_secrets';
const port = 8115;
const email = 'vault-admin@example.test';
const password = 'Vault-Admin-Password-2026!';
const opEmail = 'vault-operator@example.test';
const opPassword = 'Vault-Operator-Temp-2026!';
const opNewPassword = 'Vault-Operator-Final-2026!';
const reason = 'Test rotation coffre secrets L22';

const t = assertions();
const initialSecrets = disposableSecrets();
const secretDir = join(tmpdir(), 'cc-gate6', 'secret-vault-' + process.pid);
rmSync(secretDir, { recursive: true, force: true });
mkdirSync(secretDir, { recursive: true });
const mfaPath = join(secretDir, 'mfa.key');
const challengePath = join(secretDir, 'challenge.key');
const masterPath = join(secretDir, 'signing-master.key');
writeFileSync(mfaPath, initialSecrets.mfaKey + '\n', 'utf8');
writeFileSync(challengePath, initialSecrets.challengeSecret + '\n', 'utf8');
writeFileSync(masterPath, initialSecrets.masterKey + '\n', 'utf8');
const sensitive = [initialSecrets.mfaKey, initialSecrets.challengeSecret, initialSecrets.masterKey];
const outputs = [];

function fingerprint(value) {
  return createHash('sha256').update(value, 'utf8').digest('hex').slice(0, 16);
}

function fileSecret(path) {
  return readFileSync(path, 'utf8').trim();
}

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function countWhere(table, where) {
  return Number(psql(database, `select count(*) from ${table} where ${where}`));
}

const state = {
  base: '',
  totpSecret: '',
  adminId: '',
  opTotpSecret: '',
  anchor1: null,
  anchor2: null,
  anchor3: null,
  keysBefore: [],
  keysAfter: [],
  initialFingerprints: {},
  mfaFp: '',
  challengeFp: '',
  masterFp: '',
  mfaRotateKey: randomUUID(),
  challengeRotateKey: randomUUID(),
  signingRotateKey: randomUUID(),
  sealKey: randomUUID(),
  mfaOperationId: '',
  mfaNewSecret: '',
  challengeNewSecret: '',
  masterNewSecret: '',
  activeCipherBefore: '',
};

let admin;
async function openAdmin(ipAddress = '198.51.100.190') {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': ipAddress });
  return admin;
}

async function getJson(path, client = admin) {
  const response = await client.get(path);
  if (response.status !== 200) {
    throw new Error(`${path} → ${response.status} ${code(response.body)}`);
  }
  return response.body;
}

async function rotateSecret(name, idempotencyKey, stepUpCode = totp(state.totpSecret)) {
  return admin.post(`/control/v1/operator/secret-vault/secrets/${name}/rotate`, { reason }, {
    stepUpCode,
    idempotencyKey,
  });
}

const baseExtra = {
  CC_AUTH_RATE_LIMIT: '1000',
  CC_RETENTION_PURGE_INITIAL_DELAY_MS: '3600000',
  CC_AUDIT_ANCHOR_ENABLED: 'true',
  CC_AUDIT_ANCHOR_INTERVAL_MS: '3600000',
  CC_AUDIT_ANCHOR_INITIAL_DELAY_MS: '3600000',
  CC_MFA_ENCRYPTION_KEY: `file:${mfaPath}`,
  CC_MFA_CHALLENGE_SECRET: `file:${challengePath}`,
  CC_SIGNING_MASTER_KEY: `file:${masterPath}`,
};
const primaryEnv = backendEnv({ database, secrets: initialSecrets, port, extra: baseExtra });

console.log(`E2E coffre de secrets L22 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V21 inchangées, aucune migration L22)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env: primaryEnv, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(
    database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
  );
  t.check(
    'migrations V1 à V21 appliquées',
    versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21',
    versions,
  );
  const count = psql(database, 'select count(*) from flyway_schema_history where success');
  t.check('21 migrations réussies', count === '21', count);
  const v22 = psql(database, "select count(*) from flyway_schema_history where version = '22'");
  t.check('aucune migration V22 (V21 = facturation avancée L27, L22 sans migration)', v22 === '0', v22);
});

let server;
await t.run('démarrage du backend avec secrets en fichiers (file:)', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend coffre L22' });
  state.base = server.baseUrl;
  const health = await fetch(`${state.base}/control/v1/health`);
  t.check('backend healthy avec références file:', health.status === 200, String(health.status));
});

await t.run('session ADMIN, opérateur OPERATOR et statut du coffre', async () => {
  await openAdmin('198.51.100.191');
  const me = await getJson('/control/v1/operator/me');
  state.adminId = me.operator?.id ?? '';
  t.check('session ADMIN ouverte', Boolean(state.adminId), String(state.adminId));

  const createdOp = await admin.post('/control/v1/operator/operators', {
    email: opEmail,
    displayName: 'Opérateur Coffre L22',
    roles: ['OPERATOR'],
    temporaryPassword: opPassword,
    reason,
  }, { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
  if (![200, 201].includes(createdOp.status)) {
    throw new Error(`création OPERATOR → ${createdOp.status} ${code(createdOp.body)}`);
  }
  state.opTotpSecret = createdOp.body.totpSecret;
  state.opClient = await openSession(state.base, opEmail, opPassword, state.opTotpSecret, {
    'X-Forwarded-For': '198.51.100.192',
  });
  const changedOp = await state.opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: opNewPassword,
  });
  t.check('OPERATOR change son mot de passe provisoire → 204', changedOp.status === 204, `${changedOp.status}`);

  const anonymous = await fetch(`${state.base}/control/v1/operator/secret-vault/status`);
  t.check('GET statut sans session → 401', anonymous.status === 401, String(anonymous.status));
  const opStatus = await state.opClient.get('/control/v1/operator/secret-vault/status');
  t.check(
    'GET statut par OPERATOR → 403 CC.FORBIDDEN',
    opStatus.status === 403 && opStatus.body.code === 'CC.FORBIDDEN',
    `${opStatus.status} ${code(opStatus.body)}`,
  );

  const auditBefore = countWhere('cc_audit_event', 'true');
  const response = await fetch(`${state.base}/control/v1/operator/secret-vault/status`, {
    headers: { Cookie: admin.cookie() },
  });
  const bodyText = await response.text();
  const status = JSON.parse(bodyText);
  const auditAfter = countWhere('cc_audit_event', 'true');
  const names = (status.secrets ?? []).map((s) => s.name);
  state.initialFingerprints = Object.fromEntries((status.secrets ?? []).map((s) => [s.name, s.fingerprint]));
  t.check(
    'statut ADMIN → 200 : requireOpaque false, trois secrets dans l’ordre',
    response.status === 200
      && status.requireOpaque === false
      && names.join(',') === 'mfa-encryption-key,mfa-challenge-secret,signing-master-key',
    `${response.status} ${names.join(',')}`,
  );
  t.check(
    'chaque secret : provider FILE, opaque, présent, inscriptible, empreinte SHA-256 tronquée',
    (status.secrets ?? []).every((s) =>
      s.provider === 'FILE'
      && s.opaque === true
      && s.present === true
      && s.writable === true
      && /^[0-9a-f]{16}$/.test(s.fingerprint ?? '')
      && s.previousConfigured === false),
    JSON.stringify(status.secrets),
  );
  t.check(
    'empreintes exactes des secrets initiaux (sans valeur)',
    state.initialFingerprints['mfa-encryption-key'] === fingerprint(initialSecrets.mfaKey)
      && state.initialFingerprints['mfa-challenge-secret'] === fingerprint(initialSecrets.challengeSecret)
      && state.initialFingerprints['signing-master-key'] === fingerprint(initialSecrets.masterKey),
    JSON.stringify(state.initialFingerprints),
  );
  t.check(
    'la réponse de statut ne contient ni valeur de secret ni chemin de fichier',
    sensitive.every((secret) => !bodyText.includes(secret)) && !bodyText.includes(secretDir),
    'révélation détectée',
  );
  t.check('lecture du statut sans écriture d’audit', auditAfter === auditBefore, `${auditBefore} → ${auditAfter}`);
});

await t.run('garde-fous de rotation : 401, 403, idempotence, step-up, motif, secret inconnu', async () => {
  const path = '/control/v1/operator/secret-vault/secrets/mfa-encryption-key/rotate';
  const anonymous = await fetch(`${state.base}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ reason }),
  });
  t.check('POST rotation sans session → 401', anonymous.status === 401, String(anonymous.status));

  const op = await state.opClient.post(path, { reason }, {
    stepUpCode: totp(state.opTotpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check(
    'POST rotation par OPERATOR → 403 CC.FORBIDDEN',
    op.status === 403 && op.body.code === 'CC.FORBIDDEN',
    `${op.status} ${code(op.body)}`,
  );

  const noKey = await admin.post(path, { reason }, { stepUpCode: totp(state.totpSecret) });
  t.check(
    'POST rotation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noKey.status === 400 && noKey.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${noKey.status} ${code(noKey.body)}`,
  );

  const badStepUp = await admin.post(path, { reason }, { stepUpCode: '000000', idempotencyKey: randomUUID() });
  t.check(
    'POST rotation avec step-up invalide → 403 CC.STEP_UP_REQUIRED',
    badStepUp.status === 403 && badStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${badStepUp.status} ${code(badStepUp.body)}`,
  );

  const shortReason = await admin.post(path, { reason: 'court' }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check(
    'POST rotation avec motif trop court → 400 CC.VALIDATION_FAILED',
    shortReason.status === 400 && shortReason.body.code === 'CC.VALIDATION_FAILED',
    `${shortReason.status} ${code(shortReason.body)}`,
  );

  const unknown = await admin.post('/control/v1/operator/secret-vault/secrets/inconnu/rotate', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check(
    'POST rotation d’un secret inconnu → 404 CC.NOT_FOUND',
    unknown.status === 404 && unknown.body.code === 'CC.NOT_FOUND',
    `${unknown.status} ${code(unknown.body)}`,
  );

  t.check(
    'fichiers inchangés après les rejets',
    fileSecret(mfaPath) === initialSecrets.mfaKey
      && fileSecret(challengePath) === initialSecrets.challengeSecret
      && fileSecret(masterPath) === initialSecrets.masterKey,
    'fichier modifié',
  );
  t.check(
    'aucune rotation auditée ni opération enregistrée après les rejets',
    countWhere('cc_audit_event', "action = 'SECRET_ROTATED'") === 0
      && countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'") === 0,
    'trace présente',
  );
});

await t.run('scellement initial d’une ancre (crée la clé de signature chiffrée sous la clé maître courante)', async () => {
  const sealed = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: state.sealKey,
  });
  state.anchor1 = sealed.body;
  const keys = await fetch(`${state.base}/control/v1/keys/history`).then((r) => r.json());
  const license = await fetch(`${state.base}/control/v1/keys/license`).then((r) => r.json());
  state.keysBefore = keys;
  state.keysActiveBefore = { keyId: license.keyId, publicKey: license.publicKey };
  state.activeCipherBefore = psql(
    database,
    "select private_key_pkcs8_enc from cc_signing_key where status = 'ACTIVE'",
  );
  t.check(
    'ancre 1 scellée et signée par une clé active chiffrée',
    sealed.status === 200
      && Boolean(state.anchor1.signature)
      && state.activeCipherBefore.startsWith('v1:')
      && verifyAnchors([state.anchor1], keys).ok === true,
    `${sealed.status} ${JSON.stringify({ keyId: license.keyId, ok: verifyAnchors([state.anchor1], keys).ok })}`,
  );
});

await t.run('rotation de la clé de chiffrement MFA : fichier atomique, empreintes, audit, TOTP toujours valide', async () => {
  const previous = fileSecret(mfaPath);
  const response = await rotateSecret('mfa-encryption-key', state.mfaRotateKey);
  const body = response.body;
  const next = fileSecret(mfaPath);
  state.mfaNewSecret = next;
  state.mfaFp = body.newFingerprint;
  state.mfaOperationId = body.operationId;
  sensitive.push(next);
  t.check('rotation MFA → 200', response.status === 200, `${response.status} ${code(body)}`);
  t.check(
    'rotation MFA : nom, provider FILE, empreintes avant/après distinctes, opération UUID, non rejouée',
    body.name === 'mfa-encryption-key'
      && body.provider === 'FILE'
      && body.previousFingerprint === fingerprint(previous)
      && body.newFingerprint === fingerprint(next)
      && body.previousFingerprint !== body.newFingerprint
      && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(body.operationId ?? '')
      && body.replayed === false,
    JSON.stringify(body),
  );
  t.check(
    'fichier MFA réécrit : contenu neuf, base64 de 32 octets, empreinte = réponse',
    next !== previous && next.length > 0 && Buffer.from(next, 'base64').length === 32 && fingerprint(next) === body.newFingerprint,
    `longueur ${next.length}`,
  );
  const status = await getJson('/control/v1/operator/secret-vault/status');
  const mfaView = status.secrets.find((s) => s.name === 'mfa-encryption-key');
  t.check('statut : empreinte MFA mise à jour', mfaView?.fingerprint === body.newFingerprint, JSON.stringify(mfaView));

  const events = await getJson('/control/v1/operator/audit?action=SECRET_ROTATED&limit=10');
  const event = events.items?.find((e) => e.targetId === 'mfa-encryption-key');
  const metadataText = JSON.stringify(event?.metadata ?? {});
  t.check(
    'audit OPERATOR SECRET_ROTATED : empreintes et operationId uniquement',
    events.items?.length === 1
      && event.actorType === 'OPERATOR'
      && event.actorId === state.adminId
      && event.targetType === 'SECRET'
      && event.metadata?.secret === 'mfa-encryption-key'
      && event.metadata?.provider === 'FILE'
      && event.metadata?.fingerprintBefore === fingerprint(previous)
      && event.metadata?.fingerprintAfter === fingerprint(next)
      && event.metadata?.operationId === body.operationId,
    metadataText,
  );
  t.check(
    'métadonnées d’audit sans aucune valeur de secret',
    !metadataText.includes(previous) && !metadataText.includes(next),
    'valeur présente dans l’audit',
  );
  const opRow = psql(
    database,
    "select operation_type || '|' || target_type || '|' || target_id || '|' || risk_level || '|' || execution_state || '|' || idempotency_key || '|' || result_reference from cc_operation where id = '" + body.operationId + "'",
  );
  t.check(
    'opération SECRET_ROTATE/SUCCEEDED/L2 enregistrée avec référence d’empreintes',
    opRow === `SECRET_ROTATE|SECRET|mfa-encryption-key|L2|SUCCEEDED|${state.mfaRotateKey}|secret-rotation:mfa-encryption-key:${fingerprint(previous)}:${fingerprint(next)}`,
    opRow,
  );

  const fresh = operatorClient(state.base);
  const login = await fresh.login(email, password, { 'X-Forwarded-For': '198.51.100.193' });
  const mfa = await fresh.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('connexion fraîche après rotation MFA → 200 (secret TOTP rechiffré)', login.status === 200 && mfa.status === 200, `${login.status}/${mfa.status}`);
  const oldSession = await admin.get('/control/v1/operator/secret-vault/status');
  t.check('session ADMIN existante conservée après rotation MFA', oldSession.status === 200, String(oldSession.status));
});

await t.run('rotation du secret de défi MFA : anciens défis invalidés, nouveaux valides', async () => {
  const pendingClient = operatorClient(state.base);
  const pending = await pendingClient.login(email, password, { 'X-Forwarded-For': '198.51.100.194' });
  t.check('défi MFA émis avant rotation', pending.status === 200 && typeof pending.body.mfaToken === 'string', String(pending.status));

  const previous = fileSecret(challengePath);
  const response = await rotateSecret('mfa-challenge-secret', state.challengeRotateKey);
  const body = response.body;
  const next = fileSecret(challengePath);
  state.challengeNewSecret = next;
  state.challengeFp = body.newFingerprint;
  sensitive.push(next);
  t.check(
    'rotation défi MFA → 200, empreintes distinctes, fichier base64 32 octets',
    response.status === 200
      && body.name === 'mfa-challenge-secret'
      && body.previousFingerprint === fingerprint(previous)
      && body.newFingerprint === fingerprint(next)
      && body.previousFingerprint !== body.newFingerprint
      && next !== previous
      && Buffer.from(next, 'base64').length === 32,
    `${response.status} ${JSON.stringify(body)}`,
  );
  const rejected = await pendingClient.verifyMfa(pending.body.mfaToken, totp(state.totpSecret));
  t.check(
    'ancien défi MFA rejeté → 401 CC.MFA_CHALLENGE_INVALID',
    rejected.status === 401 && rejected.body.code === 'CC.MFA_CHALLENGE_INVALID',
    `${rejected.status} ${code(rejected.body)}`,
  );
  const fresh = operatorClient(state.base);
  const login = await fresh.login(email, password, { 'X-Forwarded-For': '198.51.100.195' });
  const mfa = await fresh.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('nouveau défi MFA accepté après rotation → 200', login.status === 200 && mfa.status === 200, `${login.status}/${mfa.status}`);
  const events = await getJson('/control/v1/operator/audit?action=SECRET_ROTATED&limit=10');
  const event = events.items?.find((e) => e.targetId === 'mfa-challenge-secret');
  t.check(
    'audit SECRET_ROTATED pour mfa-challenge-secret',
    events.items?.length === 2
      && event?.metadata?.fingerprintBefore === fingerprint(previous)
      && event?.metadata?.fingerprintAfter === fingerprint(next)
      && JSON.stringify(event?.metadata ?? {}).includes(body.operationId),
    JSON.stringify(event?.metadata),
  );
});

await t.run('rotation de la clé maître de signature : clés privées rechiffrées, clé publique inchangée, signature toujours valide', async () => {
  const previous = fileSecret(masterPath);
  const cipherBefore = state.activeCipherBefore;
  const response = await rotateSecret('signing-master-key', state.signingRotateKey);
  const body = response.body;
  const next = fileSecret(masterPath);
  state.masterNewSecret = next;
  state.masterFp = body.newFingerprint;
  sensitive.push(next);
  t.check(
    'rotation clé maître → 200, empreintes distinctes, fichier base64 32 octets',
    response.status === 200
      && body.name === 'signing-master-key'
      && body.previousFingerprint === fingerprint(previous)
      && body.newFingerprint === fingerprint(next)
      && body.previousFingerprint !== body.newFingerprint
      && next !== previous
      && Buffer.from(next, 'base64').length === 32,
    `${response.status} ${JSON.stringify(body)}`,
  );
  const keysAfter = await fetch(`${state.base}/control/v1/keys/history`).then((r) => r.json());
  const licenseAfter = await fetch(`${state.base}/control/v1/keys/license`).then((r) => r.json());
  state.keysAfter = keysAfter;
  t.check(
    'clé publique active et historique inchangés après rotation de la clé maître',
    licenseAfter.keyId === state.keysActiveBefore.keyId
      && licenseAfter.publicKey === state.keysActiveBefore.publicKey
      && JSON.stringify(keysAfter.map((k) => [k.keyId, k.publicKey])) === JSON.stringify(state.keysBefore.map((k) => [k.keyId, k.publicKey])),
    JSON.stringify({ keyId: licenseAfter.keyId }),
  );
  const cipherAfter = psql(database, "select private_key_pkcs8_enc from cc_signing_key where status = 'ACTIVE'");
  const plaintextCount = psql(database, 'select count(*) from cc_signing_key where private_key_pkcs8 is not null');
  t.check(
    'clé privée active rechiffrée (nouveau chiffré v1:, aucune clé en clair)',
    cipherAfter !== cipherBefore && cipherAfter.startsWith('v1:') && plaintextCount === '0',
    `plaintext=${plaintextCount}`,
  );
  const sealed = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  state.anchor2 = sealed.body;
  t.check(
    'scellement d’une nouvelle ancre après rotation : clé privée déchiffrable et signature vérifiable',
    sealed.status === 200
      && state.anchor2.prevAnchorHash === state.anchor1.anchorHash
      && state.anchor2.keyId === state.anchor1.keyId
      && verifyAnchors([state.anchor1, state.anchor2], keysAfter).ok === true,
    `${sealed.status} ${JSON.stringify(verifyAnchors([state.anchor1, state.anchor2], keysAfter))}`,
  );
  const events = await getJson('/control/v1/operator/audit?action=SECRET_ROTATED&limit=10');
  const event = events.items?.find((e) => e.targetId === 'signing-master-key');
  t.check(
    'audit SECRET_ROTATED pour signing-master-key',
    events.items?.length === 3
      && event?.metadata?.fingerprintBefore === fingerprint(previous)
      && event?.metadata?.fingerprintAfter === fingerprint(next),
    JSON.stringify(event?.metadata),
  );
});

await t.run('rejeu idempotent et conflits de clé d’idempotence', async () => {
  const currentMfa = fileSecret(mfaPath);
  const currentChallenge = fileSecret(challengePath);
  const auditBefore = countWhere('cc_audit_event', "action = 'SECRET_ROTATED'");
  const opsBefore = countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'");
  const replay = await rotateSecret('mfa-encryption-key', state.mfaRotateKey);
  t.check(
    'rejeu même clé → 200, même opération, empreintes d’origine, replayed=true, aucun doublon',
    replay.status === 200
      && replay.body.operationId === state.mfaOperationId
      && replay.body.previousFingerprint === state.initialFingerprints['mfa-encryption-key']
      && replay.body.newFingerprint === state.mfaFp
      && replay.body.replayed === true
      && fileSecret(mfaPath) === currentMfa
      && countWhere('cc_audit_event', "action = 'SECRET_ROTATED'") === auditBefore
      && countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'") === opsBefore,
    `${replay.status} ${JSON.stringify(replay.body)}`,
  );

  const conflictOtherType = await rotateSecret('mfa-encryption-key', state.sealKey);
  t.check(
    'clé d’idempotence d’une autre opération (scellement ancre) → 409 CC.CONFLICT',
    conflictOtherType.status === 409 && conflictOtherType.body.code === 'CC.CONFLICT',
    `${conflictOtherType.status} ${code(conflictOtherType.body)}`,
  );

  const conflictOtherTarget = await rotateSecret('mfa-challenge-secret', state.mfaRotateKey);
  t.check(
    'clé d’idempotence de rotation réutilisée pour un autre secret → 409 CC.CONFLICT',
    conflictOtherTarget.status === 409 && conflictOtherTarget.body.code === 'CC.CONFLICT',
    `${conflictOtherTarget.status} ${code(conflictOtherTarget.body)}`,
  );
  t.check(
    'fichiers inchangés et aucun ajout d’audit/opération après les conflits',
    fileSecret(mfaPath) === currentMfa
      && fileSecret(challengePath) === currentChallenge
      && countWhere('cc_audit_event', "action = 'SECRET_ROTATED'") === auditBefore
      && countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'") === opsBefore,
    'état modifié',
  );
});

server.stop();
outputs.push(server.output());
await sleep(500);

await t.run('garde-fou de production : CC_SECRET_REQUIRE_OPAQUE refuse les littéraux et accepte les fichiers', async () => {
  const literal = {
    CC_MFA_ENCRYPTION_KEY: fileSecret(mfaPath),
    CC_MFA_CHALLENGE_SECRET: fileSecret(challengePath),
    CC_SIGNING_MASTER_KEY: fileSecret(masterPath),
  };
  const rejected = await startBackendExpectingFailure({
    env: backendEnv({
      database,
      secrets: initialSecrets,
      port: 8116,
      extra: {
        ...baseExtra,
        ...literal,
        CC_ENV: 'production',
        CC_SECRET_REQUIRE_OPAQUE: 'true',
      },
    }),
    label: 'production secrets littéraux',
  });
  outputs.push(rejected.output);
  t.check(
    'production avec littéraux et require-opaque → échec explicite CC_SECRET_REQUIRE_OPAQUE',
    rejected.exitCode !== null
      && rejected.exitCode !== 0
      && rejected.output.includes('Unsafe production configuration')
      && rejected.output.includes('CC_SECRET_REQUIRE_OPAQUE'),
    `exit ${rejected.exitCode}`,
  );

  const accepted = await startBackend({
    env: backendEnv({
      database,
      secrets: initialSecrets,
      port: 8116,
      extra: {
        ...baseExtra,
        CC_ENV: 'production',
        CC_SECRET_REQUIRE_OPAQUE: 'true',
      },
    }),
    label: 'production secrets fichiers',
  });
  state.base = accepted.baseUrl;
  const health = await fetch(`${state.base}/control/v1/health`);
  await openAdmin('198.51.100.196');
  const status = await getJson('/control/v1/operator/secret-vault/status');
  t.check(
    'production avec références file: et require-opaque → démarrage accepté, statut opaque',
    health.status === 200
      && status.requireOpaque === true
      && status.secrets.every((s) => s.provider === 'FILE' && s.opaque === true && s.writable === true),
    JSON.stringify({ health: health.status, requireOpaque: status.requireOpaque }),
  );
  accepted.stop();
  outputs.push(accepted.output());
  await sleep(500);
});

await t.run('providers lecture seule (env: et littéral) : statut exact, rotation refusée 409', async () => {
  const readonlyEnv = backendEnv({
    database,
    secrets: initialSecrets,
    port,
    extra: {
      ...baseExtra,
      CC_MFA_ENCRYPTION_KEY: 'env:CC_GATE6_MFA_CURRENT',
      CC_MFA_CHALLENGE_SECRET: fileSecret(challengePath),
      CC_SIGNING_MASTER_KEY: 'env:CC_GATE6_SIGNING_CURRENT',
      CC_GATE6_MFA_CURRENT: fileSecret(mfaPath),
      CC_GATE6_SIGNING_CURRENT: fileSecret(masterPath),
    },
  });
  const readonlyServer = await startBackend({ env: readonlyEnv, label: 'backend coffre lecture seule' });
  state.base = readonlyServer.baseUrl;
  await openAdmin('198.51.100.197');
  const status = await getJson('/control/v1/operator/secret-vault/status');
  const byName = Object.fromEntries(status.secrets.map((s) => [s.name, s]));
  t.check(
    'statut : mfa=ENV opaque non inscriptible, challenge=LITERAL non opaque, signature=ENV opaque',
    byName['mfa-encryption-key']?.provider === 'ENV'
      && byName['mfa-encryption-key']?.opaque === true
      && byName['mfa-encryption-key']?.writable === false
      && byName['mfa-challenge-secret']?.provider === 'LITERAL'
      && byName['mfa-challenge-secret']?.opaque === false
      && byName['mfa-challenge-secret']?.writable === false
      && byName['signing-master-key']?.provider === 'ENV'
      && byName['signing-master-key']?.opaque === true
      && byName['signing-master-key']?.writable === false
      && byName['mfa-encryption-key']?.present === true
      && byName['mfa-challenge-secret']?.present === true
      && byName['signing-master-key']?.present === true,
    JSON.stringify(status.secrets),
  );
  const auditBefore = countWhere('cc_audit_event', "action = 'SECRET_ROTATED'");
  const opsBefore = countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'");
  const beforeMfa = fileSecret(mfaPath);
  const beforeChallenge = fileSecret(challengePath);
  const beforeMaster = fileSecret(masterPath);
  const envRotate = await rotateSecret('mfa-encryption-key', randomUUID());
  t.check(
    'rotation d’un secret env: → 409 CC.SECRET_PROVIDER_READONLY',
    envRotate.status === 409 && envRotate.body.code === 'CC.SECRET_PROVIDER_READONLY',
    `${envRotate.status} ${code(envRotate.body)}`,
  );
  const literalRotate = await rotateSecret('mfa-challenge-secret', randomUUID());
  t.check(
    'rotation d’un secret littéral → 409 CC.SECRET_PROVIDER_READONLY',
    literalRotate.status === 409 && literalRotate.body.code === 'CC.SECRET_PROVIDER_READONLY',
    `${literalRotate.status} ${code(literalRotate.body)}`,
  );
  t.check(
    'aucune modification de fichier ni trace après refus lecture seule',
    fileSecret(mfaPath) === beforeMfa
      && fileSecret(challengePath) === beforeChallenge
      && fileSecret(masterPath) === beforeMaster
      && countWhere('cc_audit_event', "action = 'SECRET_ROTATED'") === auditBefore
      && countWhere('cc_operation', "operation_type = 'SECRET_ROTATE'") === opsBefore,
    'état modifié',
  );
  readonlyServer.stop();
  outputs.push(readonlyServer.output());
  await sleep(500);
});

await t.run('redémarrage sur les fichiers tournés : connexion MFA et scellement signé persistants', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend coffre redémarrage' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.198');
  const status = await getJson('/control/v1/operator/secret-vault/status');
  const byName = Object.fromEntries(status.secrets.map((s) => [s.name, s]));
  t.check(
    'statut après redémarrage : empreintes des trois secrets tournés',
    byName['mfa-encryption-key']?.fingerprint === state.mfaFp
      && byName['mfa-challenge-secret']?.fingerprint === state.challengeFp
      && byName['signing-master-key']?.fingerprint === state.masterFp,
    JSON.stringify({ mfa: byName['mfa-encryption-key']?.fingerprint, challenge: byName['mfa-challenge-secret']?.fingerprint, master: byName['signing-master-key']?.fingerprint }),
  );
  const sealed = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  state.anchor3 = sealed.body;
  const keys = await fetch(`${state.base}/control/v1/keys/history`).then((r) => r.json());
  t.check(
    'ancre 3 après redémarrage : signature vérifiable, clés publiques inchangées',
    sealed.status === 200
      && state.anchor3.prevAnchorHash === state.anchor2.anchorHash
      && state.anchor3.keyId === state.anchor1.keyId
      && verifyAnchors([state.anchor1, state.anchor2, state.anchor3], keys).ok === true,
    `${sealed.status} ${JSON.stringify(verifyAnchors([state.anchor1, state.anchor2, state.anchor3], keys))}`,
  );
  t.check(
    'clé publique toujours identique après redémarrage',
    keys.find((k) => k.keyId === state.keysActiveBefore.keyId)?.publicKey === state.keysActiveBefore.publicKey,
    'clé publique modifiée',
  );
  server.stop();
  outputs.push(server.output());
  await sleep(500);
});

await t.run('journal d’audit : trois SECRET_ROTATED sans secret, chaîne valide (--verify-audit)', async () => {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const rotated = Number(psql(database, "select count(*) from cc_audit_event where action = 'SECRET_ROTATED'"));
  const metadata = psql(database, "select coalesce(string_agg(metadata::text, ' '), '') from cc_audit_event where action = 'SECRET_ROTATED'");
  t.check('exactement trois événements SECRET_ROTATED', rotated === 3, String(rotated));
  t.check(
    'aucune valeur de secret dans les métadonnées SECRET_ROTATED en base',
    sensitive.every((secret) => !metadata.includes(secret)),
    'valeur présente en base',
  );
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check(
    'chaîne d’audit valide (--verify-audit)',
    chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`,
  );
  t.check(
    'aucune valeur de secret dans la sortie des backends',
    sensitive.every((secret) => outputs.every((out) => !out.includes(secret))),
    'sortie contenant un secret',
  );
});

const ok = t.summary('E2E coffre de secrets L22');
server?.stop();
process.exit(ok ? 0 : 1);
