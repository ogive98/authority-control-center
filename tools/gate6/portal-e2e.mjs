// Test de bout en bout L13 : portail public, inscription client, catalogue, Stripe Checkout
// (serveur Stripe simulé), webhook signé idempotent, provisioning transactionnel, virement manuel
// confirmé par un opérateur, espace client et jetons d'enrôlement. Base jetable obligatoire.
// Usage : node tools/gate6/portal-e2e.mjs
import { createHmac, randomUUID } from 'node:crypto';
import http from 'node:http';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  operatorClient,
  provisionOperator,
  psql,
  recreateDatabase,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_PORTAL_DATABASE ?? 'authority_cc_gate6_portal';
const email = 'portal-e2e@example.test';
const password = 'Portal-E2E-Password-2026!';
const reason = 'Test portail L13';
const webhookSecret = 'whsec_gate6_portal_secret';

const t = assertions();
const secrets = disposableSecrets();
const state = {
  planId: '',
  totpSecret: '',
  accountId: '',
  customerId: '',
  checkoutId: '',
  manualCheckoutId: '',
  manualServer: null,
};
const STRIPE_TOTAL = 5880; // 4900 HT + 20 % TVA

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function startMockStripe() {
  let counter = 0;
  const requests = [];
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', (chunk) => (body += chunk));
    req.on('end', () => {
      requests.push({ method: req.method, url: req.url, headers: req.headers, body });
      if (req.method === 'POST' && req.url === '/v1/checkout/sessions') {
        counter += 1;
        const id = `cs_test_${counter}`;
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ id, url: `https://checkout.stripe.test/pay/${id}` }));
        return;
      }
      res.writeHead(404, { 'Content-Type': 'application/json' });
      res.end('{}');
    });
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      resolve({
        port: server.address().port,
        requests,
        async close() {
          server.closeAllConnections?.();
          await new Promise((done) => server.close(done));
        },
      });
    });
  });
}

function stripeSignature(raw, secret, timestamp = Math.floor(Date.now() / 1000)) {
  const signature = createHmac('sha256', secret).update(`${timestamp}.${raw}`).digest('base64');
  return `t=${timestamp},v1=${signature}`;
}

async function webhook(baseUrl, payload, { signature, eventId } = {}) {
  const raw = JSON.stringify(payload);
  const response = await fetch(`${baseUrl}/control/v1/public/webhooks/stripe`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Stripe-Signature': signature ?? stripeSignature(raw, webhookSecret),
    },
    body: raw,
  });
  return { status: response.status, body: await response.json().catch(() => ({})) };
}

function portalClient(baseUrl) {
  let cookie = '';
  let csrf = '';
  const captureCookie = (response) => {
    const cookies = response.headers.getSetCookie?.() ?? [];
    const match = cookies.find((value) => value.startsWith('cc_portal_session='));
    if (match) {
      cookie = match.split(';')[0];
    }
    return cookies;
  };
  return {
    cookie: () => cookie,
    csrf: () => csrf,
    setCsrf: (value) => {
      csrf = value;
    },
    async post(path, body, { headers = {}, csrfToken = csrf, idempotencyKey } = {}) {
      const requestHeaders = { 'Content-Type': 'application/json', ...headers };
      if (cookie) {
        requestHeaders.Cookie = cookie;
      }
      if (csrfToken !== null) {
        requestHeaders['X-CSRF-Token'] = csrfToken;
      }
      if (idempotencyKey) {
        requestHeaders['Idempotency-Key'] = idempotencyKey;
      }
      const response = await fetch(`${baseUrl}${path}`, {
        method: 'POST',
        headers: requestHeaders,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      const setCookie = captureCookie(response);
      const json = await response.json().catch(() => ({}));
      if (path.endsWith('/auth/register') || path.endsWith('/auth/login')) {
        csrf = json.csrfToken ?? '';
      }
      return { status: response.status, body: json, setCookie };
    },
    async get(path) {
      const headers = {};
      if (cookie) {
        headers.Cookie = cookie;
      }
      const response = await fetch(`${baseUrl}${path}`, { headers });
      const json = await response.json().catch(() => ({}));
      if (path === '/control/v1/account/me' && response.ok) {
        csrf = json.csrfToken ?? '';
      }
      return { status: response.status, body: json };
    },
  };
}

console.log(`E2E Portail L13 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const mockStripe = await startMockStripe();
const stripeEnv = backendEnv({
  database,
  secrets,
  port: 8104,
  extra: {
    CC_PORTAL_PUBLIC_URL: 'http://127.0.0.1:4200',
    CC_PORTAL_PAYMENT_MODE: 'auto',
    CC_PORTAL_SESSION_TTL: 'PT2H',
    CC_STRIPE_SECRET_KEY: 'sk_test_gate6_portal',
    CC_STRIPE_WEBHOOK_SECRET: webhookSecret,
    CC_STRIPE_API_BASE: `http://127.0.0.1:${mockStripe.port}`,
  },
});

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  const provisioned = provisionOperator({ env: stripeEnv, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(
    database,
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success",
  );
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  const v14 = psql(
    database,
    "select count(*) from information_schema.tables where table_name in ('cc_portal_account','cc_portal_session','cc_portal_checkout','cc_portal_payment_event')",
  );
  t.check('tables portail présentes (V14)', v14 === '4', v14);
});

