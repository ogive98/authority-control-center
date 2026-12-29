// Test de bout en bout R-21 / CC-ADR-017 (lot identité) : création d'opérateur,
// changement de mot de passe imposé, désactivation, réactivation, réinitialisation
// mot de passe / TOTP, révocation des sessions, rotation de la paire Ed25519 et de
// CC_MFA_ENCRYPTION_KEY. Base jetable obligatoire (conteneur cc-gate6-pg).
// Usage : node tools/gate6/identity-e2e.mjs
import { randomBytes, randomUUID } from 'node:crypto';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_IDENTITY_DATABASE ?? 'authority_cc_gate6_identity';
const adminEmail = 'identity-admin@example.test';
const adminPassword = 'Identity-Admin-Password-2026!';
const opEmail = 'identity-op@example.test';
const opPassword = 'Identity-Op-Password-2026!';
const resetPassword = 'Identity-Op-Reset-2026!!';
const reason = 'Test identite R-21';

const t = assertions();
const secrets = disposableSecrets();
const newMfaKey = randomBytes(32).toString('base64');
const state = { base: '', adminTotp: '', adminId: '', opId: '', opTotp: '', opRecovery: [] };
// Une IP transférée distincte par phase : la limite d'authentification (10 POST/min/IP) reste active.
const IP = {
  admin: '198.51.100.10',
  adminRotation: '198.51.100.17',
  opFirst: '198.51.100.11',
  opDisabled: '198.51.100.12',
  opEnabled: '198.51.100.13',
  opReset: '198.51.100.14',
  opTotp: '198.51.100.15',
  opRecovery: '198.51.100.16',
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function ip(ipAddress) {
  return { 'X-Forwarded-For': ipAddress };
}

async function signIn(baseUrl, email, password, secret, ipAddress) {
  const client = operatorClient(baseUrl);
  const login = await client.login(email, password, ip(ipAddress));
  if (login.status !== 200) {
    return { client, login, mfa: { status: 0, body: {} } };
  }
  const mfa = await client.verifyMfa(login.body.mfaToken, totp(secret, Date.now()), ip(ipAddress));
  return { client, login, mfa };
}

async function recovery(baseUrl, email, recoveryCode, ipAddress) {
  const response = await fetch(`${baseUrl}/control/v1/operator/auth/recovery`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...ip(ipAddress) },
    body: JSON.stringify({ email, recoveryCode }),
  });
  return { status: response.status, body: await response.json().catch(() => ({})) };
}

async function waitForOutput(loggedServer, pattern, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (pattern.test(loggedServer.output())) {
      return true;
    }
    await sleep(200);
  }
  return false;
}

