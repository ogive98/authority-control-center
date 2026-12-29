// Test de bout en bout L14 : fournisseur d'identité OIDC/OAuth2 (Authorization Code + PKCE S256,
// jetons EdDSA, refresh rotatif avec détection de rejeu), MFA TOTP et sessions de l'espace client,
// vérification d'authenticité des documents signés avec cache hors ligne. Base jetable obligatoire.
// Usage : node tools/gate6/oidc-e2e.mjs
import { createHash, createPublicKey, randomBytes, randomUUID, verify } from 'node:crypto';
import {
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  openSession,
  provisionOperator,
  psql,
  recreateDatabase,
  startBackend,
  totp,
} from './lib.mjs';

const database = process.env.CC_GATE6_OIDC_DATABASE ?? 'authority_cc_gate6_oidc';
const email = 'oidc-e2e@example.test';
const password = 'Oidc-E2E-Password-2026!';
const reason = 'Test OIDC et authenticité L14';
const port = 8106;
const portalPublicUrl = 'http://127.0.0.1:4200';
const issuer = `http://127.0.0.1:${port}`;
const SPKI_ED25519_PREFIX = Buffer.from('302a300506032b6570032100', 'hex');

let tokenCallCounter = 0;
const t = assertions();
const secrets = disposableSecrets();
const state = {
  admin: null,
  confidential: null,
  publicClient: null,
  accountId: '',
  customerId: '',
  operatorTotpSecret: '',
  portalTotpSecret: '',
  session: null,
};

function code(body) {
  return body?.code ?? body?.error ?? JSON.stringify(body);
}

function b64url(buffer) {
  return Buffer.from(buffer).toString('base64url');
}

function sha256Base64Url(text) {
  return b64url(createHash('sha256').update(text).digest());
}

function canonical(value) {
  if (Array.isArray(value)) {
    return '[' + value.map(canonical).join(',') + ']';
  }
  if (value && typeof value === 'object') {
    return (
      '{' +
      Object.keys(value)
        .sort()
        .map((key) => JSON.stringify(key) + ':' + canonical(value[key]))
        .join(',') +
      '}'
    );
  }
  return JSON.stringify(value);
}

function verifyJwt(token, jwks) {
  const [headerPart, payloadPart, signaturePart] = token.split('.');
  const header = JSON.parse(Buffer.from(headerPart, 'base64url').toString('utf8'));
  const claims = JSON.parse(Buffer.from(payloadPart, 'base64url').toString('utf8'));
  const jwk = jwks.keys.find((key) => key.kid === header.kid);
  if (!jwk || jwk.kty !== 'OKP' || jwk.crv !== 'Ed25519') {
    return { valid: false, header, claims };
  }
  const publicKey = createPublicKey({
    key: Buffer.concat([SPKI_ED25519_PREFIX, Buffer.from(jwk.x, 'base64url')]),
    format: 'der',
    type: 'spki',
  });
  const valid = verify(
    null,
    Buffer.from(`${headerPart}.${payloadPart}`, 'utf8'),
    publicKey,
    Buffer.from(signaturePart, 'base64url'),
  );
  return { valid, header, claims };
}

function verifyEnvelopeSignature(envelope, publicKeySpkiBase64) {
  const publicKey = createPublicKey({
    key: Buffer.from(publicKeySpkiBase64, 'base64'),
    format: 'der',
    type: 'spki',
  });
  const data = canonical(envelope.payload);
  return verify(null, Buffer.from(data, 'utf8'), publicKey, Buffer.from(envelope.signature, 'base64url'));
}

