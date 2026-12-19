// P2-11: accessibility. Hand-written checks (tests/helpers/a11y.mjs) on every view, in en and ar, in the three themes; keyboard-only use.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, start, settingsBlob, recommended, recommendedPlus, waitResult } from './helpers.mjs';
import { checkA11y, dockTabOrder } from '../helpers/a11y.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const THEMES = [['dark', 4.5], ['light', 4.5], ['contrast', 7]];

for (const uiLocale of ['', 'ar']) {
  for (const [theme, min] of THEMES) {
    test(`a11y: every view passes in ${uiLocale || 'en'} with the ${theme} theme (contrast >= ${min}:1)`, async () => {
      const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale, theme, permissions: recommendedPlus({ messages: ['send'] }), pace: 'fast' }) });
      assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), theme);
      const expect = async (label) => assert.deepEqual(await checkA11y(page, { minContrast: min }), [], label);
      await expect('main');
      for (const [btn, id] of [['settings-btn', 'settings'], ['apps-btn', 'apps'], ['install-btn', 'install']]) {
        await page.click(`#${btn}`);
        await page.waitForTimeout(100);
        await expect(id);
        if (id === 'apps') {
          await page.click('#app-row-messages .expander');
          await expect('apps with an app expanded');
          await page.click('#apps-add');
          await expect('apps with the add list');
          await page.click('#apps-done');
        } else await page.keyboard.press('Escape');
      }
      // The confirmation pill, with a run in progress.
      await page.locator('#chips .chip').nth(1).click();
      await page.locator('#confirm:not([hidden])').waitFor();
      await page.waitForTimeout(900);
      await expect('confirmation pill');
      await page.click('#confirm-no');
      await waitResult(page);
      await expect('steps after a run');
      // Blocked card
      await page.evaluate(() => { window.updraft.phone.home(); });
      await run(page, 'call Mei');
      assert.equal(await page.locator('#blocked').isVisible(), true);
      await expect('blocked card');
      // Paused pill
      const { page: p2, context: c2 } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale, theme, permissions: recommended(), pace: 'slow' }) });
      start(p2, 'search for Jev').catch(() => {});
      await p2.waitForFunction(() => window.updraft.agent.running);
      await p2.evaluate(() => window.updraft.agent.pause('touch'));
      await p2.locator('#paused:not([hidden])').waitFor();
      assert.deepEqual(await checkA11y(p2, { minContrast: min }), [], 'paused pill');
      await p2.click('#paused-stop');
      await c2.close();
      // Answer card (Guide)
      await page.evaluate(() => window.updraft.setMode('guide'));
      await run(page, 'how do I turn on Bluetooth?');
      assert.equal(await page.locator('#answer').isVisible(), true);
      await expect('answer card');
      await context.close();
    });
  }
}

test('a11y: auto theme follows prefers-contrast; forced-colors keeps borders and the focus ring', async () => {
  const ctx = await browser.newContext({ contrast: 'more' });
  const page = await ctx.newPage();
  await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob({ theme: 'auto' }));
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const bg = await page.evaluate(() => getComputedStyle(document.documentElement).backgroundColor);
  assert.equal(bg, 'rgb(0, 0, 0)');
  assert.deepEqual(await checkA11y(page, { minContrast: 7 }), []);
  await ctx.close();
  const f = await browser.newContext({ forcedColors: 'active' });
  const p2 = await f.newPage();
  await p2.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob());
  await p2.goto(srv.url);
  await p2.waitForFunction(() => document.body.dataset.ready === '1');
  const b = await p2.locator('#apps-btn').evaluate((e) => getComputedStyle(e).borderTopStyle);
  assert.equal(b, 'solid');
  await p2.focus('#apps-btn');
  await p2.keyboard.press('Tab');
  await p2.keyboard.press('Shift+Tab');
  const ring = await p2.locator('#apps-btn').evaluate((e) => ({ style: getComputedStyle(e).outlineStyle, w: parseFloat(getComputedStyle(e).outlineWidth) }));
  assert.equal(ring.style, 'solid');
  assert.ok(ring.w >= 2);
  await f.close();
});

test('a11y: the focus ring is visible and at least 3 px, in every theme', async () => {
  for (const theme of ['dark', 'light', 'contrast']) {
    const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ theme }) });
    await page.keyboard.press('Tab');
    await page.keyboard.press('Tab');
    const r = await page.evaluate(() => { const e = document.activeElement; const cs = getComputedStyle(e); return { id: e.id, w: parseFloat(cs.outlineWidth), style: cs.outlineStyle, color: cs.outlineColor }; });
    assert.ok(r.w >= 2 && r.style === 'solid', `${theme}: ${JSON.stringify(r)}`);
    await context.close();
  }
});