let stripeServer;
await t.run('démarrage du backend (Stripe simulé)', async () => {
  stripeServer = await startBackend({ env: stripeEnv, label: 'backend portail stripe' });
});
const base = () => stripeServer.baseUrl;

let admin;
await t.run('catalogue public et création du plan par l’opérateur', async () => {
  admin = operatorClient(base());
  const login = await admin.login(email, password, { 'X-Forwarded-For': '198.51.100.40' });
  const mfa = await admin.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('session opérateur ouverte', mfa.status === 200, `statut ${mfa.status} ${code(mfa.body)}`);
  const plan = await admin.post(
    '/control/v1/operator/billing/plans',
    {
      code: 'pro-mensuel',
      name: 'AUTHORITY PRO Mensuel',
      editionCode: 'pro',
      currency: 'EUR',
      interval: 'MONTHLY',
      unitAmountMinor: 4900,
      taxRateBp: 2000,
      reason,
    },
    { stepUpCode: totp(state.totpSecret), idempotencyKey: 'idem-plan-' + randomUUID() },
  );
  state.planId = plan.body.id;
  t.check(
    'plan PRO mensuel TTC créé ACTIVE',
    plan.status === 200 && plan.body.status === 'ACTIVE' && plan.body.editionCode === 'pro',
    `${plan.status} ${code(plan.body)}`,
  );
  const catalog = await fetch(`${base()}/control/v1/public/catalog?category=CONNECTOR`).then(async (response) => ({
    status: response.status,
    body: await response.json().catch(() => ({})),
  }));
  t.check(
    'catalogue public : plan actif et éditions actives exposés',
    catalog.status === 200 &&
      catalog.body.plans.some((item) => item.id === state.planId && item.unitAmountMinor === 4900) &&
      catalog.body.editions.some((edition) => edition.code === 'pro') &&
      Array.isArray(catalog.body.marketplace?.items),
    `${catalog.status} ${code(catalog.body)}`,
  );
  const unauth = await fetch(`${base()}/control/v1/account/me`);
  t.check('espace client sans session → 401', unauth.status === 401, `statut ${unauth.status}`);
});

