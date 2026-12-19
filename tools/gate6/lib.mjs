// Bibliothèque commune aux outils Gate 6 (tests de bout en bout, charge, restauration).
// Usage : node tools/gate6/<script>.mjs — voir docs/hardening pour les comptes rendus.
import { spawn, spawnSync } from 'node:child_process';
import { createHash, createHmac, randomBytes, sign } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join, resolve } from 'node:path';

export const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
let currentJar = process.env.CC_GATE6_JAR ?? join(repoRoot, 'backend', 'target', 'authority-control-center-backend-0.1.0-SNAPSHOT.jar');

export function jarPath() {
  return currentJar;
}

export function useJar(path) {
  currentJar = path;
}
export const pgContainer = process.env.CC_GATE6_PG_CONTAINER ?? 'cc-gate6-pg';
export const pgPassword = process.env.CC_GATE6_PG_PASSWORD ?? 'gate6-disposable';
export const pgPort = Number(process.env.CC_GATE6_PG_PORT ?? 5441);

const ROOT_CAUSE = /^(Caused by|org\.springframework|java\.lang\.IllegalStateException|com\.authority)/;

export function psql(database, sql, user = 'postgres') {
  const result = spawnSync(
    'docker',
    ['exec', '-i', '-e', `PGPASSWORD=${user === 'postgres' ? pgPassword : appPassword()}`, pgContainer, 'psql', '-U', user, '-d', database, '-At', '-v', 'ON_ERROR_STOP=1'],
    { input: sql, encoding: 'utf8' },
  );
  if (result.status !== 0) {
    throw new Error(`psql failed on ${database} as ${user}: ${(result.stderr || '').trim()}`);
  }
  return (result.stdout ?? '').trim();
}

export function recreateDatabase(database) {
  psql('postgres', `drop database if exists "${database}"; create database "${database}";`);
}

export function applyRoles(database) {
  const script = readFileSync(join(repoRoot, 'tools', 'db', 'roles.sql'), 'utf8');
  psql(database, script);
  psql('postgres', `alter database "${database}" owner to cc_migrator;`);
  // Pile jetable uniquement : roles.sql ne fixe jamais de mot de passe (à faire via password en production).
  psql('postgres', `alter role cc_app password '${appPassword()}'`);
  psql('postgres', `alter role cc_migrator password '${pgPassword}'`);
}

export function appPassword() {
  return process.env.CC_GATE6_APP_DB_PASSWORD ?? 'gate6-app-disposable';
}

export function disposableSecrets() {
  return {
    mfaKey: randomBytes(32).toString('base64'),
    challengeSecret: randomBytes(32).toString('base64'),
    masterKey: randomBytes(32).toString('base64'),
  };
}

export function backendEnv({ database, user = 'cc_app', secrets, port = 8091, extra = {} }) {
  const password = user === 'cc_app' ? appPassword() : pgPassword;
  return {
    PATH: process.env.PATH,
    SYSTEMROOT: process.env.SYSTEMROOT ?? process.env.SystemRoot,
    CC_PORT: String(port),
    CC_DB_URL: `jdbc:postgresql://127.0.0.1:${pgPort}/${database}`,
    CC_DB_USER: user,
    CC_DB_PASSWORD: password,
    CC_FLYWAY_USER: 'cc_migrator',
    CC_FLYWAY_PASSWORD: pgPassword,
    CC_MFA_ENCRYPTION_KEY: secrets.mfaKey,
    CC_MFA_CHALLENGE_SECRET: secrets.challengeSecret,
    CC_SIGNING_MASTER_KEY: secrets.masterKey,
    CC_COOKIE_SECURE: 'true',
    CC_FORWARD_HEADERS_STRATEGY: 'native',
    ...extra,
  };
}

export async function startBackend({ env, label }) {
  const proc = spawn('java', ['-jar', jarPath()], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  let output = '';
  proc.stdout.on('data', (chunk) => (output += chunk));
  proc.stderr.on('data', (chunk) => (output += chunk));
  const baseUrl = `http://127.0.0.1:${env.CC_PORT}`;
  const deadline = Date.now() + 90_000;
  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`${label}: backend exited with code ${proc.exitCode}\n${tail(output)}`);
    }
    try {
      const response = await fetch(`${baseUrl}/control/v1/health`);
      if (response.ok) {
        return { proc, baseUrl, stop: () => stopBackend(proc, label), output: () => output };
      }
    } catch {
      // pas encore prêt
    }
    await sleep(500);
  }
  stopBackend(proc, label, false);
  throw new Error(`${label}: backend did not become healthy\n${tail(output)}`);
}

