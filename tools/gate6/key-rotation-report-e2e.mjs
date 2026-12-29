// Preuve E2E L19 / CC-ADR-029 : exploitation des clés de signature et rapport de flotte —
// migration V18 (overlap_until), rotation avec fenêtre de chevauchement, statut de rotation opérateur
// (OK → EXPIRING → EXPIRED), alertes de supervision SIGNING_KEY_*, jauges Prometheus signing_key,
// export CSV du rapport de flotte (lecture seule, audité, échappement RFC 4180 et anti-formule).
// Usage : node tools/gate6/key-rotation-report-e2e.mjs
import { randomUUID } from 'node:crypto';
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
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_KEYROT_DATABASE ?? 'authority_cc_gate6_keyrot';
const port = 8112;
const email = 'keyrot-admin@example.test';
const password = 'Keyrot-Admin-Password-2026!';
const opEmail = 'keyrot-operator@example.test';
const opPassword = 'Keyrot-Operator-Temp-2026!';
const opNewPassword = 'Keyrot-Operator-Final-2026!';
const reason = 'Test rotation planifiée L19';
const bootstrapPath = '/control/v1/installations/current/bootstrap';
const scrapeToken = 'gate6-keyrot-scrape-token';
const instanceAName = 'Ferme "Covelli", SARL';
const instanceBName = '=Formule';

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  adminId: '',
  opId: '',
  opTotpSecret: '',
  keyAId: '',
  keyBId: '',
  keyCId: '',
  customerId: '',
  instanceAId: '',
  installationAId: '',
  keysA: null,
  instanceBId: '',
  installationBId: '',
  keysB: null,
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

async function rotationStatus() {
  return getJson('/control/v1/operator/signing-keys/rotation-status');
}

async function rotate() {
  return postAs('/control/v1/operator/signing-keys/rotate', { reason });
}

async function exportCsv(query = '') {
  const response = await fetch(`${state.base}/control/v1/operator/bootstrap-report${query}`, {
    headers: { Cookie: admin.cookie() },
  });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text };
}

async function metricsText() {
  const response = await fetch(`${state.base}/control/v1/metrics/prometheus`, {
    headers: { Authorization: `Bearer ${scrapeToken}` },
  });
  const text = await response.text();
  if (response.status !== 200) {
    throw new Error(`metrics → ${response.status}`);
  }
  return text;
}

function metricValue(body, name) {
  const match = new RegExp(`^${name}(?:\\{[^}]*\\})?\\s+([-+0-9.eE]+)$`, 'm').exec(body);
  return match ? Number(match[1]) : null;
}

function keyAlert(alerts, alertCode, keyId) {
  return (alerts ?? []).find(
    (alert) => alert.code === alertCode && alert.subjectType === 'SIGNING_KEY' && alert.subjectId === keyId,
  );
}

async function waitRotationState(expected, timeoutMs = 20000) {
  const deadline = Date.now() + timeoutMs;
  let status = await rotationStatus();
  while (status.activeKey.state !== expected && Date.now() < deadline) {
    await sleep(200);
    status = await rotationStatus();
  }
  return status;
}

let server;
const primaryEnv = backendEnv({
  database,
  secrets,
  port,
  extra: {
    CC_AUTH_RATE_LIMIT: '1000',
    CC_METRICS_SCRAPE_TOKEN: scrapeToken,
    CC_SIGNING_KEY_MAX_AGE: 'PT60S',
    CC_SIGNING_KEY_EXPIRY_WARNING: 'PT30S',
    CC_SIGNING_KEY_ROTATION_OVERLAP: 'PT6S',
  },
});

