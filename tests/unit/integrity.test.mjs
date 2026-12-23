import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, writeFile, readdir, rm } from 'node:fs/promises';
import { listFiles } from '../helpers/files.mjs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildManifest, digestOf, swWithManifest, hashFile } from '../../scripts/integrity.mjs';
import { build, isLazyAccountFile } from '../../scripts/build.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));

test('the generated block in sw.js equals what the integrity script computes (run: npm run integrity)', async () => {
  assert.equal(await readFile(join(ROOT, 'sw.js'), 'utf8'), swWithManifest(ROOT), 'run: npm run integrity');
});

test('the manifest covers every js file, the css, index.html, the web manifest and the icons; not sw.js or .well-known', async () => {
  const m = buildManifest(ROOT);
  const keys = Object.keys(m);
  assert.deepEqual(keys, [...keys].sort());
  for (const f of await listFiles(join(ROOT, 'js'))) assert.ok(`js/${f}` in m, f);
  for (const f of ['css/app.css', 'index.html', 'manifest.webmanifest', 'icons/icon.svg', 'icons/icon-192.png', 'icons/icon-512.png', 'icons/maskable-512.png']) assert.ok(f in m, f);
  assert.ok(!('sw.js' in m));
  assert.ok(!keys.some((k) => k.startsWith('.well-known')));
  for (const v of Object.values(m)) assert.match(v, /^sha256-[A-Za-z0-9+/]{43}=$/);
  assert.equal(m['index.html'], hashFile(join(ROOT, 'index.html')));
});

test('SHELL_DIGEST changes when one byte of one file changes, and the cache name follows it', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'updraft-integrity-'));
  try {
    await build({ root: ROOT, out: tmp, accounts: null });
    const before = digestOf(buildManifest(tmp));
    assert.match(before, /^[0-9a-f]{12}$/);
    const built = buildManifest(tmp);
    const source = buildManifest(ROOT);
    for (const f of Object.keys(source)) {
      if (isLazyAccountFile(f)) assert.equal(f in built, false, `${f} is not shipped without a configuration (docs/ACCOUNTS-SPEC.md 6.3)`);
      else if (f === 'index.html') assert.notEqual(built[f], source[f], 'dist/index.html carries the import map (P2-13)');
      else assert.equal(built[f], source[f], `${f} is copied verbatim`);
    }
    const f = join(tmp, 'js/markdown.js');
    await writeFile(f, `${await readFile(f, 'utf8')} `);
    const after = digestOf(buildManifest(tmp));
    assert.notEqual(after, before);
    assert.ok(swWithManifest(tmp).includes(`const SHELL_DIGEST = "${after}"`));
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('sw.js never skips waiting by itself, never writes at run time, and keeps the share target', async () => {
  const sw = await readFile(join(ROOT, 'sw.js'), 'utf8');
  const install = sw.slice(sw.indexOf("addEventListener('install'"), sw.indexOf("addEventListener('message'"));
  assert.doesNotMatch(install, /skipWaiting/);
  assert.match(sw, /type === 'SKIP_WAITING'/);
  // the only cache writes: the verified install, and the share target
  const puts = [...sw.matchAll(/\.put\(/g)].length;
  assert.equal(puts, 3, 'two puts in installShell, one for the shared image');
  assert.match(sw, /updraft-shell-\$\{VERSION\}-\$\{SHELL_DIGEST\}/);
});

test('kill switch worker deletes every cache, unregisters and navigates the windows', async () => {
  const k = await readFile(join(ROOT, 'scripts/killswitch/sw.js'), 'utf8');
  assert.match(k, /skipWaiting/);
  assert.match(k, /caches\.keys\(\)[\s\S]*caches\.delete/);
  assert.match(k, /unregister\(\)/);
  assert.match(k, /client\.navigate\(client\.url\)/);
  const h = await readFile(join(ROOT, 'scripts/killswitch/_headers'), 'utf8');
  assert.match(h, /Clear-Site-Data: "cache"/);
  assert.match(h, /"cache", "storage"/);
});

test('runbooks exist and cover the kill switch, Clear-Site-Data and every scenario', async () => {
  const inc = await readFile(join(ROOT, 'docs/INCIDENT.md'), 'utf8');
  const rel = await readFile(join(ROOT, 'docs/RELEASE.md'), 'utf8');
  assert.match(inc, /Clear-Site-Data/);
  assert.match(inc, /kill switch/i);
  for (const h of ['## Bad release', '## Suspected key exposure', '## Compromised release or host', '## Domain takeover']) assert.ok(inc.includes(h), h);
  for (const w of ['npm run integrity', 'tag', 'curl -sI', 'security.txt']) assert.ok(rel.includes(w), w);
  assert.match(rel, /kill switch/);
});
