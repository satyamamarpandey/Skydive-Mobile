// Lists files below a directory, recursively, as forward-slash paths relative to it.
import { readdir } from 'node:fs/promises';
import { join } from 'node:path';

export async function listFiles(dir, rel = '') {
  const out = [];
  for (const e of await readdir(join(dir, rel), { withFileTypes: true })) {
    const p = rel ? `${rel}/${e.name}` : e.name;
    if (e.isDirectory()) out.push(...(await listFiles(dir, p)));
    else out.push(p);
  }
  return out.sort();
}

import { readFileSync } from 'node:fs';
import { dirname, normalize } from 'node:path';

/** The modules app.js loads statically (import ... from './x.js'), as paths relative to js/, sorted. Dynamic import() is not followed. */
export function staticGraph(jsDir, entry = 'app.js') {
  const seen = new Set();
  const walk = (rel) => {
    if (seen.has(rel)) return;
    seen.add(rel);
    const src = readFileSync(join(jsDir, rel), 'utf8');
    for (const m of src.matchAll(/^\s*(?:import|export)\s[^;]*?from\s+['"](\.[^'"]+)['"]/gm)) walk(normalize(join(dirname(rel), m[1])).replace(/\\/g, '/'));
    for (const m of src.matchAll(/^\s*import\s+['"](\.[^'"]+)['"]/gm)) walk(normalize(join(dirname(rel), m[1])).replace(/\\/g, '/'));
  };
  walk(entry);
  seen.delete(entry);
  return [...seen].sort();
}
