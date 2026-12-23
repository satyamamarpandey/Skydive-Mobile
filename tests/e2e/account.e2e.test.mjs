// Phase W3a (docs/ACCOUNTS-SPEC.md 3, 13.2): the account screens against the fake identity service, in a real browser.
// T-FLOWS, T-ENUM and T-SECRETS as Playwright e2e; T-ABSENT and T-STATE for the page; the existing a11y and Trusted Types
// rules applied to the account dialog. Nothing here contacts Google: the page's requests to the two sign-in hosts are
// answered by tests/helpers/identity-fake.mjs through Playwright's router, and the dev server is started with a web projection
// of a configuration (what scripts/serve.mjs does for config/accounts.json).
import { test as baseTest, before, after } from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { mkdtemp, readdir, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, startServer, open, settingsBlob } from './helpers.mjs';
import { createServer } from '../../scripts/serve.mjs';
import { build } from '../../scripts/build.mjs';
import { FAKE_API_KEY } from '../helpers/identity-fake.mjs';
import { openWithFake as openFake, newFake as newFakeOf } from './account-helpers.mjs';
import { checkA11y } from '../helpers/a11y.mjs';

// The tests that need the dev server to add a configuration run on the source tree only; in a dist run (UPDRAFT_ROOT) the same
// ground is covered by the "dist with accounts" tests below, which build their own configured dist.
const test = baseTest;
const srcTest = process.env.UPDRAFT_ROOT ? baseTest.skip : baseTest;
const ROOT = fileURLToPath(new URL('../..', import.meta.url));
const PW = 'correct horse battery staple 1';
const PW2 = 'another long passphrase 2';
const E = 'ada@example.org';

