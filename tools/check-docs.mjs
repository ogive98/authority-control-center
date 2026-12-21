import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';

const root = resolve(process.argv[2] ?? '.');
const required = [
  'README.md',
  'docs/PHASE-0-VALIDATION.md',
  'docs/PHASE-1-VALIDATION.md',
  'docs/PHASE-2-VALIDATION.md',
  'docs/GATE-6-VALIDATION.md',
  'docs/blueprint/ARCHITECTURE-CC.md',
  'docs/blueprint/DATA-MODEL-CC.md',
  'docs/blueprint/THREAT-MODEL.md',
  'docs/blueprint/FEATURE-SPEC-PILOTE.md',
  'docs/contracts/CONTRACTS-CONTROL-V1.md',
  'docs/contracts/control-v1.openapi.yaml',
  'docs/ux/DESIGN-SYSTEM-CC.md',
  'docs/ux/PARCOURS-ET-ECRANS.md',
  'docs/ux/I18N-RTL.md',
  'docs/adr/README.md'
];

const errors = [];

for (const file of required) {
  try {
    if (!statSync(join(root, file)).isFile()) errors.push(`missing file: ${file}`);
  } catch {
    errors.push(`missing file: ${file}`);
  }
}

function walk(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'node_modules' || entry.name === 'target' || entry.name === 'dist' || entry.name === '.git' || entry.name === '.angular') continue;
    const full = join(dir, entry.name);
    if (entry.isDirectory()) walk(full, out);
    else if (entry.name.endsWith('.md')) out.push(full);
  }
  return out;
}

const linkPattern = /\[[^\]]*\]\(([^)\s]+)\)/g;
for (const file of walk(root)) {
  const text = readFileSync(file, 'utf8');
  for (const match of text.matchAll(linkPattern)) {
    const target = match[1];
    if (/^(https?:|mailto:|#)/.test(target)) continue;
    const clean = decodeURIComponent(target.split('#')[0]);
    if (!clean) continue;
    const dest = resolve(dirname(file), clean);
    try {
      statSync(dest);
    } catch {
      errors.push(`broken link in ${relative(root, file)}: ${target}`);
    }
  }
}

if (errors.length) {
  console.error(errors.join('\n'));
  process.exit(1);
}
console.log('docs check OK');
