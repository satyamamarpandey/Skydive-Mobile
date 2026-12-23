// T-CONFIG (docs/ACCOUNTS-SPEC.md 13.2, 6.2): every rule of the accounts config validator, each secret shape, the 4.8 rule,
// the command line, and "absent by default". Each rule has a case that fails without it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import {
  validateAccountsConfig, loadAccountsConfig, emitFor, parseStrictJson, checkRedirectUri,
  APPLE_4_8_ERROR, REQUIRE_SIGNIN_IOS_WARNING, PLATFORMS, DEFAULT_CONFIG_PATH,
} from '../../scripts/accounts-config.mjs';

const ROOT = fileURLToPath(new URL('../../', import.meta.url));
const CLI = path.join(ROOT, 'scripts/accounts-config.mjs');

const KEY = (c) => `AIza${c.repeat(35)}`;
const CID = (n, s) => `${n}-${s}.apps.googleusercontent.com`;
const good = () => ({
  schema: 1,
  projectId: 'updraft-demo-1',
  requireSignIn: false,
  secondFactor: 'off',
  web: { apiKey: KEY('a'), redirectUri: 'https://app.updraft-demo.net/', google: true },
  android: { apiKey: KEY('b'), googleServerClientId: CID('123456789012', 'webwebweb') },
  ios: {
    apiKey: KEY('c'),
    guide: { googleClientId: CID('123456789012', 'guideguide'), apple: true },
    controller: { googleClientId: CID('123456789012', 'ctrlctrl'), apple: true },
  },
});
const run = (mut) => { const c = good(); mut(c); return validateAccountsConfig(c); };
const failsWith = (r, re, msg) => { assert.equal(r.ok, false, msg); assert.ok(r.errors.some((e) => re.test(e)), `${msg}: ${r.errors.join(' | ')}`); assert.equal(r.config, null); };

test('a complete good config validates and is normalised', () => {
  const r = validateAccountsConfig(good());
  assert.deepEqual(r.errors, []);
  assert.equal(r.ok, true);
  assert.equal(r.config.web.google, true);
  assert.equal(r.config.android.google, true);
  assert.equal(r.config.ios.guide.google, true);
  assert.deepEqual(r.warnings, []);
});

test('defaults: requireSignIn false, secondFactor off, google off, no client id means email only', () => {
  const r = validateAccountsConfig({ schema: 1, projectId: 'updraft-demo-1', web: { apiKey: KEY('a'), redirectUri: 'https://app.updraft-demo.net/' }, android: { apiKey: KEY('b') } });
  assert.equal(r.ok, true, r.errors.join('|'));
  assert.equal(r.config.requireSignIn, false);
  assert.equal(r.config.secondFactor, 'off');
  assert.equal(r.config.web.google, false);
  assert.equal(r.config.android.googleServerClientId, '');
  assert.equal(r.config.android.google, false);
  assert.equal(r.config.ios, null);
});

test('unknown keys are an error at every level', () => {
  failsWith(run((c) => { c.extra = 1; }), /"extra": unknown key/, 'top');
  failsWith(run((c) => { c.web.extra = 1; }), /"web\.extra": unknown key/, 'web');
  failsWith(run((c) => { c.android.extra = 1; }), /"android\.extra": unknown key/, 'android');
  failsWith(run((c) => { c.ios.extra = 1; }), /"ios\.extra": unknown key/, 'ios');
  failsWith(run((c) => { c.ios.guide.extra = 1; }), /"ios\.guide\.extra": unknown key/, 'ios guide');
  failsWith(run((c) => { c.ios.controller.extra = 1; }), /"ios\.controller\.extra": unknown key/, 'ios controller');
  // a prototype key arrives as an own property from JSON.parse and is refused like any other
  failsWith(validateAccountsConfig(JSON.parse(`{"__proto__":{"x":1},"schema":1,"projectId":"updraft-demo-1"}`)), /unknown key/, '__proto__');
});

test('schema must be the number 1', () => {
  for (const v of [undefined, 0, 2, '1', true, null, 1.5]) failsWith(run((c) => { if (v === undefined) delete c.schema; else c.schema = v; }), /"schema"/, String(v));
});

