// Test de bout en bout L9.3 / CC-ADR-019 (Support & Customer Success) : tickets, SLA
// dérivés, affectation, commentaires, statuts, satisfaction, diagnostic sous consentement
// temporaire, interventions, documentation, historique client, tableau de bord.
// Base jetable obligatoire (cc-gate6-pg). Usage : node tools/gate6/support-e2e.mjs
import { randomUUID } from 'node:crypto';
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_SUPPORT_DATABASE ?? 'authority_cc_gate6_support';
const email = 'support-e2e@example.test';
const password = 'Support-E2E-Password-2026!';
const reason = 'Test support L9.3';
const year = new Date().getUTCFullYear();
const month = new Date().toISOString().slice(0, 7);

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  operatorId: '',
  customerId: '',
  instanceId: '',
  customer2Id: '',
  instance2Id: '',
  installation: '',
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function diffSeconds(later, earlier) {
  return Math.round((Date.parse(later) - Date.parse(earlier)) / 1000);
}

console.log(`E2E Support L9.3 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8104 });

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database, "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  state.operatorId = psql(database, `select id from cc_operator where email = '${email}'`);
  t.check('opérateur identifié', /^[0-9a-f-]{36}$/.test(state.operatorId), state.operatorId);
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend support' });
  state.base = server.baseUrl;
});

let admin;
const sec = (path, body, { idem = randomUUID(), stepUp = true } = {}) =>
  admin.post(path, body, {
    ...(stepUp === false ? {} : { stepUpCode: totp(state.totpSecret) }),
    ...(idem === null ? {} : { idempotencyKey: idem }),
  });

await t.run('session et contexte clients / instances / installation', async () => {
  admin = operatorClient(state.base);
  const login = await admin.login(email, password, { 'X-Forwarded-For': '198.51.100.30' });
  const mfa = await admin.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('session opérateur ouverte', mfa.status === 200, `statut ${mfa.status} ${code(mfa.body)}`);
  const customer = await sec('/control/v1/operator/customers', { name: 'Client Support', reason });
  t.check('client principal créé', [200, 201].includes(customer.status), `statut ${customer.status} ${code(customer.body)}`);
  state.customerId = customer.body.id;
  const instance = await sec('/control/v1/operator/instances',
    { customerId: state.customerId, name: 'Instance Support', editionCode: 'pro', environment: 'production', reason });
  t.check('instance principale créée', [200, 201].includes(instance.status), `statut ${instance.status} ${code(instance.body)}`);
  state.instanceId = instance.body.id;
  const customer2 = await sec('/control/v1/operator/customers', { name: 'Client Secondaire', reason });
  state.customer2Id = customer2.body.id;
  const instance2 = await sec('/control/v1/operator/instances',
    { customerId: state.customer2Id, name: 'Instance Secondaire', editionCode: 'standard', environment: 'production', reason });
  state.instance2Id = instance2.body.id;
  t.check('second client et son instance créés', [200, 201].includes(instance2.status), `statut ${instance2.status} ${code(instance2.body)}`);
  const token = await sec(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  const keys = agentKeys();
  const enrolled = await enroll(state.base, token.body.token, keys);
  state.installation = enrolled.body.installationId;
  t.check('installation enrôlée', [200, 201].includes(enrolled.status) && Boolean(state.installation),
    `statut ${enrolled.status} ${code(enrolled.body)}`);
  psql(database, `
    insert into cc_installation_telemetry
      (installation_id, instance_id, app_version, health, components, metrics, collected_at, received_at, clock_skew_ms)
    values
      ('${state.installation}', '${state.instanceId}', '1.0.15', 'OK', '[]'::jsonb, '{"activeUsers":3}'::jsonb,
       now() - interval '5 minutes', now() - interval '4 minutes', 120);
    insert into cc_installation_registry (installation_id, instance_id, collected_at, received_at)
    values ('${state.installation}', '${state.instanceId}', now() - interval '5 minutes', now() - interval '4 minutes');
    insert into cc_installation_component (installation_id, component_key, version)
    values ('${state.installation}', 'core', '1.0.15'), ('${state.installation}', 'portal', '1.0.15');
  `);
  const seeded = psql(database,
    `select (select count(*) from cc_installation_telemetry where installation_id = '${state.installation}') || '/' ||
            (select count(*) from cc_installation_component where installation_id = '${state.installation}')`);
  t.check('télémétrie et registre existants amorcés (données déjà reçues)', seeded === '1/2', seeded);
});

let ticket1;
let ticket2;
let ticket3;
const idemTicket1 = 'idem-ticket1-' + randomUUID();
await t.run('tickets : idempotence, step-up, validation, numérotation, SLA', async () => {
  const baseBody = {
    customerId: state.customerId,
    instanceId: null,
    subject: 'Panne de synchronisation comptable',
    description: 'Les écritures comptables ne remontent plus depuis ce matin.',
    category: 'INCIDENT',
    priority: 'P2',
    reason,
  };
  const noIdem = await sec('/control/v1/operator/support/tickets', baseBody, { idem: null });
  t.check('création sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noIdem.status} ${code(noIdem.body)}`);
  const noStep = await sec('/control/v1/operator/support/tickets', baseBody, { stepUp: false });
  t.check('création sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const badCat = await sec('/control/v1/operator/support/tickets', { ...baseBody, category: 'BUG' });
  t.check('catégorie inconnue → 400 CC.VALIDATION_FAILED',
    badCat.status === 400 && badCat.body.code === 'CC.VALIDATION_FAILED', `${badCat.status} ${code(badCat.body)}`);
  const badPrio = await sec('/control/v1/operator/support/tickets', { ...baseBody, priority: 'P9' });
  t.check('priorité inconnue → 400 CC.VALIDATION_FAILED',
    badPrio.status === 400 && badPrio.body.code === 'CC.VALIDATION_FAILED', `${badPrio.status} ${code(badPrio.body)}`);
  const unknownCustomer = await sec('/control/v1/operator/support/tickets', { ...baseBody, customerId: randomUUID() });
  t.check('client inconnu → 404 CC.NOT_FOUND',
    unknownCustomer.status === 404 && unknownCustomer.body.code === 'CC.NOT_FOUND', `${unknownCustomer.status} ${code(unknownCustomer.body)}`);
  const wrongInstance = await sec('/control/v1/operator/support/tickets', { ...baseBody, instanceId: state.instance2Id });
  t.check('instance d’un autre client → 400 CC.VALIDATION_FAILED',
    wrongInstance.status === 400 && wrongInstance.body.code === 'CC.VALIDATION_FAILED', `${wrongInstance.status} ${code(wrongInstance.body)}`);

  const created = await sec('/control/v1/operator/support/tickets', baseBody, { idem: idemTicket1 });
  ticket1 = created.body.ticket;
  t.check('ticket P2 créé OPEN, numéro SUP-YYYY-000001, SLA 4 h / 24 h',
    created.status === 200 && ticket1.status === 'OPEN' && ticket1.priority === 'P2'
      && ticket1.number === `SUP-${year}-000001`
      && diffSeconds(ticket1.slaResponseDueAt, ticket1.createdAt) === 4 * 3600
      && diffSeconds(ticket1.slaResolutionDueAt, ticket1.createdAt) === 24 * 3600
      && ticket1.slaResponseState === 'PENDING' && ticket1.slaResolutionState === 'PENDING'
      && ticket1.slaState === 'ON_TRACK',
    `${created.status} ${JSON.stringify(ticket1)}`);
  t.check('événement CREATED journalisé', created.body.events.length === 1 && created.body.events[0].eventType === 'CREATED',
    JSON.stringify(created.body.events));
  const replay = await sec('/control/v1/operator/support/tickets', baseBody, { idem: idemTicket1 });
  t.check('rejeu idempotent : même ticket', replay.status === 200 && replay.body.ticket.id === ticket1.id,
    `${replay.status} ${code(replay.body)}`);

  const created2 = await sec('/control/v1/operator/support/tickets', {
    customerId: state.customerId,
    instanceId: state.instanceId,
    subject: 'Serveur indisponible après mise à jour',
    description: 'Le serveur applicatif ne répond plus depuis la mise à jour nocturne.',
    category: 'INCIDENT',
    priority: 'P1',
    reason,
  });
  ticket2 = created2.body.ticket;
  t.check('ticket P1 créé, numéro SUP-YYYY-000002, SLA 1 h / 8 h',
    created2.status === 200 && ticket2.number === `SUP-${year}-000002`
      && ticket2.instanceId === state.instanceId
      && diffSeconds(ticket2.slaResponseDueAt, ticket2.createdAt) === 3600
      && diffSeconds(ticket2.slaResolutionDueAt, ticket2.createdAt) === 8 * 3600,
    `${created2.status} ${JSON.stringify(ticket2)}`);

  const created3 = await sec('/control/v1/operator/support/tickets', {
    customerId: state.customerId,
    subject: 'Demande d’information sur les exports',
    description: 'Nous souhaitons connaître les formats d’export disponibles.',
    category: 'QUESTION',
    priority: 'P4',
    reason,
  });
  ticket3 = created3.body.ticket;
  t.check('ticket P4 créé, numéro SUP-YYYY-000003, SLA 24 h / 120 h',
    created3.status === 200 && ticket3.number === `SUP-${year}-000003`
      && diffSeconds(ticket3.slaResponseDueAt, ticket3.createdAt) === 24 * 3600
      && diffSeconds(ticket3.slaResolutionDueAt, ticket3.createdAt) === 120 * 3600,
    `${created3.status} ${JSON.stringify(ticket3)}`);
});