console.log(`E2E exploitation des clés et rapport de flotte L19 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V21 par cc_migrator, colonne overlap_until)', async () => {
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
  t.check('21 migrations réussies, y compris V21', count === '21', count);
  const column = psql(
    database,
    "select data_type from information_schema.columns where table_name = 'cc_signing_key' and column_name = 'overlap_until'",
  );
  t.check('colonne V18 overlap_until présente sur cc_signing_key', column === 'timestamp with time zone', column);
  const v18 = psql(
    database,
    "select description from flyway_schema_history where version = '18' and success",
  );
  t.check('V18 enregistrée comme politique de rotation des clés', /signing key rotation policy/i.test(v18), v18);
});

await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend clés L19' });
  state.base = server.baseUrl;
});

await t.run('statut de rotation initial : clé active OK, aucun chevauchement, lecture sans audit', async () => {
  await openAdmin('198.51.100.130');
  const me = await getJson('/control/v1/operator/me');
  state.adminId = me.operator?.id ?? '';
  const anonymous = await fetch(`${state.base}/control/v1/operator/signing-keys/rotation-status`);
  t.check('statut de rotation sans session → 401', anonymous.status === 401, String(anonymous.status));
  const before = Number(psql(database, 'select count(*) from cc_audit_event'));
  const status = await rotationStatus();
  const after = Number(psql(database, 'select count(*) from cc_audit_event'));
  t.check('lecture du statut sans écriture d’audit', after === before, `${before} → ${after}`);
  state.keyAId = status.activeKey.keyId;
  t.check(
    'clé active OK, politique exposée, aucun chevauchement initial',
    status.activeKey.state === 'OK'
      && status.activeKey.keyId.startsWith('lic-')
      && status.activeKey.ageSeconds >= 0
      && status.activeKey.expiresInSeconds > 0
      && status.maxAgeSeconds === 60
      && status.expiryWarningWindowSeconds === 30
      && status.rotationOverlapSeconds === 6
      && (status.overlap ?? null) === null,
    JSON.stringify(status),
  );
  t.check(
    'expiresAt = createdAt + âge maximal',
    Date.parse(status.activeKey.expiresAt) - Date.parse(status.activeKey.createdAt) === 60000,
    `${status.activeKey.createdAt} → ${status.activeKey.expiresAt}`,
  );
  const history = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  const keyA = history.find((key) => key.keyId === state.keyAId);
  t.check(
    'historique public : clé A ACTIVE sans chevauchement',
    keyA?.status === 'ACTIVE' && (keyA?.overlapUntil ?? null) === null,
    JSON.stringify(keyA),
  );
});

await t.run('rotation : nouvelle clé active, ancienne clé retirée avec fenêtre de chevauchement', async () => {
  const rotated = await rotate();
  state.keyBId = rotated.body.newKeyId;
  const overlapUntilMs = Date.parse(rotated.body.overlapUntil ?? '');
  const expectedMs = Date.parse(rotated.body.createdAt) + 6000;
  t.check(
    'rotation → 200, nouvelle clé ACTIVE, overlapUntil = createdAt + fenêtre configurée',
    rotated.status === 200
      && rotated.body.newKeyId !== state.keyAId
      && rotated.body.previousKeyId === state.keyAId
      && rotated.body.status === 'ACTIVE'
      && Math.abs(overlapUntilMs - expectedMs) <= 1000,
    JSON.stringify(rotated.body),
  );
  const history = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  const keyA = history.find((key) => key.keyId === state.keyAId);
  const keyB = history.find((key) => key.keyId === state.keyBId);
  t.check(
    'historique public : clé A RETIRED avec overlapUntil publié, clé B ACTIVE sans chevauchement',
    keyA?.status === 'RETIRED' && Boolean(keyA?.retiredAt) && Boolean(keyA?.overlapUntil)
      && keyB?.status === 'ACTIVE' && (keyB?.overlapUntil ?? null) === null,
    JSON.stringify({ keyA, keyB }),
  );
  const dbOverlap = psql(
    database,
    `select overlap_until is not null from cc_signing_key where key_id = '${state.keyAId}'`,
  );
  t.check('overlap_until persisté sur la clé retirée', dbOverlap === 't', dbOverlap);
  const status = await rotationStatus();
  t.check(
    'statut de rotation : chevauchement actif vers la clé précédente',
    status.overlap?.previousKeyId === state.keyAId
      && status.overlap?.active === true
      && status.overlap?.overlapUntil === rotated.body.overlapUntil,
    JSON.stringify(status.overlap),
  );
  const text = await metricsText();
  t.check(
    'jauges signing_key : âge faible et chevauchement actif',
    metricValue(text, 'cc_business_signing_key_age_seconds') < 60
      && metricValue(text, 'cc_business_signing_key_overlap_active') === 1,
    `age=${metricValue(text, 'cc_business_signing_key_age_seconds')} overlap=${metricValue(text, 'cc_business_signing_key_overlap_active')}`,
  );
});

let opClient;
await t.run('opérateur non ADMIN : statut de rotation refusé, export CSV autorisé (lecture)', async () => {
  const created = await postAs('/control/v1/operator/operators', {
    email: opEmail,
    displayName: 'Opérateur Clés L19',
    roles: ['OPERATOR'],
    temporaryPassword: opPassword,
    reason,
  });
  state.opId = created.body.operator?.id ?? '';
  state.opTotpSecret = created.body.totpSecret;
  opClient = await openSession(state.base, opEmail, opPassword, state.opTotpSecret, {
    'X-Forwarded-For': '198.51.100.131',
  });
  const changed = await opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: opNewPassword,
  });
  t.check('changement du mot de passe provisoire → 204', changed.status === 204, `${changed.status} ${code(changed.body)}`);
  const forbidden = await opClient.get('/control/v1/operator/signing-keys/rotation-status');
  t.check(
    'statut de rotation réservé à ADMIN → 403 CC.FORBIDDEN',
    forbidden.status === 403 && forbidden.body.code === 'CC.FORBIDDEN',
    `${forbidden.status} ${code(forbidden.body)}`,
  );
});

await t.run('préparation flotte : deux instances, deux installations, un bootstrap tiré', async () => {
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Clés L19', reason });
  state.customerId = customer.body.id;
  const instanceA = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: instanceAName,
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceAId = instanceA.body.id;
  const tokenA = await postAs(`/control/v1/operator/instances/${state.instanceAId}/enrollment-tokens`, { reason });
  state.keysA = agentKeys();
  const enrolledA = await enroll(state.base, tokenA.body.token, state.keysA);
  state.installationAId = enrolledA.body.installationId ?? '';
  t.check(
    'installation A enrôlée',
    [200, 201].includes(enrolledA.status) && /^[0-9a-f-]{36}$/.test(state.installationAId),
    `${enrolledA.status} ${code(enrolledA.body)}`,
  );
  const instanceB = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: instanceBName,
    editionCode: 'standard',
    environment: 'production',
    reason,
  });
  state.instanceBId = instanceB.body.id;
  const tokenB = await postAs(`/control/v1/operator/instances/${state.instanceBId}/enrollment-tokens`, { reason });
  state.keysB = agentKeys();
  const enrolledB = await enroll(state.base, tokenB.body.token, state.keysB);
  state.installationBId = enrolledB.body.installationId ?? '';
  t.check(
    'installation B enrôlée',
    [200, 201].includes(enrolledB.status) && /^[0-9a-f-]{36}$/.test(state.installationBId),
    `${enrolledB.status} ${code(enrolledB.body)}`,
  );
  const pulled = await signedAgentRequest(state.base, state.installationAId, state.keysA, 'GET', bootstrapPath);
  t.check('bootstrap de A tiré et signé', pulled.status === 200, `${pulled.status} ${code(pulled.body)}`);
});

await t.run('export CSV : contenu, échappement, anti-formule, filtre édition et validation', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/bootstrap-report`);
  t.check('export sans session → 401', anonymous.status === 401, String(anonymous.status));
  const report = await exportCsv();
  const lines = report.text.split('\r\n').filter((line) => line !== '');
  t.check(
    'export → 200 text/csv en pièce jointe avec en-tête et nombre de lignes',
    report.status === 200
      && (report.headers.get('content-type') ?? '').includes('text/csv')
      && (report.headers.get('content-disposition') ?? '').includes('attachment; filename="fleet-bootstrap-report-')
      && report.headers.get('x-report-row-count') === '2'
      && lines.length === 3
      && lines[0] === 'installationId,instanceId,instanceName,edition,installationStatus,state,lastPullAt,lastRefusalAt',
    `${report.status} ${report.headers.get('content-type')} lignes=${lines.length}`,
  );
  t.check(
    'ligne B : nom commencant par = neutralisé par une apostrophe, état NEVER_PULLED',
    lines[1] === `${state.installationBId},${state.instanceBId},'=Formule,standard,ACTIVE,NEVER_PULLED,,`,
    lines[1],
  );
  const expectedAPrefix = `${state.installationAId},${state.instanceAId},"Ferme ""Covelli"", SARL",pro,ACTIVE,HEALTHY,`;
  t.check(
    'ligne A : guillemets et virgule échappés (RFC 4180), état HEALTHY avec dernier pull horodaté',
    lines[2].startsWith(expectedAPrefix)
      && /^\d{4}-\d{2}-\d{2}T/.test(lines[2].slice(expectedAPrefix.length))
      && lines[2].endsWith(','),
    lines[2],
  );
  const filtered = await exportCsv('?edition=pro');
  const filteredLines = filtered.text.split('\r\n').filter((line) => line !== '');
  t.check(
    'filtre édition=pro : une seule ligne, compteur cohérent',
    filtered.status === 200
      && filtered.headers.get('x-report-row-count') === '1'
      && filteredLines.length === 2
      && filteredLines[1].startsWith(`${state.installationAId},`),
    `${filtered.status} ${filtered.headers.get('x-report-row-count')} ${filteredLines[1] ?? ''}`,
  );
  const invalid = await exportCsv('?edition=XX!');
  const invalidBody = JSON.parse(invalid.text);
  t.check(
    'édition invalide → 400 CC.VALIDATION_FAILED',
    invalid.status === 400 && invalidBody.code === 'CC.VALIDATION_FAILED',
    `${invalid.status} ${invalid.text}`,
  );
});

