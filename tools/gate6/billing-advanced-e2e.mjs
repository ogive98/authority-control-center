// Preuve E2E L27 / CC-ADR-037 : facturation avancée — TVA/CGV à l'émission, avoirs partiels et
// totaux plafonnés au solde, relances manuelles et planifiées idempotentes par niveau, multi-devise
// sans conversion ni agrégat inter-devises, export comptable CSV déterministe, tronqué, haché et audité.
// Usage : node tools/gate6/billing-advanced-e2e.mjs
import { randomUUID, createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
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
  repoRoot,
  sleep,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_BILLING_DATABASE ?? 'authority_cc_gate6_billing_advanced';
const port = 8126;
const email = 'billing-admin@example.test';
const password = 'Billing-Admin-Password-2026!';
const customerEurName = 'Fattorie Covelli L27';
const customerUsdName = 'Nordic Reseller L27';
const today = new Date().toISOString().slice(0, 10);
const year = new Date().getUTCFullYear();

const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '',
  totpSecret: '',
  adminId: '',
  customerEur: '',
  customerUsd: '',
  planEur: '',
  planUsd: '',
  subEur: '',
  subUsd: '',
};

function addDays(iso, days) {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function sha256(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

// Parseur CSV RFC 4180 (guillemets doublés, virgules et sauts de ligne internes).
function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let inQuotes = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (inQuotes) {
      if (c === '"') {
        if (text[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += c;
      }
    } else if (c === '"') {
      inQuotes = true;
    } else if (c === ',') {
      row.push(field);
      field = '';
    } else if (c === '\r') {
      // ignoré, le saut de ligne est \n
    } else if (c === '\n') {
      row.push(field);
      rows.push(row);
      row = [];
      field = '';
    } else {
      field += c;
    }
  }
  if (field !== '' || row.length > 0) {
    row.push(field);
    rows.push(row);
  }
  return rows;
}

function csvObjects(text) {
  const rows = parseCsv(text);
  const header = rows[0];
  return rows.slice(1).map((r) => Object.fromEntries(header.map((h, i) => [h, r[i] ?? ''])));
}

const extra = {
  CC_AUTH_RATE_LIMIT: '1000',
  CC_BILLING_CGV_VERSION: '2026.1',
  CC_BILLING_DUNNING_DAYS: '5,10,15',
  CC_BILLING_DUNNING_ENABLED: 'false',
  CC_BILLING_ACCOUNTING_EXPORT_MAX_ROWS: '5',
};
const primaryEnv = backendEnv({ database, secrets, port, extra });

let admin;
async function openAdmin(ipAddress) {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': ipAddress });
  return admin;
}

function postOptions({ key, stepUp = true, noKey = false } = {}) {
  const options = {};
  if (!noKey) {
    options.idempotencyKey = key ?? randomUUID();
  }
  if (stepUp) {
    options.stepUpCode = totp(state.totpSecret);
  }
  return options;
}

async function postAs(path, body, opts = {}) {
  const response = await admin.post(path, body, postOptions(opts));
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

async function expectError(name, path, body, status, errorCode, detailPart = '', opts = {}) {
  const response = await admin.post(path, body, postOptions(opts));
  const detail = typeof response.body?.detail === 'string' ? response.body.detail : '';
  t.check(
    name,
    response.status === status
      && response.body?.code === errorCode
      && (detailPart === '' || detail.includes(detailPart)),
    `${response.status} ${JSON.stringify(response.body)}`,
  );
  return response;
}

let periodIndex = 0;
async function newInvoice(subscriptionId, label) {
  periodIndex += 1;
  const periodStart = addDays(today, 30 * periodIndex);
  const periodEnd = addDays(today, 30 * periodIndex + 30);
  const response = await postAs('/control/v1/operator/billing/invoices', {
    subscriptionId,
    periodStart,
    periodEnd,
    reason: `Facture L27 ${label}`,
  });
  return response.body;
}

async function issueInvoice(id, extraBody = {}) {
  const response = await postAs(`/control/v1/operator/billing/invoices/${id}/issue`, {
    reason: 'Émission facture L27',
    ...extraBody,
  });
  return response.body;
}

async function payInvoice(id, amountMinor, extraBody = {}) {
  const response = await postAs(`/control/v1/operator/billing/invoices/${id}/payments`, {
    amountMinor,
    method: 'BANK_TRANSFER',
    reason: 'Encaissement facture L27',
    ...extraBody,
  });
  return response.body;
}

async function exportAccounting(query, cookie = admin.cookie()) {
  const response = await fetch(`${state.base}/control/v1/operator/billing/accounting-export${query}`, {
    headers: cookie ? { Cookie: cookie } : {},
  });
  const text = await response.text();
  return { status: response.status, headers: response.headers, text };
}

function verifyAuditChain(dbEnv) {
  const events = Number(psql(database, 'select count(*) from cc_audit_event'));
  const chain = spawnSync('java', ['-jar', jarPath(), '--verify-audit'], { env: dbEnv, encoding: 'utf8' });
  const output = `${chain.stdout ?? ''}${chain.stderr ?? ''}`;
  return { status: chain.status, events, ok: chain.status === 0 && output.includes('AUDIT_CHAIN_OK') && output.includes(`events=${events}`) };
}

let server;
console.log(`E2E facturation avancée L27 — base jetable ${database} (date UTC ${today})`);
recreateDatabase(database);
applyRoles(database);

await t.run('provisionnement (migrations V1–V21 par cc_migrator, V21 facturation avancée)', async () => {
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
  t.check('21 migrations réussies', count === '21', count);
  const tables = psql(database, `
    select count(*) from pg_tables
    where schemaname = 'public' and tablename in ('cc_billing_credit_note', 'cc_billing_reminder')
  `);
  t.check('tables cc_billing_credit_note et cc_billing_reminder présentes', tables === '2', tables);
  const cgvColumn = psql(database, `
    select count(*) from information_schema.columns
    where table_name = 'cc_billing_invoice' and column_name = 'cgv_version'
  `);
  t.check('colonne cc_billing_invoice.cgv_version présente', cgvColumn === '1', cgvColumn);
  const owned = psql(database, "select count(*) from pg_tables where schemaname = 'public' and tableowner <> 'cc_migrator'");
  t.check('tables possédées par cc_migrator', owned === '0', owned);
});

await t.run('démarrage du backend sous cc_app (planificateur de relances désactivé)', async () => {
  server = await startBackend({ env: primaryEnv, label: 'backend facturation avancée L27' });
  state.base = server.baseUrl;
});

await t.run('session opérateur et périmètre lecture non authentifiée', async () => {
  await openAdmin('198.51.100.160');
  const me = await getJson('/control/v1/operator/me');
  state.adminId = me.operator?.id ?? '';
  t.check('identifiant opérateur connu', typeof state.adminId === 'string' && state.adminId.length > 0, JSON.stringify(me));
  for (const path of [
    '/control/v1/operator/billing/credit-notes',
    '/control/v1/operator/billing/accounting-export?from=2026-01-01&to=2026-01-02',
  ]) {
    const response = await fetch(`${state.base}${path}`);
    t.check(`${path.split('?')[0]} sans session → 401`, response.status === 401, String(response.status));
  }
});

await t.run('référentiel L27 : clients, plans TVA 20 % / 10 % et abonnements EUR / USD', async () => {
  const eur = await postAs('/control/v1/operator/customers', {
    name: customerEurName,
    contactEmail: 'l27-eur@example.test',
    tenantName: 'Tenant EUR L27',
    reason: 'Client facturation avancée L27',
  });
  state.customerEur = eur.body.id;
  const usd = await postAs('/control/v1/operator/customers', {
    name: customerUsdName,
    contactEmail: 'l27-usd@example.test',
    tenantName: 'Tenant USD L27',
    reason: 'Client multi-devise L27',
  });
  state.customerUsd = usd.body.id;
  t.check('clients EUR et USD créés ACTIVE',
    eur.body.status === 'ACTIVE' && usd.body.status === 'ACTIVE' && state.customerEur !== state.customerUsd,
    `${eur.status}/${usd.status}`);

  const planEur = await postAs('/control/v1/operator/billing/plans', {
    code: 'l27-eur',
    name: 'Plan L27 EUR',
    currency: 'EUR',
    interval: 'MONTHLY',
    unitAmountMinor: 3333,
    taxRateBp: 2000,
    reason: 'Plan EUR TVA 20 pourcents L27',
  });
  state.planEur = planEur.body.id;
  const planUsd = await postAs('/control/v1/operator/billing/plans', {
    code: 'l27-usd',
    name: 'Plan L27 USD',
    currency: 'USD',
    interval: 'MONTHLY',
    unitAmountMinor: 5000,
    taxRateBp: 1000,
    reason: 'Plan USD TVA 10 pourcents L27',
  });
  state.planUsd = planUsd.body.id;
  t.check('plans EUR (3333/2000 bp) et USD (5000/1000 bp) créés',
    planEur.body.currency === 'EUR' && planEur.body.taxRateBp === 2000
      && planUsd.body.currency === 'USD' && planUsd.body.taxRateBp === 1000,
    JSON.stringify([planEur.body.currency, planEur.body.taxRateBp, planUsd.body.currency, planUsd.body.taxRateBp]));

  const subEur = await postAs('/control/v1/operator/billing/subscriptions', {
    customerId: state.customerEur,
    planId: state.planEur,
    quantity: 1,
    reason: 'Abonnement EUR L27',
  });
  state.subEur = subEur.body.id;
  const subUsd = await postAs('/control/v1/operator/billing/subscriptions', {
    customerId: state.customerUsd,
    planId: state.planUsd,
    quantity: 1,
    reason: 'Abonnement USD L27',
  });
  state.subUsd = subUsd.body.id;
  t.check('abonnements actifs EUR et USD créés',
    subEur.body.status === 'ACTIVE' && subEur.body.currency === 'EUR'
      && subUsd.body.status === 'ACTIVE' && subUsd.body.currency === 'USD',
    `${subEur.status}/${subUsd.status}`);
});

const inv = {};

await t.run('TVA/CGV : refus d’émission sur version vide ou invalide, version par défaut et explicite', async () => {
  inv.main = await newInvoice(state.subEur, 'principale');
  inv.voidCredit = await newInvoice(state.subEur, 'avoir-et-relances');
  inv.voided = await newInvoice(state.subEur, 'annulee');

  t.check('facture en BROUILLON : TVA 20 %, mention TVA présente, version CGV absente avant émission',
    inv.main.status === 'DRAFT' && inv.main.taxRateBp === 2000 && inv.main.taxMinor === 667
      && inv.main.totalMinor === 4000 && inv.main.cgvVersion == null
      && inv.main.vatMention === 'TVA 20 % : 6.67 EUR',
    JSON.stringify({ status: inv.main.status, tax: inv.main.taxMinor, total: inv.main.totalMinor, cgv: inv.main.cgvVersion }));

  await expectError(
    'avoir sur facture BROUILLON → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.main.id}/credit-notes`,
    { subtotalMinor: 1000, reason: 'Avoir impossible sur brouillon' },
    409,
    'CC.CONFLICT',
    'Credit note cannot be issued for invoice status DRAFT',
  );
  await expectError(
    'émission avec version CGV blanche → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.main.id}/issue`,
    { cgvVersion: '   ', reason: 'Émission CGV blanche refusée' },
    400,
    'CC.VALIDATION_FAILED',
    'CGV version is required',
  );
  await expectError(
    'émission avec version CGV invalide → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.main.id}/issue`,
    { cgvVersion: 'bad version!', reason: 'Émission CGV invalide refusée' },
    400,
    'CC.VALIDATION_FAILED',
    'CGV version is required',
  );
  await expectError(
    'émission avec version CGV trop longue → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.main.id}/issue`,
    { cgvVersion: 'a'.repeat(21), reason: 'Émission CGV trop longue refusée' },
    400,
    'CC.VALIDATION_FAILED',
  );
  const mainIssued = await issueInvoice(inv.main.id);
  inv.main = mainIssued;
  t.check(
    'émission sans version : CGV par défaut 2026.1, mention TVA 20 % : 6.67 EUR, échéance J+30',
    mainIssued.status === 'ISSUED'
      && mainIssued.cgvVersion === '2026.1'
      && mainIssued.vatMention === 'TVA 20 % : 6.67 EUR'
      && mainIssued.dueDate === addDays(today, 30)
      && mainIssued.overdue === false
      && mainIssued.creditedMinor === 0
      && mainIssued.balanceMinor === 4000,
    JSON.stringify({ cgv: mainIssued.cgvVersion, mention: mainIssued.vatMention, due: mainIssued.dueDate }),
  );

  const voidCreditIssued = await issueInvoice(inv.voidCredit.id, { dueDate: today, cgvVersion: '2026.2' });
  inv.voidCredit = voidCreditIssued;
  t.check(
    'émission avec version explicite 2026.2 et échéance du jour : mention TVA 20 % : 6.67 EUR, non en retard',
    voidCreditIssued.status === 'ISSUED'
      && voidCreditIssued.cgvVersion === '2026.2'
      && voidCreditIssued.vatMention === 'TVA 20 % : 6.67 EUR'
      && voidCreditIssued.dueDate === today
      && voidCreditIssued.overdue === false,
    JSON.stringify({ cgv: voidCreditIssued.cgvVersion, due: voidCreditIssued.dueDate, overdue: voidCreditIssued.overdue }),
  );

  const voidIssued = await issueInvoice(inv.voided.id);
  const voided = await postAs(`/control/v1/operator/billing/invoices/${inv.voided.id}/void`, {
    reason: 'Annulation facture L27',
  });
  inv.voided = voided.body;
  t.check('facture annulée → statut VOID', voidIssued.status === 'ISSUED' && voided.body.status === 'VOID', voided.body.status);

  const issueEvents = await getJson('/control/v1/operator/audit?action=BILLING_INVOICE_ISSUED&limit=50');
  const mainEvent = issueEvents.items.find((e) => e.targetId === inv.main.id);
  const explicitEvent = issueEvents.items.find((e) => e.targetId === inv.voidCredit.id);
  t.check(
    'audit BILLING_INVOICE_ISSUED : metadata cgvVersion 2026.1 puis 2026.2',
    mainEvent?.metadata?.cgvVersion === '2026.1' && explicitEvent?.metadata?.cgvVersion === '2026.2',
    JSON.stringify([mainEvent?.metadata, explicitEvent?.metadata]),
  );
});

await t.run('multi-devise : paiement refusé sur devise différente ou invalide, devise omise = devise facture', async () => {
  await expectError(
    'paiement en USD sur facture EUR → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.main.id}/payments`,
    { amountMinor: 1200, method: 'BANK_TRANSFER', currency: 'USD', reason: 'Paiement devise différente' },
    400,
    'CC.VALIDATION_FAILED',
    'Payment currency must match invoice currency',
  );
  await expectError(
    'paiement avec devise invalide → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.main.id}/payments`,
    { amountMinor: 1200, method: 'BANK_TRANSFER', currency: '12', reason: 'Paiement devise invalide' },
    400,
    'CC.VALIDATION_FAILED',
    'Payment currency is invalid',
  );
  const paid = await payInvoice(inv.main.id, 1200, { currency: 'eur', reference: 'REF-EUR-1' });
  inv.main = paid;
  t.check(
    'paiement 1200 en devise normalisée EUR : encaissé 1200, solde 2800, statut ISSUED',
    paid.paidMinor === 1200 && paid.creditedMinor === 0 && paid.balanceMinor === 2800
      && paid.status === 'ISSUED' && paid.payments.at(-1)?.currency === 'EUR',
    JSON.stringify({ paid: paid.paidMinor, balance: paid.balanceMinor, status: paid.status }),
  );
  await expectError(
    'paiement supérieur au solde → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.main.id}/payments`,
    { amountMinor: 2801, method: 'BANK_TRANSFER', reason: 'Paiement supérieur au solde' },
    409,
    'CC.CONFLICT',
    'Payment exceeds invoice balance (2800 EUR)',
  );

  inv.usd = await newInvoice(state.subUsd, 'multi-devise');
  inv.usd = await issueInvoice(inv.usd.id, { cgvVersion: '2026.2' });
  t.check('facture USD 5000 + 10 % = 5500, devise USD, mention TVA 10 % : 5.00 USD',
    inv.usd.currency === 'USD' && inv.usd.totalMinor === 5500 && inv.usd.vatMention === 'TVA 10 % : 5.00 USD',
    JSON.stringify({ currency: inv.usd.currency, total: inv.usd.totalMinor, mention: inv.usd.vatMention }));
  await expectError(
    'paiement en EUR sur facture USD → 400 CC.VALIDATION_FAILED',
    `/control/v1/operator/billing/invoices/${inv.usd.id}/payments`,
    { amountMinor: 500, method: 'BANK_TRANSFER', currency: 'EUR', reason: 'Paiement EUR sur facture USD' },
    400,
    'CC.VALIDATION_FAILED',
    'Payment currency must match invoice currency',
  );
  inv.usd = await payInvoice(inv.usd.id, 5000, { reference: 'REF-USD-L27' });
  t.check('paiement 5000 sans devise explicite : devise facture USD, solde 500',
    inv.usd.paidMinor === 5000 && inv.usd.balanceMinor === 500 && inv.usd.currency === 'USD'
      && inv.usd.payments.at(-1)?.currency === 'USD',
    JSON.stringify({ paid: inv.usd.paidMinor, balance: inv.usd.balanceMinor }));
});

let note1;
let note2;
let note3;
let note4;
let note5;
let creditNoteKey;
let reminder1Key;
let reminder1Id;

await t.run('avoirs : validations, plafond au solde, calcul TVA, numérotation et idempotence', async () => {
  const path = `/control/v1/operator/billing/invoices/${inv.main.id}/credit-notes`;
  await expectError(
    'avoir sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    path,
    { subtotalMinor: 1000, reason: 'Avoir sans clé idempotente' },
    400,
    'CC.IDEMPOTENCY_REQUIRED',
    '',
    { noKey: true },
  );
  await expectError(
    'avoir sans step-up → 403 CC.STEP_UP_REQUIRED',
    path,
    { subtotalMinor: 1000, reason: 'Avoir sans step-up valide' },
    403,
    'CC.STEP_UP_REQUIRED',
    '',
    { stepUp: false },
  );
  await expectError(
    'avoir avec motif trop court → 400 CC.VALIDATION_FAILED',
    path,
    { subtotalMinor: 1000, reason: 'court' },
    400,
    'CC.VALIDATION_FAILED',
  );
  await expectError(
    'avoir avec sous-total nul → 400 CC.VALIDATION_FAILED',
    path,
    { subtotalMinor: 0, reason: 'Avoir sous-total nul refusé' },
    400,
    'CC.VALIDATION_FAILED',
  );
  await expectError(
    'avoir dépassant le solde restant (2400 → 2880 > 2800) → 409 CC.CONFLICT',
    path,
    { subtotalMinor: 2400, reason: 'Avoir supérieur au solde restant' },
    409,
    'CC.CONFLICT',
    'Credit note exceeds remaining invoice balance (2800 EUR)',
  );

  creditNoteKey = randomUUID();
  const created = await postAs(path, { subtotalMinor: 1000, reason: 'Avoir partiel facture L27' }, { key: creditNoteKey });
  note1 = created.body;
  t.check(
    `avoir partiel : numéro AV-${year}-000001, TVA 200, total 1200, émetteur opérateur`,
    note1.number === `AV-${year}-000001`
      && note1.invoiceId === inv.main.id
      && note1.invoiceNumber === inv.main.number
      && note1.customerId === state.customerEur
      && note1.customerName === customerEurName
      && note1.currency === 'EUR'
      && note1.subtotalMinor === 1000
      && note1.taxRateBp === 2000
      && note1.taxMinor === 200
      && note1.totalMinor === 1200
      && note1.reason === 'Avoir partiel facture L27'
      && note1.issuedBy === state.adminId
      && typeof note1.issuedAt === 'string',
    JSON.stringify(note1),
  );

  const replay = await postAs(path, { subtotalMinor: 1000, reason: 'Avoir partiel facture L27' }, { key: creditNoteKey });
  t.check('rejeu de la même clé : même avoir, aucun doublon',
    replay.body.id === note1.id && replay.body.number === note1.number,
    `${replay.body.id}/${replay.body.number}`);
  const auditNote = await getJson('/control/v1/operator/audit?action=CREDIT_NOTE_ISSUED&limit=50');
  const noteEvents = auditNote.items.filter((e) => e.targetId === note1.id);
  t.check(
    'audit CREDIT_NOTE_ISSUED unique, cible BILLING_CREDIT_NOTE, métadonnées complètes',
    noteEvents.length === 1
      && noteEvents[0].targetType === 'BILLING_CREDIT_NOTE'
      && noteEvents[0].actorId === state.adminId
      && noteEvents[0].metadata.invoiceId === inv.main.id
      && noteEvents[0].metadata.invoiceNumber === inv.main.number
      && noteEvents[0].metadata.number === note1.number
      && noteEvents[0].metadata.subtotalMinor === '1000'
      && noteEvents[0].metadata.taxMinor === '200'
      && noteEvents[0].metadata.totalMinor === '1200'
      && noteEvents[0].metadata.currency === 'EUR'
      && typeof noteEvents[0].metadata.operationId === 'string',
    JSON.stringify(noteEvents),
  );

  inv.main = await getJson(`/control/v1/operator/billing/invoices/${inv.main.id}`);
  t.check('facture après avoir : encaissé 1200, avoirs 1200, solde 1600',
    inv.main.paidMinor === 1200 && inv.main.creditedMinor === 1200 && inv.main.balanceMinor === 1600,
    JSON.stringify({ paid: inv.main.paidMinor, credited: inv.main.creditedMinor, balance: inv.main.balanceMinor }));

  await expectError(
    'paiement de 1700 après avoir (solde 1600) → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.main.id}/payments`,
    { amountMinor: 1700, method: 'BANK_TRANSFER', reason: 'Paiement supérieur au solde après avoir' },
    409,
    'CC.CONFLICT',
    'Payment exceeds invoice balance (1600 EUR)',
  );
  inv.main = await payInvoice(inv.main.id, 1600, { reference: 'REF-EUR-2' });
  t.check('paiement du solde restant 1600 : facture PAID, solde 0, payée 2800 / avoirs 1200',
    inv.main.status === 'PAID' && inv.main.balanceMinor === 0 && inv.main.paidMinor === 2800
      && inv.main.creditedMinor === 1200 && inv.main.paidAt !== null,
    JSON.stringify({ status: inv.main.status, paid: inv.main.paidMinor, credited: inv.main.creditedMinor }));

  await expectError(
    'paiement sur facture déjà payée → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.main.id}/payments`,
    { amountMinor: 1, method: 'BANK_TRANSFER', reason: 'Paiement sur facture soldée' },
    409,
    'CC.CONFLICT',
    'Invoice is already paid',
  );
  await expectError(
    'avoir sur facture PAID → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.main.id}/credit-notes`,
    { subtotalMinor: 100, reason: 'Avoir sur facture soldée refusé' },
    409,
    'CC.CONFLICT',
    'Credit note cannot be issued for invoice status PAID',
  );
  await expectError(
    'avoir sur facture VOID → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.voided.id}/credit-notes`,
    { subtotalMinor: 100, reason: 'Avoir sur facture annulée refusé' },
    409,
    'CC.CONFLICT',
    'Credit note cannot be issued for invoice status VOID',
  );

  const second = await postAs(`/control/v1/operator/billing/invoices/${inv.voidCredit.id}/credit-notes`, {
    subtotalMinor: 1000,
    reason: 'Avoir partiel avant relances',
  });
  note2 = second.body;
  t.check(`deuxième avoir numéroté AV-${year}-000002`, note2.number === `AV-${year}-000002`, note2.number);

  await expectError(
    'annulation d’une facture portant un avoir → 409 CC.CONFLICT',
    `/control/v1/operator/billing/invoices/${inv.voidCredit.id}/void`,
    { reason: 'Annulation refusée avec avoir' },
    409,
    'CC.CONFLICT',
    'Invoice with issued credit notes cannot be voided',
  );

  note4 = (await postAs(`/control/v1/operator/billing/invoices/${inv.usd.id}/credit-notes`, {
    subtotalMinor: 416,
    reason: 'Avoir multi-devise L27',
  })).body;
  t.check(`avoir USD : AV-${year}-000003, TVA 10 % = 42, total 458, devise USD`,
    note4.number === `AV-${year}-000003` && note4.currency === 'USD'
      && note4.taxMinor === 42 && note4.totalMinor === 458 && note4.taxRateBp === 1000,
    JSON.stringify(note4));
  inv.usd = await getJson(`/control/v1/operator/billing/invoices/${inv.usd.id}`);
  t.check('facture USD après avoir : encaissé 5000, avoirs 458, solde 42',
    inv.usd.paidMinor === 5000 && inv.usd.creditedMinor === 458 && inv.usd.balanceMinor === 42,
    JSON.stringify({ paid: inv.usd.paidMinor, credited: inv.usd.creditedMinor, balance: inv.usd.balanceMinor }));
});

await t.run('relances manuelles : éligibilité, niveaux 1→3, plafond, rejeu et arrêt sur solde nul', async () => {
  const path = `/control/v1/operator/billing/invoices/${inv.voidCredit.id}/reminders`;
  await expectError(
    'relance sur facture non échue → 409 CC.CONFLICT',
    path,
    { reason: 'Relance avant échéance refusée' },
    409,
    'CC.CONFLICT',
    'Invoice is not eligible for dunning',
  );

  psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -2)}'::date where id = '${inv.voidCredit.id}'`);
  inv.voidCredit = await getJson(`/control/v1/operator/billing/invoices/${inv.voidCredit.id}`);
  t.check('facture échue depuis 2 jours : overdue true, solde 2800',
    inv.voidCredit.overdue === true && inv.voidCredit.balanceMinor === 2800,
    JSON.stringify({ overdue: inv.voidCredit.overdue, balance: inv.voidCredit.balanceMinor }));

  await expectError(
    'relance sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    path,
    { reason: 'Relance sans clé idempotente' },
    400,
    'CC.IDEMPOTENCY_REQUIRED',
    '',
    { noKey: true },
  );
  await expectError(
    'clé d’avoir réutilisée pour une relance → 409 CC.CONFLICT',
    path,
    { reason: 'Relance avec clé détournée' },
    409,
    'CC.CONFLICT',
    'Idempotency key already used for another operation',
    { key: creditNoteKey },
  );

  reminder1Key = randomUUID();
  const level1 = await postAs(path, { reason: 'Relance manuelle niveau 1 L27' }, { key: reminder1Key });
  reminder1Id = level1.body.id;
  t.check(
    'relance manuelle niveau 1 : MANUAL, créée par l’opérateur, numéro de facture',
    level1.body.level === 1
      && level1.body.trigger === 'MANUAL'
      && level1.body.createdBy === state.adminId
      && level1.body.invoiceId === inv.voidCredit.id
      && level1.body.invoiceNumber === inv.voidCredit.number
      && level1.body.reason === 'Relance manuelle niveau 1 L27'
      && typeof level1.body.createdAt === 'string',
    JSON.stringify(level1.body),
  );
  const replay = await postAs(path, { reason: 'Relance manuelle niveau 1 L27' }, { key: reminder1Key });
  t.check('rejeu de la clé de relance : même relance niveau 1',
    replay.body.id === reminder1Id && replay.body.level === 1,
    `${replay.body.id}/${replay.body.level}`);
  const level2 = await postAs(path, { reason: 'Relance manuelle niveau 2 L27' });
  const level3 = await postAs(path, { reason: 'Relance manuelle niveau 3 L27' });
  t.check('relances manuelles niveau 2 puis 3', level2.body.level === 2 && level3.body.level === 3,
    `${level2.body.level}/${level3.body.level}`);
  await expectError(
    'quatrième relance manuelle → 409 CC.CONFLICT (plafond niveau 3)',
    path,
    { reason: 'Relance manuelle au-delà du niveau 3' },
    409,
    'CC.CONFLICT',
    'Maximum reminder level already reached',
  );

  const list = await getJson(path);
  t.check(
    'historique de relances : 3 relances MANUAL ordonnées niveaux 1, 2, 3',
    Array.isArray(list) && list.length === 3
      && list.map((r) => r.level).join(',') === '1,2,3'
      && list.every((r) => r.trigger === 'MANUAL' && r.createdBy === state.adminId && r.invoiceId === inv.voidCredit.id),
    JSON.stringify(list.map((r) => [r.level, r.trigger, r.createdBy])),
  );

  const manualEvents = await getJson('/control/v1/operator/audit?action=INVOICE_REMINDER_SENT&limit=50');
  const invoiceManual = manualEvents.items.filter((e) => e.targetId === inv.voidCredit.id);
  t.check(
    'audit INVOICE_REMINDER_SENT manuel : 3 événements uniques (rejeu sans doublon), niveaux 1..3, trigger MANUAL, J+2',
    invoiceManual.length === 3
      && invoiceManual.map((e) => e.metadata?.level).sort().join(',') === '1,2,3'
      && invoiceManual.every((e) => e.actorType === 'OPERATOR'
        && e.actorId === state.adminId
        && e.targetType === 'BILLING_INVOICE'
        && e.metadata?.trigger === 'MANUAL'
        && e.metadata?.number === inv.voidCredit.number
        && e.metadata?.overdueDays === '2'
        && typeof e.metadata?.reminderId === 'string'
        && typeof e.metadata?.operationId === 'string'),
    JSON.stringify(invoiceManual.map((e) => e.metadata)),
  );

  note3 = (await postAs(`/control/v1/operator/billing/invoices/${inv.voidCredit.id}/credit-notes`, {
    subtotalMinor: 2333,
    reason: 'Avoir solde total facture L27',
  })).body;
  t.check(`avoir de solde : AV-${year}-000004, TVA 467, total 2800`,
    note3.number === `AV-${year}-000004` && note3.taxMinor === 467 && note3.totalMinor === 2800,
    JSON.stringify({ number: note3.number, tax: note3.taxMinor, total: note3.totalMinor }));
  inv.voidCredit = await getJson(`/control/v1/operator/billing/invoices/${inv.voidCredit.id}`);
  t.check('facture entièrement créditée : avoirs 4000, solde 0, overdue false, statut ISSUED',
    inv.voidCredit.creditedMinor === 4000 && inv.voidCredit.balanceMinor === 0
      && inv.voidCredit.overdue === false && inv.voidCredit.status === 'ISSUED',
    JSON.stringify({ credited: inv.voidCredit.creditedMinor, balance: inv.voidCredit.balanceMinor, overdue: inv.voidCredit.overdue }));
  await expectError(
    'relance sur facture entièrement créditée (solde 0) → 409 CC.CONFLICT',
    path,
    { reason: 'Relance sur solde nul refusée' },
    409,
    'CC.CONFLICT',
    'Invoice is not eligible for dunning',
  );
});

await t.run('avoirs et relances : lecture, détail, filtres, pagination et 404', async () => {
  inv.schedCredited = await newInvoice(state.subEur, 'credit-total');
  inv.schedCredited = await issueInvoice(inv.schedCredited.id, { dueDate: today });
  note5 = (await postAs(`/control/v1/operator/billing/invoices/${inv.schedCredited.id}/credit-notes`, {
    subtotalMinor: 3333,
    reason: 'Avoir total avant planificateur',
  })).body;
  t.check(`cinquième avoir numéroté AV-${year}-000005, total 4000`,
    note5.number === `AV-${year}-000005` && note5.totalMinor === 4000,
    `${note5.number}/${note5.totalMinor}`);
  inv.schedCredited = await getJson(`/control/v1/operator/billing/invoices/${inv.schedCredited.id}`);
  t.check('facture créditée en totalité : solde 0, overdue false, statut ISSUED',
    inv.schedCredited.balanceMinor === 0 && inv.schedCredited.overdue === false && inv.schedCredited.status === 'ISSUED',
    JSON.stringify({ balance: inv.schedCredited.balanceMinor, overdue: inv.schedCredited.overdue, status: inv.schedCredited.status }));
  psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -20)}'::date where id = '${inv.schedCredited.id}'`);

  const detail = await getJson(`/control/v1/operator/billing/credit-notes/${note1.id}`);
  t.check('détail avoir : identique à la liste de l’avoir créé',
    detail.id === note1.id && detail.number === note1.number && detail.totalMinor === 1200 && detail.issuedBy === state.adminId,
    JSON.stringify(detail));

  const byInvoice = await getJson(`/control/v1/operator/billing/credit-notes?invoiceId=${inv.voidCredit.id}&limit=100`);
  t.check('avoir filtre facture : 2 avoirs de invVoidCredit',
    byInvoice.items.length === 2 && byInvoice.items.every((n) => n.invoiceId === inv.voidCredit.id)
      && byInvoice.nextCursor == null,
    JSON.stringify(byInvoice.items.map((n) => n.number)));

  const byUsdCustomer = await getJson(`/control/v1/operator/billing/credit-notes?customerId=${state.customerUsd}&limit=100`);
  t.check('avoir filtre client USD : uniquement l’avoir USD',
    byUsdCustomer.items.length === 1 && byUsdCustomer.items[0].id === note4.id,
    JSON.stringify(byUsdCustomer.items.map((n) => n.number)));

  const page1 = await getJson('/control/v1/operator/billing/credit-notes?limit=2');
  t.check('pagination avoirs page 1 : 2 éléments et curseur', page1.items.length === 2 && typeof page1.nextCursor === 'string',
    JSON.stringify({ count: page1.items.length, next: page1.nextCursor }));
  const page2 = await getJson(`/control/v1/operator/billing/credit-notes?limit=2&cursor=${encodeURIComponent(page1.nextCursor)}`);
  t.check('pagination avoirs page 2 : 2 éléments et curseur', page2.items.length === 2 && typeof page2.nextCursor === 'string',
    JSON.stringify({ count: page2.items.length, next: page2.nextCursor }));
  const page3 = await getJson(`/control/v1/operator/billing/credit-notes?limit=2&cursor=${encodeURIComponent(page2.nextCursor)}`);
  const collected = [...page1.items, ...page2.items, ...page3.items].map((n) => n.id);
  t.check('pagination avoirs page 3 : 1 élément, aucun curseur, 5 identifiants uniques',
    page3.items.length === 1 && page3.nextCursor == null && new Set(collected).size === 5,
    JSON.stringify({ count: page3.items.length, ids: collected.length }));

  const badCursor = await admin.get('/control/v1/operator/billing/credit-notes?cursor=bad');
  t.check('curseur d’avoir invalide → 400 CC.VALIDATION_FAILED',
    badCursor.status === 400 && badCursor.body.code === 'CC.VALIDATION_FAILED',
    `${badCursor.status} ${code(badCursor.body)}`);
  const unknownNote = await admin.get(`/control/v1/operator/billing/credit-notes/${randomUUID()}`);
  t.check('avoir inconnu → 404 CC.NOT_FOUND',
    unknownNote.status === 404 && unknownNote.body.code === 'CC.NOT_FOUND',
    `${unknownNote.status} ${code(unknownNote.body)}`);
  const unknownReminders = await admin.get(`/control/v1/operator/billing/invoices/${randomUUID()}/reminders`);
  t.check('relances d’une facture inconnue → 404 CC.NOT_FOUND',
    unknownReminders.status === 404 && unknownReminders.body.code === 'CC.NOT_FOUND',
    `${unknownReminders.status} ${code(unknownReminders.body)}`);
});

