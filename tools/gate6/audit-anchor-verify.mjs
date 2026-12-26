// Vérificateur hors ligne des ancres du journal d'audit (L21 / CC-ADR-031).
// Entrées : export JSONL des ancres (GET /control/v1/operator/audit/anchors/export),
// clés publiques publiées (GET /control/v1/keys/history), export CSV du journal
// (GET /control/v1/operator/audit/export). Aucun accès réseau, aucun secret.
// CLI : node tools/gate6/audit-anchor-verify.mjs <anchors.jsonl> <keys.json> <audit.csv>
import { createHash, createPublicKey, verify } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

export const GENESIS = '0'.repeat(64);

export function sha256Hex(text) {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

export function canonicalAnchor(anchor) {
  return [
    anchor.prevAnchorHash ?? '',
    anchor.anchorId,
    anchor.createdAt,
    String(anchor.headSequence),
    anchor.headHash ?? '',
    String(anchor.eventCount),
    anchor.keyId ?? '',
  ].join('\n');
}

export function parseAnchorLines(jsonl) {
  return jsonl
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line.length > 0)
    .map((line) => JSON.parse(line));
}

/** Vérifie la chaîne d'ancres (prevAnchorHash, anchorHash, signature Ed25519 par keyId). */
export function verifyAnchors(anchors, keys) {
  if (!Array.isArray(anchors) || anchors.length === 0) {
    return { ok: false, reason: 'aucune ancre' };
  }
  const keysById = new Map((keys ?? []).map((key) => [key.keyId, key]));
  let prevHash = GENESIS;
  let lastHead = -1;
  for (const anchor of anchors) {
    if (anchor.prevAnchorHash !== prevHash) {
      return { ok: false, reason: `prevAnchorHash rompu à l'ancre ${anchor.anchorId}` };
    }
    const recomputed = sha256Hex(canonicalAnchor(anchor));
    if (recomputed !== anchor.anchorHash) {
      return { ok: false, reason: `anchorHash recalculé différent à l'ancre ${anchor.anchorId}` };
    }
    const key = keysById.get(anchor.keyId);
    if (!key || typeof key.publicKey !== 'string') {
      return { ok: false, reason: `clé publique absente pour ${anchor.keyId}` };
    }
    let valid = false;
    try {
      const publicKey = createPublicKey({
        key: Buffer.from(key.publicKey, 'base64'),
        format: 'der',
        type: 'spki',
      });
      valid = verify(
        null,
        Buffer.from(canonicalAnchor(anchor), 'utf8'),
        publicKey,
        Buffer.from(anchor.signature, 'base64url'),
      );
    } catch {
      valid = false;
    }
    if (!valid) {
      return { ok: false, reason: `signature invalide à l'ancre ${anchor.anchorId}` };
    }
    if (anchor.headSequence < lastHead) {
      return { ok: false, reason: `tête décroissante à l'ancre ${anchor.anchorId}` };
    }
    prevHash = anchor.anchorHash;
    lastHead = anchor.headSequence;
  }
  return { ok: true, count: anchors.length, headSequence: lastHead };
}