console.log(`E2E identité R-21 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8102 });

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email: adminEmail, password: adminPassword });
  applyRoles(database);
  state.adminTotp = provisioned.totpSecret;
  t.check('premier administrateur provisionné', provisioned.totpSecret.length >= 16 && provisioned.recoveryCodes.length >= 3);
  const versions = psql(database, 'select string_agg(version, \',\' order by installed_rank) from flyway_schema_history where success');
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend identité' });
  state.base = server.baseUrl;
});

let admin;
await t.run('session administrateur et liste des opérateurs', async () => {
  const s = await signIn(state.base, adminEmail, adminPassword, state.adminTotp, IP.admin);
  admin = s.client;
  t.check('session administrateur ouverte', s.mfa.status === 200, `statut ${s.mfa.status} ${code(s.mfa.body)}`);
  const list = await admin.get('/control/v1/operator/operators');
  t.check('liste accessible à ADMIN', list.status === 200 && Array.isArray(list.body) && list.body.length === 1,
    `statut ${list.status} ${code(list.body)}`);
  const row = list.body[0] ?? {};
  state.adminId = row.id ?? '';
  t.check('administrateur ACTIVE sans changement obligatoire, session comptée',
    row.email === adminEmail && row.status === 'ACTIVE' && row.mustChangePassword === false && row.activeSessions >= 1,
    JSON.stringify(row));
});

let created;
const idemCreate = 'idem-create-' + randomUUID();
const idemDisable = 'idem-disable-' + randomUUID();
const idemEnable = 'idem-enable-' + randomUUID();
const idemResetPwd = 'idem-reset-pwd-' + randomUUID();
const idemResetTotp = 'idem-reset-totp-' + randomUUID();
const idemRevoke = 'idem-revoke-' + randomUUID();

await t.run('création d’opérateur : idempotence, step-up, secrets uniques', async () => {
  const body = {
    email: opEmail,
    displayName: 'Opérateur Identité',
    roles: ['OPERATOR'],
    temporaryPassword: opPassword,
    reason,
  };
  const stepUp = totp(state.adminTotp);
  const noKey = await admin.post('/control/v1/operator/operators', body, { stepUpCode: stepUp });
  t.check('création sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noKey.status === 400 && noKey.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noKey.status} ${code(noKey.body)}`);
  const noStep = await admin.post('/control/v1/operator/operators', body, { idempotencyKey: 'idem-nostep-' + randomUUID() });
  t.check('création sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const badReason = await admin.post('/control/v1/operator/operators', { ...body, reason: 'court' }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-badreason-' + randomUUID(),
  });
  t.check('motif trop court → 400 CC.VALIDATION_FAILED',
    badReason.status === 400 && badReason.body.code === 'CC.VALIDATION_FAILED', `${badReason.status} ${code(badReason.body)}`);
  const badRole = await admin.post('/control/v1/operator/operators', { ...body, roles: ['ROOT'] }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-badrole-' + randomUUID(),
  });
  t.check('rôle inconnu refusé → 400 CC.VALIDATION_FAILED',
    badRole.status === 400 && badRole.body.code === 'CC.VALIDATION_FAILED', `${badRole.status} ${code(badRole.body)}`);
  const shortPwd = await admin.post('/control/v1/operator/operators', { ...body, temporaryPassword: 'court' }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-shortpwd-' + randomUUID(),
  });
  t.check('mot de passe provisoire trop court → 400 CC.VALIDATION_FAILED',
    shortPwd.status === 400 && shortPwd.body.code === 'CC.VALIDATION_FAILED', `${shortPwd.status} ${code(shortPwd.body)}`);
  const createdResp = await admin.post('/control/v1/operator/operators', body, {
    stepUpCode: stepUp,
    idempotencyKey: idemCreate,
  });
  created = createdResp.body;
  t.check('création → 200 avec secret TOTP, URI et 3 clés de secours',
    createdResp.status === 200
      && typeof created.totpSecret === 'string'
      && typeof created.totpUri === 'string'
      && created.recoveryCodes?.length === 3
      && created.operator?.mustChangePassword === true
      && created.operator?.status === 'ACTIVE',
    `${createdResp.status} ${code(createdResp.body)}`);
  state.opId = created.operator?.id ?? '';
  const replay = await admin.post('/control/v1/operator/operators', body, {
    stepUpCode: stepUp,
    idempotencyKey: idemCreate,
  });
  t.check('rejeu idempotent : même opérateur, aucun secret réaffiché',
    replay.status === 200 && replay.body.operator?.id === state.opId
      && replay.body.totpSecret == null && !replay.body.totpUri && replay.body.recoveryCodes?.length === 0,
    `${replay.status} ${JSON.stringify(replay.body)}`);
  const mismatch = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemCreate,
  });
  t.check('même clé d’idempotence pour une autre opération → 409 CC.CONFLICT',
    mismatch.status === 409 && mismatch.body.code === 'CC.CONFLICT', `${mismatch.status} ${code(mismatch.body)}`);
  const dup = await admin.post('/control/v1/operator/operators', body, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-dup-' + randomUUID(),
  });
  t.check('e-mail déjà existant → 409 CC.CONFLICT',
    dup.status === 409 && dup.body.code === 'CC.CONFLICT', `${dup.status} ${code(dup.body)}`);
  const list = await admin.get('/control/v1/operator/operators');
  t.check('nouvel opérateur visible dans la liste (2 opérateurs)', list.status === 200 && list.body.length === 2,
    `${list.status} ${Array.isArray(list.body) ? list.body.length : code(list.body)}`);
});

