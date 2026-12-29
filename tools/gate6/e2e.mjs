// Test de bout en bout Gate 6 : en-têtes de sécurité, session MFA, CSRF, limitation par IP,
// clé de signature chiffrée et rotation de la clé maîtresse, IP réelle derrière proxy,
// chaîne d'audit, garde-fou de production. Base jetable obligatoire (conteneur cc-gate6-pg).
// Usage : node tools/gate6/e2e.mjs
import { createPublicKey, randomBytes, randomUUID, verify } from 'node:crypto';
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  jarPath,
  psql,
  provisionOperator,
  recreateDatabase,
  signedAgentRequest,
  startBackend,
  startBackendExpectingFailure,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_E2E_DATABASE ?? 'authority_cc_gate6_e2e';
const email = 'gate6-e2e@example.test';
const password = 'Gate6-E2E-Password-2026!';
const reason = 'Test de bout en bout Gate 6';
const policy = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
    + "font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; object-src 'none'";

const t = assertions();
const secrets = disposableSecrets();
const masterKeys = [secrets.masterKey];
const state = { base: '', totpSecret: '', cookie: '', csrf: '', instanceId: '', installation: '', keys: null };

function code(body) {
  return body?.code ?? JSON.stringify(body);
}

function post(path, body, { stepUp = true, headers = {} } = {}) {
  return fetch(`${state.base}${path}`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Cookie: state.cookie,
      'X-CSRF-Token': state.csrf,
      ...(stepUp ? { 'X-Step-Up-Code': totp(state.totpSecret) } : {}),
      ...headers,
    },
    body: JSON.stringify(body),
  }).then(async (response) => ({ status: response.status, body: await response.json().catch(() => ({})) }));
}

async function verifyAudit(dbEnv, mode = '--verify-audit') {
  const { spawnSync } = process.getBuiltinModule('node:child_process');
  const result = spawnSync('java', ['-jar', jarPath(), mode], { env: dbEnv, encoding: 'utf8' });
  return { exitCode: result.status, output: `${result.stdout ?? ''}${result.stderr ?? ''}` };
}

async function pullLicense() {
  return signedAgentRequest(state.base, state.installation, state.keys, 'GET', '/control/v1/installations/current/license');
}