const customer = portalClient(base());
await t.run('inscription, connexion, rotation CSRF et validation', async () => {
  const weak = await customer.post('/control/v1/public/auth/register', {
    companyName: 'Fattorie Covelli',
    displayName: 'Mario Rossi',
    email,
    password: 'short',
  });
  t.check('mot de passe trop court → 400', weak.status === 400 && weak.body.code === 'CC.VALIDATION_FAILED',
    `${weak.status} ${code(weak.body)}`);
  const registered = await customer.post('/control/v1/public/auth/register', {
    companyName: 'Fattorie Covelli',
    displayName: 'Mario Rossi',
    email: '  Portal-E2E@Example.Test ',
    password,
  });
  state.accountId = registered.body.accountId;
  state.customerId = registered.body.customerId;
  t.check(
    'inscription → 201 + cookie de session + client créé',
    registered.status === 201 &&
      Boolean(registered.body.customerId) &&
      Boolean(registered.body.csrfToken) &&
      registered.setCookie.some((value) => value.startsWith('cc_portal_session=') && value.includes('HttpOnly')),
    `${registered.status} ${code(registered.body)}`,
  );
  const duplicate = await portalClient(base()).post('/control/v1/public/auth/register', {
    companyName: 'Doublon',
    displayName: 'Doublon',
    email,
    password,
  });
  t.check('email déjà inscrit → 409 CC.CONFLICT', duplicate.status === 409 && duplicate.body.code === 'CC.CONFLICT',
    `${duplicate.status} ${code(duplicate.body)}`);
  const oldCsrf = customer.csrf();
  const me = await customer.get('/control/v1/account/me');
  t.check(
    'me : session valide et CSRF tourné',
    me.status === 200 && me.body.customerId === state.customerId && me.body.csrfToken && me.body.csrfToken !== oldCsrf,
    `${me.status} ${code(me.body)}`,
  );
  const stale = await customer.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Instance CSRF périmée',
  }, { csrfToken: oldCsrf });
  t.check('ancien CSRF après rotation → 403 CC.CSRF_INVALID', stale.status === 403 && stale.body.code === 'CC.CSRF_INVALID',
    `${stale.status} ${code(stale.body)}`);
  const wrong = await portalClient(base()).post('/control/v1/public/auth/login', { email, password: 'Wrong-Password-2026!' });
  t.check('mauvais mot de passe → 401 CC.INVALID_CREDENTIALS',
    wrong.status === 401 && wrong.body.code === 'CC.INVALID_CREDENTIALS', `${wrong.status} ${code(wrong.body)}`);
  const logged = await customer.post('/control/v1/public/auth/login', { email, password });
  t.check('connexion portail → 200 + session', logged.status === 200 && Boolean(logged.body.csrfToken),
    `${logged.status} ${code(logged.body)}`);
  await customer.get('/control/v1/account/me');
});

let stripeCheckout;
await t.run('commande Stripe : session hébergée et montants serveur', async () => {
  const noCsrf = await customer.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Instance sans CSRF',
  }, { csrfToken: null });
  t.check('création sans CSRF → 403 CC.CSRF_INVALID', noCsrf.status === 403 && noCsrf.body.code === 'CC.CSRF_INVALID',
    `${noCsrf.status} ${code(noCsrf.body)}`);
  const badEdition = await customer.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'standard',
    instanceName: 'Mauvaise édition',
  });
  t.check('édition incompatible avec le plan → 400 CC.VALIDATION_FAILED',
    badEdition.status === 400 && badEdition.body.code === 'CC.VALIDATION_FAILED', `${badEdition.status} ${code(badEdition.body)}`);
  const created = await customer.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Fattorie Covelli — Production',
  });
  stripeCheckout = created.body;
  state.checkoutId = created.body.id;
  t.check(
    'commande PENDING Stripe avec URL hébergée',
    created.status === 201 &&
      created.body.status === 'PENDING' &&
      created.body.provider === 'STRIPE' &&
      created.body.totalMinor === STRIPE_TOTAL &&
      created.body.taxMinor === 980 &&
      created.body.paymentUrl === 'https://checkout.stripe.test/pay/cs_test_1' &&
      created.body.providerSessionId === 'cs_test_1',
    `${created.status} ${code(created.body)}`,
  );
  const stripeRequest = mockStripe.requests.find((request) => request.url === '/v1/checkout/sessions');
  const form = new URLSearchParams(stripeRequest?.body ?? '');
  t.check(
    'appel Stripe : mode payment, montant TTC, métadonnées, clé secrète',
    Boolean(stripeRequest) &&
      stripeRequest.headers.authorization === 'Bearer sk_test_gate6_portal' &&
      stripeRequest.headers['idempotency-key'] === created.body.id &&
      form.get('mode') === 'payment' &&
      form.get('client_reference_id') === created.body.id &&
      form.get('metadata[checkout_id]') === created.body.id &&
      form.get('line_items[0][price_data][unit_amount]') === String(STRIPE_TOTAL) &&
      form.get('line_items[0][price_data][currency]') === 'eur' &&
      form.get('success_url') === 'http://127.0.0.1:4200/portail?checkout=success&session_id={CHECKOUT_SESSION_ID}',
    stripeRequest?.body ?? 'aucun appel Stripe',
  );
  const cancel = await customer.post(`/control/v1/account/checkouts/${created.body.id}/cancel`, {});
  t.check('annulation client d’un checkout Stripe → 409 CC.CONFLICT',
    cancel.status === 409 && cancel.body.code === 'CC.CONFLICT', `${cancel.status} ${code(cancel.body)}`);
  const list = await customer.get('/control/v1/account/checkouts');
  t.check('historique client contient la commande',
    list.status === 200 && list.body.some((item) => item.id === created.body.id), `${list.status} ${code(list.body)}`);
});

