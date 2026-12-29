// Preuve L26 / CC-ADR-036 : CA du Control Center, certificat X.509 par installation,
// rotation, révocation immédiate, endpoint agent en mTLS réel et garde de port.
// Base jetable obligatoire (conteneur cc-gate6-pg, port 5441).
// Usage : node tools/gate6/agent-mtls-pki-e2e.mjs
import {
  X509Certificate, createHash, generateKeyPairSync, randomUUID,
} from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { request as httpsRequest } from 'node:https';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  applyRoles, assertions, backendEnv, disposableSecrets, enroll, openSession, provisionOperator, psql,
  recreateDatabase, signedAgentRequest, startBackend, totp,
} from './lib.mjs';
import { generateInstallationKeys } from './runtime-client.mjs';

const database = process.env.CC_GATE6_AGENT_PKI_DATABASE ?? 'authority_cc_gate6_agent_pki';
const email = 'agent-pki-admin@example.test';
const password = 'Agent-Pki-Password-2026!';
const reason = 'Test mTLS agents L26';
const mtlsPort = Number(process.env.CC_GATE6_AGENT_PKI_MTLS_PORT ?? 8444);
const httpPort = 8125;
const root = resolve(import.meta.dirname, '..', '..');
const workDir = mkdtempSync(join(tmpdir(), 'cc-agent-pki-'));
const pkiDir = join(workDir, 'pki');
const t = assertions();
const secrets = disposableSecrets();
const state = {
  base: '', totpSecret: '', customerId: '', instanceId: '', token: '', installationId: '',
  keys: null, caPem: '', cert1: null, cert2: null, cert3: null,
};
const issuedPath = '/control/v1/installations/current/agent-certificate';
const identityPath = '/control/v1/agents/current/identity';

function code(body) {
  return body?.code ?? JSON.stringify(body).slice(0, 200);
}

function initPki() {
  const bash = process.env.CC_BASH ?? 'bash';
  const result = spawnSync(
    bash,
    [join(root, 'tools', 'pki', 'cc-pki-init.sh'), '--out', pkiDir, '--mtls-port', String(mtlsPort)],
    { encoding: 'utf8', timeout: 120_000 },
  );
  if (result.status !== 0) {
    throw new Error(`cc-pki-init.sh → ${result.status}\n${result.stdout ?? ''}${result.stderr ?? ''}`);
  }
  const env = {};
  for (const line of readFileSync(join(pkiDir, 'mtls.env'), 'utf8').split(/\r?\n/)) {
    const match = /^([A-Z0-9_]+)=(.*)$/.exec(line);
    if (match) {
      env[match[1]] = match[2].replace(/^'|'$/g, '');
    }
  }
  env.CC_AGENT_PKI_MTLS_PORT = String(mtlsPort);
  return env;
}

function ecKeys() {
  return generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
}

function spkiBase64(keys) {
  return keys.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
}

function privatePem(keys) {
  return keys.privateKey.export({ type: 'pkcs8', format: 'pem' });
}

function mtlsIdentity({ certPem, keyPem, caPem }) {
  return new Promise((resolvePromise, reject) => {
    const req = httpsRequest({
      host: '127.0.0.1',
      port: mtlsPort,
      path: identityPath,
      method: 'GET',
      key: keyPem,
      cert: certPem,
      ca: caPem,
      servername: 'localhost',
      rejectUnauthorized: true,
      headers: { Accept: 'application/json' },
      timeout: 15_000,
    }, (res) => {
      let text = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => (text += chunk));
      res.on('end', () => {
        let body = {};
        try {
          body = JSON.parse(text);
        } catch {
          body = { raw: text };
        }
        resolvePromise({ status: res.statusCode, body });
      });
    });
    req.on('timeout', () => req.destroy(new Error('mTLS timeout')));
    req.on('error', reject);
    req.end();
  });
}

