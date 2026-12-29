// Preuve E2E L18 / CC-ADR-028 : diagnostics de flotte du démarrage runtime sur base jetable —
// migration V17 (index d'audit en lecture seule), filtres opérateur du journal d'audit (validation, pagination),
// diagnostic par installation (NEVER_PULLED → HEALTHY → REFUSED → HEALTHY → REVOKED, STALE), absence d'écritude
// d'audit en lecture, jauges Prometheus runtime_bootstrap et alertes de supervision RUNTIME_BOOTSTRAP_*.
// Usage : node tools/gate6/fleet-diagnostics-e2e.mjs
import { createHash, randomUUID } from 'node:crypto';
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

const database = process.env.CC_GATE6_FLEET_DATABASE ?? 'authority_cc_gate6_fleet';
const port = 8111;
const email = 'fleet-admin@example.test';
const password = 'Fleet-Admin-Password-2026!';
const reason = 'Test diagnostics de flotte L18';
const bootstrapPath = '/control/v1/installations/current/bootstrap';
const scrapeToken = 'gate6-fleet-scrape-token';
const staleAfterSeconds = 4;

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  customerId: '',
  instanceAId: '',
  installationAId: '',
  keysA: null,
  instanceBId: '',
  installationBId: '',
  keysB: null,
  lastPullAtMs: 0,
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function sha256Hex(buffer) {
  return createHash('sha256').update(buffer).digest('hex');
}

function publicKeyFingerprint(keys) {
  return sha256Hex(keys.publicKey.export({ type: 'spki', format: 'der' }));
}

function queryString(params) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') {
      search.set(key, String(value));
    }
  }
  const text = search.toString();
  return text ? `?${text}` : '';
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

async function diagnostics(installationId) {
  return getJson(`/control/v1/operator/installations/${installationId}/bootstrap-diagnostics`);
}

