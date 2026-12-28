// Coffre OS de la clé d'installation du client runtime de référence (L25).
// - Windows : DPAPI (portée CurrentUser), secret transmis à PowerShell par stdin,
//   jamais par la ligne de commande ni par un fichier en clair.
// - Linux : Secret Service via secret-tool, secret transmis par stdin.
// - macOS / TPM2 : adaptateurs natifs attendus dans les éditions (ADR d'impact L25),
//   le client de référence échoue fermé plutôt que de dégrader vers un fichier clair.
import { spawnSync } from 'node:child_process';
import { readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { writeFileAtomic } from './atomic-store.mjs';

export const PROVIDERS = Object.freeze({
  WINDOWS_DPAPI: 'WINDOWS_DPAPI',
  MACOS_KEYCHAIN: 'MACOS_KEYCHAIN',
  LINUX_SECRET_SERVICE: 'LINUX_SECRET_SERVICE',
  TPM2: 'TPM2',
});

export const KEY_STORE_VERSION = 1;
const SERVICE = 'authority-cc-runtime-client';
const DPAPI_ENTROPY = 'authority-cc-runtime-client-v1';
const PRIVATE_KEY_HEADER = '-----BEGIN PRIVATE KEY-----';

const DPAPI_SCRIPT = `
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$b64 = [Console]::In.ReadToEnd()
$bytes = [Convert]::FromBase64String($b64.Trim())
$entropy = [Text.Encoding]::UTF8.GetBytes('${DPAPI_ENTROPY}')
$out = [Security.Cryptography.ProtectedData]::__MODE__($bytes, $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
[Console]::Out.Write([Convert]::ToBase64String($out))
`;

export class KeyStoreError extends Error {
  constructor(code, message) {
    super(message);
    this.name = 'KeyStoreError';
    this.code = code;
  }
}

function defaultRunner(command, args, options = {}) {
  return spawnSync(command, args, {
    encoding: 'utf8',
    maxBuffer: 16 * 1024 * 1024,
    windowsHide: true,
    ...options,
  });
}

function commandAvailable(runner, command, args = ['--version']) {
  const result = runner(command, args, { timeout: 10_000 });
  return result?.status === 0;
}

export function detectProvider({ platform = process.platform, runner = defaultRunner } = {}) {
  if (platform === 'win32') {
    return commandAvailable(runner, 'powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', '$PSVersionTable.PSVersion.Major'])
      ? { provider: PROVIDERS.WINDOWS_DPAPI, reason: null }
      : { provider: null, reason: 'POWERSHELL_UNAVAILABLE' };
  }
  if (platform === 'linux') {
    return commandAvailable(runner, 'sh', ['-c', 'command -v secret-tool'])
      ? { provider: PROVIDERS.LINUX_SECRET_SERVICE, reason: null }
      : { provider: null, reason: 'SECRET_SERVICE_UNAVAILABLE' };
  }
  if (platform === 'darwin') {
    return { provider: null, reason: 'KEYCHAIN_NATIVE_ADAPTER_REQUIRED' };
  }
  return { provider: null, reason: 'UNSUPPORTED_PLATFORM' };
}

function normalizeProvider(value) {
  if (!value || value === 'auto') {
    return null;
  }
  const upper = String(value).trim().toUpperCase().replaceAll('-', '_');
  return PROVIDERS[upper] ?? null;
}

function runDpapi(mode, input, runner) {
  const result = runner('powershell.exe', [
    '-NoProfile',
    '-NonInteractive',
    '-Command',
    DPAPI_SCRIPT.replace('__MODE__', mode),
  ], { input, timeout: 30_000 });
  if (result?.status !== 0 || typeof result.stdout !== 'string' || result.stdout.trim() === '') {
    throw new KeyStoreError(
      mode === 'Protect' ? 'KEY_PROTECT_FAILED' : 'KEY_UNPROTECT_FAILED',
      `DPAPI ${mode} a échoué (code ${result?.status ?? 'inconnu'}).`,
    );
  }
  return result.stdout.trim();
}

function secretTool(runner, args, input, failureCode = 'KEY_PROTECT_FAILED') {
  const result = runner('secret-tool', args, { input, timeout: 30_000 });
  if (result?.status !== 0) {
    throw new KeyStoreError(failureCode, `Secret Service a échoué (code ${result?.status ?? 'inconnu'}).`);
  }
  return typeof result.stdout === 'string' ? result.stdout : '';
}