async function mtlsWithoutClientCertificate(caPem) {
  try {
    await new Promise((resolvePromise, reject) => {
      const req = httpsRequest({
        host: '127.0.0.1',
        port: mtlsPort,
        path: identityPath,
        method: 'GET',
        ca: caPem,
        servername: 'localhost',
        rejectUnauthorized: true,
        timeout: 15_000,
      }, (res) => res.resume().on('end', resolvePromise));
      req.on('timeout', () => req.destroy(new Error('timeout')));
      req.on('error', reject);
      req.end();
    });
    return false;
  } catch {
    return true;
  }
}

function issue(body) {
  return signedAgentRequest(state.base, state.installationId, state.keys, 'POST', issuedPath, body);
}

let admin;
async function openAdmin() {
  admin = await openSession(state.base, email, password, state.totpSecret, { 'X-Forwarded-For': '198.51.100.140' });
}

async function postAs(path, body, { idem } = {}) {
  const response = await admin.post(path, body, {
    stepUpCode: totp(state.totpSecret),
    idempotencyKey: idem ?? undefined,
  });
  if (![200, 201, 202].includes(response.status)) {
    throw new Error(`${path} → ${response.status} ${code(response.body)}`);
  }
  return response;
}

console.log(`E2E mTLS et PKI agents L26 — base jetable ${database}, mTLS ${mtlsPort}`);
recreateDatabase(database);
applyRoles(database);
const pkiEnv = initPki();
const env = backendEnv({ database, secrets, port: httpPort, extra: pkiEnv });

await t.run('provisionnement et migrations V1–V21', async () => {
  applyRoles(database);
  const provisioned = provisionOperator({ env, email, password });
  applyRoles(database);
  state.totpSecret = provisioned.totpSecret;
  const versions = psql(database,
    'select string_agg(version, \',\' order by installed_rank) from flyway_schema_history where success');
  t.check('migrations V1 à V21 appliquées (V21 facturation avancée)',
    versions === '1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21', versions);
  const table = psql(database,
    "select count(*) from information_schema.tables where table_name = 'cc_agent_certificate'");
  t.check('table cc_agent_certificate créée', table === '1', table);
});

let server;
await t.run('démarrage du backend avec CA et connecteur mTLS', async () => {
  server = await startBackend({ env, label: 'backend mTLS agents' });
  state.base = server.baseUrl;
  t.check('fichiers PKI : CA, clé CA, keystore et truststore PKCS12',
    existsSync(join(pkiDir, 'ca.crt')) && existsSync(join(pkiDir, 'ca.key'))
      && existsSync(join(pkiDir, 'mtls-keystore.p12')) && existsSync(join(pkiDir, 'mtls-truststore.p12')),
    'matériel PKI incomplet');
});

