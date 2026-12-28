// Preuve E2E L24 / CC-ADR-034 : supervision externe de production (R-23/R-25).
// Sonde hors processus tools/supervision/cc-external-probe.sh (manifestes external-probe-*.json non secrets,
// chien de garde sur UP uniquement, URL sans requête/secret), API lecture seule
// /control/v1/operator/external-supervision/status, alertes SLO externes, jauges Prometheus,
// mode requis/optionnel, manifestes mal formés ignorés, unités systemd et documentation alignées,
// aucune migration (chaîne V1–V19 inchangée).
// Usage : node tools/gate6/external-supervision-e2e.mjs
import { spawn } from 'node:child_process';
import http from 'node:http';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  openSession,
  provisionOperator,
  psql,
  recreateDatabase,
  repoRoot,
  sleep,
  startBackend,
} from './lib.mjs';

const database = process.env.CC_GATE6_EXTERNAL_DATABASE ?? 'authority_cc_gate6_external';
const port = 8122;
const portOptional = 8123;
const email = 'external-admin@example.test';
const password = 'External-Admin-Password-2026!';
const workRoot = mkdtempSync(tmpdir() + '/cc-gate6-external-').replace(/\\/g, '/');
const statusDir = `${workRoot}/status`;
const scrapeToken = 'gate6-scrape-' + randomBytes(12).toString('hex');
const probeQuerySecret = 'probe-query-secret-xyz';
const heartbeatSecret = 'heartbeat-secret-xyz';
const heartbeatToken = 'hb-token-secret-xyz';
const downQuerySecret = 'down-query-secret-xyz';

const t = assertions();
const secrets = disposableSecrets();
const commandOutputs = [];
const state = { base: '', totpSecret: '', staleManifest: '', upManifest: '', downManifest: '' };

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function listExternalFiles(directory = statusDir) {
  if (!existsSync(directory)) {
    return [];
  }
  return readdirSync(directory)
    .filter((name) => name.startsWith('external-probe-') && name.endsWith('.json'))
    .sort();
}

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

function cleanExternal() {
  for (const name of listExternalFiles(statusDir)) {
    rmSync(`${statusDir}/${name}`, { force: true });
  }
}

function envWith(overrides) {
  const env = {
    ...process.env,
    CC_EXTERNAL_STATUS_DIR: statusDir,
    CC_EXTERNAL_PROBE_URL: `${state.base}/control/v1/health`,
    CC_EXTERNAL_PROBE_ID: 'prod-eu-1',
    ...overrides,
  };
  for (const [key, value] of Object.entries(overrides)) {
    if (value === undefined) {
      delete env[key];
    }
  }
  return env;
}

function runProbe(overrides = {}) {
  const before = new Set(listExternalFiles(statusDir));
  return new Promise((resolve, reject) => {
    const child = spawn('bash', ['tools/supervision/cc-external-probe.sh'], {
      cwd: repoRoot,
      env: envWith(overrides),
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    child.stdout.on('data', (chunk) => (output += chunk));
    child.stderr.on('data', (chunk) => (output += chunk));
    child.on('error', reject);
    child.on('close', (status) => {
      commandOutputs.push(output);
      const created = listExternalFiles(statusDir).filter((name) => !before.has(name));
      resolve({
        status,
        output,
        created,
        manifestFile: created[0] ?? null,
        manifest: created.length === 1 ? readJson(`${statusDir}/${created[0]}`) : null,
      });
    });
  });
}

function writeProbe(name, row) {
  const path = `${statusDir}/external-probe-${name}.json`;
  writeFileSync(path, JSON.stringify(row));
  return path;
}

function metricRaw(text, name) {
  const match = new RegExp(`^${name}(?:\\{[^}]*\\})?\\s+(\\S+)$`, 'm').exec(text);
  return match ? match[1] : null;
}

async function getMetrics(base) {
  const response = await fetch(`${base}/control/v1/metrics/prometheus`, {
    headers: { Authorization: `Bearer ${scrapeToken}` },
  });
  return { status: response.status, text: await response.text() };
}

async function waitFor(fn, timeoutMs = 5_000, intervalMs = 100) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const value = await fn();
    if (value) {
      return value;
    }
    await sleep(intervalMs);
  }
  return null;
}

const heartbeatHits = [];
const heartbeatServer = http.createServer((req, res) => {
  heartbeatHits.push(req.url ?? '');
  res.writeHead(200, { 'Content-Type': 'text/plain' });
  res.end('ok');
});
await new Promise((resolve) => heartbeatServer.listen(0, '127.0.0.1', resolve));
const heartbeatPort = heartbeatServer.address().port;
const heartbeatUrl = `http://127.0.0.1:${heartbeatPort}/ping/${heartbeatSecret}?token=${heartbeatToken}`;