let completed;
await t.run('webhook Stripe : signature, idempotence, provisioning complet', async () => {
  const payload = {
    id: 'evt_paid_gate6_1',
    type: 'checkout.session.completed',
    data: {
      object: {
        id: stripeCheckout.providerSessionId,
        payment_status: 'paid',
        amount_total: STRIPE_TOTAL,
        currency: 'eur',
        client_reference_id: stripeCheckout.id,
        metadata: { checkout_id: stripeCheckout.id },
      },
    },
  };
  const badSignature = await webhook(base(), payload, {
    signature: stripeSignature(JSON.stringify(payload), 'whsec_autre'),
  });
  t.check('signature invalide → 400 CC.SIGNATURE_INVALID',
    badSignature.status === 400 && badSignature.body.code === 'CC.SIGNATURE_INVALID', `${badSignature.status} ${code(badSignature.body)}`);
  const staleSignature = await webhook(base(), payload, {
    signature: stripeSignature(JSON.stringify(payload), webhookSecret, Math.floor(Date.now() / 1000) - 3600),
  });
  t.check('signature expirée → 400 CC.SIGNATURE_INVALID',
    staleSignature.status === 400 && staleSignature.body.code === 'CC.SIGNATURE_INVALID', `${staleSignature.status} ${code(staleSignature.body)}`);
  const ignoredEvent = await webhook(base(), {
    id: 'evt_ignored_gate6_1',
    type: 'customer.created',
    data: { object: { id: 'cus_test_1' } },
  });
  t.check('événement non géré → IGNORED', ignoredEvent.status === 200 && ignoredEvent.body.outcome === 'IGNORED',
    `${ignoredEvent.status} ${code(ignoredEvent.body)}`);
  const paid = await webhook(base(), payload);
  t.check('webhook signé → PROCESSED', paid.status === 200 && paid.body.outcome === 'PROCESSED',
    `${paid.status} ${code(paid.body)}`);
  const duplicate = await webhook(base(), payload);
  t.check('rejeu du même événement → DUPLICATE', duplicate.status === 200 && duplicate.body.outcome === 'DUPLICATE',
    `${duplicate.status} ${code(duplicate.body)}`);
  const fetched = await customer.get(`/control/v1/account/checkouts/${stripeCheckout.id}`);
  completed = fetched.body;
  t.check(
    'commande COMPLETED rattachée abonnement/facture/instance/licence',
    fetched.status === 200 &&
      completed.status === 'COMPLETED' &&
      completed.subscriptionId &&
      completed.invoiceId &&
      completed.instanceId &&
      completed.licenseId &&
      completed.paymentReference === `STRIPE:${stripeCheckout.providerSessionId}`,
    `${fetched.status} ${code(completed)}`,
  );
});

