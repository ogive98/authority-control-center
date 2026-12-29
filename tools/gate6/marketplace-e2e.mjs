// Test de bout en bout L9.2 / CC-ADR-018 (Marketplace) : éditeurs, fiches, versions,
// revue de sécurité, certification, publication signée Ed25519, catalogue, droits
// commerciaux, distribution signée à l'agent. Base jetable obligatoire (cc-gate6-pg).
// Usage : node tools/gate6/marketplace-e2e.mjs
import { createPublicKey, randomUUID, verify } from 'node:crypto';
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
  signedAgentRequest,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_MARKETPLACE_DATABASE ?? 'authority_cc_gate6_marketplace';
const email = 'marketplace-e2e@example.test';
const password = 'Marketplace-E2E-Password-2026!';
const reason = 'Test marketplace L9.2';
const sha = 'a'.repeat(64);

const t = assertions();
const secrets = disposableSecrets();
const state = { base: '', totpSecret: '', customerId: '', instanceId: '', installation: '', keys: null };

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function canonicalJson(value) {
  if (value === null || typeof value !== 'object') {
    return JSON.stringify(value);
  }
  if (Array.isArray(value)) {
    return `[${value.map(canonicalJson).join(',')}]`;
  }
  return `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonicalJson(value[key])}`).join(',')}}`;
}

console.log(`E2E Marketplace L9.2 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8103 });

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database, "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success");
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend marketplace' });
  state.base = server.baseUrl;
});

let admin;
const sec = (path, body, { idem = randomUUID(), stepUp = true, raw = false } = {}) =>
  admin.post(path, body, {
    ...(raw ? {} : { stepUpCode: totp(state.totpSecret) }),
    ...(idem === null ? {} : { idempotencyKey: idem }),
    ...(stepUp === false ? { stepUpCode: undefined } : {}),
  });

