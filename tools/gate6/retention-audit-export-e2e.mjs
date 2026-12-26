// Preuve E2E L20 / CC-ADR-030 : rétention et archivage d'exploitation — purge planifiée et manuelle
// ADMIN des données périssables (tentatives de connexion, sessions closes, codes/jetons OIDC morts,
// livraisons d'alertes), suppression par lots bornée, rejeu idempotent, export CSV audité du journal
// d'audit (lecture seule, intégrité vérifiable hors ligne par recalcul de la chaîne), aucune migration.
// Usage : node tools/gate6/retention-audit-export-e2e.mjs
import { randomUUID, createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  jarPath,
  openSession,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_RETENTION_DATABASE ?? 'authority_cc_gate6_retention';
const port = 8113;
const email = 'retention-admin@example.test';
const password = 'Retention-Admin-Password-2026!';
const opEmail = 'retention-operator@example.test';
const opPassword = 'Retention-Operator-Temp-2026!';
const opNewPassword = 'Retention-Operator-Final-2026!';
const audEmail = 'retention-auditor@example.test';
const audPassword = 'Retention-Auditor-Temp-2026!';
const audNewPassword = 'Retention-Auditor-Final-2026!';
const reason = 'Test purge de rétention L20';
const GENESIS = '0'.repeat(64);

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  adminId: '',
  opId: '',
  opTotpSecret: '',
  audId: '',
  audTotpSecret: '',
  customerId: '',
  accountId: randomUUID(),
  clientId: randomUUID(),
  purgeKey: randomUUID(),
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

let admin;
async function openAdmin(ipAddress) {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': ipAddress });
  return admin;
}

async function postAs(path, body) {
  const response = await admin.post(path, body, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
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

async function retentionStatus() {
  return getJson('/control/v1/operator/retention/status');
}

async function exportAudit(query = '', cookie = admin.cookie()) {
  const response = await fetch(`${state.base}/control/v1/operator/audit/export${query}`, {
    headers: { Cookie: cookie },
  });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text };
}

function sha256(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

// Parseur CSV RFC 4180 (guillemets doublés, virgules et sauts de ligne internes).
function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let inQuotes = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (inQuotes) {
      if (c === '"') {
        if (text[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += c;
      }
    } else if (c === '"') {
      inQuotes = true;
    } else if (c === ',') {
      row.push(field);
      field = '';
    } else if (c === '\r') {
      // ignoré, le saut de ligne est \n
    } else if (c === '\n') {
      row.push(field);
      rows.push(row);
      row = [];
      field = '';
    } else {
      field += c;
    }
  }
  if (field !== '' || row.length > 0) {
    row.push(field);
    rows.push(row);
  }
  return rows;
}

function csvObjects(text) {
  const rows = parseCsv(text);
  const header = rows[0];
  return rows.slice(1).map((r) => Object.fromEntries(header.map((h, i) => [h, r[i] ?? ''])));
}

// Re-canonisation des métadonnées (jsonb normalise espaces/ordre) : clés triées, échappement JSON.
function canonicalMetadata(obj) {
  const keys = Object.keys(obj).sort();
  if (keys.length === 0) {
    return '{}';
  }
  return '{' + keys.map((k) => JSON.stringify(k) + ':' + JSON.stringify(obj[k])).join(',') + '}';
}

function rowHash(o) {
  const meta = canonicalMetadata(JSON.parse(o.metadata || '{}'));
  const input = [
    o.prevHash, o.id, o.occurredAt, o.actorType, o.actorId, o.action,
    o.targetType, o.targetId, meta, o.correlationId,
  ].join('\n');
  return sha256(input);
}

// Vérification hors ligne du préfixe de chaîne : séquences contiguës depuis 1, chaînage prevHash, empreinte.
function verifyChain(objs) {
  let prev = GENESIS;
  let expected = 1;
  for (const o of objs) {
    if (Number(o.sequence) !== expected) {
      return { ok: false, reason: `séquence ${o.sequence} attendue ${expected}` };
    }
    if (o.prevHash !== prev) {
      return { ok: false, reason: `prevHash rompu à la séquence ${o.sequence}` };
    }
    if (rowHash(o) !== o.hash) {
      return { ok: false, reason: `empreinte recalculée différente à la séquence ${o.sequence}` };
    }
    prev = o.hash;
    expected++;
  }
  return { ok: true, count: objs.length };
}

// Vérification hors ligne des empreintes seules (export filtré : séquences non contiguës).
function verifyHashes(objs) {
  for (const o of objs) {
    if (rowHash(o) !== o.hash) {
      return { ok: false, reason: `empreinte recalculée différente à la séquence ${o.sequence}` };
    }
  }
  return { ok: true, count: objs.length };
}

function targetByKey(status, key) {
  return status.targets.find((x) => x.key === key);
}

function countWhere(table, where) {
  return Number(psql(database, `select count(*) from ${table} where ${where}`));
}

let server;
const primaryEnv = backendEnv({
  database,
  secrets,
  port,
  extra: {
    CC_AUTH_RATE_LIMIT: '1000',
    CC_RETENTION_BATCH_SIZE: '2',
    CC_RETENTION_PURGE_INTERVAL_MS: '3600000',
    CC_RETENTION_PURGE_INITIAL_DELAY_MS: '3600000',
    CC_AUDIT_ANCHOR_ENABLED: 'false',
    CC_AUDIT_EXPORT_MAX_ROWS: '5',
  },
});

console.log(`E2E rétention et archivage d'exploitation L20 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V19 par cc_migrator, aucune migration L20)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env: primaryEnv, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(
    database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
  );
  t.check('migrations V1 à V19 appliquées (L20 sans migration)', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19', versions);
  const count = psql(database, 'select count(*) from flyway_schema_history where success');
  t.check('19 migrations réussies, pas de V20', count === '19', count);
});

await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend rétention L20' });
  state.base = server.baseUrl;
});

await t.run('session ADMIN et statut de rétention initial (lecture sans audit)', async () => {
  await openAdmin('198.51.100.140');
  const me = await getJson('/control/v1/operator/me');
  state.adminId = me.operator?.id ?? '';
  const anonymous = await fetch(`${state.base}/control/v1/operator/retention/status`);
  t.check('statut de rétention sans session → 401', anonymous.status === 401, String(anonymous.status));
  const before = Number(psql(database, 'select count(*) from cc_audit_event'));
  const status = await retentionStatus();
  const after = Number(psql(database, 'select count(*) from cc_audit_event'));
  t.check('lecture du statut sans écriture d’audit', after === before, `${before} → ${after}`);
  t.check(
    'statut initial : purge active, intervalle 3600 s, lot 2, six cibles, aucune purge journalisée',
    status.enabled === true
      && status.purgeIntervalSeconds === 3600
      && status.batchSize === 2
      && status.targets.length === 6
      && (status.lastRun ?? null) === null,
    JSON.stringify(status),
  );
  t.check(
    'rétentions par défaut : 30 j (tentatives/sessions/OIDC), 90 j (alertes)',
    targetByKey(status, 'loginAttempts').retentionSeconds === 2592000
      && targetByKey(status, 'operatorSessions').retentionSeconds === 2592000
      && targetByKey(status, 'portalSessions').retentionSeconds === 2592000
      && targetByKey(status, 'oidcAuthCodes').retentionSeconds === 2592000
      && targetByKey(status, 'oidcRefreshTokens').retentionSeconds === 2592000
      && targetByKey(status, 'alertDeliveries').retentionSeconds === 7776000,
    JSON.stringify(status.targets),
  );
});

let opClient;
let audClient;
await t.run('opérateurs non ADMIN : OPERATOR (read/write) et AUDITOR (read/audit.read)', async () => {
  const createdOp = await postAs('/control/v1/operator/operators', {
    email: opEmail,
    displayName: 'Opérateur Rétention L20',
    roles: ['OPERATOR'],
    temporaryPassword: opPassword,
    reason,
  });
  state.opId = createdOp.body.operator?.id ?? '';
  state.opTotpSecret = createdOp.body.totpSecret;
  opClient = await openSession(state.base, opEmail, opPassword, state.opTotpSecret, { 'X-Forwarded-For': '198.51.100.141' });
  const changedOp = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: opNewPassword,
  });
  t.check('OPERATOR change son mot de passe provisoire → 204', changedOp.status === 204, `${changedOp.status} ${code(changedOp.body)}`);

  const createdAud = await postAs('/control/v1/operator/operators', {
    email: audEmail,
    displayName: 'Auditeur Rétention L20',
    roles: ['AUDITOR'],
    temporaryPassword: audPassword,
    reason,
  });
  state.audId = createdAud.body.operator?.id ?? '';
  state.audTotpSecret = createdAud.body.totpSecret;
  audClient = await openSession(state.base, audEmail, audPassword, state.audTotpSecret, { 'X-Forwarded-For': '198.51.100.142' });
  const changedAud = await audClient.post('/control/v1/operator/auth/password', {
    currentPassword: audPassword,
    newPassword: audNewPassword,
  });
  t.check('AUDITOR change son mot de passe provisoire → 204', changedAud.status === 204, `${changedAud.status} ${code(changedAud.body)}`);
});

await t.run('fixtures : données périssables mortes (anciennes) et vivantes (récentes)', async () => {
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Rétention L20', reason });
  state.customerId = customer.body.id;
  psql(database, `
    insert into cc_operator_login_attempt (operator_id, email, kind, success, ip_address, attempted_at) values
      (null, 'old-login@fixture.test', 'PASSWORD', false, '203.0.113.9', now() - interval '40 days'),
      (null, 'old-login@fixture.test', 'PASSWORD', false, '203.0.113.9', now() - interval '40 days'),
      (null, 'old-login@fixture.test', 'PASSWORD', false, '203.0.113.9', now() - interval '40 days'),
      (null, 'recent-login@fixture.test', 'PASSWORD', true, '203.0.113.9', now() - interval '1 day');
    insert into cc_operator_session (id, operator_id, token_hash, csrf_hash, created_at, expires_at, revoked_at, ip_address, user_agent) values
      (gen_random_uuid(), '${state.adminId}', 'old-op-session-token', 'csrf', now() - interval '50 days', now() - interval '40 days', now() - interval '40 days', '203.0.113.9', 'gate6'),
      (gen_random_uuid(), '${state.adminId}', 'recent-op-session-token', 'csrf', now() - interval '2 days', now() + interval '1 day', null, '203.0.113.9', 'gate6');
    insert into cc_portal_account (id, customer_id, email, password_hash, display_name, status, created_at, last_login_at) values
      ('${state.accountId}', '${state.customerId}', 'portal-fixture@example.test', 'x', 'Portail Fixture', 'ACTIVE', now() - interval '50 days', now() - interval '1 day');
    insert into cc_portal_session (id, account_id, token_hash, csrf_hash, created_at, expires_at, revoked_at, ip_address, user_agent) values
      (gen_random_uuid(), '${state.accountId}', 'old-portal-token', 'csrf', now() - interval '50 days', now() - interval '40 days', now() - interval '40 days', '203.0.113.9', 'gate6'),
      (gen_random_uuid(), '${state.accountId}', 'recent-portal-token', 'csrf', now() - interval '2 days', now() + interval '1 day', null, '203.0.113.9', 'gate6');
    insert into cc_oidc_client (id, client_id, client_secret_hash, name, client_type, edition_code, redirect_uris, post_logout_redirect_uris, scopes, status, created_at, created_by, updated_at, updated_by, disabled_at, disabled_reason) values
      ('${state.clientId}', 'fixture-client', null, 'Client Fixture', 'PUBLIC', null, '["http://localhost/cb"]'::jsonb, '[]'::jsonb, '["openid"]'::jsonb, 'ACTIVE', now() - interval '50 days', '${state.adminId}', now() - interval '50 days', null, null, null);
    insert into cc_oidc_auth_code (code_hash, client_id, account_id, redirect_uri, scope, code_challenge, code_challenge_method, nonce, auth_time, created_at, expires_at, consumed_at, ip_address, user_agent) values
      ('old-auth-code', '${state.clientId}', '${state.accountId}', 'http://localhost/cb', 'openid', 'challenge', 'S256', null, now() - interval '50 days', now() - interval '50 days', now() - interval '40 days', now() - interval '40 days', '203.0.113.9', 'gate6'),
      ('recent-auth-code', '${state.clientId}', '${state.accountId}', 'http://localhost/cb', 'openid', 'challenge', 'S256', null, now() - interval '2 days', now() - interval '2 days', now() + interval '1 day', null, '203.0.113.9', 'gate6');
    insert into cc_oidc_refresh_token (id, family_id, token_hash, client_id, account_id, scope, auth_time, created_at, expires_at, rotated_at, revoked_at, replaced_by) values
      (gen_random_uuid(), gen_random_uuid(), 'old-refresh-token', '${state.clientId}', '${state.accountId}', 'openid', now() - interval '50 days', now() - interval '50 days', now() - interval '40 days', null, now() - interval '40 days', null),
      (gen_random_uuid(), gen_random_uuid(), 'recent-refresh-token', '${state.clientId}', '${state.accountId}', 'openid', now() - interval '2 days', now() - interval '2 days', now() + interval '30 days', null, null, null);
    insert into cc_alert_delivery (id, channel, alert_code, severity, dedupe_key, attempt, status, http_status, error, duration_ms, created_at) values
      (gen_random_uuid(), 'WEBHOOK', 'SLO_TEST', 'WARN', 'old-alert', 1, 'SENT', 200, null, 10, now() - interval '100 days'),
      (gen_random_uuid(), 'WEBHOOK', 'SLO_TEST', 'WARN', 'recent-alert', 1, 'SENT', 200, null, 10, now() - interval '1 day');
  `);
  const status = await retentionStatus();
  t.check(
    'statut : lignes éligibles = 3 tentatives, 1 session opérateur, 1 session portail, 1 code OIDC, 1 jeton OIDC, 1 alerte',
    targetByKey(status, 'loginAttempts').eligibleRows === 3
      && targetByKey(status, 'operatorSessions').eligibleRows === 1
      && targetByKey(status, 'portalSessions').eligibleRows === 1
      && targetByKey(status, 'oidcAuthCodes').eligibleRows === 1
      && targetByKey(status, 'oidcRefreshTokens').eligibleRows === 1
      && targetByKey(status, 'alertDeliveries').eligibleRows === 1,
    JSON.stringify(status.targets),
  );
});

await t.run('garde-fous de la purge manuelle : 401, 403 non ADMIN, 400 idempotence, 403 step-up, 400 motif', async () => {
  const anonPost = await fetch(`${state.base}/control/v1/operator/retention/purge`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ reason }),
  });
  t.check('purge sans session → 401', anonPost.status === 401, String(anonPost.status));

  const opStatus = await opClient.get('/control/v1/operator/retention/status');
  t.check('statut réservé à ADMIN → 403 CC.FORBIDDEN', opStatus.status === 403 && opStatus.body.code === 'CC.FORBIDDEN', `${opStatus.status} ${code(opStatus.body)}`);
  const opPurge = await opClient.post('/control/v1/operator/retention/purge', { reason }, { stepUpCode: totp(state.opTotpSecret), idempotencyKey: randomUUID() });
  t.check('purge réservée à ADMIN → 403 CC.FORBIDDEN', opPurge.status === 403 && opPurge.body.code === 'CC.FORBIDDEN', `${opPurge.status} ${code(opPurge.body)}`);

  const noKey = await admin.post('/control/v1/operator/retention/purge', { reason }, { stepUpCode: totp(state.totpSecret) });
  t.check('purge sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED', noKey.status === 400 && noKey.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noKey.status} ${code(noKey.body)}`);

  const badStepUp = await admin.post('/control/v1/operator/retention/purge', { reason }, { stepUpCode: '000000', idempotencyKey: randomUUID() });
  t.check('purge avec step-up invalide → 403 CC.STEP_UP_REQUIRED', badStepUp.status === 403 && badStepUp.body.code === 'CC.STEP_UP_REQUIRED', `${badStepUp.status} ${code(badStepUp.body)}`);

  const shortReason = await admin.post('/control/v1/operator/retention/purge', { reason: 'court' }, { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
  t.check('purge avec motif trop court → 400 CC.VALIDATION_FAILED', shortReason.status === 400 && shortReason.body.code === 'CC.VALIDATION_FAILED', `${shortReason.status} ${code(shortReason.body)}`);

  t.check('aucune purge journalisée après les rejets', countWhere('cc_audit_event', "action = 'RETENTION_PURGED'") === 0, String(countWhere('cc_audit_event', "action = 'RETENTION_PURGED'")));
});

await t.run('purge manuelle ADMIN : suppression par lots (lot 2), données récentes préservées, audit OPERATOR', async () => {
  const response = await admin.post('/control/v1/operator/retention/purge', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: state.purgeKey,
  });
  t.check(
    'purge → 200, compteur par cible borné par le lot (tentatives 2/3), total 7',
    response.status === 200
      && response.body.counts?.loginAttempts === 2
      && response.body.counts?.operatorSessions === 1
      && response.body.counts?.portalSessions === 1
      && response.body.counts?.oidcAuthCodes === 1
      && response.body.counts?.oidcRefreshTokens === 1
      && response.body.counts?.alertDeliveries === 1
      && response.body.total === 7,
    JSON.stringify(response.body),
  );
  t.check('données récentes préservées (tentative, sessions, code/jeton OIDC, alerte)',
    countWhere('cc_operator_login_attempt', "email = 'recent-login@fixture.test'") === 1
      && countWhere('cc_operator_session', "token_hash = 'recent-op-session-token'") === 1
      && countWhere('cc_portal_session', "token_hash = 'recent-portal-token'") === 1
      && countWhere('cc_oidc_auth_code', "code_hash = 'recent-auth-code'") === 1
      && countWhere('cc_oidc_refresh_token', "token_hash = 'recent-refresh-token'") === 1
      && countWhere('cc_alert_delivery', "dedupe_key = 'recent-alert'") === 1,
    'données récentes manquantes');
  t.check('données mortes supprimées sauf reliquat de tentatives (lot 2 sur 3)',
    countWhere('cc_operator_login_attempt', "email = 'old-login@fixture.test'") === 1
      && countWhere('cc_operator_session', "token_hash = 'old-op-session-token'") === 0
      && countWhere('cc_portal_session', "token_hash = 'old-portal-token'") === 0
      && countWhere('cc_oidc_auth_code', "code_hash = 'old-auth-code'") === 0
      && countWhere('cc_oidc_refresh_token', "token_hash = 'old-refresh-token'") === 0
      && countWhere('cc_alert_delivery', "dedupe_key = 'old-alert'") === 0,
    'suppression incorrecte');
  const me = await getJson('/control/v1/operator/me');
  t.check('session ADMIN active préservée par la purge', me.operator?.id === state.adminId, JSON.stringify(me.operator?.id));

  const events = await getJson('/control/v1/operator/audit?action=RETENTION_PURGED&limit=10');
  t.check(
    'purge journalisée OPERATOR RETENTION_PURGED avec operationId et total',
    events.items?.length === 1
      && events.items[0].actorType === 'OPERATOR'
      && events.items[0].actorId === state.adminId
      && events.items[0].metadata?.total === '7'
      && Boolean(events.items[0].metadata?.operationId),
    JSON.stringify(events.items?.map((e) => [e.actorType, e.metadata])),
  );
  const status = await retentionStatus();
  t.check(
    'statut après purge : dernière purge OPERATOR, reliquat de tentatives = 1, autres cibles à 0',
    status.lastRun?.actorType === 'OPERATOR'
      && status.lastRun?.metadata?.total === '7'
      && targetByKey(status, 'loginAttempts').eligibleRows === 1
      && targetByKey(status, 'operatorSessions').eligibleRows === 0
      && targetByKey(status, 'alertDeliveries').eligibleRows === 0,
    JSON.stringify({ lastRun: status.lastRun, targets: status.targets }),
  );
});

await t.run('rejeu idempotent : mêmes compteurs sans nouvelle suppression ni nouvel audit', async () => {
  const auditBefore = countWhere('cc_audit_event', "action = 'RETENTION_PURGED'");
  const replay = await admin.post('/control/v1/operator/retention/purge', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: state.purgeKey,
  });
  t.check(
    'rejeu même clé → 200, compteurs identiques (total 7), horodatage de l’opération d’origine',
    replay.status === 200 && replay.body.total === 7 && replay.body.counts?.loginAttempts === 2,
    JSON.stringify(replay.body),
  );
  t.check('rejeu sans nouvelle suppression (reliquat tentatives toujours 1)',
    countWhere('cc_operator_login_attempt', "email = 'old-login@fixture.test'") === 1, 'reliquat modifié');
  t.check('rejeu sans nouvel événement d’audit', countWhere('cc_audit_event', "action = 'RETENTION_PURGED'") === auditBefore, `${auditBefore} → ${countWhere('cc_audit_event', "action = 'RETENTION_PURGED'")}`);

  const secondKey = randomUUID();
  const second = await admin.post('/control/v1/operator/retention/purge', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: secondKey,
  });
  t.check('seconde purge (nouvelle clé) : reliquat de tentatives supprimé, total 1',
    second.status === 200 && second.body.counts?.loginAttempts === 1 && second.body.total === 1, JSON.stringify(second.body));
  t.check('plus aucune donnée morte éligible',
    countWhere('cc_operator_login_attempt', "email = 'old-login@fixture.test'") === 0, 'reliquat restant');
});