await t.run('CA publique et garde de port', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/agents/ca`);
  const ca = await anonymous.json();
  state.caPem = ca.certificatePem ?? '';
  t.check('CA exposée sans authentification → 200 PEM',
    anonymous.status === 200 && state.caPem.includes('BEGIN CERTIFICATE')
      && /^[0-9a-f]{64}$/.test(ca.fingerprintSha256 ?? ''), `${anonymous.status} ${code(ca)}`);
  const certificate = new X509Certificate(state.caPem);
  t.check('CA racine : nom, auto-signée et empreinte cohérente',
    certificate.subject.includes('Authority Control Center Agent CA')
      && certificate.checkIssued(certificate)
      && createHash('sha256').update(certificate.raw).digest('hex') === ca.fingerprintSha256,
    certificate.subject);
  const plain = await fetch(`${state.base}${identityPath}`);
  t.check('identité mTLS inaccessible sur le connecteur HTTP → 404', plain.status === 404, String(plain.status));
  t.check('handshake mTLS sans certificat client refusé',
    await mtlsWithoutClientCertificate(state.caPem), 'handshake accepté');
});

await t.run('instance, jeton et enrôlement de l’agent', async () => {
  await openAdmin();
  const customer = await postAs('/control/v1/operator/customers', { name: 'Client PKI L26', reason });
  state.customerId = customer.body.id;
  const instance = await postAs('/control/v1/operator/instances', {
    customerId: state.customerId,
    name: 'Instance PKI L26',
    editionCode: 'pro',
    environment: 'production',
    reason,
  });
  state.instanceId = instance.body.id;
  const token = await postAs(`/control/v1/operator/instances/${state.instanceId}/enrollment-tokens`, { reason });
  state.token = token.body.token;
  state.keys = generateInstallationKeys();
  const enrolled = await enroll(state.base, state.token, state.keys);
  state.installationId = enrolled.body.installationId;
  t.check('installation enrôlée (Ed25519) prête pour la demande de certificat',
    enrolled.status === 201 && /^[0-9a-f-]{36}$/.test(state.installationId),
    `${enrolled.status} ${code(enrolled.body)}`);
});

await t.run('gardes de la demande de certificat signée', async () => {
  const anonymousResponse = await fetch(`${state.base}${issuedPath}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ publicKeySpki: spkiBase64(ecKeys()) }),
  });
  const anonymous = { status: anonymousResponse.status, body: await anonymousResponse.json().catch(() => ({})) };
  t.check('demande sans signature → 403 CC.SIGNATURE_INVALID',
    anonymous.status === 403 && anonymous.body.code === 'CC.SIGNATURE_INVALID',
    `${anonymous.status} ${code(anonymous.body)}`);
  const wrongKey = await signedAgentRequest(
    state.base, state.installationId, generateInstallationKeys(), 'POST', issuedPath,
    { publicKeySpki: spkiBase64(ecKeys()) });
  t.check('signature avec une autre clé → 403 CC.SIGNATURE_INVALID',
    wrongKey.status === 403 && wrongKey.body.code === 'CC.SIGNATURE_INVALID',
    `${wrongKey.status} ${code(wrongKey.body)}`);
  const p384 = generateKeyPairSync('ec', { namedCurve: 'secp384r1' });
  const invalid = await issue({ publicKeySpki: spkiBase64(p384) });
  t.check('clé P-384 refusée → 400 CC.VALIDATION_FAILED',
    invalid.status === 400 && invalid.body.code === 'CC.VALIDATION_FAILED',
    `${invalid.status} ${code(invalid.body)}`);
  const garbage = await issue({ publicKeySpki: 'not-base64' });
  t.check('clé illisible refusée → 400 CC.VALIDATION_FAILED',
    garbage.status === 400 && garbage.body.code === 'CC.VALIDATION_FAILED',
    `${garbage.status} ${code(garbage.body)}`);
});

await t.run('émission : certificat client signé par la CA et mTLS réel', async () => {
  const keys = ecKeys();
  const issued = await issue({ publicKeySpki: spkiBase64(keys) });
  const body = issued.body;
  t.check('certificat émis → 201 avec PEM, série, empreinte et CA',
    issued.status === 201 && (body.certificatePem ?? '').includes('BEGIN CERTIFICATE')
      && /^[0-9A-F]+$/.test(body.serialNumber ?? '') && /^[0-9a-f]{64}$/.test(body.fingerprintSha256 ?? '')
      && body.ca?.certificatePem === state.caPem,
    `${issued.status} ${code(body)}`);
  const leaf = new X509Certificate(body.certificatePem);
  const ca = new X509Certificate(state.caPem);
  t.check('X.509 : sujet lié à l’installation, clientAuth, non-CA, signé par la CA',
    leaf.subject.includes(state.installationId) && leaf.checkIssued(ca)
      && leaf.verify(ca.publicKey)
      && leaf.keyUsage.includes('1.3.6.1.5.5.7.3.2')
      && !leaf.ca,
    `${leaf.subject} / ${leaf.keyUsage}`);
  t.check('empreinte annoncée = empreinte SHA-256 du DER',
    createHash('sha256').update(leaf.raw).digest('hex') === body.fingerprintSha256,
    body.fingerprintSha256);
  const identity = await mtlsIdentity({ certPem: body.certificatePem, keyPem: privatePem(keys), caPem: state.caPem });
  t.check('mTLS réel : identité renvoyée pour l’installation et le certificat émis',
    identity.status === 200 && identity.body.installationId === state.installationId
      && identity.body.certificateId === body.certificateId
      && identity.body.certificateStatus === 'ACTIVE',
    `${identity.status} ${code(identity.body)}`);
  state.cert1 = { id: body.certificateId, fingerprint: body.fingerprintSha256, ...keys, pem: body.certificatePem };
  t.check('aucune clé privée stockée en base',
    psql(database,
      "select count(*) from cc_agent_certificate where certificate_pem like '%PRIVATE KEY%' or public_key_spki like '%PRIVATE KEY%'") === '0',
    'matériel privé détecté');
});