await t.run('export comptable CSV : en-têtes, déterminisme, SHA-256, ventilation par devise, troncature', async () => {
  const from = addDays(today, -1);
  const to = addDays(today, 1);
  const fullQuery = `?from=${from}&to=${to}`;
  const full1 = await exportAccounting(fullQuery);
  const full2 = await exportAccounting(fullQuery);
  const fullRows = parseCsv(full1.text);
  const fullSha = sha256(full1.text);
  const expectedHeader = 'entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference';
  t.check(
    'export complet : 200 text/csv UTF-8, pièce jointe billing-accounting-from-to.csv, Cache-Control no-store',
    full1.status === 200
      && (full1.headers.get('content-type') ?? '').toLowerCase().includes('text/csv')
      && (full1.headers.get('content-type') ?? '').toUpperCase().includes('UTF-8')
      && full1.headers.get('content-disposition') === `attachment; filename="billing-accounting-${from}-${to}.csv"`
      && full1.headers.get('cache-control') === 'no-store',
    JSON.stringify({
      status: full1.status,
      type: full1.headers.get('content-type'),
      disposition: full1.headers.get('content-disposition'),
      cache: full1.headers.get('cache-control'),
    }),
  );
  t.check(
    'export complet : en-tête CSV exact et CRLF',
    fullRows[0]?.join(',') === expectedHeader && full1.text.endsWith('\r\n') && full1.text.includes('\r\n'),
    JSON.stringify(fullRows[0]),
  );
  t.check(
    'export complet tronqué à 5 lignes (maxRows=5) : X-Report-Row-Count 5, X-Report-Truncated true, 5 lignes de données',
    full1.headers.get('x-report-row-count') === '5'
      && full1.headers.get('x-report-truncated') === 'true'
      && fullRows.length === 6,
    JSON.stringify({ rows: full1.headers.get('x-report-row-count'), truncated: full1.headers.get('x-report-truncated'), lines: fullRows.length }),
  );
  t.check(
    'X-Export-SHA256 = SHA-256 hexadécimal du corps CSV',
    full1.headers.get('x-export-sha256') === fullSha && /^[0-9a-f]{64}$/.test(fullSha),
    full1.headers.get('x-export-sha256'),
  );
  t.check('export complet répété strictement identique (déterminisme)',
    full2.status === 200 && full2.text === full1.text && full2.headers.get('x-export-sha256') === fullSha,
    `${fullSha} / ${sha256(full2.text)}`);

  const usdQuery = `?from=${from}&to=${to}&currency=USD`;
  const usd = await exportAccounting(usdQuery);
  const usdRows = csvObjects(usd.text);
  const usdSha = sha256(usd.text);
  t.check(
    'export USD : 3 lignes non tronquées, ventilation par devise uniquement USD',
    usd.status === 200
      && usd.headers.get('x-report-row-count') === '3'
      && usd.headers.get('x-report-truncated') === 'false'
      && usdRows.length === 3
      && usdRows.every((r) => r.currency === 'USD')
      && usd.headers.get('x-export-sha256') === usdSha,
    JSON.stringify(usdRows),
  );
  t.check(
    'export USD ordonné INVOICE, CREDIT_NOTE, PAYMENT sur la même date',
    usdRows.map((r) => r.type).join(',') === 'INVOICE,CREDIT_NOTE,PAYMENT'
      && usdRows.every((r) => r.entryDate === today && r.invoiceNumber === inv.usd.number && r.customerName === customerUsdName),
    JSON.stringify(usdRows.map((r) => [r.entryDate, r.type, r.number])),
  );
  t.check(
    'ligne facture USD : 5000 / 10 bp / 500 / 5500, référence CGV 2026.2',
    usdRows[0].number === inv.usd.number && usdRows[0].subtotalMinor === '5000'
      && usdRows[0].taxRateBp === '1000' && usdRows[0].taxMinor === '500' && usdRows[0].totalMinor === '5500'
      && usdRows[0].reference === '2026.2',
    JSON.stringify(usdRows[0]),
  );
  t.check(
    'ligne avoir USD : montants négatifs -416 / 42 / -458, numéro AV',
    usdRows[1].number === note4.number && usdRows[1].subtotalMinor === '-416'
      && usdRows[1].taxRateBp === '1000' && usdRows[1].taxMinor === '-42' && usdRows[1].totalMinor === '-458'
      && usdRows[1].reference === 'Avoir multi-devise L27',
    JSON.stringify(usdRows[1]),
  );
  t.check(
    'ligne paiement USD : 0 / 0 / 0 / 5000, référence méthode:référence',
    usdRows[2].subtotalMinor === '0' && usdRows[2].taxRateBp === '0' && usdRows[2].taxMinor === '0'
      && usdRows[2].totalMinor === '5000' && usdRows[2].reference === 'BANK_TRANSFER:REF-USD-L27',
    JSON.stringify(usdRows[2]),
  );
  const lower = await exportAccounting(`?from=${from}&to=${to}&currency=usd`);
  t.check('filtre devise minuscule usd normalisé en USD : export identique',
    lower.status === 200 && lower.text === usd.text && lower.headers.get('x-export-sha256') === usdSha,
    `${lower.status}`);

  for (const [name, query, detailPart] of [
    ['export sans date de fin → 400 CC.VALIDATION_FAILED', `?from=${from}`, 'from and to are required'],
    ['export avec from > to → 400 CC.VALIDATION_FAILED', `?from=${to}&to=${from}`, 'from must not be after to'],
    ['export sur plus de 366 jours → 400 CC.VALIDATION_FAILED', `?from=${addDays(today, -367)}&to=${today}`, 'cannot exceed 366 days'],
    ['export avec devise invalide → 400 CC.VALIDATION_FAILED', `?from=${from}&to=${to}&currency=EURO`, 'Invalid currency filter'],
  ]) {
    const bad = await exportAccounting(query);
    let body = {};
    try {
      body = JSON.parse(bad.text);
    } catch {
      // corps non JSON
    }
    t.check(name, bad.status === 400 && body.code === 'CC.VALIDATION_FAILED' && (body.detail ?? '').includes(detailPart),
      `${bad.status} ${bad.text.slice(0, 200)}`);
  }
  const anonymous = await exportAccounting(fullQuery, '');
  t.check('export comptable sans session → 401', anonymous.status === 401, String(anonymous.status));

  const exportEvents = await getJson('/control/v1/operator/audit?action=ACCOUNTING_EXPORT_GENERATED&limit=50');
  const mine = exportEvents.items.filter((e) => e.actorId === state.adminId);
  const fullEvent = mine.find((e) => e.metadata?.sha256 === fullSha);
  const usdEvent = mine.find((e) => e.metadata?.sha256 === usdSha);
  t.check(
    'audit ACCOUNTING_EXPORT_GENERATED : cible BILLING/accounting-export, période, devise, compteurs, troncature, empreinte',
    mine.length >= 4
      && mine.every((e) => e.targetType === 'BILLING' && e.targetId === 'accounting-export')
      && fullEvent?.metadata?.from === from && fullEvent?.metadata?.to === to
      && fullEvent?.metadata?.currency === '' && fullEvent?.metadata?.rowCount === '5'
      && fullEvent?.metadata?.truncated === 'true'
      && usdEvent?.metadata?.currency === 'USD' && usdEvent?.metadata?.rowCount === '3'
      && usdEvent?.metadata?.truncated === 'false',
    JSON.stringify({ count: mine.length, full: fullEvent?.metadata, usd: usdEvent?.metadata }),
  );
});