test('projectId format', () => {
  for (const v of ['Updraft-Demo', 'abc', '1abcdef', 'abcdef-', 'a'.repeat(31), 'has_underscore', 'has space', '', 5]) failsWith(run((c) => { c.projectId = v; }), /"projectId"/, String(v));
  for (const v of ['abcde1', 'a'.repeat(30), 'updraft-x-1']) assert.equal(run((c) => { c.projectId = v; }).ok, true, v);
  failsWith(run((c) => { delete c.projectId; }), /"projectId": missing/, 'missing');
});

test('the placeholders of the example file never validate', () => {
  failsWith(run((c) => { c.projectId = 'example-project-id'; }), /placeholder/, 'project id');
  failsWith(run((c) => { c.web.redirectUri = 'https://app.example.org/'; }), /placeholder host/, 'redirect host');
  failsWith(run((c) => { c.web.apiKey = 'AIza...'; }), /"web\.apiKey"/, 'api key');
});

test('API key format, per platform', () => {
  for (const bad of ['AIza', `AIza${'a'.repeat(34)}`, `AIza${'a'.repeat(36)}`, `AIzb${'a'.repeat(35)}`, `AIza${'a'.repeat(34)}!`, `aiza${'a'.repeat(35)}`, 7, '']) {
    for (const p of ['web', 'android', 'ios']) failsWith(run((c) => { c[p].apiKey = bad; }), new RegExp(`"${p}\\.apiKey"`), `${p} ${String(bad).slice(0, 8)}`);
  }
  assert.equal(run((c) => { c.web.apiKey = `AIza${'A_-9z'.repeat(7)}`; }).ok, true);
  for (const p of ['web', 'android', 'ios']) failsWith(run((c) => { delete c[p].apiKey; }), new RegExp(`"${p}\\.apiKey": missing`), `${p} missing`);
});

test('client id format', () => {
  const bad = ['123-abcdef.apps.googleusercontent.com', `${'1'.repeat(21)}-abcdef.apps.googleusercontent.com`, '123456-abc.apps.googleusercontent.com', '123456-ABCDEF.apps.googleusercontent.com',
    '123456-abcdef.apps.googleusercontent.org', '123456-abcdef.apps.googleusercontent.com.evil.example', 'x123456-abcdef.apps.googleusercontent.com', '123456-abcdef_x.apps.googleusercontent.com', 'GOCSPX-abc'];
  for (const v of bad) {
    failsWith(run((c) => { c.android.googleServerClientId = v; }), /"android\.googleServerClientId"/, `android ${v}`);
    failsWith(run((c) => { c.ios.guide.googleClientId = v; }), /"ios\.guide\.googleClientId"/, `guide ${v}`);
    failsWith(run((c) => { c.ios.controller.googleClientId = v; }), /"ios\.controller\.googleClientId"/, `controller ${v}`);
  }
  assert.equal(run((c) => { c.android.googleServerClientId = CID('123456', 'abcdef'); }).ok, true);
  assert.equal(run((c) => { c.android.googleServerClientId = CID('1'.repeat(20), 'a'.repeat(40)); }).ok, true);
});

test('web.redirectUri: https or a development localhost with a port, no query, fragment, credentials, ends with "/"', () => {
  const okList = ['https://app.updraft-demo.net/', 'https://app.updraft-demo.net/updraft/', 'http://localhost:8080/', 'http://127.0.0.1:3000/', 'https://app.updraft-demo.net:8443/'];
  for (const v of okList) assert.equal(checkRedirectUri(v), null, v);
  const bad = {
    'https://app.updraft-demo.net': 'must end', 'https://app.updraft-demo.net/x': 'must end',
    'https://app.updraft-demo.net/?a=1': 'query', 'https://app.updraft-demo.net/?': 'query', 'https://app.updraft-demo.net/#x': 'fragment', 'https://app.updraft-demo.net/#': 'fragment',
    'https://user:pw@app.updraft-demo.net/': 'credentials', 'https://user@app.updraft-demo.net/': 'credentials',
    'http://app.updraft-demo.net/': 'https', 'http://localhost/': 'port', 'http://localhost.evil.net:8080/': 'https', 'http://10.0.0.1:8080/': 'https',
    'ftp://app.updraft-demo.net/': 'https', 'javascript:alert(1)//': 'https', 'app.updraft-demo.net/': 'not a URL', '': 'not a URL',
    'https://App.Updraft-Demo.net/': 'canonical', 'https://app.updraft-demo.net:443/': 'canonical', ' https://app.updraft-demo.net/': 'canonical', 'https://app.updraft-demo.net/\n': 'must end',
    'https://example.com/': 'placeholder', 'https://a.example.net/': 'placeholder',
  };
  for (const [v, why] of Object.entries(bad)) { const r = checkRedirectUri(v); assert.ok(r && r.includes(why), `${JSON.stringify(v)} -> ${r}`); }
  failsWith(run((c) => { c.web.redirectUri = 'https://app.updraft-demo.net'; }), /"web\.redirectUri"/, 'through the validator');
  failsWith(run((c) => { delete c.web.redirectUri; }), /"web\.redirectUri": missing/, 'missing');
  failsWith(run((c) => { c.web.redirectUri = 5; }), /"web\.redirectUri": must be a string/, 'number');
});