await t.run('rotation : nouvel émission révoque l’ancien certificat immédiatement', async () => {
  const keys = ecKeys();
  const issued = await issue({ publicKeySpki: spkiBase64(keys) });
  t.check('second certificat émis et ancien identifié comme tourné',
    issued.status === 201 && issued.body.rotatedCertificateId === state.cert1.id,
    `${issued.status} ${code(issued.body)}`);
  const old = await mtlsIdentity({
    certPem: state.cert1.pem, keyPem: privatePem(state.cert1), caPem: state.caPem,
  });
  t.check('ancien certificat → 403 CC.AGENT_CERTIFICATE_REVOKED',
    old.status === 403 && old.body.code === 'CC.AGENT_CERTIFICATE_REVOKED',
    `${old.status} ${code(old.body)}`);
  const next = await mtlsIdentity({ certPem: issued.body.certificatePem, keyPem: privatePem(keys), caPem: state.caPem });
  t.check('nouveau certificat → 200 identité', next.status === 200, `${next.status} ${code(next.body)}`);
  state.cert2 = { id: issued.body.certificateId, fingerprint: issued.body.fingerprintSha256, ...keys, pem: issued.body.certificatePem };
  const stored = psql(database,
    `select string_agg(status || ':' || coalesce(revocation_reason, '-'), ',' order by issued_at)
       from cc_agent_certificate where installation_id = '${state.installationId}'`);
  t.check('base : un seul ACTIVE, ancien REVOKED:ROTATED', stored === 'REVOKED:ROTATED,ACTIVE:-', stored);
});

