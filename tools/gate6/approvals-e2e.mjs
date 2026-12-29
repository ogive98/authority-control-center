// Test de bout en bout L11 / CC-ADR-021 (multi-opérateurs et séparation des tâches) :
// matrice de permissions, double contrôle automatique dès 2 ADMIN actifs, repli
// SINGLE_OPERATOR tracé, demande 202 → approbation → exécution idempotente, refus
// par demandeur ou cible, rejet, annulation, expiration, changement de rôles,
// plafond de 5 sessions avec éviction, révocation ciblée de session, audit.
// Base jetable obligatoire (cc-gate6-pg). Usage : node tools/gate6/approvals-e2e.mjs
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  jarPath,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_APPROVALS_DATABASE ?? 'authority_cc_gate6_approvals';
const admin1Email = 'approvals-admin1@example.test';
const admin1Password = 'Approvals-Admin1-Password-2026!';
const admin2Email = 'approvals-admin2@example.test';
const admin2TempPassword = 'Approvals-Admin2-Temp-2026!';
const admin2Password = 'Approvals-Admin2-Final-2026!';
const opEmail = 'approvals-op@example.test';
const opTempPassword = 'Approvals-Op-Temp-2026!';
const opFinalPassword = 'Approvals-Op-Final-2026!';
const auditorEmail = 'approvals-auditor@example.test';
const auditorTempPassword = 'Approvals-Auditor-Temp-2026!';
const auditorFinalPassword = 'Approvals-Auditor-Final-2026!';
const reason = 'Test double controle L11';

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  admin1Totp: '',
  admin1Id: '',
  admin2Totp: '',
  admin2Id: '',
  opTotp: '',
  opId: '',
  auditorTotp: '',
  auditorId: '',
};
// Une IP transférée distincte par connexion : la limite d'authentification (10 POST/min/IP) reste active.
const IP = {
  admin1: '198.51.100.40',
  admin2: '198.51.100.41',
  auditor: '198.51.100.42',
  op0: '198.51.100.43',
  op1: '198.51.100.44',
  op2: '198.51.100.45',
  op3: '198.51.100.46',
  op4: '198.51.100.47',
  op5: '198.51.100.48',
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

function postAs(client, secret, path, body, { idem = randomUUID(), stepUp = true } = {}) {
  return client.post(path, body, {
    ...(stepUp ? { stepUpCode: totp(secret, Date.now()) } : {}),
    ...(idem === null ? {} : { idempotencyKey: idem }),
  });
}

function auditMeta(action, targetId, field) {
  return psql(database, `select coalesce(metadata->>'${field}', '') from cc_audit_event `
    + `where action = '${action}' and target_id = '${targetId}' order by sequence desc limit 1`);
}

function auditCount(action, targetId) {
  return Number(psql(database, `select count(*) from cc_audit_event `
    + `where action = '${action}' and target_id = '${targetId}'`));
}

function operationRow(operationId, field) {
  return psql(database, `select coalesce(${field}::text, '') from cc_operation where id = '${operationId}'`);
}

function operatorExists(email) {
  return psql(database, `select count(*) from cc_operator where email = '${email}'`) !== '0';
}

async function operatorListed(adminClient, email) {
  const list = await adminClient.get('/control/v1/operator/operators');
  return Array.isArray(list.body) && list.body.some((row) => row.email === email);
}

async function licenseKey() {
  const response = await fetch(`${state.base}/control/v1/keys/license`);
  return response.json();
}

console.log(`E2E Approbations L11 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8105 });

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email: admin1Email, password: admin1Password });
  applyRoles(database);
  state.admin1Totp = provisioned.totpSecret;
  const versions = psql(database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  const columns = psql(database,
    "select count(*) from information_schema.columns where table_name = 'cc_operation' and column_name in "
    + "('decided_by','decided_at','decision_reason','expires_at','payload_hash','payload_summary')");
  t.check('colonnes V12 présentes sur cc_operation', columns === '6', columns);
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend approbations' });
  state.base = server.baseUrl;
});

let admin1;
await t.run('session du premier administrateur', async () => {
  const s = await signIn(state.base, admin1Email, admin1Password, state.admin1Totp, IP.admin1);
  admin1 = s.client;
  t.check('session administrateur unique ouverte', s.mfa.status === 200, `statut ${s.mfa.status} ${code(s.mfa.body)}`);
  const list = await admin1.get('/control/v1/operator/operators');
  state.admin1Id = list.body?.[0]?.id ?? '';
  t.check('premier administrateur identifié', /^[0-9a-f-]{36}$/.test(state.admin1Id), JSON.stringify(list.body));
  const me = await admin1.get('/control/v1/operator/me');
  t.check('permissions ADMIN complètes',
    ['read', 'write', 'admin', 'audit.read'].every((p) => me.body.permissions?.includes(p)),
    JSON.stringify(me.body.permissions));
});

let admin2;
let sessionOp;
let auditor;
await t.run('repli SINGLE_OPERATOR tracé avec un seul ADMIN actif', async () => {
  const keyBefore = (await licenseKey()).keyId;
  const rotateKey = 'idem-single-rotate-' + randomUUID();
  const rotated = await postAs(admin1, state.admin1Totp, '/control/v1/operator/signing-keys/rotate', { reason }, {
    idem: rotateKey,
  });
  t.check('rotation de clé avec 1 ADMIN → 200 exécution immédiate',
    rotated.status === 200 && rotated.body.previousKeyId === keyBefore && rotated.body.newKeyId !== keyBefore,
    `${rotated.status} ${code(rotated.body)}`);
  const rotateOpId = auditMeta('SIGNING_KEY_ROTATED', rotated.body.newKeyId, 'operationId');
  t.check('rotation tracée en repli SINGLE_OPERATOR',
    auditMeta('SIGNING_KEY_ROTATED', rotated.body.newKeyId, 'approvalMode') === 'SINGLE_OPERATOR'
      && operationRow(rotateOpId, 'approval_state') === 'NOT_REQUIRED'
      && operationRow(rotateOpId, "payload_summary->>'approvalMode'") === 'SINGLE_OPERATOR',
    `${rotateOpId} ${operationRow(rotateOpId, 'approval_state')}`);

  const admin2Key = 'idem-single-admin2-' + randomUUID();
  const createdAdmin2 = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', {
    email: admin2Email,
    displayName: 'Second Administrateur',
    roles: ['ADMIN'],
    temporaryPassword: admin2TempPassword,
    reason,
  }, { idem: admin2Key });
  state.admin2Id = createdAdmin2.body.operator?.id ?? '';
  state.admin2Totp = createdAdmin2.body.totpSecret ?? '';
  t.check('création du second ADMIN avec 1 ADMIN → 200 immédiat (secret TOTP remis)',
    createdAdmin2.status === 200 && typeof state.admin2Totp === 'string' && state.admin2Totp.length >= 16
      && createdAdmin2.body.operator?.roles?.includes('ADMIN'),
    `${createdAdmin2.status} ${code(createdAdmin2.body)}`);
  const admin2OpId = auditMeta('OPERATOR_CREATED', state.admin2Id, 'operationId');
  t.check('création ADMIN tracée en repli SINGLE_OPERATOR',
    auditMeta('OPERATOR_CREATED', state.admin2Id, 'approvalMode') === 'SINGLE_OPERATOR'
      && operationRow(admin2OpId, "payload_summary->>'approvalMode'") === 'SINGLE_OPERATOR',
    `${admin2OpId} ${operationRow(admin2OpId, 'approval_state')}`);

  const createdOp = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', {
    email: opEmail,
    displayName: 'Operateur Approbations',
    roles: ['OPERATOR'],
    temporaryPassword: opTempPassword,
    reason,
  }, { idem: 'idem-single-op-' + randomUUID() });
  state.opId = createdOp.body.operator?.id ?? '';
  state.opTotp = createdOp.body.totpSecret ?? '';
  t.check('création opérateur simple → 200 immédiat',
    createdOp.status === 200 && createdOp.body.operator?.roles?.includes('OPERATOR'),
    `${createdOp.status} ${code(createdOp.body)}`);
  const opCreateOpId = auditMeta('OPERATOR_CREATED', state.opId, 'operationId');
  t.check('action non sensible non marquée SINGLE_OPERATOR',
    auditMeta('OPERATOR_CREATED', state.opId, 'approvalMode') === ''
      && operationRow(opCreateOpId, 'approval_state') === 'NOT_REQUIRED',
    `${auditMeta('OPERATOR_CREATED', state.opId, 'approvalMode')} ${operationRow(opCreateOpId, 'approval_state')}`);

  const createdAuditor = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', {
    email: auditorEmail,
    displayName: 'Auditeur Approbations',
    roles: ['AUDITOR'],
    temporaryPassword: auditorTempPassword,
    reason,
  }, { idem: 'idem-single-auditor-' + randomUUID() });
  state.auditorId = createdAuditor.body.operator?.id ?? '';
  state.auditorTotp = createdAuditor.body.totpSecret ?? '';
  t.check('création auditeur → 200 immédiat',
    createdAuditor.status === 200 && createdAuditor.body.operator?.roles?.includes('AUDITOR'),
    `${createdAuditor.status} ${code(createdAuditor.body)}`);

  const activeAdmins = psql(database, "select count(*) from cc_operator where status = 'ACTIVE' and 'ADMIN' = any(roles)");
  t.check('deux administrateurs actifs : double contrôle armé', activeAdmins === '2', activeAdmins);
});

await t.run('connexions secondaires et changement de mot de passe imposé', async () => {
  const s2 = await signIn(state.base, admin2Email, admin2TempPassword, state.admin2Totp, IP.admin2);
  admin2 = s2.client;
  t.check('session du second administrateur ouverte (changement obligatoire)',
    s2.mfa.status === 200 && s2.mfa.body.operator?.mustChangePassword === true,
    `statut ${s2.mfa.status} ${code(s2.mfa.body)}`);
  const admin2Changed = await admin2.post('/control/v1/operator/auth/password', {
    currentPassword: admin2TempPassword,
    newPassword: admin2Password,
  });
  t.check('changement de mot de passe second administrateur → 204',
    admin2Changed.status === 204, `${admin2Changed.status} ${code(admin2Changed.body)}`);

  const sOp = await signIn(state.base, opEmail, opTempPassword, state.opTotp, IP.op0);
  sessionOp = sOp.client;
  t.check('session opérateur ouverte (changement obligatoire)',
    sOp.mfa.status === 200 && sOp.mfa.body.operator?.mustChangePassword === true,
    `statut ${sOp.mfa.status} ${code(sOp.mfa.body)}`);
  const opChanged = await sessionOp.post('/control/v1/operator/auth/password', {
    currentPassword: opTempPassword,
    newPassword: opFinalPassword,
  });
  t.check('changement de mot de passe opérateur → 204', opChanged.status === 204, `${opChanged.status} ${code(opChanged.body)}`);

  const sAuditor = await signIn(state.base, auditorEmail, auditorTempPassword, state.auditorTotp, IP.auditor);
  auditor = sAuditor.client;
  t.check('session auditeur ouverte (changement obligatoire)',
    sAuditor.mfa.status === 200 && sAuditor.mfa.body.operator?.mustChangePassword === true,
    `statut ${sAuditor.mfa.status} ${code(sAuditor.mfa.body)}`);
  const audChanged = await auditor.post('/control/v1/operator/auth/password', {
    currentPassword: auditorTempPassword,
    newPassword: auditorFinalPassword,
  });
  t.check('changement de mot de passe auditeur → 204', audChanged.status === 204, `${audChanged.status} ${code(audChanged.body)}`);
});

await t.run('matrice des permissions (read / write / admin / audit.read)', async () => {
  const opMe = await sessionOp.get('/control/v1/operator/me');
  const audMe = await auditor.get('/control/v1/operator/me');
  t.check('OPERATOR : read + write sans admin ni audit.read',
    opMe.body.permissions?.includes('read') && opMe.body.permissions?.includes('write')
      && !opMe.body.permissions?.includes('admin') && !opMe.body.permissions?.includes('audit.read'),
    JSON.stringify(opMe.body.permissions));
  t.check('AUDITOR : read + audit.read sans write ni admin',
    audMe.body.permissions?.includes('read') && audMe.body.permissions?.includes('audit.read')
      && !audMe.body.permissions?.includes('write') && !audMe.body.permissions?.includes('admin'),
    JSON.stringify(audMe.body.permissions));

  for (const [label, path] of [
    ['/operators', '/control/v1/operator/operators'],
    ['/operator/approvals', '/control/v1/operator/approvals'],
    ['/signing-keys', '/control/v1/operator/signing-keys'],
  ]) {
    const opDenied = await sessionOp.get(path);
    const audDenied = await auditor.get(path);
    t.check(`OPERATOR sur ${label} → 403 CC.FORBIDDEN`,
      opDenied.status === 403 && opDenied.body.code === 'CC.FORBIDDEN', `${opDenied.status} ${code(opDenied.body)}`);
    t.check(`AUDITOR sur ${label} → 403 CC.FORBIDDEN`,
      audDenied.status === 403 && audDenied.body.code === 'CC.FORBIDDEN', `${audDenied.status} ${code(audDenied.body)}`);
  }

  const rotateOpId = psql(database,
    "select metadata->>'operationId' from cc_audit_event where action = 'SIGNING_KEY_ROTATED' order by sequence desc limit 1");
  const opAuditDenied = await sessionOp.get('/control/v1/operator/audit');
  t.check('OPERATOR sur /operator/audit → 403 CC.FORBIDDEN',
    opAuditDenied.status === 403 && opAuditDenied.body.code === 'CC.FORBIDDEN',
    `${opAuditDenied.status} ${code(opAuditDenied.body)}`);
  const opOperationDenied = await sessionOp.get(`/control/v1/operator/operations/${rotateOpId}`);
  t.check('OPERATOR sur /operator/operations/{id} → 403 CC.FORBIDDEN',
    opOperationDenied.status === 403 && opOperationDenied.body.code === 'CC.FORBIDDEN',
    `${opOperationDenied.status} ${code(opOperationDenied.body)}`);
  const audAudit = await auditor.get('/control/v1/operator/audit?limit=100');
  t.check('AUDITOR sur /operator/audit → 200 avec événements',
    audAudit.status === 200 && Array.isArray(audAudit.body.items) && audAudit.body.items.length > 0,
    `${audAudit.status} ${code(audAudit.body)}`);
  const audOperation = await auditor.get(`/control/v1/operator/operations/${rotateOpId}`);
  t.check('AUDITOR sur /operator/operations/{id} → 200',
    audOperation.status === 200 && audOperation.body.id === rotateOpId,
    `${audOperation.status} ${code(audOperation.body)}`);
  const audWrite = await auditor.post('/control/v1/operator/editions', {
    code: 'auditeur-refuse',
    label: 'Refus auditeur',
    reason,
  }, { stepUpCode: totp(state.auditorTotp, Date.now()), idempotencyKey: 'idem-aud-write-' + randomUUID() });
  t.check('AUDITOR en écriture → 403 CC.FORBIDDEN',
    audWrite.status === 403 && audWrite.body.code === 'CC.FORBIDDEN', `${audWrite.status} ${code(audWrite.body)}`);
  const audRead = await auditor.get('/control/v1/operator/editions');
  t.check('AUDITOR en lecture métier → 200', audRead.status === 200, `statut ${audRead.status}`);
});

await t.run('CC.APPROVAL_UNAVAILABLE : aucun approbateur éligible avec deux ADMIN dont la cible', async () => {
  const disable = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.admin2Id}/disable`, {
    reason: 'Tentative de desactivation sans tiers',
  });
  t.check('désactivation d un ADMIN cible sans troisième ADMIN → 409 CC.APPROVAL_UNAVAILABLE',
    disable.status === 409 && disable.body.code === 'CC.APPROVAL_UNAVAILABLE',
    `${disable.status} ${code(disable.body)}`);
  const roles = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.admin2Id}/roles`, {
    roles: ['OPERATOR'],
    reason: 'Retrait du role ADMIN sans tiers',
  });
  t.check('retrait du rôle ADMIN d un ADMIN cible sans troisième ADMIN → 409 CC.APPROVAL_UNAVAILABLE',
    roles.status === 409 && roles.body.code === 'CC.APPROVAL_UNAVAILABLE',
    `${roles.status} ${code(roles.body)}`);
  t.check('cible toujours ACTIVE et ADMIN, aucune opération en attente créée',
    psql(database, `select status || '|' || ('ADMIN' = any(roles)) from cc_operator where id = '${state.admin2Id}'`) === 'ACTIVE|true'
      && psql(database, `select count(*) from cc_operation where target_id = '${state.admin2Id}' `
        + "and approval_state = 'PENDING_APPROVAL'") === '0',
    psql(database, `select count(*) from cc_operation where target_id = '${state.admin2Id}' and approval_state = 'PENDING_APPROVAL'`));
});

const candidateEmail = 'approvals-admin3@example.test';
const candidatePassword = 'Approvals-Admin3-2026!';
const createBody = {
  email: candidateEmail,
  displayName: 'Troisieme Administrateur',
  roles: ['ADMIN'],
  temporaryPassword: candidatePassword,
  reason,
};
let dualCreateOpId = '';
const dualCreateKey = 'idem-dual-create-' + randomUUID();
await t.run('double contrôle : création ADMIN en attente (202) puis exécution après approbation', async () => {
  const pending = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', createBody, {
    idem: dualCreateKey,
  });
  dualCreateOpId = pending.body.operationId ?? '';
  t.check('demande sensible → 202 ApprovalPending sans effet',
    pending.status === 202 && pending.body.approvalState === 'PENDING_APPROVAL'
      && pending.body.operationType === 'OPERATOR_CREATE' && /^[0-9a-f-]{36}$/.test(dualCreateOpId)
      && typeof pending.body.expiresAt === 'string' && pending.body.totpSecret === undefined
      && (await operatorListed(admin1, candidateEmail)) === false,
    `${pending.status} ${code(pending.body)}`);
  t.check('aucun opérateur créé tant que la demande est en attente', operatorExists(candidateEmail) === false);
  t.check('audit APPROVAL_REQUESTED (DUAL_CONTROL)',
    auditMeta('APPROVAL_REQUESTED', dualCreateOpId, 'approvalMode') === 'DUAL_CONTROL'
      && auditMeta('APPROVAL_REQUESTED', dualCreateOpId, 'operationType') === 'OPERATOR_CREATE',
    auditMeta('APPROVAL_REQUESTED', dualCreateOpId, 'approvalMode'));

  const replay = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', createBody, {
    idem: dualCreateKey,
  });
  t.check('rejeu pendant l attente → 202 même opération',
    replay.status === 202 && replay.body.operationId === dualCreateOpId,
    `${replay.status} ${code(replay.body)}`);

  const mismatch = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', {
    ...createBody,
    displayName: 'Autre Libelle',
    reason: 'Motif different de la demande initiale',
  }, { idem: dualCreateKey });
  t.check('même clé avec une charge utile différente → 409 CC.APPROVAL_PAYLOAD_MISMATCH',
    mismatch.status === 409 && mismatch.body.code === 'CC.APPROVAL_PAYLOAD_MISMATCH',
    `${mismatch.status} ${code(mismatch.body)}`);

  const otherOp = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', {
    email: 'approvals-autre@example.test',
    displayName: 'Autre',
    roles: ['ADMIN'],
    temporaryPassword: candidatePassword,
    reason,
  }, { idem: dualCreateKey });
  t.check('même clé réutilisée pour une autre cible → 409 CC.APPROVAL_PAYLOAD_MISMATCH',
    otherOp.status === 409 && otherOp.body.code === 'CC.APPROVAL_PAYLOAD_MISMATCH',
    `${otherOp.status} ${code(otherOp.body)}`);

  const selfApprove = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'Auto approbation interdite',
  }, { idem: 'idem-self-approve-' + randomUUID() });
  t.check('demandeur ne peut pas approuver sa propre demande → 403 CC.APPROVAL_FORBIDDEN',
    selfApprove.status === 403 && selfApprove.body.code === 'CC.APPROVAL_FORBIDDEN',
    `${selfApprove.status} ${code(selfApprove.body)}`);

  const noIdem = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'Approbation du second administrateur',
  }, { idem: null });
  t.check('approbation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${noIdem.status} ${code(noIdem.body)}`);
  const noStepUp = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'Approbation du second administrateur',
  }, { stepUp: false });
  t.check('approbation sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStepUp.status === 403 && noStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${noStepUp.status} ${code(noStepUp.body)}`);
  const shortReason = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'court',
  });
  t.check('approbation avec motif trop court → 400 CC.VALIDATION_FAILED',
    shortReason.status === 400 && shortReason.body.code === 'CC.VALIDATION_FAILED',
    `${shortReason.status} ${code(shortReason.body)}`);

  const approveKey = 'idem-approve-create-' + randomUUID();
  const approved = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'Approbation du second administrateur',
  }, { idem: approveKey });
  t.check('approbation par un ADMIN distinct → 200 APPROVED',
    approved.status === 200 && approved.body.approvalState === 'APPROVED'
      && approved.body.decidedBy === state.admin2Id && approved.body.decisionReason === 'Approbation du second administrateur',
    `${approved.status} ${code(approved.body)}`);
  t.check('approbation tracée APPROVAL_GRANTED',
    auditMeta('APPROVAL_GRANTED', dualCreateOpId, 'approverOperatorId') === state.admin2Id
      && auditMeta('APPROVAL_GRANTED', dualCreateOpId, 'requestedBy') === state.admin1Id,
    auditMeta('APPROVAL_GRANTED', dualCreateOpId, 'approverOperatorId'));
  const approveReplay = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${dualCreateOpId}/approve`, {
    reason: 'Approbation du second administrateur',
  }, { idem: approveKey });
  t.check('rejeu de l approbation par le même approbateur → 200 idempotent',
    approveReplay.status === 200 && approveReplay.body.approvalState === 'APPROVED'
      && approveReplay.body.decidedBy === state.admin2Id,
    `${approveReplay.status} ${code(approveReplay.body)}`);
  t.check('toujours aucun opérateur avant exécution, opération APPROVED non close',
    operatorExists(candidateEmail) === false
      && operationRow(dualCreateOpId, 'approval_state') === 'APPROVED'
      && operationRow(dualCreateOpId, 'execution_state') === 'APPROVED'
      && operationRow(dualCreateOpId, 'completed_at') === '',
    operationRow(dualCreateOpId, 'execution_state'));

  const executed = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', createBody, {
    idem: dualCreateKey,
  });
  t.check('exécution par le demandeur avec la même clé et un step-up frais → 200 (secret remis)',
    executed.status === 200 && executed.body.operator?.email === candidateEmail
      && executed.body.operator?.roles?.includes('ADMIN') && typeof executed.body.totpSecret === 'string'
      && executed.body.recoveryCodes?.length === 3,
    `${executed.status} ${code(executed.body)}`);
  const createdId = executed.body.operator?.id ?? '';
  t.check('effet appliqué une seule fois', operatorExists(candidateEmail) === true
    && psql(database, `select count(*) from cc_operator where email = '${candidateEmail}'`) === '1');
  t.check('opération complétée : APPROVED/SUCCEEDED, décideur, hash et résumé canoniques',
    operationRow(dualCreateOpId, 'approval_state') === 'APPROVED'
      && operationRow(dualCreateOpId, 'execution_state') === 'SUCCEEDED'
      && operationRow(dualCreateOpId, 'decided_by') === state.admin2Id
      && operationRow(dualCreateOpId, 'length(payload_hash)') === '64'
      && operationRow(dualCreateOpId, "payload_summary->>'approvalMode'") === 'DUAL_CONTROL'
      && operationRow(dualCreateOpId, 'decision_reason') === 'Approbation du second administrateur'
      && operationRow(dualCreateOpId, 'expires_at') !== ''
      && operationRow(dualCreateOpId, 'completed_at') !== '',
    `${operationRow(dualCreateOpId, 'approval_state')}/${operationRow(dualCreateOpId, 'execution_state')} ${operationRow(dualCreateOpId, 'decided_by')}`);
  t.check('audit OPERATOR_CREATED porte la trace du double contrôle',
    auditMeta('OPERATOR_CREATED', createdId, 'approvalMode') === 'DUAL_CONTROL'
      && auditMeta('OPERATOR_CREATED', createdId, 'approverOperatorId') === state.admin2Id
      && auditMeta('OPERATOR_CREATED', createdId, 'approvalOperationId') === dualCreateOpId,
    `${auditMeta('OPERATOR_CREATED', createdId, 'approvalMode')} ${auditMeta('OPERATOR_CREATED', createdId, 'approverOperatorId')}`);

  const executeReplay = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', createBody, {
    idem: dualCreateKey,
  });
  t.check('rejeu après exécution → 200 même opérateur, aucun secret réaffiché',
    executeReplay.status === 200 && executeReplay.body.operator?.id === createdId
      && executeReplay.body.totpSecret == null && executeReplay.body.recoveryCodes?.length === 0,
    `${executeReplay.status} ${code(executeReplay.body)}`);

  const opView = await admin2.get(`/control/v1/operator/operations/${dualCreateOpId}`);
  const summary = typeof opView.body.payloadSummary === 'string'
    ? JSON.parse(opView.body.payloadSummary) : opView.body.payloadSummary;
  t.check('vue opération : statuts, approbateur, résumé DUAL_CONTROL, empreinte',
    opView.status === 200 && opView.body.approvalState === 'APPROVED' && opView.body.executionState === 'SUCCEEDED'
      && opView.body.decidedBy === state.admin2Id && Boolean(opView.body.completedAt)
      && /^[0-9a-f]{64}$/.test(opView.body.payloadHash ?? '') && summary?.approvalMode === 'DUAL_CONTROL',
    `${opView.status} ${code(opView.body)}`);
});

await t.run('double contrôle : rotation de clé de signature soumise à approbation', async () => {
  const keyBefore = (await licenseKey()).keyId;
  const rotateKey = 'idem-dual-rotate-' + randomUUID();
  const pending = await postAs(admin1, state.admin1Totp, '/control/v1/operator/signing-keys/rotate', { reason }, {
    idem: rotateKey,
  });
  const opId = pending.body.operationId ?? '';
  t.check('rotation avec 2 ADMIN → 202 en attente',
    pending.status === 202 && pending.body.operationType === 'SIGNING_KEY_ROTATE' && /^[0-9a-f-]{36}$/.test(opId),
    `${pending.status} ${code(pending.body)}`);
  t.check('aucune rotation tant que la demande est en attente', (await licenseKey()).keyId === keyBefore);
  const approved = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation de la rotation de cle',
  }, { idem: 'idem-approve-rotate-' + randomUUID() });
  t.check('rotation approuvée → 200 APPROVED', approved.status === 200 && approved.body.approvalState === 'APPROVED',
    `${approved.status} ${code(approved.body)}`);
  const executed = await postAs(admin1, state.admin1Totp, '/control/v1/operator/signing-keys/rotate', { reason }, {
    idem: rotateKey,
  });
  t.check('exécution de la rotation → 200 nouvelle clé ACTIVE, ancienne clé retirée',
    executed.status === 200 && executed.body.newKeyId !== keyBefore && executed.body.previousKeyId === keyBefore
      && executed.body.status === 'ACTIVE',
    `${executed.status} ${code(executed.body)}`);
  t.check('clé publique servie = nouvelle clé', (await licenseKey()).keyId === executed.body.newKeyId);
  const replay = await postAs(admin1, state.admin1Totp, '/control/v1/operator/signing-keys/rotate', { reason }, {
    idem: rotateKey,
  });
  t.check('rejeu idempotent de la rotation → même clé',
    replay.status === 200 && replay.body.newKeyId === executed.body.newKeyId,
    `${replay.status} ${code(replay.body)}`);
  t.check('opération de rotation complétée en double contrôle',
    operationRow(opId, 'execution_state') === 'SUCCEEDED'
      && operationRow(opId, 'decided_by') === state.admin2Id
      && auditMeta('SIGNING_KEY_ROTATED', executed.body.newKeyId, 'approvalMode') === 'DUAL_CONTROL',
    `${operationRow(opId, 'execution_state')} ${auditMeta('SIGNING_KEY_ROTATED', executed.body.newKeyId, 'approvalMode')}`);
});

await t.run('rejet : motif, rejeu, non-exécution et audit', async () => {
  const rejectedBody = {
    email: 'approvals-rejete@example.test',
    displayName: 'Administrateur Rejete',
    roles: ['ADMIN'],
    temporaryPassword: candidatePassword,
    reason,
  };
  const key = 'idem-reject-' + randomUUID();
  const pending = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', rejectedBody, { idem: key });
  const opId = pending.body.operationId ?? '';
  t.check('demande à rejeter en attente', pending.status === 202 && Boolean(opId), `${pending.status} ${code(pending.body)}`);
  const rejectKey = 'idem-reject-decision-' + randomUUID();
  const rejected = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/reject`, {
    reason: 'Refus du second administrateur',
  }, { idem: rejectKey });
  t.check('rejet par un ADMIN distinct → 200 REJECTED',
    rejected.status === 200 && rejected.body.approvalState === 'REJECTED'
      && rejected.body.decidedBy === state.admin2Id && rejected.body.decisionReason === 'Refus du second administrateur',
    `${rejected.status} ${code(rejected.body)}`);
  t.check('rejet tracé APPROVAL_REJECTED',
    auditMeta('APPROVAL_REJECTED', opId, 'approverOperatorId') === state.admin2Id,
    auditMeta('APPROVAL_REJECTED', opId, 'approverOperatorId'));
  const rejectReplay = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/reject`, {
    reason: 'Refus du second administrateur',
  }, { idem: rejectKey });
  t.check('rejeu du rejet par le même approbateur → 200 idempotent',
    rejectReplay.status === 200 && rejectReplay.body.approvalState === 'REJECTED',
    `${rejectReplay.status} ${code(rejectReplay.body)}`);
  const executeRejected = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', rejectedBody, {
    idem: key,
  });
  t.check('exécution d une demande rejetée → 409 CC.APPROVAL_REJECTED',
    executeRejected.status === 409 && executeRejected.body.code === 'CC.APPROVAL_REJECTED',
    `${executeRejected.status} ${code(executeRejected.body)}`);
  const approveAfterReject = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation tardive interdite',
  });
  t.check('approbation après rejet → 409 CC.CONFLICT',
    approveAfterReject.status === 409 && approveAfterReject.body.code === 'CC.CONFLICT',
    `${approveAfterReject.status} ${code(approveAfterReject.body)}`);
  t.check('aucun opérateur créé pour une demande rejetée', operatorExists(rejectedBody.email) === false);
});

await t.run('annulation : réservée au demandeur, traçabilité et non-exécution', async () => {
  const cancelBody = {
    email: 'approvals-annule@example.test',
    displayName: 'Administrateur Annule',
    roles: ['ADMIN'],
    temporaryPassword: candidatePassword,
    reason,
  };
  const key = 'idem-cancel-' + randomUUID();
  const pending = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', cancelBody, { idem: key });
  const opId = pending.body.operationId ?? '';
  t.check('demande à annuler en attente', pending.status === 202 && Boolean(opId), `${pending.status} ${code(pending.body)}`);

  const byOther = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/cancel`, {}, {
    idem: 'idem-cancel-other-' + randomUUID(),
  });
  t.check('annulation par un autre administrateur → 403 CC.APPROVAL_FORBIDDEN',
    byOther.status === 403 && byOther.body.code === 'CC.APPROVAL_FORBIDDEN',
    `${byOther.status} ${code(byOther.body)}`);
  const noIdem = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${opId}/cancel`, {}, { idem: null });
  t.check('annulation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${noIdem.status} ${code(noIdem.body)}`);
  const cancelKey = 'idem-cancel-decision-' + randomUUID();
  const cancelled = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${opId}/cancel`, {}, {
    idem: cancelKey,
  });
  t.check('annulation par le demandeur → 200 CANCELLED',
    cancelled.status === 200 && cancelled.body.approvalState === 'CANCELLED',
    `${cancelled.status} ${code(cancelled.body)}`);
  t.check('annulation tracée APPROVAL_CANCELLED par le demandeur',
    auditCount('APPROVAL_CANCELLED', opId) >= 1 && auditMeta('APPROVAL_CANCELLED', opId, 'requestedBy') === state.admin1Id,
    `${auditCount('APPROVAL_CANCELLED', opId)} ${auditMeta('APPROVAL_CANCELLED', opId, 'requestedBy')}`);
  const cancelReplay = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${opId}/cancel`, {}, {
    idem: cancelKey,
  });
  t.check('rejeu de l annulation → 200 idempotent',
    cancelReplay.status === 200 && cancelReplay.body.approvalState === 'CANCELLED',
    `${cancelReplay.status} ${code(cancelReplay.body)}`);
  const executeCancelled = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', cancelBody, {
    idem: key,
  });
  t.check('exécution d une demande annulée → 409 CC.APPROVAL_CANCELLED',
    executeCancelled.status === 409 && executeCancelled.body.code === 'CC.APPROVAL_CANCELLED',
    `${executeCancelled.status} ${code(executeCancelled.body)}`);
  const approveAfterCancel = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation apres annulation',
  });
  t.check('approbation après annulation → 409 CC.CONFLICT',
    approveAfterCancel.status === 409 && approveAfterCancel.body.code === 'CC.CONFLICT',
    `${approveAfterCancel.status} ${code(approveAfterCancel.body)}`);
  t.check('aucun opérateur créé pour une demande annulée', operatorExists(cancelBody.email) === false);
});

