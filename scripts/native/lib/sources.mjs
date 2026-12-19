// The JS sources the native exports depend on, and their hashes (docs/NATIVE-APPS-SPEC.md 1.1).
// shared/golden/manifest.json lists them; tests/unit/native-fresh.test.mjs fails when one changed without a re-export.

import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { MODULES, EXTRA_SOURCES } from '../golden/config.mjs';

const IMPORT = /(?:from\s+|import\s*\(\s*)['"](\.{1,2}\/[^'"]+)['"]/g;

export async function sourceList(root) {
  const seen = new Set();
  const queue = [...Object.values(MODULES).map((m) => m.file), ...EXTRA_SOURCES];
  for (const dir of ['js/instant-grammar', 'locales']) {
    for (const f of await readdir(path.join(root, dir))) if (f.endsWith('.js') || f.endsWith('.json')) queue.push(`${dir}/${f}`);
  }
  while (queue.length) {
    const rel = queue.pop();
    if (seen.has(rel)) continue;
    seen.add(rel);
    if (!rel.endsWith('.js') && !rel.endsWith('.mjs')) continue;
    const src = await readFile(path.join(root, rel), 'utf8');
    for (const m of src.matchAll(IMPORT)) {
      const next = path.posix.normalize(path.posix.join(path.posix.dirname(rel), m[1]));
      if (next.startsWith('js/') || next.startsWith('tests/fixtures/')) queue.push(next);
    }
  }
  return [...seen].sort();
}

export async function hashFile(root, rel) {
  return createHash('sha256').update(await readFile(path.join(root, rel))).digest('hex');
}

export async function hashSources(root, list) {
  const out = {};
  for (const rel of list) out[rel] = await hashFile(root, rel);
  return out;
}
