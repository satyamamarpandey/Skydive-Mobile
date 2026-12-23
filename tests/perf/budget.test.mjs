// Performance budget (P1-9): Pixel 7, 4x CPU, 150 ms latency, 1.6 Mbit/s down. Budgets live in budgets.json.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir, stat } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { chromium, devices, startServer, settingsBlob } from '../e2e/helpers.mjs';
import { listFiles } from '../helpers/files.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));
const BUDGETS = JSON.parse(await readFile(new URL('./budgets.json', import.meta.url), 'utf8'));
let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

async function throttled(context, page) {
  const cdp = await context.newCDPSession(page);
  await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 });
  await cdp.send('Network.enable');
  await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: 150, downloadThroughput: (1.6 * 1024 * 1024) / 8, uploadThroughput: (750 * 1024) / 8 });
}

const SEED = (seed) => {
  if (!localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed));
  window.__cls = 0;
  window.__long = [];
  new PerformanceObserver((list) => { for (const e of list.getEntries()) if (!e.hadRecentInput) window.__cls += e.value; }).observe({ type: 'layout-shift', buffered: true });
  new PerformanceObserver((list) => { for (const e of list.getEntries()) window.__long.push(Math.round(e.duration)); }).observe({ type: 'longtask', buffered: true });
};

test('cold load: CLS, data-ready time, same-origin requests', async () => {
  const context = await browser.newContext(devices['Pixel 7']);
  const p0 = await context.newPage();
  await throttled(context, p0);
  await p0.close();
  const page = await context.newPage();
  await throttled(context, page);
  await page.addInitScript(SEED, settingsBlob());
  const requests = [];
  page.on('request', (r) => { if (r.url().startsWith(srv.url)) requests.push(r.url()); });
  const t0 = Date.now();
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 90000 });
  const ms = Date.now() - t0;
  await page.waitForTimeout(800);
  const cls = await page.evaluate(() => window.__cls);
  console.log(`# cold: data-ready ${ms} ms, CLS ${cls.toFixed(4)}, requests ${requests.length}`);
  assert.ok(cls < BUDGETS.cls, `CLS ${cls}`);
  assert.ok(ms <= BUDGETS.coldReadyMs, `cold data-ready ${ms} ms > ${BUDGETS.coldReadyMs}`);
  assert.ok(requests.length <= BUDGETS.coldRequests, `${requests.length} requests > ${BUDGETS.coldRequests}`);
  await context.close();
});

test('warm load with the service worker: CLS and data-ready time', async () => {
  const context = await browser.newContext(devices['Pixel 7']);
  const page = await context.newPage();
  await page.addInitScript(SEED, settingsBlob());
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.waitForFunction(() => !!navigator.serviceWorker.controller);
  await throttled(context, page);
  const t0 = Date.now();
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 60000 });
  const ms = Date.now() - t0;
  await page.waitForTimeout(800);
  const cls = await page.evaluate(() => window.__cls);
  console.log(`# warm: data-ready ${ms} ms, CLS ${cls.toFixed(4)}`);
  assert.ok(cls < BUDGETS.cls, `CLS ${cls}`);
  assert.ok(ms <= BUDGETS.warmReadyMs, `warm data-ready ${ms} ms > ${BUDGETS.warmReadyMs}`);
  await context.close();
});

test('longest main-thread task during a demo run at 4x CPU', async () => {
  const context = await browser.newContext(devices['Pixel 7']);
  const page = await context.newPage();
  await throttled(context, page);
  await page.addInitScript(SEED, settingsBlob({ pace: 'fast' }));
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 90000 });
  const startup = await page.evaluate(() => window.__long.length);
  console.log(`# long tasks while loading (proves the observer works): ${startup}`);
  await page.evaluate(() => { window.__long = []; });
  await page.evaluate(() => { delete document.body.dataset.lastResult; return window.updraft.run('search for Jev'); });
  await page.waitForFunction(() => !!document.body.dataset.lastResult, null, { timeout: 60000 });
  const longest = Math.max(0, ...(await page.evaluate(() => window.__long)));
  console.log(`# longest task during a run: ${longest} ms`);
  assert.ok(longest <= BUDGETS.longestTaskMs, `longest task ${longest} ms > ${BUDGETS.longestTaskMs}`);
  await context.close();
});

// The optional account code (docs/ACCOUNTS-SPEC.md 6.3) is not shipped without a configuration: a build without accounts leaves
// every js/account-*.js out except the boot and config modules, and a build with them loads it only when sign-in is opened.
// So it is measured on its own, against its own ceiling, and does not count against the app's.
const isLazyAccountFile = (f) => /^account-[^/]+\.js$/.test(f) && !['account-boot.js', 'account-config.js'].includes(f);

test('raw bytes of js/ and css/ stay under the ceiling', async () => {
  let total = 0;
  // locales/ is not counted: English is compiled in, a catalog is fetched only for another language (P2 exit)
  for (const dir of ['js', 'css']) for (const f of await listFiles(`${ROOT}${dir}`)) if (!(dir === 'js' && isLazyAccountFile(f))) total += (await stat(`${ROOT}${dir}/${f}`)).size;
  console.log(`# js + css: ${total} bytes (budget ${BUDGETS.rawBytes})`);
  assert.ok(total <= BUDGETS.rawBytes, `${total} bytes > ${BUDGETS.rawBytes}`);
});

test('the optional account modules stay under their own ceiling', async () => {
  let total = 0;
  for (const f of await listFiles(`${ROOT}js`)) if (isLazyAccountFile(f)) total += (await stat(`${ROOT}js/${f}`)).size;
  console.log(`# js/account-*.js (lazy): ${total} bytes (budget ${BUDGETS.accountRawBytes})`);
  assert.ok(total > 0 && total <= BUDGETS.accountRawBytes, `${total} bytes > ${BUDGETS.accountRawBytes}`);
});