await t.run('export audité : événements FLEET_REPORT_EXPORTED, acteur et métadonnées', async () => {
  const opExport = await fetch(`${state.base}/control/v1/operator/bootstrap-report`, {
    headers: { Cookie: opClient.cookie() },
  });
  t.check(
    'opérateur non ADMIN avec lecture : export autorisé → 200',
    opExport.status === 200 && opExport.headers.get('x-report-row-count') === '2',
    `${opExport.status} ${opExport.headers.get('x-report-row-count')}`,
  );
  const events = await getJson('/control/v1/operator/audit?action=FLEET_REPORT_EXPORTED&limit=10');
  t.check(
    '3 exports audités (2 admin + 1 opérateur), métadonnées rowCount et édition',
    events.items?.length === 3
      && events.items[0].actorId === state.opId
      && events.items[0].metadata?.rowCount === '2'
      && events.items[0].metadata?.edition === ''
      && events.items[1].actorId === state.adminId
      && events.items[1].metadata?.rowCount === '1'
      && events.items[1].metadata?.edition === 'pro'
      && events.items[2].metadata?.rowCount === '2',
    JSON.stringify(events.items?.map((e) => [e.actorId, e.metadata])),
  );
  const filtered = await getJson('/control/v1/operator/audit?targetType=FLEET_REPORT&targetId=bootstrap&limit=10');
  t.check(
    'filtre cible FLEET_REPORT/bootstrap : mêmes 3 événements',
    filtered.items?.length === 3 && filtered.items.every((e) => e.action === 'FLEET_REPORT_EXPORTED'),
    JSON.stringify(filtered.items?.map((e) => e.action)),
  );
  const diag = await getJson(`/control/v1/operator/installations/${state.installationAId}/bootstrap-diagnostics`);
  t.check('export en lecture seule : diagnostic de A inchangé (HEALTHY, 1 pull)',
    diag.state === 'HEALTHY' && diag.counts.pulledTotal === 1, JSON.stringify(diag.counts));
});

