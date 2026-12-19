import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { chromium, startServer, open, run, settingsBlob, devices } from './helpers.mjs';

const VERSION = JSON.parse(await readFile(new URL('../../package.json', import.meta.url), 'utf8')).version;
let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

test('loads with zero console errors and no CSP violations, through a full demo run', async () => {
  const { page, context, errors } = await open(browser, srv.url);
  assert.equal(await page.title(), 'Updraft');
  const r = await run(page, 'search for Jev');
  assert.equal(r.ok, true);
  assert.equal(await page.locator('#dir-result').textContent(), 'Results for Jev');
  assert.deepEqual(await page.evaluate(() => window.__csp), []);
  assert.deepEqual(errors, []);
  // the policy really is in force: an inline script is refused, first by Trusted Types and, past that, by script-src
  const blocked = await page.evaluate(() => {
    const s = document.createElement('script');
    try { s.textContent = 'window.__pwned = 1'; document.head.append(s); return 'allowed'; } catch (e) { return e.name; }
  });
  assert.equal(blocked, 'TypeError');
  assert.equal(await page.evaluate(() => window.__pwned), undefined);
  const blockedByCsp = await page.evaluate(() => new Promise((res) => {
    document.addEventListener('securitypolicyviolation', () => res(true), { once: true });
    import('data:text/javascript,window.__pwned2=1').then(() => res(false), () => {});
    setTimeout(() => res(false), 1500);
  }));
  assert.equal(blockedByCsp, true);
  assert.equal(await page.evaluate(() => window.__pwned2), undefined);
  await context.close();
});

test('the manifest is linked and valid; its icons and screenshots exist', async () => {
  const { page, context } = await open(browser, srv.url);
  const href = await page.locator('link[rel=manifest]').getAttribute('href');
  assert.equal(href, 'manifest.webmanifest');
  const res = await page.request.get(new URL(href, srv.url).href);
  assert.equal(res.status(), 200);
  assert.match(res.headers()['content-type'], /manifest\+json/);
  const m = await res.json();
  for (const k of ['name', 'short_name', 'start_url', 'scope', 'display', 'id', 'theme_color', 'background_color']) assert.ok(m[k], k);
  assert.equal(m.display, 'standalone');
  assert.ok(m.icons.some((i) => i.sizes === '192x192') && m.icons.some((i) => i.sizes === '512x512'));
  for (const i of [...m.icons, ...m.screenshots]) {
    const r = await page.request.get(new URL(i.src, srv.url).href);
    assert.equal(r.status(), 200, i.src);
    assert.equal(r.headers()['content-type'], i.type, i.src);
  }
  await context.close();
});

test('the service worker registers, controls the page after a reload, and the app works offline', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.evaluate(() => !!navigator.serviceWorker.controller), true);
  const keys = await page.evaluate(async () => (await caches.keys()).sort());
  assert.ok(keys.some((k) => k.startsWith(`updraft-shell-${VERSION}-`)), keys.join());
  await context.setOffline(true);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.locator('#phone .ph-app').count(), 6);
  // and the agent still runs: the demo model needs no network
  const r = await run(page, 'turn on dark mode');
  assert.equal(r.ok, true);
  await context.close();
});

test('navigating a tab to another file cannot replace the offline shell (S4)', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.waitForFunction(() => !!navigator.serviceWorker.controller);
  const tab = await context.newPage();
  await tab.goto(`${srv.url}icons/icon.svg`);
  await tab.goto(`${srv.url}js/nothing-here.html`).catch(() => {});
  await tab.close();
  await context.setOffline(true);
  const again = await context.newPage();
  await again.goto(srv.url);
  await again.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await again.locator('#phone .ph-app').count(), 6);
  await context.close();
});

