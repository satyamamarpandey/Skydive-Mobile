import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readdir, readFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from '../../scripts/build.mjs';
import { shipFiles } from '../../scripts/shiplist.mjs';
import { renderHeadersFile } from '../../scripts/headers.mjs';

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

test('copy mode produces exactly shipFiles() plus _headers, verbatim', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    const files = await build({ root: ROOT, out });
    assert.deepEqual(files, shipFiles(ROOT));
    assert.deepEqual(await listAll(out), [...files, '_headers'].sort());
    assert.equal(await readFile(join(out, '_headers'), 'utf8'), renderHeadersFile());
    for (const f of ['index.html', 'sw.js', 'js/app.js']) assert.equal(await readFile(join(out, f), 'utf8'), await readFile(join(ROOT, f), 'utf8'));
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
    assert.deepEqual(await listAll(out), [...shipFiles(ROOT), '_headers'].sort());
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('shipFiles never lists dot-files other than the security.txt, and is sorted', () => {
  const files = shipFiles(ROOT);
  assert.deepEqual(files, [...files].sort());
  assert.deepEqual(files.filter((f) => f.split('/').some((s) => s.startsWith('.'))), ['.well-known/security.txt']);
});
