// Preuve E2E L21 / CC-ADR-031 : ancrage périodique signé du journal d'audit —
// migration V19 cc_audit_anchor, scellement manuel ADMIN (step-up, idempotence, rejeu,
// conflit), scellement planifié silencieux sans événement substantiel, chaîne d'ancres
// signée Ed25519 avec la clé de signature active (rotation entre ancres), export JSONL
// audité, témoin append-only (succès puis erreur sans perte d'ancre), vérification hors
// ligne (signature, chaînage, couverture de l'export CSV) et détection d'altération.
// Usage : node tools/gate6/audit-anchor-e2e.mjs
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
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
import {
  GENESIS,
  canonicalAnchor,
  csvObjects,
  parseAnchorLines,
  sha256Hex,
  verifyAnchors,
  verifyBundle,
  verifyCoverage,
} from './audit-anchor-verify.mjs';

const database = process.env.CC_GATE6_ANCHOR_DATABASE ?? 'authority_cc_gate6_anchor';
const port = 8114;
const email = 'anchor-admin@example.test';
const password = 'Anchor-Admin-Password-2026!';
const opEmail = 'anchor-operator@example.test';
const opPassword = 'Anchor-Operator-Temp-2026!';
const opNewPassword = 'Anchor-Operator-Final-2026!';
const audEmail = 'anchor-auditor@example.test';
const audPassword = 'Anchor-Auditor-Temp-2026!';
const audNewPassword = 'Anchor-Auditor-Final-2026!';
const reason = 'Test ancrage audit L21';

const t = assertions();
const secrets = disposableSecrets();
const witnessDir = join(tmpdir(), 'cc-gate6');
const witnessPath = join(witnessDir, 'audit-anchor-witness.jsonl');
mkdirSync(witnessDir, { recursive: true });
rmSync(witnessPath, { force: true });

const state = {
  base: '',
  totpSecret: '',
  adminId: '',
  opTotpSecret: '',
  audTotpSecret: '',
  opId: '',
  audId: '',
  sealKey: randomUUID(),
  anchor1: null,
  anchor2: null,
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

async function exportAnchors(cookie = admin.cookie()) {
  const response = await fetch(`${state.base}/control/v1/operator/audit/anchors/export`, {
    headers: { Cookie: cookie },
  });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text };
}

async function exportAuditCsv() {
  const response = await fetch(`${state.base}/control/v1/operator/audit/export`, {
    headers: { Cookie: admin.cookie() },
  });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text };
}

async function keysHistory() {
  const response = await fetch(`${state.base}/control/v1/keys/history`);
  if (response.status !== 200) {
    throw new Error(`keys/history → ${response.status}`);
  }
  return response.json();
}

function countWhere(table, where) {
  return Number(psql(database, `select count(*) from ${table} where ${where}`));
}

function currentHead() {
  const latest = psql(database, 'select sequence || \'|\' || hash from cc_audit_event order by sequence desc limit 1');
  const count = Number(psql(database, 'select count(*) from cc_audit_event'));
  if (!latest) {
    return { sequence: 0, hash: GENESIS, count };
  }
  const [seq, hash] = latest.split('|');
  return { sequence: Number(seq), hash, count };
}

let server;
const baseExtra = {
  CC_AUTH_RATE_LIMIT: '1000',
  CC_AUDIT_EXPORT_MAX_ROWS: '500',
  CC_RETENTION_PURGE_INITIAL_DELAY_MS: '3600000',
  CC_AUDIT_ANCHOR_ENABLED: 'true',
  CC_AUDIT_ANCHOR_INTERVAL_MS: '3600000',
  CC_AUDIT_ANCHOR_INITIAL_DELAY_MS: '3600000',
  CC_AUDIT_ANCHOR_MAX_AGE: 'PT2S',
  CC_AUDIT_ANCHOR_WITNESS_FILE: witnessPath,
};
const primaryEnv = backendEnv({ database, secrets, port, extra: baseExtra });