test('a page that frames the app gets a link instead of the app (S6)', async () => {
  const context = await browser.newContext();
  const page = await context.newPage();
  await page.route('**/framed.html', (route) => route.fulfill({ contentType: 'text/html', body: `<iframe id="f" src="${srv.url}?framed=1" width="400" height="700"></iframe>` }));
  // The real server forbids framing with frame-ancestors; lift only that header so the script guard is what is tested.
  await page.route('**/?framed=1', async (route) => {
    const res = await route.fetch();
    const headers = { ...res.headers() };
    delete headers['content-security-policy'];
    delete headers['x-frame-options'];
    await route.fulfill({ response: res, headers });
  });
  await page.goto(`${srv.url}framed.html`);
  const frame = page.frameLocator('#f');
  await frame.locator('.framed a').waitFor();
  assert.equal(await frame.locator('.framed a').textContent(), 'Open Updraft in its own tab');
  assert.equal(await frame.locator('.framed a').getAttribute('target'), '_top');
  const f = page.frames().find((x) => x !== page.mainFrame());
  assert.equal(await f.evaluate(() => document.body.dataset.ready), undefined);
  assert.equal(await f.evaluate(() => !!window.updraft), false);
  // and with the real headers, the browser refuses to frame it at all
  const c2 = await browser.newContext();
  const p2 = await c2.newPage();
  await p2.route('**/framed2.html', (route) => route.fulfill({ contentType: 'text/html', body: `<iframe id="f" src="${srv.url}" width="400" height="700"></iframe>` }));
  await p2.goto(`${srv.url}framed2.html`);
  await p2.waitForTimeout(500);
  const inner = p2.frames().find((x) => x !== p2.mainFrame());
  assert.ok(!inner || (await inner.evaluate(() => document.body?.dataset?.ready).catch(() => undefined)) === undefined);
  await c2.close();
  await context.close();
});

test('window.updraft does not expose the settings (they hold API keys)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ keys: { openai: 'sk-secret' } }) });
  assert.equal(await page.evaluate(() => 'settings' in window.updraft), false);
  assert.equal(await page.evaluate(() => JSON.stringify(window.updraft.permissions())).then((s) => s.includes('sk-secret')), false);
  assert.equal(await page.evaluate(() => window.updraft.VERSION), VERSION);
  await context.close();
});

test('install: iPhone gets the Add to Home Screen steps, and the manifest can be downloaded', async () => {
  const { page, context } = await open(browser, srv.url, { device: 'iPhone 14' });
  assert.equal(await page.evaluate(() => document.body.dataset.platform), 'ios');
  await page.click('#install-btn');
  await page.locator('#install[open]').waitFor();
  const steps = await page.locator('#install-steps li').allTextContents();
  assert.ok(steps.some((s) => /Add to Home Screen/.test(s)), steps.join('|'));
  assert.equal(await page.locator('#install-now').isHidden(), true);
  assert.match(await page.locator('#install p').first().textContent(), /No APK, no app store/);
  const dl = page.waitForEvent('download');
  await page.click('#manifest-link');
  const d = await dl;
  assert.equal(d.suggestedFilename(), 'updraft.webmanifest');
  const body = JSON.parse(await readFile(await d.path(), 'utf8'));
  assert.equal(body.short_name, 'Updraft');
  await context.close();
  const android = await open(browser, srv.url, { device: 'Pixel 7' });
  assert.equal(await android.page.evaluate(() => document.body.dataset.platform), 'android');
  await android.context.close();
});

test('layout: no horizontal overflow on a phone or a wide desktop, and the dock fits', async () => {
  for (const [name, o] of [['phone', { device: 'Pixel 7' }], ['desktop', { device: null, viewport: { width: 1600, height: 1000 } }], ['small', { device: null, viewport: { width: 320, height: 568 } }]]) {
    const { page, context } = await open(browser, srv.url, o);
    const m = await page.evaluate(() => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth, bw: document.body.scrollWidth }));
    assert.ok(m.sw <= m.cw && m.bw <= m.cw, `${name}: ${JSON.stringify(m)}`);
    const box = await page.locator('#ask-form').boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= (o.viewport?.width ?? devices['Pixel 7'].viewport.width) + 1, `${name} ask form`);
    await context.close();
  }
});

test('a corrupt provider in localStorage falls back to demo and a run does not leave the UI stuck', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ provider: 'bogus', models: { bogus: 'x' }, baseUrls: 7 }) });
  const r = await run(page, 'turn on dark mode');
  assert.equal(r.ok, true);
  assert.equal(await page.evaluate(() => document.body.classList.contains('running')), false);
  assert.equal(await page.locator('#settings-btn').isDisabled(), false);
  // and even if run() itself throws, the UI resets and shows the error
  await page.evaluate(() => { window.updraft.agent.run = async () => { throw new Error('boom'); }; });
  await page.evaluate(() => window.updraft.run('anything'));
  await page.waitForFunction(() => !document.body.classList.contains('running'));
  assert.match(await page.locator('#steps').textContent(), /boom/);
  await context.close();
});