let on; // server with accounts
let off; // server without
let browser;
const projection = { configured: true, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', apiKey: FAKE_API_KEY, redirectUri: '', google: false };
before(async () => {
  on = await startServer({ accounts: projection });
  projection.redirectUri = on.url; // the page's own address: sign-in is offered only there (9.2)
  off = await startServer();
  browser = await chromium.launch();
});
after(async () => { await browser?.close(); await on?.close(); await off?.close(); });

/** Opens the app with the fake service behind the two sign-in hosts (tests/e2e/account-helpers.mjs). */
const openWithFake = (srv, fake, opts) => openFake(browser, srv, fake, opts);
const newFake = (over = {}) => newFakeOf(over);
const openSettingsAccount = async (page) => {
  await page.click('#settings-btn');
  await page.click('#account-open');
  await page.waitForSelector('#account-dialog[open]');
};
const text = (page, sel) => page.locator(sel).textContent();

test('T-ABSENT (page): without a configuration there is no account UI, no account code is requested, and no sign-in host is contacted', async () => {
  const seen = [];
  const o = await open(browser, off.url);
  o.page.on('request', (r) => seen.push(r.url()));
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  await o.page.evaluate(() => new Promise((r) => setTimeout(r, 300)));
  assert.equal(await o.page.locator('#account-mount').count(), 1);
  assert.equal(await o.page.locator('#account-mount').evaluate((el) => el.children.length), 0, 'the mount point is empty');
  assert.equal(await o.page.locator('#account-dialog').count(), 0);
  await o.page.click('#settings-btn');
  assert.equal(await o.page.locator('#account-open').count(), 0);
  assert.equal(await o.page.locator('#settings').evaluate((el) => /\bAccount\b|Sign in/.test(el.innerText)), false);
  await o.page.click('#s-save');
  assert.deepEqual(seen.filter((u) => /googleapis|account-(?!boot|config)/.test(u)), [], 'no sign-in host, no lazy account module');
  assert.ok(seen.some((u) => /\/js\/(?:account-boot|app)\.js$/.test(u)), 'the boot module is part of the app (its own file in copy mode, inside app.js in a bundle)');
  const csp = (await (await fetch(off.url)).headers.get('content-security-policy'));
  assert.doesNotMatch(csp, /identitytoolkit|securetoken/);
  assert.deepEqual(o.errors, []);
  await o.context.close();
});

test('T-STATE (page): unsolicited sign-in parameters are scrubbed from the address bar and nothing is sent, with accounts off and on', async () => {
  for (const [srv, fake] of [[off, null], [on, newFake()]]) {
    const o = fake ? await openWithFake(srv, fake) : await open(browser, srv.url);
    const requests = [];
    o.page.on('request', (r) => requests.push(r.url()));
    for (const probe of ['?code=4%2F0abc&state=xyz&scope=email&authuser=0&prompt=consent', '?error=access_denied&state=s', '#id_token=eyJhbGciOiJSUzI1NiJ9.e30.sig&state=x', '#access_token=ya29.zzz']) {
      await o.page.goto('about:blank'); // a real redirect is a full navigation; a hash change alone would not rerun the page
      await o.page.goto(srv.url + probe);
      await o.page.waitForFunction(() => document.body.dataset.ready === '1');
      assert.equal(await o.page.evaluate(() => location.search + location.hash), '', probe);
      assert.equal(await o.page.evaluate(() => history.length) >= 1, true);
    }
    assert.deepEqual(requests.filter((u) => /googleapis/.test(u)), []);
    if (fake) { assert.equal(fake.requests.length, 0); assert.deepEqual(o.log.requests, []); }
    // a parameter the app itself uses is left alone
    await o.page.goto(`${srv.url}?surface=photo`);
    await o.page.waitForFunction(() => document.body.dataset.ready === '1');
    assert.equal(await o.page.evaluate(() => location.search), '?surface=photo');
    await o.context.close();
  }
});

test('T-STATE (service worker): a navigation with a callback query is answered by the shell and nothing with a query is cached', async () => {
  const o = await open(browser, off.url);
  await o.page.evaluate(() => navigator.serviceWorker.ready);
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1' && !!navigator.serviceWorker.controller);
  await o.page.goto(`${off.url}?code=c0de&state=s7ate&scope=email`);
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await o.page.evaluate(() => location.search), '');
  const cached = await o.page.evaluate(async () => { const out = []; for (const k of await caches.keys()) for (const r of await (await caches.open(k)).keys()) out.push(r.url); return out; });
  assert.ok(cached.length > 50, 'the shell is cached');
  assert.deepEqual(cached.filter((u) => u.includes('?')), []);
  assert.deepEqual(cached.filter((u) => /c0de|s7ate/.test(u)), []);
  await o.context.close();
});

srcTest('accounts on: Settings shows the entry; the CSP gains exactly the two hosts; nothing is requested until the person acts', async () => {
  const fake = newFake();
  const o = await openWithFake(on, fake);
  await o.page.click('#settings-btn');
  assert.equal(await text(o.page, '#account-open'), 'Sign in');
  assert.match(await text(o.page, '#account-mount h3'), /Account/);
  const csp = (await fetch(on.url)).headers.get('content-security-policy');
  assert.match(csp, /connect-src [^;]*https:\/\/identitytoolkit\.googleapis\.com https:\/\/securetoken\.googleapis\.com/);
  assert.equal(csp.replace(' https://identitytoolkit.googleapis.com https://securetoken.googleapis.com', ''), (await fetch(off.url)).headers.get('content-security-policy'));
  const meta = await o.page.getAttribute('meta[http-equiv="Content-Security-Policy"]', 'content');
  assert.match(meta, /identitytoolkit\.googleapis\.com/);
  assert.deepEqual(fake.requests, [], 'a sign-in screen opened by nobody sends nothing');
  assert.deepEqual(o.errors, []);
  await o.context.close();
});