await t.run('session et contexte client / instance / agent', async () => {
  admin = operatorClient(state.base);
  const login = await admin.login(email, password, { 'X-Forwarded-For': '198.51.100.20' });
  const mfa = await admin.verifyMfa(login.body.mfaToken, totp(state.totpSecret));
  t.check('session opérateur ouverte', mfa.status === 200, `statut ${mfa.status} ${code(mfa.body)}`);
  const customer = await sec('/control/v1/operator/customers', { name: 'Client Marketplace', reason });
  t.check('client créé', [200, 201].includes(customer.status), `statut ${customer.status} ${code(customer.body)}`);
  state.customerId = customer.body.id;
  const instance = await sec('/control/v1/operator/instances',
    { customerId: state.customerId, name: 'Instance Marketplace', editionCode: 'pro', environment: 'production', reason });
  t.check('instance créée (édition pro)', [200, 201].includes(instance.status), `statut ${instance.status} ${code(instance.body)}`);
  state.instanceId = instance.body.id;
  const token = await sec(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  t.check('jeton d’enrôlement émis', [200, 201].includes(token.status), `statut ${token.status} ${code(token.body)}`);
  state.keys = agentKeys();
  const enrolled = await enroll(state.base, token.body.token, state.keys);
  t.check('installation enrôlée', [200, 201].includes(enrolled.status), `statut ${enrolled.status} ${code(enrolled.body)}`);
  state.installation = enrolled.body.installationId;
});

let officialPublisher;
let partnerPublisher;
const idemPublisher = 'idem-pub-' + randomUUID();
await t.run('éditeurs : idempotence, step-up, suspension', async () => {
  const bad = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'AUTHORITY', kind: 'OFFICIAL', reason }, { idem: null });
  t.check('création sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    bad.status === 400 && bad.body.code === 'CC.IDEMPOTENCY_REQUIRED', `${bad.status} ${code(bad.body)}`);
  const noStep = await admin.post('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'AUTHORITY', kind: 'OFFICIAL', reason }, { idempotencyKey: 'idem-nostep-' + randomUUID() });
  t.check('création sans step-up → 403 CC.STEP_UP_REQUIRED',
    noStep.status === 403 && noStep.body.code === 'CC.STEP_UP_REQUIRED', `${noStep.status} ${code(noStep.body)}`);
  const badKind = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'AUTHORITY', kind: 'ROOT', reason });
  t.check('type d’éditeur inconnu → 400 CC.VALIDATION_FAILED',
    badKind.status === 400 && badKind.body.code === 'CC.VALIDATION_FAILED', `${badKind.status} ${code(badKind.body)}`);
  const created = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'AUTHORITY', kind: 'OFFICIAL', reason }, { idem: idemPublisher });
  officialPublisher = created.body;
  t.check('éditeur officiel créé ACTIVE', created.status === 200 && created.body.status === 'ACTIVE'
    && created.body.code === 'authority', `${created.status} ${code(created.body)}`);
  const replay = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'AUTHORITY', kind: 'OFFICIAL', reason }, { idem: idemPublisher });
  t.check('rejeu idempotent : même éditeur', replay.status === 200 && replay.body.id === officialPublisher.id,
    `${replay.status} ${code(replay.body)}`);
  const dup = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'authority', name: 'Doublon', kind: 'PARTNER', reason });
  t.check('code éditeur déjà pris → 409 CC.CONFLICT', dup.status === 409 && dup.body.code === 'CC.CONFLICT',
    `${dup.status} ${code(dup.body)}`);
  const partner = await sec('/control/v1/operator/marketplace/publishers',
    { code: 'partenaire-x', name: 'Partenaire X', kind: 'PARTNER', contactEmail: 'partenaire@example.test', reason });
  partnerPublisher = partner.body;
  t.check('éditeur partenaire créé', partner.status === 200 && partner.body.kind === 'PARTNER', `${partner.status} ${code(partner.body)}`);
  const suspended = await sec(`/control/v1/operator/marketplace/publishers/${partnerPublisher.id}/suspend`, { reason });
  t.check('éditeur suspendu', suspended.status === 200 && suspended.body.status === 'SUSPENDED', `${suspended.status} ${code(suspended.body)}`);
  const blocked = await sec('/control/v1/operator/marketplace/listings',
    { publisherId: partnerPublisher.id, code: 'blocked-mod', name: 'Blocked', category: 'MODULE', summary: 'Refusé car éditeur suspendu', reason });
  t.check('fiche refusée pour éditeur suspendu → 409 CC.CONFLICT', blocked.status === 409 && blocked.body.code === 'CC.CONFLICT',
    `${blocked.status} ${code(blocked.body)}`);
  const activated = await sec(`/control/v1/operator/marketplace/publishers/${partnerPublisher.id}/activate`, { reason });
  t.check('éditeur réactivé', activated.status === 200 && activated.body.status === 'ACTIVE', `${activated.status} ${code(activated.body)}`);
});

let listing;
const idemListing = 'idem-listing-' + randomUUID();
await t.run('fiches : création, validation, retrait', async () => {
  const badCat = await sec('/control/v1/operator/marketplace/listings',
    { publisherId: officialPublisher.id, code: 'bad-cat', name: 'Bad', category: 'PLUGIN', summary: 'Catégorie inconnue', reason });
  t.check('catégorie inconnue → 400 CC.VALIDATION_FAILED', badCat.status === 400 && badCat.body.code === 'CC.VALIDATION_FAILED',
    `${badCat.status} ${code(badCat.body)}`);
  const created = await sec('/control/v1/operator/marketplace/listings',
    { publisherId: officialPublisher.id, code: 'crm-connector', name: 'CRM Connector', category: 'CONNECTOR',
      summary: 'Connecteur CRM certifié pour AUTHORITY Pro', editionCode: 'pro', reason }, { idem: idemListing });
  listing = created.body;
  t.check('fiche créée DRAFT', created.status === 200 && created.body.status === 'DRAFT' && created.body.editionCode === 'pro',
    `${created.status} ${code(created.body)}`);
  const dup = await sec('/control/v1/operator/marketplace/listings',
    { publisherId: officialPublisher.id, code: 'crm-connector', name: 'Doublon', category: 'CONNECTOR', summary: 'Doublon', reason });
  t.check('code fiche déjà pris → 409 CC.CONFLICT', dup.status === 409 && dup.body.code === 'CC.CONFLICT', `${dup.status} ${code(dup.body)}`);
  const list = await admin.get('/control/v1/operator/marketplace/listings?status=DRAFT&category=CONNECTOR');
  t.check('liste filtrée des fiches', list.status === 200 && list.body.items.some((item) => item.id === listing.id),
    `${list.status} ${code(list.body)}`);
  const badCursor = await admin.get('/control/v1/operator/marketplace/listings?cursor=nope');
  t.check('curseur invalide → 400 CC.VALIDATION_FAILED', badCursor.status === 400 && badCursor.body.code === 'CC.VALIDATION_FAILED',
    `${badCursor.status} ${code(badCursor.body)}`);
});