await t.run('export CSV audité : garde-fous 401/403, en-têtes, troncature et intégrité hors ligne', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/audit/export`);
  t.check('export sans session → 401', anonymous.status === 401, String(anonymous.status));
  const opExport = await exportAudit('', opClient.cookie());
  t.check('export sans audit.read (OPERATOR) → 403 CC.FORBIDDEN', opExport.status === 403 && JSON.parse(opExport.text).code === 'CC.FORBIDDEN', `${opExport.status} ${opExport.text}`);

  const full = await exportAudit();
  const objs = csvObjects(full.text);
  t.check(
    'export ADMIN → 200 text/csv en pièce jointe, en-tête complet, tronqué à 5 lignes',
    full.status === 200
      && (full.headers.get('content-type') ?? '').includes('text/csv')
      && (full.headers.get('content-disposition') ?? '').includes('attachment; filename="audit-export-')
      && full.headers.get('x-report-row-count') === '5'
      && full.headers.get('x-report-truncated') === 'true'
      && objs.length === 5
      && parseCsv(full.text)[0].join(',') === 'sequence,id,occurredAt,actorType,actorId,action,targetType,targetId,metadata,correlationId,prevHash,hash',
    `${full.status} count=${full.headers.get('x-report-row-count')} truncated=${full.headers.get('x-report-truncated')}`,
  );
  const chain = verifyChain(objs);
  t.check('intégrité hors ligne : préfixe de chaîne recalculé (séquences, prevHash, empreintes)', chain.ok, chain.reason ?? '');
  t.check('export en ordre de séquences croissantes', objs.every((o, i) => Number(o.sequence) === i + 1), JSON.stringify(objs.map((o) => o.sequence)));

  const audExport = await exportAudit('', audClient.cookie());
  t.check('export AUDITOR (audit.read seul) → 200, 5 lignes', audExport.status === 200 && audExport.headers.get('x-report-row-count') === '5', `${audExport.status} ${audExport.headers.get('x-report-row-count')}`);

  const filtered = await exportAudit('?action=RETENTION_PURGED');
  const filteredObjs = csvObjects(filtered.text);
  t.check(
    'filtre action=RETENTION_PURGED : 2 événements non tronqués, ordre croissant',
    filtered.status === 200
      && filtered.headers.get('x-report-truncated') === 'false'
      && filtered.headers.get('x-report-row-count') === '2'
      && filteredObjs.length === 2
      && filteredObjs.every((o) => o.action === 'RETENTION_PURGED')
      && Number(filteredObjs[0].sequence) < Number(filteredObjs[1].sequence),
    `${filtered.status} count=${filtered.headers.get('x-report-row-count')} truncated=${filtered.headers.get('x-report-truncated')}`,
  );
  const filteredHashes = verifyHashes(filteredObjs);
  t.check('intégrité hors ligne des lignes filtrées (empreintes recalculées)', filteredHashes.ok, filteredHashes.reason ?? '');

  const invalid = await exportAudit('?targetId=platform');
  t.check('targetId sans targetType → 400 CC.VALIDATION_FAILED', invalid.status === 400 && JSON.parse(invalid.text).code === 'CC.VALIDATION_FAILED', `${invalid.status} ${invalid.text}`);
  const invalidAction = await exportAudit('?action=bad action!');
  t.check('action invalide → 400 CC.VALIDATION_FAILED', invalidAction.status === 400 && JSON.parse(invalidAction.text).code === 'CC.VALIDATION_FAILED', `${invalidAction.status} ${invalidAction.text}`);
});

await t.run('export audité : événements AUDIT_EXPORTED, acteur et métadonnées', async () => {
  const events = await getJson('/control/v1/operator/audit?action=AUDIT_EXPORTED&limit=50');
  t.check(
    'exports audités AUDIT_EXPORTED (ADMIN et AUDITOR), métadonnées rowCount/truncated',
    events.items?.length >= 3
      && events.items.every((e) => e.action === 'AUDIT_EXPORTED' && e.targetType === 'AUDIT' && e.targetId === 'export')
      && events.items.some((e) => e.actorId === state.audId && e.metadata?.rowCount === '5')
      && events.items.some((e) => e.actorId === state.adminId && e.metadata?.truncated === 'true')
      && events.items.some((e) => e.actorId === state.adminId && e.metadata?.truncated === 'false' && e.metadata?.action === 'RETENTION_PURGED'),
    JSON.stringify(events.items?.map((e) => [e.actorId, e.metadata])),
  );
  const filtered = await getJson('/control/v1/operator/audit?targetType=AUDIT&targetId=export&limit=50');
  t.check('filtre cible AUDIT/export : mêmes événements AUDIT_EXPORTED',
    filtered.items?.length === events.items?.length && filtered.items.every((e) => e.action === 'AUDIT_EXPORTED'),
    JSON.stringify(filtered.items?.map((e) => e.action)));
});

await t.run('chaîne d’audit intacte après purges et exports (--verify-audit)', async () => {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check('chaîne d’audit valide (--verify-audit)', chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`), `exit ${chain.status} / ${events} événements`);
});

