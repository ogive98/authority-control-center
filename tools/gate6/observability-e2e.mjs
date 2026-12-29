// Preuve E2E L15 / CC-ADR-025 (observabilité, canaux d'alerte, support distant) sur base jetable :
// métriques Prometheus à jeton, jauges métier/SLO, webhook signé HMAC avec déduplication et relances,
// alerte de test idempotente, sessions distantes liées abonnement + consentement, vues auditées,
// commandes en liste blanche, révocation du consentement et refus journalisés.
// Usage : node tools/gate6/observability-e2e.mjs
import http from 'node:http';
import { createHmac, randomBytes, randomUUID } from 'node:crypto';
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  openSession,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_L15_DATABASE ?? 'authority_cc_gate6_l15';
const port = 8107;
const portDisabled = 8108;
const email = 'gate6-l15@example.test';
const password = 'Gate6-L15-Password-2026!';
const reason = 'Preuve observabilité L15';
const t = assertions();
const secrets = disposableSecrets();
const scrapeToken = 'gate6-scrape-' + randomBytes(12).toString('hex');
const webhookSecret = 'gate6-webhook-' + randomBytes(16).toString('hex');

const received = [];
let webhookMode = 'fail';
const webhookServer = http.createServer((req, res) => {
  let body = '';
  req.setEncoding('utf8');
  req.on('data', (chunk) => (body += chunk));
  req.on('end', () => {
    received.push({ headers: req.headers, body, mode: webhookMode });
    if (webhookMode === 'ok') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end('{"ok":true}');
    } else {
      res.writeHead(503, { 'Content-Type': 'application/json' });
      res.end('{"ok":false}');
    }
  });
});
await new Promise((resolve) => webhookServer.listen(0, '127.0.0.1', resolve));
const webhookPort = webhookServer.address().port;

const state = {
  base: '',
  totpSecret: '',
  operatorId: '',
  customerId: '',
  instanceId: '',
  installationId: '',
  installation2Id: '',
  customer2Id: '',
  instance2Id: '',
  ticketId: '',
  ticket2Id: '',
  consentTelemetryId: '',
  consentAllId: '',
  consentAll2Id: '',
  sessionId: '',
  commandId: '',
  command2Id: '',
};

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

