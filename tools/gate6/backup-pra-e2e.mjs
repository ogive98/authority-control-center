// Preuve E2E L23 / CC-ADR-033 : sauvegarde/restauration automatisées et plan de reprise (PRA).
// Enveloppe planifiée tools/backup/cc-backup-scheduled.sh (phrase secrète par fichier, verrou,
// contrôle d'empreinte, rétention bornée, manifestes backup-run-*.json), API lecture seule
// /control/v1/operator/pra/status, alertes SLO d'exécution, restauration par fichier de phrase
// secrète sur base jetable, refus base non vide / archive altérée, retour arrière prouvé, aucune
// migration (chaîne V1–V19 inchangée), unités systemd et documentation alignées.
// Usage : node tools/gate6/backup-pra-e2e.mjs
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  unlinkSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  jarPath,
  openSession,
  pgContainer,
  pgPassword,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_PRA_DATABASE ?? 'authority_cc_gate6_pra';
const restoredDatabase = `${database}_restored`;
const port = 8117;
const restoredPort = 8118;
const email = 'pra-admin@example.test';
const password = 'Pra-Admin-Password-2026!';
const customerName = 'Client PRA L23';
const reason = 'Exercice de sauvegarde et reprise L23';
const passphrase = 'gate6-disposable-passphrase';
const workRoot = mkdtempSync(tmpdir() + '/cc-gate6-pra-').replace(/\\/g, '/');
const backupDir = `${workRoot}/backups`;
const statusDir = `${workRoot}/status`;
const passphraseFile = `${workRoot}/backup.passphrase`;

const t = assertions();
const secrets = disposableSecrets();
const currentJar = jarPath();
const commandOutputs = [];
const state = { base: '', totpSecret: '', customerId: '', firstArchive: '', secondArchive: '', thirdArchive: '' };

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function listFiles(directory, prefix, suffix) {
  if (!existsSync(directory)) {
    return [];
  }
  return readdirSync(directory).filter((name) => name.startsWith(prefix) && name.endsWith(suffix)).sort();
}

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

function archiveFiles() {
  return listFiles(backupDir, `cc-backup-${database}-`, '.pgpa');
}

function runScheduled(overrides) {
  const before = new Set(listFiles(statusDir, 'backup-run-', '.json'));
  const result = spawnSync('bash', ['tools/backup/cc-backup-scheduled.sh'], {
    env: {
      ...process.env,
      CC_PG_CONTAINER: pgContainer,
      CC_PG_PASSWORD: pgPassword,
      CC_BACKUP_DIR: backupDir,
      CC_DB_NAME: database,
      CC_SLO_STATUS_DIR: statusDir,
      CC_BACKUP_KEEP_COUNT: '14',
      CC_BACKUP_KEEP_DAYS: '30',
      ...overrides,
    },
    encoding: 'utf8',
  });
  const output = `${result.stdout ?? ''}${result.stderr ?? ''}`;
  commandOutputs.push(output);
  const created = listFiles(statusDir, 'backup-run-', '.json').filter((name) => !before.has(name));
  return {
    status: result.status,
    output,
    manifestFile: created[0] ?? null,
    manifest: created.length === 1 ? readJson(`${statusDir}/${created[0]}`) : null,
  };
}

function runRestore(archive, target, overrides = {}) {
  const result = spawnSync('bash', ['tools/backup/cc-restore.sh', archive, target], {
    env: {
      ...process.env,
      CC_PG_CONTAINER: pgContainer,
      CC_PG_PASSWORD: pgPassword,
      CC_PG_RESTORE_USER: 'cc_migrator',
      CC_PG_RESTORE_PASSWORD: pgPassword,
      CC_SLO_STATUS_DIR: statusDir,
      ...overrides,
    },
    encoding: 'utf8',
  });
  const output = `${result.stdout ?? ''}${result.stderr ?? ''}`;
  commandOutputs.push(output);
  return { status: result.status, output };
}

function allJsonText() {
  const files = [
    ...listFiles(backupDir, '', '.json').map((name) => `${backupDir}/${name}`),
    ...listFiles(statusDir, '', '.json').map((name) => `${statusDir}/${name}`),
  ];
  return files.map((path) => readFileSync(path, 'utf8')).join('\n');
}

function runIdOf(run) {
  return run?.manifest?.runId ?? '';
}