await t.run('console Angular, contrats et documentation L27 présents et alignés', async () => {
  const read = (relative) => readFileSync(join(repoRoot, relative), 'utf8');
  const page = read('frontend/src/app/pages/billing-page.ts');
  const api = read('frontend/src/app/core/api.service.ts');
  t.check(
    'console Facturation : sections Avoirs, Relances, Export comptable et formulaires CGV/devise',
    ['Avoirs', 'Relances', 'Export comptable', 'inv-cn-amount', 'inv-cn-submit', 'inv-rem-reason',
      'inv-rem-submit', 'bil-export-from', 'bil-export-to', 'bil-export-currency', 'bil-export-submit',
      'inv-issue-cgv', 'vatMention', 'cgvVersion'].every((m) => page.includes(m)),
    'marqueur console manquant',
  );
  t.check(
    'client API Angular : méthodes avoirs, relances et export comptable',
    ['issueBillingCreditNote', 'listBillingCreditNotes', 'sendBillingReminder', 'listBillingReminders',
      'exportBillingAccounting', '/billing/accounting-export', '/credit-notes'].every((m) => api.includes(m)),
    'marqueur API manquant',
  );
  const adr = read('docs/adr/CC-ADR-037-facturation-avancee.md');
  t.check('CC-ADR-037 présente (L27, V21, règles pures, preuves)',
    adr.includes('CC-ADR-037') && adr.includes('L27') && adr.includes('V21') && adr.includes('billing-advanced-e2e'),
    'ADR-037 incomplète');
  t.check('index ADR : entrée CC-ADR-037', read('docs/adr/README.md').includes('CC-ADR-037'), 'entrée absente');
  const openapi = read('docs/contracts/control-v1.openapi.yaml');
  t.check(
    'OpenAPI 0.27.0-draft : chemins avoirs, relances, export et schémas enrichis',
    ['0.27.0-draft', '/operator/billing/invoices/{id}/credit-notes', '/operator/billing/credit-notes',
      '/operator/billing/invoices/{id}/reminders', '/operator/billing/accounting-export',
      'creditedMinor', 'cgvVersion', 'vatMention', 'CreditNoteRequest', 'BillingCreditNote', 'BillingReminder']
      .every((m) => openapi.includes(m)),
    'contrat OpenAPI incomplet',
  );
  const contracts = read('docs/contracts/CONTRACTS-CONTROL-V1.md');
  t.check('CONTRACTS §3.26 : avoirs, relances, export comptable, multi-devise',
    contracts.includes('3.26') && contracts.includes('credit-notes') && contracts.includes('reminders')
      && contracts.includes('accounting-export') && contracts.includes('ACCOUNTING_EXPORT_GENERATED'),
    'CONTRACTS incomplet');
  const dataModel = read('docs/blueprint/DATA-MODEL-CC.md');
  t.check('DATA-MODEL : V21, cc_billing_credit_note, cc_billing_reminder, cgv_version',
    ['V21', 'cc_billing_credit_note', 'cc_billing_reminder', 'cgv_version'].every((m) => dataModel.includes(m)),
    'modèle de données incomplet');
  const architecture = read('docs/blueprint/ARCHITECTURE-CC.md');
  t.check('ARCHITECTURE : module facturation L27 et chaîne V1–V21',
    architecture.includes('L27') && architecture.includes('V1–V21')
      && architecture.includes('cc_billing_credit_note') && architecture.includes('cc_billing_reminder'),
    'architecture incomplète');
  t.check('THREAT-MODEL : T-47', read('docs/blueprint/THREAT-MODEL.md').includes('T-47'), 'T-47 absent');
  t.check('RISK-REGISTER : R-28', read('docs/RISK-REGISTER.md').includes('R-28'), 'R-28 absent');
  const plan = read('docs/PLAN-LOTS.md');
  t.check('PLAN-LOTS : L27 facturation avancée', plan.includes('L27') && /facturation avancée/i.test(plan), 'L27 absent');
  const gate = read('docs/GATE-6-VALIDATION.md');
  t.check('GATE-6-VALIDATION : preuve billing-advanced-e2e L27',
    gate.includes('billing-advanced-e2e') && gate.includes('L27'), 'preuve L27 absente');
  const runbook = read('docs/runbooks/BILLING.md');
  t.check('runbook BILLING.md : TVA/CGV, avoirs, relances, export, diagnostic',
    runbook.includes('CC_BILLING_DUNNING_ENABLED') && runbook.includes('accounting-export')
      && runbook.includes('CC-ADR-037') && read('docs/runbooks/README.md').includes('BILLING.md'),
    'runbook incomplet');
  t.check('README : lot L27', read('README.md').includes('L27'), 'README sans L27');
  const envExample = read('.env.example');
  t.check(
    '.env.example : variables CC_BILLING_DEFAULT_DUE_DAYS, CGV, DUNNING et EXPORT_MAX_ROWS',
    ['CC_BILLING_DEFAULT_DUE_DAYS', 'CC_BILLING_CGV_VERSION', 'CC_BILLING_DUNNING_ENABLED',
      'CC_BILLING_DUNNING_INTERVAL_MS', 'CC_BILLING_DUNNING_INITIAL_DELAY_MS', 'CC_BILLING_DUNNING_DAYS',
      'CC_BILLING_DUNNING_BATCH_SIZE', 'CC_BILLING_ACCOUNTING_EXPORT_MAX_ROWS'].every((m) => envExample.includes(m)),
    'variable .env.example manquante',
  );
  t.check('BACKUP-RESTORE et ADR-034 alignés sur la chaîne V1–V21',
    read('docs/runbooks/BACKUP-RESTORE.md').includes('V1–V21')
      && read('docs/adr/CC-ADR-034-external-supervision-production.md').includes('V1–V21'),
    'chaîne V1–V21 absente');
});