await t.run('expiration : certificat périmé refusé sur mTLS', async () => {
  psql(database,
    `update cc_agent_certificate set expires_at = now() - interval '1 hour' where id = '${state.cert2.id}'`);
  const expired = await mtlsIdentity({
    certPem: state.cert2.pem, keyPem: privatePem(state.cert2), caPem: state.caPem,
  });
  t.check('certificat expiré → 403 CC.AGENT_CERTIFICATE_EXPIRED',
    expired.status === 403 && expired.body.code === 'CC.AGENT_CERTIFICATE_EXPIRED',
    `${expired.status} ${code(expired.body)}`);
  const rejected = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'AGENT_CERTIFICATE_REJECTED'
       and metadata->>'reason' = 'EXPIRED'`));
  t.check('rejet d’expiration audité', rejected >= 1, `count=${rejected}`);
});

await t.run('garde opérateur : lecture, step-up et idempotence', async () => {
  const anonymous = await fetch(`${state.base}/control/v1/operator/installations/${state.installationId}/agent-certificates`);
  t.check('liste des certificats sans session → 401', anonymous.status === 401, String(anonymous.status));
  const list = await admin.get(`/control/v1/operator/installations/${state.installationId}/agent-certificates`);
  t.check('liste opérateur : 2 certificats, statuts cohérents',
    list.status === 200 && Array.isArray(list.body) && list.body.length === 2
      && list.body.some((entry) => entry.status === 'ACTIVE')
      && list.body.some((entry) => entry.status === 'REVOKED' && entry.revocationReason === 'ROTATED'),
    `${list.status} ${JSON.stringify(list.body).slice(0, 200)}`);
  const revokePath = `/control/v1/operator/installations/${state.installationId}/agent-certificates/${state.cert2.id}/revoke`;
  const noIdempotency = await admin.post(revokePath, { reason }, { stepUpCode: totp(state.totpSecret) });
  t.check('révocation sans Idempotency-Key → 400 CC.IDEMPOTENCY_REQUIRED',
    noIdempotency.status === 400 && noIdempotency.body.code === 'CC.IDEMPOTENCY_REQUIRED',
    `${noIdempotency.status} ${code(noIdempotency.body)}`);
  const badStepUp = await admin.post(revokePath, { reason }, { stepUpCode: '12345', idempotencyKey: 'pki-bad-stepup' });
  t.check('révocation sans step-up valide → 403 CC.STEP_UP_REQUIRED',
    badStepUp.status === 403 && badStepUp.body.code === 'CC.STEP_UP_REQUIRED',
    `${badStepUp.status} ${code(badStepUp.body)}`);
  const idempotencyKey = 'agent-pki-revoke-' + createHash('sha256').update(state.cert2.id).digest('hex').slice(0, 16);
  const revoked = await admin.post(revokePath, { reason }, {
    stepUpCode: totp(state.totpSecret), idempotencyKey,
  });
  t.check('révocation opérateur → 200 statut REVOKED',
    revoked.status === 200 && revoked.body.status === 'REVOKED'
      && revoked.body.revocationReason === 'OPERATOR',
    `${revoked.status} ${code(revoked.body)}`);
  const replay = await admin.post(revokePath, { reason }, {
    stepUpCode: totp(state.totpSecret), idempotencyKey,
  });
  t.check('rejeu idempotent sans nouvelle opération',
    replay.status === 200 && replay.body.status === 'REVOKED', `${replay.status} ${code(replay.body)}`);
  const afterReplay = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'AGENT_CERTIFICATE_REVOKED'`));
  t.check('audit AGENT_CERTIFICATE_REVOKED unique', afterReplay === 1, `count=${afterReplay}`);
  const refused = await mtlsIdentity({
    certPem: state.cert2.pem, keyPem: privatePem(state.cert2), caPem: state.caPem,
  });
  t.check('révocation immédiate : mTLS → 403 CC.AGENT_CERTIFICATE_REVOKED',
    refused.status === 403 && refused.body.code === 'CC.AGENT_CERTIFICATE_REVOKED',
    `${refused.status} ${code(refused.body)}`);
});

await t.run('installation révoquée : émission et mTLS refusés', async () => {
  const keys = ecKeys();
  const issued = await issue({ publicKeySpki: spkiBase64(keys) });
  t.check('troisième certificat émis avant révocation de l’installation',
    issued.status === 201, `${issued.status} ${code(issued.body)}`);
  state.cert3 = { id: issued.body.certificateId, ...keys, pem: issued.body.certificatePem };
  const before = await mtlsIdentity({ certPem: state.cert3.pem, keyPem: privatePem(keys), caPem: state.caPem });
  t.check('certificat actif accepté avant révocation', before.status === 200, `${before.status} ${code(before.body)}`);
  await postAs(`/control/v1/operator/installations/${state.installationId}/revoke`, { reason },
    { idem: randomUUID() });
  const after = await mtlsIdentity({ certPem: state.cert3.pem, keyPem: privatePem(keys), caPem: state.caPem });
  t.check('installation révoquée → mTLS 403 CC.INSTALLATION_REVOKED',
    after.status === 403 && after.body.code === 'CC.INSTALLATION_REVOKED',
    `${after.status} ${code(after.body)}`);
  const issueAfter = await issue({ publicKeySpki: spkiBase64(ecKeys()) });
  t.check('nouvelle demande de certificat → 403 CC.INSTALLATION_REVOKED',
    issueAfter.status === 403 && issueAfter.body.code === 'CC.INSTALLATION_REVOKED',
    `${issueAfter.status} ${code(issueAfter.body)}`);
});