await t.run('expiration : APPROVAL_EXPIRED, passage EXPIRED audité et non-exécution', async () => {
  const expireBody = {
    email: 'approvals-expire@example.test',
    displayName: 'Administrateur Expire',
    roles: ['ADMIN'],
    temporaryPassword: candidatePassword,
    reason,
  };
  const key = 'idem-expire-' + randomUUID();
  const pending = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', expireBody, { idem: key });
  const opId = pending.body.operationId ?? '';
  t.check('demande avec TTL renseigné', pending.status === 202 && Boolean(opId)
    && Date.parse(pending.body.expiresAt) > Date.now(),
    `${pending.status} ${code(pending.body)}`);
  psql(database, `update cc_operation set expires_at = now() - interval '2 minutes' where id = '${opId}'`);
  const approveLate = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation apres echeance',
  }, { idem: 'idem-approve-late-' + randomUUID() });
  t.check('approbation d une demande échue → 409 CC.APPROVAL_EXPIRED',
    approveLate.status === 409 && approveLate.body.code === 'CC.APPROVAL_EXPIRED',
    `${approveLate.status} ${code(approveLate.body)}`);
  t.check('passage EXPIRED persisté et audité APPROVAL_EXPIRED',
    operationRow(opId, 'approval_state') === 'EXPIRED'
      && operationRow(opId, 'execution_state') === 'EXPIRED'
      && auditCount('APPROVAL_EXPIRED', opId) >= 1,
    `${operationRow(opId, 'approval_state')} ${auditCount('APPROVAL_EXPIRED', opId)}`);
  const executeLate = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', expireBody, { idem: key });
  t.check('exécution d une demande échue → 409 CC.APPROVAL_EXPIRED',
    executeLate.status === 409 && executeLate.body.code === 'CC.APPROVAL_EXPIRED',
    `${executeLate.status} ${code(executeLate.body)}`);
  const expiredView = await admin1.get(`/control/v1/operator/approvals/${opId}`);
  t.check('vue approbation : état EXPIRED',
    expiredView.status === 200 && expiredView.body.approvalState === 'EXPIRED',
    `${expiredView.status} ${code(expiredView.body)}`);
  t.check('aucun opérateur créé pour une demande échue', operatorExists(expireBody.email) === false);
});