const versionBody = {
  version: '1.0.0', minAppVersion: '1.0.0', maxAppVersion: null, artifactName: 'crm-connector-1.0.0.zip',
  artifactSha256: sha, artifactSizeBytes: 2048, releaseNotes: 'Première version certifiée', reason,
};
let version100;
let versionFail;
await t.run('versions : validation, revue de sécurité, certification, publication signée', async () => {
  const badVersion = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`,
    { ...versionBody, version: '1.0' });
  t.check('version non semver → 400', badVersion.status === 400 && badVersion.body.code === 'CC.VALIDATION_FAILED',
    `${badVersion.status} ${code(badVersion.body)}`);
  const badSha = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`,
    { ...versionBody, artifactSha256: 'not-a-hash' });
  t.check('empreinte invalide → 400', badSha.status === 400 && badSha.body.code === 'CC.VALIDATION_FAILED',
    `${badSha.status} ${code(badSha.body)}`);
  const badRange = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`,
    { ...versionBody, version: '1.0.2', minAppVersion: '2.0.0', maxAppVersion: '1.0.0' });
  t.check('plage de compatibilité inversée → 400', badRange.status === 400 && badRange.body.code === 'CC.VALIDATION_FAILED',
    `${badRange.status} ${code(badRange.body)}`);
  const added = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`, versionBody);
  version100 = added.body;
  t.check('version 1.0.0 créée DRAFT, revue et certification PENDING', added.status === 200
    && added.body.status === 'DRAFT' && added.body.securityReviewStatus === 'PENDING'
    && added.body.certificationStatus === 'PENDING', `${added.status} ${code(added.body)}`);
  const dupVersion = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`, versionBody);
  t.check('version en double → 409 CC.CONFLICT', dupVersion.status === 409 && dupVersion.body.code === 'CC.CONFLICT',
    `${dupVersion.status} ${code(dupVersion.body)}`);
  const earlyCert = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/certification`,
    { decision: 'CERTIFIED', note: 'Certification prématurée', reason });
  t.check('certification avant revue PASSED → 409 CC.CONFLICT', earlyCert.status === 409 && earlyCert.body.code === 'CC.CONFLICT',
    `${earlyCert.status} ${code(earlyCert.body)}`);
  const earlyPublish = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/publish`, { reason });
  t.check('publication avant certification → 409 CC.CONFLICT', earlyPublish.status === 409 && earlyPublish.body.code === 'CC.CONFLICT',
    `${earlyPublish.status} ${code(earlyPublish.body)}`);

  const failed = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`,
    { ...versionBody, version: '1.0.1', releaseNotes: 'Version rejetée' });
  versionFail = failed.body;
  const reviewFail = await sec(`/control/v1/operator/marketplace/versions/${versionFail.id}/security-review`,
    { result: 'FAILED', note: 'Dépendance vulnérable détectée', reason });
  t.check('revue de sécurité FAILED enregistrée', reviewFail.status === 200 && reviewFail.body.securityReviewStatus === 'FAILED',
    `${reviewFail.status} ${code(reviewFail.body)}`);
  const certAfterFail = await sec(`/control/v1/operator/marketplace/versions/${versionFail.id}/certification`,
    { decision: 'CERTIFIED', note: 'Tentative après échec', reason });
  t.check('certification refusée après revue FAILED → 409 CC.CONFLICT',
    certAfterFail.status === 409 && certAfterFail.body.code === 'CC.CONFLICT', `${certAfterFail.status} ${code(certAfterFail.body)}`);
  const reviewAgain = await sec(`/control/v1/operator/marketplace/versions/${versionFail.id}/security-review`,
    { result: 'PASSED', note: 'Seconde revue interdite', reason });
  t.check('revue de sécurité non rejouable → 409 CC.CONFLICT', reviewAgain.status === 409 && reviewAgain.body.code === 'CC.CONFLICT',
    `${reviewAgain.status} ${code(reviewAgain.body)}`);

  const review = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/security-review`,
    { result: 'PASSED', note: 'Revue statique et dépendances conformes', reason });
  t.check('revue de sécurité PASSED', review.status === 200 && review.body.securityReviewStatus === 'PASSED',
    `${review.status} ${code(review.body)}`);
  const certify = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/certification`,
    { decision: 'CERTIFIED', note: 'Conforme au socle de certification', reason });
  t.check('certification CERTIFIED', certify.status === 200 && certify.body.certificationStatus === 'CERTIFIED',
    `${certify.status} ${code(certify.body)}`);
  const idemPublish = 'idem-publish-' + randomUUID();
  const publish = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/publish`, { reason }, { idem: idemPublish });
  version100 = publish.body;
  t.check('publication : statut PUBLISHED, manifeste signé, claveId et empreinte',
    publish.status === 200 && publish.body.status === 'PUBLISHED'
      && publish.body.document?.alg === 'ed25519' && typeof publish.body.keyId === 'string'
      && /^[0-9a-f]{64}$/.test(publish.body.documentHash ?? ''),
    `${publish.status} ${code(publish.body)}`);
  const replay = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/publish`, { reason }, { idem: idemPublish });
  t.check('rejeu idempotent de la publication : même version', replay.status === 200 && replay.body.id === version100.id,
    `${replay.status} ${code(replay.body)}`);
  const republish = await sec(`/control/v1/operator/marketplace/versions/${version100.id}/publish`, { reason });
  t.check('seconde publication → 409 CC.CONFLICT', republish.status === 409 && republish.body.code === 'CC.CONFLICT',
    `${republish.status} ${code(republish.body)}`);
  const mismatch = await sec(`/control/v1/operator/marketplace/versions/${versionFail.id}/publish`, { reason }, { idem: idemListing });
  t.check('clé d’idempotence réutilisée pour une autre opération → 409 CC.CONFLICT',
    mismatch.status === 409 && mismatch.body.code === 'CC.CONFLICT', `${mismatch.status} ${code(mismatch.body)}`);
  const keys = await admin.get('/control/v1/keys/history');
  const key = Array.isArray(keys.body) ? keys.body.find((item) => item.keyId === publish.body.keyId) : null;
  const envelope = publish.body.document;
  const valid = key && verify(null, Buffer.from(canonicalJson(envelope.payload), 'utf8'),
    createPublicKey({ key: Buffer.from(key.publicKey, 'base64'), format: 'der', type: 'spki' }),
    Buffer.from(envelope.signature, 'base64url'));
  t.check('signature Ed25519 du manifeste vérifiée avec la clé publique publiée', valid === true, 'signature invalide');
  const versions = await admin.get(`/control/v1/operator/marketplace/listings/${listing.id}/versions`);
  t.check('versions listées (2 brouillons/rejetée + publiée)', versions.status === 200 && versions.body.length === 2,
    `${versions.status} ${code(versions.body)}`);
  const listings = await admin.get('/control/v1/operator/marketplace/listings?status=PUBLISHED');
  t.check('fiche passée PUBLISHED à la publication', listings.status === 200
    && listings.body.items.some((item) => item.id === listing.id && item.status === 'PUBLISHED'),
    `${listings.status} ${code(listings.body)}`);
});

