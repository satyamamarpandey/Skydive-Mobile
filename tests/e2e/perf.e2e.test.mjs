// Layout shift under a slow phone and a slow network (P0-8): CLS < 0.1.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, devices, startServer, settingsBlob } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

async function measure(opts, settings = settingsBlob()) {
  const context = await browser.newContext(opts);
  const page = await context.newPage();
  await page.addInitScript((seed) => {
    if (seed && !localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed));
    window.__cls = 0;
    window.__shifts = [];
    new PerformanceObserver((list) => {
      for (const e of list.getEntries()) {
        if (e.hadRecentInput) continue;
        window.__cls += e.value;
        window.__shifts.push({ v: e.value, t: Math.round(e.startTime), n: (e.sources || []).map((s) => s.node?.id || s.node?.className || s.node?.nodeName) });
      }
    }).observe({ type: 'layout-shift', buffered: true });
  }, settings);
  const cdp = await context.newCDPSession(page);
  await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 });
  await cdp.send('Network.enable');
  await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: 150, downloadThroughput: (1.6 * 1024 * 1024) / 8, uploadThroughput: (750 * 1024) / 8 });
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 60000 });
  await page.waitForTimeout(1000);
  const out = await page.evaluate(() => ({ cls: window.__cls, shifts: window.__shifts }));
  await context.close();
  return out;
}

test('CLS < 0.1 on Pixel 7 with 4x CPU and slow 4G', async () => {
  const r = await measure(devices['Pixel 7']);
  console.log(`# CLS Pixel 7: ${r.cls.toFixed(4)} ${JSON.stringify(r.shifts)}`);
  assert.ok(r.cls < 0.1, `CLS ${r.cls}`);
});

test('CLS < 0.1 on a 1280x800 desktop viewport with 4x CPU and slow 4G', async () => {
  const r = await measure({ viewport: { width: 1280, height: 800 } });
  console.log(`# CLS desktop: ${r.cls.toFixed(4)} ${JSON.stringify(r.shifts)}`);
  assert.ok(r.cls < 0.1, `CLS ${r.cls}`);
});

test('the phone stack is out of flow: it sets no size of its own on #device', async () => {
  const context = await browser.newContext(devices['Pixel 7']);
  const page = await context.newPage();
  await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob());
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const info = await page.evaluate(() => {
    const cs = getComputedStyle(document.getElementById('phone-stack'));
    const d = document.getElementById('device');
    return { pos: cs.position, w: cs.width, h: cs.height, style: d.getAttribute('style') };
  });
  assert.equal(info.pos, 'absolute');
  assert.equal(info.w, '360px');
  assert.equal(info.h, '720px');
  assert.match(info.style, /--s:/);
  assert.equal(await page.evaluate(() => document.getElementById('phone-stack').getAttribute('style')), null, 'fitPhone does not style the stack itself');
  await context.close();
});

test('Instant pace: the option exists, persists, and a run finishes with no companion animation', async () => {
  const { open, run, readSettings } = await import('./helpers.mjs');
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'normal' }) });
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-pace option[value=instant]').textContent(), 'Instant, no animation');
  await page.selectOption('#s-pace', 'instant');
  await page.click('#s-save');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).pace === 'instant');
  assert.equal((await readSettings(page)).pace, 'instant');
  assert.equal(await page.evaluate(() => window.updraft.agent.fly), 0);
  assert.equal(await page.evaluate(() => window.updraft.agent.pace), 0);
  const t0 = Date.now();
  const r = await run(page, 'turn on dark mode');
  assert.equal(r.ok, true);
  assert.ok(Date.now() - t0 < 3000);
  await context.close();
});

test('prefers-reduced-motion forces fly 0 even at normal pace', async () => {
  const { open } = await import('./helpers.mjs');
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'normal' }), context: { reducedMotion: 'reduce' } });
  assert.equal(await page.evaluate(() => window.updraft.agent.fly), 0);
  assert.equal(await page.evaluate(() => window.updraft.agent.pace), 220);
  await context.close();
});
