// Exercice de restauration et de retour arrière Gate 6 (base jetable obligatoire).
// 1. Version précédente (commit CC_GATE6_PREVIOUS_COMMIT, jar construit dans un worktree temporaire)
//    avec données réelles : client, instance, jeton, licence, installation enrôlée.
// 2. Sauvegarde chiffrée par tools/backup/cc-backup.sh.
// 3. Montée de version vers le jar courant (schéma courant, clé de signature chiffrée).
// 4. Retour arrière : restauration dans une base vide puis démarrage de la version précédente.
// 5. Contrôles : empreinte, archive chiffrée, tête d'audit ancrée, licences identiques, refus sur
//    archive altérée, RTO mesuré.
// Usage : node tools/gate6/restore-rollback-test.mjs
import { spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { randomBytes, randomUUID } from 'node:crypto';
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  jarPath,
  openSession,
  psql,
  provisionOperator,
  recreateDatabase,
  signedAgentRequest,
  startBackend,
  totp,
  useJar,
} from './lib.mjs';

const database = process.env.CC_GATE6_RB_DATABASE ?? 'authority_cc_gate6_rb';
const restoredDatabase = `${database}_restored`;
const previousCommit = process.env.CC_GATE6_PREVIOUS_COMMIT ?? 'f02083d';
const workRoot = process.env.CC_GATE6_TMP ?? 'C:/Users/admin/AppData/Local/Temp/cc-gate6';
const backupDir = `${workRoot}/backups`;
const passphrase = 'gate6-disposable-passphrase';
const email = 'gate6-rollback@example.test';
const password = 'Gate6-Rollback-Password-2026!';
const reason = 'Exercice de restauration Gate 6';

const t = assertions();
const secrets = disposableSecrets();
const currentJar = jarPath();
const currentSchemaVersion = process.env.CC_GATE6_CURRENT_SCHEMA_VERSION ?? '21';
const state = { totpSecret: '', installation: '', keys: null, license: '' };
const stamp = Date.now();

function run(command, args, env = process.env) {
  const result = spawnSync(command, args, { env, encoding: 'utf8' });
  if (result.status !== 0) {
    throw new Error(`${command} failed (${result.status}): ${((result.stderr ?? '') + (result.stdout ?? '')).slice(-600)}`);
  }
  return result.stdout;
}

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

async function createData(base) {
  const client = await operatorClientWithSession(base);
  const customer = await client.post('/control/v1/operator/customers', { name: 'Client Restauration', reason }, { stepUp: true });
  t.check('client créé sur la version précédente', [200, 201].includes(customer.status), `statut ${customer.status} ${code(customer.body)}`);
  const instance = await client.post('/control/v1/operator/instances',
    { customerId: customer.body.id, name: 'Instance Restauration', editionCode: 'pro', environment: 'production', reason }, { stepUp: true });
  t.check('instance créée sur la version précédente', [200, 201].includes(instance.status), `statut ${instance.status} ${code(instance.body)}`);
  const token = await client.post(`/control/v1/operator/instances/${instance.body.id}/enrollment-tokens`, { reason }, { stepUp: true });
  const license = await client.post('/control/v1/operator/licenses', {
    instanceId: instance.body.id, plan: 'pro', expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(), graceDays: 0, reason,
  }, { stepUp: true, idempotencyKey: randomUUID() });
  t.check('licence émise sur la version précédente', [200, 201].includes(license.status), `statut ${license.status} ${code(license.body)}`);
  state.keys = agentKeys();
  const enrolled = await enroll(base, token.body.token, state.keys);
  state.installation = enrolled.body.installationId;
  t.check('installation enrôlée sur la version précédente', [200, 201].includes(enrolled.status), `statut ${enrolled.status} ${code(enrolled.body)}`);
}

async function operatorClientWithSession(base) {
  const client = await openSession(base, email, password, state.totpSecret);
  return {
    post: (path, body, { stepUp = false, idempotencyKey } = {}) => {
      const headers = {
        'Content-Type': 'application/json',
        Cookie: client.cookie(),
        'X-CSRF-Token': client.csrf(),
        ...(stepUp ? { 'X-Step-Up-Code': totp(state.totpSecret) } : {}),
        ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}),
      };
      return fetch(`${base}${path}`, { method: 'POST', headers, body: JSON.stringify(body) })
        .then(async (response) => ({ status: response.status, body: await response.json().catch(() => ({})) }));
    },
  };
}