await t.run('espace client : abonnements, factures, instances ACTIVE et jeton d’enrôlement', async () => {
  const subscriptions = await customer.get('/control/v1/account/subscriptions');
  t.check(
    'abonnement ACTIVE visible par le client',
    subscriptions.status === 200 &&
      subscriptions.body.items.length === 1 &&
      subscriptions.body.items[0].id === completed.subscriptionId &&
      subscriptions.body.items[0].status === 'ACTIVE',
    `${subscriptions.status} ${code(subscriptions.body)}`,
  );
  const invoices = await customer.get('/control/v1/account/invoices');
  const invoice = invoices.body.items?.find((item) => item.id === completed.invoiceId);
  t.check(
    'facture payée CARD visible dans la liste client',
    invoices.status === 200 &&
      invoice &&
      invoice.status === 'PAID' &&
      invoice.totalMinor === STRIPE_TOTAL &&
      invoice.paidMinor === STRIPE_TOTAL,
    `${invoices.status} ${code(invoices.body)}`,
  );
  const invoiceDetail = await customer.get(`/control/v1/account/invoices/${completed.invoiceId}`);
  t.check(
    'détail facture client : paiement CARD (référence Stripe)',
    invoiceDetail.status === 200 &&
      invoiceDetail.body.id === completed.invoiceId &&
      invoiceDetail.body.payments?.length === 1 &&
      invoiceDetail.body.payments[0].method === 'CARD' &&
      invoiceDetail.body.payments[0].reference === `STRIPE:${stripeCheckout.providerSessionId}`,
    `${invoiceDetail.status} ${code(invoiceDetail.body)}`,
  );
  const instances = await customer.get('/control/v1/account/instances');
  const instance = instances.body.find((item) => item.id === completed.instanceId);
  t.check(
    'instance provisionnée avec licence ACTIVE',
    instances.status === 200 && instance && instance.editionCode === 'pro' && instance.status === 'PENDING' &&
      instance.licenseState === 'ACTIVE',
    `${instances.status} ${code(instances.body)}`,
  );
  const token = await customer.post(`/control/v1/account/instances/${completed.instanceId}/enrollment-tokens`, {
    reason: 'Installation du poste comptable',
  });
  t.check(
    'jeton d’enrôlement émis pour l’instance du client',
    token.status === 201 && token.body.instanceId === completed.instanceId && /^CCENR-/.test(token.body.token ?? '') &&
      token.body.status === 'ACTIVE',
    `${token.status} ${code(token.body)}`,
  );
});

await t.run('webhook : montant altéré rejeté, commande annulée', async () => {
  const created = await customer.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Instance montant altéré',
  });
  t.check('deuxième commande Stripe créée', created.status === 201 && created.body.providerSessionId === 'cs_test_2',
    `${created.status} ${code(created.body)}`);
  const tampered = await webhook(base(), {
    id: 'evt_tampered_gate6_1',
    type: 'checkout.session.completed',
    data: {
      object: {
        id: created.body.providerSessionId,
        payment_status: 'paid',
        amount_total: 1,
        currency: 'eur',
        client_reference_id: created.body.id,
        metadata: { checkout_id: created.body.id },
      },
    },
  });
  t.check('webhook montant erroné accepté puis rejeté en interne', tampered.status === 200 && tampered.body.outcome === 'PROCESSED',
    `${tampered.status} ${code(tampered.body)}`);
  const fetched = await customer.get(`/control/v1/account/checkouts/${created.body.id}`);
  t.check('commande marquée FAILED sans provisioning',
    fetched.status === 200 && fetched.body.status === 'FAILED' && !fetched.body.invoiceId,
    `${fetched.status} ${code(fetched.body)}`);
  const events = psql(database, "select status || ':' || coalesce(detail,'') from cc_portal_payment_event where event_id='evt_tampered_gate6_1'");
  t.check('événement de paiement marqué REJECTED', events.startsWith('REJECTED:'), events);
});

await t.run('déconnexion portail et révocation de session', async () => {
  const noCsrf = await customer.post('/control/v1/public/auth/logout', {}, { csrfToken: null });
  t.check('logout sans CSRF → 403', noCsrf.status === 403, `statut ${noCsrf.status}`);
  const oldCookie = customer.cookie();
  const logout = await customer.post('/control/v1/public/auth/logout', {});
  t.check('logout → 204 et cookie effacé', logout.status === 204, `statut ${logout.status}`);
  const reuse = await fetch(`${base()}/control/v1/account/me`, { headers: { Cookie: oldCookie } });
  t.check('session révoquée après logout → 401', reuse.status === 401, `statut ${reuse.status}`);
});