srcTest('T-FLOWS and T-ENUM (web): sign up, pending, verify, sign out, sign in, reset, change password, delete', async () => {
  const fake = newFake();
  const o = await openWithFake(on, fake);
  const { page } = o;
  await openSettingsAccount(page);
  assert.equal(await text(page, '#account-title'), 'Sign in');

  // one sentence for every sign-in failure
  fake.createUser({ email: 'known@example.org', password: PW, emailVerified: true });
  const failures = [];
  for (const [email, pw] of [['nobody@example.org', PW], ['known@example.org', 'wrong wrong wrong']]) {
    await page.fill('#account-email', email); await page.fill('#account-password', pw); await page.click('#account-submit');
    await page.waitForFunction(() => document.querySelector('#account-error')?.textContent);
    failures.push(await text(page, '#account-error'));
    await o.advance(5 * 60 * 1000); // the courtesy limiter's wait is the client's, the fake's clock drives it
  }
  assert.deepEqual(failures, ['Email or password is incorrect.', 'Email or password is incorrect.']);

  // reset: the same sentence for a known and an unknown address
  await page.click('#account-forgot');
  const sentences = [];
  for (const email of ['known@example.org', 'nobody@example.org']) {
    await page.fill('#account-email', email); await page.click('#account-submit');
    await page.waitForFunction(() => document.querySelector('#account-sent')?.textContent);
    sentences.push(await text(page, '#account-sent'));
    await o.advance(61 * 1000);
    await page.evaluate(() => { document.querySelector('#account-sent').textContent = ''; });
  }
  assert.deepEqual(sentences, ['If an account exists for that address, we sent a reset link.', 'If an account exists for that address, we sent a reset link.']);
  assert.deepEqual(fake.outbox.filter((m) => m.type === 'reset').map((m) => m.to), ['known@example.org']);
  assert.equal(fake.requests.some((r) => r.key === 'accounts:createAuthUri'), false);

  // sign up
  await page.click('#account-to-signin');
  await page.click('#account-to-signup');
  assert.equal(await text(page, '#account-title'), 'Create account');
  await page.fill('#account-email', E);
  await page.fill('#account-password', 'short');
  await page.click('#account-submit');
  await page.waitForFunction(() => document.querySelector('#account-error')?.textContent);
  assert.match(await text(page, '#account-error'), /at least 12 characters/);
  await page.fill('#account-password', PW);
  await page.click('#account-submit');
  await page.waitForSelector('#account-verified');
  assert.equal(await text(page, '#account-title'), 'Check your email');
  assert.match(await page.locator('#account-dialog').innerText(), /We sent a link to ada@example\.org\. Open it, then come back\./);
  assert.equal(await text(page, '#account-sent'), 'Link sent.');
  assert.equal(fake.outbox.filter((m) => m.type === 'verify').length, 1);
  // the pending screen shows "not verified" in Settings
  await page.click('#account-verified');
  await page.waitForFunction(() => /not verified yet/.test(document.querySelector('#account-error')?.textContent ?? ''));
  fake.verify(E);
  await page.click('#account-verified');
  await page.waitForSelector('#account-delete');
  assert.equal(await text(page, '#account-title'), 'Account');
  assert.match(await page.locator('#account-dialog').innerText(), /Signed in as ada@example\.org/);
  assert.deepEqual(await page.locator('.account-methods li').allTextContents(), ['Password']);
  await page.click('#account-close');
  await page.click('#settings-btn');
  assert.match(await text(page, '#account-mount'), /Signed in as ada@example\.org/);
  assert.equal(await text(page, '#account-open'), 'Account');
  await page.click('#s-save');

  // the session survives a reload (sealed in IndexedDB), then sign out
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  await page.waitForFunction(() => /Signed in as/.test(document.querySelector('#account-mount')?.textContent ?? ''));
  await page.click('#account-open');
  await page.click('#account-signout');
  await page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  await page.click('#settings-btn');
  assert.equal(await text(page, '#account-open'), 'Sign in');
  assert.match(await text(page, '#account-mount'), /Signed out\./);
  const vaultKeys = await page.evaluate(async () => { const db = await new Promise((r, j) => { const q = indexedDB.open('updraft'); q.onsuccess = () => r(q.result); q.onerror = j; }); return new Promise((r) => { const q = db.transaction('vault').objectStore('vault').getAllKeys(); q.onsuccess = () => r(q.result); }); });
  assert.deepEqual(vaultKeys.filter((x) => String(x).includes('account')), ['account.seen'], 'sign-out wiped the sealed blob, the display data and the vault key; only the salted hashes of 3.4 step 4 remain (no id, no token)');

  // sign in again with the password; change password; delete
  await o.advance(5 * 60 * 1000);
  await page.click('#account-open');
  await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
  await page.waitForSelector('#account-delete');
  await page.click('#account-change');
  await page.waitForSelector('#account-new-password');
  await page.fill('#account-new-password', PW2);
  await page.click('#account-submit');
  await page.waitForFunction(() => /Password changed/.test(document.querySelector('#account-sent')?.textContent ?? ''));
  assert.equal(fake.user(E).password, PW2);
  // closing the screen forgets the re-authentication: deleting asks for the password again
  await page.click('#account-close');
  await page.click('#settings-btn'); await page.click('#account-open');
  await page.click('#account-delete');
  await page.waitForSelector('#account-password');
  assert.equal(await text(page, '#account-title'), 'Confirm it is you');
  await page.fill('#account-password', 'wrong wrong wrong'); await page.click('#account-submit');
  await page.waitForFunction(() => document.querySelector('#account-error')?.textContent);
  assert.equal(await text(page, '#account-error'), 'Email or password is incorrect.');
  await o.advance(5 * 60 * 1000);
  await page.fill('#account-password', PW2); await page.click('#account-submit');
  await page.waitForSelector('#account-delete-confirm');
  assert.match(await page.locator('#account-dialog').innerText(), /This deletes your account record/);
  await page.click('#account-delete-confirm');
  await page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  assert.equal(fake.user(E), null);
  await page.click('#settings-btn');
  assert.match(await text(page, '#account-mount'), /Your account was deleted\./);
  assert.deepEqual(o.log.violations, [], 'every request the page made satisfied the fake\'s invariants');
  assert.ok(o.log.referers.length > 5 && o.log.referers.every((r) => r === new URL(on.url).origin + '/'), 'strict-origin: the origin and no path (6.4)');
  // the browser logs each refused sign-in (a 400 the service meant); nothing else may be logged
  assert.deepEqual(o.errors.filter((e) => !/Failed to load resource: the server responded with a status of 400/.test(e)), []);
  await o.context.close();
});