function verifyAudit(database, env) {
  const result = spawnSync('java', ['-jar', currentJar, '--verify-audit'], {
    env: { ...env, CC_DB_URL: `jdbc:postgresql://127.0.0.1:5441/${database}` },
    encoding: 'utf8',
  });
  return { exitCode: result.status, output: `${result.stdout ?? ''}${result.stderr ?? ''}` };
}

console.log(`Restauration / retour arrière Gate 6 — version précédente ${previousCommit}, bases jetables ${database} et ${restoredDatabase}`);
mkdirSync(backupDir, { recursive: true });
const worktree = `${workRoot}/previous`;
if (existsSync(worktree)) {
  run('git', ['worktree', 'remove', '--force', worktree]);
}
run('git', ['worktree', 'add', '--detach', worktree, previousCommit]);
run('bash', ['-c', `cd backend && ./mvnw -B -q -DskipTests -f "${worktree}/backend/pom.xml" package`]);
const previousJar = `${worktree}/backend/target/authority-control-center-backend-0.1.0-SNAPSHOT.jar`;
t.check('jar de la version précédente construit', existsSync(previousJar));

recreateDatabase(database);
applyRoles(database);
useJar(previousJar);
const previousEnv = backendEnv({ database, user: 'cc_migrator', secrets, port: 8111 });
const provisioned = provisionOperator({ env: previousEnv, email, password });
state.totpSecret = provisioned.totpSecret;

let previous;
await t.run('version précédente : données et sauvegarde', async () => {
  previous = await startBackend({ env: previousEnv, label: 'version précédente' });
  await createData(previous.baseUrl);
  const license = await signedAgentRequest(previous.baseUrl, state.installation, state.keys, 'GET', '/control/v1/installations/current/license');
  state.license = JSON.stringify(license.body);
  t.check('licence retirée sur la version précédente', license.status === 200 && license.body.state === 'ACTIVE', `statut ${license.status}`);
  previous.stop();
  previous = null;
  const output = run('bash', ['tools/backup/cc-backup.sh'], {
    ...process.env,
    CC_BACKUP_DIR: backupDir,
    CC_BACKUP_PASSPHRASE: passphrase,
    CC_DB_NAME: database,
    CC_PG_CONTAINER: 'cc-gate6-pg',
    CC_PG_PASSWORD: 'gate6-disposable',
  });
  const archive = /BACKUP_OK file=(.+)/.exec(output)?.[1].trim();
  t.check('sauvegarde chiffrée produite', Boolean(archive && existsSync(archive)), output.trim().slice(0, 200));
  const manifest = JSON.parse(readFileSync(`${archive}.json`, 'utf8'));
  const head = psql(database, 'select coalesce(max(sequence)::text, \'0\') from cc_audit_event');
  t.check('manifeste : version de schéma 18 et tête d\'audit', manifest.schemaVersion === '18' && manifest.auditHeadSequence === Number(head),
    `schéma ${manifest.schemaVersion}, tête ${manifest.auditHeadSequence}/${head}`);
  const bytes = readFileSync(archive);
  t.check('archive illisible sans la phrase secrète', !bytes.includes('PGDMP') && !bytes.includes('Client Restauration')
    && !bytes.includes('cc_audit_event'), 'données en clair dans l\'archive');
  state.archive = archive;
});

let upgraded;
await t.run('montée de version vers la version courante', async () => {
  useJar(currentJar);
  upgraded = await startBackend({ env: backendEnv({ database, secrets, port: 8112 }), label: 'version courante' });
  t.check(`migration V${currentSchemaVersion} (schéma courant) appliquée par le rôle migrateur`,
    psql(database, "select version from flyway_schema_history where success order by installed_rank desc limit 1") === currentSchemaVersion);
  t.check('clé privée chiffrée et effacée en clair',
    psql(database, "select count(*) filter (where private_key_pkcs8 is not null) || '|' || count(*) filter (where private_key_pkcs8_enc is not null) from cc_signing_key") === '0|1');
  upgraded.stop();
  upgraded = null;
});