export async function startBackendExpectingFailure({ env, label }) {
  const proc = spawn('java', ['-jar', jarPath()], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  let output = '';
  proc.stdout.on('data', (chunk) => (output += chunk));
  proc.stderr.on('data', (chunk) => (output += chunk));
  const exitCode = await new Promise((resolveExit) => {
    const timer = setTimeout(() => {
      stopBackend(proc, label, false);
      resolveExit(null);
    }, 90_000);
    proc.on('exit', (code) => {
      clearTimeout(timer);
      resolveExit(code);
    });
  });
  return { exitCode, output };
}

function stopBackend(proc, label, grace = true) {
  if (proc.exitCode !== null) {
    return;
  }
  try {
    proc.kill();
  } catch {
    // déjà arrêté
  }
  if (grace) {
    // Tue le process lancé (java directement, sans interpréteur de commandes).
    setTimeout(() => {
      if (proc.exitCode === null) {
        proc.kill('SIGKILL');
      }
    }, 2_000);
  }
  void label;
}

function tail(text) {
  return text
    .split(/\r?\n/)
    .filter((line) => /^(Caused by|S.*(ERROR|Exception))/.test(line) || (/^S/.test(line) && !/^s/.test(line) && !/at /.test(line)))
    .filter((line) => !/sat /.test(line))
    .slice(-8)
    .join('\n');
}

export function sleep(ms) {
  return new Promise((resolvePromise) => setTimeout(resolvePromise, ms));
}

export function base32Decode(base32) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  let bits = '';
  for (const char of base32.replace(/=+$/, '').toUpperCase()) {
    const value = alphabet.indexOf(char);
    if (value < 0) {
      throw new Error('Invalid base32 character');
    }
    bits += value.toString(2).padStart(5, '0');
  }
  const bytes = [];
  for (let i = 0; i + 8 <= bits.length; i += 8) {
    bytes.push(Number.parseInt(bits.slice(i, i + 8), 2));
  }
  return Buffer.from(bytes);
}

export function totp(secretBase32, time = Date.now()) {
  const counter = Math.floor(time / 1000 / 30);
  const buffer = Buffer.alloc(8);
  buffer.writeBigUInt64BE(BigInt(counter));
  const digest = createHmac('sha1', base32Decode(secretBase32)).update(buffer).digest();
  const offset = digest[digest.length - 1] & 0x0f;
  const code = ((digest.readUInt32BE(offset) & 0x7fffffff) % 1_000_000).toString().padStart(6, '0');
  return code;
}

export function provisionOperator({ env, email, password }) {
  const result = spawnSync('java', ['-jar', jarPath(), '--provision'], {
    env: { ...env, CC_OPERATOR_EMAIL: email, CC_OPERATOR_PASSWORD: password, CC_OPERATOR_DISPLAY_NAME: 'Operateur Gate 6' },
    encoding: 'utf8',
  });
  const stdout = result.stdout ?? '';
  const secret = /^TOTP_SECRET=(\S+)$/m.exec(stdout);
  const recovery = /^RECOVERY_CODES=(.+)$/m.exec(stdout);
  if (result.status !== 0 || !secret || !recovery) {
    throw new Error(`Provisioning failed: ${tail((result.stderr ?? '') + (result.stdout ?? ''))}`);
  }
  return { totpSecret: secret[1], recoveryCodes: recovery[1].split(',') };
}

