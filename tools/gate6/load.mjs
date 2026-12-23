// Test de charge Gate 6 (base jetable obligatoire) : santé, connexion opérateur (BCrypt),
// battement signé, retrait de licence signé, lecture authentifiée.
// Chaque scénario tourne à 1, 10 et 50 requêtes simultanées ; les résultats sont affichés en
// tableau Markdown et comparés aux cibles SLO (docs/hardening/SLO-SLI.md).
// La limitation par IP est relevée pour ce test (CC_AUTH_RATE_LIMIT), elle est testée dans e2e.mjs.
// Usage : node tools/gate6/load.mjs
import {
  agentKeys,
  applyRoles,
  assertions,
  backendEnv,
  disposableSecrets,
  enroll,
  psql,
  provisionOperator,
  recreateDatabase,
  signedAgentRequest,
  startBackend,
  totp,
} from './lib.mjs';
import { cpus, totalmem } from 'node:os';

const database = process.env.CC_GATE6_LOAD_DATABASE ?? 'authority_cc_gate6_load';
const levels = (process.env.CC_GATE6_LOAD_LEVELS ?? '1,10,50').split(',').map(Number);
// Les cibles SLO s'appliquent à la charge nominale ; au-delà, la chaîne d'audit (ordre total, verrou
// adviser) met les écritures en file d'attente : mesure de capacité, pas de régression.
const nominalLevel = Number(process.env.CC_GATE6_LOAD_NOMINAL_LEVEL ?? 10);
const email = 'gate6-load@example.test';
const password = 'Gate6-Load-Password-2026!';
const reason = 'Test de charge Gate 6';
const volumes = { health: 300, login: 60, heartbeat: 300, license: 300, me: 300 };

const t = assertions();
const secrets = disposableSecrets();
const state = { totpSecret: '', installation: '', keys: null, base: '' };

function percentile(sorted, p) {
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[index];
}

async function measure(name, count, concurrency, request) {
  let next = 0;
  const durations = [];
  let errors = 0;
  const worker = async () => {
    while (next < count) {
      const index = next;
      next += 1;
      const started = performance.now();
      try {
        const response = await request(index);
        if (!response.ok) {
          errors += 1;
        }
      } catch {
        errors += 1;
      }
      durations.push(performance.now() - started);
    }
  };
  const started = performance.now();
  await Promise.all(Array.from({ length: concurrency }, worker));
  const elapsed = performance.now() - started;
  durations.sort((a, b) => a - b);
  return {
    name, concurrency, count,
    p50: percentile(durations, 50), p95: percentile(durations, 95), p99: percentile(durations, 99),
    max: durations[durations.length - 1],
    throughput: count / (elapsed / 1000),
    errors,
  };
}

console.log(`Charge Gate 6 — base jetable ${database}, niveaux ${levels.join(', ')}`);
recreateDatabase(database);
applyRoles(database);
const extra = { CC_AUTH_RATE_LIMIT: '1000000' };
if (process.env.CC_GATE6_VIRTUAL_THREADS === 'true') {
  extra.CC_VIRTUAL_THREADS = 'true';
}
const env = backendEnv({ database, secrets, port: 8121, extra });
const provisioned = provisionOperator({ env, email, password });
state.totpSecret = provisioned.totpSecret;
const server = await startBackend({ env, label: 'backend charge' });
state.base = server.baseUrl;
let cookie = '';
let csrf = '';
{
  const login = await fetch(`${state.base}/control/v1/operator/auth/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email, password }),
  });
  const mfa = await fetch(`${state.base}/control/v1/operator/auth/mfa/verify`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ mfaToken: (await login.json()).mfaToken, code: totp(state.totpSecret) }),
  });
  const mfaBody = await mfa.json();
  cookie = mfa.headers.getSetCookie().map((value) => value.split(';')[0]).join('; ');
  csrf = mfaBody.csrfToken;
  const post = (path, body) => fetch(`${state.base}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Cookie: cookie, 'X-CSRF-Token': csrf, 'X-Step-Up-Code': totp(state.totpSecret) },
    body: JSON.stringify(body),
  }).then((r) => r.json());
  const customer = await post('/control/v1/operator/customers', { name: 'Client Charge', reason });
  const instance = await post('/control/v1/operator/instances',
    { customerId: customer.id, name: 'Instance Charge', editionCode: 'pro', environment: 'production', reason });
  await post('/control/v1/operator/licenses', {
    instanceId: instance.id, plan: 'pro', expiresAt: new Date(Date.now() + 86_400_000 * 30).toISOString(), graceDays: 0, reason,
  });
  const token = await post(`/control/v1/operator/instances/${instance.id}/enrollment-tokens`, { reason });
  state.keys = agentKeys();
  state.installation = (await enroll(state.base, token.token, state.keys)).body.installationId;
}
t.check('installation enrôlée pour la charge', Boolean(state.installation));