test('types: booleans and the second factor', () => {
  for (const v of ['true', 1, null, 'yes']) {
    failsWith(run((c) => { c.requireSignIn = v; }), /"requireSignIn"/, `requireSignIn ${v}`);
    failsWith(run((c) => { c.web.google = v; }), /"web\.google"/, `web.google ${v}`);
    failsWith(run((c) => { c.ios.guide.apple = v; }), /"ios\.guide\.apple"/, `apple ${v}`);
  }
  for (const v of ['on', 'TOTP', 'sms', true, 1]) failsWith(run((c) => { c.secondFactor = v; }), /"secondFactor"/, String(v));
  const t = run((c) => { c.secondFactor = 'totp'; });
  assert.equal(t.ok, true);
  assert.equal(t.config.secondFactor, 'totp');
  assert.ok(t.warnings.some((w) => /totp/.test(w)), 'totp warns that no client supports it');
  for (const blk of ['web', 'android', 'ios']) failsWith(run((c) => { c[blk] = 'x'; }), new RegExp(`"${blk}": must be an object`), blk);
  failsWith(run((c) => { c.ios.guide = []; }), /"ios\.guide": must be an object/, 'guide array');
  failsWith(validateAccountsConfig([]), /one JSON object/, 'array');
  failsWith(validateAccountsConfig('x'), /one JSON object/, 'string');
  failsWith(validateAccountsConfig(null), /one JSON object/, 'null');
});

test('iOS needs a guide or a controller block', () => {
  failsWith(run((c) => { c.ios = { apiKey: KEY('c') }; }), /needs a "guide" block, a "controller" block/, 'none');
  assert.equal(run((c) => { delete c.ios.controller; }).ok, true);
  assert.equal(run((c) => { delete c.ios.guide; }).ok, true);
});

test('guideline 4.8: a Google client id on iOS requires apple:true in the same block, and the sentence is exact', () => {
  assert.equal(APPLE_4_8_ERROR, 'Google sign-in on iOS requires Sign in with Apple (App Review 4.8)');
  for (const app of ['guide', 'controller']) {
    const a = run((c) => { c.ios[app].apple = false; });
    failsWith(a, new RegExp(`"ios\\.${app}": Google sign-in on iOS requires Sign in with Apple \\(App Review 4\\.8\\)`), `${app} apple false`);
    failsWith(run((c) => { delete c.ios[app].apple; }), /App Review 4\.8/, `${app} apple absent`);
    // the rule is per block: apple in the other block does not satisfy it
    assert.equal(run((c) => { c.ios[app].apple = false; }).errors.length, 1);
  }
  // email + password only on iOS needs neither a client id nor Apple
  assert.equal(run((c) => { c.ios.guide = { apple: false }; c.ios.controller = {}; }).ok, true);
  // Apple without Google is allowed
  assert.equal(run((c) => { delete c.ios.guide.googleClientId; }).ok, true);
});

test('each app and the web client have their own client id', () => {
  const same = CID('123456789012', 'sameidsame');
  failsWith(run((c) => { c.ios.guide.googleClientId = same; c.ios.controller.googleClientId = same; }), /must be different clients/, 'guide = controller');
  failsWith(run((c) => { c.android.googleServerClientId = same; c.ios.guide.googleClientId = same; }), /must be different clients/, 'web = ios');
});