export function parseCsv(text) {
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
      // ignoré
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

export function csvObjects(text) {
  const rows = parseCsv(text);
  if (rows.length === 0) {
    return [];
  }
  const header = rows[0];
  return rows.slice(1).map((r) => Object.fromEntries(header.map((h, i) => [h, r[i] ?? ''])));
}

function canonicalMetadata(obj) {
  const keys = Object.keys(obj).sort();
  if (keys.length === 0) {
    return '{}';
  }
  return '{' + keys.map((k) => JSON.stringify(k) + ':' + JSON.stringify(obj[k])).join(',') + '}';
}

export function auditRowHash(row) {
  const meta = canonicalMetadata(JSON.parse(row.metadata || '{}'));
  const input = [
    row.prevHash,
    row.id,
    row.occurredAt,
    row.actorType,
    row.actorId,
    row.action,
    row.targetType,
    row.targetId,
    meta,
    row.correlationId,
  ].join('\n');
  return sha256Hex(input);
}

/** Vérifie le préfixe chaîné exporté : séquences contiguës depuis 1, prevHash, empreinte. */
export function verifyAuditPrefix(auditRows) {
  let prev = GENESIS;
  let expected = 1;
  for (const row of auditRows) {
    if (Number(row.sequence) !== expected) {
      return { ok: false, reason: `séquence ${row.sequence} attendue ${expected}` };
    }
    if (row.prevHash !== prev) {
      return { ok: false, reason: `prevHash rompu à la séquence ${row.sequence}` };
    }
    if (auditRowHash(row) !== row.hash) {
      return { ok: false, reason: `empreinte recalculée différente à la séquence ${row.sequence}` };
    }
    prev = row.hash;
    expected++;
  }
  return { ok: true, count: auditRows.length, headHash: auditRows.length === 0 ? GENESIS : auditRows[auditRows.length - 1].hash };
}

/**
 * Vérifie que chaque ancre est couverte par le journal exporté :
 * la ligne headSequence existe avec l'empreinte headHash et eventCount correspond au nombre
 * d'événements jusqu'à cette séquence.
 */
export function verifyCoverage(anchors, auditRows) {
  const prefix = verifyAuditPrefix(auditRows);
  if (!prefix.ok) {
    return prefix;
  }
  const bySequence = new Map(auditRows.map((row) => [Number(row.sequence), row]));
  for (const anchor of anchors) {
    if (anchor.headSequence === 0) {
      if (anchor.headHash !== GENESIS || anchor.eventCount !== 0) {
        return { ok: false, reason: `ancre vide incohérente ${anchor.anchorId}` };
      }
      continue;
    }
    const row = bySequence.get(Number(anchor.headSequence));
    if (!row) {
      return { ok: false, reason: `journal exporté incomplet : tête ${anchor.headSequence} absente` };
    }
    if (row.hash !== anchor.headHash) {
      return { ok: false, reason: `headHash différent du journal à l'ancre ${anchor.anchorId}` };
    }
    if (Number(anchor.eventCount) !== Number(anchor.headSequence)) {
      return { ok: false, reason: `eventCount incohérent à l'ancre ${anchor.anchorId}` };
    }
  }
  return { ok: true, anchors: anchors.length, auditRows: auditRows.length };
}

export function verifyBundle({ anchors, keys, auditRows }) {
  const chain = verifyAnchors(anchors, keys);
  if (!chain.ok) {
    return chain;
  }
  const coverage = verifyCoverage(anchors, auditRows);
  if (!coverage.ok) {
    return coverage;
  }
  return { ok: true, anchors: chain.count, headSequence: chain.headSequence, auditRows: auditRows.length };
}

function main() {
  const [, , anchorsPath, keysPath, auditPath] = process.argv;
  if (!anchorsPath || !keysPath || !auditPath) {
    console.error('usage : node tools/gate6/audit-anchor-verify.mjs <anchors.jsonl> <keys.json> <audit.csv>');
    process.exit(2);
  }
  try {
    const anchors = parseAnchorLines(readFileSync(anchorsPath, 'utf8'));
    const keys = JSON.parse(readFileSync(keysPath, 'utf8'));
    const auditRows = csvObjects(readFileSync(auditPath, 'utf8'));
    const result = verifyBundle({ anchors, keys, auditRows });
    if (!result.ok) {
      console.log(`ANCHORS_BROKEN reason=${result.reason}`);
      process.exit(1);
    }
    console.log(`ANCHORS_OK count=${result.anchors} headSequence=${result.headSequence} auditRows=${result.auditRows}`);
  } catch (error) {
    console.log(`ANCHORS_BROKEN reason=${error?.message ?? error}`);
    process.exit(1);
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  main();
}