console.log(`E2E ancrage signé du journal d'audit L21 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V21 par cc_migrator, table cc_audit_anchor)', async () => {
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
  const table = psql(database, "select to_regclass('public.cc_audit_anchor')::text");
  t.check('table cc_audit_anchor créée', table === 'cc_audit_anchor', table);
  const v19 = psql(database, "select description from flyway_schema_history where version = '19' and success");
  t.check('V19 enregistrée comme ancrage du journal d’audit', /audit anchoring/i.test(v19), v19);
});

await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend ancrage L21' });
  state.base = server.baseUrl;
});

await t.run('session ADMIN et opérateurs de contrôle (OPERATOR, AUDITOR)', async () => {
  await openAdmin('198.51.100.150');
  const me = await getJson('/control/v1/operator/me');
  state.adminId = me.operator?.id ?? '';
  t.check('session ADMIN ouverte', Boolean(state.adminId), JSON.stringify(me.operator?.id));

  const createdOp = await postAs('/control/v1/operator/operators', {
    email: opEmail,
    displayName: 'Opérateur Ancrage L21',
    roles: ['OPERATOR'],
    temporaryPassword: opPassword,
    reason,
  });
  state.opId = createdOp.body.operator?.id ?? '';
  state.opTotpSecret = createdOp.body.totpSecret;
  state.opClient = await openSession(state.base, opEmail, opPassword, state.opTotpSecret, { 'X-Forwarded-For': '198.51.100.151' });
  const changedOp = await state.opClient.post('/control/v1/operator/auth/password', {
    currentPassword: opPassword,
    newPassword: opNewPassword,
  });
  t.check('OPERATOR change son mot de passe provisoire → 204', changedOp.status === 204, `${changedOp.status} ${code(changedOp.body)}`);

  const createdAud = await postAs('/control/v1/operator/operators', {
    email: audEmail,
    displayName: 'Auditeur Ancrage L21',
    roles: ['AUDITOR'],
    temporaryPassword: audPassword,
    reason,
  });
  state.audId = createdAud.body.operator?.id ?? '';
  state.audTotpSecret = createdAud.body.totpSecret;
  state.audClient = await openSession(state.base, audEmail, audPassword, state.audTotpSecret, { 'X-Forwarded-For': '198.51.100.152' });
  const changedAud = await state.audClient.post('/control/v1/operator/auth/password', {
    currentPassword: audPassword,
    newPassword: audNewPassword,
  });
  t.check('AUDITOR change son mot de passe provisoire → 204', changedAud.status === 204, `${changedAud.status} ${code(changedAud.body)}`);

  await postAs('/control/v1/operator/customers', { name: 'Client Ancrage L21', reason });
});

await t.run('lecture des ancres : garde-fous, état initial NONE, aucune écriture d’audit', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/audit/anchors`);
  t.check('GET ancres sans session → 401', anonymous.status === 401, String(anonymous.status));
  const op = await state.opClient.get('/control/v1/operator/audit/anchors');
  t.check('GET ancres sans audit.read (OPERATOR) → 403 CC.FORBIDDEN', op.status === 403 && op.body.code === 'CC.FORBIDDEN', `${op.status} ${code(op.body)}`);

  const before = Number(psql(database, 'select count(*) from cc_audit_event'));
  const aud = await state.audClient.get('/control/v1/operator/audit/anchors');
  const after = Number(psql(database, 'select count(*) from cc_audit_event'));
  const head = currentHead();
  t.check('AUDITOR lit les ancres → 200', aud.status === 200, `${aud.status} ${code(aud.body)}`);
  t.check(
    'état initial NONE : aucune ancre, total 0, tête du journal exposée, témoin configuré, fraîcheur 2 s',
    aud.body.state === 'NONE'
      && aud.body.total === 0
      && (aud.body.lastAnchor ?? null) === null
      && aud.body.items?.length === 0
      && aud.body.witness?.configured === true
      && aud.body.witness?.enabled === true
      && aud.body.maxAgeSeconds === 2
      && aud.body.headSequence === head.sequence
      && aud.body.headHash === head.hash,
    JSON.stringify(aud.body),
  );
  t.check('lecture sans écriture d’audit', after === before, `${before} → ${after}`);
});