await t.run('listes, filtres, curseur et vue incidents', async () => {
  const badStatus = await admin.get('/control/v1/operator/support/tickets?status=UNKNOWN');
  t.check('filtre statut inconnu → 400 CC.VALIDATION_FAILED',
    badStatus.status === 400 && badStatus.body.code === 'CC.VALIDATION_FAILED', `${badStatus.status} ${code(badStatus.body)}`);
  const badCursor = await admin.get('/control/v1/operator/support/tickets?cursor=nope');
  t.check('curseur invalide → 400 CC.VALIDATION_FAILED',
    badCursor.status === 400 && badCursor.body.code === 'CC.VALIDATION_FAILED', `${badCursor.status} ${code(badCursor.body)}`);
  const filtered = await admin.get('/control/v1/operator/support/tickets?status=OPEN&priority=P1');
  t.check('filtre statut + priorité : seul le ticket P1 ouvert',
    filtered.status === 200 && filtered.body.items.length === 1 && filtered.body.items[0].id === ticket2.id,
    `${filtered.status} ${code(filtered.body)}`);
  const firstPage = await admin.get('/control/v1/operator/support/tickets?limit=1');
  const secondPage = firstPage.body.nextCursor
    ? await admin.get(`/control/v1/operator/support/tickets?limit=1&cursor=${encodeURIComponent(firstPage.body.nextCursor)}`)
    : { status: 0, body: {} };
  t.check('pagination par curseur : deux pages distinctes',
    firstPage.status === 200 && firstPage.body.items.length === 1 && firstPage.body.items[0].id === ticket3.id
      && Boolean(firstPage.body.nextCursor)
      && secondPage.status === 200 && secondPage.body.items.length === 1 && secondPage.body.items[0].id === ticket2.id,
    `${firstPage.status} ${code(firstPage.body)} / ${secondPage.status} ${code(secondPage.body)}`);
  const incidents = await admin.get('/control/v1/operator/support/incidents');
  const ids = incidents.status === 200 ? incidents.body.items.map((item) => item.id) : [];
  t.check('incidents ouverts : P1/P2 ouverts uniquement (P4 exclu)',
    incidents.status === 200 && ids.includes(ticket1.id) && ids.includes(ticket2.id) && !ids.includes(ticket3.id),
    `${incidents.status} ${ids.join(',')}`);
});