srcTest('T-SECRETS (web): after a session no password, token or code is in the page, storage, console or activity log', async () => {
  const fake = newFake();
  const o = await openWithFake(on, fake);
  const { page } = o;
  const consoleText = [];
  page.on('console', (m) => consoleText.push(m.text()));
  await openSettingsAccount(page);
  await page.click('#account-to-signup');
  await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
  await page.waitForSelector('#account-verified');
  fake.verify(E);
  await page.click('#account-verified');
  await page.waitForSelector('#account-delete');
  await page.click('#account-close');
  const dump = await page.evaluate(async () => {
    const out = [document.documentElement.outerHTML, JSON.stringify({ ...localStorage }), JSON.stringify({ ...sessionStorage })];
    const db = await new Promise((r, j) => { const q = indexedDB.open('updraft'); q.onsuccess = () => r(q.result); q.onerror = j; });
    const all = await new Promise((r) => { const q = db.transaction('vault').objectStore('vault').openCursor(); const rows = []; q.onsuccess = () => { const c = q.result; if (c) { rows.push([c.key, c.value instanceof CryptoKey ? 'CryptoKey' : c.value]); c.continue(); } else r(rows); }; });
    out.push(JSON.stringify(all));
    return { text: out.join('\n'), keys: all.map(([k]) => k) };
  });
  assert.deepEqual(dump.keys.filter((k) => /account/.test(k)).sort(), ['account', 'account.meta', 'account.seen', 'wrap.account']);
  const secrets = fake.secretValues().filter((s) => s !== E);
  assert.ok(secrets.length > 8);
  for (const s of secrets) {
    assert.equal(dump.text.includes(s), false, `a secret value (${s.slice(0, 6)}…) is in the page or its storage`);
    assert.equal(consoleText.join('\n').includes(s), false, 'console');
  }
  const audit = await page.evaluate(() => JSON.parse(localStorage.getItem('updraft.audit.v1') || '[]'));
  assert.deepEqual(audit.filter((e) => e.kind === 'account').map((e) => e.desc), ['account.signin']);
  assert.equal(JSON.stringify(audit).includes(E), false, 'the log holds no identifier');
  const sealed = JSON.parse(dump.text.split('\n').at(-1)).find(([k]) => k === 'account')[1];
  assert.equal(sealed.v, 1);
  await o.context.close();
});

