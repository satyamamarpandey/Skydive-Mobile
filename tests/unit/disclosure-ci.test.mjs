import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createServer } from '../../scripts/serve.mjs';

const path = (p) => fileURLToPath(new URL(`../../${p}`, import.meta.url));
const read = (p) => readFile(path(p), 'utf8');

test('security.txt: Contact and a future Expires; served as text/plain', async () => {
  const txt = await read('.well-known/security.txt');
  assert.match(txt, /^Contact: https:\/\/github\.com\/satyamamarpandey\/Skydive-Mobile\/security\/advisories\/new$/m);
  const exp = /^Expires: (.+)$/m.exec(txt)?.[1];
  assert.ok(exp, 'Expires');
  const t = Date.parse(exp);
  assert.ok(!Number.isNaN(t), 'Expires parses');
  assert.ok(t > Date.now(), 'security.txt has expired: renew it (a defect)');
  assert.doesNotMatch(txt, /^Canonical:/m, 'no Canonical until the owner fixes the domain');
  const server = createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/.well-known/security.txt`);
    assert.equal(res.status, 200);
    assert.match(res.headers.get('content-type'), /^text\/plain/);
  } finally {
    server.close();
  }
});

test('security.txt is not precached by the service worker; SECURITY.md exists', async () => {
  assert.doesNotMatch(await read('sw.js'), /security\.txt/);
  assert.match(await read('SECURITY.md'), /security\/advisories\/new/);
});

test('CI: every `uses:` is pinned to a 40-hex SHA; top-level permissions are read-only (CodeQL adds security-events)', async () => {
  const dir = path('.github/workflows');
  const files = (await readdir(dir)).filter((f) => f.endsWith('.yml'));
  assert.ok(files.includes('ci.yml') && files.includes('codeql.yml'));
  for (const f of files) {
    const y = await readFile(`${dir}/${f}`, 'utf8');
    const uses = [...y.matchAll(/^\s*-?\s*uses:\s*(\S+)/gm)].map((m) => m[1]);
    assert.ok(uses.length > 0, f);
    for (const u of uses) assert.match(u, /@[0-9a-f]{40}$/, `${f}: ${u}`);
    assert.match(y, /^permissions:\n  contents: read$/m, `${f} top-level permissions`);
    const writes = [...y.matchAll(/^\s+([a-z-]+): write$/gm)].map((m) => m[1]);
    for (const w of writes) assert.ok(f === 'codeql.yml' && w === 'security-events', `${f} grants ${w}: write`);
  }
  const ci = await read('.github/workflows/ci.yml');
  assert.match(ci, /persist-credentials: false/);
  assert.match(ci, /npm ci --ignore-scripts/);
  assert.match(ci, /node scripts\/build\.mjs/);
  assert.match(await read('.github/dependabot.yml'), /github-actions[\s\S]*npm/);
});

test('package.json has no runtime dependencies; the lockfile pins playwright 1.63.0', async () => {
  const pkg = JSON.parse(await read('package.json'));
  assert.equal('dependencies' in pkg, false);
  assert.equal(pkg.devDependencies.playwright, '1.63.0');
  const lock = JSON.parse(await read('package-lock.json'));
  assert.equal(lock.packages['node_modules/playwright'].version, '1.63.0');
});

test('no module under js/ or sw.js imports a package', async () => {
  for (const f of [...(await readdir(path('js'))).map((n) => `js/${n}`), 'sw.js']) {
    const src = await read(f);
    for (const m of src.matchAll(/(?:from|import)\s*\(?\s*['"]([^'"]+)['"]/g)) assert.match(m[1], /^\.{1,2}\//, `${f} imports ${m[1]}`);
  }
});