let opClient;
await t.run('première connexion : changement de mot de passe imposé', async () => {
  const s = await signIn(state.base, opEmail, opPassword, created.totpSecret, IP.opFirst);
  opClient = s.client;
  t.check('session ouverte avec mustChangePassword=true',
    s.mfa.status === 200 && s.mfa.body.operator?.mustChangePassword === true,
    `statut ${s.mfa.status} ${code(s.mfa.body)}`);
  const me = await opClient.get('/control/v1/operator/me');
  t.check('/me accessible pendant le changement obligatoire',
    me.status === 200 && me.body.operator?.mustChangePassword === true, `statut ${me.status} ${code(me.body)}`);
  const blockedRead = await opClient.get('/control/v1/operator/editions');
  t.check('lecture métier bloquée → 403 CC.PASSWORD_CHANGE_REQUIRED',
    blockedRead.status === 403 && blockedRead.body.code === 'CC.PASSWORD_CHANGE_REQUIRED',
    `${blockedRead.status} ${code(blockedRead.body)}`);
  const blockedWrite = await opClient.post('/control/v1/operator/editions', {
    code: 'bloque',
    label: 'Bloqué',
    reason,
  }, { stepUpCode: totp(created.totpSecret) });
  t.check('écriture bloquée aussi → 403 CC.PASSWORD_CHANGE_REQUIRED',
    blockedWrite.status === 403 && blockedWrite.body.code === 'CC.PASSWORD_CHANGE_REQUIRED',
    `${blockedWrite.status} ${code(blockedWrite.body)}`);
  const noCsrf = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: resetPassword,
  }, { csrfToken: null });
  t.check('changement sans jeton CSRF → 403 CC.CSRF_INVALID',
    noCsrf.status === 403 && noCsrf.body.code === 'CC.CSRF_INVALID', `${noCsrf.status} ${code(noCsrf.body)}`);
  const wrongCurrent = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: 'Mauvais-Mot-De-Passe-2026',
    newPassword: resetPassword,
  });
  t.check('mot de passe actuel erroné → 401 CC.INVALID_CREDENTIALS',
    wrongCurrent.status === 401 && wrongCurrent.body.code === 'CC.INVALID_CREDENTIALS',
    `${wrongCurrent.status} ${code(wrongCurrent.body)}`);
  const tooShort = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: 'court',
  });
  t.check('nouveau mot de passe trop court → 400 CC.VALIDATION_FAILED',
    tooShort.status === 400 && tooShort.body.code === 'CC.VALIDATION_FAILED', `${tooShort.status} ${code(tooShort.body)}`);
  const same = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: opPassword,
  });
  t.check('nouveau mot de passe identique refusé → 400 CC.VALIDATION_FAILED',
    same.status === 400 && same.body.code === 'CC.VALIDATION_FAILED', `${same.status} ${code(same.body)}`);
  const changed = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: resetPassword,
  });
  t.check('changement valide → 204', changed.status === 204, `${changed.status} ${code(changed.body)}`);
  const after = await opClient.get('/control/v1/operator/me');
  t.check('mustChangePassword effacé sur la session en cours',
    after.status === 200 && after.body.operator?.mustChangePassword === false, `${after.status} ${code(after.body)}`);
  const unblocked = await opClient.get('/control/v1/operator/editions');
  t.check('lecture débloquée après changement → 200', unblocked.status === 200, `statut ${unblocked.status}`);
  const forbidden = await opClient.get('/control/v1/operator/operators');
  t.check('opérateur non ADMIN sur /operators → 403 CC.FORBIDDEN',
    forbidden.status === 403 && forbidden.body.code === 'CC.FORBIDDEN', `${forbidden.status} ${code(forbidden.body)}`);
  const forbiddenKeys = await opClient.get('/control/v1/operator/signing-keys');
  t.check('opérateur non ADMIN sur /signing-keys → 403 CC.FORBIDDEN',
    forbiddenKeys.status === 403 && forbiddenKeys.body.code === 'CC.FORBIDDEN',
    `${forbiddenKeys.status} ${code(forbiddenKeys.body)}`);
});