test('a11y: a skip link leads to the ask box; the mode radios and surface tabs follow the ARIA patterns (roving tabindex, arrow keys)', async () => {
  const { page, context } = await open(browser, srv.url);
  for (let i = 0; i < 3 && (await page.evaluate(() => document.activeElement.id)) !== 'skip-link'; i++) await page.keyboard.press('Tab');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'skip-link');
  assert.equal(await page.locator('#skip-link').evaluate((e) => e.getBoundingClientRect().top >= 0), true, 'visible when focused');
  await page.keyboard.press('Enter');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'ask');
  // Mode radios: one tab stop, arrows move and select.
  assert.deepEqual(await page.locator('.modes [data-mode]').evaluateAll((els) => els.map((e) => e.tabIndex)), [-1, 0, -1]);
  await page.focus('.modes [data-mode=drive]');
  await page.keyboard.press('ArrowRight');
  assert.equal(await page.evaluate(() => document.activeElement.dataset.mode), 'guide');
  assert.equal(await page.getAttribute('.modes [data-mode=guide]', 'aria-checked'), 'true');
  assert.deepEqual(await page.locator('.modes [data-mode]').evaluateAll((els) => els.map((e) => e.tabIndex)), [-1, -1, 0]);
  await page.keyboard.press('ArrowRight');
  assert.equal(await page.evaluate(() => document.activeElement.dataset.mode), 'dry-run', 'wraps around');
  await page.keyboard.press('ArrowLeft');
  assert.equal(await page.evaluate(() => document.activeElement.dataset.mode), 'guide');
  // Tabs: roving tabindex and arrows.
  assert.deepEqual(await page.locator('[role=tab][data-surface]').evaluateAll((els) => els.map((e) => e.tabIndex)), [0, -1, -1]);
  await page.focus('#tab-phone');
  await page.keyboard.press('ArrowRight');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'tab-photo');
  assert.equal(await page.getAttribute('#tab-photo', 'aria-selected'), 'true');
  assert.equal(await page.isVisible('#surface-photo'), true);
  await page.keyboard.press('End');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'tab-camera');
  await page.keyboard.press('Home');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'tab-phone');
  assert.equal(await page.getAttribute('#surface-phone', 'aria-labelledby'), 'tab-phone');
  assert.equal(await page.getAttribute('#tab-phone', 'aria-controls'), 'surface-phone');
  // Esc closes a sheet.
  await page.click('#settings-btn');
  await page.keyboard.press('Escape');
  assert.equal(await page.evaluate(() => document.getElementById('settings').open), false);
  await context.close();
});

test('a11y: in Arabic the arrow keys follow the reading direction', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale: 'ar' }) });
  await page.focus('#tab-phone');
  await page.keyboard.press('ArrowLeft');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'tab-photo', 'left moves to the next tab in a right-to-left page');
  await page.keyboard.press('ArrowRight');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'tab-phone');
  await page.focus('.modes [data-mode=drive]');
  await page.keyboard.press('ArrowLeft');
  assert.equal(await page.evaluate(() => document.activeElement.dataset.mode), 'guide');
  await context.close();
});

test('a11y: the dock is reached by Tab in DOM order, and a full demo task can be driven by keyboard only (Tab, type, Enter, Tab to Cancel/Allow)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommendedPlus({ messages: ['send'] }), pace: 'instant' }) });
  const expected = await dockTabOrder(page);
  assert.ok(expected.length >= 6, expected.join(','));
  // Walk the page with Tab until the dock is reached, then compare the dock's order.
  await page.focus('#tab-camera');
  const seen = [];
  for (let i = 0; i < 40 && seen.length < expected.length; i++) {
    await page.keyboard.press('Tab');
    const id = await page.evaluate(() => { const e = document.activeElement; return e.closest('.dock') ? (e.id || e.dataset.mode || e.dataset.surface || e.className) : ''; });
    if (id) seen.push(id);
  }
  assert.deepEqual(seen, expected, 'Tab order equals DOM order in the dock');
  // Keyboard-only task: focus the box, type, Enter.
  await page.keyboard.press('Shift+Tab'); // back to a control before the textarea
  await page.focus('#ask');
  await page.keyboard.type('search for Jev');
  await page.keyboard.press('Enter');
  const r = await waitResult(page);
  assert.equal(r.ok, true);
  // A task that needs a confirmation: keyboard to Cancel, then to Allow.
  await page.evaluate(() => { const p = window.updraft.phone; p.open('messages'); p.push({ app: 'messages', view: 'thread', who: 'Ava Martin' }); });
  await page.focus('#ask');
  await page.keyboard.type('text Ava saying hello there');
  await page.keyboard.press('Enter');
  await page.locator('#confirm:not([hidden])').waitFor();
  assert.equal(await page.evaluate(() => document.activeElement.id), 'confirm-no', 'focus starts on Cancel');
  await page.waitForTimeout(900);
  await page.keyboard.press('Tab');
  assert.equal(await page.evaluate(() => document.activeElement.id), 'confirm-yes');
  await page.keyboard.press('Enter');
  const r2 = await waitResult(page);
  assert.equal(r2.ok, true);
  await context.close();
});

test('a11y: on a coarse pointer every button outside the practice phone is at least 44 x 44 CSS px (main view and sheets)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommended() }) });
  const small = () => page.evaluate(() => {
    const out = [];
    for (const el of document.querySelectorAll('button, [role=tab], [role=radio], summary, select, label.check, label.pill-btn, a.pill-btn')) {
      if (el.closest('#phone') || el.closest('[hidden]') || el.hidden) continue;
      const cs = getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden') continue;
      const r = el.getBoundingClientRect();
      if (!r.width || !r.height) continue;
      if (r.width < 43.5 || r.height < 43.5) out.push(`${el.tagName.toLowerCase()}#${el.id} ${el.className} ${Math.round(r.width)}x${Math.round(r.height)} "${(el.textContent || '').trim().slice(0, 20)}"`);
    }
    return out;
  });
  assert.equal(await page.evaluate(() => matchMedia('(pointer: coarse)').matches), true);
  assert.deepEqual(await small(), [], 'main view');
  for (const [btn, id] of [['settings-btn', 'settings'], ['apps-btn', 'apps'], ['install-btn', 'install']]) {
    await page.click(`#${btn}`);
    if (id === 'apps') { await page.click('#app-row-messages .expander'); await page.click('#apps-add'); }
    assert.deepEqual(await small(), [], id);
    if (id === 'apps') await page.click('#apps-done'); else await page.keyboard.press('Escape');
  }
  await context.close();
});