await t.run('expiration : politique courte, EXPIRING puis EXPIRED, alertes et jauges', async () => {
  server.stop();
  await sleep(500);
  const shortEnv = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_METRICS_SCRAPE_TOKEN: scrapeToken,
      CC_SIGNING_KEY_MAX_AGE: 'PT8S',
      CC_SIGNING_KEY_EXPIRY_WARNING: 'PT4S',
      CC_SIGNING_KEY_ROTATION_OVERLAP: 'PT6S',
    },
  });
  server = await startBackend({ env: shortEnv, label: 'backend clés politique courte' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.132');
  const rotated = await rotate();
  state.keyCId = rotated.body.newKeyId;
  const fresh = await rotationStatus();
  t.check(
    'nouvelle clé sous politique courte : OK, âge remis à zéro',
    fresh.activeKey.keyId === state.keyCId
      && fresh.activeKey.state === 'OK'
      && fresh.maxAgeSeconds === 8
      && fresh.expiryWarningWindowSeconds === 4,
    JSON.stringify(fresh.activeKey),
  );
  const expiring = await waitRotationState('EXPIRING');
  t.check(
    'clé active EXPIRING dans la fenêtre d’avertissement',
    expiring.activeKey.state === 'EXPIRING' && expiring.activeKey.ageSeconds >= 4 && expiring.activeKey.ageSeconds < 8,
    JSON.stringify(expiring.activeKey),
  );
  const overviewExpiring = await getJson('/control/v1/operator/supervision/overview');
  const warn = keyAlert(overviewExpiring.alerts, 'SIGNING_KEY_EXPIRING', state.keyCId);
  t.check(
    'alerte SIGNING_KEY_EXPIRING WARN sur la clé active',
    warn?.severity === 'WARN' && warn?.subjectType === 'SIGNING_KEY',
    JSON.stringify(warn),
  );
  const overviewStandard = await getJson('/control/v1/operator/supervision/overview?edition=standard');
  t.check(
    'alerte plateforme visible quelle que soit l’édition filtrée',
    Boolean(keyAlert(overviewStandard.alerts, 'SIGNING_KEY_EXPIRING', state.keyCId)),
    JSON.stringify(overviewStandard.alerts?.map((a) => a.code)),
  );
  const expired = await waitRotationState('EXPIRED');
  t.check(
    'clé active EXPIRED au-delà de l’âge maximal',
    expired.activeKey.state === 'EXPIRED' && expired.activeKey.ageSeconds >= 8 && expired.activeKey.expiresInSeconds <= 0,
    JSON.stringify(expired.activeKey),
  );
  const overviewExpired = await getJson('/control/v1/operator/supervision/overview');
  const critical = keyAlert(overviewExpired.alerts, 'SIGNING_KEY_EXPIRED', state.keyCId);
  t.check(
    'alerte SIGNING_KEY_EXPIRED CRITICAL, alerte EXPIRING remplacée',
    critical?.severity === 'CRITICAL'
      && critical?.observedAt === expired.activeKey.expiresAt
      && !keyAlert(overviewExpired.alerts, 'SIGNING_KEY_EXPIRING', state.keyCId),
    JSON.stringify(critical),
  );
  const text = await metricsText();
  t.check(
    'jauge signing_key_age_seconds au-delà de l’âge maximal',
    metricValue(text, 'cc_business_signing_key_age_seconds') >= 8,
    String(metricValue(text, 'cc_business_signing_key_age_seconds')),
  );
});

