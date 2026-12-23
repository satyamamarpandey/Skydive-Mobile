import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readdir, readFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build, isLazyAccountFile, ACCOUNT_ALWAYS, accountConfigSource, loadWebAccounts } from '../../scripts/build.mjs';
import { shipFiles } from '../../scripts/shiplist.mjs';
import { createHash } from 'node:crypto';
import { renderHeadersFile, cspFor, ACCOUNT_CONNECT_HOSTS } from '../../scripts/headers.mjs';
import { swWithManifest } from '../../scripts/integrity.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));
// A build without accounts ships the source list minus the account modules that load lazily (docs/ACCOUNTS-SPEC.md 6.3).
const shippedWithoutAccounts = () => shipFiles(ROOT).filter((f) => !isLazyAccountFile(f));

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
    const r = await build({ root: ROOT, out, accounts: null });
    assert.deepEqual(r.files, shippedWithoutAccounts());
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
    await build({ root: ROOT, out, accounts: null });
    await build({ root: ROOT, out, accounts: null });
    assert.deepEqual(await listAll(out), [...shippedWithoutAccounts(), '_headers', 'release.json'].sort());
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
    const r = await build({ root: ROOT, out, accounts: null });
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
    await build({ root: ROOT, out: a, commit: 'abc123', accounts: null });
    await build({ root: ROOT, out: b, commit: 'abc123', accounts: null });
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

// ---------- accounts (docs/ACCOUNTS-SPEC.md 6.3, T-ABSENT web) ----------

const WEB = { configured: true, projectId: 'updraft-test-1', requireSignIn: false, secondFactor: 'off', apiKey: `AIza${'x'.repeat(35)}`, redirectUri: 'http://127.0.0.1:8080/', google: false };
const BASE_CSP = cspFor({ meta: false });