await t.run('action non sensible exécutée immédiatement malgré le double contrôle armé', async () => {
  const soloBody = {
    email: 'approvals-solo@example.test',
    displayName: 'Operateur Simple',
    roles: ['OPERATOR'],
    temporaryPassword: candidatePassword,
    reason,
  };
  const created = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', soloBody, {
    idem: 'idem-solo-op-' + randomUUID(),
  });
  t.check('création OPERATOR avec 2 ADMIN → 200 immédiat',
    created.status === 200 && created.body.operator?.roles?.includes('OPERATOR') === true
      && typeof created.body.totpSecret === 'string',
    `${created.status} ${code(created.body)}`);
  const soloId = created.body.operator?.id ?? '';
  const soloOpId = auditMeta('OPERATOR_CREATED', soloId, 'operationId');
  t.check('opération non sensible : NOT_REQUIRED, sans marqueur SINGLE_OPERATOR',
    operationRow(soloOpId, 'approval_state') === 'NOT_REQUIRED'
      && operationRow(soloOpId, 'payload_summary') === ''
      && auditMeta('OPERATOR_CREATED', soloId, 'approvalMode') === '',
    `${operationRow(soloOpId, 'approval_state')} ${auditMeta('OPERATOR_CREATED', soloId, 'approvalMode')}`);
});