async function pullBootstrap(installationId, keys) {
  return signedAgentRequest(state.base, installationId, keys, 'GET', bootstrapPath);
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

function hasAlert(alerts, alertCode, subjectId) {
  return (alerts ?? []).some(
    (alert) => alert.code === alertCode && alert.subjectType === 'INSTALLATION' && alert.subjectId === subjectId,
  );
}

let server;
const primaryEnv = backendEnv({
  database,
  secrets,
  port,
  extra: {
    CC_AUTH_RATE_LIMIT: '1000',
    CC_METRICS_SCRAPE_TOKEN: scrapeToken,
  },
});

console.log(`E2E diagnostics de flotte L18 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V21 par cc_migrator, index V17)', async () => {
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
  const indexes = psql(
    database,
    "select string_agg(indexname, ',' order by indexname) from pg_indexes where tablename = 'cc_audit_event' "
      + "and indexname in ('cc_audit_event_target_idx', 'cc_audit_event_action_idx')",
  );
  t.check(
    'index V17 de diagnostic présents sur cc_audit_event',
    indexes === 'cc_audit_event_action_idx,cc_audit_event_target_idx',
    indexes,
  );
  const v17 = psql(
    database,
    "select description from flyway_schema_history where version = '17' and success",
  );
  t.check(
    'V17 enregistrée comme migration d’index de diagnostic (aucun objet métier nouveau)',
    /fleet bootstrap diagnostics/i.test(v17),
    v17,
  );
});

await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend flotte' });
  state.base = server.baseUrl;
});

await t.run('préparation client, deux instances et installations enrôlées', async () => {
  await openAdmin('198.51.100.120');
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client Flotte L18', reason });
  state.customerId = customer.body.id;
  const instanceA = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance Flotte L18',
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
    name: 'Instance Flotte L18 B',
    editionCode: 'pro',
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
});

await t.run('endpoint de diagnostic : accès et validation', async () => {
  const anonymous = await fetch(
    `${state.base}/control/v1/operator/installations/${state.installationAId}/bootstrap-diagnostics`,
  );
  t.check('sans session → 401', anonymous.status === 401, String(anonymous.status));
  const path = `/control/v1/operator/installations/${randomUUID()}/bootstrap-diagnostics`;
  const missing = await admin.get(path);
  t.check(
    'installation inconnue → 404 CC.NOT_FOUND',
    missing.status === 404 && missing.body.code === 'CC.NOT_FOUND',
    `${missing.status} ${code(missing.body)}`,
  );
});

await t.run('diagnostic initial NEVER_PULLED en lecture seule', async () => {
  const before = Number(psql(database, 'select count(*) from cc_audit_event'));
  const diag = await diagnostics(state.installationAId);
  const after = Number(psql(database, 'select count(*) from cc_audit_event'));
  t.check('lecture des diagnostics sans écriture d’audit', after === before, `${before} → ${after}`);
  t.check(
    'état NEVER_PULLED, compteurs à zéro, aucun pull ni refus',
    diag.state === 'NEVER_PULLED'
      && diag.staleAfterSeconds === 86400
      && (diag.lastPull ?? null) === null
      && (diag.lastRefusal ?? null) === null
      && (diag.offlineCacheUntil ?? null) === null
      && diag.offlineCacheActive === false
      && diag.counts.pulledTotal === 0
      && diag.counts.refusedTotal === 0
      && diag.counts.authRejectedTotal === 0
      && diag.counts.pulled24h === 0
      && diag.counts.refused24h === 0
      && Array.isArray(diag.recentEvents)
      && diag.recentEvents.length === 0,
    JSON.stringify(diag),
  );
  t.check(
    'identité de l’installation liée (instance, édition, empreinte de clé)',
    diag.installation.id === state.installationAId
      && diag.installation.instanceId === state.instanceAId
      && diag.installation.instanceName === 'Instance Flotte L18'
      && diag.installation.edition === 'pro'
      && diag.installation.environment === 'production'
      && diag.installation.status === 'ACTIVE'
      && diag.installation.keyFingerprint === publicKeyFingerprint(state.keysA)
      && diag.installation.hostname === 'gate6-host'
      && diag.installation.appVersion === '1.0.0'
      && diag.installation.platform === 'WINDOWS',
    JSON.stringify(diag.installation),
  );
  t.check(
    'aucun secret ni clé privée dans la réponse',
    !/privateKey|private_key|secret|masterKey/i.test(JSON.stringify(diag)),
    'motif secret détecté',
  );
});

await t.run('filtres opérateur du journal d’audit : combinaisons et validation', async () => {
  const forA = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, limit: 100 })}`,
  );
  t.check(
    'filtre cible (type + identifiant) : uniquement les événements de l’installation A',
    forA.items.length >= 1
      && forA.items.every((e) => e.targetType === 'INSTALLATION' && e.targetId === state.installationAId)
      && forA.items.some((e) => e.action === 'INSTALLATION_ENROLLED'),
    JSON.stringify(forA.items.map((e) => [e.action, e.targetId])),
  );
  const enrolledOnly = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, action: 'INSTALLATION_ENROLLED', limit: 100 })}`,
  );
  t.check(
    'filtre combiné cible + action',
    enrolledOnly.items.length === 1
      && enrolledOnly.items[0].action === 'INSTALLATION_ENROLLED'
      && enrolledOnly.items[0].targetId === state.installationAId,
    JSON.stringify(enrolledOnly.items.map((e) => e.action)),
  );
  const enrolledAll = await getJson(`/control/v1/operator/audit${queryString({ action: 'INSTALLATION_ENROLLED', limit: 100 })}`);
  t.check(
    'filtre par action seule (toutes installations)',
    enrolledAll.items.length === 2 && enrolledAll.items.every((e) => e.action === 'INSTALLATION_ENROLLED'),
    String(enrolledAll.items.length),
  );
  const page1 = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, limit: 1 })}`,
  );
  t.check(
    'pagination filtrée : un seul événement enrôlement, pas de curseur suivant',
    page1.items.length === 1 && (page1.nextCursor ?? null) === null,
    JSON.stringify(page1),
  );
  const idWithoutType = await admin.get(
    `/control/v1/operator/audit${queryString({ targetId: state.installationAId })}`,
  );
  t.check(
    'targetId sans targetType → 400 CC.VALIDATION_FAILED',
    idWithoutType.status === 400 && idWithoutType.body.code === 'CC.VALIDATION_FAILED',
    `${idWithoutType.status} ${code(idWithoutType.body)}`,
  );
  const badType = await admin.get(`/control/v1/operator/audit${queryString({ targetType: 'installation' })}`);
  t.check(
    'targetType invalide (minuscules) → 400 CC.VALIDATION_FAILED',
    badType.status === 400 && badType.body.code === 'CC.VALIDATION_FAILED',
    `${badType.status} ${code(badType.body)}`,
  );
  const badAction = await admin.get(`/control/v1/operator/audit${queryString({ action: 'bootstrap_pulled' })}`);
  t.check(
    'action invalide → 400 CC.VALIDATION_FAILED',
    badAction.status === 400 && badAction.body.code === 'CC.VALIDATION_FAILED',
    `${badAction.status} ${code(badAction.body)}`,
  );
  const badTargetId = await admin.get(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: 'identifiant invalide!' })}`,
  );
  t.check(
    'targetId invalide → 400 CC.VALIDATION_FAILED',
    badTargetId.status === 400 && badTargetId.body.code === 'CC.VALIDATION_FAILED',
    `${badTargetId.status} ${code(badTargetId.body)}`,
  );
});

await t.run('bootstrap réussi : diagnostic HEALTHY et dernier pull complet', async () => {
  const pulled = await pullBootstrap(state.installationAId, state.keysA);
  state.lastPullAtMs = Date.now();
  t.check('bootstrap agent signé → 200', pulled.status === 200, `${pulled.status} ${code(pulled.body)}`);
  const key = await (await fetch(`${state.base}/control/v1/keys/license`)).json();
  const diag = await diagnostics(state.installationAId);
  const pull = diag.lastPull ?? {};
  t.check(
    'état HEALTHY, cache hors ligne actif, refus absent',
    diag.state === 'HEALTHY'
      && diag.offlineCacheActive === true
      && typeof diag.offlineCacheUntil === 'string'
      && diag.offlineCacheUntil === pull.offlineCacheUntil
      && (diag.lastRefusal ?? null) === null,
    JSON.stringify({ state: diag.state, offlineCacheUntil: diag.offlineCacheUntil, lastRefusal: diag.lastRefusal }),
  );
  t.check(
    'dernier pull : séquence, états, édition, clé, corrélation',
    Number.isInteger(pull.sequence) && pull.sequence > 0
      && typeof pull.occurredAt === 'string'
      && pull.licenseState === 'NONE'
      && pull.entitlementState === 'NONE'
      && pull.edition === 'pro'
      && pull.keyId === key.keyId
      && typeof pull.correlationId === 'string',
    JSON.stringify(pull),
  );
  t.check(
    'compteurs : 1 pull, aucun refus, événement récent détaillé',
    diag.counts.pulledTotal === 1
      && diag.counts.pulled24h === 1
      && diag.counts.refusedTotal === 0
      && diag.counts.authRejectedTotal === 0
      && diag.counts.refused24h === 0
      && diag.recentEvents.length === 1
      && diag.recentEvents[0].action === 'RUNTIME_BOOTSTRAP_PULLED'
      && diag.recentEvents[0].metadata?.licenseState === 'NONE'
      && diag.recentEvents[0].sequence === pull.sequence,
    JSON.stringify({ counts: diag.counts, recentEvents: diag.recentEvents }),
  );
  const audit = psql(
    database,
    "select (metadata->>'keyId') || '/' || (metadata->>'edition') from cc_audit_event "
      + `where action = 'RUNTIME_BOOTSTRAP_PULLED' and target_id = '${state.installationAId}' order by sequence desc limit 1`,
  );
  t.check('audit RUNTIME_BOOTSTRAP_PULLED cohérent', audit === `${key.keyId}/pro`, audit);
});

await t.run('refus instance : diagnostic REFUSED, alerte de supervision puis retour HEALTHY', async () => {
  await postAs(`/control/v1/operator/instances/${state.instanceAId}/status`, { status: 'DISABLED', reason });
  const refused = await pullBootstrap(state.installationAId, state.keysA);
  t.check(
    'bootstrap instance désactivée → 403 CC.INSTANCE_INACTIVE',
    refused.status === 403 && refused.body.code === 'CC.INSTANCE_INACTIVE',
    `${refused.status} ${code(refused.body)}`,
  );
  const diag = await diagnostics(state.installationAId);
  t.check(
    'état REFUSED avec dernier refus et compteurs',
    diag.state === 'REFUSED'
      && diag.lastRefusal?.action === 'RUNTIME_BOOTSTRAP_REFUSED'
      && diag.lastRefusal?.reason === 'INSTANCE_INACTIVE'
      && diag.lastRefusal?.sequence > diag.lastPull?.sequence
      && diag.counts.refusedTotal === 1
      && diag.counts.refused24h === 1
      && diag.counts.pulledTotal === 1
      && diag.recentEvents[0].action === 'RUNTIME_BOOTSTRAP_REFUSED'
      && diag.recentEvents[0].metadata?.reason === 'INSTANCE_INACTIVE',
    JSON.stringify({ state: diag.state, lastRefusal: diag.lastRefusal, counts: diag.counts }),
  );
  const overview = await getJson('/control/v1/operator/supervision/overview?edition=pro');
  const alert = (overview.alerts ?? []).find(
    (a) => a.code === 'RUNTIME_BOOTSTRAP_REFUSING' && a.subjectId === state.installationAId,
  );
  t.check(
    'overview supervision : alerte RUNTIME_BOOTSTRAP_REFUSING WARN',
    alert?.severity === 'WARN' && alert?.subjectType === 'INSTALLATION'
      && alert?.subjectLabel === 'Instance Flotte L18'
      && typeof alert?.observedAt === 'string',
    JSON.stringify(alert),
  );
  await postAs(`/control/v1/operator/instances/${state.instanceAId}/status`, { status: 'ACTIVE', reason });
  const recovered = await pullBootstrap(state.installationAId, state.keysA);
  state.lastPullAtMs = Date.now();
  const after = await diagnostics(state.installationAId);
  t.check(
    'pull après réactivation → HEALTHY, refus conservé, 2 pulls',
    recovered.status === 200
      && after.state === 'HEALTHY'
      && after.lastRefusal?.action === 'RUNTIME_BOOTSTRAP_REFUSED'
      && after.lastPull?.sequence > after.lastRefusal?.sequence
      && after.counts.pulledTotal === 2
      && after.counts.refusedTotal === 1
      && after.recentEvents.length === 3,
    JSON.stringify({ state: after.state, counts: after.counts }),
  );
  const overviewAfter = await getJson('/control/v1/operator/supervision/overview?edition=pro');
  t.check(
    'alerte RUNTIME_BOOTSTRAP_REFUSING retirée après pull réussi',
    !hasAlert(overviewAfter.alerts, 'RUNTIME_BOOTSTRAP_REFUSING', state.installationAId),
    JSON.stringify(overviewAfter.alerts),
  );
});

await t.run('installation révoquée : état REVOKED prioritaire et rejet d’authentification compté', async () => {
  await postAs(`/control/v1/operator/installations/${state.installationBId}/revoke`, { reason });
  const rejected = await pullBootstrap(state.installationBId, state.keysB);
  t.check(
    'bootstrap installation révoquée → 403 CC.INSTALLATION_REVOKED',
    rejected.status === 403 && rejected.body.code === 'CC.INSTALLATION_REVOKED',
    `${rejected.status} ${code(rejected.body)}`,
  );
  const diag = await diagnostics(state.installationBId);
  t.check(
    'diagnostic REVOKED avec dernier refus INSTALLATION_AUTH_REJECTED',
    diag.state === 'REVOKED'
      && diag.installation.status === 'REVOKED'
      && diag.lastRefusal?.action === 'INSTALLATION_AUTH_REJECTED'
      && diag.lastRefusal?.reason === 'REVOKED'
      && (diag.lastPull ?? null) === null
      && diag.counts.pulledTotal === 0
      && diag.counts.refusedTotal === 0
      && diag.counts.authRejectedTotal === 1
      && diag.counts.refused24h === 1
      && diag.recentEvents.length === 1
      && diag.recentEvents[0].action === 'INSTALLATION_AUTH_REJECTED',
    JSON.stringify(diag),
  );
  const overview = await getJson('/control/v1/operator/supervision/overview?edition=pro');
  t.check(
    'installation révoquée exclue des alertes de bootstrap',
    !hasAlert(overview.alerts, 'RUNTIME_BOOTSTRAP_REFUSING', state.installationBId)
      && !hasAlert(overview.alerts, 'RUNTIME_BOOTSTRAP_STALE', state.installationBId),
    JSON.stringify(overview.alerts),
  );
});

await t.run('jauges Prometheus runtime_bootstrap (avant staleness)', async () => {
  const text = await metricsText();
  const dbPulls = Number(
    psql(database, "select count(*) from cc_audit_event where action = 'RUNTIME_BOOTSTRAP_PULLED'"),
  );
  const dbRefusals = Number(
    psql(
      database,
      "select count(*) from cc_audit_event where action in ('RUNTIME_BOOTSTRAP_REFUSED', 'INSTALLATION_AUTH_REJECTED')",
    ),
  );
  t.check(
    'pulls_24h et refusals_24h exposés et égaux au journal d’audit',
    dbPulls === 2 && dbRefusals === 2
      && metricValue(text, 'cc_business_runtime_bootstrap_pulls_24h') === 2
      && metricValue(text, 'cc_business_runtime_bootstrap_refusals_24h') === 2,
    `db=${dbPulls}/${dbRefusals} metrics=${metricValue(text, 'cc_business_runtime_bootstrap_pulls_24h')}/${metricValue(text, 'cc_business_runtime_bootstrap_refusals_24h')}`,
  );
  t.check(
    'stale_installations à 0 avant fenêtre de fraîcheur',
    metricValue(text, 'cc_business_runtime_bootstrap_stale_installations') === 0,
    String(metricValue(text, 'cc_business_runtime_bootstrap_stale_installations')),
  );
});

await t.run('staleness : fenêtre courte, diagnostic STALE, alerte, jauge et retour à HEALTHY', async () => {
  server.stop();
  await sleep(500);
  const shortEnv = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_METRICS_SCRAPE_TOKEN: scrapeToken,
      CC_RUNTIME_BOOTSTRAP_DIAGNOSTICS_STALE_AFTER: `PT${staleAfterSeconds}S`,
    },
  });
  server = await startBackend({ env: shortEnv, label: 'backend flotte fenêtre courte' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.121');
  while (Date.now() - state.lastPullAtMs < (staleAfterSeconds + 1) * 1000) {
    await sleep(200);
  }
  const diag = await diagnostics(state.installationAId);
  t.check(
    'diagnostic STALE avec fenêtre configurée et cache hors ligne encore actif',
    diag.state === 'STALE'
      && diag.staleAfterSeconds === staleAfterSeconds
      && diag.offlineCacheActive === true
      && diag.counts.pulledTotal === 2,
    JSON.stringify({ state: diag.state, staleAfterSeconds: diag.staleAfterSeconds, offlineCacheActive: diag.offlineCacheActive }),
  );
  const overview = await getJson('/control/v1/operator/supervision/overview');
  const alert = (overview.alerts ?? []).find(
    (a) => a.code === 'RUNTIME_BOOTSTRAP_STALE' && a.subjectId === state.installationAId,
  );
  t.check(
    'overview supervision : alerte RUNTIME_BOOTSTRAP_STALE WARN',
    alert?.severity === 'WARN' && alert?.subjectType === 'INSTALLATION'
      && alert?.subjectLabel === 'Instance Flotte L18'
      && alert?.observedAt === diag.lastPull?.occurredAt,
    JSON.stringify(alert),
  );
  const overviewStandard = await getJson('/control/v1/operator/supervision/overview?edition=standard');
  t.check(
    'filtre édition : aucune alerte de bootstrap pour une autre édition',
    !hasAlert(overviewStandard.alerts, 'RUNTIME_BOOTSTRAP_STALE', state.installationAId),
    JSON.stringify(overviewStandard.alerts),
  );
  const text = await metricsText();
  t.check(
    'jauge stale_installations = 1',
    metricValue(text, 'cc_business_runtime_bootstrap_stale_installations') === 1,
    String(metricValue(text, 'cc_business_runtime_bootstrap_stale_installations')),
  );
  const pulled = await pullBootstrap(state.installationAId, state.keysA);
  t.check('bootstrap signé après redémarrage → 200', pulled.status === 200, `${pulled.status} ${code(pulled.body)}`);
  const recovered = await diagnostics(state.installationAId);
  t.check(
    'pull récent → HEALTHY et 3 pulls',
    recovered.state === 'HEALTHY' && recovered.counts.pulledTotal === 3,
    JSON.stringify({ state: recovered.state, counts: recovered.counts }),
  );
  const overviewAfter = await getJson('/control/v1/operator/supervision/overview');
  t.check(
    'alerte RUNTIME_BOOTSTRAP_STALE retirée',
    !hasAlert(overviewAfter.alerts, 'RUNTIME_BOOTSTRAP_STALE', state.installationAId),
    JSON.stringify(overviewAfter.alerts),
  );
  const textAfter = await metricsText();
  t.check(
    'jauge stale_installations revenue à 0, pulls_24h = 3',
    metricValue(textAfter, 'cc_business_runtime_bootstrap_stale_installations') === 0
      && metricValue(textAfter, 'cc_business_runtime_bootstrap_pulls_24h') === 3
      && metricValue(textAfter, 'cc_business_runtime_bootstrap_refusals_24h') === 2,
    `stale=${metricValue(textAfter, 'cc_business_runtime_bootstrap_stale_installations')} pulls=${metricValue(textAfter, 'cc_business_runtime_bootstrap_pulls_24h')} refusals=${metricValue(textAfter, 'cc_business_runtime_bootstrap_refusals_24h')}`,
  );
});

await t.run('filtres d’audit réévalués après les événements de bootstrap', async () => {
  const refused = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, action: 'RUNTIME_BOOTSTRAP_REFUSED', limit: 100 })}`,
  );
  t.check(
    'filtre action RUNTIME_BOOTSTRAP_REFUSED : un seul refus pour A',
    refused.items.length === 1
      && refused.items[0].metadata?.reason === 'INSTANCE_INACTIVE'
      && refused.items[0].targetId === state.installationAId,
    JSON.stringify(refused.items.map((e) => [e.sequence, e.metadata])),
  );
  const pulls = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, action: 'RUNTIME_BOOTSTRAP_PULLED', limit: 2 })}`,
  );
  t.check(
    'filtre action RUNTIME_BOOTSTRAP_PULLED paginé à 2 sur 3 pulls',
    pulls.items.length === 2
      && pulls.items.every((e) => e.action === 'RUNTIME_BOOTSTRAP_PULLED' && e.targetId === state.installationAId)
      && typeof pulls.nextCursor === 'string',
    JSON.stringify(pulls.items.map((e) => e.sequence)),
  );
  const page2 = await getJson(
    `/control/v1/operator/audit${queryString({ targetType: 'INSTALLATION', targetId: state.installationAId, action: 'RUNTIME_BOOTSTRAP_PULLED', cursor: pulls.nextCursor, limit: 2 })}`,
  );
  t.check(
    'page 2 du filtre action : dernier pull, pas de curseur suivant',
    page2.items.length === 1
      && page2.items[0].sequence < pulls.items[1].sequence
      && (page2.nextCursor ?? null) === null,
    JSON.stringify(page2),
  );
});

await t.run('chaîne d’audit valide après diagnostics', async () => {
  const events = psql(database, 'select count(*) from cc_audit_event');
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check(
    'chaîne d’audit valide (--verify-audit)',
    chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`,
  );
});

const ok = t.summary('E2E diagnostics de flotte L18');
server?.stop();
process.exit(ok ? 0 : 1);