test('requireSignIn with an ios block warns and quotes 5.1.1(v); without an ios block it does not', () => {
  const r = run((c) => { c.requireSignIn = true; });
  assert.equal(r.ok, true);
  assert.deepEqual(r.warnings, [REQUIRE_SIGNIN_IOS_WARNING]);
  assert.match(REQUIRE_SIGNIN_IOS_WARNING, /5\.1\.1\(v\)/);
  assert.match(REQUIRE_SIGNIN_IOS_WARNING, /let people use it without a login/);
  assert.deepEqual(run((c) => { c.requireSignIn = true; delete c.ios; }).warnings, []);
  assert.deepEqual(run((c) => { c.requireSignIn = false; }).warnings, []);
});

test('a config with no platform block is valid and warns', () => {
  const r = validateAccountsConfig({ schema: 1, projectId: 'updraft-demo-1' });
  assert.equal(r.ok, true);
  assert.ok(r.warnings.some((w) => /no platform block/.test(w)));
});

// ---------- secrets (AC11) ----------

const SECRET_NAMES = ['clientSecret', 'client_secret', 'secret', 'privateKey', 'private_key', 'private', 'password', 'passwd', 'token', 'refreshToken', 'refresh_token', 'idToken', 'accessToken', 'credentials', 'SECRET', 'apiSecret', 'serviceAccountPrivate'];
const SECRET_VALUES = {
  'a client secret': 'GOCSPX-abcdefghijklmnopqrstuvwxyz1234',
  'a PEM block': '-----BEGIN PRIVATE KEY-----\nMIIEvQ\n-----END PRIVATE KEY-----',
  'a PEM block inside text': 'key: -----BEGIN EC PRIVATE KEY----- x',
  'a JWT': 'eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlc2lnbg',
  'a JWT without a signature': 'eyJhbGciOiJub25lIn0.eyJzdWIiOiJ4eHh4eHh4eCJ9.',
  'a Google access token': 'ya29.a0AfH6SMBxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx',
  'a Google refresh token': '1//0gAbCdEfGhIjKlMnOpQrStUvWxYz0123456789',
};

test('a key named like a secret is refused, at any depth, and the error names the key and never the value', () => {
  const value = 'VALUE-THAT-MUST-NOT-APPEAR-1234';
  for (const name of SECRET_NAMES) {
    for (const place of ['top', 'web', 'ios.guide']) {
      const c = good();
      const host = place === 'top' ? c : place === 'web' ? c.web : c.ios.guide;
      host[name] = value;
      const r = validateAccountsConfig(c);
      failsWith(r, /named like a secret/, `${place}.${name}`);
      const text = r.errors.join('\n');
      assert.ok(text.includes(name), `${place}.${name} is named`);
      assert.equal(text.includes(value), false, `${place}.${name}: the value is never printed`);
    }
  }
});

test('a value shaped like a secret is refused wherever it sits, and never printed', () => {
  for (const [what, v] of Object.entries(SECRET_VALUES)) {
    for (const where of ['projectId', 'web.apiKey', 'web.redirectUri', 'android.googleServerClientId', 'ios.guide.googleClientId']) {
      const c = good();
      const parts = where.split('.');
      let o = c;
      for (const p of parts.slice(0, -1)) o = o[p];
      o[parts.at(-1)] = v;
      const r = validateAccountsConfig(c);
      failsWith(r, /shape of a secret/, `${what} in ${where}`);
      assert.ok(r.errors.some((e) => e.includes(`"${where}"`)), `${what}: ${where} is named`);
      for (const e of r.errors) assert.equal(e.includes(v.slice(0, 12)), false, `${what} in ${where}: not echoed in "${e}"`);
    }
  }
  // inside an array and under an unknown key too
  failsWith(validateAccountsConfig({ ...good(), notes: ['GOCSPX-abcdefghijklmnopqrstuvwxyz1234'] }), /shape of a secret/, 'array');
});

test('a secret pasted as a key name is not echoed either', () => {
  const c = good();
  c['GOCSPX-abcdefghijklmnopqrstuvwxyz1234'] = 1;
  const r = validateAccountsConfig(c);
  assert.equal(r.ok, false);
  assert.equal(r.errors.join('\n').includes('GOCSPX'), false);
  const c2 = good();
  c2['x'.repeat(200)] = 1;
  assert.equal(validateAccountsConfig(c2).errors.join('\n').includes('xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx'), false);
});

test('values that merely look near a secret are accepted: a real client id, a real redirect, a dotted host', () => {
  const r = validateAccountsConfig(good());
  assert.equal(r.ok, true);
  assert.equal(validateAccountsConfig({ ...good(), projectId: 'updraft-demo-1' }).ok, true);
});

