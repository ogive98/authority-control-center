// Preuve E2E de la mesure continue des SLO (CC-ADR-022) sur base jetable :
// échantillonnage santé/connexion/battement/licence, agrégats minute V13, API overview,
// alertes forcées par cibles basses, manifestes sauvegarde/restauration, rétention, ETag 304.
// Usage : node tools/gate6/slo-e2e.mjs
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  openSession,
  psql,
  provisionOperator,
  recreateDatabase,
  signedAgentRequest,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';
import { randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const database = 'authority_cc_gate6_slo';
const port = 8106;
const email = 'gate6-slo@example.test';
const password = 'Gate6-Slo-Password-2026!';
const reason = 'Preuve SLO Gate 6';
const t = assertions();
const secrets = disposableSecrets();
const statusDir = mkdtempSync(join(tmpdir(), 'cc-slo-status-'));

function backupStamp(date) {
  return date.toISOString().replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
}

let server;
let env;
try {
  console.log(`Preuve SLO — base jetable ${database}`);
  recreateDatabase(database);
  applyRoles(database);
  env = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_SLO_FLUSH_INTERVAL_MS: '1000',
      CC_SLO_EVALUATE_INTERVAL_MS: '800',
      CC_SLO_EVALUATE_INITIAL_DELAY_MS: '400',
      CC_SLO_LOGIN_P95_MS: '1',
      CC_SLO_HEARTBEAT_P95_MS: '1',
      CC_SLO_LICENSE_P95_MS: '1',
      CC_SLO_AVAILABILITY_TARGET: '99.5',
      CC_SLO_RETENTION_DAYS: '35',
      CC_SLO_STATUS_DIR: statusDir,
    },
  });
  const provisioned = provisionOperator({ env, email, password });
  const totpSecret = provisioned.totpSecret;
  server = await startBackend({ env, label: 'backend SLO' });
  const base = server.baseUrl;

  await t.run('migrations V1–V21 (V14 cc_slo_minute)', async () => {
    const versions = psql(database, 'select string_agg(version, \',\' order by installed_rank) from flyway_schema_history where success');
    t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  });

  await t.run('accès et validation de l’API SLO', async () => {
    const anonymous = await fetch(`${base}/control/v1/operator/slo/overview`);
    t.check('sans session → 401', anonymous.status === 401, String(anonymous.status));
  });

  const client = await openSession(base, email, password, totpSecret);
  await client.get('/control/v1/operator/me');

  await t.run('trafic SLI : santé, connexion, battement signé, licence', async () => {
    const badLogin = await fetch(`${base}/control/v1/operator/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, password: 'Mauvais-Password-2026!' }),
    });
    t.check('échec de connexion 401 compté comme erreur client ignorée', badLogin.status === 401, String(badLogin.status));

    for (let i = 0; i < 3; i++) {
      const health = await fetch(`${base}/control/v1/health`);
      t.check(`sonde santé ${i + 1} → 200`, health.status === 200, String(health.status));
    }

    const stepUp = totp(totpSecret);
    const post = async (path, body) => {
      const response = await client.post(path, body, { stepUpCode: totp(totpSecret), idempotencyKey: randomUUID() });
      if (response.status !== 200 && response.status !== 201) {
        throw new Error(`${path} → ${response.status} ${JSON.stringify(response.body)}`);
      }
      return response.body;
    };
    const customer = await post('/control/v1/operator/customers', { name: 'Client SLO', reason });
    const instance = await post('/control/v1/operator/instances', {
      customerId: customer.id, name: 'Instance SLO', editionCode: 'pro', environment: 'production', reason,
    });
    await post('/control/v1/operator/licenses', {
      instanceId: instance.id, plan: 'pro', expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(), graceDays: 0, reason,
    });
    const token = await post(`/control/v1/operator/instances/${instance.id}/enrollment-tokens`, { reason });
    const keys = agentKeys();
    const enrolled = await enroll(base, token.token, keys);
    t.check('installation enrôlée', enrolled.status === 201 && Boolean(enrolled.body.installationId), `${enrolled.status}`);
    const installationId = enrolled.body.installationId;
    const heartbeat = await signedAgentRequest(base, installationId, keys, 'POST', '/control/v1/installations/heartbeat',
      { appVersion: '1.0.0', health: 'OK', clockSkewMs: 0 });
    t.check('battement signé → 200', heartbeat.status === 200, String(heartbeat.status));
    const license = await signedAgentRequest(base, installationId, keys, 'GET', '/control/v1/installations/current/license');
    t.check('retrait de licence → 200', license.status === 200, String(license.status));
    void stepUp;
  });

  await t.run('overview 1h : cibles, disponibilité, latences, alertes', async () => {
    const overview = await client.get('/control/v1/operator/slo/overview?window=1h');
    t.check('GET overview 1h → 200', overview.status === 200, `${overview.status} ${JSON.stringify(overview.body)}`);
    const body = overview.body;
    t.check('fenêtre 1h pas de 60 s', body.window?.key === '1h' && body.window?.stepSeconds === 60, JSON.stringify(body.window));
    t.check('cibles SLO exposées', body.targets?.availabilityPercent === 99.5
      && body.targets?.loginP95Ms === 1 && body.targets?.heartbeatP95Ms === 1 && body.targets?.licenseP95Ms === 1
      && body.targets?.restoreMaxAgeDays === 90, JSON.stringify(body.targets));
    t.check('budget d’erreur 28 j calculé', body.targets?.errorBudgetMinutes28d === 201.6, String(body.targets?.errorBudgetMinutes28d));
    t.check('disponibilité 100 % sans erreur', body.availability?.availabilityPercent === 100
      && body.availability?.errors === 0 && body.availability?.status === 'OK', JSON.stringify(body.availability));
    t.check('sondes santé échantillonnées', body.availability?.samples >= 3, String(body.availability?.samples));
    for (const endpoint of ['login', 'heartbeat', 'license']) {
      const latency = body.latencies?.find((item) => item.endpoint === endpoint);
      t.check(`latence ${endpoint} mesurée (p95 conservateur ≥ 50 ms)`, Boolean(latency)
        && latency.requests >= 1 && latency.p95Ms >= 50 && latency.p50Ms >= 50 && latency.p99Ms >= 50,
      JSON.stringify(latency));
      t.check(`latence ${endpoint} en dépassement (cible 1 ms)`, latency?.status === 'BREACH', latency?.status);
      t.check(`alerte SLO_LATENCY_BREACH ${endpoint}`, body.alerts?.some((alert) =>
        alert.code === 'SLO_LATENCY_BREACH' && alert.subjectId === endpoint && alert.severity === 'WARN'),
      JSON.stringify(body.alerts));
    }
    t.check('séries présentes et cohérentes avec la disponibilité', Array.isArray(body.series) && body.series.length >= 1
      && body.series.reduce((sum, point) => sum + (point.healthRequests ?? 0), 0) === body.availability.samples,
    JSON.stringify(body.series));
    t.check('aucune alerte SLO_NO_DATA (sonde fraîche)', !body.alerts?.some((alert) => alert.code === 'SLO_NO_DATA'));
    t.check('manifestes absents : sauvegarde MISSING + restauration MISSING',
      body.backup?.status === 'MISSING' && body.restore?.status === 'MISSING'
        && body.alerts?.some((alert) => alert.code === 'SLO_BACKUP_MISSING' && alert.severity === 'WARN')
        && body.alerts?.some((alert) => alert.code === 'SLO_RESTORE_NOT_MEASURED' && alert.severity === 'INFO'),
      JSON.stringify({ backup: body.backup, restore: body.restore, alerts: body.alerts }));

    const invalid = await client.get('/control/v1/operator/slo/overview?window=2y');
    t.check('fenêtre inconnue → 400 CC.VALIDATION_FAILED',
      invalid.status === 400 && invalid.body.code === 'CC.VALIDATION_FAILED', JSON.stringify(invalid));
    const windows = ['24h', '7d', '28d'];
    for (const window of windows) {
      const response = await client.get(`/control/v1/operator/slo/overview?window=${window}`);
      t.check(`fenêtre ${window} → 200`, response.status === 200 && response.body.window?.key === window, String(response.status));
    }
  });

  await t.run('alertes SLO journalisées sans attendre la console', async () => {
    const deadline = Date.now() + 8_000;
    let logged = false;
    while (Date.now() < deadline) {
      if (server.output().includes('SLO_ALERT SLO_LATENCY_BREACH login')) {
        logged = true;
        break;
      }
      await sleep(250);
    }
    t.check('journal SLO_ALERT SLO_LATENCY_BREACH login émis', logged);
  });

  await t.run('manifestes sauvegarde et restauration', async () => {
    const freshBackup = join(statusDir, 'cc-backup-fresh.json');
    writeFileSync(freshBackup, JSON.stringify({
      createdAt: backupStamp(new Date()),
      database,
      schemaVersion: '13',
      file: 'cc-backup-gate6.pgpa',
    }));
    writeFileSync(join(statusDir, 'restore-fresh.json'), JSON.stringify({
      completedAt: new Date().toISOString(), durationSeconds: 15, database,
    }));
    let overview = await client.get('/control/v1/operator/slo/overview?window=24h');
    t.check('sauvegarde fraîche → OK, sans alerte', overview.body.backup?.status === 'OK'
      && !overview.body.alerts?.some((alert) => alert.code === 'SLO_BACKUP_STALE' || alert.code === 'SLO_BACKUP_MISSING'),
    JSON.stringify(overview.body.backup));
    t.check('restauration fraîche → OK (15 s)', overview.body.restore?.status === 'OK'
      && overview.body.restore?.durationSeconds === 15
      && !overview.body.alerts?.some((alert) => alert.code.startsWith('SLO_RESTORE_')), JSON.stringify(overview.body.restore));

    unlinkSync(freshBackup);
    const oldBackup = join(statusDir, 'cc-backup-old.json');
    writeFileSync(oldBackup, JSON.stringify({
      createdAt: backupStamp(new Date(Date.now() - 60 * 3600 * 1000)), schemaVersion: '13', file: 'old.pgpa',
    }));
    overview = await client.get('/control/v1/operator/slo/overview?window=24h');
    t.check('sauvegarde > 48 h → BREACH + alerte CRITICAL', overview.body.backup?.status === 'BREACH'
      && overview.body.alerts?.some((alert) => alert.code === 'SLO_BACKUP_STALE' && alert.severity === 'CRITICAL'),
    JSON.stringify({ backup: overview.body.backup, alerts: overview.body.alerts }));

    writeFileSync(join(statusDir, 'restore-fresh.json'), JSON.stringify({
      completedAt: new Date().toISOString(), durationSeconds: 20000,
    }));
    overview = await client.get('/control/v1/operator/slo/overview?window=24h');
    t.check('restauration > 4 h → BREACH + alerte SLO_RESTORE_SLOW', overview.body.restore?.status === 'BREACH'
      && overview.body.alerts?.some((alert) => alert.code === 'SLO_RESTORE_SLOW' && alert.severity === 'WARN'),
    JSON.stringify({ restore: overview.body.restore, alerts: overview.body.alerts }));
  });

  await t.run('vidage en base, rétention et cumul additif', async () => {
    await sleep(2600);
    const health = psql(database, "select coalesce(sum(requests), 0) || ',' || coalesce(sum(errors), 0) || ',' || count(*) from cc_slo_minute where endpoint = 'health'");
    const [healthRequests, healthErrors, healthRows] = health.split(',').map(Number);
    t.check('cc_slo_minute alimentée pour health', healthRows >= 1 && healthRequests >= 3 && healthErrors === 0, health);
    const loginRows = psql(database, "select count(*) from cc_slo_minute where endpoint = 'login' and requests >= 1");
    t.check('cc_slo_minute alimentée pour login', Number(loginRows) >= 1, loginRows);
    const overview = await client.get('/control/v1/operator/slo/overview?window=1h');
    t.check('overview agrège base + mémoire sans double compte', overview.body.availability?.samples >= healthRequests,
      `api=${overview.body.availability?.samples} db=${healthRequests}`);

    psql(database, "insert into cc_slo_minute (bucket_start, endpoint, requests, le_50) values (date_trunc('minute', now() - interval '40 days'), 'license', 7, 7)");
    psql(database, "insert into cc_slo_minute (bucket_start, endpoint, requests, le_50) values (date_trunc('minute', now() - interval '10 days'), 'heartbeat', 5, 5)");
    await sleep(2600);
    const oldRows = psql(database, "select count(*) from cc_slo_minute where bucket_start = date_trunc('minute', now() - interval '40 days') and endpoint = 'license'");
    const keptRows = psql(database, "select count(*) from cc_slo_minute where bucket_start = date_trunc('minute', now() - interval '10 days') and endpoint = 'heartbeat'");
    t.check('purge de rétention (> 35 j) exécutée au vidage', oldRows === '0', oldRows);
    t.check('données récentes conservées (10 j)', keptRows === '1', keptRows);
  });

  await t.run('ETag conditionnel sur lectures stables (G8)', async () => {
    for (const path of ['/control/v1/operator/editions', '/control/v1/operator/me']) {
      const first = await fetch(`${base}${path}`, { headers: { Cookie: client.cookie() } });
      const etag = first.headers.get('etag');
      await first.text();
      t.check(`${path} → 200 avec ETag`, first.status === 200 && Boolean(etag), `${first.status} etag=${etag}`);
      const second = await fetch(`${base}${path}`, {
        headers: { Cookie: client.cookie(), 'If-None-Match': etag ?? '' },
      });
      await second.text();
      t.check(`${path} + If-None-Match → 304`, second.status === 304, String(second.status));
    }
    const overview = await fetch(`${base}/control/v1/operator/slo/overview`, { headers: { Cookie: client.cookie() } });
    await overview.text();
    t.check('overview SLO sans ETag (contenu dynamique)', overview.status === 200 && !overview.headers.get('etag'),
      `etag=${overview.headers.get('etag')}`);
  });
} finally {
  if (server) {
    server.stop();
  }
  rmSync(statusDir, { recursive: true, force: true });
}

const ok = t.summary('Preuve SLO Gate 6');
process.exit(ok ? 0 : 1);