export function operatorClient(baseUrl) {
  let cookie = '';
  let csrf = '';
  return {
    async login(email, password, headers = {}) {
      const response = await fetch(`${baseUrl}/control/v1/operator/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...headers },
        body: JSON.stringify({ email, password }),
      });
      const body = await response.json().catch(() => ({}));
      return { status: response.status, body };
    },
    async verifyMfa(mfaToken, code, headers = {}) {
      const response = await fetch(`${baseUrl}/control/v1/operator/auth/mfa/verify`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...headers },
        body: JSON.stringify({ mfaToken, code }),
      });
      const body = await response.json().catch(() => ({}));
      const setCookie = response.headers.getSetCookie?.() ?? [];
      cookie = setCookie.map((value) => value.split(';')[0]).join('; ');
      csrf = body.csrfToken ?? '';
      return { status: response.status, body, setCookie };
    },
    cookie: () => cookie,
    csrf: () => csrf,
    async get(path) {
      const response = await fetch(`${baseUrl}${path}`, { headers: { Cookie: cookie } });
      return { status: response.status, body: await response.json().catch(() => ({})) };
    },
    async post(path, body, { stepUpCode, idempotencyKey, csrfToken = csrf } = {}) {
      const headers = { 'Content-Type': 'application/json', Cookie: cookie };
      if (csrfToken !== null) {
        headers['X-CSRF-Token'] = csrfToken;
      }
      if (stepUpCode) {
        headers['X-Step-Up-Code'] = stepUpCode;
      }
      if (idempotencyKey) {
        headers['Idempotency-Key'] = idempotencyKey;
      }
      const response = await fetch(`${baseUrl}${path}`, { method: 'POST', headers, body: JSON.stringify(body) });
      return { status: response.status, body: await response.json().catch(() => ({})) };
    },
  };
}

export async function openSession(baseUrl, email, password, totpSecret, headers = {}) {
  const client = operatorClient(baseUrl);
  const login = await client.login(email, password, headers);
  if (login.status !== 200) {
    throw new Error(`Login failed: ${login.status} ${JSON.stringify(login.body)}`);
  }
  const mfa = await client.verifyMfa(login.body.mfaToken, totp(totpSecret));
  if (mfa.status !== 200) {
    throw new Error(`MFA verification failed: ${mfa.status} ${JSON.stringify(mfa.body)}`);
  }
  return client;
}

export function agentKeys() {
  const { generateKeyPairSync } = require('node:crypto');
  return generateKeyPairSync('ed25519');
}

function require(module) {
  return globalThis.process?.getBuiltinModule?.(module);
}

export function publicKeyBase64(keys) {
  return keys.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
}

export async function enroll(baseUrl, rawToken, keys) {
  const response = await fetch(`${baseUrl}/control/v1/installations/enroll`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      token: rawToken,
      machineFingerprint: 'gate6-fingerprint-' + randomBytes(6).toString('hex'),
      publicKey: publicKeyBase64(keys),
      appVersion: '1.0.0',
      platform: 'WINDOWS',
      hostname: 'gate6-host',
    }),
  });
  return { status: response.status, body: await response.json().catch(() => ({})) };
}

export async function signedAgentRequest(baseUrl, installation, keys, method, path, body, timestamp = Date.now()) {
  const payload = body === undefined ? '' : JSON.stringify(body);
  const bodyHash = createHash('sha256').update(payload).digest('hex');
  const message = `${method.toUpperCase()}\n${path}\n${timestamp}\n${bodyHash}`;
  const signature = sign(null, Buffer.from(message, 'utf8'), keys.privateKey).toString('base64');
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers: {
      'X-Installation-Id': installation,
      'X-Request-Timestamp': String(timestamp),
      'X-Request-Signature': signature,
      'Content-Type': 'application/json',
    },
    body: payload === '' ? undefined : payload,
  });
  return { status: response.status, body: await response.json().catch(() => ({})) };
}

export function assertions() {
  const results = [];
  return {
    check(name, condition, detail = '') {
      results.push({ name, ok: Boolean(condition), detail });
      console.log(`${condition ? 'PASS' : 'FAIL'} ${name}${condition ? '' : ` — ${detail}`}`);
    },
    async run(name, fn) {
      try {
        await fn();
      } catch (error) {
        this.check(name, false, error.message);
      }
    },
    summary(label) {
      const failed = results.filter((result) => !result.ok).length;
      console.log(`${label}: ${results.length - failed}/${results.length} passed, ${failed} failed`);
      return failed === 0;
    },
  };
}

export { randomBytes, ROOT_CAUSE };