console.log(`E2E Gate 6 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({ database, secrets, port: 8101 });

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  state.totpSecret = provisioned.totpSecret;
  t.check('secret TOTP transmis sans affichage', provisioned.totpSecret.length >= 16);
  t.check('codes de secours générés', provisioned.recoveryCodes.length >= 3, `${provisioned.recoveryCodes.length} codes`);
  t.check('migrations V1 à V21 appliquées',
    psql(database, "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success") === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21',
    psql(database, "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success"));
  t.check('tables possédées par cc_migrator',
    psql(database, "select count(*) from pg_tables where schemaname = 'public' and tableowner <> 'cc_migrator'") === '0');
  t.check('cc_app ne peut pas modifier l\'audit (refus 42501)',
    ['UPDATE', 'DELETE', 'TRUNCATE'].every((privilege) =>
      psql(database, `select has_table_privilege('cc_app', 'cc_audit_event', '${privilege}')`) === 'f'));
});

let server;
await t.run('démarrage du backend sous cc_app', async () => {
  server = await startBackend({ env, label: 'backend e2e' });
  state.base = server.baseUrl;
});

await t.run('santé et en-têtes de sécurité', async () => {
  const response = await fetch(`${state.base}/control/v1/health`);
  t.check('santé accessible sans session', response.status === 200);
  t.check('Content-Security-Policy appliquée', response.headers.get('content-security-policy') === policy,
    response.headers.get('content-security-policy') ?? 'absent');
  t.check('Referrer-Policy: no-referrer', response.headers.get('referrer-policy') === 'no-referrer');
  t.check('Permissions-Policy restrictive', (response.headers.get('permissions-policy') ?? '').includes('camera=()'));
  t.check('X-Content-Type-Options: nosniff', response.headers.get('x-content-type-options') === 'nosniff');
});

await t.run('session opérateur', async () => {
  t.check('route protégée sans session → 401', (await fetch(`${state.base}/control/v1/operator/me`)).status === 401);
  const json = (body, headers = {}) => ({ method: 'POST', headers: { 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(body) });
  const wrong = await fetch(`${state.base}/control/v1/operator/auth/login`, json({ email, password: 'wrong-password' }));
  t.check('mot de passe erroné → 401', wrong.status === 401);
  const login = await fetch(`${state.base}/control/v1/operator/auth/login`, json({ email, password }));
  const loginBody = await login.json();
  t.check('mot de passe correct → jeton MFA', login.status === 200 && typeof loginBody.mfaToken === 'string', `statut ${login.status}`);
  const badCode = await fetch(`${state.base}/control/v1/operator/auth/mfa/verify`, json({ mfaToken: loginBody.mfaToken, code: '000000' }));
  t.check('code MFA erroné → 401', badCode.status === 401, `statut ${badCode.status}`);
  const mfa = await fetch(`${state.base}/control/v1/operator/auth/mfa/verify`,
    json({ mfaToken: loginBody.mfaToken, code: totp(state.totpSecret) }, { 'X-Forwarded-For': '203.0.113.7' }));
  const mfaBody = await mfa.json();
  const setCookie = mfa.headers.getSetCookie?.() ?? [];
  t.check('code MFA correct → session ouverte', mfa.status === 200 && typeof mfaBody.csrfToken === 'string',
    `statut ${mfa.status} ${code(mfaBody)}`);
  t.check('cookie HttpOnly + Secure + SameSite=Strict',
    setCookie.some((value) => /HttpOnly/i.test(value) && /;\s*Secure/i.test(value) && /SameSite=Strict/i.test(value)),
    setCookie.map((value) => value.replace(/=[^;]+/, '=…')).join(' | '));
  state.cookie = setCookie.map((value) => value.split(';')[0]).join('; ');
  state.csrf = mfaBody.csrfToken;
  t.check('IP réelle enregistrée derrière proxy',
    psql(database, "select count(*) from cc_operator_session where ip_address = '203.0.113.7'") === '1',
    psql(database, "select coalesce(max(ip_address), 'aucune') from cc_operator_session"));
  t.check('GET authentifié accepté', (await fetch(`${state.base}/control/v1/operator/me`, { headers: { Cookie: state.cookie } })).status === 200);
  const noCsrf = await fetch(`${state.base}/control/v1/operator/customers`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Cookie: state.cookie },
    body: JSON.stringify({ name: 'Client Gate 6', reason }),
  });
  t.check('POST sans jeton CSRF → 403', noCsrf.status === 403, `statut ${noCsrf.status}`);
  const noStepUp = await post('/control/v1/operator/customers', { name: 'Client Gate 6', reason }, { stepUp: false });
  t.check('POST sensible sans sur-authentification → 403', noStepUp.status === 403, `statut ${noStepUp.status} ${code(noStepUp.body)}`);
  const customer = await post('/control/v1/operator/customers', { name: 'Client Gate 6', reason });
  t.check('client créé avec sur-authentification', [200, 201].includes(customer.status), `statut ${customer.status} ${code(customer.body)}`);
  const instance = await post('/control/v1/operator/instances',
    { customerId: customer.body.id, name: 'Instance Gate 6', editionCode: 'pro', environment: 'production', reason });
  t.check('instance créée', [200, 201].includes(instance.status), `statut ${instance.status} ${code(instance.body)}`);
  state.instanceId = instance.body.id;
  const token = await post(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  t.check('jeton d\'enrôlement émis', [200, 201].includes(token.status) && typeof token.body.token === 'string',
    `statut ${token.status} ${code(token.body)}`);
  const license = await post('/control/v1/operator/licenses', {
    instanceId: state.instanceId, plan: 'pro', expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(), graceDays: 0, reason,
  }, { headers: { 'Idempotency-Key': randomUUID() } });
  t.check('licence émise', [200, 201].includes(license.status), `statut ${license.status} ${code(license.body)}`);

  state.keys = agentKeys();
  const enrolled = await enroll(state.base, token.body.token, state.keys);
  t.check('installation enrôlée', [200, 201].includes(enrolled.status), `statut ${enrolled.status} ${code(enrolled.body)}`);
  state.installation = enrolled.body.installationId;
});

await t.run('clé de signature chiffrée en base', async () => {
  const rows = psql(database,
    "select count(*) filter (where private_key_pkcs8 is not null), count(*) filter (where private_key_pkcs8_enc like 'v1:%') from cc_signing_key");
  t.check('aucune clé privée en clair, une clé chiffrée v1', rows === '0|1', rows);
});

let licenseBefore;
await t.run('requêtes signées de l\'agent', async () => {
  const heartbeat = await signedAgentRequest(state.base, state.installation, state.keys, 'POST', '/control/v1/installations/heartbeat',
    { appVersion: '1.0.0', health: 'OK', clockSkewMs: 0 });
  t.check('battement signé accepté', heartbeat.status === 200, `statut ${heartbeat.status} ${code(heartbeat.body)}`);
  const forged = await signedAgentRequest(state.base, state.installation, agentKeys(), 'GET', '/control/v1/installations/current/license');
  t.check('signature d\'une autre clé refusée', forged.status === 401 || forged.status === 403, `statut ${forged.status}`);
  const stale = await signedAgentRequest(state.base, state.installation, state.keys, 'GET', '/control/v1/installations/current/license',
    undefined, Date.now() - 10 * 60_000);
  t.check('horodatage hors fenêtre refusé', stale.status === 401 || stale.status === 403, `statut ${stale.status}`);
  const license = await pullLicense();
  licenseBefore = JSON.stringify(license.body);
  const envelope = license.body.document;
  t.check('retrait de licence actif et signé', license.status === 200 && license.body.state === 'ACTIVE'
    && typeof envelope?.signature === 'string', `statut ${license.status} ${JSON.stringify(license.body).slice(0, 120)}`);
  const key = await (await fetch(`${state.base}/control/v1/keys/license`)).json();
  const canonical = canonicalJson(envelope.payload);
  t.check('signature Ed25519 de la licence vérifiée avec la clé publique publiée', verify(null, Buffer.from(canonical, 'utf8'),
    createPublicKey({ key: Buffer.from(key.publicKey, 'base64'), format: 'der', type: 'spki' }),
    Buffer.from(envelope.signature, 'base64url')), 'signature invalide');
});

await t.run('chaîne d\'audit', async () => {
  const events = psql(database, 'select count(*) from cc_audit_event');
  const ok = await verifyAudit(env);
  t.check('chaîne d\'audit valide', ok.exitCode === 0 && ok.output.includes('AUDIT_CHAIN_OK') && ok.output.includes(`events=${events}`),
    `exit ${ok.exitCode} / ${events} événements`);
  const originalActor = psql(database, "select coalesce(quote_literal(actor_id), 'NULL') from cc_audit_event where sequence = 2");
  psql(database, "update cc_audit_event set actor_id = 'tampered' where sequence = 2");
  const broken = await verifyAudit(env);
  t.check('altération d\'un événement détectée', broken.exitCode === 1 && /AUDIT_CHAIN_BROKEN sequence=2 .*reason=HASH_MISMATCH/.test(broken.output),
    `exit ${broken.exitCode}`);
  psql(database, `update cc_audit_event set actor_id = ${originalActor} where sequence = 2`);});

await t.run('redémarrage et rotation de la clé maîtresse', async () => {
  const encryptedBefore = psql(database, 'select private_key_pkcs8_enc from cc_signing_key');
  masterKeys.push(randomBytes(32).toString('base64'));
  server.stop();
  const rotated = backendEnv({
    database, port: 8101,
    secrets: { ...secrets, masterKey: masterKeys[1] },
    extra: { CC_SIGNING_MASTER_KEY_PREVIOUS: masterKeys[0] },
  });
  server = await startBackend({ env: rotated, label: 'backend rotation' });
  state.base = server.baseUrl;
  const encryptedAfter = psql(database, 'select private_key_pkcs8_enc from cc_signing_key');
  t.check('clé privée rechiffrée avec la nouvelle clé maîtresse', encryptedBefore !== encryptedAfter && encryptedAfter.startsWith('v1:'));
  const license = await pullLicense();
  t.check('même document de licence après rotation', license.status === 200 && JSON.stringify(license.body) === licenseBefore,
    `statut ${license.status}`);
  const ok = await verifyAudit(rotated);
  t.check('chaîne d\'audit valide après rotation', ok.exitCode === 0, `exit ${ok.exitCode}`);
});

await t.run('limitation par IP sur l\'authentification', async () => {
  let last;
  for (let i = 0; i < 12; i += 1) {
    const response = await fetch(`${state.base}/control/v1/operator/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: `gate6-limit-${i}@example.test`, password: 'wrong-password' }),
    });
    last = { status: response.status, retryAfter: response.headers.get('retry-after'), body: await response.json().catch(() => ({})) };
    if (last.status === 429) {
      break;
    }
  }
  t.check('11e requête refusée en 429', last.status === 429, `statut ${last.status}`);
  t.check('en-tête Retry-After présent', Boolean(last.retryAfter));
  t.check('code d\'erreur CC.RATE_LIMITED', code(last.body) === 'CC.RATE_LIMITED', code(last.body));
});

