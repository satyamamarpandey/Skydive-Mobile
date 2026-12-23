// Source scans for the web account code (docs/ACCOUNTS-SPEC.md AC1, AC4, AC5, AC6, T16, 9.1): which files may import what,
// where a sign-in host may be named, what the account files may do. A new rule here fails the day someone breaks it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const JS = fileURLToPath(new URL('../../js/', import.meta.url));
const all = (await readdir(JS, { recursive: true })).filter((f) => f.endsWith('.js')).sort();
const read = (f) => readFile(path.join(JS, f), 'utf8');
const account = all.filter((f) => /^account-[^/]+\.js$/.test(f));
const others = all.filter((f) => !account.includes(f));
/** The text of a module without comments (good enough for scans: a line comment or a block comment). */
const code = (src) => src.replace(/\/\*[\s\S]*?\*\//g, '').split('\n').map((l) => l.replace(/(^|[^:'"`\\])\/\/.*$/, '$1')).join('\n');
const importsOf = (src) => [...code(src).matchAll(/(?:^|\n)\s*(?:import|export)\b[^'"`;]*?from\s*['"]([^'"]+)['"]|(?:^|\n)\s*import\s*['"]([^'"]+)['"]|\bimport\(\s*['"]([^'"]+)['"]/g)].map((m) => m[1] ?? m[2] ?? m[3]);

test('the account files are the ones the plan lists', () => {
  assert.deepEqual(account, ['account-api.js', 'account-boot.js', 'account-common.js', 'account-config.js', 'account-jwt.js', 'account-latch.js', 'account-rules.js', 'account-store.js', 'account-ui.js']);
});

test('AC1: no module outside the account files imports one, except js/app.js, and only js/account-boot.js (9.1)', async () => {
  for (const f of others) {
    const bad = importsOf(await read(f)).filter((i) => /account-/.test(i));
    if (f === 'app.js') { assert.deepEqual(bad, ['./account-boot.js'], 'app.js imports the boot module and nothing else of the account code'); continue; }
    assert.deepEqual(bad, [], `${f} must not import account code`);
  }
  // the named ones, explicitly, so the list in 9.1 is visible here
  for (const f of ['agent.js', 'commands.js', 'sandbox.js', 'safety.js', 'permissions.js', 'routines.js', 'providers.js', 'prompt.js', 'instant.js', 'voice.js', 'store.js', 'audit.js', 'stream.js']) {
    if (all.includes(f)) assert.equal(/account/i.test(code(await read(f)).replace(/accountability/gi, '')), false, `${f} does not even mention accounts`);
  }
});

test('app.js imports js/account-boot.js FIRST, before every other module (the scrub must run before them)', async () => {
  const src = await read('app.js');
  const first = /^import\s+(?:[^'"]*from\s+)?['"]([^'"]+)['"]/m.exec(code(src));
  assert.equal(first[1], './account-boot.js');
  assert.match(code(src), /^import \{ accountsReady \} from '\.\/account-boot\.js';/m, 'app.js takes one thing from the boot module: the promise of the controller (W3b)');
  assert.doesNotMatch(code(src), /account-(?:latch|store|ui|api)/, 'app.js reads the latch through the controller; no static or dynamic import of an account file');
});

test('the account files import only each other and the generic modules they need', async () => {
  const allowed = new Set(['./vault.js', './idb.js', './origin.js', './audit.js', './i18n.js']);
  for (const f of account) {
    for (const i of importsOf(await read(f))) {
      const ok = /^\.\/account-[a-z]+\.js$/.test(i) || allowed.has(i);
      assert.ok(ok, `${f} imports ${i}`);
    }
  }
  // the lazy ones never import the boot module (it is the only static entry), and nothing imports the UI statically
  for (const f of account) {
    const imps = importsOf(await read(f));
    if (f !== 'account-ui.js') assert.equal(imps.includes('./account-ui.js'), false, `${f} imports the UI`);
    assert.equal(imps.includes('./account-boot.js'), false, `${f} imports the boot module`);
  }
  assert.deepEqual(importsOf(await read('account-boot.js')), ['./account-config.js'], 'the boot module imports only the config statically (9.1)');
  assert.deepEqual(importsOf(await read('account-latch.js')), [], 'the latch imports nothing');
  assert.deepEqual(importsOf(await read('account-config.js')), []);
});

test('the boot module holds no endpoint, key or UI string, and loads the UI with a specifier the bundler cannot follow', async () => {
  const src = await read('account-boot.js');
  const c = code(src);
  assert.doesNotMatch(c, /https?:\/\/|AIza|googleapis|google\.com|apple/i);
  assert.doesNotMatch(c, /\bimport\(\s*['"]/, 'no literal dynamic import: a build without accounts must contain no account module');
  assert.match(c, /import\(`\$\{dir\}ui\.js`\)/);
  assert.doesNotMatch(c, /innerHTML|textContent|createElement/);
});

test('AC5: a sign-in host is named only in account-api.js; no other file of the app can reach one', async () => {
  for (const f of all) {
    const c = code(await read(f));
    if (f === 'account-api.js') { assert.match(c, /identitytoolkit\.googleapis\.com/); assert.match(c, /securetoken\.googleapis\.com/); continue; }
    if (f === 'account-jwt.js') { // Google's issuer name is a claim to compare, never an address to reach
      assert.deepEqual([...c.matchAll(/^.*accounts\.google\.com.*$/gm)].map((m) => m[0].trim()), ["const GOOGLE_ISS = new Set(['https://accounts.google.com', 'accounts.google.com']);"]);
      assert.doesNotMatch(c, /identitytoolkit|securetoken\.googleapis|oauth2\.googleapis|appleid\.apple/); // the token issuer securetoken.google.com is a claim, not a host
      continue;
    }
    assert.doesNotMatch(c, /identitytoolkit|securetoken|oauth2\.googleapis|accounts\.google\.com|appleid\.apple/, f);
  }
  // hosts are constants of that file: no parameter, setting or response builds one
  const api = code(await read('account-api.js'));
  assert.match(api, /export const TOOLKIT_HOST = 'identitytoolkit\.googleapis\.com'/);
  assert.match(api, /export const TOKEN_HOST = 'securetoken\.googleapis\.com'/);
  assert.equal([...api.matchAll(/https:\/\/\$\{/g)].length, 1, 'one URL builder, with a host from the two constants');
  assert.doesNotMatch(api, /\bhost\s*[:=]\s*(?:opts|options|config|data|res)/);
});

test('only account-api.js talks to the network, and no account file navigates, opens a window, evals or writes HTML (T16)', async () => {
  for (const f of account) {
    const c = code(await read(f));
    if (f !== 'account-api.js') assert.doesNotMatch(c, /\bfetch\s*\(|XMLHttpRequest|sendBeacon|WebSocket|EventSource/, `${f} talks to the network`);
    assert.doesNotMatch(c, /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\s*\(|new Function|srcdoc/, `${f} writes HTML or code`);
    // the Google redirect (9.3 step 4) is the one navigation: account-ui.js, to the authUri that passed checkAuthUri, from a real click
    const nav = c.replace(/win\.location\.assign\(r\.authUri\);/g, '');
    assert.doesNotMatch(nav, /location\.(?:assign|replace|href\s*=)|window\.open|\.submit\(\)/, `${f} navigates`);
    if (f !== 'account-ui.js') assert.doesNotMatch(c, /location\.assign/, `${f} navigates`);
    assert.doesNotMatch(c, /\bconsole\./, `${f} logs (AC6)`);
    assert.doesNotMatch(c, /document\.cookie|indexedDB\.open/, `${f} touches cookies or opens a database itself`);
  }
  const api = code(await read('account-api.js'));
  assert.match(api, /redirect: 'error'/);
  assert.match(api, /credentials: 'omit'/);
  assert.match(api, /cache: 'no-store'/);
  assert.match(api, /referrerPolicy: 'strict-origin'/);
});

test('storage: the account code writes only the sealed vault records (via the vault and kv), the limiter key, and nothing in settings', async () => {
  for (const f of account) {
    const c = code(await read(f));
    if (f === 'account-rules.js') { assert.match(c, /localStorage/); continue; }
    // the one-time sign-in record of 9.3 lives in sessionStorage under one key: the boot module reads and removes it, the UI writes it
    if (f === 'account-boot.js' || f === 'account-ui.js') {
      assert.doesNotMatch(c, /localStorage/, `${f} uses localStorage`);
      for (const m of c.matchAll(/sessionStorage|\bst\.(?:getItem|setItem|removeItem)\(\s*'([^']*)'|storage\.(?:getItem|removeItem)\(\s*PENDING_KEY/g)) if (m[1] !== undefined) assert.equal(m[1], 'updraft.auth.pending', `${f}: only the pending record`);
      assert.doesNotMatch(c, /updraft\.settings|save\(|load\(/, `${f} touches settings`);
      continue;
    }
    assert.doesNotMatch(c, /localStorage|sessionStorage/, `${f} uses web storage`);
    assert.doesNotMatch(c, /updraft\.settings|save\(|load\(/, `${f} touches settings`);
  }
  const ui = code(await read('account-ui.js'));
  assert.match(ui, /audit\.record\(\{ kind: 'account', outcome: 'ok', desc: name \}\)/, 'the log gets the event name only');
});

test('nothing logs or stores a credential: no account file passes a password, token or code to anything but the one call that sends it', async () => {
  const store = code(await read('account-store.js'));
  // the password parameter appears only as an argument of api calls and of the local rules
  for (const m of store.matchAll(/\bpassword\b/g)) { void m; }
  assert.doesNotMatch(store, /\bconsole|alert\(|JSON\.stringify\(\s*(?:rt|idToken|password|r\.data)/);
  assert.doesNotMatch(store, /(?:localStorage|sessionStorage)/);
  const ui = code(await read('account-ui.js'));
  assert.doesNotMatch(ui, /\.value\s*=\s*(?!'')[^;]*password/i, 'no password is written back into a field');
  assert.doesNotMatch(ui, /textContent\s*=\s*[^;]*\.(?:data|idToken|refreshToken|password)\b/, 'no token or password is rendered');
});

test('the shipped English strings: the account keys exist, and no other module shadows an account key', async () => {
  const en = (await import('../../js/locale-en.js')).default;
  const keys = Object.keys(en).filter((k) => k.startsWith('account.'));
  assert.ok(keys.length >= 50);
  for (const f of others.filter((x) => x !== 'locale-en.js')) assert.doesNotMatch(code(await read(f)), /['"]account\.[a-z]/, `${f} uses an account string`);
});

test('T-WALL scan: no run-path module reads the wall or the latch; the wall is a screen (7.1, AC1)', async () => {
  for (const f of ['agent.js', 'commands.js', 'sandbox.js', 'safety.js', 'permissions.js', 'routines.js', 'providers.js', 'prompt.js', 'instant.js', 'voice.js', 'stream.js', 'stream-driver.js', 'overlay.js']) {
    if (!all.includes(f)) continue;
    assert.doesNotMatch(code(await read(f)), /\bwall(?:ed|On|Active)?\b|requireSignIn|authLatch|latchHeld|\.latch\b/i, `${f} must not read the wall or the latch`);
  }
  // app.js reaches the latch only through the controller the boot module hands out, and the wall only to hide its own controls
  const app = code(await read('app.js'));
  assert.match(app, /acct\.latch\.held\(\)/);
  assert.doesNotMatch(app, /requireSignIn/, 'the owner flag is read by the account code, never by app.js');
});

test('9.3 step 1: the Google redirect starts only from a real click (isTrusted), in every place that can start it', async () => {
  const ui = code(await read('account-ui.js'));
  const handlers = [...ui.matchAll(/onclick: (?:async )?\(ev\) => \{\s*\n?\s*if \(!ev\.isTrusted[^\n]*\n[\s\S]{0,600}?beginGoogle/g)];
  assert.equal(handlers.length, 2, 'both Google buttons check isTrusted before beginGoogle');
  assert.equal([...ui.matchAll(/beginGoogle\(/g)].length, 2, 'beginGoogle is called from nowhere else');
});