await t.run('catalogue opérateur filtré par édition', async () => {
  const pro = await admin.get('/control/v1/operator/marketplace/catalog?edition=pro');
  const item = pro.status === 200 ? pro.body.items.find((entry) => entry.code === 'crm-connector') : null;
  t.check('catalogue édition pro : fiche et dernière version publiée', Boolean(item) && item.version.version === '1.0.0'
    && item.publisherCode === 'authority' && item.version.document?.alg === 'ed25519',
    `${pro.status} ${JSON.stringify(pro.body).slice(0, 160)}`);
  const standard = await admin.get('/control/v1/operator/marketplace/catalog?edition=standard');
  t.check('catalogue édition standard : fiche non applicable exclue', standard.status === 200
    && !standard.body.items.some((entry) => entry.code === 'crm-connector'), `${standard.status} ${code(standard.body)}`);
});

let grant;
const idemGrant = 'idem-grant-' + randomUUID();
await t.run('droits commerciaux et distribution signée à l’agent', async () => {
  const badPlan = await sec('/control/v1/operator/marketplace/grants',
    { listingId: listing.id, customerId: state.customerId, planId: randomUUID(), reason });
  t.check('plan de facturation inconnu → 400 CC.VALIDATION_FAILED',
    badPlan.status === 400 && badPlan.body.code === 'CC.VALIDATION_FAILED', `${badPlan.status} ${code(badPlan.body)}`);
  const before = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?appVersion=1.0.0');
  t.check('agent sans droit : catalogue vide', before.status === 200 && Array.isArray(before.body.items)
    && before.body.items.length === 0, `${before.status} ${code(before.body)}`);
  const created = await sec('/control/v1/operator/marketplace/grants',
    { listingId: listing.id, customerId: state.customerId, instanceId: null, planId: null,
      expiresAt: new Date(Date.now() + 86_400_000).toISOString(), reason }, { idem: idemGrant });
  grant = created.body;
  t.check('droit commercial ACTIVE accordé', created.status === 200 && created.body.status === 'ACTIVE'
    && created.body.listingCode === 'crm-connector', `${created.status} ${code(created.body)}`);
  const dup = await sec('/control/v1/operator/marketplace/grants',
    { listingId: listing.id, customerId: state.customerId, reason });
  t.check('droit actif en double → 409 CC.CONFLICT', dup.status === 409 && dup.body.code === 'CC.CONFLICT',
    `${dup.status} ${code(dup.body)}`);
  const expired = await sec('/control/v1/operator/marketplace/grants',
    { listingId: listing.id, customerId: state.customerId, instanceId: state.instanceId,
      expiresAt: '2020-01-01T00:00:00Z', reason });
  t.check('expiration passée → 400 CC.VALIDATION_FAILED', expired.status === 400 && expired.body.code === 'CC.VALIDATION_FAILED',
    `${expired.status} ${code(expired.body)}`);
  const pulled = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?appVersion=1.0.0');
  const item = pulled.status === 200 ? pulled.body.items.find((entry) => entry.code === 'crm-connector') : null;
  t.check('agent avec droit : version 1.0.0 et manifeste signé servis',
    Boolean(item) && item.version === '1.0.0' && item.keyId === version100.keyId
      && item.document?.alg === 'ed25519' && item.document?.payload?.artifactSha256 === sha,
    `${pulled.status} ${JSON.stringify(pulled.body).slice(0, 160)}`);
  const incompatible = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?appVersion=0.9.0');
  t.check('agent hors plage de compatibilité : catalogue vide', incompatible.status === 200 && incompatible.body.items.length === 0,
    `${incompatible.status} ${code(incompatible.body)}`);
  const filtered = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?category=MODULE');
  t.check('filtre catégorie agent', filtered.status === 200 && filtered.body.items.length === 0,
    `${filtered.status} ${code(filtered.body)}`);
  const badVersion = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?appVersion=latest');
  t.check('appVersion invalide → 400 CC.VALIDATION_FAILED', badVersion.status === 400 && badVersion.body.code === 'CC.VALIDATION_FAILED',
    `${badVersion.status} ${code(badVersion.body)}`);
  const unsigned = await fetch(`${state.base}/control/v1/installations/current/marketplace`);
  t.check('requête agent non signée refusée', [401, 403].includes(unsigned.status), `statut ${unsigned.status}`);
  const revoked = await sec(`/control/v1/operator/marketplace/grants/${grant.id}/revoke`, { reason });
  t.check('droit révoqué', revoked.status === 200 && revoked.body.status === 'REVOKED', `${revoked.status} ${code(revoked.body)}`);
  const after = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace?appVersion=1.0.0');
  t.check('agent après révocation : catalogue vide', after.status === 200 && after.body.items.length === 0,
    `${after.status} ${code(after.body)}`);
  const reRevoke = await sec(`/control/v1/operator/marketplace/grants/${grant.id}/revoke`, { reason });
  t.check('seconde révocation → 409 CC.CONFLICT', reRevoke.status === 409 && reRevoke.body.code === 'CC.CONFLICT',
    `${reRevoke.status} ${code(reRevoke.body)}`);
});