let closedServer = http.createServer();
await new Promise((resolve) => closedServer.listen(0, '127.0.0.1', resolve));
const closedPort = closedServer.address().port;
await new Promise((resolve) => closedServer.close(resolve));

let server;
let optionalServer;
let client;
let optionalClient;

const getExternal = async (target = client) => {
  const response = await target.get('/control/v1/operator/external-supervision/status');
  if (response.status !== 200) {
    throw new Error(`/external-supervision/status → ${response.status} ${code(response.body)}`);
  }
  return response.body;
};
const getSlo = async (target = client) => {
  const response = await target.get('/control/v1/operator/slo/overview?window=1h');
  if (response.status !== 200) {
    throw new Error(`/slo/overview → ${response.status} ${code(response.body)}`);
  }
  return response.body;
};
const externalAlert = (slo, wanted) => slo.alerts?.find((alert) => alert.code === wanted) ?? null;

try {
  console.log(`Preuve E2E supervision externe L24 — base jetable ${database}, répertoire ${workRoot}`);
  mkdirSync(statusDir, { recursive: true });
  recreateDatabase(database);
  applyRoles(database);
  const baseExtra = {
    CC_AUTH_RATE_LIMIT: '1000',
    CC_AUDIT_ANCHOR_ENABLED: 'false',
    CC_RETENTION_ENABLED: 'false',
    CC_SLO_EVALUATE_INTERVAL_MS: '3600000',
    CC_SLO_EVALUATE_INITIAL_DELAY_MS: '3600000',
    CC_SLO_STATUS_DIR: statusDir,
    CC_EXTERNAL_SUPERVISION_REQUIRED: 'true',
    CC_EXTERNAL_PROBE_MAX_AGE: 'PT5M',
    CC_METRICS_SCRAPE_TOKEN: scrapeToken,
  };
  const env = backendEnv({ database, secrets, port, extra: baseExtra });

  await t.run('provisionnement et chaîne de migrations inchangée (V1–V19, aucun V20)', async () => {
    applyRoles(database);
    const provisioned = provisionOperator({ env, email, password });
    applyRoles(database);
    state.totpSecret = provisioned.totpSecret;
    const versions = psql(
      database,
      "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
    );
    t.check('migrations V1 à V19 appliquées (L24 sans migration)',
      versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19', versions);
    const count = psql(database, 'select count(*) from flyway_schema_history where success');
    t.check('19 migrations réussies, pas de V20', count === '19', count);
    const migrations = readdirSync('backend/src/main/resources/db/migration');
    t.check('aucun fichier de migration V20 dans le dépôt',
      !migrations.some((name) => name.startsWith('V20__')) && migrations.includes('V19__audit_anchoring.sql'),
      migrations.filter((name) => name.startsWith('V20')).join(','));
  });

  await t.run('démarrage du backend et refus anonyme', async () => {
    server = await startBackend({ env, label: 'backend supervision externe L24' });
    state.base = server.baseUrl;
    const anonymous = await fetch(`${state.base}/control/v1/operator/external-supervision/status`);
    t.check('statut de supervision externe sans session → 401', anonymous.status === 401, String(anonymous.status));
    const anonymousMetrics = await fetch(`${state.base}/control/v1/metrics/prometheus`);
    t.check('scrape Prometheus sans jeton → 401', anonymousMetrics.status === 401, String(anonymousMetrics.status));
  });

  client = await openSession(state.base, email, password, state.totpSecret);

  await t.run('état initial requis sans manifeste : MISSING, alerte WARN, métriques neutres, lecture sans audit', async () => {
    const before = Number(psql(database, 'select count(*) from cc_audit_event'));
    const status = await getExternal();
    const after = Number(psql(database, 'select count(*) from cc_audit_event'));
    t.check('lecture du statut externe sans écriture d’audit', after === before, `${before} → ${after}`);
    t.check('MISSING configuré : aucun relevé chargé, last null, récent vide',
      status.configured === true && status.state === 'MISSING' && status.loadedProbes === 0
        && (status.latest ?? null) === null && Array.isArray(status.recent) && status.recent.length === 0,
      JSON.stringify(status));
    t.check('MISSING : âge max 300 s, aucun compteur 24 h, disponibilité nulle, aucun échec consécutif, non périmé',
      status.maxAgeSeconds === 300 && status.probes24h === 0 && status.up24h === 0 && status.down24h === 0
        && (status.availabilityPercent24h ?? null) === null && status.consecutiveFailures === 0 && status.stale === false,
      JSON.stringify({ maxAge: status.maxAgeSeconds, probes: status.probes24h, availability: status.availabilityPercent24h }));
    const slo = await getSlo();
    t.check('SLO : alerte SLO_EXTERNAL_PROBE_MISSING WARN sans alerte DOWN/STALE',
      externalAlert(slo, 'SLO_EXTERNAL_PROBE_MISSING')?.severity === 'WARN'
        && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN') && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_STALE'),
      JSON.stringify(slo.alerts));
    const metrics = await getMetrics(state.base);
    t.check('métriques initiales : sonde 0, disponibilité et âge NaN, aucun secret dans le scrape',
      metrics.status === 200
        && Number(metricRaw(metrics.text, 'cc_slo_external_probe_up')) === 0
        && Number.isNaN(Number(metricRaw(metrics.text, 'cc_slo_external_availability_percent')))
        && Number.isNaN(Number(metricRaw(metrics.text, 'cc_slo_external_probe_age_seconds')))
        && !metrics.text.includes(scrapeToken) && !metrics.text.includes(password)
        && !metrics.text.includes(secrets.mfaKey),
      `up=${metricRaw(metrics.text, 'cc_slo_external_probe_up')} avail=${metricRaw(metrics.text, 'cc_slo_external_availability_percent')}`);
  });

  await t.run('gardes de configuration de la sonde : sortie 2 et codes stables, aucun manifeste', async () => {
    const cases = [
      ['STATUS_DIR_MISSING', { CC_EXTERNAL_STATUS_DIR: undefined, CC_SLO_STATUS_DIR: undefined }],
      ['PROBE_ID_INVALID', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_PROBE_ID: 'bad id' }],
      ['TIMEOUT_INVALID', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_PROBE_TIMEOUT_SECONDS: '0' }],
      ['EXPECTED_STATUS_INVALID', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_PROBE_EXPECTED_STATUS: '99' }],
      ['KEEP_COUNT_INVALID', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_PROBE_KEEP_COUNT: '0' }],
      ['INVALID_TARGET', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_PROBE_URL: 'ftp://127.0.0.1/health' }],
      ['INVALID_HEARTBEAT_URL', { CC_EXTERNAL_STATUS_DIR: statusDir, CC_EXTERNAL_HEARTBEAT_URL: 'not-a-url' }],
    ];
    for (const [errorCode, overrides] of cases) {
      const result = await runProbe(overrides);
      t.check(`${errorCode} → sortie 2 sans manifeste`,
        result.status === 2 && result.output.includes(`EXTERNAL_PROBE_FAILED code=${errorCode} exit=2`)
          && result.created.length === 0,
        `exit ${result.status} ${result.output.trim().slice(0, 160)}`);
    }
    const blockedFile = `${workRoot}/blocked-file`;
    writeFileSync(blockedFile, 'x');
    const unwritable = await runProbe({ CC_EXTERNAL_STATUS_DIR: blockedFile });
    t.check('STATUS_DIR_UNWRITABLE → sortie 2 sans manifeste',
      unwritable.status === 2 && unwritable.output.includes('EXTERNAL_PROBE_FAILED code=STATUS_DIR_UNWRITABLE exit=2')
        && listExternalFiles(statusDir).length === 0,
      `exit ${unwritable.status} ${unwritable.output.trim().slice(0, 160)}`);
  });

  await t.run('unités systemd, script, exemple d’environnement et documentation alignés', async () => {
    const service = readFileSync('tools/supervision/systemd/cc-external-probe.service', 'utf8');
    const timer = readFileSync('tools/supervision/systemd/cc-external-probe.timer', 'utf8');
    const envExample = readFileSync('tools/supervision/systemd/probe.env.example', 'utf8');
    const script = readFileSync('tools/supervision/cc-external-probe.sh', 'utf8');
    t.check('service systemd : oneshot, authority-cc, UMask 0077, ExecStart sonde, EnvironmentFile et écriture limitée',
      service.includes('Type=oneshot') && service.includes('User=authority-cc')
        && service.includes('UMask=0077')
        && service.includes('ExecStart=/opt/authority-control-center/tools/supervision/cc-external-probe.sh')
        && service.includes('EnvironmentFile=/etc/authority-cc/external-probe.env')
        && service.includes('ReadWritePaths=/var/lib/authority-cc/ops-status'),
      service);
    t.check('service systemd : durcissement NoNewPrivileges, PrivateTmp, ProtectHome, ProtectSystem',
      ['NoNewPrivileges=true', 'PrivateTmp=true', 'ProtectHome=true', 'ProtectSystem=full']
        .every((line) => service.includes(line)), service);
    t.check('timer systemd : chaque minute, précision 5 s, non persistant, unité dédiée',
      timer.includes('OnCalendar=*-*-* *:*:00') && timer.includes('AccuracySec=5s')
        && timer.includes('Persistent=false') && timer.includes('Unit=cc-external-probe.service')
        && timer.includes('WantedBy=timers.target'),
      timer);
    t.check('probe.env.example : répertoire de statut, URL d’exemple .invalid, identifiant, timeout, rétention, chien de garde commenté',
      envExample.includes('CC_EXTERNAL_STATUS_DIR=/var/lib/authority-cc/ops-status')
        && envExample.includes('CC_EXTERNAL_PROBE_URL=https://control.example.invalid/control/v1/health')
        && envExample.includes('CC_EXTERNAL_PROBE_ID=prod-eu-1')
        && envExample.includes('CC_EXTERNAL_PROBE_KEEP_COUNT=2880')
        && envExample.includes('# CC_EXTERNAL_HEARTBEAT_URL='),
      envExample);
    t.check('script : bash strict, umask 077, écriture atomique 600, codes de garde et aucune trace d’exécution',
      script.includes('set -uo pipefail') && script.includes('umask 077')
        && script.includes('chmod 600') && script.includes('mv -f')
        && script.includes('MANIFEST_WRITE_FAILED') && script.includes('CC_EXTERNAL_HEARTBEAT_URL')
        && !script.includes('set -x'),
      'script incomplet');
    const adrPath = 'docs/adr/CC-ADR-034-external-supervision-production.md';
    const adr = existsSync(adrPath) ? readFileSync(adrPath, 'utf8') : '';
    t.check('ADR-034 présente et alignée (sonde, API, alertes, V1–V19, mode requis)',
      adr.includes('cc-external-probe.sh') && adr.includes('/control/v1/operator/external-supervision/status')
        && adr.includes('SLO_EXTERNAL_PROBE_DOWN') && adr.includes('V1–V19')
        && adr.includes('CC_EXTERNAL_SUPERVISION_REQUIRED'),
      'ADR-034 absente ou incomplète');
    const runbookPath = 'docs/runbooks/EXTERNAL-SUPERVISION.md';
    const runbook = existsSync(runbookPath) ? readFileSync(runbookPath, 'utf8') : '';
    t.check('runbook EXTERNAL-SUPERVISION présent (sonde, timer, API, états et alertes)',
      runbook.includes('cc-external-probe.sh') && runbook.includes('cc-external-probe.timer')
        && runbook.includes('CC_EXTERNAL_PROBE_URL') && runbook.includes('/control/v1/operator/external-supervision/status')
        && runbook.includes('SLO_EXTERNAL_PROBE_DOWN') && runbook.includes('NOT_CONFIGURED')
        && runbook.includes('MISSING') && runbook.includes('STALE'),
      'runbook absent ou incomplet');
    const rootEnv = readFileSync('.env.example', 'utf8');
    t.check('.env.example racine documente les variables CC_EXTERNAL_* et le mode requis',
      rootEnv.includes('CC_EXTERNAL_SUPERVISION_REQUIRED') && rootEnv.includes('CC_EXTERNAL_PROBE_MAX_AGE')
        && rootEnv.includes('CC_EXTERNAL_STATUS_DIR') && rootEnv.includes('CC_EXTERNAL_PROBE_URL'),
      '.env.example incomplet');
    const openapi = readFileSync('docs/contracts/control-v1.openapi.yaml', 'utf8');
    t.check('OpenAPI : route externe, schémas et trois codes d’alerte SLO externes',
      openapi.includes('/operator/external-supervision/status')
        && openapi.includes('ExternalSupervisionStatus') && openapi.includes('ExternalProbe')
        && openapi.includes('SLO_EXTERNAL_PROBE_MISSING') && openapi.includes('SLO_EXTERNAL_PROBE_STALE')
        && openapi.includes('SLO_EXTERNAL_PROBE_DOWN'),
      'OpenAPI désaligné');
    const contracts = readFileSync('docs/contracts/CONTRACTS-CONTROL-V1.md', 'utf8');
    const sloDoc = readFileSync('docs/hardening/SLO-SLI.md', 'utf8');
    const plan = readFileSync('docs/PLAN-LOTS.md', 'utf8');
    const gateDoc = readFileSync('docs/GATE-6-VALIDATION.md', 'utf8');
    t.check('CONTRACTS, SLO-SLI, PLAN-LOTS et GATE-6 mentionnent L24 et la supervision externe',
      contracts.includes('/control/v1/operator/external-supervision/status')
        && sloDoc.includes('SLO_EXTERNAL_PROBE_DOWN') && sloDoc.includes('cc_slo_external_probe_up')
        && plan.includes('L24') && gateDoc.includes('external-supervision-e2e'),
      'documentation incomplète');
  });

  await t.run('sonde réelle UP contre le backend + chien de garde (URL secrète non exposée)', async () => {
    const before = listExternalFiles(statusDir).length;
    const result = await runProbe({
      CC_EXTERNAL_PROBE_URL: `${state.base}/control/v1/health?secret=${probeQuerySecret}`,
      CC_EXTERNAL_PROBE_ID: 'prod-eu-1',
      CC_EXTERNAL_PROBE_TIMEOUT_SECONDS: '5',
      CC_EXTERNAL_PROBE_EXPECTED_STATUS: '200',
      CC_EXTERNAL_PROBE_KEEP_COUNT: '2880',
      CC_EXTERNAL_HEARTBEAT_URL: heartbeatUrl,
    });
    state.upManifest = result.manifestFile ?? '';
    t.check('sortie 0 et EXTERNAL_PROBE_UP avec statut 200, latence et chien de garde OK',
      result.status === 0
        && /EXTERNAL_PROBE_UP probe=prod-eu-1 target=\S+\/control\/v1\/health status=200 latencyMs=\d+ heartbeat=OK manifest=external-probe-\S+\.json/.test(result.output),
      `exit ${result.status} ${result.output.trim().slice(0, 260)}`);
    t.check('sortie de sonde sans requête secrète ni jeton de chien de garde',
      !result.output.includes(probeQuerySecret) && !result.output.includes(heartbeatSecret)
        && !result.output.includes(heartbeatToken),
      'secret dans la sortie');
    t.check('un seul manifeste créé, nommé external-probe-<run>.json', result.created.length === 1
      && result.manifestFile === `external-probe-${result.manifest?.runId}.json`
      && listExternalFiles(statusDir).length === before + 1,
      `${result.created.join(',')}`);
    const manifest = result.manifest;
    t.check('manifeste UP : statut, HTTP 200, latence non négative, aucune erreur, cible nettoyée sans requête',
      manifest?.status === 'UP' && manifest?.httpStatus === 200 && Number.isInteger(manifest?.latencyMs)
        && manifest.latencyMs >= 0 && (manifest?.errorCode ?? null) === null
        && manifest?.probeId === 'prod-eu-1' && manifest?.target === `${state.base}/control/v1/health`
        && manifest?.heartbeatStatus === 'OK' && !Number.isNaN(Date.parse(manifest?.checkedAt))
        && !Number.isNaN(Date.parse(manifest?.finishedAt)),
      JSON.stringify(manifest));
    t.check('manifeste UP sans requête secrète ni jeton de chien de garde',
      !JSON.stringify(manifest).includes(probeQuerySecret)
        && !JSON.stringify(manifest).includes(heartbeatSecret)
        && !JSON.stringify(manifest).includes(heartbeatToken),
      'secret dans le manifeste');
    const hit = await waitFor(() => heartbeatHits.length === 1);
    t.check('chien de garde pingé une seule fois sur UP avec le chemin configuré',
      Boolean(hit) && heartbeatHits[0] === `/ping/${heartbeatSecret}?token=${heartbeatToken}`,
      JSON.stringify(heartbeatHits));
    const status = await getExternal();
    t.check('API : état UP, dernier relevé prod-eu-1 HTTP 200, compteurs 24 h et disponibilité 100 %',
      status.configured === true && status.state === 'UP' && status.loadedProbes === 1
        && status.latest?.status === 'UP' && status.latest?.probeId === 'prod-eu-1'
        && status.latest?.httpStatus === 200 && status.latest?.heartbeatStatus === 'OK'
        && status.latest?.target === `${state.base}/control/v1/health`
        && status.probes24h === 1 && status.up24h === 1 && status.down24h === 0
        && status.availabilityPercent24h === 100 && status.consecutiveFailures === 0
        && status.stale === false && status.recent?.length === 1,
      JSON.stringify(status));
    t.check('API UP sans requête secrète ni jeton de chien de garde',
      !JSON.stringify(status).includes(probeQuerySecret) && !JSON.stringify(status).includes(heartbeatSecret)
        && !JSON.stringify(status).includes(heartbeatToken),
      'secret dans l’API');
    const slo = await getSlo();
    t.check('SLO UP : aucune alerte SLO_EXTERNAL_PROBE_*',
      !['SLO_EXTERNAL_PROBE_MISSING', 'SLO_EXTERNAL_PROBE_DOWN', 'SLO_EXTERNAL_PROBE_STALE']
        .some((alertCode) => externalAlert(slo, alertCode)),
      JSON.stringify(slo.alerts));
    const metrics = await getMetrics(state.base);
    const age = Number(metricRaw(metrics.text, 'cc_slo_external_probe_age_seconds'));
    t.check('métriques UP : sonde 1, disponibilité 100, âge entre 0 et 300 s',
      Number(metricRaw(metrics.text, 'cc_slo_external_probe_up')) === 1
        && Number(metricRaw(metrics.text, 'cc_slo_external_availability_percent')) === 100
        && age >= 0 && age <= 300,
      `up=${metricRaw(metrics.text, 'cc_slo_external_probe_up')} avail=${metricRaw(metrics.text, 'cc_slo_external_availability_percent')} age=${age}`);
  });

  await t.run('sonde réelle DOWN contre port fermé : alerte CRITICAL, aucun chien de garde', async () => {
    await sleep(1100);
    const hitsBefore = heartbeatHits.length;
    const result = await runProbe({
      CC_EXTERNAL_PROBE_URL: `http://127.0.0.1:${closedPort}/control/v1/health?secret=${downQuerySecret}`,
      CC_EXTERNAL_PROBE_ID: 'prod-eu-1',
      CC_EXTERNAL_PROBE_TIMEOUT_SECONDS: '2',
      CC_EXTERNAL_HEARTBEAT_URL: heartbeatUrl,
    });
    state.downManifest = result.manifestFile ?? '';
    t.check('sortie 0 et EXTERNAL_PROBE_DOWN CONNECTION_FAILED avec chien de garde SKIPPED',
      result.status === 0
        && /EXTERNAL_PROBE_DOWN probe=prod-eu-1 target=\S+\/control\/v1\/health status=null error=CONNECTION_FAILED heartbeat=SKIPPED manifest=external-probe-\S+\.json/.test(result.output),
      `exit ${result.status} ${result.output.trim().slice(0, 260)}`);
    const manifest = result.manifest;
    t.check('manifeste DOWN : HTTP null, CONNECTION_FAILED, SKIPPED, cible sans requête secrète',
      result.created.length === 1 && manifest?.status === 'DOWN'
        && (manifest?.httpStatus ?? null) === null && manifest?.errorCode === 'CONNECTION_FAILED'
        && manifest?.heartbeatStatus === 'SKIPPED'
        && manifest?.target === `http://127.0.0.1:${closedPort}/control/v1/health`
        && Number.isInteger(manifest?.latencyMs) && !JSON.stringify(manifest).includes(downQuerySecret),
      JSON.stringify(manifest));
    await sleep(200);
    t.check('chien de garde non pingé quand la sonde est DOWN', heartbeatHits.length === hitsBefore,
      `${hitsBefore} → ${heartbeatHits.length}`);
    const status = await getExternal();
    t.check('API : état DOWN, 2 relevés (1 UP, 1 DOWN), disponibilité 50 %, 1 échec consécutif',
      status.state === 'DOWN' && status.loadedProbes === 2 && status.latest?.status === 'DOWN'
        && status.latest?.errorCode === 'CONNECTION_FAILED'
        && status.probes24h === 2 && status.up24h === 1 && status.down24h === 1
        && status.availabilityPercent24h === 50 && status.consecutiveFailures === 1 && status.stale === false
        && status.recent?.length === 2 && status.recent[0]?.status === 'DOWN'
        && status.recent[1]?.status === 'UP',
      JSON.stringify(status));
    const slo = await getSlo();
    const alert = externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN');
    t.check('SLO DOWN : alerte CRITICAL avec code d’erreur, sans MISSING/STALE',
      alert?.severity === 'CRITICAL' && alert?.message.includes('CONNECTION_FAILED')
        && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_MISSING') && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_STALE'),
      JSON.stringify(slo.alerts));
    const metrics = await getMetrics(state.base);
    const age = Number(metricRaw(metrics.text, 'cc_slo_external_probe_age_seconds'));
    t.check('métriques DOWN : sonde 0, disponibilité 50 %, âge non négatif',
      Number(metricRaw(metrics.text, 'cc_slo_external_probe_up')) === 0
        && Number(metricRaw(metrics.text, 'cc_slo_external_availability_percent')) === 50
        && Number.isFinite(age) && age >= 0,
      `up=${metricRaw(metrics.text, 'cc_slo_external_probe_up')} avail=${metricRaw(metrics.text, 'cc_slo_external_availability_percent')}`);
  });

  await t.run('trois relevés synthétiques : disponibilité 33,33 %, 2 échecs consécutifs, ordre récent', async () => {
    cleanExternal();
    const now = Date.now();
    writeProbe('syn-old', { runId: 'syn-old', probeId: 'p1', checkedAt: new Date(now - 180_000).toISOString(),
      status: 'UP', httpStatus: 200, latencyMs: 10 });
    writeProbe('syn-mid', { runId: 'syn-mid', probeId: 'p1', checkedAt: new Date(now - 120_000).toISOString(),
      status: 'DOWN', httpStatus: 503, latencyMs: 12, errorCode: 'HTTP_STATUS' });
    writeProbe('syn-new', { runId: 'syn-new', probeId: 'p1', checkedAt: new Date(now - 60_000).toISOString(),
      status: 'DOWN', errorCode: 'TIMEOUT' });
    const status = await getExternal();
    t.check('agrégats : 3 relevés, 1 UP, 2 DOWN, disponibilité 33,33 %, 2 échecs consécutifs',
      status.state === 'DOWN' && status.loadedProbes === 3 && status.latest?.runId === 'syn-new'
        && status.probes24h === 3 && status.up24h === 1 && status.down24h === 2
        && Math.abs(status.availabilityPercent24h - 33.33) < 0.01
        && status.consecutiveFailures === 2 && status.stale === false,
      JSON.stringify(status));
    t.check('ordre des relevés récents : du plus récent au plus ancien',
      status.recent?.length === 3 && status.recent[0]?.runId === 'syn-new'
        && status.recent[1]?.runId === 'syn-mid' && status.recent[2]?.runId === 'syn-old',
      JSON.stringify(status.recent));
    const slo = await getSlo();
    t.check('SLO : alerte DOWN CRITICAL portée par le dernier relevé synthétique',
      externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN')?.severity === 'CRITICAL'
        && externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN')?.message.includes('TIMEOUT'),
      JSON.stringify(slo.alerts));
  });

  await t.run('relevé périmé (> âge max 300 s) : état STALE, alerte WARN, métrique sonde 0', async () => {
    cleanExternal();
    const checkedAt = new Date(Date.now() - 600_000).toISOString();
    state.staleManifest = writeProbe('stale', { runId: 'stale-one', probeId: 'p1', checkedAt,
      status: 'UP', httpStatus: 200, latencyMs: 8, target: 'https://control.example.invalid/control/v1/health' });
    const status = await getExternal();
    t.check('API : STALE, dernier relevé UP, compteurs 24 h conservés, disponibilité 100 %, non échec',
      status.state === 'STALE' && status.stale === true && status.latest?.status === 'UP'
        && status.loadedProbes === 1 && status.probes24h === 1 && status.up24h === 1
        && status.availabilityPercent24h === 100 && status.consecutiveFailures === 0,
      JSON.stringify(status));
    const slo = await getSlo();
    const alert = externalAlert(slo, 'SLO_EXTERNAL_PROBE_STALE');
    t.check('SLO STALE : alerte WARN avec âge maximal 300 s, sans DOWN/MISSING',
      alert?.severity === 'WARN' && alert?.message.includes('300')
        && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN') && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_MISSING'),
      JSON.stringify(slo.alerts));
    const metrics = await getMetrics(state.base);
    const age = Number(metricRaw(metrics.text, 'cc_slo_external_probe_age_seconds'));
    t.check('métriques STALE : sonde 0, disponibilité 100, âge ≥ 590 s',
      Number(metricRaw(metrics.text, 'cc_slo_external_probe_up')) === 0
        && Number(metricRaw(metrics.text, 'cc_slo_external_availability_percent')) === 100
        && age >= 590 && age <= 700,
      `up=${metricRaw(metrics.text, 'cc_slo_external_probe_up')} age=${age}`);
  });

  await t.run('retrait du relevé périmé en mode requis : retour MISSING', async () => {
    rmSync(state.staleManifest, { force: true });
    const status = await getExternal();
    t.check('API : MISSING sans relevé, compteurs remis à zéro',
      status.state === 'MISSING' && status.loadedProbes === 0 && (status.latest ?? null) === null
        && status.probes24h === 0 && (status.availabilityPercent24h ?? null) === null,
      JSON.stringify(status));
    const slo = await getSlo();
    t.check('SLO : MISSING WARN de retour, plus de STALE ni DOWN',
      externalAlert(slo, 'SLO_EXTERNAL_PROBE_MISSING')?.severity === 'WARN'
        && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_STALE') && !externalAlert(slo, 'SLO_EXTERNAL_PROBE_DOWN'),
      JSON.stringify(slo.alerts));
  });

  await t.run('manifestes mal formés ou de statut inconnu ignorés, seul le relevé valide est chargé', async () => {
    cleanExternal();
    const now = Date.now();
    writeFileSync(`${statusDir}/external-probe-bad-json.json`, '{not-json');
    writeProbe('unknown', { runId: 'unknown', checkedAt: new Date(now).toISOString(), status: 'MAYBE' });
    writeProbe('bad-time', { runId: 'bad-time', checkedAt: 'not-a-date', status: 'UP' });
    writeFileSync(`${statusDir}/ignored.txt`, 'ignore');
    const beforeValid = await getExternal();
    t.check('fichiers invalides seuls : toujours MISSING, 0 relevé chargé, récent vide',
      beforeValid.state === 'MISSING' && beforeValid.loadedProbes === 0 && beforeValid.recent?.length === 0,
      JSON.stringify(beforeValid));
    writeProbe('valid', { runId: 'valid-one', probeId: 'manual-probe',
      checkedAt: new Date(now - 10_000).toISOString(), status: 'UP', httpStatus: 200, latencyMs: 12,
      target: 'https://control.example.invalid/control/v1/health', heartbeatStatus: 'DISABLED' });
    const status = await getExternal();
    t.check('un seul relevé valide chargé : état UP, dernier valid-one, mal formés ignorés',
      status.state === 'UP' && status.loadedProbes === 1 && status.latest?.runId === 'valid-one'
        && status.latest?.probeId === 'manual-probe' && status.recent?.length === 1
        && status.probes24h === 1 && status.availabilityPercent24h === 100,
      JSON.stringify(status));
    cleanExternal();
    const cleared = await getExternal();
    t.check('nettoyage des manifestes : retour MISSING', cleared.state === 'MISSING' && cleared.loadedProbes === 0,
      JSON.stringify(cleared));
  });

  await t.run('mode optionnel (requis false) sans relevé : NOT_CONFIGURED, aucune alerte externe, métriques NaN', async () => {
    server.stop();
    server = null;
    await sleep(400);
    optionalServer = await startBackend({
      env: backendEnv({
        database,
        secrets,
        port: portOptional,
        extra: { ...baseExtra, CC_EXTERNAL_SUPERVISION_REQUIRED: 'false' },
      }),
      label: 'backend supervision externe optionnelle L24',
    });
    optionalClient = await openSession(optionalServer.baseUrl, email, password, state.totpSecret);
    const status = await getExternal(optionalClient);
    t.check('API optionnelle : non configurée, état NOT_CONFIGURED, aucun relevé',
      status.configured === false && status.state === 'NOT_CONFIGURED' && status.loadedProbes === 0
        && (status.latest ?? null) === null && (status.availabilityPercent24h ?? null) === null
        && status.maxAgeSeconds === 300 && status.stale === false,
      JSON.stringify(status));
    const slo = await getSlo(optionalClient);
    t.check('SLO optionnel : aucune alerte SLO_EXTERNAL_PROBE_*',
      !['SLO_EXTERNAL_PROBE_MISSING', 'SLO_EXTERNAL_PROBE_DOWN', 'SLO_EXTERNAL_PROBE_STALE']
        .some((alertCode) => externalAlert(slo, alertCode)),
      JSON.stringify(slo.alerts));
    const metrics = await getMetrics(optionalServer.baseUrl);
    t.check('métriques optionnelles : sonde, disponibilité et âge NaN',
      metrics.status === 200
        && Number.isNaN(Number(metricRaw(metrics.text, 'cc_slo_external_probe_up')))
        && Number.isNaN(Number(metricRaw(metrics.text, 'cc_slo_external_availability_percent')))
        && Number.isNaN(Number(metricRaw(metrics.text, 'cc_slo_external_probe_age_seconds'))),
      `up=${metricRaw(metrics.text, 'cc_slo_external_probe_up')}`);
  });

  await t.run('absence de fuite des éléments sensibles de configuration', async () => {
    const outputs = commandOutputs.join('\n');
    const manifests = listExternalFiles(statusDir).map((name) => readFileSync(`${statusDir}/${name}`, 'utf8')).join('\n');
    t.check('sorties de sonde sans requête secrète, chemin ou jeton de chien de garde',
      !outputs.includes(probeQuerySecret) && !outputs.includes(heartbeatSecret)
        && !outputs.includes(heartbeatToken) && !outputs.includes(downQuerySecret),
      'fuite dans les sorties');
    t.check('manifestes JSON du répertoire sans secret ni jeton',
      !manifests.includes(probeQuerySecret) && !manifests.includes(heartbeatSecret)
        && !manifests.includes(heartbeatToken) && !manifests.includes(downQuerySecret),
      'fuite dans les manifestes');
  });
} finally {
  if (server) {
    server.stop();
  }
  if (optionalServer) {
    optionalServer.stop();
  }
  heartbeatServer.close();
  await sleep(300);
  rmSync(workRoot, { recursive: true, force: true });
}

const ok = t.summary('Preuve E2E supervision externe L24');
process.exit(ok ? 0 : 1);