const scenarios = {
  health: { count: volumes.health, request: () => fetch(`${state.base}/control/v1/health`).then((r) => ({ ok: r.ok })) },
  login: {
    count: volumes.login,
    request: () => fetch(`${state.base}/control/v1/operator/auth/login`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email, password }),
    }).then((r) => ({ ok: r.ok })),
  },
  heartbeat: {
    count: volumes.heartbeat,
    request: () => signedAgentRequest(state.base, state.installation, state.keys, 'POST', '/control/v1/installations/heartbeat',
      { appVersion: '1.0.0', health: 'OK', clockSkewMs: 0 }).then((r) => ({ ok: r.status === 200 })),
  },
  license: {
    count: volumes.license,
    request: () => signedAgentRequest(state.base, state.installation, state.keys, 'GET', '/control/v1/installations/current/license')
      .then((r) => ({ ok: r.status === 200 })),
  },
  me: {
    count: volumes.me,
    request: () => fetch(`${state.base}/control/v1/operator/me`, { headers: { Cookie: cookie } }).then((r) => ({ ok: r.ok })),
  },
};

for (const scenario of Object.values(scenarios)) {
  await scenario.request(0);
}
console.log('| Scénario | Simultanéité | Requêtes | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | débit (req/s) | erreurs |');
console.log('|---|---|---|---|---|---|---|---|---|');
const results = [];
for (const [name, scenario] of Object.entries(scenarios)) {
  for (const level of levels) {
    const result = await measure(name, scenario.count, Math.min(level, scenario.count), scenario.request);
    results.push(result);
    console.log(`| ${name} | ${result.concurrency} | ${result.count} | ${result.p50.toFixed(0)} | ${result.p95.toFixed(0)} | `
      + `${result.p99.toFixed(0)} | ${result.max.toFixed(0)} | ${result.throughput.toFixed(1)} | ${result.errors} |`);
  }
}

const worst = (name, field) => Math.max(...results.filter((r) => r.name === name && r.concurrency <= nominalLevel).map((r) => r[field]));
t.check(`connexion opérateur p95 < 2 000 ms à ${nominalLevel} simultanées (SLO)`, worst('login', 'p95') < 2000, `${worst('login', 'p95').toFixed(0)} ms`);
t.check(`battement signé p95 < 500 ms à ${nominalLevel} simultanées (SLO)`, worst('heartbeat', 'p95') < 500, `${worst('heartbeat', 'p95').toFixed(0)} ms`);
t.check(`retrait de licence p95 < 300 ms à ${nominalLevel} simultanées (SLO)`, worst('license', 'p95') < 300, `${worst('license', 'p95').toFixed(0)} ms`);
t.check("aucune erreur jusqu'à la saturation", results.every((r) => r.errors === 0),
  results.filter((r) => r.errors > 0).map((r) => `${r.name}@${r.concurrency}:${r.errors}`).join(', '));
t.check('chaîne d\'audit cohérente avec l\'activité',
  Number(psql(database, 'select count(*) from cc_audit_event')) > 0);

const ok = t.summary('Charge Gate 6');
console.log(`Horodatage : ${new Date().toISOString()} — ${JSON.stringify({ node: process.version, cpus: cpus().length, memoryGb: Math.round(totalmem() / 1073741824), levels: levels.join(','), volumes, virtualThreads: extra.CC_VIRTUAL_THREADS === 'true' })}`);
server.stop();
process.exit(ok ? 0 : 1);