await t.run('liste et détail des approbations : filtres, pagination, erreurs', async () => {
  const list1Body = {
    email: 'approvals-liste1@example.test',
    displayName: 'Liste Un',
    roles: ['ADMIN'],
    temporaryPassword: candidatePassword,
    reason,
  };
  const list2Body = { ...list1Body, email: 'approvals-liste2@example.test', displayName: 'Liste Deux' };
  const key1 = 'idem-list1-' + randomUUID();
  const key2 = 'idem-list2-' + randomUUID();
  const pending1 = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', list1Body, { idem: key1 });
  const pending2 = await postAs(admin1, state.admin1Totp, '/control/v1/operator/operators', list2Body, { idem: key2 });
  const op1 = pending1.body.operationId ?? '';
  const op2 = pending2.body.operationId ?? '';
  t.check('deux demandes en attente pour paginer', pending1.status === 202 && pending2.status === 202 && Boolean(op1) && Boolean(op2),
    `${pending1.status}/${pending2.status}`);

  const all = await admin1.get('/control/v1/operator/approvals');
  t.check('liste par défaut PENDING_APPROVAL : les deux demandes présentes',
    all.status === 200 && all.body.items?.length >= 2
      && all.body.items.some((item) => item.operationId === op1)
      && all.body.items.some((item) => item.operationId === op2),
    `${all.status} ${code(all.body)}`);
  const first = await admin1.get('/control/v1/operator/approvals?state=PENDING_APPROVAL&limit=1');
  t.check('pagination limit=1 → un élément et curseur suivant',
    first.status === 200 && first.body.items?.length === 1 && typeof first.body.nextCursor === 'string'
      && first.body.nextCursor === first.body.items[0].operationId,
    `${first.status} ${code(first.body)}`);
  const second = await admin1.get(`/control/v1/operator/approvals?state=PENDING_APPROVAL&limit=1&cursor=${first.body.nextCursor}`);
  t.check('page suivante par curseur : l autre demande, plus de curseur',
    second.status === 200 && second.body.items?.length === 1 && second.body.nextCursor == null
      && second.body.items[0].operationId !== first.body.items[0].operationId
      && [op1, op2].includes(second.body.items[0].operationId),
    `${second.status} ${code(second.body)}`);

  const approvedList = await admin1.get('/control/v1/operator/approvals?state=APPROVED');
  t.check('filtre APPROVED accepté, sans les demandes en attente',
    approvedList.status === 200 && Array.isArray(approvedList.body.items)
      && !approvedList.body.items.some((item) => item.operationId === op1 || item.operationId === op2),
    `${approvedList.status} ${code(approvedList.body)}`);
  const badState = await admin1.get('/control/v1/operator/approvals?state=REJECTED');
  t.check('état de filtre invalide → 400 CC.VALIDATION_FAILED',
    badState.status === 400 && badState.body.code === 'CC.VALIDATION_FAILED',
    `${badState.status} ${code(badState.body)}`);
  const badCursor = await admin1.get('/control/v1/operator/approvals?cursor=pas-un-uuid');
  t.check('curseur invalide → 400 CC.VALIDATION_FAILED',
    badCursor.status === 400 && badCursor.body.code === 'CC.VALIDATION_FAILED',
    `${badCursor.status} ${code(badCursor.body)}`);

  const detail = await admin2.get(`/control/v1/operator/approvals/${op1}`);
  t.check('détail approbation : demande, demandeur, résumé et échéance',
    detail.status === 200 && detail.body.operationId === op1 && detail.body.requestedBy === state.admin1Id
      && detail.body.approvalState === 'PENDING_APPROVAL' && detail.body.payloadSummary?.email === list1Body.email
      && detail.body.payloadSummary?.approvalMode === 'DUAL_CONTROL',
    `${detail.status} ${code(detail.body)}`);
  const badId = await admin1.get('/control/v1/operator/approvals/pas-un-uuid');
  t.check('identifiant invalide → 400 CC.VALIDATION_FAILED',
    badId.status === 400 && badId.body.code === 'CC.VALIDATION_FAILED', `${badId.status} ${code(badId.body)}`);
  const unknown = await admin1.get(`/control/v1/operator/approvals/${randomUUID()}`);
  t.check('demande inconnue → 404 CC.NOT_FOUND',
    unknown.status === 404 && unknown.body.code === 'CC.NOT_FOUND', `${unknown.status} ${code(unknown.body)}`);

  const cancel1 = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${op1}/cancel`, {}, {
    idem: 'idem-cancel-list1-' + randomUUID(),
  });
  const cancel2 = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${op2}/cancel`, {}, {
    idem: 'idem-cancel-list2-' + randomUUID(),
  });
  t.check('nettoyage : demandes de liste annulées',
    cancel1.status === 200 && cancel2.status === 200,
    `${cancel1.status}/${cancel2.status}`);
});