// ---------- strict JSON reader ----------

test('parseStrictJson: duplicate keys, trailing text and syntax errors fail without quoting the text', () => {
  assert.deepEqual(JSON.parse(JSON.stringify(parseStrictJson('{"a":[1,2,{"b":null}],"c":"x\\u0041"}'))), { a: [1, 2, { b: null }], c: 'xA' });
  const secret = 'GOCSPX-abcdefghijklmnopqrstuvwxyz1234';
  for (const text of ['{"a":1,"a":2}', '{"a":1} x', `{"a":"${secret}"`, `{"a":${secret}}`, '{"a":1,}', "{'a':1}", '{"a":"\u0001"}', '', '[1,]', `{"k":"${secret}","k":"y"}`, '{"a":01}', '{"a":1e}', '{"a":"\\x"}']) {
    assert.throws(() => parseStrictJson(text), (e) => !e.message.includes('GOCSPX') && /character \d+|expected|unterminated|bad string|duplicate/.test(e.message), JSON.stringify(text.slice(0, 20)));
  }
  assert.throws(() => parseStrictJson('['.repeat(40) + ']'.repeat(40)), /too deep/);
  assert.equal(Object.getPrototypeOf(parseStrictJson('{"a":1}')), null);
  assert.equal(Object.hasOwn(parseStrictJson('{"__proto__":1}'), '__proto__'), true);
});

// ---------- the file: absent by default ----------