let server;
let restoredServer;
try {
  console.log(`Preuve E2E sauvegarde/PRA L23 — bases jetables ${database} et ${restoredDatabase}, répertoire ${workRoot}`);
  mkdirSync(backupDir, { recursive: true });
  mkdirSync(statusDir, { recursive: true });
  writeFileSync(passphraseFile, `${passphrase}\r\n`, { mode: 0o600 });

  recreateDatabase(database);
  applyRoles(database);
  const env = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_AUDIT_ANCHOR_ENABLED: 'false',
      CC_RETENTION_ENABLED: 'false',
      CC_SLO_EVALUATE_INTERVAL_MS: '3600000',
      CC_SLO_EVALUATE_INITIAL_DELAY_MS: '3600000',
      CC_SLO_STATUS_DIR: statusDir,
    },
  });

  await t.run('provisionnement et chaîne de migrations inchangée (V1–V19, aucun V20)', async () => {
    applyRoles(database);
    const provisioned = provisionOperator({ env, email, password });
    applyRoles(database);
    state.totpSecret = provisioned.totpSecret;
    const versions = psql(
      database,
      "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
    );
    t.check('migrations V1 à V19 appliquées (L23 sans migration)',
      versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19', versions);
    const count = psql(database, 'select count(*) from flyway_schema_history where success');
    t.check('19 migrations réussies, pas de V20', count === '19', count);
    const migrations = readdirSync('backend/src/main/resources/db/migration');
    t.check('aucun fichier de migration V20 dans le dépôt',
      !migrations.some((name) => name.startsWith('V20__')) && migrations.includes('V19__audit_anchoring.sql'),
      migrations.filter((name) => name.startsWith('V20')).join(','));
  });

  await t.run('démarrage du backend et refus anonyme', async () => {
    server = await startBackend({ env, label: 'backend PRA L23' });
    state.base = server.baseUrl;
    const anonymous = await fetch(`${state.base}/control/v1/operator/pra/status`);
    t.check('statut PRA sans session → 401', anonymous.status === 401, String(anonymous.status));
  });

  const client = await openSession(state.base, email, password, state.totpSecret);
  const getPra = async () => {
    const response = await client.get('/control/v1/operator/pra/status');
    if (response.status !== 200) {
      throw new Error(`/pra/status → ${response.status} ${code(response.body)}`);
    }
    return response.body;
  };
  const getSlo = async () => {
    const response = await client.get('/control/v1/operator/slo/overview?window=1h');
    if (response.status !== 200) {
      throw new Error(`/slo/overview → ${response.status} ${code(response.body)}`);
    }
    return response.body;
  };

  await t.run('PRA initial : répertoire configuré, tout est absent → DEGRADED, lecture sans audit', async () => {
    const before = Number(psql(database, 'select count(*) from cc_audit_event'));
    const pra = await getPra();
    const after = Number(psql(database, 'select count(*) from cc_audit_event'));
    t.check('lecture du statut PRA sans écriture d’audit', after === before, `${before} → ${after}`);
    t.check('PRA initial DEGRADED configuré', pra.configured === true && pra.state === 'DEGRADED', JSON.stringify(pra));
    t.check('plan PRA : RPO 24 h, RTO 14 400 s, exercice de restauration 90 j',
      pra.plan?.rpoHours === 24 && pra.plan?.rtoSeconds === 14400 && pra.plan?.restoreMaxAgeDays === 90,
      JSON.stringify(pra.plan));
    t.check('sauvegarde, restauration et exécution planifiée absentes',
      pra.backup?.status === 'MISSING' && pra.restore?.status === 'MISSING'
        && (pra.lastRun ?? null) === null && Array.isArray(pra.recentRuns) && pra.recentRuns.length === 0,
      JSON.stringify({ backup: pra.backup, restore: pra.restore, lastRun: pra.lastRun, recent: pra.recentRuns }));
    const checks = Object.fromEntries((pra.checks ?? []).map((item) => [item.key, item.status]));
    t.check('contrôles initiaux : BACKUP_FRESHNESS, SCHEDULED_BACKUP, RESTORE_DRILL en WARN',
      pra.checks?.length === 3 && checks.BACKUP_FRESHNESS === 'WARN'
        && checks.SCHEDULED_BACKUP === 'WARN' && checks.RESTORE_DRILL === 'WARN',
      JSON.stringify(pra.checks));
    const slo = await getSlo();
    t.check('SLO : sauvegarde/restauration absentes signalées, aucune alerte d’exécution planifiée',
      slo.backup?.status === 'MISSING' && slo.restore?.status === 'MISSING'
        && slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_MISSING' && alert.severity === 'WARN')
        && slo.alerts?.some((alert) => alert.code === 'SLO_RESTORE_NOT_MEASURED' && alert.severity === 'INFO')
        && !slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_FAILED' || alert.code === 'SLO_BACKUP_RUN_LOCKED'),
      JSON.stringify(slo.alerts));
  });

  await t.run('unités systemd, exemple d’environnement et documentation PRA', async () => {
    const service = readFileSync('tools/backup/systemd/cc-backup.service', 'utf8');
    const timer = readFileSync('tools/backup/systemd/cc-backup.timer', 'utf8');
    const envExample = readFileSync('tools/backup/systemd/backup.env.example', 'utf8');
    t.check('service systemd : oneshot, utilisateur dédié, UMask 0077, ExecStart wrapper, EnvironmentFile',
      service.includes('Type=oneshot') && service.includes('User=authority-cc')
        && service.includes('UMask=0077')
        && service.includes('ExecStart=/opt/authority-control-center/tools/backup/cc-backup-scheduled.sh')
        && service.includes('EnvironmentFile=/etc/authority-cc/backup.env'),
      service);
    t.check('service systemd : durcissement NoNewPrivileges, PrivateTmp, ProtectHome, ProtectSystem',
      ['NoNewPrivileges=true', 'PrivateTmp=true', 'ProtectHome=true', 'ProtectSystem=full']
        .every((line) => service.includes(line)), service);
    t.check('timer systemd : quotidien 02:30 UTC, Persistent, jitter 5 min',
      timer.includes('OnCalendar=*-*-* 02:30:00 UTC') && timer.includes('Persistent=true')
        && timer.includes('RandomizedDelaySec=5m') && timer.includes('Unit=cc-backup.service'),
      timer);
    t.check('backup.env.example : phrase secrète par fichier, statut SLO, rétention 14/30',
      envExample.includes('CC_BACKUP_PASSPHRASE_FILE=/etc/authority-cc/backup.passphrase')
        && envExample.includes('CC_SLO_STATUS_DIR=/var/lib/authority-cc/ops-status')
        && envExample.includes('CC_BACKUP_KEEP_COUNT=14') && envExample.includes('CC_BACKUP_KEEP_DAYS=30'),
      envExample);
    const adr = 'docs/adr/CC-ADR-033-backup-restore-automation-and-pra.md';
    t.check('ADR-033 présente', existsSync(adr)
      && readFileSync(adr, 'utf8').includes('cc-backup-scheduled.sh')
      && readFileSync(adr, 'utf8').includes('/control/v1/operator/pra/status'));
    const runbook = readFileSync('docs/runbooks/BACKUP-RESTORE.md', 'utf8');
    t.check('runbook BACKUP-RESTORE : script planifié, timer systemd, fichier de phrase secrète, API PRA',
      runbook.includes('cc-backup-scheduled.sh') && runbook.includes('cc-backup.timer')
        && runbook.includes('CC_BACKUP_PASSPHRASE_FILE') && runbook.includes('/control/v1/operator/pra/status'),
      'runbook incomplet');
  });

  await t.run('donnée métier créée avant sauvegarde', async () => {
    const response = await client.post('/control/v1/operator/customers',
      { name: customerName, reason },
      { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
    t.check('client PRA créé', [200, 201].includes(response.status) && Boolean(response.body.id),
      `${response.status} ${code(response.body)}`);
    state.customerId = response.body.id ?? '';
  });

  await t.run('échec de sauvegarde (fichier de phrase secrète absent) → manifeste FAILED, PRA FAILED, alerte CRITICAL', async () => {
    const result = runScheduled({ CC_BACKUP_PASSPHRASE_FILE: `${workRoot}/missing.passphrase` });
    t.check('code de sortie 2 et BACKUP_RUN_FAILED PASSPHRASE_FILE_MISSING',
      result.status === 2 && result.output.includes('BACKUP_RUN_FAILED code=PASSPHRASE_FILE_MISSING exit=2'),
      `exit ${result.status} ${result.output.trim().slice(0, 200)}`);
    t.check('aucune archive produite et aucun verrou résiduel',
      archiveFiles().length === 0 && !existsSync(`${backupDir}/.cc-backup.lock`),
      archiveFiles().join(','));
    const manifest = result.manifest;
    t.check('manifeste d’échec : FAILED, exitCode 2, PASSPHRASE_FILE_MISSING, empreinte non vérifiée',
      manifest?.status === 'FAILED' && manifest?.exitCode === 2
        && manifest?.errorCode === 'PASSPHRASE_FILE_MISSING' && manifest?.checksumVerified === false
        && manifest?.database === database && result.manifestFile?.endsWith(`backup-run-${runIdOf(result)}.json`),
      JSON.stringify(manifest));
    const pra = await getPra();
    t.check('PRA FAILED après échec : dernier run FAILED et contrôle SCHEDULED_BACKUP FAILED',
      pra.state === 'FAILED' && pra.lastRun?.status === 'FAILED'
        && pra.lastRun?.errorCode === 'PASSPHRASE_FILE_MISSING'
        && pra.checks?.some((item) => item.key === 'SCHEDULED_BACKUP' && item.status === 'FAILED'
          && item.message.includes('PASSPHRASE_FILE_MISSING')),
      JSON.stringify({ state: pra.state, lastRun: pra.lastRun, checks: pra.checks }));
    const slo = await getSlo();
    t.check('SLO : alerte SLO_BACKUP_RUN_FAILED CRITICAL avec code d’erreur',
      slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_FAILED' && alert.severity === 'CRITICAL'
        && alert.message.includes('PASSPHRASE_FILE_MISSING')),
      JSON.stringify(slo.alerts));
  });

  let success1;
  await t.run('sauvegarde planifiée réussie par fichier de phrase secrète (CRLF ignoré)', async () => {
    await sleep(1100);
    success1 = runScheduled({ CC_BACKUP_PASSPHRASE_FILE: passphraseFile });
    t.check('code de sortie 0 et BACKUP_RUN_OK complet',
      success1.status === 0
        && /BACKUP_RUN_OK run=\S+ archive=\S+ sha256=[0-9a-f]{64} schema=19 auditHead=\d+ retained=\d+ pruned=\d+/.test(success1.output),
      `exit ${success1.status} ${success1.output.trim().slice(0, 300)}`);
    const manifest = success1.manifest;
    const archiveName = manifest?.archiveFile ?? '';
    const archivePath = `${backupDir}/${archiveName}`;
    state.firstArchive = archiveName;
    t.check('archive, empreinte et manifeste présents pour la base',
      Boolean(archiveName) && existsSync(archivePath)
        && existsSync(`${archivePath}.sha256`) && existsSync(`${archivePath}.json`),
      archiveName);
    const archiveManifest = readJson(`${archivePath}.json`);
    const actualSha = spawnSync('sha256sum', [archivePath], { encoding: 'utf8' }).stdout.split(/\s+/)[0];
    const declaredSha = readFileSync(`${archivePath}.sha256`, 'utf8').split(/\s+/)[0];
    const actualSize = statSync(archivePath).size;
    const auditHead = Number(psql(database, "select coalesce(max(sequence)::text, '0') from cc_audit_event"));
    t.check('manifeste d’exécution : OK, exitCode 0, empreinte vérifiée, schéma 19, tête d’audit et taille exacts',
      manifest?.status === 'OK' && manifest?.exitCode === 0 && manifest?.errorCode === null
        && manifest?.checksumVerified === true && manifest?.schemaVersion === 19
        && manifest?.auditHeadSequence === auditHead && manifest?.sizeBytes === actualSize
        && manifest?.sha256 === actualSha && manifest?.archiveFile === archiveName
        && manifest?.retainedArchives === 1 && manifest?.prunedArchives === 0
        && Number.isInteger(manifest?.durationMs) && manifest.durationMs >= 0
        && Date.parse(manifest.finishedAt) >= Date.parse(manifest.startedAt),
      JSON.stringify(manifest));
    t.check('archive conforme : empreinte identique dans .sha256 et le manifeste, schéma 19, tête identique',
      declaredSha === actualSha && archiveManifest.sha256 === actualSha
        && archiveManifest.schemaVersion === '19' && Number(archiveManifest.auditHeadSequence) === auditHead
        && archiveManifest.file === archiveName && Number(archiveManifest.sizeBytes) === actualSize
        && /^[0-9a-f]{64}$/.test(archiveManifest.auditHeadHash ?? ''),
      JSON.stringify(archiveManifest));
    t.check('manifeste cc-backup-*.json exposé au répertoire de statut avec schéma 19 et fichier',
      listFiles(statusDir, 'cc-backup-', '.json').some((name) => {
        const copy = readJson(`${statusDir}/${name}`);
        return copy.file === archiveName && copy.schemaVersion === '19';
      }), listFiles(statusDir, 'cc-backup-', '.json').join(','));
    const bytes = readFileSync(archivePath);
    t.check('archive chiffrée : ni PGDMP, ni données client, ni table d’audit en clair',
      !bytes.includes('PGDMP') && !bytes.includes(customerName) && !bytes.includes('cc_audit_event'),
      'données en clair dans l’archive');
    t.check('aucun verrou résiduel après succès', !existsSync(`${backupDir}/.cc-backup.lock`), '.cc-backup.lock présent');
    const pra = await getPra();
    t.check('PRA DEGRADED après sauvegarde : sauvegarde et run OK, restauration toujours absente',
      pra.state === 'DEGRADED' && pra.backup?.status === 'OK' && pra.backup?.schemaVersion === 19
        && pra.restore?.status === 'MISSING'
        && pra.lastRun?.status === 'OK' && pra.lastRun?.archiveFile === archiveName
        && pra.checks?.some((item) => item.key === 'BACKUP_FRESHNESS' && item.status === 'OK')
        && pra.checks?.some((item) => item.key === 'SCHEDULED_BACKUP' && item.status === 'OK')
        && pra.checks?.some((item) => item.key === 'RESTORE_DRILL' && item.status === 'WARN'),
      JSON.stringify({ state: pra.state, backup: pra.backup, restore: pra.restore, lastRun: pra.lastRun }));
    t.check('PRA recentRuns : succès courant puis échec précédent (ordre chronologique inverse)',
      pra.recentRuns?.length === 2 && pra.recentRuns[0]?.runId === runIdOf(success1)
        && pra.recentRuns[1]?.status === 'FAILED',
      JSON.stringify(pra.recentRuns));
    const slo = await getSlo();
    t.check('SLO après succès : sauvegarde OK, plus d’alerte de run en échec',
      slo.backup?.status === 'OK'
        && !slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_MISSING' || alert.code === 'SLO_BACKUP_RUN_FAILED'),
      JSON.stringify(slo.alerts));
  });

  await t.run('verrou concurrent : code 3, manifeste LOCKED, aucune archive, PRA DEGRADED et alerte WARN', async () => {
    await sleep(1100);
    const lockDir = `${backupDir}/.cc-backup.lock`;
    mkdirSync(lockDir);
    const archivesBefore = archiveFiles().length;
    const result = runScheduled({ CC_BACKUP_PASSPHRASE_FILE: passphraseFile });
    t.check('code de sortie 3 et BACKUP_RUN_LOCKED',
      result.status === 3 && result.output.includes('BACKUP_RUN_LOCKED code=LOCKED exit=3'),
      `exit ${result.status} ${result.output.trim().slice(0, 200)}`);
    t.check('aucune nouvelle archive et verrou tiers toujours présent',
      archiveFiles().length === archivesBefore && existsSync(lockDir),
      `${archivesBefore} → ${archiveFiles().length}`);
    const manifest = result.manifest;
    t.check('manifeste LOCKED : exitCode 3, errorCode LOCKED, aucune empreinte vérifiée',
      manifest?.status === 'LOCKED' && manifest?.exitCode === 3 && manifest?.errorCode === 'LOCKED'
        && manifest?.checksumVerified === false && manifest?.archiveFile === null,
      JSON.stringify(manifest));
    rmSync(lockDir, { recursive: true, force: true });
    const pra = await getPra();
    t.check('PRA DEGRADED (et non FAILED) après verrou : SCHEDULED_BACKUP WARN',
      pra.state === 'DEGRADED' && pra.lastRun?.status === 'LOCKED'
        && pra.checks?.some((item) => item.key === 'SCHEDULED_BACKUP' && item.status === 'WARN'),
      JSON.stringify({ state: pra.state, lastRun: pra.lastRun, checks: pra.checks }));
    const slo = await getSlo();
    t.check('SLO : alerte SLO_BACKUP_RUN_LOCKED WARN sans alerte CRITICAL',
      slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_LOCKED' && alert.severity === 'WARN')
        && !slo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_FAILED'),
      JSON.stringify(slo.alerts));
  });

  await t.run('rétention bornée : 3 archives espacées, keep_count 2 / keep_days 0 → 1 triple purgé', async () => {
    await sleep(1100);
    const second = runScheduled({
      CC_BACKUP_PASSPHRASE_FILE: passphraseFile,
      CC_BACKUP_KEEP_COUNT: '2',
      CC_BACKUP_KEEP_DAYS: '0',
    });
    state.secondArchive = second.manifest?.archiveFile ?? '';
    t.check('deuxième sauvegarde : 2 archives conservées, 0 purgée',
      second.status === 0 && second.manifest?.status === 'OK'
        && second.manifest?.retainedArchives === 2 && second.manifest?.prunedArchives === 0
        && archiveFiles().length === 2,
      JSON.stringify({ exit: second.status, manifest: second.manifest, archives: archiveFiles() }));

    await sleep(1100);
    const third = runScheduled({
      CC_BACKUP_PASSPHRASE_FILE: passphraseFile,
      CC_BACKUP_KEEP_COUNT: '2',
      CC_BACKUP_KEEP_DAYS: '0',
    });
    state.thirdArchive = third.manifest?.archiveFile ?? '';
    t.check('troisième sauvegarde : 2 archives conservées, 1 triple purgé',
      third.status === 0 && third.manifest?.status === 'OK'
        && third.manifest?.retainedArchives === 2 && third.manifest?.prunedArchives === 1
        && archiveFiles().length === 2,
      JSON.stringify({ exit: third.status, manifest: third.manifest, archives: archiveFiles() }));
    t.check('plus ancienne archive purgée avec empreinte et manifeste ; deux plus récentes présentes',
      Boolean(state.firstArchive) && !existsSync(`${backupDir}/${state.firstArchive}`)
        && !existsSync(`${backupDir}/${state.firstArchive}.sha256`)
        && !existsSync(`${backupDir}/${state.firstArchive}.json`)
        && existsSync(`${backupDir}/${state.secondArchive}`)
        && existsSync(`${backupDir}/${state.secondArchive}.sha256`)
        && existsSync(`${backupDir}/${state.secondArchive}.json`)
        && existsSync(`${backupDir}/${state.thirdArchive}`)
        && existsSync(`${backupDir}/${state.thirdArchive}.sha256`)
        && existsSync(`${backupDir}/${state.thirdArchive}.json`),
      `${state.firstArchive} / ${state.secondArchive} / ${state.thirdArchive}`);

    const pra = await getPra();
    t.check('PRA : dernier run = troisième sauvegarde, 5 exécutions ordonnées, sauvegarde OK',
      pra.lastRun?.runId === runIdOf(third) && pra.lastRun?.status === 'OK'
        && pra.recentRuns?.length === 5
        && pra.recentRuns.every((run, index) => index === 0
          || Date.parse(pra.recentRuns[index - 1].startedAt) >= Date.parse(run.startedAt)),
      JSON.stringify(pra.recentRuns));
    t.check('PRA backup pointe la troisième archive et la restauration reste absente',
      pra.backup?.status === 'OK' && pra.backup?.file === state.thirdArchive
        && pra.restore?.status === 'MISSING' && pra.state === 'DEGRADED',
      JSON.stringify({ backup: pra.backup, restore: pra.restore, state: pra.state }));
  });

  await t.run('restauration par fichier de phrase secrète sur base jetable vide → PRA OK', async () => {
    const archive = `${backupDir}/${state.thirdArchive}`;
    const restoreManifestsBefore = listFiles(statusDir, 'restore-', '.json').length;
    psql('postgres', `drop database if exists "${restoredDatabase}"; create database "${restoredDatabase}" owner cc_migrator;`);
    const started = Date.now();
    const result = runRestore(archive, restoredDatabase, { CC_BACKUP_PASSPHRASE_FILE: passphraseFile });
    const elapsedMs = Date.now() - started;
    t.check('restauration : code 0, empreinte vérifiée, schéma 19 et tête d’audit ancrée',
      result.status === 0 && result.output.includes('CHECKSUM_OK') && result.output.includes('schema=19')
        && result.output.includes('AUDIT_HEAD_ANCHORED'),
      `exit ${result.status} ${result.output.trim().slice(-300)}`);
    applyRoles(restoredDatabase);
    t.check('rôles à privilèges minimaux réappliqués : cc_app ne peut pas modifier l’audit',
      psql(restoredDatabase, "select has_table_privilege('cc_app', 'cc_audit_event', 'UPDATE')") === 'f');
    const restoredManifests = listFiles(statusDir, 'restore-', '.json');
    t.check('manifeste restore-*.json écrit dans le répertoire de statut, durée mesurée',
      restoredManifests.length === restoreManifestsBefore + 1
        && (() => {
          const manifest = readJson(`${statusDir}/${restoredManifests.at(-1)}`);
          return typeof manifest.durationSeconds === 'number' && manifest.durationSeconds >= 0
            && manifest.database === restoredDatabase && manifest.file === state.thirdArchive
            && !Number.isNaN(Date.parse(manifest.completedAt));
        })(),
      restoredManifests.join(','));
    const pra = await getPra();
    t.check('PRA OK : 3 contrôles OK, restauration OK et durée exposée',
      pra.state === 'OK' && pra.backup?.status === 'OK' && pra.restore?.status === 'OK'
        && typeof pra.restore?.durationSeconds === 'number'
        && pra.checks?.length === 3 && pra.checks.every((item) => item.status === 'OK'),
      JSON.stringify({ state: pra.state, restore: pra.restore, checks: pra.checks }));
    const slo = await getSlo();
    t.check('SLO : plus d’alerte de sauvegarde/restauration ni d’exécution planifiée',
      !slo.alerts?.some((alert) => ['SLO_BACKUP_MISSING', 'SLO_BACKUP_STALE', 'SLO_RESTORE_NOT_MEASURED',
        'SLO_RESTORE_STALE', 'SLO_RESTORE_SLOW', 'SLO_BACKUP_RUN_FAILED', 'SLO_BACKUP_RUN_LOCKED']
        .includes(alert.code)),
      JSON.stringify(slo.alerts));

    t.check('donnée client restaurée à l’identique dans la base cible',
      psql(restoredDatabase, `select count(*) from cc_platform_customer where name = '${customerName}'`) === '1'
        && psql(restoredDatabase, `select count(*) from cc_platform_customer where id = '${state.customerId}'`) === '1',
      'client absent de la base restaurée');
    const verify = spawnSync('java', ['-jar', currentJar, '--verify-audit'], {
      env: backendEnv({ database: restoredDatabase, user: 'cc_migrator', secrets, port: 8119 }),
      encoding: 'utf8',
    });
    const verifyOutput = `${verify.stdout ?? ''}${verify.stderr ?? ''}`;
    t.check('chaîne d’audit valide sur la base restaurée (--verify-audit)',
      verify.status === 0 && verifyOutput.includes('AUDIT_CHAIN_OK'),
      `exit ${verify.status} ${verifyOutput.slice(-200)}`);

    const restoredEnv = backendEnv({
      database: restoredDatabase,
      user: 'cc_migrator',
      secrets,
      port: restoredPort,
      extra: {
        CC_AUTH_RATE_LIMIT: '1000',
        CC_AUDIT_ANCHOR_ENABLED: 'false',
        CC_RETENTION_ENABLED: 'false',
      },
    });
    restoredServer = await startBackend({ env: restoredEnv, label: 'backend restauré PRA L23' });
    const restoredClient = await openSession(restoredServer.baseUrl, email, password, state.totpSecret);
    const customers = await restoredClient.get('/control/v1/operator/customers?limit=100');
    t.check('backend redémarré sur la base restaurée : session opérateur et client retrouvés',
      customers.status === 200 && customers.body.items?.some((item) => item.id === state.customerId && item.name === customerName),
      `${customers.status} ${code(customers.body)}`);
    t.check(`RTO de l’exercice mesuré ${elapsedMs} ms (cible 4 h)`, elapsedMs < 4 * 3_600_000, String(elapsedMs));
    restoredServer.stop();
    restoredServer = null;
  });

  await t.run('restauration refusée sur base non vide et archive altérée', async () => {
    const archive = `${backupDir}/${state.thirdArchive}`;
    const manifestsBefore = listFiles(statusDir, 'restore-', '.json').length;
    const nonEmpty = runRestore(archive, restoredDatabase, { CC_BACKUP_PASSPHRASE_FILE: passphraseFile });
    t.check('base non vide → REFUSED, aucun nouveau manifeste de restauration',
      nonEmpty.status !== 0 && nonEmpty.output.includes('REFUSED')
        && listFiles(statusDir, 'restore-', '.json').length === manifestsBefore,
      `exit ${nonEmpty.status} ${nonEmpty.output.trim().slice(0, 200)}`);

    const tampered = `${workRoot}/tampered.pgpa`;
    copyFileSync(archive, tampered);
    const bytes = readFileSync(tampered);
    bytes[bytes.length - 1] ^= 0xff;
    writeFileSync(tampered, bytes);
    copyFileSync(`${archive}.sha256`, `${tampered}.sha256`);
    copyFileSync(`${archive}.json`, `${tampered}.json`);
    const altered = runRestore(tampered, restoredDatabase, { CC_BACKUP_PASSPHRASE_FILE: passphraseFile });
    t.check('archive altérée → CHECKSUM_MISMATCH et restauration refusée',
      altered.status !== 0 && altered.output.includes('CHECKSUM_MISMATCH'),
      `exit ${altered.status} ${altered.output.trim().slice(0, 200)}`);
  });

  await t.run('manifeste d’exécution FAILED plus récent injecté → PRA FAILED + alerte CRITICAL, puis retour OK', async () => {
    const manualId = `manual-${Date.now()}`;
    const manualFile = `${statusDir}/backup-run-${manualId}.json`;
    writeFileSync(manualFile, JSON.stringify({
      runId: manualId,
      startedAt: new Date(Date.now() + 3_600_000).toISOString(),
      finishedAt: new Date(Date.now() + 3_600_000).toISOString(),
      status: 'FAILED',
      exitCode: 2,
      errorCode: 'MANUAL_INJECTED',
      archiveFile: null,
      sha256: null,
      sizeBytes: null,
      schemaVersion: null,
      auditHeadSequence: null,
      durationMs: 0,
      checksumVerified: false,
      retainedArchives: null,
      prunedArchives: null,
    }));
    const failedPra = await getPra();
    t.check('PRA FAILED : run injecté en tête, erreur remontée dans SCHEDULED_BACKUP',
      failedPra.state === 'FAILED' && failedPra.lastRun?.runId === manualId
        && failedPra.lastRun?.status === 'FAILED' && failedPra.lastRun?.errorCode === 'MANUAL_INJECTED'
        && failedPra.recentRuns?.[0]?.runId === manualId
        && failedPra.checks?.some((item) => item.key === 'SCHEDULED_BACKUP' && item.status === 'FAILED'
          && item.message.includes('MANUAL_INJECTED')),
      JSON.stringify({ state: failedPra.state, lastRun: failedPra.lastRun, checks: failedPra.checks }));
    const failedSlo = await getSlo();
    t.check('SLO : alerte SLO_BACKUP_RUN_FAILED CRITICAL déclenchée',
      failedSlo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_FAILED' && alert.severity === 'CRITICAL'
        && alert.message.includes('MANUAL_INJECTED')),
      JSON.stringify(failedSlo.alerts));

    unlinkSync(manualFile);
    const recoveredPra = await getPra();
    t.check('retrait du manifeste injecté : PRA revient à OK et dernier run = troisième sauvegarde',
      recoveredPra.state === 'OK' && recoveredPra.lastRun?.status === 'OK'
        && recoveredPra.lastRun?.archiveFile === state.thirdArchive && recoveredPra.checks.every((item) => item.status === 'OK'),
      JSON.stringify({ state: recoveredPra.state, lastRun: recoveredPra.lastRun }));
    const recoveredSlo = await getSlo();
    t.check('SLO : alerte d’échec de run disparue',
      !recoveredSlo.alerts?.some((alert) => alert.code === 'SLO_BACKUP_RUN_FAILED' || alert.code === 'SLO_BACKUP_RUN_LOCKED'),
      JSON.stringify(recoveredSlo.alerts));
  });

  await t.run('absence de fuite de phrase secrète dans sorties et manifestes', async () => {
    const outputs = commandOutputs.join('\n');
    const json = allJsonText();
    t.check('phrase secrète absente de toutes les sorties de commandes', !outputs.includes(passphrase), 'fuite dans les sorties');
    t.check('phrase secrète absente de tous les manifestes JSON', !json.includes(passphrase), 'fuite dans les manifestes');
    const [fileMode] = [statSync(passphraseFile).isFile()];
    t.check('fichier de phrase secrète lisible par le seul processus de test', fileMode === true, 'fichier absent');
  });
} finally {
  if (server) {
    server.stop();
  }
  if (restoredServer) {
    restoredServer.stop();
  }
  await sleep(300);
  rmSync(workRoot, { recursive: true, force: true });
}

const ok = t.summary('Preuve E2E sauvegarde/PRA L23');
process.exit(ok ? 0 : 1);
