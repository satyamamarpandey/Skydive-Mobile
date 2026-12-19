import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readdir, readFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from '../../scripts/build.mjs';
import { shipFiles } from '../../scripts/shiplist.mjs';
import { createHash } from 'node:crypto';
import { renderHeadersFile, cspFor } from '../../scripts/headers.mjs';
import { swWithManifest } from '../../scripts/integrity.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));

async function listAll(dir, rel = '') {
  const out = [];
  for (const e of await readdir(join(dir, rel), { withFileTypes: true })) {
    const p = rel ? `${rel}/${e.name}` : e.name;
    if (e.isDirectory()) out.push(...(await listAll(dir, p)));
    else out.push(p);
  }
  return out.sort();
}

test('copy mode produces exactly shipFiles() plus _headers and release.json; the scripts are verbatim', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    const r = await build({ root: ROOT, out });
    assert.deepEqual(r.files, shipFiles(ROOT));
    assert.deepEqual(await listAll(out), [...r.files, '_headers', 'release.json'].sort());
    assert.equal(await readFile(join(out, '_headers'), 'utf8'), renderHeadersFile({ scriptHashes: [r.scriptHash] }));
    for (const f of ['js/app.js', 'js/i18n.js']) assert.equal(await readFile(join(out, f), 'utf8'), await readFile(join(ROOT, f), 'utf8'));
    const top = await readdir(out);
    for (const bad of ['tests', 'docs', 'reports', 'scripts', 'package.json', 'node_modules', '.github', 'netlify.toml']) assert.ok(!top.includes(bad), bad);
    assert.ok((await stat(join(out, '.well-known/security.txt'))).isFile());
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('building twice empties the output first', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    await build({ root: ROOT, out });
    await build({ root: ROOT, out });
    assert.deepEqual(await listAll(out), [...shipFiles(ROOT), '_headers', 'release.json'].sort());
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('shipFiles never lists dot-files other than the security.txt, and is sorted', () => {
  const files = shipFiles(ROOT);
  assert.deepEqual(files, [...files].sort());
  assert.deepEqual(files.filter((f) => f.split('/').some((s) => s.startsWith('.'))), ['.well-known/security.txt']);
});

const sha = (buf) => `sha256-${createHash('sha256').update(buf).digest('base64')}`;

test('P2-13: dist has an import map with the right hash for every script, and the CSP carries the hash of that inline script', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    const r = await build({ root: ROOT, out });
    const html = await readFile(join(out, 'index.html'), 'utf8');
    const m = /<script type="importmap">([^<]*)<\/script>/.exec(html);
    assert.ok(m, 'import map present');
    const map = JSON.parse(m[1]);
    const jsFiles = (await listAll(join(out, 'js'))).filter((f) => f.endsWith('.js'));
    assert.deepEqual(Object.keys(map.integrity).sort(), jsFiles.map((f) => `./js/${f}`).sort());
    for (const f of jsFiles) assert.equal(map.integrity[`./js/${f}`], sha(await readFile(join(out, 'js', f))), f);
    // The import map is the first script in <head>, after the CSP meta, and before every module script.
    assert.ok(html.indexOf('<script type="importmap">') < html.indexOf('<script type="module"'));
    assert.ok(html.indexOf('<script type="importmap">') < html.indexOf('rel="modulepreload"'));
    const hash = sha(Buffer.from(m[1]));
    assert.equal(r.scriptHash, hash);
    assert.ok(html.includes(`script-src 'self' '${hash}'`), 'meta CSP');
    assert.ok((await readFile(join(out, '_headers'), 'utf8')).includes(`script-src 'self' '${hash}'`), '_headers CSP');
    assert.ok(html.includes(`content="${cspFor({ meta: true, scriptHashes: [hash] })}"`));
    // The service worker manifest was regenerated for the changed index.html.
    assert.equal(await readFile(join(out, 'sw.js'), 'utf8'), swWithManifest(out));
    // The source index.html has no import map: editing a file never breaks a dev page.
    assert.doesNotMatch(await readFile(join(ROOT, 'index.html'), 'utf8'), /importmap/);
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('P2-13: release.json lists every file with its hash, has no timestamp, and two builds are byte-identical', async () => {
  const a = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  const b = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    await build({ root: ROOT, out: a, commit: 'abc123' });
    await build({ root: ROOT, out: b, commit: 'abc123' });
    const rel = JSON.parse(await readFile(join(a, 'release.json'), 'utf8'));
    assert.deepEqual(Object.keys(rel).sort(), ['bundle', 'commit', 'digest', 'files', 'version']);
    assert.equal(rel.bundle, false);
    assert.equal(rel.commit, 'abc123');
    assert.match(rel.version, /^\d+\.\d+\.\d+$/);
    assert.deepEqual(Object.keys(rel.files), [...Object.keys(rel.files)].sort());
    for (const [f, h] of Object.entries(rel.files)) assert.equal(h, sha(await readFile(join(a, f))), f);
    assert.ok('index.html' in rel.files && '_headers' in rel.files && 'sw.js' in rel.files);
    assert.equal(rel.digest, createHash('sha256').update(JSON.stringify(rel.files)).digest('hex'));
    const files = await listAll(a);
    assert.deepEqual(files, await listAll(b));
    for (const f of files) assert.deepEqual(await readFile(join(a, f)), await readFile(join(b, f)), `${f} differs between builds`);
  } finally {
    await rm(a, { recursive: true, force: true });
    await rm(b, { recursive: true, force: true });
  }
});