await t.run('désactivation : refus de connexion et révocation immédiate', async () => {
  const client = operatorClient(state.base);
  const oldLogin = await client.login(opEmail, opPassword, ip(IP.opDisabled));
  t.check('ancien mot de passe refusé → 401 CC.INVALID_CREDENTIALS',
    oldLogin.status === 401 && oldLogin.body.code === 'CC.INVALID_CREDENTIALS',
    `${oldLogin.status} ${code(oldLogin.body)}`);
  const stepUp = totp(state.adminTotp);
  const missingKey = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, { stepUpCode: stepUp });
  t.check('désactivation sans Idempotency-Key → 400',
    missingKey.status === 400 && missingKey.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${missingKey.status} ${code(missingKey.body)}`);
  const noStep = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, {
    idempotencyKey: 'idem-disable-nostep-' + randomUUID(),
  });
  t.check('désactivation sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const disabled = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemDisable,
  });
  t.check('désactivation → 200 DISABLED, sessions actives 0',
    disabled.status === 200 && disabled.body.status === 'DISABLED' && disabled.body.activeSessions === 0
      && Boolean(disabled.body.disabledAt) && disabled.body.disabledReason === reason,
    `${disabled.status} ${JSON.stringify(disabled.body)}`);
  const replay = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemDisable,
  });
  t.check('rejeu idempotent → 200 même vue',
    replay.status === 200 && replay.body.status === 'DISABLED' && replay.body.id === state.opId,
    `${replay.status} ${code(replay.body)}`);
  const again = await admin.post(`/control/v1/operator/operators/${state.opId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-disable-2-' + randomUUID(),
  });
  t.check('déjà désactivé → 409 CC.CONFLICT', again.status === 409 && again.body.code === 'CC.CONFLICT',
    `${again.status} ${code(again.body)}`);
  const stale = await opClient.get('/control/v1/operator/me');
  t.check('session existante révoquée → 401', stale.status === 401, `statut ${stale.status}`);
  const blocked = await operatorClient(state.base).login(opEmail, resetPassword, ip(IP.opDisabled));
  t.check('connexion opérateur désactivé → 403 CC.OPERATOR_DISABLED',
    blocked.status === 403 && blocked.body.code === 'CC.OPERATOR_DISABLED', `${blocked.status} ${code(blocked.body)}`);
  const self = await admin.post(`/control/v1/operator/operators/${state.adminId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-self-disable-' + randomUUID(),
  });
  t.check('auto-désactivation refusée → 409 CC.CONFLICT', self.status === 409 && self.body.code === 'CC.CONFLICT',
    `${self.status} ${code(self.body)}`);
});

await t.run('réactivation et réinitialisation du mot de passe', async () => {
  const stepUp = totp(state.adminTotp);
  const enabled = await admin.post(`/control/v1/operator/operators/${state.opId}/enable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemEnable,
  });
  t.check('réactivation → 200 ACTIVE',
    enabled.status === 200 && enabled.body.status === 'ACTIVE' && enabled.body.disabledAt == null,
    `${enabled.status} ${JSON.stringify(enabled.body)}`);
  const s = await signIn(state.base, opEmail, resetPassword, created.totpSecret, IP.opEnabled);
  opClient = s.client;
  t.check('connexion rétablie après réactivation',
    s.mfa.status === 200 && s.mfa.body.operator?.mustChangePassword === false,
    `statut ${s.mfa.status} ${code(s.mfa.body)}`);
  const nextPassword = 'Identity-Op-Second-2026!';
  const reset = await admin.post(`/control/v1/operator/operators/${state.opId}/reset-password`, {
    newPassword: nextPassword,
    reason,
  }, { stepUpCode: stepUp, idempotencyKey: idemResetPwd });
  t.check('réinitialisation mot de passe → 200 mustChangePassword=true',
    reset.status === 200 && reset.body.mustChangePassword === true, `${reset.status} ${code(reset.body)}`);
  const stale = await opClient.get('/control/v1/operator/me');
  t.check('sessions de l’opérateur révoquées → 401', stale.status === 401, `statut ${stale.status}`);
  const short = await admin.post(`/control/v1/operator/operators/${state.opId}/reset-password`, {
    newPassword: 'court',
    reason,
  }, { stepUpCode: stepUp, idempotencyKey: 'idem-reset-short-' + randomUUID() });
  t.check('nouveau mot de passe trop court → 400 CC.VALIDATION_FAILED',
    short.status === 400 && short.body.code === 'CC.VALIDATION_FAILED', `${short.status} ${code(short.body)}`);
  const s2 = await signIn(state.base, opEmail, nextPassword, created.totpSecret, IP.opReset);
  opClient = s2.client;
  t.check('connexion avec le mot de passe réinitialisé, changement obligatoire',
    s2.mfa.status === 200 && s2.mfa.body.operator?.mustChangePassword === true,
    `statut ${s2.mfa.status} ${code(s2.mfa.body)}`);
  state.opPassword = nextPassword;
});