test('T-ABSENT (web): without a configuration dist has exactly the two account files, a null config, and the CSP and _headers of before', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  try {
    const r = await build({ root: ROOT, out, accounts: null });
    const files = await listAll(out);
    assert.deepEqual(files.filter((f) => /^js\/account-/.test(f)), [...ACCOUNT_ALWAYS], 'only js/account-boot.js and js/account-config.js');
    assert.deepEqual(files.filter((f) => !/^js\/account-/.test(f)), shipFiles(ROOT).filter((f) => !/^js\/account-/.test(f)).concat(['_headers', 'release.json']).sort());
    assert.equal(await readFile(join(out, 'js/account-config.js'), 'utf8'), await readFile(join(ROOT, 'js/account-config.js'), 'utf8'));
    assert.match(await readFile(join(out, 'js/account-config.js'), 'utf8'), /export const ACCOUNT = null;/);
    const headers = await readFile(join(out, '_headers'), 'utf8');
    assert.equal(headers, renderHeadersFile({ scriptHashes: [r.scriptHash] }));
    assert.doesNotMatch(headers, /identitytoolkit|securetoken/);
    assert.doesNotMatch(await readFile(join(out, 'index.html'), 'utf8'), /identitytoolkit|securetoken/);
    // the CSP differs from the committed one only by the import-map hash
    assert.equal(headers.match(/Content-Security-Policy: (.*)/)[1].replace(/ 'sha256-[A-Za-z0-9+/=]+'/, ''), BASE_CSP);
    // and no built file names a sign-in host
    for (const f of files.filter((x) => /\.(js|html)$/.test(x))) assert.doesNotMatch(await readFile(join(out, f), 'utf8'), /identitytoolkit|securetoken|oauth2\.googleapis/, f);
    // the committed _headers did not change
    assert.equal(await readFile(join(ROOT, '_headers'), 'utf8'), renderHeadersFile());
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('accounts on: dist gets every account module, the real config in dist only, and exactly two more hosts in connect-src', async () => {
  const out = await mkdtemp(join(tmpdir(), 'updraft-build-'));
  const sourceConfig = await readFile(join(ROOT, 'js/account-config.js'), 'utf8');
  try {
    const r = await build({ root: ROOT, out, accounts: WEB });
    assert.equal(r.accounts, true);
    const files = await listAll(out);
    assert.deepEqual(files.filter((f) => /^js\/account-/.test(f)), shipFiles(ROOT).filter((f) => /^js\/account-/.test(f)));
    assert.ok(files.includes('js/account-ui.js') && files.includes('js/account-store.js'));
    const cfg = await readFile(join(out, 'js/account-config.js'), 'utf8');
    assert.equal(cfg, accountConfigSource(WEB));
    assert.equal(await readFile(join(ROOT, 'js/account-config.js'), 'utf8'), sourceConfig, 'the source file is never written');
    const headers = await readFile(join(out, '_headers'), 'utf8');
    assert.equal(headers, renderHeadersFile({ scriptHashes: [r.scriptHash], accounts: true }));
    const csp = headers.match(/Content-Security-Policy: (.*)/)[1].replace(/ 'sha256-[A-Za-z0-9+/=]+'/, '');
    assert.equal(csp, BASE_CSP.replace("http://127.0.0.1:*;", `http://127.0.0.1:* ${ACCOUNT_CONNECT_HOSTS.join(' ')};`));
    assert.ok((await readFile(join(out, 'index.html'), 'utf8')).includes(`content="${cspFor({ meta: true, scriptHashes: [r.scriptHash], accounts: true })}"`));
    assert.equal(await readFile(join(out, 'sw.js'), 'utf8'), swWithManifest(out), 'the worker manifest covers the account modules and the real config');
    const sw = await readFile(join(out, 'sw.js'), 'utf8');
    assert.ok(sw.includes('"js/account-ui.js"') && sw.includes('"js/account-config.js"'));
  } finally {
    await rm(out, { recursive: true, force: true });
  }
});

test('accountConfigSource: a frozen object of public values only, in a fixed shape; a secret-shaped input cannot add a field', async () => {
  const src = accountConfigSource({ ...WEB, requireSignIn: true, secondFactor: 'totp', google: true, clientSecret: 'GOCSPX-nope', token: 'eyJ.x.y' });
  assert.doesNotMatch(src, /GOCSPX|eyJ|clientSecret|token/i);
  const { ACCOUNT } = await import(`data:text/javascript;base64,${Buffer.from(src).toString('base64')}`);
  assert.deepEqual(JSON.parse(JSON.stringify(ACCOUNT)), { projectId: 'updraft-test-1', requireSignIn: true, secondFactor: 'totp', web: { apiKey: WEB.apiKey, redirectUri: 'http://127.0.0.1:8080/', google: true } });
  assert.equal(Object.isFrozen(ACCOUNT), true);
  assert.equal(Object.isFrozen(ACCOUNT.web), true);
  assert.equal(accountConfigSource(WEB), accountConfigSource(WEB), 'deterministic');
});

test('loadWebAccounts: absent means none; no web block means none (and no project id leaks); an invalid or secret-bearing file fails the build', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'updraft-cfg-'));
  const { writeFile } = await import('node:fs/promises');
  const write = async (name, v) => { const f = join(dir, name); await writeFile(f, typeof v === 'string' ? v : JSON.stringify(v)); return f; };
  try {
    assert.equal(await loadWebAccounts({ configPath: null, env: {} }), null, 'no file in this checkout (or none by default)');
    const base = { schema: 1, projectId: 'updraft-test-1' };
    const apiKey = `AIza${'x'.repeat(35)}`;
    assert.equal(await loadWebAccounts({ configPath: await write('android.json', { ...base, android: { apiKey } }) }), null);
    const web = await loadWebAccounts({ configPath: await write('web.json', { ...base, web: { apiKey, redirectUri: 'https://app.updraft-fake.net/', google: false } }) });
    assert.deepEqual({ projectId: web.projectId, apiKey: web.apiKey, redirectUri: web.redirectUri }, { projectId: 'updraft-test-1', apiKey, redirectUri: 'https://app.updraft-fake.net/' });
    await assert.rejects(loadWebAccounts({ configPath: await write('bad.json', { ...base, web: { apiKey: 'nope', redirectUri: 'https://app.updraft-fake.net/' } }) }), /accounts config is invalid/);
    await assert.rejects(loadWebAccounts({ configPath: await write('secret.json', { ...base, web: { apiKey, redirectUri: 'https://app.updraft-fake.net/', clientSecret: 'GOCSPX-abcdefghijklmnopqrstuvwxyz' } }) }), (e) => /invalid/.test(e.message) && !/GOCSPX-abc/.test(e.message));
    await assert.rejects(loadWebAccounts({ configPath: join(dir, 'missing.json') }), /invalid/);
    // a host with no git-ignored file gives the same JSON in the environment: same validator, same rules, nothing left on disk
    const json = JSON.stringify({ ...base, web: { apiKey, redirectUri: 'https://app.updraft-fake.net/', google: true } });
    const viaEnv = await loadWebAccounts({ env: { UPDRAFT_ACCOUNTS_CONFIG_JSON: json } });
    assert.deepEqual({ projectId: viaEnv.projectId, google: viaEnv.google }, { projectId: 'updraft-test-1', google: true });
    await assert.rejects(loadWebAccounts({ env: { UPDRAFT_ACCOUNTS_CONFIG_JSON: JSON.stringify({ ...base, web: { apiKey, redirectUri: 'https://app.updraft-fake.net/', token: 'ya29.abcdefghijklmnop' } }) } }), (e) => /invalid/.test(e.message) && !/ya29/.test(e.message));
    await assert.rejects(loadWebAccounts({ env: { UPDRAFT_ACCOUNTS_CONFIG_JSON: '{not json' } }), /invalid/);
    assert.equal(await loadWebAccounts({ env: { UPDRAFT_ACCOUNTS_CONFIG_JSON: JSON.stringify({ ...base, ios: { apiKey, guide: { googleClientId: '123456-abcdef.apps.googleusercontent.com', apple: true } } }) } }), null, 'no web block: none');
    const explicit = await write('explicit.json', { ...base, web: { apiKey, redirectUri: 'https://explicit.updraft-fake.net/' } });
    assert.equal((await loadWebAccounts({ configPath: explicit, env: { UPDRAFT_ACCOUNTS_CONFIG_JSON: json } })).redirectUri, 'https://explicit.updraft-fake.net/', 'an explicit path wins');
    assert.equal((await readdir(tmpdir())).filter((n) => n.startsWith('updraft-acct-cfg-')).length, 0, 'the temporary file is gone');
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('isLazyAccountFile: every js/account-*.js except boot and config', () => {
  for (const f of ['js/account-ui.js', 'js/account-store.js', 'js/account-api.js', 'js/account-latch.js', 'js/account-common.js']) assert.equal(isLazyAccountFile(f), true, f);
  for (const f of ['js/account-boot.js', 'js/account-config.js', 'js/app.js', 'js/vault.js', 'css/account-x.css', 'js/sub/account-x.js']) assert.equal(isLazyAccountFile(f), false, f);
});