await t.run('audit de la chaîne PKI', async () => {
  const issued = Number(psql(database, `select count(*) from cc_audit_event where action = 'AGENT_CERTIFICATE_ISSUED'`));
  const authenticated = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'AGENT_MTLS_AUTHENTICATED'`));
  const rejected = Number(psql(database,
    `select count(*) from cc_audit_event where action = 'AGENT_CERTIFICATE_REJECTED'`));
  t.check('audits émission (3), authentifications mTLS et rejets présents',
    issued === 3 && authenticated >= 3 && rejected >= 2,
    `issued=${issued} auth=${authenticated} rejected=${rejected}`);
  const chained = psql(database,
    `select count(*) from cc_audit_event where action like 'AGENT_%' and hash is null`);
  t.check('tous les événements PKI sont chaînés (hash non nul)', chained === '0', chained);
});

await t.run('documentation, contrat et console', async () => {
  const adr = join(root, 'docs', 'adr', 'CC-ADR-036-mtls-agents-pki.md');
  const runbook = join(root, 'docs', 'runbooks', 'AGENT-MTLS.md');
  const contracts = join(root, 'docs', 'contracts', 'CONTRACTS-CONTROL-V1.md');
  const openapi = join(root, 'docs', 'contracts', 'control-v1.openapi.yaml');
  t.check('CC-ADR-036 et runbook AGENT-MTLS présents',
    existsSync(adr) && existsSync(runbook), 'document manquant');
  const adrText = existsSync(adr) ? readFileSync(adr, 'utf8') : '';
  t.check('ADR : CA fichier, rotation, révocation immédiate et absence de clé privée en base',
    /rotation/i.test(adrText) && /révocation immédiate/i.test(adrText)
      && /clé privée/i.test(adrText) && /fichier/i.test(adrText),
    adrText.slice(0, 200));
  const contractsText = existsSync(contracts) ? readFileSync(contracts, 'utf8') : '';
  t.check('CONTRACTS §3.25 et endpoint agent-certificate documentés',
    contractsText.includes('3.25') && contractsText.includes('agent-certificate'),
    'contrat incomplet');
  const openapiText = existsSync(openapi) ? readFileSync(openapi, 'utf8') : '';
  t.check('OpenAPI : /agents/ca, /agents/current/identity et agent-certificate',
    openapiText.includes('/agents/ca') && openapiText.includes('/agents/current/identity')
      && openapiText.includes('agent-certificate'),
    'OpenAPI incomplet');
  const instances = readFileSync(join(root, 'frontend', 'src', 'app', 'pages', 'instances-page.ts'), 'utf8');
  const apiService = readFileSync(join(root, 'frontend', 'src', 'app', 'core', 'api.service.ts'), 'utf8');
  t.check('console Instances : section certificats mTLS et révocation',
    instances.includes('Certificats mTLS') && instances.includes('agentCertificates')
      && apiService.includes('agent-certificates') && apiService.includes('/revoke'),
    'console incomplète');
  const envExample = readFileSync(join(root, '.env.example'), 'utf8');
  t.check('.env.example : variables PKI et mTLS documentées',
    envExample.includes('CC_AGENT_PKI_ENABLED') && envExample.includes('CC_AGENT_PKI_MTLS_PORT'),
    'variables absentes');
});

const ok = t.summary('E2E mTLS et PKI agents L26');
server?.stop();
rmSync(workDir, { recursive: true, force: true });
process.exitCode = ok ? 0 : 1;