srcTest('AC1 (web): signing in, changing the password and signing out leave settings and permissions byte for byte as they were', async () => {
  const fake = newFake();
  const o = await openWithFake(on, fake);
  const { page } = o;
  const snap = () => page.evaluate(() => { const s = JSON.parse(localStorage.getItem('updraft.settings.v2')); return JSON.stringify(s); });
  const before = await snap();
  await openSettingsAccount(page);
  await page.click('#account-to-signup');
  await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
  await page.waitForSelector('#account-verified');
  fake.verify(E);
  await page.click('#account-verified');
  await page.waitForSelector('#account-delete');
  await page.click('#account-signout');
  await page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  assert.equal(await snap(), before);
  await o.context.close();
});

srcTest('accessibility and Trusted Types: every account view passes the a11y checks, with no CSP violation and no console error', async () => {
  const fake = newFake();
  const o = await openWithFake(on, fake);
  const { page } = o;
  const check = async (label) => assert.deepEqual(await checkA11y(page), [], label);
  await openSettingsAccount(page);
  await check('sign in');
  assert.equal(await page.evaluate(() => document.activeElement?.id), 'account-title', 'focus moves to the title');
  assert.equal(await page.locator('#account-password').getAttribute('autocomplete'), 'current-password');
  assert.equal(await page.locator('#account-email').getAttribute('autocomplete'), 'username');
  await page.click('#account-forgot'); await check('reset');
  await page.click('#account-to-signin'); await page.click('#account-to-signup'); await check('sign up');
  assert.equal(await page.locator('#account-password').getAttribute('autocomplete'), 'new-password');
  await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
  await page.waitForSelector('#account-verified'); await check('pending');
  fake.verify(E); await page.click('#account-verified');
  await page.waitForSelector('#account-delete'); await check('account');
  await page.click('#account-change'); await page.waitForSelector('#account-new-password'); await check('change password');
  await page.click('#account-back'); await page.click('#account-delete'); await page.waitForSelector('#account-delete-confirm'); await check('delete');
  // the show/hide control
  await page.click('#account-back'); await page.click('#account-change');
  assert.equal(await page.locator('#account-new-password').getAttribute('type'), 'password');
  await page.getByRole('button', { name: 'Show password' }).click();
  assert.equal(await page.locator('#account-new-password').getAttribute('type'), 'text');
  assert.equal(await page.getByRole('button', { name: 'Hide password' }).getAttribute('aria-pressed'), 'true');
  assert.deepEqual(await page.evaluate(() => window.__csp), []);
  assert.deepEqual(o.errors, []);
  await o.context.close();
});