await t.run('garde-fous du scellement manuel : 401, 403, 400 idempotence, 403 step-up, 400 motif', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/audit/anchors`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ reason }),
  });
  t.check('POST ancre sans session → 401', anonymous.status === 401, String(anonymous.status));

  const op = await state.opClient.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.opTotpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check('POST ancre par OPERATOR → 403 CC.FORBIDDEN', op.status === 403 && op.body.code === 'CC.FORBIDDEN', `${op.status} ${code(op.body)}`);
  const aud = await state.audClient.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.audTotpSecret),
    idempotencyKey: randomUUID(),
  });
  t.check('POST ancre par AUDITOR → 403 CC.FORBIDDEN', aud.status === 403 && aud.body.code === 'CC.FORBIDDEN', `${aud.status} ${code(aud.body)}`);

  const noKey = await admin.post('/control/v1/operator/audit/anchors', { reason }, { stepUpCode: totp(state.totpSecret) });
  t.check('POST ancre sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED', noKey.status === 400 && noKey.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noKey.status} ${code(noKey.body)}`);

  const badStepUp = await admin.post('/control/v1/operator/audit/anchors', { reason }, { stepUpCode: '000000', idempotencyKey: randomUUID() });
  t.check('POST ancre avec step-up invalide → 403 CC.STEP_UP_REQUIRED', badStepUp.status === 403 && badStepUp.body.code === 'CC.STEP_UP_REQUIRED', `${badStepUp.status} ${code(badStepUp.body)}`);

  const shortReason = await admin.post('/control/v1/operator/audit/anchors', { reason: 'court' }, { stepUpCode: totp(state.totpSecret), idempotencyKey: randomUUID() });
  t.check('POST ancre avec motif trop court → 400 CC.VALIDATION_FAILED', shortReason.status === 400 && shortReason.body.code === 'CC.VALIDATION_FAILED', `${shortReason.status} ${code(shortReason.body)}`);

  t.check('aucune ancre créée après les rejets', countWhere('cc_audit_anchor', 'true') === 0, String(countWhere('cc_audit_anchor', 'true')));
  t.check('aucun audit AUDIT_ANCHOR_SEALED après les rejets', countWhere('cc_audit_event', "action = 'AUDIT_ANCHOR_SEALED'") === 0, 'audit présent');
});

await t.run('scellement manuel ADMIN : ancre signée, chaînée depuis GENESIS, audit OPERATOR et témoin', async () => {
  const head = currentHead();
  const response = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: state.sealKey,
  });
  const anchor = response.body;
  state.anchor1 = anchor;
  t.check('scellement → 200', response.status === 200, `${response.status} ${code(response.body)}`);
  t.check(
    'ancre 1 : tête et nombre d’événements exacts, prevAnchorHash GENESIS, déclencheur MANUAL, acteur ADMIN',
    anchor.headSequence === head.sequence
      && anchor.headHash === head.hash
      && anchor.eventCount === head.count
      && anchor.prevAnchorHash === GENESIS
      && anchor.trigger === 'MANUAL'
      && anchor.actorId === state.adminId
      && anchor.reason === reason,
    JSON.stringify(anchor),
  );
  t.check(
    'ancre 1 : anchorHash et signature Ed25519 recalculables avec la clé active',
    anchor.keyId?.startsWith('lic-')
      && sha256Hex(canonicalAnchor(anchor)) === anchor.anchorHash
      && String(anchor.signature ?? '').length > 40,
    JSON.stringify({ keyId: anchor.keyId, anchorHash: anchor.anchorHash }),
  );
  const keys = await keysHistory();
  t.check('signature valide avec /control/v1/keys/history', verifyAnchors([anchor], keys).ok, JSON.stringify(verifyAnchors([anchor], keys)));

  const events = await getJson('/control/v1/operator/audit?action=AUDIT_ANCHOR_SEALED&limit=10');
  const event = events.items?.[0];
  t.check(
    'audit OPERATOR AUDIT_ANCHOR_SEALED avec anchorId, tête, clé et operationId',
    events.items?.length === 1
      && event.actorType === 'OPERATOR'
      && event.actorId === state.adminId
      && event.metadata?.anchorId === anchor.anchorId
      && event.metadata?.headSequence === String(head.sequence)
      && event.metadata?.keyId === anchor.keyId
      && event.metadata?.trigger === 'MANUAL'
      && Boolean(event.metadata?.operationId),
    JSON.stringify(event),
  );
  t.check('événement de scellement ajouté après la tête ancrée', Number(event.sequence) === head.sequence + 1, `${event.sequence} vs ${head.sequence + 1}`);

  const lines = parseAnchorLines(readFileSync(witnessPath, 'utf8'));
  t.check(
    'témoin append-only : une ligne JSON identique à l’ancre',
    lines.length === 1 && lines[0].anchorId === anchor.anchorId && lines[0].anchorHash === anchor.anchorHash && lines[0].signature === anchor.signature,
    `${lines.length} ligne(s)`,
  );

  const status = await getJson('/control/v1/operator/audit/anchors');
  t.check(
    'statut après scellement : FRESH, 1 ancre, dernière ancre = ancre 1',
    status.state === 'FRESH' && status.total === 1 && status.lastAnchor?.anchorId === anchor.anchorId && status.items?.length === 1,
    JSON.stringify({ state: status.state, total: status.total }),
  );
  await sleep(2400);
  const stale = await getJson('/control/v1/operator/audit/anchors');
  t.check('statut STALE après dépassement de l’âge maximal (2 s)', stale.state === 'STALE', stale.state);
});