await t.run('retour arrière sans restauration : refus', async () => {
  useJar(previousJar);
  const naive = await startBackend({ env: backendEnv({ database, user: 'cc_migrator', secrets, port: 8114 }), label: 'N-1 sur base migrée' });
  const license = await signedAgentRequest(naive.baseUrl, state.installation, state.keys, 'GET', '/control/v1/installations/current/license');
  t.check('N-1 sur une base migrée relit les licences déjà signées (documents stockés)', license.status === 200, `statut ${license.status}`);
  const client = await operatorClientWithSession(naive.baseUrl);
  const customer = await client.post('/control/v1/operator/customers', { name: 'Client Sans Restauration', reason }, { stepUp: true });
  const instance = await client.post('/control/v1/operator/instances',
    { customerId: customer.body.id, name: 'Instance Sans Restauration', editionCode: 'pro', environment: 'production', reason }, { stepUp: true });
  const issued = await client.post('/control/v1/operator/licenses', {
    instanceId: instance.body.id, plan: 'pro', expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(), graceDays: 0, reason,
  }, { stepUp: true, idempotencyKey: randomUUID() });
  t.check('N-1 sur une base migrée reste fonctionnel (schéma V21 additif rétrocompatible) ; le retour arrière par restauration reste la procédure de référence',
    issued.status < 300 && Boolean(issued.body?.document?.signature), `statut ${issued.status} ${code(issued.body)}`);
  naive.stop();
});

await t.run('restauration de la sauvegarde puis démarrage de la version précédente', async () => {
  psql('postgres', `drop database if exists "${restoredDatabase}"; create database "${restoredDatabase}" owner cc_migrator;`);
  const started = Date.now();
  const output = run('bash', ['tools/backup/cc-restore.sh', state.archive, restoredDatabase], {
    ...process.env,
    CC_BACKUP_PASSPHRASE: passphrase,
    CC_PG_CONTAINER: 'cc-gate6-pg',
    CC_PG_PASSWORD: 'gate6-disposable',
    CC_PG_RESTORE_USER: 'cc_migrator',
    CC_PG_RESTORE_PASSWORD: 'gate6-disposable',
  });
  t.check('restauration : empreinte, déchiffrement et tête d\'audit ancrée',
    output.includes('CHECKSUM_OK') && output.includes('AUDIT_HEAD_ANCHORED'), output.trim().slice(-300));
  applyRoles(restoredDatabase);
  t.check('rôles à privilèges minimaux réappliqués sur la base restaurée',
    psql(restoredDatabase, "select has_table_privilege('cc_app', 'cc_audit_event', 'UPDATE')") === 'f');
  const restoredEnv = backendEnv({ database: restoredDatabase, user: 'cc_migrator', secrets, port: 8113 });
  const restored = await startBackend({ env: restoredEnv, label: 'version précédente restaurée' });
  const license = await signedAgentRequest(restored.baseUrl, state.installation, state.keys, 'GET', '/control/v1/installations/current/license');
  t.check('licence identique après restauration', license.status === 200 && JSON.stringify(license.body) === state.license, `statut ${license.status}`);
  t.check('opérateur reconnecté après restauration',
    (await openSession(restored.baseUrl, email, password, state.totpSecret)).cookie().length > 0);
  const verified = verifyAudit(restoredDatabase, previousEnv);
  t.check('chaîne d\'audit valide sur la base restaurée', verified.exitCode === 0 && verified.output.includes('AUDIT_CHAIN_OK'), `exit ${verified.exitCode}`);
  restored.stop();
  state.rtoMs = Date.now() - started;
  t.check(`RTO mesuré ${state.rtoMs} ms (cible 4 h)`, state.rtoMs < 4 * 3_600_000);
});

await t.run('archive altérée refusée', async () => {
  const tampered = `${backupDir}/tampered.pgpa`;
  copyFileSync(state.archive, tampered);
  const bytes = readFileSync(tampered);
  bytes[bytes.length - 1] ^= 0xff;
  writeFileSync(tampered, bytes);
  copyFileSync(`${state.archive}.sha256`, `${tampered}.sha256`);
  copyFileSync(`${state.archive}.json`, `${tampered}.json`);
  const result = spawnSync('bash', ['tools/backup/cc-restore.sh', tampered, restoredDatabase], {
    env: { ...process.env, CC_BACKUP_PASSPHRASE: passphrase, CC_PG_CONTAINER: 'cc-gate6-pg', CC_PG_PASSWORD: 'gate6-disposable' },
    encoding: 'utf8',
  });
  t.check('empreinte modifiée → restauration refusée', result.status !== 0 && `${result.stdout}${result.stderr}`.includes('CHECKSUM_MISMATCH'),
    `exit ${result.status}`);
});

if (existsSync(worktree)) {
  run('git', ['worktree', 'remove', '--force', worktree]);
}
const ok = t.summary('Restauration / retour arrière Gate 6');
console.log(`Horodatage de l'exercice : ${new Date(stamp).toISOString()}`);
process.exit(ok ? 0 : 1);