// ---- Fixtures supplémentaires pour le planificateur (désactivé en phase 1) ----

inv.schedA = await newInvoice(state.subEur, 'planificateur-A');
inv.schedA = await issueInvoice(inv.schedA.id, { dueDate: today });
psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -16)}'::date where id = '${inv.schedA.id}'`);

inv.schedB = await newInvoice(state.subEur, 'planificateur-B');
inv.schedB = await issueInvoice(inv.schedB.id, { dueDate: today });
psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -6)}'::date where id = '${inv.schedB.id}'`);
const bManual = await postAs(`/control/v1/operator/billing/invoices/${inv.schedB.id}/reminders`, {
  reason: 'Relance manuelle préalable B',
});
t.check('fixture B : relance manuelle niveau 1 avant planificateur',
  bManual.body.level === 1 && bManual.body.trigger === 'MANUAL', JSON.stringify(bManual.body));
psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -11)}'::date where id = '${inv.schedB.id}'`);

inv.schedPaid = await newInvoice(state.subEur, 'planificateur-soldee');
inv.schedPaid = await issueInvoice(inv.schedPaid.id, { dueDate: today });
inv.schedPaid = await payInvoice(inv.schedPaid.id, 4000);
psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -20)}'::date where id = '${inv.schedPaid.id}'`);