await t.run('changement de rôles : validations et action non sensible immédiate', async () => {
  const missingIdem = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['ADMIN'],
    reason,
  }, { idem: null });
  t.check('changement de rôles sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    missingIdem.status === 400 && missingIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${missingIdem.status} ${code(missingIdem.body)}`);
  const noStepUp = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['ADMIN'],
    reason,
  }, { stepUp: false });
  t.check('changement de rôles sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStepUp.status === 403 && noStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${noStepUp.status} ${code(noStepUp.body)}`);
  const invalidRole = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['ROOT'],
    reason,
  });
  t.check('rôle inconnu → 400 CC.VALIDATION_FAILED',
    invalidRole.status === 400 && invalidRole.body.code === 'CC.VALIDATION_FAILED',
    `${invalidRole.status} ${code(invalidRole.body)}`);
  const emptyRoles = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: [],
    reason,
  });
  t.check('liste de rôles vide → 400 CC.VALIDATION_FAILED',
    emptyRoles.status === 400 && emptyRoles.body.code === 'CC.VALIDATION_FAILED',
    `${emptyRoles.status} ${code(emptyRoles.body)}`);
  const sameRoles = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['OPERATOR'],
    reason,
  });
  t.check('rôles inchangés → 409 CC.CONFLICT',
    sameRoles.status === 409 && sameRoles.body.code === 'CC.CONFLICT',
    `${sameRoles.status} ${code(sameRoles.body)}`);
  const selfRoles = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.admin1Id}/roles`, {
    roles: ['OPERATOR'],
    reason,
  });
  t.check('modification de ses propres rôles → 409 CC.CONFLICT',
    selfRoles.status === 409 && selfRoles.body.code === 'CC.CONFLICT',
    `${selfRoles.status} ${code(selfRoles.body)}`);

  const changed = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['OPERATOR', 'AUDITOR'],
    reason,
  }, { idem: 'idem-roles-1-' + randomUUID() });
  t.check('rôles non ADMIN sur cible non ADMIN → 200 immédiat (rôles triés)',
    changed.status === 200 && changed.body.roles?.join(',') === 'AUDITOR,OPERATOR',
    `${changed.status} ${code(changed.body)}`);
  t.check('audit OPERATOR_ROLES_CHANGED : avant/après et absence de double contrôle',
    auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'rolesBefore') === 'OPERATOR'
      && auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'rolesAfter') === 'AUDITOR,OPERATOR'
      && auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'approvalMode') === '',
    `${auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'rolesBefore')} -> ${auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'rolesAfter')}`);
  const reverted = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, {
    roles: ['OPERATOR'],
    reason,
  }, { idem: 'idem-roles-2-' + randomUUID() });
  t.check('retour au rôle OPERATOR → 200', reverted.status === 200 && reverted.body.roles?.join(',') === 'OPERATOR',
    `${reverted.status} ${code(reverted.body)}`);
});

await t.run('changement de rôles vers ADMIN : double contrôle puis droits effectifs', async () => {
  const promoBody = { roles: ['ADMIN'], reason: 'Promotion controlee de l operateur' };
  const promoKey = 'idem-promo-' + randomUUID();
  const pending = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, promoBody, {
    idem: promoKey,
  });
  const opId = pending.body.operationId ?? '';
  t.check('promotion ADMIN → 202 en attente',
    pending.status === 202 && pending.body.operationType === 'OPERATOR_ROLES_CHANGE',
    `${pending.status} ${code(pending.body)}`);
  t.check('rôles inchangés pendant l attente',
    psql(database, `select array_to_string(array(select x from unnest((select roles from cc_operator where id = '${state.opId}')) x order by x), ',')`) === 'OPERATOR');
  const approved = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation de la promotion',
  }, { idem: 'idem-approve-promo-' + randomUUID() });
  t.check('promotion approuvée → 200 APPROVED', approved.status === 200 && approved.body.approvalState === 'APPROVED',
    `${approved.status} ${code(approved.body)}`);
  const executed = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.opId}/roles`, promoBody, {
    idem: promoKey,
  });
  t.check('exécution de la promotion → 200 rôle ADMIN',
    executed.status === 200 && executed.body.roles?.join(',') === 'ADMIN',
    `${executed.status} ${code(executed.body)}`);
  t.check('promotion tracée en double contrôle',
    auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'approvalMode') === 'DUAL_CONTROL'
      && auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'approverOperatorId') === state.admin2Id,
    auditMeta('OPERATOR_ROLES_CHANGED', state.opId, 'approvalMode'));
  const me = await sessionOp.get('/control/v1/operator/me');
  t.check('session existante : nouveaux droits admin et audit.read immédiats',
    me.status === 200 && me.body.permissions?.includes('admin') && me.body.permissions?.includes('audit.read'),
    JSON.stringify(me.body.permissions));
  const operators = await sessionOp.get('/control/v1/operator/operators');
  t.check('troisième ADMIN : liste des opérateurs accessible',
    operators.status === 200 && Array.isArray(operators.body) && operators.body.length >= 5,
    `${operators.status} ${Array.isArray(operators.body) ? operators.body.length : code(operators.body)}`);
});