test('with no file the answer is "not configured" and it is not an error; the default path is config/accounts.json', async () => {
  assert.equal(DEFAULT_CONFIG_PATH, path.join(ROOT, 'config', 'accounts.json'));
  const r = await loadAccountsConfig({ env: {} });
  if (r.file === DEFAULT_CONFIG_PATH) {
    // a developer machine may have a real config: only assert the absent case when there is none
    try { await readFile(DEFAULT_CONFIG_PATH); } catch { assert.deepEqual({ ok: r.ok, configured: r.configured, config: r.config }, { ok: true, configured: false, config: null }); }
  }
  const dir = await mkdtemp(path.join(tmpdir(), 'acc-cfg-'));
  try {
    const missing = path.join(dir, 'nope.json');
    const e = await loadAccountsConfig({ env: { UPDRAFT_ACCOUNTS_CONFIG: missing } });
    assert.equal(e.ok, false, 'an explicit path that is missing is an error, never a silent "absent"');
    assert.match(e.errors[0], /does not exist/);
    const e2 = await loadAccountsConfig({ configPath: missing });
    assert.equal(e2.ok, false);
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test('the committed files: the example fails on purpose, .gitignore ignores the real file, the README exists', async () => {
  const ex = JSON.parse(await readFile(path.join(ROOT, 'config/accounts.example.json'), 'utf8'));
  const r = validateAccountsConfig(ex);
  assert.equal(r.ok, false, 'the example must not validate');
  for (const re of [/"projectId"/, /"web\.apiKey"/, /"web\.redirectUri"/, /"android\.apiKey"/, /"android\.googleServerClientId"/, /"ios\.apiKey"/, /"ios\.guide\.googleClientId"/, /"ios\.controller\.googleClientId"/]) {
    assert.ok(r.errors.some((e) => re.test(e)), `the example fails on ${re}`);
  }
  // but it is well-formed: every key is known and no secret shape is in it
  assert.equal(r.errors.some((e) => /unknown key|secret|schema/.test(e)), false, r.errors.join('|'));
  const gi = await readFile(path.join(ROOT, '.gitignore'), 'utf8');
  assert.ok(gi.split('\n').includes('config/accounts.json'));
  assert.equal(gi.split('\n').includes('config/accounts.example.json'), false);
  const git = spawnSync('git', ['check-ignore', '-q', 'config/accounts.json'], { cwd: ROOT });
  assert.equal(git.status, 0, 'git ignores config/accounts.json');
  assert.notEqual(spawnSync('git', ['check-ignore', '-q', 'config/accounts.example.json'], { cwd: ROOT }).status, 0, 'the example is tracked');
  assert.ok((await readFile(path.join(ROOT, 'config/README.md'), 'utf8')).includes('accounts.json'));
});

// ---------- emit ----------

test('emitFor: a platform with no block gets { configured:false } and no id or key at all (AC4)', () => {
  const c = validateAccountsConfig({ schema: 1, projectId: 'updraft-demo-1', web: { apiKey: KEY('a'), redirectUri: 'https://app.updraft-demo.net/' } }).config;
  assert.deepEqual(emitFor(c, 'android'), { configured: false });
  assert.deepEqual(emitFor(c, 'ios'), { configured: false });
  assert.deepEqual(emitFor(c, 'ios-guide'), { configured: false });
  assert.deepEqual(emitFor(null, 'web'), { configured: false });
  assert.deepEqual(emitFor(c, 'web'), { configured: true, schema: 1, platform: 'web', projectId: 'updraft-demo-1', requireSignIn: false, secondFactor: 'off', apiKey: KEY('a'), redirectUri: 'https://app.updraft-demo.net/', google: false });
  assert.throws(() => emitFor(c, 'desktop'), /unknown platform/);
  assert.deepEqual(PLATFORMS, ['web', 'android', 'ios', 'ios-guide', 'ios-controller']);
});

test('emitFor: android and the two iOS apps carry only their own fields', () => {
  const c = validateAccountsConfig(good()).config;
  const a = emitFor(c, 'android');
  assert.deepEqual(Object.keys(a).sort(), ['apiKey', 'configured', 'google', 'googleServerClientId', 'platform', 'projectId', 'requireSignIn', 'schema', 'secondFactor']);
  const g = emitFor(c, 'ios-guide');
  assert.equal(g.googleClientId, CID('123456789012', 'guideguide'));
  assert.equal(g.apple, true);
  assert.equal(emitFor(c, 'ios-controller').googleClientId, CID('123456789012', 'ctrlctrl'));
  const only = validateAccountsConfig({ ...good(), ios: { apiKey: KEY('c'), guide: { apple: true } } }).config;
  assert.deepEqual(emitFor(only, 'ios-controller'), { configured: false });
  assert.deepEqual(emitFor(only, 'ios').controller, { configured: false });
  // the web block never leaks into another platform's projection
  assert.equal(JSON.stringify(emitFor(c, 'android')).includes('redirectUri'), false);
  assert.equal(JSON.stringify(emitFor(c, 'ios-guide')).includes(KEY('a')), false);
});

// ---------- command line ----------

async function cli(args, { env = {}, file } = {}) {
  const dir = await mkdtemp(path.join(tmpdir(), 'acc-cli-'));
  try {
    const extra = [];
    if (file !== undefined) { const p = path.join(dir, 'accounts.json'); await writeFile(p, typeof file === 'string' ? file : JSON.stringify(file)); extra.push(`--config=${p}`); }
    const r = spawnSync(process.execPath, [CLI, ...extra, ...args], { cwd: dir, env: { PATH: process.env.PATH, ...env }, encoding: 'utf8' });
    return r;
  } finally { await rm(dir, { recursive: true, force: true }); }
}

test('cli: --check exits 0 on a good file, 1 on a bad one and prints errors and warnings to stderr only', async () => {
  const ok = await cli(['--check'], { file: good() });
  assert.equal(ok.status, 0);
  assert.equal(ok.stdout, '');
  const bad = await cli(['--check'], { file: { ...good(), schema: 2 } });
  assert.equal(bad.status, 1);
  assert.match(bad.stderr, /error: "schema"/);
  assert.equal(bad.stdout, '');
  const warn = await cli(['--check'], { file: { ...good(), requireSignIn: true } });
  assert.equal(warn.status, 0);
  assert.match(warn.stderr, /5\.1\.1\(v\)/);
  const notJson = await cli(['--check'], { file: '{"apiKey": "GOCSPX-abcdefghijklmnopqrstuvwxyz1234" oops' });
  assert.equal(notJson.status, 1);
  assert.equal(notJson.stderr.includes('GOCSPX'), false, 'a syntax error never quotes the file');
  const dup = await cli(['--check'], { file: '{"schema":1,"schema":1}' });
  assert.equal(dup.status, 1);
  assert.match(dup.stderr, /duplicate key/);
  const big = await cli(['--check'], { file: ` ${' '.repeat(70000)}{}` });
  assert.equal(big.status, 1);
  assert.match(big.stderr, /larger than/);
});

test('cli: absent file means exit 0 and {"configured":false}; an explicit missing path means exit 1', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'acc-cli-'));
  try {
    const r = spawnSync(process.execPath, [CLI], { cwd: dir, env: { PATH: process.env.PATH, UPDRAFT_ACCOUNTS_CONFIG: '' }, encoding: 'utf8' });
    // a developer machine may hold a real config/accounts.json; the property is "no file, no accounts"
    try { await readFile(DEFAULT_CONFIG_PATH); } catch { assert.equal(r.status, 0); assert.deepEqual(JSON.parse(r.stdout), { configured: false }); }
    const m = spawnSync(process.execPath, [CLI, '--check'], { cwd: dir, env: { PATH: process.env.PATH, UPDRAFT_ACCOUNTS_CONFIG: path.join(dir, 'missing.json') }, encoding: 'utf8' });
    assert.equal(m.status, 1);
    assert.match(m.stderr, /does not exist/);
    assert.equal(m.stderr.includes(dir), false, 'the path is not echoed');
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test('cli: UPDRAFT_ACCOUNTS_CONFIG selects the file; the normalised JSON goes to stdout; --emit prints one projection', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'acc-cli-'));
  try {
    const p = path.join(dir, 'a.json');
    await writeFile(p, JSON.stringify(good()));
    const env = { PATH: process.env.PATH, UPDRAFT_ACCOUNTS_CONFIG: p };
    const full = spawnSync(process.execPath, [CLI], { cwd: dir, env, encoding: 'utf8' });
    assert.equal(full.status, 0);
    const j = JSON.parse(full.stdout);
    assert.equal(j.configured, true);
    assert.equal(j.projectId, 'updraft-demo-1');
    const web = spawnSync(process.execPath, [CLI, '--emit=web'], { cwd: dir, env, encoding: 'utf8' });
    assert.equal(JSON.parse(web.stdout).platform, 'web');
    assert.equal(spawnSync(process.execPath, [CLI, '--emit=desktop'], { cwd: dir, env, encoding: 'utf8' }).status, 2);
    assert.equal(spawnSync(process.execPath, [CLI, '--bogus'], { cwd: dir, env, encoding: 'utf8' }).status, 2);
    assert.equal(spawnSync(process.execPath, [CLI, '--out=x.json'], { cwd: dir, env, encoding: 'utf8' }).status, 2);
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test('cli: nothing is written unless --emit and --out are both given', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'acc-cli-'));
  try {
    const p = path.join(dir, 'a.json');
    await writeFile(p, JSON.stringify(good()));
    const env = { PATH: process.env.PATH, UPDRAFT_ACCOUNTS_CONFIG: p };
    for (const args of [[], ['--check'], ['--emit=android']]) spawnSync(process.execPath, [CLI, ...args], { cwd: dir, env, encoding: 'utf8' });
    const { readdir } = await import('node:fs/promises');
    assert.deepEqual((await readdir(dir)).sort(), ['a.json']);
    const out = path.join(dir, 'android.json');
    const r = spawnSync(process.execPath, [CLI, '--emit=android', `--out=${out}`], { cwd: dir, env, encoding: 'utf8' });
    assert.equal(r.status, 0);
    assert.equal(r.stdout, '');
    assert.equal(JSON.parse(await readFile(out, 'utf8')).platform, 'android');
  } finally { await rm(dir, { recursive: true, force: true }); }
});

// ---------- the common-passwords list (3.10) ----------

test('common-passwords.json: exactly 200 distinct lower-case entries of 12 or more characters, sorted, no markup', async () => {
  const j = JSON.parse(await readFile(path.join(ROOT, 'shared/data/common-passwords.json'), 'utf8'));
  assert.deepEqual(Object.keys(j).sort(), ['_note', 'passwords']);
  assert.equal(j.passwords.length, 200);
  assert.equal(new Set(j.passwords).size, 200, 'no duplicates');
  assert.deepEqual(j.passwords, [...j.passwords].sort(), 'sorted, so a review diff is readable');
  for (const p of j.passwords) {
    assert.equal(typeof p, 'string');
    assert.ok([...p].length >= 12, `${p}: shorter than the floor of 12 would never match`);
    assert.equal(p, p.toLowerCase(), `${p}: clients compare case-folded`);
    assert.doesNotMatch(p, /[\u0000-\u001f\s<>"\\]/, p);
  }
  for (const known of ['123456789012', 'qwertyuiop123', 'password12345', 'iloveyou12345', 'welcome12345', '1q2w3e4r5t6y']) assert.ok(j.passwords.includes(known), known);
});