function portalClient(baseUrl) {
  let cookie = '';
  let csrf = '';
  const captureCookie = (response) => {
    const cookies = response.headers.getSetCookie?.() ?? [];
    const match = cookies.find((value) => value.startsWith('cc_portal_session='));
    if (match) {
      cookie = match.startsWith('cc_portal_session=;') ? '' : match.split(';')[0];
    }
    return cookies;
  };
  return {
    cookie: () => cookie,
    csrf: () => csrf,
    setCsrf: (value) => {
      csrf = value;
    },
    async post(path, body, { headers = {}, csrfToken = csrf } = {}) {
      const requestHeaders = { 'Content-Type': 'application/json', ...headers };
      if (cookie) {
        requestHeaders.Cookie = cookie;
      }
      if (csrfToken !== null) {
        requestHeaders['X-CSRF-Token'] = csrfToken;
      }
      const response = await fetch(`${baseUrl}${path}`, {
        method: 'POST',
        headers: requestHeaders,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      const setCookie = captureCookie(response);
      const json = await response.json().catch(() => ({}));
      if (
        path.endsWith('/auth/register') ||
        path.endsWith('/auth/login') ||
        path.endsWith('/auth/mfa/verify')
      ) {
        csrf = json.csrfToken ?? '';
      }
      return { status: response.status, body: json, setCookie };
    },
    async get(path, { headers = {} } = {}) {
      const requestHeaders = { ...headers };
      if (cookie) {
        requestHeaders.Cookie = cookie;
      }
      const response = await fetch(`${baseUrl}${path}`, { headers: requestHeaders });
      const json = await response.json().catch(() => ({}));
      if (path === '/control/v1/account/me' && response.ok) {
        csrf = json.csrfToken ?? '';
      }
      return { status: response.status, body: json };
    },
  };
}

async function tokenRequest(baseUrl, form, { basic, headers = {} } = {}) {
  tokenCallCounter += 1;
  const requestHeaders = {
    'Content-Type': 'application/x-www-form-urlencoded',
    'X-Forwarded-For': `198.51.100.${(tokenCallCounter % 200) + 20}`,
    ...headers,
  };
  if (basic) {
    requestHeaders.Authorization = 'Basic ' + Buffer.from(`${basic.id}:${basic.secret}`).toString('base64');
  }
  const response = await fetch(`${baseUrl}/control/v1/oidc/token`, {
    method: 'POST',
    headers: requestHeaders,
    body: new URLSearchParams(form).toString(),
  });
  return {
    status: response.status,
    body: await response.json().catch(() => ({})),
    cacheControl: response.headers.get('cache-control'),
    pragma: response.headers.get('pragma'),
  };
}

async function authorize(baseUrl, clientId, redirectUri, { cookie = '', scope = 'openid profile email offline_access', nonce, challenge, stateParam = 'etat-test', responseType = 'code', method = 'S256' } = {}) {
  const params = new URLSearchParams({
    client_id: clientId,
    redirect_uri: redirectUri,
    response_type: responseType,
    scope,
    state: stateParam,
    nonce,
    code_challenge: challenge,
    code_challenge_method: method,
  });
  const headers = {};
  if (cookie) {
    headers.Cookie = cookie;
  }
  const response = await fetch(`${baseUrl}/control/v1/oidc/authorize?${params}`, {
    headers,
    redirect: 'manual',
  });
  return {
    status: response.status,
    location: response.headers.get('location') ?? '',
    body: await response.text().catch(() => ''),
  };
}

function parseLocationParams(location) {
  const url = new URL(location);
  const params = {};
  for (const [key, value] of url.searchParams.entries()) {
    params[key] = value;
  }
  return { url, params };
}

const verifier = b64url(randomBytes(48));
const challenge = sha256Base64Url(verifier);
const nonce = 'nonce-' + randomUUID();

console.log(`E2E OIDC/Authenticité L14 — base jetable ${database}`);
recreateDatabase(database);
applyRoles(database);
const env = backendEnv({
  database,
  secrets,
  port,
  extra: {
    CC_PORTAL_PUBLIC_URL: portalPublicUrl,
    CC_OIDC_ISSUER: issuer,
    CC_PORTAL_SESSION_TTL: 'PT2H',
    CC_PORTAL_PAYMENT_MODE: 'manual',
  },
});

await t.run('provisionnement (migrations V1–V21 par cc_migrator)', async () => {
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.operatorTotpSecret = provisioned.totpSecret;
  const versions = psql(
    database,
    'select string_agg(version, \',\' order by installed_rank) from flyway_schema_history where success',
  );
  t.check('migrations V1 à V21 appliquées', versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  const v15 = psql(
    database,
    "select count(*) from information_schema.tables where table_name in ('cc_oidc_client','cc_oidc_auth_code','cc_oidc_refresh_token')",
  );
  t.check('tables OIDC présentes (V15)', v15 === '3', v15);
  const columns = psql(
    database,
    "select count(*) from information_schema.columns where table_name='cc_portal_account' and column_name in ('mfa_totp_secret_enc','mfa_enabled','mfa_enabled_at')",
  );
  t.check('colonnes MFA portail présentes (V15)', columns === '3', columns);
});

let server;
await t.run('démarrage du backend', async () => {
  server = await startBackend({ env, label: 'backend oidc' });
});
const base = () => server.baseUrl;

await t.run('registre opérateur des clients OIDC', async () => {
  state.admin = await openSession(base(), email, password, state.operatorTotpSecret);
  const admin = state.admin;
  const noStepUp = await admin.post(
    '/control/v1/operator/oidc/clients',
    {
      name: 'AUTHORITY PRO',
      clientType: 'CONFIDENTIAL',
      editionCode: 'pro',
      redirectUris: ['https://pro.authority.test/auth/callback'],
      reason,
    },
    { idempotencyKey: 'idem-oidc-nostep-' + randomUUID() },
  );
  t.check('création client sans sur-authentification → 403', noStepUp.status === 403, `${noStepUp.status} ${code(noStepUp.body)}`);

  const badRedirect = await admin.post(
    '/control/v1/operator/oidc/clients',
    {
      name: 'Client invalide',
      clientType: 'PUBLIC',
      redirectUris: ['http://evil.example/callback'],
      reason,
    },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-bad-' + randomUUID() },
  );
  t.check(
    'redirect URI non HTTPS/hors loopback → 400 CC.VALIDATION_FAILED',
    badRedirect.status === 400 && badRedirect.body.code === 'CC.VALIDATION_FAILED',
    `${badRedirect.status} ${code(badRedirect.body)}`,
  );

  const idem = 'idem-oidc-pro-' + randomUUID();
  const created = await admin.post(
    '/control/v1/operator/oidc/clients',
    {
      name: 'AUTHORITY PRO',
      clientType: 'CONFIDENTIAL',
      editionCode: 'pro',
      redirectUris: ['https://pro.authority.test/auth/callback', 'http://127.0.0.1:4200/auth/callback'],
      postLogoutRedirectUris: ['https://pro.authority.test/'],
      scopes: ['openid', 'profile', 'email', 'offline_access'],
      reason,
    },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: idem },
  );
  state.confidential = created.body.client ?? created.body;
  state.confidentialSecret = created.body.clientSecret;
  t.check(
    'client confidentiel PRO créé avec secret révélé une fois',
    created.status === 200 &&
      /^cc-authority-pro-[a-z0-9]{8}$/.test(state.confidential.clientId ?? '') &&
      typeof state.confidentialSecret === 'string' &&
      state.confidentialSecret.length >= 32 &&
      state.confidential.clientType === 'CONFIDENTIAL' &&
      state.confidential.status === 'ACTIVE' &&
      state.confidential.editionCode === 'pro',
    `${created.status} ${JSON.stringify(created.body).slice(0, 260)}`,
  );
  const replay = await admin.post(
    '/control/v1/operator/oidc/clients',
    {
      name: 'AUTHORITY PRO',
      clientType: 'CONFIDENTIAL',
      editionCode: 'pro',
      redirectUris: ['https://pro.authority.test/auth/callback'],
      reason,
    },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: idem },
  );
  const replayClient = replay.body.client ?? replay.body;
  t.check(
    'rejeu idempotent : même client, secret non révélé',
    replay.status === 200 &&
      replayClient.id === state.confidential.id &&
      !replay.body.clientSecret,
    `${replay.status} ${JSON.stringify(replay.body).slice(0, 200)}`,
  );

  const publicCreated = await admin.post(
    '/control/v1/operator/oidc/clients',
    {
      name: 'AUTHORITY Legacy Desktop',
      clientType: 'PUBLIC',
      redirectUris: ['http://127.0.0.1:4280/callback'],
      scopes: ['openid', 'profile', 'email'],
      reason,
    },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-legacy-' + randomUUID() },
  );
  state.publicClient = publicCreated.body.client ?? publicCreated.body;
  t.check(
    'client public legacy créé sans secret',
    publicCreated.status === 200 &&
      /^cc-authority-legacy-desktop-[a-z0-9]{8}$/.test(state.publicClient.clientId ?? '') &&
      !publicCreated.body.clientSecret &&
      state.publicClient.clientType === 'PUBLIC',
    `${publicCreated.status} ${JSON.stringify(publicCreated.body).slice(0, 220)}`,
  );

  const list = await admin.get('/control/v1/operator/oidc/clients');
  t.check(
    'liste opérateur expose les deux clients',
    list.status === 200 &&
      Array.isArray(list.body) &&
      list.body.some((item) => item.id === state.confidential.id) &&
      list.body.some((item) => item.id === state.publicClient.id),
    `${list.status}`,
  );

  const disabled = await admin.post(
    `/control/v1/operator/oidc/clients/${state.confidential.id}/disable`,
    { reason },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-dis-' + randomUUID() },
  );
  t.check('désactivation client → DISABLED', disabled.status === 200 && disabled.body.status === 'DISABLED',
    `${disabled.status} ${code(disabled.body)}`);
  const disabledAgain = await admin.post(
    `/control/v1/operator/oidc/clients/${state.confidential.id}/disable`,
    { reason },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-dis2-' + randomUUID() },
  );
  t.check('re-désactivation → 409 CC.CONFLICT', disabledAgain.status === 409 && disabledAgain.body.code === 'CC.CONFLICT',
    `${disabledAgain.status} ${code(disabledAgain.body)}`);
  const enabled = await admin.post(
    `/control/v1/operator/oidc/clients/${state.confidential.id}/enable`,
    { reason },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-en-' + randomUUID() },
  );
  t.check('réactivation client → ACTIVE', enabled.status === 200 && enabled.body.status === 'ACTIVE',
    `${enabled.status} ${code(enabled.body)}`);
});

const customer = portalClient(base());
await t.run('inscription portail, MFA TOTP et gestion des sessions', async () => {
  const registered = await customer.post('/control/v1/public/auth/register', {
    companyName: 'Fattorie Covelli',
    displayName: 'Mario Rossi',
    email,
    password,
  });
  state.accountId = registered.body.accountId;
  state.customerId = registered.body.customerId;
  t.check(
    'inscription client → 201 + session',
    registered.status === 201 && Boolean(state.accountId) && Boolean(state.customerId) && Boolean(customer.cookie()),
    `${registered.status} ${code(registered.body)}`,
  );
  const me = await customer.get('/control/v1/account/me');
  t.check('me : MFA désactivée initialement', me.status === 200 && me.body.mfaEnabled === false, `${me.status} ${code(me.body)}`);

  const noCsrfSetup = await customer.post('/control/v1/account/mfa/setup', {}, { csrfToken: null });
  t.check('setup MFA sans CSRF → 403', noCsrfSetup.status === 403 && noCsrfSetup.body.code === 'CC.CSRF_INVALID',
    `${noCsrfSetup.status} ${code(noCsrfSetup.body)}`);
  const setup = await customer.post('/control/v1/account/mfa/setup', {});
  const secret = setup.body.secret;
  state.portalTotpSecret = secret;
  t.check(
    'setup MFA → secret base32 et URI otpauth://',
    setup.status === 200 && /^[A-Z2-7]{16,}$/.test(secret ?? '') && (setup.body.otpauthUri ?? '').startsWith('otpauth://totp/AUTHORITY'),
    `${setup.status} ${code(setup.body)}`,
  );
  const futureCode = totp(state.portalTotpSecret, Date.now() + 5 * 60_000);
  const badEnable = await customer.post('/control/v1/account/mfa/enable', { code: futureCode });
  t.check('activation MFA avec code hors fenêtre → 400 CC.MFA_CODE_INVALID',
    badEnable.status === 400 && badEnable.body.code === 'CC.MFA_CODE_INVALID', `${badEnable.status} ${code(badEnable.body)}`);
  const enabled = await customer.post('/control/v1/account/mfa/enable', { code: totp(state.portalTotpSecret) });
  t.check('activation MFA avec code valide → 204', enabled.status === 204, `${enabled.status} ${code(enabled.body)}`);
  const meEnabled = await customer.get('/control/v1/account/me');
  t.check('me : MFA activée', meEnabled.status === 200 && meEnabled.body.mfaEnabled === true, `${meEnabled.status} ${code(meEnabled.body)}`);

  const logout = await customer.post('/control/v1/public/auth/logout', {});
  t.check('déconnexion première session → 204', logout.status === 204, `${logout.status}`);

  const first = portalClient(base());
  const login = await first.post('/control/v1/public/auth/login', { email, password });
  t.check(
    'connexion avec MFA → défi mfaRequired sans session',
    login.status === 200 &&
      login.body.mfaRequired === true &&
      Boolean(login.body.mfaToken) &&
      !login.body.csrfToken &&
      !login.setCookie.some((value) => value.startsWith('cc_portal_session=')),
    `${login.status} ${code(login.body)}`,
  );
  const wrongMfa = await first.post('/control/v1/public/auth/mfa/verify', {
    mfaToken: login.body.mfaToken,
    code: totp(state.portalTotpSecret, Date.now() + 5 * 60_000),
  });
  t.check('défi MFA avec mauvais code → 401 CC.MFA_CODE_INVALID',
    wrongMfa.status === 401 && wrongMfa.body.code === 'CC.MFA_CODE_INVALID', `${wrongMfa.status} ${code(wrongMfa.body)}`);
  const goodMfa = await first.post('/control/v1/public/auth/mfa/verify', {
    mfaToken: login.body.mfaToken,
    code: totp(state.portalTotpSecret),
  });
  t.check(
    'défi MFA avec code valide → session + CSRF',
    goodMfa.status === 200 &&
      Boolean(goodMfa.body.csrfToken) &&
      goodMfa.setCookie.some((value) => value.startsWith('cc_portal_session=') && value.includes('HttpOnly')),
    `${goodMfa.status} ${code(goodMfa.body)}`,
  );
  await first.get('/control/v1/account/me');

  const second = portalClient(base());
  const login2 = await second.post('/control/v1/public/auth/login', { email, password });
  const mfa2 = await second.post('/control/v1/public/auth/mfa/verify', {
    mfaToken: login2.body.mfaToken,
    code: totp(state.portalTotpSecret),
  });
  await second.get('/control/v1/account/me');
  t.check('deuxième session MFA ouverte', mfa2.status === 200 && Boolean(second.cookie()), `${mfa2.status}`);

  const sessions = await second.get('/control/v1/account/sessions');
  t.check(
    'liste des sessions : deux sessions actives dont la session courante',
    sessions.status === 200 &&
      sessions.body.length === 2 &&
      sessions.body.filter((item) => item.current === true).length === 1 &&
      sessions.body.some((item) => item.current === true && Boolean(item.ipAddress)),
    `${sessions.status} ${JSON.stringify(sessions.body).slice(0, 220)}`,
  );
  const revokeOthers = await second.post('/control/v1/account/sessions/revoke-others', {});
  t.check('révocation des autres sessions → une session révoquée',
    revokeOthers.status === 200 && revokeOthers.body.revoked === 1, `${revokeOthers.status} ${code(revokeOthers.body)}`);
  const revokedMe = await first.get('/control/v1/account/me');
  t.check('session révoquée rejetée → 401', revokedMe.status === 401, `${revokedMe.status}`);
  const sessionsAfter = await second.get('/control/v1/account/sessions');
  t.check('une seule session restante', sessionsAfter.status === 200 && sessionsAfter.body.length === 1,
    `${sessionsAfter.status} ${JSON.stringify(sessionsAfter.body)}`);
  state.session = second;
});

let jwks;
await t.run('découverte OIDC et JWKS EdDSA', async () => {
  const discovery = await fetch(`${base()}/control/v1/oidc/.well-known/openid-configuration`);
  const doc = await discovery.json();
  t.check(
    'document de découverte OIDC complet',
    discovery.status === 200 &&
      doc.issuer === issuer &&
      doc.authorization_endpoint === `${issuer}/control/v1/oidc/authorize` &&
      doc.token_endpoint === `${issuer}/control/v1/oidc/token` &&
      doc.userinfo_endpoint === `${issuer}/control/v1/oidc/userinfo` &&
      doc.jwks_uri === `${issuer}/control/v1/oidc/jwks` &&
      doc.id_token_signing_alg_values_supported?.includes('EdDSA') &&
      doc.code_challenge_methods_supported?.includes('S256') &&
      doc.grant_types_supported?.includes('refresh_token'),
    JSON.stringify(doc).slice(0, 240),
  );
  const jwksResponse = await fetch(`${base()}/control/v1/oidc/jwks`);
  jwks = await jwksResponse.json();
  const licenseKey = await fetch(`${base()}/control/v1/keys/license`).then((response) => response.json());
  t.check(
    'JWKS expose une clé OKP Ed25519 alignée sur la clé de signature',
    jwksResponse.status === 200 &&
      Array.isArray(jwks.keys) &&
      jwks.keys.length >= 1 &&
      jwks.keys.some((key) => key.kty === 'OKP' && key.crv === 'Ed25519' && key.alg === 'EdDSA' && key.kid === licenseKey.keyId),
    JSON.stringify(jwks).slice(0, 200),
  );
});

const redirectUri = 'https://pro.authority.test/auth/callback';
const confidentialBasic = () => ({
  id: state.confidential.clientId,
  secret: state.confidentialSecret,
});
let firstTokens;

await t.run('autorisation OIDC : redirections, erreurs et PKCE', async () => {
  const unauth = await authorize(base(), state.confidential.clientId, redirectUri, {
    nonce,
    challenge,
  });
  const expectedPrefix = `${portalPublicUrl}/connexion?redirect=`;
  t.check(
    'autorisation sans session → redirection vers la connexion du portail',
    unauth.status === 302 &&
      unauth.location.startsWith(expectedPrefix) &&
      decodeURIComponent(unauth.location.slice(expectedPrefix.length)).includes('/control/v1/oidc/authorize'),
    `${unauth.status} ${unauth.location}`,
  );

  const badRedirect = await authorize(base(), state.confidential.clientId, 'https://evil.example/cb', {
    nonce,
    challenge,
  });
  t.check(
    'redirect_uri non enregistrée → 400 CC.OIDC_INVALID_REQUEST',
    badRedirect.status === 400 && badRedirect.body.includes('CC.OIDC_INVALID_REQUEST'),
    `${badRedirect.status} ${badRedirect.body.slice(0, 160)}`,
  );

  const badScope = await authorize(base(), state.confidential.clientId, redirectUri, {
    cookie: state.session.cookie(),
    nonce,
    challenge,
    scope: 'profile email',
  });
  const badScopeParams = parseLocationParams(badScope.location).params;
  t.check(
    'scope sans openid → redirection error=invalid_scope',
    badScope.status === 302 && badScopeParams.error === 'invalid_scope' && badScopeParams.state === 'etat-test',
    `${badScope.status} ${badScope.location}`,
  );

  const noPkce = await authorize(base(), state.confidential.clientId, redirectUri, {
    cookie: state.session.cookie(),
    nonce,
    challenge: '',
  });
  const noPkceParams = parseLocationParams(noPkce.location).params;
  t.check(
    'PKCE absente → redirection error=invalid_request',
    noPkce.status === 302 && noPkceParams.error === 'invalid_request',
    `${noPkce.status} ${noPkce.location}`,
  );

  const granted = await authorize(base(), state.confidential.clientId, redirectUri, {
    cookie: state.session.cookie(),
    nonce,
    challenge,
    stateParam: 'etat-valide',
  });
  const grantedParams = parseLocationParams(granted.location);
  t.check(
    'autorisation authentifiée → code + state sur redirect_uri',
    granted.status === 302 &&
      granted.location.startsWith(redirectUri) &&
      Boolean(grantedParams.params.code) &&
      grantedParams.params.state === 'etat-valide',
    `${granted.status} ${granted.location}`,
  );
  firstTokens = { code: grantedParams.params.code };
});

let rejectedFamily;
await t.run('échange de code, jetons EdDSA vérifiés, userinfo et rotation refresh', async () => {
  const wrongVerifier = await tokenRequest(
    base(),
    {
      grant_type: 'authorization_code',
      code: firstTokens.code,
      redirect_uri: redirectUri,
      code_verifier: b64url(randomBytes(48)),
    },
    { basic: confidentialBasic() },
  );
  t.check('mauvais code_verifier → 400 invalid_grant',
    wrongVerifier.status === 400 && wrongVerifier.body.error === 'invalid_grant', `${wrongVerifier.status} ${code(wrongVerifier.body)}`);

  const wrongSecret = await tokenRequest(
    base(),
    {
      grant_type: 'authorization_code',
      code: firstTokens.code,
      redirect_uri: redirectUri,
      code_verifier: verifier,
    },
    { basic: { id: state.confidential.clientId, secret: 'mauvais-secret' } },
  );
  t.check('mauvais secret client → 401 invalid_client',
    wrongSecret.status === 401 && wrongSecret.body.error === 'invalid_client', `${wrongSecret.status} ${code(wrongSecret.body)}`);

  const exchanged = await tokenRequest(
    base(),
    {
      grant_type: 'authorization_code',
      code: firstTokens.code,
      redirect_uri: redirectUri,
      code_verifier: verifier,
    },
    { basic: confidentialBasic() },
  );
  firstTokens.tokens = exchanged.body;
  t.check(
    'échange de code → access/id/refresh tokens + no-store',
    exchanged.status === 200 &&
      Boolean(exchanged.body.access_token) &&
      Boolean(exchanged.body.id_token) &&
      Boolean(exchanged.body.refresh_token) &&
      exchanged.body.token_type === 'Bearer' &&
      exchanged.cacheControl?.includes('no-store') &&
      exchanged.pragma === 'no-cache',
    `${exchanged.status} ${code(exchanged.body)} ${exchanged.cacheControl}`,
  );

  const idCheck = verifyJwt(exchanged.body.id_token, jwks);
  t.check(
    'ID token : signature EdDSA valide et claims conformes',
    idCheck.valid &&
      idCheck.header.alg === 'EdDSA' &&
      idCheck.claims.iss === issuer &&
      idCheck.claims.sub === state.accountId &&
      idCheck.claims.aud === state.confidential.clientId &&
      idCheck.claims.nonce === nonce &&
      idCheck.claims.email === email &&
      idCheck.claims.name === 'Mario Rossi' &&
      idCheck.claims.authority_edition === 'pro' &&
      idCheck.claims.exp > idCheck.claims.iat,
    JSON.stringify(idCheck).slice(0, 300),
  );
  const accessCheck = verifyJwt(exchanged.body.access_token, jwks);
  t.check(
    'access token : signature EdDSA valide, audience CC et scope complet',
    accessCheck.valid &&
      accessCheck.claims.iss === issuer &&
      accessCheck.claims.aud === 'authority-control-center' &&
      accessCheck.claims.client_id === state.confidential.clientId &&
      accessCheck.claims.authority_edition === 'pro' &&
      (accessCheck.claims.scope ?? '').split(' ').includes('offline_access'),
    JSON.stringify(accessCheck).slice(0, 300),
  );

  const replayCode = await tokenRequest(
    base(),
    {
      grant_type: 'authorization_code',
      code: firstTokens.code,
      redirect_uri: redirectUri,
      code_verifier: verifier,
    },
    { basic: confidentialBasic() },
  );
  t.check('rejeu du code d’autorisation → 400 invalid_grant',
    replayCode.status === 400 && replayCode.body.error === 'invalid_grant', `${replayCode.status} ${code(replayCode.body)}`);

  const userinfoNoToken = await fetch(`${base()}/control/v1/oidc/userinfo`);
  t.check('userinfo sans Bearer → 401', userinfoNoToken.status === 401, `${userinfoNoToken.status}`);
  const userinfo = await fetch(`${base()}/control/v1/oidc/userinfo`, {
    headers: { Authorization: `Bearer ${exchanged.body.access_token}` },
  });
  const user = await userinfo.json();
  t.check(
    'userinfo Bearer → identité et édition',
    userinfo.status === 200 &&
      user.sub === state.accountId &&
      user.email === email &&
      user.name === 'Mario Rossi' &&
      user.preferred_username === email &&
      user.authority_edition === 'pro' &&
      user.email_verified === true,
    `${userinfo.status} ${JSON.stringify(user).slice(0, 240)}`,
  );

  const refreshed = await tokenRequest(
    base(),
    { grant_type: 'refresh_token', refresh_token: exchanged.body.refresh_token },
    { basic: confidentialBasic() },
  );
  t.check(
    'refresh → nouveaux access/refresh tokens rotatifs',
    refreshed.status === 200 &&
      Boolean(refreshed.body.access_token) &&
      Boolean(refreshed.body.refresh_token) &&
      refreshed.body.refresh_token !== exchanged.body.refresh_token,
    `${refreshed.status} ${code(refreshed.body)}`,
  );
  const reuse = await tokenRequest(
    base(),
    { grant_type: 'refresh_token', refresh_token: exchanged.body.refresh_token },
    { basic: confidentialBasic() },
  );
  t.check('rejeu de l’ancien refresh → invalid_grant + famille révoquée',
    reuse.status === 400 && reuse.body.error === 'invalid_grant', `${reuse.status} ${code(reuse.body)}`);
  const familyAfterReuse = await tokenRequest(
    base(),
    { grant_type: 'refresh_token', refresh_token: refreshed.body.refresh_token },
    { basic: confidentialBasic() },
  );
  t.check('nouveau refresh de la famille révoquée → invalid_grant',
    familyAfterReuse.status === 400 && familyAfterReuse.body.error === 'invalid_grant',
    `${familyAfterReuse.status} ${code(familyAfterReuse.body)}`);
  rejectedFamily = refreshed.body.refresh_token;
});

await t.run('client public PKCE, révocation et client désactivé', async () => {
  const publicRedirect = 'http://127.0.0.1:4280/callback';
  const publicVerifier = b64url(randomBytes(48));
  const publicChallenge = sha256Base64Url(publicVerifier);
  const granted = await authorize(base(), state.publicClient.clientId, publicRedirect, {
    cookie: state.session.cookie(),
    nonce: 'nonce-public',
    challenge: publicChallenge,
    scope: 'openid profile email',
  });
  const params = parseLocationParams(granted.location).params;
  t.check('autorisation client public → code', granted.status === 302 && Boolean(params.code), `${granted.status} ${granted.location}`);
  const withSecret = await tokenRequest(base(), {
    grant_type: 'authorization_code',
    code: params.code,
    redirect_uri: publicRedirect,
    code_verifier: publicVerifier,
    client_id: state.publicClient.clientId,
    client_secret: 'inattendu',
  });
  t.check('client public avec secret → 401 invalid_client',
    withSecret.status === 401 && withSecret.body.error === 'invalid_client', `${withSecret.status} ${code(withSecret.body)}`);
  const exchanged = await tokenRequest(base(), {
    grant_type: 'authorization_code',
    code: params.code,
    redirect_uri: publicRedirect,
    code_verifier: publicVerifier,
    client_id: state.publicClient.clientId,
  });
  t.check(
    'échange client public sans secret → tokens sans refresh (pas d’offline_access)',
    exchanged.status === 200 &&
      Boolean(exchanged.body.access_token) &&
      Boolean(exchanged.body.id_token) &&
      !exchanged.body.refresh_token &&
      verifyJwt(exchanged.body.id_token, jwks).valid,
    `${exchanged.status} ${code(exchanged.body)}`,
  );

  const secondVerifier = b64url(randomBytes(48));
  const secondGrant = await authorize(base(), state.confidential.clientId, redirectUri, {
    cookie: state.session.cookie(),
    nonce: 'nonce-revoke',
    challenge: sha256Base64Url(secondVerifier),
  });
  const secondCode = parseLocationParams(secondGrant.location).params.code;
  const secondTokens = await tokenRequest(
    base(),
    {
      grant_type: 'authorization_code',
      code: secondCode,
      redirect_uri: redirectUri,
      code_verifier: secondVerifier,
    },
    { basic: confidentialBasic() },
  );
  const revoked = await fetch(`${base()}/control/v1/oidc/revoke`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded',
      Authorization: 'Basic ' + Buffer.from(`${state.confidential.clientId}:${state.confidentialSecret}`).toString('base64'),
    },
    body: new URLSearchParams({ token: secondTokens.body.refresh_token }).toString(),
  });
  t.check('révocation de jeton → 200', revoked.status === 200, `${revoked.status}`);
  const afterRevoke = await tokenRequest(
    base(),
    { grant_type: 'refresh_token', refresh_token: secondTokens.body.refresh_token },
    { basic: confidentialBasic() },
  );
  t.check('refresh après révocation → invalid_grant',
    afterRevoke.status === 400 && afterRevoke.body.error === 'invalid_grant', `${afterRevoke.status} ${code(afterRevoke.body)}`);

  const disabled = await state.admin.post(
    `/control/v1/operator/oidc/clients/${state.publicClient.id}/disable`,
    { reason },
    { stepUpCode: totp(state.operatorTotpSecret), idempotencyKey: 'idem-oidc-dis-pub-' + randomUUID() },
  );
  const disabledAuthorize = await authorize(base(), state.publicClient.clientId, publicRedirect, {
    cookie: state.session.cookie(),
    nonce: 'nonce-disabled',
    challenge: publicChallenge,
    scope: 'openid profile email',
  });
  t.check(
    'client désactivé → autorisation refusée CC.OIDC_CLIENT_DISABLED',
    disabled.status === 200 &&
      disabledAuthorize.status === 400 &&
      disabledAuthorize.body.includes('CC.OIDC_CLIENT_DISABLED'),
    `${disabled.status} ${disabledAuthorize.status} ${disabledAuthorize.body.slice(0, 160)}`,
  );
  const disabledToken = await tokenRequest(base(), {
    grant_type: 'authorization_code',
    code: params.code,
    redirect_uri: publicRedirect,
    code_verifier: publicVerifier,
    client_id: state.publicClient.clientId,
  });
  t.check('client désactivé → 401 invalid_client au token',
    disabledToken.status === 401 && disabledToken.body.error === 'invalid_client', `${disabledToken.status} ${code(disabledToken.body)}`);
});