await t.run('approbateur interdit : la cible ADMIN et le demandeur sont exclus', async () => {
  const disableBody = { reason: 'Desactivation controlee du second administrateur' };
  const pending = await postAs(admin1, state.admin1Totp, `/control/v1/operator/operators/${state.admin2Id}/disable`, disableBody);
  const opId = pending.body.operationId ?? '';
  t.check('désactivation d un ADMIN avec troisième ADMIN éligible → 202',
    pending.status === 202 && pending.body.operationType === 'OPERATOR_DISABLE',
    `${pending.status} ${code(pending.body)}`);
  const byTarget = await postAs(admin2, state.admin2Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Auto approbation de la cible',
  }, { idem: 'idem-target-approve-' + randomUUID() });
  t.check('approbation par la cible → 403 CC.APPROVAL_FORBIDDEN',
    byTarget.status === 403 && byTarget.body.code === 'CC.APPROVAL_FORBIDDEN',
    `${byTarget.status} ${code(byTarget.body)}`);
  const byRequester = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Auto approbation du demandeur',
  }, { idem: 'idem-requester-approve-' + randomUUID() });
  t.check('approbation par le demandeur → 403 CC.APPROVAL_FORBIDDEN',
    byRequester.status === 403 && byRequester.body.code === 'CC.APPROVAL_FORBIDDEN',
    `${byRequester.status} ${code(byRequester.body)}`);
  const byThird = await sessionOp.post(`/control/v1/operator/approvals/${opId}/approve`, {
    reason: 'Approbation par le troisieme administrateur',
  }, { stepUpCode: totp(state.opTotp, Date.now()), idempotencyKey: 'idem-third-approve-' + randomUUID() });
  t.check('approbation par le troisième ADMIN éligible → 200 APPROVED',
    byThird.status === 200 && byThird.body.approvalState === 'APPROVED' && byThird.body.decidedBy === state.opId,
    `${byThird.status} ${code(byThird.body)}`);
  const cancelApproved = await postAs(admin1, state.admin1Totp, `/control/v1/operator/approvals/${opId}/cancel`, {}, {
    idem: 'idem-cancel-approved-' + randomUUID(),
  });
  t.check('annulation d une demande approuvée (non exécutée) → 409 CC.CONFLICT',
    cancelApproved.status === 409 && cancelApproved.body.code === 'CC.CONFLICT',
    `${cancelApproved.status} ${code(cancelApproved.body)}`);
  const approvedList = await admin1.get('/control/v1/operator/approvals?state=APPROVED');
  t.check('liste APPROVED expose la demande approuvée non exécutée',
    approvedList.status === 200 && approvedList.body.items?.some((item) => item.operationId === opId
      && item.approvalState === 'APPROVED' && item.decidedBy === state.opId),
    `${approvedList.status} ${code(approvedList.body)}`);
  const stillActive = await admin2.get('/control/v1/operator/me');
  t.check('la cible reste ACTIVE tant que la demande n est pas exécutée', stillActive.status === 200,
    `statut ${stillActive.status}`);
});

