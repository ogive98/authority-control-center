// Écritures atomiques et permissions privées du client runtime de référence (L25).
// Aucun secret ne transite par les métadonnées : seuls des fichiers protégés par
// le coffre OS (blob DPAPI/Secret Service) ou des données publiques sont écrits.
import { chmodSync, closeSync, fsyncSync, mkdirSync, openSync, renameSync, rmSync, writeSync } from 'node:fs';
import { dirname } from 'node:path';
import { randomBytes } from 'node:crypto';

export const PRIVATE_DIR_MODE = 0o700;
export const PRIVATE_FILE_MODE = 0o600;

export function ensurePrivateDir(path) {
  mkdirSync(path, { recursive: true, mode: PRIVATE_DIR_MODE });
  try {
    chmodSync(path, PRIVATE_DIR_MODE);
  } catch {
    // Windows applique une ACL au lieu du mode POSIX ; le durcissement reste porté par l'OS.
  }
}

export function writeFileAtomic(path, content, { mode = PRIVATE_FILE_MODE } = {}) {
  ensurePrivateDir(dirname(path));
  const temporary = `${path}.${randomBytes(6).toString('hex')}.tmp`;
  let fd;
  try {
    fd = openSync(temporary, 'wx', mode);
    writeSync(fd, content);
    fsyncSync(fd);
    closeSync(fd);
    fd = undefined;
    renameSync(temporary, path);
    try {
      chmodSync(path, mode);
    } catch {
      // Voir ensurePrivateDir : le mode POSIX n'est pas garanti sous Windows.
    }
  } catch (error) {
    if (fd !== undefined) {
      try {
        closeSync(fd);
      } catch {
        // Le descripteur est peut-être déjà fermé.
      }
    }
    rmSync(temporary, { force: true });
    throw error;
  }
}

export function writeJsonAtomic(path, value, options = {}) {
  writeFileAtomic(path, JSON.stringify(value), options);
}
