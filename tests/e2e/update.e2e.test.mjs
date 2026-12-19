// Shell from cache and the update notice (P0-9).
import { test as baseTest, before, after } from 'node:test';

// These build and serve alternative releases from the source tree. In a dist run (UPDRAFT_ROOT) the same ground is covered by dist.e2e.
const test = process.env.UPDRAFT_ROOT ? baseTest.skip : baseTest;
import assert from 'node:assert/strict';
import { mkdtemp, readFile, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium, startServer, open, settingsBlob, start } from './helpers.mjs';

const overrides = {};
let srv;
let browser;
let tmp;
before(async () => { tmp = await mkdtemp(join(tmpdir(), 'updraft-sw-')); srv = await startServer({ overrides }); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); await rm(tmp, { recursive: true, force: true }); });

async function installed(settings) {
  const o = await open(browser, srv.url, settings ? { settings } : {});
  await o.page.evaluate(() => navigator.serviceWorker.ready);
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1' && !!navigator.serviceWorker.controller);
  return o;
}

async function publishNewWorker(version) {
  const src = await readFile(new URL('../../sw.js', import.meta.url), 'utf8');
  const file = join(tmp, `sw-${version}.js`);
  await writeFile(file, src.replace(/const VERSION = '[^']+';/, `const VERSION = '${version}';`));
  overrides['/sw.js'] = file;
}

test('offline reload: the app is ready from the cached shell within 2 s', async () => {
  const { page, context } = await installed();
  await context.setOffline(true);
  const t0 = Date.now();
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 2000 });
  assert.ok(Date.now() - t0 < 2500);
  assert.equal(await page.locator('#phone .ph-app').count(), 6);
  await context.close();
});

test('a changed service worker shows the notice, never reloads by itself, and Update now reloads once (P1-5)', async () => {
  const { page, context } = await installed();
  assert.equal(await page.locator('#update-notice').isHidden(), true);
  await page.evaluate(() => { window.__marker = 'still here'; });
  await publishNewWorker('9.9.9');
  await page.evaluate(async () => { await (await navigator.serviceWorker.getRegistration()).update(); });
  await page.locator('#update-notice').waitFor({ state: 'visible', timeout: 10000 });
  assert.equal(await page.locator('#update-notice').textContent().then((t) => t.replace(/\s+/g, ' ').trim()), 'A new version of Updraft is ready. Update now');
  assert.equal(await page.getAttribute('#update-notice', 'role'), 'status');
  assert.equal(await page.evaluate(() => window.__marker), 'still here', 'no reload happened');
  assert.ok((await page.evaluate(async () => await caches.keys())).some((k) => k.startsWith('updraft-shell-9.9.9-')));
  await Promise.all([page.waitForEvent('load'), page.click('#update-now')]);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.evaluate(() => window.__marker), undefined, 'the button reloads');
  delete overrides['/sw.js'];
  await context.close();
});

test('the notice waits while a run is active and appears when it ends', async () => {
  const { page, context } = await installed(settingsBlob({ pace: 'slow' }));
  await publishNewWorker('9.9.8');
  const running = start(page, 'turn on dark mode').catch(() => {});
  await page.waitForFunction(() => document.body.classList.contains('running'));
  await page.evaluate(async () => { await (await navigator.serviceWorker.getRegistration()).update(); });
  await page.waitForFunction(async () => (await caches.keys()).some((k) => k.startsWith('updraft-shell-9.9.8-')), null, { timeout: 10000 });
  await page.waitForTimeout(300);
  assert.equal(await page.locator('#update-notice').isHidden(), true, 'hidden during a run');
  await page.evaluate(() => window.updraft.stopAll());
  await running;
  await page.locator('#update-notice').waitFor({ state: 'visible', timeout: 5000 });
  delete overrides['/sw.js'];
  await context.close();
});

test('the first install does not show the notice', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.waitForTimeout(500);
  assert.equal(await page.locator('#update-notice').isHidden(), true);
  await context.close();
});

test('a controlled page: navigating to a non-shell path gets that file, not the cached shell', async () => {
  const { page, context } = await installed();
  const res = await page.goto(`${srv.url}.well-known/security.txt`);
  assert.match(res.headers()['content-type'], /^text\/plain/);
  assert.match(await res.text(), /^Contact: /m);
  const missing = await page.goto(`${srv.url}docs/ARCHITECTURE.md`);
  assert.equal(missing.status(), 404);
  await context.close();
});

test('no console warning about the Permissions-Policy header', async () => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const warnings = [];
  page.on('console', (m) => { if (/Permissions-Policy/i.test(m.text())) warnings.push(m.text()); });
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.deepEqual(warnings, []);
  await context.close();
});