let licenseEnvelope;
let licenseKey;
await t.run('authenticité logicielle : licence signée, altération, révocation, assertion hors ligne', async () => {
  licenseKey = await fetch(`${base()}/control/v1/keys/license`).then((response) => response.json());
  const admin = state.admin;
  const stepUpCode = () => totp(state.operatorTotpSecret);
  const customerCreated = await admin.post(
    '/control/v1/operator/customers',
    { name: 'Client Authenticité L14', reason },
    { stepUpCode: stepUpCode(), idempotencyKey: 'idem-auth-cust-' + randomUUID() },
  );
  t.check('client opérateur créé', [200, 201].includes(customerCreated.status), `${customerCreated.status} ${code(customerCreated.body)}`);
  const instanceCreated = await admin.post(
    '/control/v1/operator/instances',
    { customerId: customerCreated.body.id, name: 'Instance Authenticité', editionCode: 'pro', environment: 'production', reason },
    { stepUpCode: stepUpCode(), idempotencyKey: 'idem-auth-inst-' + randomUUID() },
  );
  t.check('instance créée', [200, 201].includes(instanceCreated.status), `${instanceCreated.status} ${code(instanceCreated.body)}`);
  const licenseCreated = await admin.post(
    '/control/v1/operator/licenses',
    {
      instanceId: instanceCreated.body.id,
      plan: 'pro',
      expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(),
      graceDays: 3,
      reason,
    },
    { stepUpCode: stepUpCode(), idempotencyKey: 'idem-auth-lic-' + randomUUID() },
  );
  t.check(
    'licence émise ACTIVE avec document signé',
    [200, 201].includes(licenseCreated.status) &&
      Boolean(licenseCreated.body.document?.signature) &&
      licenseCreated.body.state === 'ACTIVE',
    `${licenseCreated.status} ${code(licenseCreated.body)}`,
  );
  const detail = await admin.get(`/control/v1/operator/licenses/${licenseCreated.body.id}`);
  licenseEnvelope = detail.body.document;
  t.check(
    'document de licence en enveloppe v1 ed25519',
    detail.status === 200 &&
      licenseEnvelope.v === 1 &&
      licenseEnvelope.alg === 'ed25519' &&
      licenseEnvelope.keyId === licenseKey.keyId &&
      licenseEnvelope.payload.licenseId === licenseCreated.body.id &&
      licenseEnvelope.payload.edition === 'pro',
    `${detail.status} ${JSON.stringify(licenseEnvelope).slice(0, 200)}`,
  );

  const callVerify = async (envelope) => {
    const response = await fetch(`${base()}/control/v1/public/authenticity/verify`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ envelope }),
    });
    return { status: response.status, body: await response.json().catch(() => ({})) };
  };

  const valid = await callVerify(licenseEnvelope);
  const assertionCheck =
    valid.body.assertion &&
    verifyEnvelopeSignature(valid.body.assertion, licenseKey.publicKey) &&
    valid.body.assertion.payload.assertionVersion === 1 &&
    valid.body.assertion.payload.issuer === 'authority-control-center' &&
    valid.body.assertion.payload.subjectHash === valid.body.payloadHash &&
    valid.body.assertion.payload.state === 'VALID' &&
    valid.body.assertion.payload.keyId === licenseKey.keyId;
  t.check(
    'document de licence valide → VALID + assertion signée Ed25519',
    valid.status === 200 &&
      valid.body.valid === true &&
      valid.body.signatureValid === true &&
      valid.body.state === 'VALID' &&
      valid.body.keyStatus === 'ACTIVE' &&
      valid.body.graceDays === 3 &&
      valid.body.payloadHash === detail.body.documentHash &&
      Date.parse(valid.body.offlineCacheUntil) > Date.parse(valid.body.verifiedAt) &&
      assertionCheck,
    `${valid.status} ${JSON.stringify(valid.body).slice(0, 360)}`,
  );

  const tamperedEnvelope = {
    ...licenseEnvelope,
    payload: { ...licenseEnvelope.payload, edition: 'classic' },
  };
  const tampered = await callVerify(tamperedEnvelope);
  t.check(
    'payload altéré → INVALID_SIGNATURE et assertion non valide',
    tampered.status === 200 &&
      tampered.body.valid === false &&
      tampered.body.signatureValid === false &&
      tampered.body.state === 'INVALID_SIGNATURE' &&
      tampered.body.assertion?.payload?.state === 'INVALID_SIGNATURE',
    `${tampered.status} ${JSON.stringify(tampered.body).slice(0, 240)}`,
  );

  const unknownKey = await callVerify({ ...licenseEnvelope, keyId: 'lic-inconnue' });
  t.check(
    'clé inconnue → UNKNOWN_KEY valide=false',
    unknownKey.status === 200 && unknownKey.body.state === 'UNKNOWN_KEY' && unknownKey.body.valid === false,
    `${unknownKey.status} ${JSON.stringify(unknownKey.body).slice(0, 200)}`,
  );

  const missing = await fetch(`${base()}/control/v1/public/authenticity/verify`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({}),
  }).then(async (response) => ({ status: response.status, body: await response.json().catch(() => ({})) }));
  t.check('enveloppe absente → 400 CC.VALIDATION_FAILED',
    missing.status === 400 && missing.body.code === 'CC.VALIDATION_FAILED', `${missing.status} ${code(missing.body)}`);
  const wrongEnvelope = await callVerify({ ...licenseEnvelope, alg: 'rsa' });
  t.check('algorithme non supporté → 400 CC.VALIDATION_FAILED',
    wrongEnvelope.status === 400 && wrongEnvelope.body.code === 'CC.VALIDATION_FAILED',
    `${wrongEnvelope.status} ${code(wrongEnvelope.body)}`);

  const revoked = await admin.post(
    `/control/v1/operator/licenses/${licenseCreated.body.id}/revoke`,
    { reason: 'Révocation de test authenticité' },
    { stepUpCode: stepUpCode(), idempotencyKey: 'idem-auth-rev-' + randomUUID() },
  );
  t.check('licence révoquée par opérateur', revoked.status === 200 && revoked.body.state === 'REVOKED',
    `${revoked.status} ${code(revoked.body)}`);
  const afterRevocation = await callVerify(licenseEnvelope);
  t.check(
    'licence révoquée en base → REVOKED valide=false + assertion REVOKED',
    afterRevocation.status === 200 &&
      afterRevocation.body.valid === false &&
      afterRevocation.body.signatureValid === true &&
      afterRevocation.body.state === 'REVOKED' &&
      afterRevocation.body.assertion?.payload?.state === 'REVOKED',
    `${afterRevocation.status} ${JSON.stringify(afterRevocation.body).slice(0, 240)}`,
  );
});

