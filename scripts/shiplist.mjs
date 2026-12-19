// The files that are the app. Everything else in the repository is never served or published.
import { readdirSync } from 'node:fs';
import { join } from 'node:path';

const TOP_FILES = ['index.html', 'manifest.webmanifest', 'sw.js'];
const DIRS = ['css', 'js', 'icons', 'locales'];
const EXTRA = ['.well-known/security.txt'];

function walk(root, rel) {
  let entries;
  try { entries = readdirSync(join(root, rel), { withFileTypes: true }); } catch { return []; }
  const out = [];
  for (const e of entries) {
    if (e.name.startsWith('.')) continue;
    const p = `${rel}/${e.name}`;
    if (e.isDirectory()) out.push(...walk(root, p));
    else if (e.isFile()) out.push(p);
  }
  return out;
}

/** Sorted, forward-slash paths relative to root. */
export function shipFiles(root) {
  const out = [];
  for (const f of TOP_FILES) out.push(f);
  for (const d of DIRS) out.push(...walk(root, d));
  for (const f of EXTRA) {
    const dir = f.split('/')[0];
    let names = [];
    try { names = readdirSync(join(root, dir)); } catch { /* absent */ }
    if (names.includes(f.split('/')[1])) out.push(f);
  }
  return out.sort();
}