inv.schedVoid = await newInvoice(state.subEur, 'planificateur-annulee');
inv.schedVoid = await issueInvoice(inv.schedVoid.id, { dueDate: today });
inv.schedVoid = (await postAs(`/control/v1/operator/billing/invoices/${inv.schedVoid.id}/void`, {
  reason: 'Annulation avant planificateur',
})).body;
psql(database, `update cc_billing_invoice set due_date = '${addDays(today, -20)}'::date where id = '${inv.schedVoid.id}'`);

await t.run('planificateur de relances : niveaux AUTOMATIC, complément sans doublon, arrêt sur soldes nuls', async () => {
  server.stop();
  await sleep(700);
  const schedulerEnv = backendEnv({
    database,
    secrets,
    port,
    extra: {
      ...extra,
      CC_BILLING_DUNNING_ENABLED: 'true',
      CC_BILLING_DUNNING_INITIAL_DELAY_MS: '800',
      CC_BILLING_DUNNING_INTERVAL_MS: '500',
    },
  });
  server = await startBackend({ env: schedulerEnv, label: 'backend facturation avancée planificateur L27' });
  state.base = server.baseUrl;
  await openAdmin('198.51.100.161');

  async function waitFor(check, timeoutMs = 25000) {
    const deadline = Date.now() + timeoutMs;
    let last;
    while (Date.now() < deadline) {
      last = await check();
      if (last?.done) {
        return last.value;
      }
      await sleep(300);
    }
    return last?.value ?? null;
  }

  const schedA = await waitFor(async () => {
    const list = await getJson(`/control/v1/operator/billing/invoices/${inv.schedA.id}/reminders`);
    return { done: list.length >= 3, value: list };
  });
  t.check(
    'facture A (J+16) : relances automatiques niveaux 1, 2, 3, créées par le système',
    Array.isArray(schedA) && schedA.length === 3
      && schedA.map((r) => r.level).join(',') === '1,2,3'
      && schedA.every((r) => r.trigger === 'AUTOMATIC' && r.createdBy == null
        && /^Relance automatique niveau [123] \(J\+\d+\)$/.test(r.reason)),
    JSON.stringify(schedA?.map((r) => [r.level, r.trigger, r.createdBy, r.reason])),
  );
  const schedB = await waitFor(async () => {
    const list = await getJson(`/control/v1/operator/billing/invoices/${inv.schedB.id}/reminders`);
    return { done: list.length >= 2, value: list };
  });
  t.check(
    'facture B (niveau 1 manuel, J+11) : complément automatique niveau 2 uniquement, niveau 1 conservé',
    Array.isArray(schedB) && schedB.length === 2
      && schedB[0].level === 1 && schedB[0].trigger === 'MANUAL' && schedB[0].createdBy === state.adminId
      && schedB[1].level === 2 && schedB[1].trigger === 'AUTOMATIC' && schedB[1].createdBy == null,
    JSON.stringify(schedB?.map((r) => [r.level, r.trigger, r.createdBy])),
  );

  await sleep(2200);
  const stableA = await getJson(`/control/v1/operator/billing/invoices/${inv.schedA.id}/reminders`);
  const stableB = await getJson(`/control/v1/operator/billing/invoices/${inv.schedB.id}/reminders`);
  t.check('plusieurs passages du planificateur : aucun doublon (A=3, B=2)',
    stableA.length === 3 && stableB.length === 2,
    `A=${stableA.length} B=${stableB.length}`);

  for (const [label, invoiceId] of [
    ['facture payée PAID', inv.schedPaid.id],
    ['facture entièrement créditée (solde 0)', inv.schedCredited.id],
    ['facture annulée VOID', inv.schedVoid.id],
    ['facture USD non échue', inv.usd.id],
    ['facture main soldée', inv.main.id],
  ]) {
    const list = await getJson(`/control/v1/operator/billing/invoices/${invoiceId}/reminders`);
    t.check(`aucune relance automatique pour ${label}`, list.length === 0, JSON.stringify(list.map((r) => [r.level, r.trigger])));
  }
  const voidCreditAfter = await getJson(`/control/v1/operator/billing/invoices/${inv.voidCredit.id}/reminders`);
  t.check('facture entièrement créditée après 3 relances manuelles : toujours 3 relances',
    voidCreditAfter.length === 3, String(voidCreditAfter.length));

  const events = await getJson('/control/v1/operator/audit?action=INVOICE_REMINDER_SENT&limit=50');
  const systemEvents = events.items.filter((e) => e.actorType === 'SYSTEM');
  const levelList = (invoiceId) => systemEvents
    .filter((e) => e.targetId === invoiceId)
    .map((e) => e.metadata?.level)
    .sort()
    .join(',');
  t.check(
    'audit SYSTEM INVOICE_REMINDER_SENT : acteur dunning-scheduler, A niveaux 1,2,3, B niveau 2, trigger AUTOMATIC',
    systemEvents.length === 4
      && systemEvents.every((e) => e.actorType === 'SYSTEM'
        && e.actorId === 'dunning-scheduler'
        && e.targetType === 'BILLING_INVOICE'
        && e.metadata?.trigger === 'AUTOMATIC'
        && typeof e.metadata?.reminderId === 'string'
        && Number(e.metadata?.overdueDays) > 0)
      && levelList(inv.schedA.id) === '1,2,3'
      && levelList(inv.schedB.id) === '2',
    JSON.stringify(systemEvents.map((e) => [e.targetId, e.actorId, e.metadata])),
  );
});

await t.run('chaîne d’audit intacte après avoirs, relances planifiées et exports (--verify-audit)', async () => {
  await sleep(1200);
  const chain = verifyAuditChain(primaryEnv);
  t.check('chaîne d’audit valide (--verify-audit)',
    chain.ok,
    `exit ${chain.status} / ${chain.events} événements`);
});

const ok = t.summary('E2E facturation avancée L27');
server?.stop();
process.exit(ok ? 0 : 1);