let opClients;
let opSessions;
await t.run('plafond de 5 sessions actives : éviction de la plus ancienne et audit', async () => {
  const initial = await admin1.get(`/control/v1/operator/operators/${state.opId}/sessions`);
  t.check('une seule session active après promotion', initial.status === 200 && initial.body.length === 1,
    `${initial.status} ${JSON.stringify(initial.body)}`);
  opClients = [sessionOp];
  for (const [i, addr] of [[1, IP.op1], [2, IP.op2], [3, IP.op3], [4, IP.op4]]) {
    const s = await signIn(state.base, opEmail, opFinalPassword, state.opTotp, addr);
    t.check(`session ${i + 1}/5 ouverte`, s.mfa.status === 200, `statut ${s.mfa.status} ${code(s.mfa.body)}`);
    opClients.push(s.client);
  }
  const five = await admin1.get(`/control/v1/operator/operators/${state.opId}/sessions`);
  opSessions = (five.body ?? []).map((row) => row.sessionId);
  t.check('cinq sessions actives listées pour l opérateur', five.status === 200 && opSessions.length === 5,
    `${five.status} ${opSessions.length}`);
  t.check('aucune session marquée current pour un autre administrateur',
    five.body.every((row) => row.current === false), JSON.stringify(five.body));
  t.check('métadonnées de session présentes (IP, user-agent, échéance)',
    five.body.every((row) => typeof row.ipAddress === 'string' && typeof row.expiresAt === 'string'),
    JSON.stringify(five.body[0]));

  const sixth = await signIn(state.base, opEmail, opFinalPassword, state.opTotp, IP.op5);
  t.check('sixième connexion acceptée après éviction', sixth.mfa.status === 200,
    `statut ${sixth.mfa.status} ${code(sixth.mfa.body)}`);
  opClients.push(sixth.client);
  const after = await admin1.get(`/control/v1/operator/operators/${state.opId}/sessions`);
  const afterIds = (after.body ?? []).map((row) => row.sessionId);
  const evictedId = opSessions.find((id) => !afterIds.includes(id));
  const createdId = afterIds.find((id) => !opSessions.includes(id));
  t.check('toujours 5 sessions actives, la plus ancienne évincée et la nouvelle présente',
    after.status === 200 && afterIds.length === 5 && Boolean(evictedId) && Boolean(createdId)
      && evictedId === opSessions[0],
    `avant ${opSessions.length} après ${afterIds.length} évincée ${evictedId}`);
  const evictedClient = opClients[0];
  t.check('session évincée refusée → 401', (await evictedClient.get('/control/v1/operator/me')).status === 401);
  t.check('sessions conservées toujours valides → 200',
    (await opClients[1].get('/control/v1/operator/me')).status === 200
      && (await opClients[2].get('/control/v1/operator/me')).status === 200
      && (await sixth.client.get('/control/v1/operator/me')).status === 200);
  t.check('audit OPERATOR_SESSION_EVICTED avec identifiant évincé et plafond',
    auditCount('OPERATOR_SESSION_EVICTED', state.opId) >= 1
      && auditMeta('OPERATOR_SESSION_EVICTED', state.opId, 'evictedSessionId') === evictedId
      && auditMeta('OPERATOR_SESSION_EVICTED', state.opId, 'maxSessions') === '5',
    `${auditCount('OPERATOR_SESSION_EVICTED', state.opId)} ${auditMeta('OPERATOR_SESSION_EVICTED', state.opId, 'evictedSessionId')}`);
  const listed = await admin1.get('/control/v1/operator/operators');
  const row = listed.body.find((item) => item.id === state.opId);
  t.check('compteur activeSessions = 5 dans la liste des opérateurs', row?.activeSessions === 5,
    JSON.stringify(row));
  // La session évincée est la première créée : les index restants correspondent aux clients 1..5.
  opSessions = afterIds;
  opClients = opClients.slice(1);
});

