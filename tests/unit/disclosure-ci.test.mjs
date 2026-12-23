import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { listFiles } from '../helpers/files.mjs';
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
  assert.ok(['ci.yml', 'codeql.yml', 'scan.yml', 'scorecard.yml', 'release.yml'].every((f) => files.includes(f)));
  for (const f of files) {
    const y = await readFile(`${dir}/${f}`, 'utf8');
    const uses = [...y.matchAll(/^\s*-?\s*uses:\s*(\S+)/gm)].map((m) => m[1]);
    assert.ok(uses.length > 0, f);
    assert.doesNotMatch(y, /pull_request_target/, f);
    for (const u of uses) assert.match(u, /@[0-9a-f]{40}$/, `${f}: ${u}`);
    assert.match(y, /^permissions:\n  contents: read$/m, `${f} top-level permissions`);
    const writes = [...y.matchAll(/^\s+([a-z-]+): write$/gm)].map((m) => m[1]);
    const allowed = { 'codeql.yml': ['security-events'], 'scorecard.yml': ['security-events'], 'release.yml': ['contents'] };
    for (const w of writes) assert.ok((allowed[f] || []).includes(w), `${f} grants ${w}: write`);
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
  for (const f of [...(await listFiles(path('js'))).map((n) => `js/${n}`), 'sw.js']) {
    const src = await read(f);
    for (const m of src.matchAll(/^\s*(?:import|export)\b[^'"\n;]*?\bfrom\s*['"]([^'"]+)['"]|^\s*import\s*['"]([^'"]+)['"]|\bimport\s*\(\s*['"]([^'"]+)['"]/gm)) {
      const spec = m[1] ?? m[2] ?? m[3];
      assert.match(spec, /^\.{1,2}\//, `${f} imports ${spec}`);
    }
  }
});

test('P2-16: scan.yml runs ZAP on dist for PRs and weekly, observatory only with DEPLOY_URL; release.yml writes only in its release job', async () => {
  const scan = await read('.github/workflows/scan.yml');
  assert.match(scan, /pull_request:/);
  assert.match(scan, /schedule:/);
  assert.match(scan, /zap-baseline\.py/);
  assert.match(scan, /UPDRAFT_ROOT=dist node scripts\/serve\.mjs/);
  assert.match(scan, /rules\.tsv/);
  assert.match(scan, /observatory:\n\s+# [^\n]*\n\s+if: \$\{\{ vars\.DEPLOY_URL != '' \}\}/);
  assert.match(scan, /node scripts\/check-headers\.mjs/);
  const rules = await read('.zap/rules.tsv');
  // every accepted alert carries a written reason (the third column) and is only ever IGNORE with a plugin id
  for (const l of rules.split('\n').filter((x) => x.trim() && !x.startsWith('#'))) {
    const c = l.split('\t');
    assert.match(c[0], /^\d+$/, l);
    assert.match(c[1], /^(IGNORE|WARN|FAIL)$/, l);
    assert.ok((c[2] ?? '').length > 60, `a rule needs a written reason: ${l}`);
  }
  assert.match(scan, /ignored\.has\(String\(a\.pluginid\)\)/, 'the threshold step honours rules.tsv');
  const sc = await read('.github/workflows/scorecard.yml');
  assert.match(sc, /schedule:/);
  assert.match(sc, /security-events: write/);
  const rel = await read('.github/workflows/release.yml');
  assert.match(rel, /tags:\n\s+- 'v\*'/);
  assert.match(rel, /npm ci --ignore-scripts/);
  assert.match(rel, /node scripts\/build\.mjs --bundle=auto/);
  assert.match(rel, /^permissions:\n  contents: read$/m);
  assert.match(rel, /release:\n[\s\S]*?permissions:\n      contents: write/);
  assert.match(await read('.github/workflows/ci.yml'), /npm run test:dist/);
});

test('P2-16: check-headers accepts the dev server, and reports a missing or changed header', async () => {
  const { createServer } = await import('../../scripts/serve.mjs');
  const { checkHeaders, checkUrl } = await import('../../scripts/check-headers.mjs');
  const server = createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try {
    assert.deepEqual(await checkUrl(`http://127.0.0.1:${server.address().port}/`), []);
  } finally {
    server.close();
  }
  const good = new Headers(Object.entries((await import('../../scripts/headers.mjs')).SECURITY_HEADERS));
  assert.deepEqual(checkHeaders(good), []);
  const bad = new Headers(good);
  bad.delete('X-Frame-Options');
  bad.set('Content-Security-Policy', good.get('Content-Security-Policy').replace("script-src 'self'", "script-src 'self' 'unsafe-inline'"));
  const problems = checkHeaders(bad);
  assert.ok(problems.some((p) => p.startsWith('X-Frame-Options: missing')), problems.join('|'));
  assert.ok(problems.some((p) => p.startsWith('Content-Security-Policy')), problems.join('|'));
  // The release build's import-map hash is allowed in script-src and nothing else.
  const withHash = new Headers(good);
  withHash.set('Content-Security-Policy', good.get('Content-Security-Policy').replace("script-src 'self'", "script-src 'self' 'sha256-AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA='"));
  assert.deepEqual(checkHeaders(withHash), []);
});

test('CI: Linux workflows run on a push to the default branch (any name) and by hand; the macOS one never on a push; SARIF and code scanning are honest', async () => {
  const dir = path('.github/workflows');
  for (const f of ['android.yml', 'ci.yml', 'codeql.yml', 'firmware.yml']) {
    const y = await readFile(`${dir}/${f}`, 'utf8');
    assert.doesNotMatch(y, /branches: \[main\]/, `${f} must not name main`);
    assert.match(y, /^  workflow_dispatch:$/m, f);
    const jobs = y.split(/\njobs:\n/)[1].split(/^  [a-z-]+:\n/m).slice(1);
    assert.ok(jobs.length > 0, f);
    for (const j of jobs) assert.match(j, /if: \$\{\{ github\.event_name != 'push' \|\| github\.ref_name == github\.event\.repository\.default_branch \}\}/, `${f}: every job is limited to the default branch on a push`);
  }
  const ios = await readFile(`${dir}/ios.yml`, 'utf8');
  assert.doesNotMatch(ios.split('\njobs:')[0], /^  push:/m, 'the macOS workflow does not run on a push');
  assert.match(ios, /^  workflow_dispatch:$/m);
  assert.match(ios, /^  pull_request:$/m);
  assert.match(await readFile(`${dir}/scan.yml`, 'utf8'), /^  workflow_dispatch:$/m);
  assert.match(await readFile(`${dir}/scorecard.yml`, 'utf8'), /-e ENABLE_SARIF=1/);
  const cq = await readFile(`${dir}/codeql.yml`, 'utf8');
  assert.match(cq, /^      actions: read$/m);
  assert.match(cq, /upload: \$\{\{ vars\.CODE_SCANNING_UPLOAD == 'true' && 'always' \|\| 'never' \}\}/);
  assert.match(cq, /Fail on any finding/);
  assert.match(await readFile(`${dir}/scorecard.yml`, 'utf8'), /if: \$\{\{ vars\.CODE_SCANNING_UPLOAD == 'true' \}\}/);
});

test('CI: every workflow passes the strict YAML check (no unquoted ": ", duplicate keys, tabs)', async () => {
  const { lintYamlStrict } = await import('../../scripts/native/lib/mini-yaml.mjs');
  const dir = path('.github/workflows');
  for (const f of (await readdir(dir)).filter((n) => n.endsWith('.yml'))) assert.deepEqual(lintYamlStrict(await readFile(`${dir}/${f}`, 'utf8')), [], f);
});