await t.run('purge planifiée : intervalle court, audit SYSTEM uniquement si des lignes sont supprimées', async () => {
  server.stop();
  await sleep(500);
  const shortEnv = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_RETENTION_BATCH_SIZE: '10000',
      CC_RETENTION_PURGE_INTERVAL_MS: '1500',
      CC_RETENTION_PURGE_INITIAL_DELAY_MS: '1000',
      CC_RETENTION_ENABLED: 'true',
      CC_AUDIT_ANCHOR_ENABLED: 'false',
      CC_AUDIT_EXPORT_MAX_ROWS: '5',
    },
  });
  server = await startBackend({ env: shortEnv, label: 'backend rétention planifiée' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.143');

  const systemBefore = countWhere('cc_audit_event', "action = 'RETENTION_PURGED' and actor_type = 'SYSTEM'");
  t.check('aucune purge SYSTEM avant insertion de donnée morte', systemBefore === 0, String(systemBefore));
  psql(database, `
    insert into cc_operator_login_attempt (operator_id, email, kind, success, ip_address, attempted_at)
    values (null, 'scheduled-old-login@fixture.test', 'PASSWORD', false, '203.0.113.9', now() - interval '40 days');
  `);
  const deadline = Date.now() + 15000;
  let systemAfter = systemBefore;
  while (Date.now() < deadline) {
    await sleep(300);
    systemAfter = countWhere('cc_audit_event', "action = 'RETENTION_PURGED' and actor_type = 'SYSTEM'");
    if (systemAfter > systemBefore) {
      break;
    }
  }
  t.check('purge planifiée → événement SYSTEM RETENTION_PURGED', systemAfter === systemBefore + 1, `${systemBefore} → ${systemAfter}`);
  t.check('donnée morte supprimée par le planificateur', countWhere('cc_operator_login_attempt', "email = 'scheduled-old-login@fixture.test'") === 0, 'donnée restante');
  const events = await getJson('/control/v1/operator/audit?action=RETENTION_PURGED&limit=50');
  const systemEvent = events.items.find((e) => e.actorType === 'SYSTEM');
  t.check('audit SYSTEM actorId retention-scheduler, total >= 1',
    systemEvent?.actorId === 'retention-scheduler' && Number(systemEvent?.metadata?.total) >= 1, JSON.stringify(systemEvent));

  const stableBefore = countWhere('cc_audit_event', "action = 'RETENTION_PURGED' and actor_type = 'SYSTEM'");
  await sleep(3500);
  const stableAfter = countWhere('cc_audit_event', "action = 'RETENTION_PURGED' and actor_type = 'SYSTEM'");
  t.check('pas de bruit : aucun nouvel audit SYSTEM quand rien n’est éligible', stableAfter === stableBefore, `${stableBefore} → ${stableAfter}`);
});

await t.run('chaîne d’audit intacte après purge planifiée (--verify-audit)', async () => {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check('chaîne d’audit valide après planificateur (--verify-audit)', chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`), `exit ${chain.status} / ${events} événements`);
});

const ok = t.summary('E2E rétention et archivage d’exploitation L20');
server?.stop();
process.exit(ok ? 0 : 1);