srcTest('T-OFFLINE (web, sign-out): signed in, with the service unreachable and with it hanging, signing out is immediate and sends nothing', async () => {
  for (const mode of ['offline', 'hang']) {
    const fake = newFake();
    const o = await openWithFake(on, fake);
    const { page } = o;
    await openSettingsAccount(page);
    await page.click('#account-to-signup');
    await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
    await page.waitForSelector('#account-verified');
    fake.setMode(mode);
    const n = fake.requests.length;
    const t0 = Date.now();
    await page.click('#account-signout');
    await page.waitForFunction(() => !document.querySelector('#account-dialog')?.open, null, { timeout: 2000 });
    assert.ok(Date.now() - t0 < 2000, mode);
    assert.equal(fake.requests.length, n, `${mode}: no request`);
    await page.click('#settings-btn');
    assert.equal(await text(page, '#account-open'), 'Sign in');
    await o.context.close();
  }
});

// ---------- the built tree (copy and bundle) ----------

const freePort = () => new Promise((resolve, reject) => { const s = net.createServer(); s.listen(0, '127.0.0.1', () => { const { port } = s.address(); s.close(() => resolve(port)); }); s.on('error', reject); });

for (const mode of ['copy', 'bundle']) {
  baseTest(`dist with accounts (${mode}): the lazily loaded account code works under the import map, the CSP and the service worker`, async (t) => {
    const tmp = await mkdtemp(join(tmpdir(), 'updraft-acct-dist-'));
    let server;
    try {
      const port = await freePort();
      const web = { ...projection, redirectUri: `http://127.0.0.1:${port}/` };
      const r = await build({ root: ROOT, out: tmp, bundle: mode === 'bundle' ? true : false, accounts: web });
      if (r.unavailable) {
        const msg = `esbuild could not be fetched: the bundled dist with accounts was NOT tested (${r.unavailable})`;
        if (process.env.CI) throw new Error(msg);
        t.skip(msg);
        return;
      }
      const files = await readdir(join(tmp, 'js'));
      assert.ok(files.includes('account-ui.js'), 'the UI is an entry file the boot module can import()');
      assert.ok(files.includes(mode === 'bundle' ? 'app.js' : 'account-store.js'));
      server = createServer({ root: tmp });
      await new Promise((res) => server.listen(port, '127.0.0.1', res));
      const srv = { url: `http://127.0.0.1:${port}/` };
      const fake = newFake();
      const o = await openWithFake(srv, fake);
      await o.page.click('#settings-btn');
      assert.equal(await text(o.page, '#account-open'), 'Sign in');
      await o.page.click('#account-open');
      await o.page.click('#account-to-signup');
      await o.page.fill('#account-email', E); await o.page.fill('#account-password', PW); await o.page.click('#account-submit');
      await o.page.waitForSelector('#account-verified');
      fake.verify(E);
      await o.page.click('#account-verified');
      await o.page.waitForSelector('#account-delete');
      assert.deepEqual(o.log.violations, []);
      assert.deepEqual(await o.page.evaluate(() => window.__csp), [], 'no CSP violation: connect-src has the two hosts');
      assert.deepEqual(o.errors, []);
      // the service worker installs over the built files (its manifest covers the account modules and the real config)
      await o.page.evaluate(() => navigator.serviceWorker.ready);
      await o.context.close();
    } finally {
      await server?.close();
      await rm(tmp, { recursive: true, force: true });
    }
  });
}

baseTest('dist without accounts (bundle): no account module, no sign-in host anywhere in the built files', async (t) => {
  const tmp = await mkdtemp(join(tmpdir(), 'updraft-acct-dist-'));
  try {
    const r = await build({ root: ROOT, out: tmp, bundle: true, accounts: null });
    if (r.unavailable) { if (process.env.CI) throw new Error(r.unavailable); t.skip(`esbuild unavailable: ${r.unavailable}`); return; }
    const files = (await readdir(tmp, { recursive: true })).filter((f) => /\.(js|html)$|^_headers$/.test(f));
    assert.deepEqual(files.filter((f) => /account-(?!boot|config)/.test(f)), []);
    for (const f of files) assert.doesNotMatch(await readFile(join(tmp, f), 'utf8'), /identitytoolkit|securetoken\.googleapis|oauth2\.googleapis/, f);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});