await t.run('rotation corrective : retour OK, chevauchement puis fin de fenêtre', async () => {
  const rotated = await rotate();
  const keyDId = rotated.body.newKeyId;
  t.check(
    'rotation corrective → nouvelle clé ACTIVE, chevauchement vers la clé expirée',
    rotated.status === 200 && rotated.body.previousKeyId === state.keyCId && Boolean(rotated.body.overlapUntil),
    JSON.stringify(rotated.body),
  );
  const status = await rotationStatus();
  const overview = await getJson('/control/v1/operator/supervision/overview');
  t.check(
    'statut OK, plus aucune alerte de clé, chevauchement actif',
    status.activeKey.state === 'OK'
      && !keyAlert(overview.alerts, 'SIGNING_KEY_EXPIRED', state.keyCId)
      && !keyAlert(overview.alerts, 'SIGNING_KEY_EXPIRING', keyDId)
      && status.overlap?.previousKeyId === state.keyCId
      && status.overlap?.active === true,
    JSON.stringify({ activeKey: status.activeKey, overlap: status.overlap }),
  );
  const overlapEndMs = Date.parse(status.overlap.overlapUntil);
  while (Date.now() < overlapEndMs + 500) {
    await sleep(200);
  }
  const after = await rotationStatus();
  t.check(
    'fenêtre de chevauchement écoulée : overlap.active = false, clé retirée toujours publiée',
    after.overlap?.previousKeyId === state.keyCId && after.overlap?.active === false,
    JSON.stringify(after.overlap),
  );
  const history = await (await fetch(`${state.base}/control/v1/keys/history`)).json();
  const keyC = history.find((key) => key.keyId === state.keyCId);
  t.check(
    'clé expirée puis retirée : toujours RETIRED vérifiable dans l’historique public',
    keyC?.status === 'RETIRED' && Boolean(keyC?.publicKey) && Boolean(keyC?.overlapUntil),
    JSON.stringify(keyC),
  );
  const text = await metricsText();
  t.check(
    'jauge signing_key_overlap_active retombée à 0',
    metricValue(text, 'cc_business_signing_key_overlap_active') === 0,
    String(metricValue(text, 'cc_business_signing_key_overlap_active')),
  );
});

await t.run('chaîne d’audit intacte après rotations et exports', async () => {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check(
    'chaîne d’audit valide (--verify-audit)',
    chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`,
  );
});

const ok = t.summary('E2E exploitation des clés et rapport de flotte L19');
server?.stop();
process.exit(ok ? 0 : 1);