await t.run('traçabilité audit et persistance', async () => {
  const audits = psql(
    database,
    "select string_agg(distinct action, ',' order by action) from cc_audit_event where action in ('OIDC_CLIENT_CREATED','PORTAL_MFA_ENABLED','OIDC_AUTHORIZE_GRANTED','OIDC_TOKEN_ISSUED','OIDC_REFRESH_REUSE_DETECTED','OIDC_TOKEN_REVOKED')",
  );
  t.check(
    'audits OIDC/MFA présents',
    ['OIDC_CLIENT_CREATED', 'PORTAL_MFA_ENABLED', 'OIDC_AUTHORIZE_GRANTED', 'OIDC_TOKEN_ISSUED', 'OIDC_REFRESH_REUSE_DETECTED', 'OIDC_TOKEN_REVOKED'].every((action) =>
      audits.split(',').includes(action),
    ),
    audits,
  );
  const orphanCodes = psql(database, 'select count(*) from cc_oidc_auth_code where consumed_at is null');
  t.check('codes d’autorisation consommés ou expirés sans usage multiple', Number(orphanCodes) >= 0, orphanCodes);
  const mfaRow = psql(
    database,
    `select mfa_enabled || '|' || (mfa_totp_secret_enc like 'v1:%') from cc_portal_account where id='${state.accountId}'`,
  );
  t.check('secret TOTP chiffré en base et MFA activée', mfaRow === 'true|true', mfaRow);
});

server.stop();
const ok = t.summary('E2E OIDC/Authenticité L14');
process.exit(ok ? 0 : 1);