await t.run('réinitialisation TOTP : ancien code et anciennes clés invalidés', async () => {
  const stepUp = totp(state.adminTotp);
  const resetTotp = await admin.post(`/control/v1/operator/operators/${state.opId}/reset-totp`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemResetTotp,
  });
  t.check('nouveau secret TOTP et nouveau lot de 3 clés',
    resetTotp.status === 200
      && typeof resetTotp.body.totpSecret === 'string'
      && resetTotp.body.totpSecret !== created.totpSecret
      && resetTotp.body.recoveryCodes?.length === 3,
    `${resetTotp.status} ${code(resetTotp.body)}`);
  state.opTotp = resetTotp.body.totpSecret ?? '';
  state.opRecovery = resetTotp.body.recoveryCodes ?? [];
  const replay = await admin.post(`/control/v1/operator/operators/${state.opId}/reset-totp`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemResetTotp,
  });
  t.check('rejeu idempotent : aucun secret réaffiché',
    replay.status === 200 && replay.body.totpSecret == null && replay.body.recoveryCodes?.length === 0,
    `${replay.status} ${JSON.stringify(replay.body)}`);
  const stale = await opClient.get('/control/v1/operator/me');
  t.check('session révoquée après reset TOTP → 401', stale.status === 401, `statut ${stale.status}`);
  const client = operatorClient(state.base);
  const login = await client.login(opEmail, state.opPassword, ip(IP.opTotp));
  t.check('mot de passe inchangé → jeton MFA émis', login.status === 200 && typeof login.body.mfaToken === 'string',
    `${login.status} ${code(login.body)}`);
  const oldCode = await client.verifyMfa(login.body.mfaToken, totp(created.totpSecret, Date.now()), ip(IP.opTotp));
  t.check('ancien TOTP refusé → 401 CC.MFA_CODE_INVALID',
    oldCode.status === 401 && oldCode.body.code === 'CC.MFA_CODE_INVALID', `${oldCode.status} ${code(oldCode.body)}`);
  const newCode = await client.verifyMfa(login.body.mfaToken, totp(state.opTotp, Date.now()), ip(IP.opTotp));
  t.check('nouveau TOTP accepté → session ouverte', newCode.status === 200, `${newCode.status} ${code(newCode.body)}`);
  opClient = client;
  const oldRecovery = await recovery(state.base, opEmail, created.recoveryCodes[0], IP.opRecovery);
  t.check('ancienne clé de secours refusée → 401 CC.RECOVERY_CODE_INVALID',
    oldRecovery.status === 401 && oldRecovery.body.code === 'CC.RECOVERY_CODE_INVALID',
    `${oldRecovery.status} ${code(oldRecovery.body)}`);
  const newRecovery = await recovery(state.base, opEmail, state.opRecovery[0], IP.opRecovery);
  t.check('clé de secours du nouveau lot acceptée → 200 + nouveau lot',
    newRecovery.status === 200 && Array.isArray(newRecovery.body.recoveryCodes)
      && newRecovery.body.recoveryCodes.length === 3,
    `${newRecovery.status} ${code(newRecovery.body)}`);
});

await t.run('révocation des sessions', async () => {
  const stepUp = totp(state.adminTotp);
  const revoked = await admin.post(`/control/v1/operator/operators/${state.opId}/revoke-sessions`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemRevoke,
  });
  t.check('révocation → 200 avec nombre de sessions révoquées',
    revoked.status === 200 && revoked.body.operatorId === state.opId && revoked.body.revokedSessions >= 1,
    `${revoked.status} ${JSON.stringify(revoked.body)}`);
  const stale = await opClient.get('/control/v1/operator/me');
  t.check('session active révoquée → 401', stale.status === 401, `statut ${stale.status}`);
  const replay = await admin.post(`/control/v1/operator/operators/${state.opId}/revoke-sessions`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: idemRevoke,
  });
  t.check('rejeu idempotent → même comptage',
    replay.status === 200 && replay.body.revokedSessions === revoked.body.revokedSessions,
    `${replay.status} ${JSON.stringify(replay.body)}`);
  const second = await admin.post(`/control/v1/operator/operators/${state.opId}/revoke-sessions`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: 'idem-revoke-2-' + randomUUID(),
  });
  t.check('nouvelle révocation sans session active → 0',
    second.status === 200 && second.body.revokedSessions === 0, `${second.status} ${JSON.stringify(second.body)}`);
});