async function waitFor(fn, timeoutMs = 20_000, intervalMs = 150) {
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

function metricValue(body, name) {
  const match = new RegExp(`^${name}(?:\\{[^}]*\\})?\\s+([-+0-9.eE]+)$`, 'm').exec(body);
  return match ? Number(match[1]) : null;
}

function verifySignature(entry, secret) {
  const signature = entry.headers['x-cc-signature'];
  const timestamp = entry.headers['x-cc-timestamp'];
  if (!signature || !timestamp) {
    return false;
  }
  const expected = 'sha256=' + createHmac('sha256', secret).update(`${timestamp}.${entry.body}`).digest('hex');
  return signature === expected;
}

let server;
const primaryEnv = backendEnv({
  database,
  secrets,
  port,
  extra: {
    CC_AUTH_RATE_LIMIT: '1000',
    CC_METRICS_SCRAPE_TOKEN: scrapeToken,
    CC_ALERT_WEBHOOK_URL: `http://127.0.0.1:${webhookPort}/hook`,
    CC_ALERT_WEBHOOK_SECRET: webhookSecret,
    CC_ALERT_WEBHOOK_TIMEOUT: 'PT2S',
    CC_ALERT_REPEAT_INTERVAL: 'PT1H',
    CC_ALERT_RETRY_DELAY: 'PT1S',
    CC_ALERT_MAX_ATTEMPTS: '20',
    CC_SLO_FLUSH_INTERVAL_MS: '1000',
    CC_SLO_EVALUATE_INTERVAL_MS: '800',
    CC_SLO_EVALUATE_INITIAL_DELAY_MS: '400',
    CC_SLO_NO_DATA_AFTER: 'PT2S',
  },
});

console.log(`Preuve observabilité L15 — base jetable ${database}`);
try {
  recreateDatabase(database);
  applyRoles(database);
  let provisioned;
  await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
    provisioned = provisionOperator({ env: primaryEnv, email, password });
    applyRoles(database);
    state.totpSecret = provisioned.totpSecret;
    const versions = psql(
      database,
      "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
    );
    t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
    const tables = psql(
      database,
      "select count(*) from information_schema.tables where table_name in ('cc_alert_delivery','cc_support_remote_session','cc_support_remote_action')",
    );
    t.check('tables V16 alertes et support distant présentes', tables === '3', tables);
    const eventCheck = psql(
      database,
      "select pg_get_constraintdef(oid) from pg_constraint where conrelid = 'cc_support_ticket_event'::regclass and conname = 'cc_support_ticket_event_event_type_check'",
    );
    t.check(
      'événements de ticket distants autorisés (V16)',
      eventCheck.includes("'REMOTE_SESSION_OPENED'") && eventCheck.includes("'REMOTE_COMMAND_REQUESTED'"),
      eventCheck,
    );
    state.operatorId = psql(database, `select id from cc_operator where email = '${email}'`);
    t.check('opérateur identifié', /^[0-9a-f-]{36}$/.test(state.operatorId), state.operatorId);
  });

  await t.run('démarrage du backend sous cc_app', async () => {
    server = await startBackend({ env: primaryEnv, label: 'backend observabilité' });
    state.base = server.baseUrl;
  });
  const base = server.baseUrl;

  const admin = operatorClient(base);
  const sec = (path, body, { idem = randomUUID(), stepUp = true, csrfToken } = {}) =>
    admin.post(path, body, {
      ...(stepUp === false ? {} : { stepUpCode: totp(state.totpSecret) }),
      ...(idem === null ? {} : { idempotencyKey: idem }),
      ...(csrfToken === undefined ? {} : { csrfToken }),
    });

  await t.run('session opérateur', async () => {
    const login = await admin.login(email, password, { 'X-Forwarded-For': '198.51.100.50' });
    const mfa = await admin.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
    t.check('session opérateur ouverte', mfa.status === 200, `statut ${mfa.status} ${code(mfa.body)}`);
  });

  // ---- Métriques Prometheus ----
  await t.run('point de scrape Prometheus protégé par jeton', async () => {
    const anonymous = await fetch(`${base}/control/v1/metrics/prometheus`);
    t.check('scrape sans jeton → 401', anonymous.status === 401, String(anonymous.status));
    const wrong = await fetch(`${base}/control/v1/metrics/prometheus`, {
      headers: { Authorization: 'Bearer gate6-wrong-token' },
    });
    t.check('scrape mauvais jeton → 401', wrong.status === 401, String(wrong.status));
    const ok = await fetch(`${base}/control/v1/metrics/prometheus`, {
      headers: { Authorization: `Bearer ${scrapeToken}` },
    });
    const text = await ok.text();
    const contentType = ok.headers.get('content-type') ?? '';
    t.check(
      'scrape jeton valide → 200 text/plain version=0.0.4 sans cache',
      ok.status === 200 && /text\/plain/.test(contentType) && /version=0\.0\.4/.test(contentType)
        && (ok.headers.get('cache-control') ?? '').includes('no-store'),
      `${ok.status} ${contentType}`,
    );
    t.check(
      'jauges build, métier et SLO exposées',
      text.includes('cc_build_info{') && text.includes('version=')
        && text.includes('cc_business_customers_active') && text.includes('cc_business_tickets_open')
        && text.includes('cc_business_alert_deliveries_failed')
        && text.includes('cc_slo_availability_percent') && text.includes('cc_slo_requests{')
        && text.includes('endpoint="health"'),
      text.slice(0, 600),
    );
    t.check(
      'aucun secret exposé dans les métriques',
      !text.includes(scrapeToken) && !text.includes(webhookSecret) && !text.includes(password)
        && !text.includes(secrets.mfaKey),
      'secret leak',
    );
  });

  // ---- Données de contexte : clients, instance, installation, licence, abonnement, tickets ----
  await t.run('contexte : client, instance, installation, licence, abonnement, tickets', async () => {
    const customer = await sec('/control/v1/operator/customers', { name: 'Client Observabilité', reason });
    t.check('client principal créé', [200, 201].includes(customer.status), `${customer.status} ${code(customer.body)}`);
    state.customerId = customer.body.id;
    const instance = await sec('/control/v1/operator/instances', {
      customerId: state.customerId, name: 'Instance Observabilité', editionCode: 'pro', environment: 'production', reason,
    });
    t.check('instance principale créée', [200, 201].includes(instance.status), `${instance.status} ${code(instance.body)}`);
    state.instanceId = instance.body.id;
    const token = await sec(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
    const keys = agentKeys();
    const enrolled = await enroll(base, token.body.token, keys);
    state.installationId = enrolled.body.installationId;
    t.check('installation principale enrôlée', [200, 201].includes(enrolled.status) && Boolean(state.installationId),
      `${enrolled.status} ${code(enrolled.body)}`);
    psql(database, `
      insert into cc_installation_telemetry
        (installation_id, instance_id, app_version, health, components, metrics, collected_at, received_at, clock_skew_ms)
      values
        ('${state.installationId}', '${state.instanceId}', '1.0.15', 'OK', '[{"name":"core","status":"OK"}]'::jsonb,
         '{"activeUsers":3}'::jsonb, now() - interval '5 minutes', now() - interval '4 minutes', 120);
      insert into cc_installation_registry (installation_id, instance_id, collected_at, received_at)
      values ('${state.installationId}', '${state.instanceId}', now() - interval '5 minutes', now() - interval '4 minutes');
      insert into cc_installation_component (installation_id, component_key, version)
      values ('${state.installationId}', 'core', '1.0.15'), ('${state.installationId}', 'portal', '1.0.15');
    `);
    const license = await sec('/control/v1/operator/licenses', {
      instanceId: state.instanceId,
      plan: 'pro',
      expiresAt: new Date(Date.now() + 30 * 86_400_000).toISOString(),
      graceDays: 0,
      reason,
    });
    t.check('licence émise', [200, 201].includes(license.status), `${license.status} ${code(license.body)}`);

    const plan = await sec('/control/v1/operator/billing/plans', {
      code: 'pro-l15',
      name: 'AUTHORITY PRO L15',
      editionCode: 'pro',
      currency: 'EUR',
      interval: 'MONTHLY',
      unitAmountMinor: 4900,
      taxRateBp: 2000,
      reason,
    });
    t.check('plan PRO créé', [200, 201].includes(plan.status), `${plan.status} ${code(plan.body)}`);
    const subscription = await sec('/control/v1/operator/billing/subscriptions', {
      customerId: state.customerId,
      planId: plan.body.id,
      quantity: 1,
      reason,
    });
    t.check('abonnement actif créé', [200, 201].includes(subscription.status) && subscription.body.status === 'ACTIVE',
      `${subscription.status} ${code(subscription.body)}`);

    const ticket = await sec('/control/v1/operator/support/tickets', {
      customerId: state.customerId,
      instanceId: state.instanceId,
      subject: 'Session distante de diagnostic',
      description: 'Le support doit inspecter une instance sous consentement du client.',
      category: 'INCIDENT',
      priority: 'P2',
      reason,
    });
    state.ticketId = ticket.body.ticket?.id;
    t.check('ticket principal créé', ticket.status === 200 && Boolean(state.ticketId),
      `${ticket.status} ${code(ticket.body)}`);

    const customer2 = await sec('/control/v1/operator/customers', { name: 'Client Sans Abonnement', reason });
    state.customer2Id = customer2.body.id;
    const instance2 = await sec('/control/v1/operator/instances', {
      customerId: state.customer2Id, name: 'Instance Sans Abonnement', editionCode: 'standard', environment: 'production', reason,
    });
    state.instance2Id = instance2.body.id;
    const token2 = await sec(`/control/v1/operator/instances/${state.instance2Id}/enrollment-tokens`, { reason });
    const enrolled2 = await enroll(base, token2.body.token, agentKeys());
    state.installation2Id = enrolled2.body.installationId;
    t.check('second client, instance et installation créés',
      [200, 201].includes(instance2.status) && Boolean(state.installation2Id),
      `${instance2.status} ${code(instance2.body)} / ${enrolled2.status}`);
    const ticket2 = await sec('/control/v1/operator/support/tickets', {
      customerId: state.customer2Id,
      instanceId: state.instance2Id,
      subject: 'Demande sans abonnement',
      description: 'Ce client ne dispose d’aucun abonnement actif.',
      category: 'REQUEST',
      priority: 'P3',
      reason,
    });
    state.ticket2Id = ticket2.body.ticket?.id;
    t.check('ticket secondaire créé', ticket2.status === 200 && Boolean(state.ticket2Id),
      `${ticket2.status} ${code(ticket2.body)}`);
  });

  await t.run('jauges métier reflètent les données créées', async () => {
    const response = await fetch(`${base}/control/v1/metrics/prometheus`, {
      headers: { Authorization: `Bearer ${scrapeToken}` },
    });
    const text = await response.text();
    t.check(
      'jauges clients/instances/installations/licences/abonnements/tickets',
      metricValue(text, 'cc_business_customers_active') === 2
        && metricValue(text, 'cc_business_instances_active') === 2
        && metricValue(text, 'cc_business_installations_active') === 2
        && metricValue(text, 'cc_business_licenses_issued') === 1
        && metricValue(text, 'cc_business_subscriptions_active') === 1
        && metricValue(text, 'cc_business_tickets_open') === 2,
      text.split('\n').filter((line) => line.startsWith('cc_business_')).join(' | '),
    );
  });

  // ---- Canaux d'alerte, webhook signé, relances et déduplication ----
  await t.run('canaux d’alerte exposés', async () => {
    const anonymous = await fetch(`${base}/control/v1/operator/alerts/channels`);
    t.check('canaux sans session → 401', anonymous.status === 401, String(anonymous.status));
    const channels = await admin.get('/control/v1/operator/alerts/channels');
    const webhook = channels.body.channels?.find((c) => c.key === 'WEBHOOK');
    const logChannel = channels.body.channels?.find((c) => c.key === 'LOG');
    t.check(
      'canaux LOG et WEBHOOK configurés, cadence exposée',
      channels.status === 200 && logChannel?.configured === true && webhook?.configured === true
        && channels.body.repeatIntervalSeconds === 3600 && channels.body.retryDelaySeconds === 1
        && channels.body.maxAttempts === 20,
      `${channels.status} ${JSON.stringify(channels.body)}`,
    );
  });

  await t.run('webhook signé : échec, relance, succès, déduplication', async () => {
    const failed = await waitFor(async () => {
      const page = await admin.get('/control/v1/operator/alerts/deliveries?limit=100');
      const items = page.body.items ?? [];
      return items.find((d) => d.alertCode === 'SLO_NO_DATA' && d.status === 'FAILED') ? items : null;
    });
    t.check('échec webhook journalisé (SLO_NO_DATA FAILED)', Boolean(failed) && failed.some((d) => d.alertCode === 'SLO_NO_DATA' && d.status === 'FAILED' && d.httpStatus === 503),
      JSON.stringify(failed?.find((d) => d.alertCode === 'SLO_NO_DATA') ?? null));
    const failedCount = failed?.filter((d) => d.alertCode === 'SLO_NO_DATA' && d.status === 'FAILED').length ?? 0;
    webhookMode = 'ok';
    const sent = await waitFor(async () => {
      const page = await admin.get('/control/v1/operator/alerts/deliveries?limit=100');
      return (page.body.items ?? []).find((d) => d.alertCode === 'SLO_NO_DATA' && d.status === 'SENT');
    });
    t.check(
      'relance après échec puis succès (tentative > 1)',
      Boolean(sent) && sent.attempt >= 2 && sent.httpStatus === 200 && sent.durationMs >= 0,
      JSON.stringify(sent ?? null),
    );
    t.check(
      'échecs antérieurs conservés dans l’historique',
      failedCount >= 1 && Boolean(failed) && failed.some((d) => d.attempt >= 1 && d.status === 'FAILED'),
      `failed=${failedCount}`,
    );
    const sloRequests = received.filter((entry) => {
      try {
        return JSON.parse(entry.body).code === 'SLO_NO_DATA';
      } catch {
        return false;
      }
    });
    const last = sloRequests[sloRequests.length - 1];
    const payload = last ? JSON.parse(last.body) : {};
    t.check(
      'payload webhook versionné et complet',
      payload.version === 1 && payload.source === 'authority-control-center'
        && payload.code === 'SLO_NO_DATA' && payload.severity === 'WARN'
        && payload.subjectType === 'SLO' && payload.subjectId === 'health'
        && typeof payload.subjectLabel === 'string' && typeof payload.message === 'string'
        && typeof payload.observedAt === 'string',
      JSON.stringify(payload),
    );
    t.check(
      'signature HMAC-SHA256 et en-têtes vérifiés pour chaque appel',
      received.length >= 2 && received.every((entry) => verifySignature(entry, webhookSecret)
        && /^[0-9a-f-]{36}$/.test(entry.headers['x-cc-alert-id'] ?? '')
        && /^\d+$/.test(entry.headers['x-cc-timestamp'] ?? '')),
      `requêtes=${received.length}`,
    );
    const beforeCount = (await admin.get('/control/v1/operator/alerts/deliveries?limit=100')).body.items
      .filter((d) => d.alertCode === 'SLO_NO_DATA').length;
    await sleep(2500);
    const afterPage = await admin.get('/control/v1/operator/alerts/deliveries?limit=100');
    const sloRows = afterPage.body.items.filter((d) => d.alertCode === 'SLO_NO_DATA');
    t.check(
      'déduplication : aucune nouvelle livraison SLO_NO_DATA dans l’intervalle de répétition',
      sloRows.length === beforeCount && sloRows.filter((d) => d.status === 'SENT').length === 1,
      `avant=${beforeCount} après=${sloRows.length} sent=${sloRows.filter((d) => d.status === 'SENT').length}`,
    );
  });

  await t.run('alerte de test : garde-fous et idempotence', async () => {
    const body = { reason: 'Test manuel du canal webhook' };
    const noIdem = await sec('/control/v1/operator/alerts/test', body, { idem: null });
    t.check('test sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
      noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noIdem.status} ${code(noIdem.body)}`);
    const noStep = await sec('/control/v1/operator/alerts/test', body, { stepUp: false });
    t.check('test sans step-up → 403 CC.STEP_UP_REQUIRED',
      noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
    const noCsrf = await sec('/control/v1/operator/alerts/test', body, { csrfToken: null });
    t.check('test sans CSRF → 403 CC.CSRF_INVALID',
      noCsrf.status === 403 && noCsrf.body.code === 'CC.CSRF_INVALID', `${noCsrf.status} ${code(noCsrf.body)}`);
    const idemKey = 'idem-alert-test-' + randomUUID();
    const ok = await sec('/control/v1/operator/alerts/test', body, { idem: idemKey });
    t.check(
      'test valide → livraison SENT alerte ALERT_TEST INFO',
      ok.status === 200 && ok.body.channel === 'WEBHOOK' && ok.body.alertCode === 'ALERT_TEST'
        && ok.body.severity === 'INFO' && ok.body.attempt === 1 && ok.body.status === 'SENT'
        && ok.body.httpStatus === 200,
      `${ok.status} ${JSON.stringify(ok.body)}`,
    );
    const replay = await sec('/control/v1/operator/alerts/test', body, { idem: idemKey });
    t.check('rejeu idempotent : même livraison', replay.status === 200 && replay.body.id === ok.body.id,
      `${replay.status} ${JSON.stringify(replay.body)}`);
    const testRequest = received.map((entry) => {
      try {
        return JSON.parse(entry.body);
      } catch {
        return {};
      }
    }).filter((payload) => payload.code === 'ALERT_TEST');
    t.check('webhook ALERT_TEST reçu et signé',
      testRequest.length === 1 && testRequest[0].severity === 'INFO'
        && verifySignature(received[received.length - 1], webhookSecret),
      JSON.stringify(testRequest));
    const opCount = psql(database, "select count(*) from cc_operation where operation_type = 'ALERT_TEST_SEND'");
    const auditCount = psql(database, "select count(*) from cc_audit_event where action = 'ALERT_TEST_SENT'");
    t.check('opération ALERT_TEST_SEND et audit ALERT_TEST_SENT uniques',
      opCount === '1' && auditCount === '1', `op=${opCount} audit=${auditCount}`);
    const deliveries = await admin.get('/control/v1/operator/alerts/deliveries?limit=100');
    t.check('livraison de test visible dans l’historique',
      deliveries.status === 200 && deliveries.body.items.some((d) => d.id === ok.body.id && d.status === 'SENT'),
      `${deliveries.status}`);
    const scrape = await fetch(`${base}/control/v1/metrics/prometheus`, {
      headers: { Authorization: `Bearer ${scrapeToken}` },
    }).then((r) => r.text());
    t.check('jauge des livraisons en échec ≥ 1',
      (metricValue(scrape, 'cc_business_alert_deliveries_failed') ?? 0) >= 1,
      String(metricValue(scrape, 'cc_business_alert_deliveries_failed')));
  });

  // ---- Support distant : consentements, abonnement, session ----
  const consentUntil = new Date(Date.now() + 3 * 3600_000).toISOString();
  await t.run('consentements de diagnostic (TELEMETRY puis ALL)', async () => {
    const telemetryTicket = await sec('/control/v1/operator/support/tickets', {
      customerId: state.customerId,
      instanceId: state.instanceId,
      subject: 'Consentement limité à la télémétrie',
      description: 'Ce ticket ne porte qu’un consentement TELEMETRY, insuffisant pour le support distant.',
      category: 'REQUEST',
      priority: 'P3',
      reason,
    });
    state.ticketTelemetryId = telemetryTicket.body.ticket?.id;
    t.check('ticket TELEMETRY créé', telemetryTicket.status === 200 && Boolean(state.ticketTelemetryId),
      `${telemetryTicket.status} ${code(telemetryTicket.body)}`);
    const telemetry = await sec(`/control/v1/operator/support/tickets/${state.ticketTelemetryId}/diagnostic-consents`, {
      instanceId: state.instanceId, scope: 'TELEMETRY', validUntil: consentUntil, reason,
    });
    state.consentTelemetryId = telemetry.body.id;
    t.check('consentement TELEMETRY accordé', telemetry.status === 200 && telemetry.body.scope === 'TELEMETRY',
      `${telemetry.status} ${code(telemetry.body)}`);
    const all = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/diagnostic-consents`, {
      instanceId: state.instanceId, scope: 'ALL', validUntil: consentUntil, reason,
    });
    state.consentAllId = all.body.id;
    t.check('consentement ALL accordé', all.status === 200 && all.body.scope === 'ALL' && all.body.active === true,
      `${all.status} ${code(all.body)}`);
    const all2 = await sec(`/control/v1/operator/support/tickets/${state.ticket2Id}/diagnostic-consents`, {
      instanceId: state.instance2Id, scope: 'ALL', validUntil: consentUntil, reason,
    });
    state.consentAll2Id = all2.body.id;
    t.check('consentement ALL accordé sur ticket sans abonnement',
      all2.status === 200 && all2.body.scope === 'ALL', `${all2.status} ${code(all2.body)}`);
  });

  await t.run('ouverture de session distante : préconditions', async () => {
    const url = `/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`;
    const noIdem = await sec(url, { consentId: state.consentAllId, reason }, { idem: null });
    t.check('ouverture sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
      noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noIdem.status} ${code(noIdem.body)}`);
    const noStep = await sec(url, { consentId: state.consentAllId, reason }, { stepUp: false });
    t.check('ouverture sans step-up → 403 CC.STEP_UP_REQUIRED',
      noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
    const noCsrf = await sec(url, { consentId: state.consentAllId, reason }, { csrfToken: null });
    t.check('ouverture sans CSRF → 403 CC.CSRF_INVALID',
      noCsrf.status === 403 && noCsrf.body.code === 'CC.CSRF_INVALID', `${noCsrf.status} ${code(noCsrf.body)}`);
    const telemetry = await sec(`/control/v1/operator/support/tickets/${state.ticketTelemetryId}/remote-sessions`, {
      consentId: state.consentTelemetryId, reason,
    });
    t.check('consentement TELEMETRY insuffisant → 409 CC.REMOTE_CONSENT_REQUIRED',
      telemetry.status === 409 && telemetry.body.code === 'CC.REMOTE_CONSENT_REQUIRED',
      `${telemetry.status} ${code(telemetry.body)}`);
    const unknownConsent = await sec(url, { consentId: randomUUID(), reason });
    t.check('consentement inconnu → 404 CC.NOT_FOUND',
      unknownConsent.status === 404 && unknownConsent.body.code === 'CC.NOT_FOUND',
      `${unknownConsent.status} ${code(unknownConsent.body)}`);
    const noSub = await sec(`/control/v1/operator/support/tickets/${state.ticket2Id}/remote-sessions`, {
      consentId: state.consentAll2Id, reason,
    });
    t.check('sans abonnement actif → 409 CC.REMOTE_SUBSCRIPTION_REQUIRED',
      noSub.status === 409 && noSub.body.code === 'CC.REMOTE_SUBSCRIPTION_REQUIRED',
      `${noSub.status} ${code(noSub.body)}`);
  });

  const idemOpen = 'idem-remote-open-' + randomUUID();
  await t.run('ouverture de session distante valide et rejeu', async () => {
    const open = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`, {
      consentId: state.consentAllId, reason,
    }, { idem: idemOpen });
    const session = open.body.session;
    state.sessionId = session?.id;
    t.check(
      'session ACTIVE avec abonnement, consentement et expiration bornée',
      open.status === 200 && session?.status === 'ACTIVE' && session?.active === true
        && session?.subscriptionId && session?.planCode === 'pro-l15' && session?.consentId === state.consentAllId
        && Date.parse(session?.expiresAt) <= Date.parse(consentUntil)
        && Date.parse(session?.expiresAt) > Date.parse(session?.openedAt),
      `${open.status} ${JSON.stringify(open.body)}`,
    );
    const replay = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`, {
      consentId: state.consentAllId, reason,
    }, { idem: idemOpen });
    t.check('rejeu idempotent : même session', replay.status === 200 && replay.body.session?.id === state.sessionId,
      `${replay.status} ${code(replay.body)}`);
    const duplicate = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`, {
      consentId: state.consentAllId, reason,
    });
    t.check('seconde session active refusée → 409 CC.CONFLICT',
      duplicate.status === 409 && duplicate.body.code === 'CC.CONFLICT', `${duplicate.status} ${code(duplicate.body)}`);
    const list = await admin.get(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`);
    t.check('liste des sessions du ticket', list.status === 200 && list.body.items.length === 1
      && list.body.items[0].id === state.sessionId, `${list.status} ${code(list.body)}`);
    const detail = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}`);
    t.check('détail de session accessible en lecture', detail.status === 200 && detail.body.session.id === state.sessionId,
      `${detail.status} ${code(detail.body)}`);
    const psqlChecks = psql(database, `
      select (select count(*) from cc_operation where operation_type = 'SUPPORT_REMOTE_SESSION_OPEN') || '/' ||
             (select count(*) from cc_audit_event where action = 'SUPPORT_REMOTE_SESSION_OPENED') || '/' ||
             (select count(*) from cc_support_ticket_event where ticket_id = '${state.ticketId}' and event_type = 'REMOTE_SESSION_OPENED')
    `);
    t.check('opération, audit et événement d’ouverture uniques', psqlChecks === '1/1/1', psqlChecks);
  });

  await t.run('vues distantes auditées : TELEMETRY, REGISTRY, COMMANDS, LICENSE', async () => {
    const basePath = `/control/v1/operator/support/remote-sessions/${state.sessionId}/views`;
    const bad = await admin.get(`${basePath}/UNKNOWN`);
    t.check('vue inconnue → 400 CC.VALIDATION_FAILED', bad.status === 400 && bad.body.code === 'CC.VALIDATION_FAILED',
      `${bad.status} ${code(bad.body)}`);
    const telemetry = await admin.get(`${basePath}/TELEMETRY`);
    t.check('vue TELEMETRY : télémétrie existante servie',
      telemetry.status === 200 && telemetry.body.kind === 'TELEMETRY' && Array.isArray(telemetry.body.data)
        && telemetry.body.data.length === 1 && telemetry.body.data[0].appVersion === '1.0.15'
        && telemetry.body.data[0].health === 'OK' && telemetry.body.data[0].metrics.activeUsers === 3,
      `${telemetry.status} ${code(telemetry.body)}`);
    const registry = await admin.get(`${basePath}/REGISTRY`);
    t.check('vue REGISTRY : composants déclarés servis',
      registry.status === 200 && registry.body.kind === 'REGISTRY'
        && registry.body.data?.[0]?.components?.length === 2,
      `${registry.status} ${code(registry.body)}`);
    const commandsBefore = await admin.get(`${basePath}/COMMANDS`);
    t.check('vue COMMANDS accessible (vide avant commandes)',
      commandsBefore.status === 200 && commandsBefore.body.kind === 'COMMANDS' && Array.isArray(commandsBefore.body.data),
      `${commandsBefore.status} ${code(commandsBefore.body)}`);
    const license = await admin.get(`${basePath}/LICENSE`);
    const licenseRow = license.body.data?.[0];
    t.check('vue LICENSE : dernière licence de l’instance',
      license.status === 200 && license.body.kind === 'LICENSE' && Array.isArray(license.body.data)
        && license.body.data.length === 1 && licenseRow?.editionCode === 'pro' && licenseRow?.status === 'ISSUED',
      `${license.status} ${code(license.body)}`);
    const actions = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}`);
    const allowed = actions.body.actions.filter((a) => a.outcome === 'ALLOWED').map((a) => a.actionType).sort();
    t.check('actions ALLOWED journalisées (COMMANDS, LICENSE, REGISTRY, TELEMETRY)',
      JSON.stringify(allowed) === JSON.stringify(['VIEW_COMMANDS', 'VIEW_LICENSE', 'VIEW_REGISTRY', 'VIEW_TELEMETRY']),
      JSON.stringify(allowed));
    const auditCount = psql(database, `select count(*) from cc_audit_event where action = 'SUPPORT_REMOTE_VIEWED' and target_id = '${state.sessionId}'`);
    t.check('audit SUPPORT_REMOTE_VIEWED par vue (4)', auditCount === '4', auditCount);
  });

  await t.run('commandes distantes : garde-fous, liste blanche, idempotence', async () => {
    const url = `/control/v1/operator/support/remote-sessions/${state.sessionId}/commands`;
    const body = { installationId: state.installationId, commandType: 'HEALTH_CHECK', reason };
    const noIdem = await sec(url, body, { idem: null });
    t.check('commande sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
      noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noIdem.status} ${code(noIdem.body)}`);
    const noStep = await sec(url, body, { stepUp: false });
    t.check('commande sans step-up → 403 CC.STEP_UP_REQUIRED',
      noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
    const otherInstance = await sec(url, { ...body, installationId: state.installation2Id });
    t.check('installation hors instance de la session → 400 CC.VALIDATION_FAILED',
      otherInstance.status === 400 && otherInstance.body.code === 'CC.VALIDATION_FAILED',
      `${otherInstance.status} ${code(otherInstance.body)}`);
    const unknownInstall = await sec(url, { ...body, installationId: randomUUID() });
    t.check('installation inconnue → 404 CC.NOT_FOUND',
      unknownInstall.status === 404 && unknownInstall.body.code === 'CC.NOT_FOUND',
      `${unknownInstall.status} ${code(unknownInstall.body)}`);
    const forbiddenType = await sec(url, { ...body, commandType: 'DROP_DATABASE' });
    t.check('type de commande hors liste blanche → 400 CC.VALIDATION_FAILED',
      forbiddenType.status === 400 && forbiddenType.body.code === 'CC.VALIDATION_FAILED',
      `${forbiddenType.status} ${code(forbiddenType.body)}`);
    const idemCommand = 'idem-remote-cmd-' + randomUUID();
    const issued = await sec(url, body, { idem: idemCommand });
    state.commandId = issued.body.commandId;
    t.check(
      'commande HEALTH_CHECK émise ISSUED',
      issued.status === 200 && issued.body.commandType === 'HEALTH_CHECK' && issued.body.status === 'ISSUED'
        && issued.body.sessionId === state.sessionId && issued.body.installationId === state.installationId
        && /^[0-9a-f-]{36}$/.test(issued.body.commandId ?? '') && /^[0-9a-f-]{36}$/.test(issued.body.actionId ?? ''),
      `${issued.status} ${JSON.stringify(issued.body)}`,
    );
    const replay = await sec(url, body, { idem: idemCommand });
    t.check('rejeu idempotent : même commande et même action',
      replay.status === 200 && replay.body.commandId === issued.body.commandId && replay.body.actionId === issued.body.actionId,
      `${replay.status} ${code(replay.body)}`);
    const second = await sec(url, {
      installationId: state.installationId,
      commandType: 'COLLECT_TELEMETRY',
      parameters: { includeMetrics: true },
      reason,
    });
    state.command2Id = second.body.commandId;
    t.check('commande COLLECT_TELEMETRY avec paramètres émise',
      second.status === 200 && second.body.commandType === 'COLLECT_TELEMETRY' && second.body.status === 'ISSUED',
      `${second.status} ${code(second.body)}`);
    const commandsView = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}/views/COMMANDS`);
    t.check('vue COMMANDS liste les deux commandes de l’instance',
      commandsView.status === 200 && commandsView.body.data.length === 2
        && commandsView.body.data.some((c) => c.id === state.commandId && c.commandType === 'HEALTH_CHECK')
        && commandsView.body.data.some((c) => c.id === state.command2Id && c.commandType === 'COLLECT_TELEMETRY'),
      `${commandsView.status} ${code(commandsView.body)}`);
    const detail = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}`);
    const commands = detail.body.actions.filter((a) => a.actionType === 'REQUEST_COMMAND' && a.outcome === 'ALLOWED');
    t.check('actions REQUEST_COMMAND ALLOWED liées aux commandes',
      commands.length === 2 && commands.every((a) => Boolean(a.commandId)), JSON.stringify(commands));
    const counts = psql(database, `
      select (select count(*) from cc_operation where operation_type = 'SUPPORT_REMOTE_COMMAND') || '/' ||
             (select count(*) from cc_operation where operation_type = 'COMMAND_ISSUE') || '/' ||
             (select count(*) from cc_audit_event where action = 'SUPPORT_REMOTE_COMMAND_REQUESTED') || '/' ||
             (select count(*) from cc_support_ticket_event where ticket_id = '${state.ticketId}' and event_type = 'REMOTE_COMMAND_REQUESTED')
    `);
    t.check('opérations, audits et événements de commandes journalisés', counts === '2/2/2/2', counts);
  });

  await t.run('révocation du consentement : session clôturée et accès refusé', async () => {
    const revoke = await sec(`/control/v1/operator/support/diagnostic-consents/${state.consentAllId}/revoke`, { reason });
    t.check('consentement ALL révoqué', revoke.status === 200 && revoke.body.status === 'REVOKED'
      && revoke.body.active === false, `${revoke.status} ${code(revoke.body)}`);
    const detail = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}`);
    t.check('session automatiquement REVOKED',
      detail.status === 200 && detail.body.session.status === 'REVOKED' && detail.body.session.active === false
        && detail.body.session.endedReason === 'Consent revoked',
      `${detail.status} ${code(detail.body)}`);
    const view = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}/views/TELEMETRY`);
    t.check('vue après révocation → 409 CC.REMOTE_SESSION_INACTIVE',
      view.status === 409 && view.body.code === 'CC.REMOTE_SESSION_INACTIVE', `${view.status} ${code(view.body)}`);
    const fresh = await admin.get(`/control/v1/operator/support/remote-sessions/${state.sessionId}`);
    const denied = fresh.body.actions.filter((a) => a.outcome === 'DENIED');
    t.check('refus journalisé DENIED CC.REMOTE_SESSION_INACTIVE',
      denied.length === 1 && denied[0].actionType === 'VIEW_TELEMETRY'
        && denied[0].denialCode === 'CC.REMOTE_SESSION_INACTIVE',
      JSON.stringify(denied));
    const audit = psql(database, `
      select (select count(*) from cc_audit_event where action = 'SUPPORT_REMOTE_DENIED' and target_id = '${state.sessionId}') || '/' ||
             (select count(*) from cc_support_ticket_event where ticket_id = '${state.ticketId}' and event_type = 'REMOTE_SESSION_REVOKED')
    `);
    t.check('audit du refus et événement de révocation par consentement', audit === '1/1', audit);
  });

  await t.run('fin et révocation manuelles de session', async () => {
    const consent = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/diagnostic-consents`, {
      instanceId: state.instanceId, scope: 'ALL', validUntil: consentUntil, reason,
    });
    state.consentAllId = consent.body.id;
    const open = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`, {
      consentId: consent.body.id, reason,
    });
    const sessionId = open.body.session?.id;
    t.check('nouvelle session ouverte sur nouveau consentement', open.status === 200 && open.body.session?.status === 'ACTIVE',
      `${open.status} ${code(open.body)}`);
    const endUrl = `/control/v1/operator/support/remote-sessions/${sessionId}/end`;
    const noIdem = await sec(endUrl, { reason }, { idem: null });
    t.check('fin sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
      noIdem.status === 400 && noIdem.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${noIdem.status} ${code(noIdem.body)}`);
    const noStep = await sec(endUrl, { reason }, { stepUp: false });
    t.check('fin sans step-up → 403 CC.STEP_UP_REQUIRED',
      noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
    const idemEnd = 'idem-remote-end-' + randomUUID();
    const ended = await sec(endUrl, { reason }, { idem: idemEnd });
    t.check('session terminée ENDED', ended.status === 200 && ended.body.session.status === 'ENDED'
      && ended.body.session.active === false && ended.body.session.endedBy === state.operatorId,
      `${ended.status} ${code(ended.body)}`);
    const replay = await sec(endUrl, { reason }, { idem: idemEnd });
    t.check('rejeu idempotent de la fin', replay.status === 200 && replay.body.session.id === sessionId
      && replay.body.session.status === 'ENDED', `${replay.status} ${code(replay.body)}`);
    const again = await sec(endUrl, { reason });
    t.check('seconde fin → 409 CC.CONFLICT', again.status === 409 && again.body.code === 'CC.CONFLICT',
      `${again.status} ${code(again.body)}`);
    const view = await admin.get(`/control/v1/operator/support/remote-sessions/${sessionId}/views/LICENSE`);
    t.check('vue sur session ENDED → 409 CC.REMOTE_SESSION_INACTIVE',
      view.status === 409 && view.body.code === 'CC.REMOTE_SESSION_INACTIVE', `${view.status} ${code(view.body)}`);

    const open2 = await sec(`/control/v1/operator/support/tickets/${state.ticketId}/remote-sessions`, {
      consentId: consent.body.id, reason,
    });
    const session2 = open2.body.session?.id;
    t.check('session rouverte pour révocation manuelle', open2.status === 200 && open2.body.session?.status === 'ACTIVE',
      `${open2.status} ${code(open2.body)}`);
    const idemRevoke = 'idem-remote-revoke-' + randomUUID();
    const revoked = await sec(`/control/v1/operator/support/remote-sessions/${session2}/revoke`, { reason }, { idem: idemRevoke });
    t.check('session révoquée REVOKED', revoked.status === 200 && revoked.body.session.status === 'REVOKED'
      && revoked.body.session.active === false && revoked.body.session.endedReason === reason,
      `${revoked.status} ${code(revoked.body)}`);
    const replayRevoke = await sec(`/control/v1/operator/support/remote-sessions/${session2}/revoke`, { reason }, { idem: idemRevoke });
    t.check('rejeu idempotent de la révocation', replayRevoke.status === 200 && replayRevoke.body.session.id === session2
      && replayRevoke.body.session.status === 'REVOKED', `${replayRevoke.status} ${code(replayRevoke.body)}`);
    const ticket = await admin.get(`/control/v1/operator/support/tickets/${state.ticketId}`);
    const eventTypes = ticket.body.events.map((e) => e.eventType);
    t.check('journal du ticket : ouvertures, vues indirectes, commandes, fins et révocations',
      eventTypes.includes('REMOTE_SESSION_OPENED') && eventTypes.includes('REMOTE_COMMAND_REQUESTED')
        && eventTypes.includes('REMOTE_SESSION_ENDED') && eventTypes.includes('REMOTE_SESSION_REVOKED'),
      JSON.stringify(eventTypes));
    const ops = psql(database, `
      select (select count(*) from cc_operation where operation_type = 'SUPPORT_REMOTE_SESSION_END') || '/' ||
             (select count(*) from cc_operation where operation_type = 'SUPPORT_REMOTE_SESSION_REVOKE')
    `);
    t.check('opérations de fin et révocation uniques', ops === '1/1', ops);
  });

  // ---- Endpoint et canal désactivés (jeton vide, webhook vide) ----
  await t.run('configuration désactivée : scrape 404 et test d’alerte 409', async () => {
    server.stop();
    await sleep(500);
    const disabledEnv = backendEnv({
      database,
      secrets,
      port: portDisabled,
      extra: {
        CC_AUTH_RATE_LIMIT: '1000',
        CC_METRICS_SCRAPE_TOKEN: '',
        CC_ALERT_WEBHOOK_URL: '',
      },
    });
    server = await startBackend({ env: disabledEnv, label: 'backend observabilité désactivé' });
    const baseUrl = server.baseUrl;
    const scrape = await fetch(`${baseUrl}/control/v1/metrics/prometheus`, {
      headers: { Authorization: 'Bearer anything' },
    });
    t.check('scrape sans jeton configuré → 404 CC.NOT_FOUND', scrape.status === 404, String(scrape.status));
    const logged = await openSession(baseUrl, email, password, state.totpSecret, { 'X-Forwarded-For': '198.51.100.51' });
    const channels = await logged.get('/control/v1/operator/alerts/channels');
    const webhook = channels.body.channels?.find((c) => c.key === 'WEBHOOK');
    t.check('canal WEBHOOK non configuré exposé', channels.status === 200 && webhook?.configured === false,
      `${channels.status} ${JSON.stringify(channels.body)}`);
    const test = await logged.post('/control/v1/operator/alerts/test', { reason }, {
      stepUpCode: totp(state.totpSecret), idempotencyKey: 'idem-disabled-' + randomUUID(),
    });
    t.check('test d’alerte sans canal externe → 409 CC.CONFLICT',
      test.status === 409 && test.body.code === 'CC.CONFLICT', `${test.status} ${code(test.body)}`);
  });
} catch (error) {
  t.check('exécution du scénario', false, error?.stack ?? String(error));
} finally {
  server?.stop();
  webhookServer.close();
}

const ok = t.summary('Preuve observabilité L15');
process.exit(ok ? 0 : 1);