await t.run('rejeu idempotent et conflit de clé d’idempotence', async () => {
  const anchorsBefore = countWhere('cc_audit_anchor', 'true');
  const auditBefore = countWhere('cc_audit_event', "action = 'AUDIT_ANCHOR_SEALED'");
  const replay = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: state.sealKey,
  });
  t.check(
    'rejeu même clé → 200, même ancre, aucun doublon',
    replay.status === 200
      && replay.body.anchorId === state.anchor1.anchorId
      && replay.body.anchorHash === state.anchor1.anchorHash
      && countWhere('cc_audit_anchor', 'true') === anchorsBefore
      && countWhere('cc_audit_event', "action = 'AUDIT_ANCHOR_SEALED'") === auditBefore,
    `${replay.status} ${JSON.stringify(replay.body)}`,
  );

  const conflictKey = randomUUID();
  const purge = await admin.post('/control/v1/operator/retention/purge', { reason: 'Conflit clé ancrage L21' }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: conflictKey,
  });
  t.check('purge rétention enregistrée avec clé dédiée → 200', purge.status === 200, `${purge.status} ${code(purge.body)}`);
  const conflict = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: conflictKey,
  });
  t.check('même clé réutilisée pour sceller → 409 CC.CONFLICT', conflict.status === 409 && conflict.body.code === 'CC.CONFLICT', `${conflict.status} ${code(conflict.body)}`);
});

await t.run('rotation de clé entre ancres : ancre 2 chaînée, signée par la nouvelle clé, vérifiée avec l’historique', async () => {
  const rotate = await postAs('/control/v1/operator/signing-keys/rotate', { reason: 'Rotation entre ancres L21' });
  t.check('rotation de la clé de signature → 200/201/202', [200, 201, 202].includes(rotate.status), `${rotate.status}`);
  await postAs('/control/v1/operator/customers', { name: 'Client Rotation L21', reason });
  const head = currentHead();
  const response = await admin.post('/control/v1/operator/audit/anchors', { reason }, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: randomUUID(),
  });
  const anchor = response.body;
  state.anchor2 = anchor;
  t.check(
    'ancre 2 : prevAnchorHash = ancre 1, nouvelle clé, tête avancée',
    response.status === 200
      && anchor.prevAnchorHash === state.anchor1.anchorHash
      && anchor.keyId !== state.anchor1.keyId
      && anchor.headSequence === head.sequence
      && anchor.headHash === head.hash
      && anchor.eventCount === head.count,
    JSON.stringify({ prev: anchor.prevAnchorHash, key: anchor.keyId, head: anchor.headSequence }),
  );
  const lines = parseAnchorLines(readFileSync(witnessPath, 'utf8'));
  t.check('témoin : deux lignes chaînées', lines.length === 2 && lines[1].anchorId === anchor.anchorId, `${lines.length} ligne(s)`);
  const keys = await keysHistory();
  t.check('les deux ancres (ancienne et nouvelle clé) sont valides hors ligne', verifyAnchors([state.anchor1, state.anchor2], keys).ok, JSON.stringify(verifyAnchors([state.anchor1, state.anchor2], keys)));

  const page1 = await admin.get('/control/v1/operator/audit/anchors?limit=1');
  t.check(
    'pagination desc : limit=1 renvoie l’ancre 2 et un curseur',
    page1.status === 200 && page1.body.items?.length === 1 && page1.body.items[0].anchorId === anchor.anchorId && Boolean(page1.body.nextCursor),
    JSON.stringify({ items: page1.body.items?.length, next: page1.body.nextCursor }),
  );
  const page2 = await admin.get(`/control/v1/operator/audit/anchors?limit=1&before=${page1.body.nextCursor}`);
  t.check(
    'pagination : curseur before renvoie l’ancre 1 sans curseur',
    page2.status === 200 && page2.body.items?.length === 1 && page2.body.items[0].anchorId === state.anchor1.anchorId && (page2.body.nextCursor ?? null) === null,
    JSON.stringify(page2.body),
  );
  const badLimit = await admin.get('/control/v1/operator/audit/anchors?limit=0');
  t.check('limit=0 → 400 CC.VALIDATION_FAILED', badLimit.status === 400 && badLimit.body.code === 'CC.VALIDATION_FAILED', `${badLimit.status} ${code(badLimit.body)}`);
  const badBefore = await admin.get('/control/v1/operator/audit/anchors?before=abc');
  t.check('before invalide → 400 CC.VALIDATION_FAILED', badBefore.status === 400 && badBefore.body.code === 'CC.VALIDATION_FAILED', `${badBefore.status} ${code(badBefore.body)}`);
});