await t.run('retrait de version et de fiche, audit', async () => {
  const grant2 = await sec('/control/v1/operator/marketplace/grants',
    { listingId: listing.id, customerId: state.customerId, reason });
  t.check('nouveau droit accordé', grant2.status === 200, `${grant2.status} ${code(grant2.body)}`);
  const v110 = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/versions`,
    { ...versionBody, version: '1.1.0', artifactName: 'crm-connector-1.1.0.zip', releaseNotes: 'Correctif' });
  await sec(`/control/v1/operator/marketplace/versions/${v110.body.id}/security-review`,
    { result: 'PASSED', note: 'Revue du correctif conforme', reason });
  await sec(`/control/v1/operator/marketplace/versions/${v110.body.id}/certification`,
    { decision: 'CERTIFIED', note: 'Correctif certifié', reason });
  const published = await sec(`/control/v1/operator/marketplace/versions/${v110.body.id}/publish`, { reason });
  t.check('version 1.1.0 publiée', published.status === 200 && published.body.status === 'PUBLISHED',
    `${published.status} ${code(published.body)}`);
  const catalogBefore = await admin.get('/control/v1/operator/marketplace/catalog?edition=pro');
  const latestBefore = catalogBefore.body.items.find((entry) => entry.code === 'crm-connector');
  t.check('catalogue sert la dernière version publiée 1.1.0', latestBefore?.version?.version === '1.1.0',
    JSON.stringify(latestBefore?.version?.version));
  const pulledLatest = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace');
  const picked = pulledLatest.body.items.find((entry) => entry.code === 'crm-connector');
  t.check('agent reçoit la version la plus récente 1.1.0', picked?.version === '1.1.0', JSON.stringify(picked?.version));
  const withdrawn = await sec(`/control/v1/operator/marketplace/versions/${v110.body.id}/withdraw`, { reason });
  t.check('version 1.1.0 retirée', withdrawn.status === 200 && withdrawn.body.status === 'WITHDRAWN',
    `${withdrawn.status} ${code(withdrawn.body)}`);
  const catalogAfter = await admin.get('/control/v1/operator/marketplace/catalog?edition=pro');
  const latestAfter = catalogAfter.body.items.find((entry) => entry.code === 'crm-connector');
  t.check('catalogue retombe sur la version 1.0.0', latestAfter?.version?.version === '1.0.0',
    JSON.stringify(latestAfter?.version?.version));
  const listingWithdrawn = await sec(`/control/v1/operator/marketplace/listings/${listing.id}/withdraw`, { reason });
  t.check('fiche retirée du catalogue', listingWithdrawn.status === 200 && listingWithdrawn.body.status === 'WITHDRAWN',
    `${listingWithdrawn.status} ${code(listingWithdrawn.body)}`);
  const catalogGone = await admin.get('/control/v1/operator/marketplace/catalog?edition=pro');
  t.check('fiche absente du catalogue après retrait', !catalogGone.body.items.some((entry) => entry.code === 'crm-connector'),
    code(catalogGone.body));
  const pulledGone = await signedAgentRequest(state.base, state.installation, state.keys, 'GET',
    '/control/v1/installations/current/marketplace');
  t.check('agent ne reçoit plus la fiche retirée', pulledGone.status === 200 && pulledGone.body.items.length === 0,
    `${pulledGone.status} ${code(pulledGone.body)}`);
  const auditRows = psql(database,
    "select count(*) from cc_audit_event where action = 'MARKETPLACE_VERSION_PUBLISHED'") + '/'
    + psql(database, "select count(*) from cc_audit_event where action = 'MARKETPLACE_PULLED'");
  const [publishedCount, pulledCount] = auditRows.split('/').map(Number);
  t.check('audit : publications et pulls tracés', publishedCount === 2 && pulledCount >= 4, auditRows);
  const operationRows = psql(database, "select count(*) from cc_operation where operation_type like 'MARKETPLACE_%'");
  t.check('opérations Marketplace journalisées (≥ 15)', Number(operationRows) >= 15, operationRows);
});

if (server) {
  server.stop();
}
const ok = t.summary('E2E Marketplace L9.2');
process.exit(ok ? 0 : 1);