export function protectPrivateKey(privateKeyPem, {
  provider = null,
  stateDir,
  runner = defaultRunner,
  platform = process.platform,
} = {}) {
  if (typeof privateKeyPem !== 'string' || !privateKeyPem.includes(PRIVATE_KEY_HEADER)) {
    throw new KeyStoreError('PRIVATE_KEY_INVALID', 'Clé privée PEM absente ou non prise en charge.');
  }
  if (!stateDir) {
    throw new KeyStoreError('STATE_DIR_REQUIRED', 'Répertoire d’état requis.');
  }
  const selected = normalizeProvider(provider) ?? detectProvider({ platform, runner }).provider;
  if (!selected) {
    throw new KeyStoreError(
      'KEY_PROTECTION_UNAVAILABLE',
      'Aucun coffre OS/TPM disponible ; aucun repli en clair n’est autorisé.',
    );
  }
  const keyId = randomUUID();
  if (selected === PROVIDERS.WINDOWS_DPAPI) {
    const ciphertext = runDpapi('Protect', Buffer.from(privateKeyPem, 'utf8').toString('base64'), runner);
    const blob = `installation-key-${keyId}.dpapi`;
    writeFileAtomic(join(stateDir, blob), Buffer.from(ciphertext, 'base64'));
    return {
      v: KEY_STORE_VERSION,
      provider: selected,
      keyId,
      scope: 'CurrentUser',
      blob,
    };
  }
  if (selected === PROVIDERS.LINUX_SECRET_SERVICE) {
    secretTool(runner, ['store', `--label=Authority runtime client ${keyId}`, 'service', SERVICE, 'account', keyId], privateKeyPem);
    return {
      v: KEY_STORE_VERSION,
      provider: selected,
      keyId,
      service: SERVICE,
      account: keyId,
    };
  }
  if (selected === PROVIDERS.MACOS_KEYCHAIN) {
    throw new KeyStoreError(
      'KEYCHAIN_NATIVE_ADAPTER_REQUIRED',
      'L’adaptateur Keychain natif doit être fourni par l’édition macOS (l’interface security expose le secret en argument).',
    );
  }
  throw new KeyStoreError(
    'TPM_ADAPTER_REQUIRED',
    'L’adaptateur TPM2 natif doit être fourni par l’édition (le client de référence n’implémente pas de scellement TPM direct).',
  );
}

export function unprotectPrivateKey(descriptor, { stateDir, runner = defaultRunner } = {}) {
  if (!descriptor || descriptor.v !== KEY_STORE_VERSION || typeof descriptor.provider !== 'string') {
    throw new KeyStoreError('KEY_DESCRIPTOR_INVALID', 'Descripteur de clé protégée invalide.');
  }
  let pem;
  if (descriptor.provider === PROVIDERS.WINDOWS_DPAPI) {
    if (!descriptor.blob || !stateDir) {
      throw new KeyStoreError('KEY_DESCRIPTOR_INVALID', 'Blob DPAPI absent.');
    }
    let ciphertext;
    try {
      ciphertext = readFileSync(join(stateDir, descriptor.blob)).toString('base64');
    } catch {
      throw new KeyStoreError('KEY_BLOB_MISSING', 'Blob de clé protégée introuvable.');
    }
    pem = Buffer.from(runDpapi('Unprotect', ciphertext, runner), 'base64').toString('utf8');
  } else if (descriptor.provider === PROVIDERS.LINUX_SECRET_SERVICE) {
    if (!descriptor.service || !descriptor.account) {
      throw new KeyStoreError('KEY_DESCRIPTOR_INVALID', 'Référence Secret Service incomplète.');
    }
    pem = secretTool(runner, ['lookup', 'service', descriptor.service, 'account', descriptor.account], undefined, 'KEY_UNPROTECT_FAILED');
  } else if (descriptor.provider === PROVIDERS.MACOS_KEYCHAIN) {
    throw new KeyStoreError('KEYCHAIN_NATIVE_ADAPTER_REQUIRED', 'Adaptateur Keychain natif requis par l’édition macOS.');
  } else if (descriptor.provider === PROVIDERS.TPM2) {
    throw new KeyStoreError('TPM_ADAPTER_REQUIRED', 'Adaptateur TPM2 natif requis par l’édition.');
  } else {
    throw new KeyStoreError('KEY_DESCRIPTOR_INVALID', 'Fournisseur de coffre inconnu.');
  }
  if (typeof pem !== 'string' || !pem.includes(PRIVATE_KEY_HEADER)) {
    throw new KeyStoreError('KEY_UNPROTECT_FAILED', 'Le coffre n’a pas restitué une clé privée valide.');
  }
  return pem;
}

export function destroyProtectedKey(descriptor, { stateDir, runner = defaultRunner } = {}) {
  if (!descriptor) {
    return;
  }
  if (descriptor.provider === PROVIDERS.WINDOWS_DPAPI && descriptor.blob && stateDir) {
    rmSync(join(stateDir, descriptor.blob), { force: true });
    return;
  }
  if (descriptor.provider === PROVIDERS.LINUX_SECRET_SERVICE && descriptor.service && descriptor.account) {
    try {
      runner('secret-tool', ['clear', 'service', descriptor.service, 'account', descriptor.account], { timeout: 10_000 });
    } catch {
      // La suppression au mieux ne doit pas masquer l'erreur d'enrôlement initiale.
    }
  }
}