await t.run('garde-fou de production', async () => {
  server.stop();
  const attempt = (overrides) => startBackendExpectingFailure({
    env: backendEnv({ database, secrets: { ...secrets, masterKey: masterKeys.at(-1) }, port: 8102, extra: { CC_ENV: 'production', ...overrides } }),
    label: 'garde-fou',
  });
  const insecureCookie = await attempt({ CC_COOKIE_SECURE: 'false' });
  t.check('cookie non sécurisé refusé en production', insecureCookie.exitCode !== null && insecureCookie.exitCode !== 0
    && insecureCookie.output.includes('Unsafe production configuration'), `exit ${insecureCookie.exitCode}`);
  const superuser = await attempt({ CC_DB_USER: 'postgres', CC_DB_PASSWORD: 'gate6-disposable' });
  t.check('superutilisateur refusé en production', superuser.exitCode !== null && superuser.exitCode !== 0
    && superuser.output.includes('Unsafe production configuration'), `exit ${superuser.exitCode}`);
  const safe = await startBackend({
    env: backendEnv({ database, secrets: { ...secrets, masterKey: masterKeys.at(-1) }, port: 8103, extra: { CC_ENV: 'production' } }),
    label: 'production saine',
  });
  t.check('configuration de production saine acceptée', (await fetch(`${safe.baseUrl}/control/v1/health`)).status === 200);
  safe.stop();
});

function canonicalJson(value) {
  if (Array.isArray(value)) {
    return `[${value.map(canonicalJson).join(',')}]`;
  }
  if (value && typeof value === 'object') {
    return `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonicalJson(value[key])}`).join(',')}}`;
  }
  return JSON.stringify(value);
}

const ok = t.summary('E2E Gate 6');
server?.stop();
process.exit(ok ? 0 : 1);