await t.run('affectation et priorité (L2), recalcul SLA', async () => {
  const unknownAssignee = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/assign`, {
    assigneeId: randomUUID(),
    reason,
  });
  t.check('affectation à un opérateur inconnu → 400 CC.VALIDATION_FAILED',
    unknownAssignee.status === 400 && unknownAssignee.body.code === 'CC.VALIDATION_FAILED',
    `${unknownAssignee.status} ${code(unknownAssignee.body)}`);
  const mismatch = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/assign`, {
    assigneeId: state.operatorId,
    reason,
  }, { idem: idemTicket1 });
  t.check('clé d’idempotence réutilisée pour une autre opération → 409 CC.CONFLICT',
    mismatch.status === 409 && mismatch.body.code === 'CC.CONFLICT', `${mismatch.status} ${code(mismatch.body)}`);
  const assigned = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/assign`, {
    assigneeId: state.operatorId,
    reason,
  });
  t.check('ticket affecté, événement ASSIGNED',
    assigned.status === 200 && assigned.body.ticket.assignedTo === state.operatorId
      && assigned.body.events.some((event) => event.eventType === 'ASSIGNED'),
    `${assigned.status} ${code(assigned.body)}`);
  const again = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/assign`, {
    assigneeId: state.operatorId,
    reason,
  });
  t.check('réaffectation au même opérateur → 409 CC.CONFLICT',
    again.status === 409 && again.body.code === 'CC.CONFLICT', `${again.status} ${code(again.body)}`);

  const badPriority = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/priority`, { priority: 'P9', reason });
  t.check('priorité inconnue → 400 CC.VALIDATION_FAILED',
    badPriority.status === 400 && badPriority.body.code === 'CC.VALIDATION_FAILED', `${badPriority.status} ${code(badPriority.body)}`);
  const changed = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/priority`, { priority: 'P1', reason });
  const updated = changed.body.ticket;
  t.check('priorité P2 → P1 : échéances SLA recalculées 1 h / 8 h',
    changed.status === 200 && updated.priority === 'P1'
      && diffSeconds(updated.slaResponseDueAt, updated.createdAt) === 3600
      && diffSeconds(updated.slaResolutionDueAt, updated.createdAt) === 8 * 3600
      && changed.body.events.some((event) => event.eventType === 'PRIORITY_CHANGED'),
    `${changed.status} ${JSON.stringify(updated)}`);
  const samePriority = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/priority`, { priority: 'P1', reason });
  t.check('priorité identique → 409 CC.CONFLICT',
    samePriority.status === 409 && samePriority.body.code === 'CC.CONFLICT', `${samePriority.status} ${code(samePriority.body)}`);
});

await t.run('commentaire, première réponse, statuts, satisfaction, clôture', async () => {
  const commented = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/comments`, {
    body: 'Nous avons identifié l’origine du blocage, analyse en cours.',
    customerVisible: true,
    reason,
  });
  const commentTypes = commented.body.events.map((event) => event.eventType);
  t.check('commentaire : événements COMMENT + FIRST_RESPONSE, première réponse horodatée, SLA réponse MET',
    commented.status === 200 && Boolean(commented.body.ticket.firstResponseAt)
      && commentTypes.includes('COMMENT') && commentTypes.includes('FIRST_RESPONSE')
      && commented.body.ticket.slaResponseState === 'MET' && commented.body.ticket.slaState === 'ON_TRACK'
      && commented.body.events.find((event) => event.eventType === 'COMMENT').metadata.customerVisible === 'true',
    `${commented.status} ${code(commented.body)}`);

  const badTransition = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/status`, { status: 'CLOSED', reason });
  t.check('transition OPEN → CLOSED refusée → 409 CC.CONFLICT',
    badTransition.status === 409 && badTransition.body.code === 'CC.CONFLICT', `${badTransition.status} ${code(badTransition.body)}`);
  const sameStatus = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/status`, { status: 'OPEN', reason });
  t.check('statut identique → 409 CC.CONFLICT',
    sameStatus.status === 409 && sameStatus.body.code === 'CC.CONFLICT', `${sameStatus.status} ${code(sameStatus.body)}`);
  const unknownStatus = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/status`, { status: 'DONE', reason });
  t.check('statut inconnu → 400 CC.VALIDATION_FAILED',
    unknownStatus.status === 400 && unknownStatus.body.code === 'CC.VALIDATION_FAILED', `${unknownStatus.status} ${code(unknownStatus.body)}`);

  const noSummary = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, { status: 'RESOLVED', reason });
  t.check('passage RESOLVED sans résumé → 400 CC.VALIDATION_FAILED',
    noSummary.status === 400 && noSummary.body.code === 'CC.VALIDATION_FAILED', `${noSummary.status} ${code(noSummary.body)}`);
  const shortSummary = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, {
    status: 'RESOLVED',
    resolutionSummary: 'court',
    reason,
  });
  t.check('résumé de résolution trop court → 400 CC.VALIDATION_FAILED',
    shortSummary.status === 400 && shortSummary.body.code === 'CC.VALIDATION_FAILED', `${shortSummary.status} ${code(shortSummary.body)}`);
  const resolved = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, {
    status: 'RESOLVED',
    resolutionSummary: 'Connecteur comptable redémarré et rejeu manuel effectué.',
    reason,
  });
  t.check('statut RESOLVED : résumé, date de résolution, SLA résolution MET, état MET',
    resolved.status === 200 && resolved.body.ticket.status === 'RESOLVED'
      && resolved.body.ticket.resolutionSummary === 'Connecteur comptable redémarré et rejeu manuel effectué.'
      && resolved.body.ticket.resolvedAt !== null && resolved.body.ticket.slaResolutionState === 'MET'
      && resolved.body.ticket.slaState === 'MET',
    `${resolved.status} ${code(resolved.body)}`);

  const satTooEarly = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/satisfaction`, { score: 5, reason });
  t.check('satisfaction sur ticket ouvert → 409 CC.CONFLICT',
    satTooEarly.status === 409 && satTooEarly.body.code === 'CC.CONFLICT', `${satTooEarly.status} ${code(satTooEarly.body)}`);
  const satLow = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/satisfaction`, { score: 0, reason });
  const satHigh = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/satisfaction`, { score: 6, reason });
  t.check('note hors 1..5 → 400 CC.VALIDATION_FAILED',
    satLow.status === 400 && satLow.body.code === 'CC.VALIDATION_FAILED'
      && satHigh.status === 400 && satHigh.body.code === 'CC.VALIDATION_FAILED',
    `${satLow.status} ${code(satLow.body)} / ${satHigh.status} ${code(satHigh.body)}`);
  const sat = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/satisfaction`, {
    score: 4,
    comment: 'Résolution rapide et claire.',
    reason,
  });
  t.check('satisfaction 4/5 enregistrée, événement SATISFACTION_RECORDED',
    sat.status === 200 && sat.body.ticket.satisfactionScore === 4
      && sat.body.events.some((event) => event.eventType === 'SATISFACTION_RECORDED'),
    `${sat.status} ${code(sat.body)}`);
  const satDup = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/satisfaction`, { score: 5, reason });
  t.check('seconde satisfaction → 409 CC.CONFLICT',
    satDup.status === 409 && satDup.body.code === 'CC.CONFLICT', `${satDup.status} ${code(satDup.body)}`);

  const reopened = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, { status: 'IN_PROGRESS', reason });
  t.check('réouverture RESOLVED → IN_PROGRESS : dates et résumé effacés',
    reopened.status === 200 && reopened.body.ticket.status === 'IN_PROGRESS'
      && !reopened.body.ticket.resolvedAt && !reopened.body.ticket.resolutionSummary,
    `${reopened.status} ${code(reopened.body)}`);
  const resolvedAgain = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, {
    status: 'RESOLVED',
    resolutionSummary: 'Rejeu terminé, synchronisation rétablie et vérifiée.',
    reason,
  });
  t.check('nouvelle résolution acceptée', resolvedAgain.status === 200 && resolvedAgain.body.ticket.status === 'RESOLVED',
    `${resolvedAgain.status} ${code(resolvedAgain.body)}`);
  const closed = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, { status: 'CLOSED', reason });
  t.check('clôture RESOLVED → CLOSED : date de clôture, état SLA CLOSED',
    closed.status === 200 && closed.body.ticket.status === 'CLOSED'
      && closed.body.ticket.closedAt !== null && closed.body.ticket.slaState === 'CLOSED',
    `${closed.status} ${code(closed.body)}`);
  const statusCounts = {};
  for (const event of closed.body.events) {
    statusCounts[event.eventType] = (statusCounts[event.eventType] ?? 0) + 1;
  }
  t.check('journal complet du ticket 1 : 4 changements de statut et événements clés',
    statusCounts.STATUS_CHANGED === 4 && statusCounts.CREATED === 1 && statusCounts.ASSIGNED === 1
      && statusCounts.PRIORITY_CHANGED === 1 && statusCounts.COMMENT === 1
      && statusCounts.FIRST_RESPONSE === 1 && statusCounts.SATISFACTION_RECORDED === 1,
    JSON.stringify(statusCounts));

  const closedAssign = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/assign`, {
    assigneeId: state.operatorId,
    reason,
  });
  const closedPriority = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/priority`, { priority: 'P2', reason });
  const closedComment = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/comments`, { body: 'Trop tard', reason });
  const closedStatus = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/status`, { status: 'IN_PROGRESS', reason });
  const closedConsent = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'TELEMETRY',
    validUntil: new Date(Date.now() + 3600_000).toISOString(),
    reason,
  });
  const closedIntervention = await sec(`/control/v1/operator/support/tickets/${ticket1.id}/interventions`, {
    kind: 'GUIDANCE',
    summary: 'Tentative sur ticket clôturé',
    reason,
  });
  const closedRejected = [closedAssign, closedPriority, closedComment, closedStatus, closedConsent, closedIntervention];
  t.check('ticket CLOSED : affectation, priorité, commentaire, statut, consentement, intervention refusés → 409 CC.CONFLICT',
    closedRejected.every((res) => res.status === 409 && res.body.code === 'CC.CONFLICT'),
    closedRejected.map((res) => `${res.status}:${code(res.body)}`).join(' | '));
});