await t.run('révocation ciblée d une session : contrôle simple, rejeu, erreurs', async () => {
  const denied = await sessionOp.get(`/control/v1/operator/operators/${state.opId}/sessions`);
  t.check('session déjà évincée : accès admin refusé → 401', denied.status === 401, `statut ${denied.status}`);
  const audDenied = await auditor.get(`/control/v1/operator/operators/${state.opId}/sessions`);
  t.check('AUDITOR sur les sessions → 403 CC.FORBIDDEN',
    audDenied.status === 403 && audDenied.body.code === 'CC.FORBIDDEN', `${audDenied.status} ${code(audDenied.body)}`);
  const otherDenied = await opClients[0].get(`/control/v1/operator/operators/${state.opId}/sessions`);
  t.check('ADMIN sur ses propres sessions → 200', otherDenied.status === 200 && Array.isArray(otherDenied.body),
    `${otherDenied.status} ${code(otherDenied.body)}`);

  const targetId = opSessions[2];
  const targetClient = opClients[2];
  const revokePath = `/control/v1/operator/operators/${state.opId}/sessions/${targetId}/revoke`;
  const missingIdem = await postAs(admin1, state.admin1Totp, revokePath, { reason }, { idem: null });
  t.check('révocation ciblée sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    missingIdem.status === 400 && missingIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${missingIdem.status} ${code(missingIdem.body)}`);
  const noStepUp = await postAs(admin1, state.admin1Totp, revokePath, { reason }, { stepUp: false });
  t.check('révocation ciblée sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStepUp.status === 403 && noStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${noStepUp.status} ${code(noStepUp.body)}`);
  const shortReason = await postAs(admin1, state.admin1Totp, revokePath, { reason: 'court' });
  t.check('révocation ciblée avec motif trop court → 400 CC.VALIDATION_FAILED',
    shortReason.status === 400 && shortReason.body.code === 'CC.VALIDATION_FAILED',
    `${shortReason.status} ${code(shortReason.body)}`);

  const revokeKey = 'idem-session-revoke-' + randomUUID();
  const revoked = await postAs(admin1, state.admin1Totp, revokePath, { reason }, { idem: revokeKey });
  t.check('révocation ciblée → 200 SessionRevokedView',
    revoked.status === 200 && revoked.body.operatorId === state.opId && revoked.body.sessionId === targetId,
    `${revoked.status} ${code(revoked.body)}`);
  t.check('session révoquée refusée immédiatement → 401',
    (await targetClient.get('/control/v1/operator/me')).status === 401);
  t.check('autres sessions intactes → 200',
    (await opClients[0].get('/control/v1/operator/me')).status === 200
      && (await opClients[4].get('/control/v1/operator/me')).status === 200);
  t.check('opération OPERATOR_SESSION_REVOKE tracée en contrôle simple',
    auditMeta('OPERATOR_SESSION_REVOKED', state.opId, 'sessionId') === targetId
      && auditMeta('OPERATOR_SESSION_REVOKED', state.opId, 'approvalMode') === 'SINGLE_OPERATOR',
    `${auditMeta('OPERATOR_SESSION_REVOKED', state.opId, 'sessionId')} ${auditMeta('OPERATOR_SESSION_REVOKED', state.opId, 'approvalMode')}`);
  const revokeOpId = auditMeta('OPERATOR_SESSION_REVOKED', state.opId, 'operationId');
  t.check('aucune entrée d approbation pour la révocation ciblée',
    operationRow(revokeOpId, 'operation_type') === 'OPERATOR_SESSION_REVOKE'
      && operationRow(revokeOpId, 'approval_state') === 'NOT_REQUIRED',
    `${operationRow(revokeOpId, 'operation_type')} ${operationRow(revokeOpId, 'approval_state')}`);
  const replay = await postAs(admin1, state.admin1Totp, revokePath, { reason }, { idem: revokeKey });
  t.check('rejeu idempotent de la révocation → même vue',
    replay.status === 200 && replay.body.operatorId === state.opId && replay.body.sessionId === targetId,
    `${replay.status} ${code(replay.body)}`);
  const reuseKey = await postAs(admin1, state.admin1Totp,
    `/control/v1/operator/operators/${state.opId}/sessions/${opSessions[3]}/revoke`, { reason }, { idem: revokeKey });
  t.check('même clé pour une autre session → 409 CC.CONFLICT',
    reuseKey.status === 409 && reuseKey.body.code === 'CC.CONFLICT', `${reuseKey.status} ${code(reuseKey.body)}`);
  const unknownSession = await postAs(admin1, state.admin1Totp,
    `/control/v1/operator/operators/${state.opId}/sessions/${randomUUID()}/revoke`, { reason });
  t.check('session inconnue ou déjà révoquée → 404 CC.NOT_FOUND',
    unknownSession.status === 404 && unknownSession.body.code === 'CC.NOT_FOUND',
    `${unknownSession.status} ${code(unknownSession.body)}`);
  const listed = await admin1.get('/control/v1/operator/operators');
  const row = listed.body.find((item) => item.id === state.opId);
  t.check('compteur activeSessions = 4 après révocation ciblée', row?.activeSessions === 4, JSON.stringify(row));
});

await t.run('chaîne d audit complète et cohérence finale', async () => {
  const actions = psql(database, "select string_agg(distinct action, ',' order by action) from cc_audit_event");
  for (const action of [
    'APPROVAL_REQUESTED',
    'APPROVAL_GRANTED',
    'APPROVAL_REJECTED',
    'APPROVAL_CANCELLED',
    'APPROVAL_EXPIRED',
    'OPERATOR_ROLES_CHANGED',
    'OPERATOR_SESSION_EVICTED',
    'OPERATOR_SESSION_REVOKED',
  ]) {
    t.check('audit : ' + action, actions.includes(action), actions);
  }
  const approvalModes = psql(database,
    "select string_agg(distinct metadata->>'approvalMode', ',') from cc_audit_event where metadata ? 'approvalMode'");
  t.check('modes d approbation tracés : SINGLE_OPERATOR et DUAL_CONTROL',
    approvalModes.includes('SINGLE_OPERATOR') && approvalModes.includes('DUAL_CONTROL'), approvalModes);
  const opTypes = psql(database,
    "select string_agg(distinct operation_type, ',' order by operation_type) from cc_operation");
  for (const type of [
    'OPERATOR_CREATE',
    'OPERATOR_ROLES_CHANGE',
    'OPERATOR_DISABLE',
    'SIGNING_KEY_ROTATE',
    'OPERATOR_SESSION_REVOKE',
  ]) {
    t.check('opération persistée : ' + type, opTypes.includes(type), opTypes);
  }
  const audit = await auditor.get('/control/v1/operator/audit?limit=100');
  t.check('page d audit lisible par AUDITOR avec métadonnées structurées',
    audit.status === 200 && audit.body.items?.some((item) => item.action === 'APPROVAL_GRANTED'
      && item.targetType === 'OPERATION' && typeof item.metadata?.operationId === 'string'),
    `${audit.status} ${code(audit.body)}`);
});

await t.run("vérification de la chaîne d'audit (--verify-audit)", async () => {
  server.stop();
  const result = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env, encoding: 'utf8' });
  t.check('chaîne d audit valide (exit 0)', result.status === 0,
    `exit ${result.status} ${(result.stdout ?? '').slice(-200)} ${(result.stderr ?? '').slice(-200)}`);
});

const ok = t.summary('E2E Approbations L11');
server?.stop();
process.exit(ok ? 0 : 1);