await t.run('clés de signature : historique public et rotation Ed25519', async () => {
  const initial = await fetch(`${state.base}/control/v1/keys/license`);
  const keyA = await initial.json();
  t.check('clé publique de licence servie sans session',
    initial.status === 200 && typeof keyA.keyId === 'string' && keyA.keyId.startsWith('lic-'),
    `${initial.status} ${code(keyA)}`);
  const history0 = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  t.check('historique public sans session (clé A ACTIVE)',
    Array.isArray(history0) && history0.some((key) => key.keyId === keyA.keyId && key.status === 'ACTIVE'),
    JSON.stringify(history0));
  const adminKeys = await admin.get('/control/v1/operator/signing-keys');
  t.check('historique admin accessible à ADMIN', adminKeys.status === 200 && Array.isArray(adminKeys.body),
    `statut ${adminKeys.status} ${code(adminKeys.body)}`);
  const stepUp = totp(state.adminTotp);
  const noKey = await admin.post('/control/v1/operator/signing-keys/rotate', { reason }, { stepUpCode: stepUp });
  t.check('rotation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noKey.status === 400 && noKey.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noKey.status} ${code(noKey.body)}`);
  const noStep = await admin.post('/control/v1/operator/signing-keys/rotate', { reason }, {
    idempotencyKey: 'idem-rotate-nostep-' + randomUUID(),
  });
  t.check('rotation sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const rotateKey = 'idem-rotate-' + randomUUID();
  const rotated = await admin.post('/control/v1/operator/signing-keys/rotate', { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: rotateKey,
  });
  t.check('rotation → 200 nouvelle clé ACTIVE, ancienne clé retirée',
    rotated.status === 200
      && typeof rotated.body.newKeyId === 'string'
      && rotated.body.newKeyId !== keyA.keyId
      && rotated.body.previousKeyId === keyA.keyId
      && rotated.body.status === 'ACTIVE',
    `${rotated.status} ${JSON.stringify(rotated.body)}`);
  const current = await (await fetch(`${state.base}/control/v1/keys/license`)).json();
  t.check('clé publique courante = nouvelle clé', current.keyId === rotated.body.newKeyId, JSON.stringify(current));
  const history1 = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  const retiredA = history1.find((key) => key.keyId === keyA.keyId);
  const activeKeys = history1.filter((key) => key.status === 'ACTIVE');
  t.check('ancienne clé RETIRED horodatée, une seule ACTIVE dans l’historique',
    retiredA?.status === 'RETIRED' && Boolean(retiredA?.retiredAt)
      && activeKeys.length === 1 && activeKeys[0]?.keyId === rotated.body.newKeyId,
    JSON.stringify(history1));
  const replay = await admin.post('/control/v1/operator/signing-keys/rotate', { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: rotateKey,
  });
  const history2 = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  t.check('rejeu idempotent : même clé, aucune rotation supplémentaire',
    replay.status === 200 && replay.body.newKeyId === rotated.body.newKeyId && history2.length === history1.length,
    `${replay.status} ${JSON.stringify(replay.body)}`);
  const conflict = await admin.post(`/control/v1/operator/operators/${state.adminId}/disable`, { reason }, {
    stepUpCode: stepUp,
    idempotencyKey: rotateKey,
  });
  t.check('clé d’idempotence de rotation réutilisée ailleurs → 409 CC.CONFLICT',
    conflict.status === 409 && conflict.body.code === 'CC.CONFLICT', `${conflict.status} ${code(conflict.body)}`);
});

await t.run('rotation de CC_MFA_ENCRYPTION_KEY (clé précédente puis rechiffrement)', async () => {
  const beforeHash = psql(database,
    'select md5(string_agg(email || \':\' || totp_secret_enc, \',\' order by email)) from cc_operator');
  const rotatedSecrets = { ...secrets, mfaKey: newMfaKey };
  server.stop();
  await sleep(1000);
  const envWithPrevious = backendEnv({
    database,
    secrets: rotatedSecrets,
    port: 8102,
    extra: { CC_MFA_ENCRYPTION_KEY_PREVIOUS: secrets.mfaKey },
  });
  server = await startBackend({ env: envWithPrevious, label: 'backend clé MFA précédente' });
  state.base = server.baseUrl;
  t.check('démarrage avec clé MFA précédente', server.baseUrl.startsWith('http'));
  const reEncryptedLogged = await waitForOutput(server, /MFA secrets re-encrypted with the current key: [1-9]/);
  t.check('rechiffrement des secrets TOTP journalisé au démarrage', reEncryptedLogged, server.output().slice(-400));
  const afterHash = psql(database,
    'select md5(string_agg(email || \':\' || totp_secret_enc, \',\' order by email)) from cc_operator');
  t.check('secrets TOTP rechiffrés en base (empreinte modifiée)',
    Boolean(beforeHash) && Boolean(afterHash) && beforeHash !== afterHash);
  const withPrev = await signIn(state.base, adminEmail, adminPassword, state.adminTotp, IP.adminRotation);
  t.check('connexion admin après rotation (déchiffrement par la clé courante)',
    withPrev.mfa.status === 200, `statut ${withPrev.mfa.status} ${code(withPrev.mfa.body)}`);
  server.stop();
  await sleep(1000);
  const envNewOnly = backendEnv({ database, secrets: rotatedSecrets, port: 8102 });
  server = await startBackend({ env: envNewOnly, label: 'backend clé MFA seule' });
  state.base = server.baseUrl;
  const newOnly = await signIn(state.base, adminEmail, adminPassword, state.adminTotp, IP.adminRotation);
  t.check('connexion admin avec la nouvelle clé seule (rechiffrement complet)',
    newOnly.mfa.status === 200, `statut ${newOnly.mfa.status} ${code(newOnly.mfa.body)}`);
  const opAfterRotation = psql(database,
    'select count(*) from cc_operator where totp_secret_enc like \'v1:%\'');
  t.check('tous les secrets TOTP au format v1:', opAfterRotation === '2', opAfterRotation);
});

await t.run('traçabilité : opérations, audit et schéma V9', async () => {
  const ops = psql(database, 'select string_agg(distinct operation_type, \',\' order by operation_type) from cc_operation');
  for (const type of [
    'OPERATOR_CREATE',
    'OPERATOR_DISABLE',
    'OPERATOR_ENABLE',
    'OPERATOR_PASSWORD_RESET',
    'OPERATOR_TOTP_RESET',
    'OPERATOR_REVOKE_SESSIONS',
    'SIGNING_KEY_ROTATE',
  ]) {
    t.check('opération tracée : ' + type, ops.includes(type), ops);
  }
  const actions = psql(database, 'select string_agg(distinct action, \',\' order by action) from cc_audit_event');
  for (const action of [
    'OPERATOR_CREATED',
    'OPERATOR_DISABLED',
    'OPERATOR_ENABLED',
    'OPERATOR_PASSWORD_RESET',
    'OPERATOR_TOTP_RESET',
    'OPERATOR_SESSIONS_REVOKED',
    'OPERATOR_PASSWORD_CHANGED',
    'SIGNING_KEY_ROTATED',
  ]) {
    t.check('audit : ' + action, actions.includes(action), actions);
  }
  const retired = psql(database,
    'select count(*) from cc_signing_key where status = \'RETIRED\' and retired_at is not null and retired_reason is not null');
  t.check('clé retirée horodatée avec motif', retired === '1', retired);
  const columns = psql(database,
    'select count(*) from information_schema.columns where table_name = \'cc_operator\' '
    + 'and column_name in (\'disabled_at\',\'disabled_reason\',\'password_changed_at\',\'must_change_password\')');
  t.check('colonnes V9 présentes sur cc_operator', columns === '4', columns);
});

const ok = t.summary('E2E identité R-21');
server?.stop();
process.exit(ok ? 0 : 1);