let anchorsForCoverage = [];
let keysForCoverage = [];
let auditRowsForCoverage = [];
await t.run('export JSONL audité : garde-fous, en-têtes, lignes identiques aux ancres', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/audit/anchors/export`);
  t.check('export ancres sans session → 401', anonymous.status === 401, String(anonymous.status));
  const op = await exportAnchors(state.opClient.cookie());
  t.check('export ancres sans audit.read (OPERATOR) → 403 CC.FORBIDDEN', op.status === 403 && JSON.parse(op.text).code === 'CC.FORBIDDEN', `${op.status} ${op.text}`);

  const exported = await exportAnchors(state.audClient.cookie());
  const anchors = parseAnchorLines(exported.text);
  t.check(
    'export AUDITOR → 200 NDJSON en pièce jointe, deux lignes, compteur 2',
    exported.status === 200
      && (exported.headers.get('content-type') ?? '').includes('application/x-ndjson')
      && (exported.headers.get('content-disposition') ?? '').includes('attachment; filename="audit-anchors-')
      && exported.headers.get('x-report-row-count') === '2'
      && exported.headers.get('x-report-truncated') === 'false'
      && anchors.length === 2
      && anchors[0].anchorId === state.anchor1.anchorId
      && anchors[1].anchorId === state.anchor2.anchorId,
    `${exported.status} ${exported.headers.get('x-report-row-count')} ${anchors.length}`,
  );
  const events = await getJson('/control/v1/operator/audit?action=AUDIT_ANCHORS_EXPORTED&limit=10');
  t.check(
    'export journalisé OPERATOR AUDIT_ANCHORS_EXPORTED rowCount=2',
    events.items?.length === 1 && events.items[0].actorType === 'OPERATOR' && events.items[0].metadata?.rowCount === '2',
    JSON.stringify(events.items?.map((e) => e.metadata)),
  );

  const audit = await exportAuditCsv();
  auditRowsForCoverage = csvObjects(audit.text);
  keysForCoverage = await keysHistory();
  anchorsForCoverage = anchors;
  const bundle = verifyBundle({ anchors, keys: keysForCoverage, auditRows: auditRowsForCoverage });
  t.check(
    'vérification hors ligne complète : signatures, chaîne d’ancres, couverture du CSV exporté',
    audit.status === 200 && bundle.ok === true,
    JSON.stringify(bundle),
  );
});

await t.run('détection d’altération hors ligne : ancre modifiée, ancre retirée, export tronqué, ligne altérée', async () => {
  const tamperedHash = anchorsForCoverage.map((a, i) => (i === 0 ? { ...a, headHash: 'f'.repeat(64) } : a));
  const r1 = verifyBundle({ anchors: tamperedHash, keys: keysForCoverage, auditRows: auditRowsForCoverage });
  t.check('ancre modifiée (headHash) → refusée', r1.ok === false, JSON.stringify(r1));

  const tamperedSignature = anchorsForCoverage.map((a, i) => (i === 0 ? { ...a, signature: 'A'.repeat(16) } : a));
  const r2 = verifyBundle({ anchors: tamperedSignature, keys: keysForCoverage, auditRows: auditRowsForCoverage });
  t.check('ancre modifiée (signature) → refusée', r2.ok === false, JSON.stringify(r2));

  const removedFirst = anchorsForCoverage.slice(1);
  const r3 = verifyExcluding(removedFirst, keysForCoverage);
  t.check('ancre précédente retirée → chaînage rompu', r3.ok === false && /prevAnchorHash/.test(r3.reason), JSON.stringify(r3));

  const truncated = auditRowsForCoverage.filter((row) => Number(row.sequence) < Number(state.anchor2.headSequence));
  const r4 = verifyCoverage(anchorsForCoverage, truncated);
  t.check('export CSV tronqué avant la tête → couverture refusée', r4.ok === false, JSON.stringify(r4));

  const alteredRow = auditRowsForCoverage.map((row) =>
    Number(row.sequence) === Number(state.anchor2.headSequence) ? { ...row, hash: '0'.repeat(64) } : row,
  );
  const r5 = verifyBundle({ anchors: anchorsForCoverage, keys: keysForCoverage, auditRows: alteredRow });
  t.check('ligne du journal altérée → empreinte recalculée différente', r5.ok === false, JSON.stringify(r5));
});

function verifyExcluding(anchors, keys) {
  return verifyAnchors(anchors, keys);
}

await t.run('scellement planifié : intervalle court, audit SYSTEM, silence sans événement substantiel, témoin en erreur sans perte d’ancre', async () => {
  server.stop();
  await sleep(500);
  const scheduledEnv = backendEnv({
    database,
    secrets,
    port,
    extra: {
      CC_AUTH_RATE_LIMIT: '1000',
      CC_AUDIT_EXPORT_MAX_ROWS: '500',
      CC_RETENTION_PURGE_INITIAL_DELAY_MS: '3600000',
      CC_AUDIT_ANCHOR_ENABLED: 'true',
      CC_AUDIT_ANCHOR_INTERVAL_MS: '1200',
      CC_AUDIT_ANCHOR_INITIAL_DELAY_MS: '800',
      CC_AUDIT_ANCHOR_MAX_AGE: 'PT2H',
      CC_AUDIT_ANCHOR_WITNESS_FILE: witnessDir,
    },
  });
  server = await startBackend({ env: scheduledEnv, label: 'backend ancrage planifié' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.153');

  const deadline = Date.now() + 20000;
  let scheduledCount = 0;
  while (Date.now() < deadline) {
    await sleep(300);
    scheduledCount = countWhere('cc_audit_anchor', "trigger_kind = 'SCHEDULED'");
    if (scheduledCount >= 1) {
      break;
    }
  }
  t.check('scellement planifié créé', scheduledCount >= 1, String(scheduledCount));
  const events = await getJson('/control/v1/operator/audit?action=AUDIT_ANCHOR_SEALED&limit=50');
  const systemEvent = events.items.find((e) => e.actorType === 'SYSTEM');
  t.check(
    'audit SYSTEM actorId anchor-scheduler avec trigger SCHEDULED',
    systemEvent?.actorId === 'anchor-scheduler' && systemEvent?.metadata?.trigger === 'SCHEDULED',
    JSON.stringify(systemEvent),
  );
  const status = await getJson('/control/v1/operator/audit/anchors?limit=5');
  t.check(
    'ancre planifiée conservée malgré l’écriture témoin en échec, statut explicite sans secret',
    status.total >= 3
      && status.lastAnchor?.trigger === 'SCHEDULED'
      && status.witness?.configured === true
      && status.witness?.lastError?.startsWith('WITNESS_WRITE_FAILED'),
    JSON.stringify({ total: status.total, witness: status.witness }),
  );

  let stableBefore = -1;
  for (let i = 0; i < 8; i++) {
    const first = countWhere('cc_audit_anchor', 'true');
    await sleep(1600);
    const second = countWhere('cc_audit_anchor', 'true');
    if (first === second) {
      stableBefore = second;
      break;
    }
  }
  await sleep(2600);
  const stableAfter = countWhere('cc_audit_anchor', 'true');
  t.check(
    'silence planifié : l’événement de scellement ne déclenche pas de nouvelle ancre',
    stableBefore > 0 && stableAfter === stableBefore,
    `${stableBefore} → ${stableAfter}`,
  );
});

await t.run('chaîne d’audit intacte après ancrages (--verify-audit)', async () => {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: primaryEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  t.check(
    'chaîne d’audit valide (--verify-audit)',
    chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`),
    `exit ${chain.status} / ${events} événements`,
  );
});

const ok = t.summary('E2E ancrage signé du journal d’audit L21');
server?.stop();
process.exit(ok ? 0 : 1);