await t.run('webhook inactif quand Stripe n’est pas configuré', async () => {
  await stripeServer.stop();
  await sleep(1500);
  const manualEnv = backendEnv({
    database,
    secrets,
    port: 8114,
    extra: {
      CC_PORTAL_PUBLIC_URL: 'http://127.0.0.1:4200',
      CC_PORTAL_PAYMENT_MODE: 'manual',
      CC_STRIPE_SECRET_KEY: '',
      CC_STRIPE_WEBHOOK_SECRET: '',
    },
  });
  const manualServer = await startBackend({ env: manualEnv, label: 'backend portail manuel' });
  state.manualServer = manualServer;
  state.manualBase = manualServer.baseUrl;
  const payload = { id: 'evt_offline_gate6', type: 'checkout.session.completed', data: { object: { id: 'cs_x' } } };
  const response = await webhook(manualServer.baseUrl, payload);
  t.check('webhook sans secret configuré → 503 CC.PAYMENT_PROVIDER_DISABLED',
    response.status === 503 && response.body.code === 'CC.PAYMENT_PROVIDER_DISABLED', `${response.status} ${code(response.body)}`);
});

await t.run('virement manuel : commande, annulation client, confirmation opérateur', async () => {
  const client = portalClient(state.manualBase);
  await client.post('/control/v1/public/auth/login', { email, password });
  await client.get('/control/v1/account/me');
  const manual = await client.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Fattorie Covelli — Virement',
  });
  t.check('commande MANUAL sans URL de paiement',
    manual.status === 201 && manual.body.provider === 'MANUAL' && !manual.body.paymentUrl,
    `${manual.status} ${code(manual.body)}`);
  const cancelled = await client.post(`/control/v1/account/checkouts/${manual.body.id}/cancel`, {});
  t.check('annulation client d’une commande manuelle → CANCELLED',
    cancelled.status === 200 && cancelled.body.status === 'CANCELLED', `${cancelled.status} ${code(cancelled.body)}`);

  const second = await client.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Fattorie Covelli — Virement confirmé',
  });
  state.manualCheckoutId = second.body.id;
  t.check('deuxième commande manuelle PENDING', second.status === 201 && second.body.status === 'PENDING',
    `${second.status} ${code(second.body)}`);

  const op = operatorClient(state.manualBase);
  const login = await op.login(email, password);
  const mfa = await op.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('session opérateur (backend manuel)', mfa.status === 200, `statut ${mfa.status}`);
  const pendingList = await op.get('/control/v1/operator/portal/checkouts?status=PENDING');
  t.check('liste opérateur des commandes en attente',
    pendingList.status === 200 && pendingList.body.some((item) => item.id === second.body.id),
    `${pendingList.status} ${code(pendingList.body)}`);
  const noStep = await op.post(
    `/control/v1/operator/portal/checkouts/${second.body.id}/confirm`,
    { reference: 'VIR-GATE6-001', reason: 'Virement reçu sur le compte bancaire' },
    { idempotencyKey: 'idem-confirm-nostep-' + randomUUID() },
  );
  t.check('confirmation sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const confirmKey = 'idem-confirm-' + randomUUID();
  const confirm = await op.post(
    `/control/v1/operator/portal/checkouts/${second.body.id}/confirm`,
    { reference: 'VIR-GATE6-001', reason: 'Virement reçu sur le compte bancaire' },
    { stepUpCode: totp(state.totpSecret), idempotencyKey: confirmKey },
  );
  t.check('confirmation manuelle → COMPLETED',
    confirm.status === 200 && confirm.body.status === 'COMPLETED' && confirm.body.invoiceId && confirm.body.licenseId,
    `${confirm.status} ${code(confirm.body)}`);
  const replay = await op.post(
    `/control/v1/operator/portal/checkouts/${second.body.id}/confirm`,
    { reference: 'VIR-GATE6-001', reason: 'Virement reçu sur le compte bancaire' },
    { stepUpCode: totp(state.totpSecret), idempotencyKey: confirmKey },
  );
  t.check('rejeu idempotent de la confirmation', replay.status === 200 && replay.body.status === 'COMPLETED',
    `${replay.status} ${code(replay.body)}`);
  const invoices = await client.get('/control/v1/account/invoices');
  const manualInvoice = invoices.body.items?.find((item) => item.id === confirm.body.invoiceId);
  const manualInvoiceDetail = await client.get(`/control/v1/account/invoices/${confirm.body.invoiceId}`);
  t.check('facture manuelle payée BANK_TRANSFER',
    invoices.status === 200 && manualInvoice && manualInvoice.status === 'PAID' &&
      manualInvoiceDetail.status === 200 && manualInvoiceDetail.body.payments?.length === 1 &&
      manualInvoiceDetail.body.payments[0].method === 'BANK_TRANSFER' &&
      manualInvoiceDetail.body.payments[0].reference === 'VIR-GATE6-001',
    `${manualInvoiceDetail.status} ${code(manualInvoiceDetail.body)}`);

  const third = await client.post('/control/v1/account/checkouts', {
    planId: state.planId,
    editionCode: 'pro',
    instanceName: 'Fattorie Covelli — À annuler',
  });
  const opCancel = await op.post(
    `/control/v1/operator/portal/checkouts/${third.body.id}/cancel`,
    { reason: 'Commande abandonnée par le client' },
    { stepUpCode: totp(state.totpSecret), idempotencyKey: 'idem-cancel-' + randomUUID() },
  );
  t.check('annulation opérateur → CANCELLED',
    opCancel.status === 200 && opCancel.body.status === 'CANCELLED', `${opCancel.status} ${code(opCancel.body)}`);
});