await t.run('diagnostic à distance sous consentement temporaire', async () => {
  const before = await admin.get(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostics`);
  t.check('sans consentement : diagnostic vide',
    before.status === 200 && before.body.consents.length === 0, `${before.status} ${code(before.body)}`);
  const badScope = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'ROOT',
    validUntil: new Date(Date.now() + 3600_000).toISOString(),
    reason,
  });
  t.check('périmètre de consentement inconnu → 400 CC.VALIDATION_FAILED',
    badScope.status === 400 && badScope.body.code === 'CC.VALIDATION_FAILED', `${badScope.status} ${code(badScope.body)}`);
  const past = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'TELEMETRY',
    validUntil: new Date(Date.now() - 60_000).toISOString(),
    reason,
  });
  const tooLong = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'TELEMETRY',
    validUntil: new Date(Date.now() + 8 * 86_400_000).toISOString(),
    reason,
  });
  const forged = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'TELEMETRY',
    validUntil: 'not-a-date',
    reason,
  });
  t.check('fenêtre de consentement invalide (passée, > 7 jours, illisible) → 400 CC.VALIDATION_FAILED',
    past.status === 400 && past.body.code === 'CC.VALIDATION_FAILED'
      && tooLong.status === 400 && tooLong.body.code === 'CC.VALIDATION_FAILED'
      && forged.status === 400 && forged.body.code === 'CC.VALIDATION_FAILED',
    `${past.status} ${code(past.body)} | ${tooLong.status} ${code(tooLong.body)} | ${forged.status} ${code(forged.body)}`);
  const wrongInstance = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instance2Id,
    scope: 'TELEMETRY',
    validUntil: new Date(Date.now() + 3600_000).toISOString(),
    reason,
  });
  t.check('instance hors client du ticket → 400 CC.VALIDATION_FAILED',
    wrongInstance.status === 400 && wrongInstance.body.code === 'CC.VALIDATION_FAILED',
    `${wrongInstance.status} ${code(wrongInstance.body)}`);

  const consentUntil = new Date(Date.now() + 6 * 86_400_000).toISOString();
  const grantTelemetry = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'TELEMETRY',
    validUntil: consentUntil,
    reason,
  });
  const consentTelemetry = grantTelemetry.body;
  t.check('consentement TELEMETRY ACTIVE accordé (≤ 7 jours)',
    grantTelemetry.status === 200 && consentTelemetry.status === 'ACTIVE' && consentTelemetry.active === true
      && consentTelemetry.scope === 'TELEMETRY' && consentTelemetry.instanceId === state.instanceId
      && consentTelemetry.instanceName === 'Instance Support',
    `${grantTelemetry.status} ${code(grantTelemetry.body)}`);
  const dupConsent = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'ALL',
    validUntil: consentUntil,
    reason,
  });
  t.check('second consentement actif même ticket/instance → 409 CC.CONFLICT',
    dupConsent.status === 409 && dupConsent.body.code === 'CC.CONFLICT', `${dupConsent.status} ${code(dupConsent.body)}`);
  const diagTelemetry = await admin.get(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostics`);
  const cTelemetry = diagTelemetry.body.consents?.[0];
  t.check('diagnostic TELEMETRY : télémétrie servie, registre masqué',
    diagTelemetry.status === 200 && diagTelemetry.body.consents.length === 1
      && cTelemetry.telemetry.length === 1 && cTelemetry.telemetry[0].appVersion === '1.0.15'
      && cTelemetry.telemetry[0].health === 'OK' && cTelemetry.telemetry[0].installationId === state.installation
      && cTelemetry.registry.length === 0,
    `${diagTelemetry.status} ${JSON.stringify(diagTelemetry.body)}`);

  const revokeTelemetry = await sec(`/control/v1/operator/support/diagnostic-consents/${consentTelemetry.id}/revoke`, { reason });
  t.check('consentement révoqué', revokeTelemetry.status === 200 && revokeTelemetry.body.status === 'REVOKED'
    && revokeTelemetry.body.active === false && revokeTelemetry.body.revokedReason === reason,
    `${revokeTelemetry.status} ${code(revokeTelemetry.body)}`);
  const reRevoke = await sec(`/control/v1/operator/support/diagnostic-consents/${consentTelemetry.id}/revoke`, { reason });
  t.check('seconde révocation → 409 CC.CONFLICT', reRevoke.status === 409 && reRevoke.body.code === 'CC.CONFLICT',
    `${reRevoke.status} ${code(reRevoke.body)}`);
  const diagAfterRevoke = await admin.get(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostics`);
  t.check('après révocation : diagnostic vide', diagAfterRevoke.status === 200 && diagAfterRevoke.body.consents.length === 0,
    `${diagAfterRevoke.status} ${code(diagAfterRevoke.body)}`);

  const grantRegistry = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'REGISTRY',
    validUntil: consentUntil,
    reason,
  });
  t.check('nouveau consentement REGISTRY accordé après révocation', grantRegistry.status === 200
    && grantRegistry.body.status === 'ACTIVE' && grantRegistry.body.scope === 'REGISTRY',
    `${grantRegistry.status} ${code(grantRegistry.body)}`);
  const diagRegistry = await admin.get(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostics`);
  const cRegistry = diagRegistry.body.consents?.[0];
  t.check('diagnostic REGISTRY : registre et composants servis, télémétrie masquée',
    diagRegistry.status === 200 && diagRegistry.body.consents.length === 1
      && cRegistry.telemetry.length === 0 && cRegistry.registry.length === 1
      && cRegistry.registry[0].installationId === state.installation
      && cRegistry.registry[0].components.length === 2
      && cRegistry.registry[0].components.some((c) => c.key === 'core' && c.version === '1.0.15'),
    `${diagRegistry.status} ${JSON.stringify(diagRegistry.body)}`);
  await sec(`/control/v1/operator/support/diagnostic-consents/${grantRegistry.body.id}/revoke`, { reason });

  const grantAll = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostic-consents`, {
    instanceId: state.instanceId,
    scope: 'ALL',
    validUntil: consentUntil,
    reason,
  });
  t.check('consentement ALL accordé', grantAll.status === 200 && grantAll.body.status === 'ACTIVE' && grantAll.body.scope === 'ALL',
    `${grantAll.status} ${code(grantAll.body)}`);
  const diagAll = await admin.get(`/control/v1/operator/support/tickets/${ticket2.id}/diagnostics`);
  const cAll = diagAll.body.consents?.[0];
  t.check('diagnostic ALL : télémétrie et registre servis ensemble',
    diagAll.status === 200 && diagAll.body.consents.length === 1
      && cAll.telemetry.length === 1 && cAll.registry.length === 1,
    `${diagAll.status} ${JSON.stringify(diagAll.body)}`);
  const revokeAll = await sec(`/control/v1/operator/support/diagnostic-consents/${grantAll.body.id}/revoke`, { reason });
  t.check('consentement ALL révoqué', revokeAll.status === 200 && revokeAll.body.status === 'REVOKED',
    `${revokeAll.status} ${code(revokeAll.body)}`);
  const auditViews = psql(database, "select count(*) from cc_audit_event where action = 'SUPPORT_DIAGNOSTIC_VIEWED'");
  t.check('chaque lecture de diagnostic est auditée (≥ 5)', Number(auditViews) >= 5, auditViews);
});

await t.run('interventions : planification, compte rendu, annulation', async () => {
  const badKind = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'PHONE',
    summary: 'Type d’intervention inconnu',
    reason,
  });
  t.check('type d’intervention inconnu → 400 CC.VALIDATION_FAILED',
    badKind.status === 400 && badKind.body.code === 'CC.VALIDATION_FAILED', `${badKind.status} ${code(badKind.body)}`);
  const futureStart = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'REMOTE_SESSION',
    summary: 'Début dans le futur',
    startedAt: new Date(Date.now() + 3600_000).toISOString(),
    reason,
  });
  t.check('début dans le futur → 400 CC.VALIDATION_FAILED',
    futureStart.status === 400 && futureStart.body.code === 'CC.VALIDATION_FAILED', `${futureStart.status} ${code(futureStart.body)}`);
  const wrongInstance = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'REMOTE_SESSION',
    instanceId: state.instance2Id,
    summary: 'Instance hors client du ticket',
    reason,
  });
  t.check('instance hors client du ticket → 400 CC.VALIDATION_FAILED',
    wrongInstance.status === 400 && wrongInstance.body.code === 'CC.VALIDATION_FAILED', `${wrongInstance.status} ${code(wrongInstance.body)}`);

  const idemIntervention = 'idem-intervention-' + randomUUID();
  const start = new Date(Date.now() - 3600_000).toISOString();
  const created = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'REMOTE_SESSION',
    instanceId: state.instanceId,
    summary: 'Session de diagnostic à distance sur le serveur applicatif',
    startedAt: start,
    reason,
  }, { idem: idemIntervention });
  const intervention = created.body;
  t.check('intervention REMOTE_SESSION planifiée',
    created.status === 200 && intervention.status === 'PLANNED' && intervention.kind === 'REMOTE_SESSION'
      && intervention.instanceId === state.instanceId && intervention.ticketId === ticket2.id
      && intervention.ticketNumber === ticket2.number,
    `${created.status} ${code(created.body)}`);
  const replay = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'REMOTE_SESSION',
    instanceId: state.instanceId,
    summary: 'Session de diagnostic à distance sur le serveur applicatif',
    startedAt: start,
    reason,
  }, { idem: idemIntervention });
  t.check('rejeu idempotent de la planification : même intervention',
    replay.status === 200 && replay.body.id === intervention.id, `${replay.status} ${code(replay.body)}`);

  const shortReport = await sec(`/control/v1/operator/support/interventions/${intervention.id}/complete`, {
    report: 'court',
    reason,
  });
  t.check('compte rendu trop court → 400 CC.VALIDATION_FAILED',
    shortReport.status === 400 && shortReport.body.code === 'CC.VALIDATION_FAILED', `${shortReport.status} ${code(shortReport.body)}`);
  const beforeStart = await sec(`/control/v1/operator/support/interventions/${intervention.id}/complete`, {
    report: 'Fin antérieure au début de l’intervention.',
    endedAt: new Date(Date.now() - 7200_000).toISOString(),
    reason,
  });
  t.check('fin avant le début → 400 CC.VALIDATION_FAILED',
    beforeStart.status === 400 && beforeStart.body.code === 'CC.VALIDATION_FAILED', `${beforeStart.status} ${code(beforeStart.body)}`);
  const futureEnd = await sec(`/control/v1/operator/support/interventions/${intervention.id}/complete`, {
    report: 'Fin dans le futur de l’intervention.',
    endedAt: new Date(Date.now() + 3600_000).toISOString(),
    reason,
  });
  t.check('fin dans le futur → 400 CC.VALIDATION_FAILED',
    futureEnd.status === 400 && futureEnd.body.code === 'CC.VALIDATION_FAILED', `${futureEnd.status} ${code(futureEnd.body)}`);
  const end = new Date(Date.now() - 1800_000).toISOString();
  const completed = await sec(`/control/v1/operator/support/interventions/${intervention.id}/complete`, {
    report: 'Service applicatif redémarré, processus de mise à jour bloqué puis libéré.',
    endedAt: end,
    reason,
  });
  t.check('intervention terminée avec compte rendu',
    completed.status === 200 && completed.body.status === 'COMPLETED'
      && completed.body.report === 'Service applicatif redémarré, processus de mise à jour bloqué puis libéré.'
      && completed.body.endedAt !== null && completed.body.completedAt !== null
      && completed.body.completedBy === state.operatorId,
    `${completed.status} ${code(completed.body)}`);
  const completeAgain = await sec(`/control/v1/operator/support/interventions/${intervention.id}/complete`, {
    report: 'Seconde clôture interdite.',
    reason,
  });
  const cancelCompleted = await sec(`/control/v1/operator/support/interventions/${intervention.id}/cancel`, { reason });
  t.check('intervention terminée : seconde clôture et annulation refusées → 409 CC.CONFLICT',
    completeAgain.status === 409 && completeAgain.body.code === 'CC.CONFLICT'
      && cancelCompleted.status === 409 && cancelCompleted.body.code === 'CC.CONFLICT',
    `${completeAgain.status} ${code(completeAgain.body)} | ${cancelCompleted.status} ${code(cancelCompleted.body)}`);

  const guidance = await sec(`/control/v1/operator/support/tickets/${ticket2.id}/interventions`, {
    kind: 'GUIDANCE',
    summary: 'Accompagnement téléphonique pour relance du service',
    reason,
  });
  t.check('seconde intervention GUIDANCE planifiée (sans instance)',
    guidance.status === 200 && guidance.body.status === 'PLANNED' && !guidance.body.instanceId,
    `${guidance.status} ${code(guidance.body)}`);
  const cancelled = await sec(`/control/v1/operator/support/interventions/${guidance.body.id}/cancel`, { reason });
  t.check('intervention annulée avec motif', cancelled.status === 200 && cancelled.body.status === 'CANCELLED'
    && cancelled.body.cancelledReason === reason && cancelled.body.cancelledAt !== null,
    `${cancelled.status} ${code(cancelled.body)}`);
  const cancelAgain = await sec(`/control/v1/operator/support/interventions/${guidance.body.id}/cancel`, { reason });
  const completeCancelled = await sec(`/control/v1/operator/support/interventions/${guidance.body.id}/complete`, {
    report: 'Clôture après annulation interdite.',
    reason,
  });
  t.check('intervention annulée : seconde annulation et clôture refusées → 409 CC.CONFLICT',
    cancelAgain.status === 409 && cancelAgain.body.code === 'CC.CONFLICT'
      && completeCancelled.status === 409 && completeCancelled.body.code === 'CC.CONFLICT',
    `${cancelAgain.status} ${code(cancelAgain.body)} | ${completeCancelled.status} ${code(completeCancelled.body)}`);
});

await t.run('documentation : brouillon, publication, retrait, historique client', async () => {
  const badSlug = await sec('/control/v1/operator/support/articles', {
    slug: 'bad_slug',
    title: 'Titre valide',
    body: 'Contenu de documentation valide.',
    audience: 'INTERNAL',
    reason,
  });
  t.check('slug invalide → 400 CC.VALIDATION_FAILED',
    badSlug.status === 400 && badSlug.body.code === 'CC.VALIDATION_FAILED', `${badSlug.status} ${code(badSlug.body)}`);
  const badAudience = await sec('/control/v1/operator/support/articles', {
    slug: 'audience-invalide',
    title: 'Titre valide',
    body: 'Contenu de documentation valide.',
    audience: 'PUBLIC',
    reason,
  });
  t.check('audience inconnue → 400 CC.VALIDATION_FAILED',
    badAudience.status === 400 && badAudience.body.code === 'CC.VALIDATION_FAILED', `${badAudience.status} ${code(badAudience.body)}`);
  const internal = await sec('/control/v1/operator/support/articles', {
    slug: 'sla-response-guide',
    title: 'Guide interne des délais de réponse SLA',
    body: 'Rappel des engagements de réponse et de résolution par priorité.',
    audience: 'INTERNAL',
    reason,
  });
  t.check('article interne créé DRAFT',
    internal.status === 200 && internal.body.status === 'DRAFT' && internal.body.audience === 'INTERNAL'
      && internal.body.slug === 'sla-response-guide',
    `${internal.status} ${code(internal.body)}`);
  const dupSlug = await sec('/control/v1/operator/support/articles', {
    slug: 'sla-response-guide',
    title: 'Doublon de slug',
    body: 'Contenu de documentation en double.',
    audience: 'INTERNAL',
    reason,
  });
  t.check('slug déjà pris → 409 CC.CONFLICT',
    dupSlug.status === 409 && dupSlug.body.code === 'CC.CONFLICT', `${dupSlug.status} ${code(dupSlug.body)}`);
  const withdrawDraft = await sec(`/control/v1/operator/support/articles/${internal.body.id}/withdraw`, { reason });
  t.check('retrait d’un brouillon refusé → 409 CC.CONFLICT',
    withdrawDraft.status === 409 && withdrawDraft.body.code === 'CC.CONFLICT', `${withdrawDraft.status} ${code(withdrawDraft.body)}`);
  const customerArticle = await sec('/control/v1/operator/support/articles', {
    slug: 'incident-guide',
    title: 'Que faire en cas d’incident ?',
    body: 'Vérifiez l’état du service, puis contactez le support avec le numéro de ticket.',
    audience: 'CUSTOMER',
    reason,
  });
  t.check('article client créé DRAFT', customerArticle.status === 200 && customerArticle.body.status === 'DRAFT',
    `${customerArticle.status} ${code(customerArticle.body)}`);
  const publishedCustomer = await sec(`/control/v1/operator/support/articles/${customerArticle.body.id}/publish`, { reason });
  t.check('article client publié', publishedCustomer.status === 200 && publishedCustomer.body.status === 'PUBLISHED'
    && publishedCustomer.body.publishedAt !== null,
    `${publishedCustomer.status} ${code(publishedCustomer.body)}`);
  const republish = await sec(`/control/v1/operator/support/articles/${customerArticle.body.id}/publish`, { reason });
  t.check('seconde publication → 409 CC.CONFLICT',
    republish.status === 409 && republish.body.code === 'CC.CONFLICT', `${republish.status} ${code(republish.body)}`);

  const history = await admin.get(`/control/v1/operator/support/customers/${state.customerId}/history`);
  const h = history.body;
  t.check('historique client : compteurs, satisfaction, interventions, documentation publiée',
    history.status === 200 && h.customer.id === state.customerId && h.customer.name === 'Client Support'
      && h.ticketsTotal === 3 && h.openTickets === 2 && h.openIncidents === 1 && h.activeConsents === 0
      && h.satisfaction.responses === 1 && h.satisfaction.averageScore === 4
      && h.recentTickets.length === 3 && h.recentInterventions.length === 2
      && h.publishedArticles.length === 1 && h.publishedArticles[0].slug === 'incident-guide',
    `${history.status} ${JSON.stringify({ ...h, recentTickets: h.recentTickets?.length, recentInterventions: h.recentInterventions?.length })}`);
  const history2 = await admin.get(`/control/v1/operator/support/customers/${state.customer2Id}/history`);
  t.check('historique du second client : aucun ticket',
    history2.status === 200 && history2.body.ticketsTotal === 0 && history2.body.recentTickets.length === 0
      && history2.body.recentInterventions.length === 0,
    `${history2.status} ${code(history2.body)}`);
  const unknownHistory = await admin.get(`/control/v1/operator/support/customers/${randomUUID()}/history`);
  t.check('historique client inconnu → 404 CC.NOT_FOUND',
    unknownHistory.status === 404 && unknownHistory.body.code === 'CC.NOT_FOUND', `${unknownHistory.status} ${code(unknownHistory.body)}`);

  const publishedInternal = await sec(`/control/v1/operator/support/articles/${internal.body.id}/publish`, { reason });
  t.check('article interne publié', publishedInternal.status === 200 && publishedInternal.body.status === 'PUBLISHED',
    `${publishedInternal.status} ${code(publishedInternal.body)}`);
  const withdrawn = await sec(`/control/v1/operator/support/articles/${customerArticle.body.id}/withdraw`, { reason });
  t.check('article client retiré avec motif', withdrawn.status === 200 && withdrawn.body.status === 'WITHDRAWN'
    && withdrawn.body.withdrawnReason === reason && withdrawn.body.withdrawnAt !== null,
    `${withdrawn.status} ${code(withdrawn.body)}`);
  const withdrawAgain = await sec(`/control/v1/operator/support/articles/${customerArticle.body.id}/withdraw`, { reason });
  t.check('second retrait → 409 CC.CONFLICT',
    withdrawAgain.status === 409 && withdrawAgain.body.code === 'CC.CONFLICT', `${withdrawAgain.status} ${code(withdrawAgain.body)}`);
  const listCustomer = await admin.get('/control/v1/operator/support/articles?audience=CUSTOMER&status=WITHDRAWN');
  t.check('liste filtrée des articles : article client retiré présent',
    listCustomer.status === 200 && listCustomer.body.items.some((item) => item.id === customerArticle.body.id),
    `${listCustomer.status} ${code(listCustomer.body)}`);
  const badAudienceFilter = await admin.get('/control/v1/operator/support/articles?audience=PUBLIC');
  t.check('filtre audience inconnu → 400 CC.VALIDATION_FAILED',
    badAudienceFilter.status === 400 && badAudienceFilter.body.code === 'CC.VALIDATION_FAILED',
    `${badAudienceFilter.status} ${code(badAudienceFilter.body)}`);
});

await t.run('tableau de bord, incidents après clôture, audit et opérations', async () => {
  const overview = await admin.get('/control/v1/operator/support/overview');
  const o = overview.body;
  const lastMonth = o.monthly?.[o.monthly.length - 1];
  t.check('vue d’ensemble : tickets, priorités, catégories, SLA, satisfaction',
    overview.status === 200 && o.tickets.total === 3 && o.tickets.open === 2 && o.tickets.openIncidents === 1
      && o.tickets.unassigned === 2 && o.tickets.resolvedLast30Days === 1
      && o.tickets.byStatus.OPEN === 2 && o.tickets.byStatus.CLOSED === 1 && o.tickets.byStatus.IN_PROGRESS === 0
      && o.tickets.byPriority.P1 === 2 && o.tickets.byPriority.P2 === 0 && o.tickets.byPriority.P4 === 1
      && o.tickets.byCategory.INCIDENT === 2 && o.tickets.byCategory.QUESTION === 1
      && o.sla.breached === 0 && o.sla.averageFirstResponseSeconds !== null && o.sla.averageResolutionSeconds !== null
      && o.satisfaction.responses === 1 && o.satisfaction.averageScore === 4,
    `${overview.status} ${JSON.stringify({ tickets: o.tickets, sla: o.sla, satisfaction: o.satisfaction })}`);
  t.check('vue d’ensemble : consentements, interventions, articles, tendance mensuelle',
    o.diagnostics.activeConsents === 0 && o.diagnostics.totalConsents === 3
      && o.interventions.total === 2 && o.interventions.byStatus.COMPLETED === 1 && o.interventions.byStatus.CANCELLED === 1
      && o.articles.total === 2 && o.articles.byStatus.PUBLISHED === 1 && o.articles.byStatus.WITHDRAWN === 1
      && o.monthly.length === 6 && lastMonth.month === month
      && lastMonth.created === 3 && lastMonth.resolved === 1 && lastMonth.closed === 1,
    `${overview.status} ${JSON.stringify({ d: o.diagnostics, i: o.interventions, a: o.articles, m: lastMonth })}`);
  const incidents = await admin.get('/control/v1/operator/support/incidents');
  t.check('incidents ouverts après clôture : seul le P1 ouvert reste',
    incidents.status === 200 && incidents.body.items.length === 1 && incidents.body.items[0].id === ticket2.id,
    `${incidents.status} ${code(incidents.body)}`);
  const closedList = await admin.get('/control/v1/operator/support/tickets?status=CLOSED');
  t.check('filtre statut CLOSED : ticket 1 présent',
    closedList.status === 200 && closedList.body.items.some((item) => item.id === ticket1.id),
    `${closedList.status} ${code(closedList.body)}`);

  const counts = psql(database, `
    select
      (select count(*) from cc_operation where operation_type like 'SUPPORT_%') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_TICKET_CREATED') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_DIAGNOSTIC_CONSENT_GRANTED') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_DIAGNOSTIC_CONSENT_REVOKED') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_INTERVENTION_COMPLETED') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_ARTICLE_PUBLISHED') || '|' ||
      (select count(*) from cc_audit_event where action = 'SUPPORT_ARTICLE_WITHDRAWN')
  `);
  const [operations, created, granted, revoked, completed, published, withdrawn] = counts.split('|').map(Number);
  t.check('opérations Support journalisées (≥ 24)', operations >= 24, String(operations));
  t.check('audit Support : créations, consentements, interventions, articles',
    created === 3 && granted === 3 && revoked === 3 && completed === 1 && published === 2 && withdrawn === 1, counts);
});

if (server) {
  server.stop();
}
const ok = t.summary('E2E Support L9.3');
process.exit(ok ? 0 : 1);