await t.run('compte désactivé et audit final', async () => {
  psql(database, `update cc_portal_account set status = 'DISABLED' where id = '${state.accountId}'`);
  const blocked = await portalClient(state.manualBase).post('/control/v1/public/auth/login', { email, password });
  t.check('compte désactivé → 403 CC.ACCOUNT_DISABLED',
    blocked.status === 403 && blocked.body.code === 'CC.ACCOUNT_DISABLED', `${blocked.status} ${code(blocked.body)}`);
  const completedAudit = psql(database, "select count(*) from cc_audit_event where action = 'PORTAL_CHECKOUT_COMPLETED'");
  t.check('audit : 2 achats complétés (Stripe + manuel)', completedAudit === '2', completedAudit);
  const rejectedAudit = psql(database, "select count(*) from cc_audit_event where action = 'PORTAL_CHECKOUT_WEBHOOK_REJECTED'");
  t.check('audit : rejet montant tracé', rejectedAudit === '1', rejectedAudit);
  const registeredAudit = psql(database, "select count(*) from cc_audit_event where action = 'PORTAL_ACCOUNT_REGISTERED'");
  t.check('audit : inscription tracée', registeredAudit === '1', registeredAudit);
  const invoicesCount = psql(database, "select count(*) from cc_billing_invoice");
  t.check('idempotence : exactement 2 factures', invoicesCount === '2', invoicesCount);
  const instancesCount = psql(database, "select count(*) from cc_managed_instance");
  t.check('idempotence : exactement 2 instances', instancesCount === '2', instancesCount);
  const payments = psql(database, "select string_agg(method, ',' order by method) from cc_billing_payment");
  t.check('moyens de paiement stockés CARD et BANK_TRANSFER', payments === 'BANK_TRANSFER,CARD', payments);
  const events = psql(
    database,
    "select string_agg(status, ',' order by received_at, status) from cc_portal_payment_event",
  );
  t.check('journal des événements Stripe cohérent', events.includes('PROCESSED') && events.includes('IGNORED') && events.includes('REJECTED'),
    events);
});

if (stripeServer?.proc?.exitCode === null) {
  stripeServer.stop();
}
if (state.manualBase) {
  // Le serveur manuel est arrêté par le processus à la fin du script.
}
await mockStripe.close();
const ok = t.summary('E2E Portail L13');
process.exit(ok ? 0 : 1);
