// P2-8: localisation sweeps for the two pseudo-locales and every real locale: missed extraction, clipping, overflow, every sheet.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { chromium, devices, startServer, open, settingsBlob, recommended } from './helpers.mjs';
import en from '../../js/locale-en.js';
import { expanded, fakeRtl, routePseudo } from '../helpers/pseudo.mjs';
import { checkA11y } from '../helpers/a11y.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const root = (p) => fileURLToPath(new URL(`../../${p}`, import.meta.url));
const REAL = ['es', 'hi', 'pt-BR', 'id', 'ar', 'fr', 'bn', 'ru', 'ja', 'zh-Hans', 'de', 'tr', 'ur']; // P3-10 adds the second wave
const catalogOf = async (name) => (name === 'pseudo-es' ? expanded() : name === 'pseudo-ar' ? fakeRtl() : JSON.parse(await readFile(root(`locales/${name}.json`), 'utf8')));
const VIEWPORTS = [
  ['320px', { device: null, viewport: { width: 320, height: 640 } }],
  ['360x740', { device: null, viewport: { width: 360, height: 740 } }],
  ['Pixel 7', { device: 'Pixel 7' }],
  ['1280x800', { device: null, viewport: { width: 1280, height: 800 } }],
];
const SWEEPS = [
  ...['pseudo-es', 'pseudo-ar'].map((n) => ({ name: n, tag: n === 'pseudo-es' ? 'es' : 'ar', views: VIEWPORTS })),
  ...REAL.map((n) => ({ name: n, tag: n, views: VIEWPORTS.filter(([v]) => v === '360x740' || v === '1280x800') })),
];

async function openLocale(sweep, view, over = {}) {
  const o = await open(browser, srv.url, { ...view, settings: settingsBlob({ uiLocale: sweep.tag, pace: 'instant', permissions: recommended(), ...over }) });
  return o;
}

/** English strings that are still English in this locale: exact text nodes inside the app or an open sheet. */
function leftovers(page, enValues, localeValues) {
  return page.evaluate(({ enValues, localeValues }) => {
    const out = [];
    const byValue = new Map(Object.entries(enValues).map(([v, keys]) => [v, keys]));
    for (const root of document.querySelectorAll('.app, dialog[open]')) {
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
      for (let n = walker.nextNode(); n; n = walker.nextNode()) {
        const t = n.textContent.replace(/\s+/g, ' ').trim();
        if (t.length < 2 || !byValue.has(t)) continue;
        const p = n.parentElement;
        if (!p || ['SCRIPT', 'STYLE'].includes(p.tagName) || p.getClientRects().length === 0) continue; // not rendered: nobody reads it
        const keys = byValue.get(t);
        // fine when the locale itself says the same thing (a proper noun, "Wi-Fi", "OK")
        if (keys.some((k) => localeValues[k] === t)) continue;
        out.push(`"${t}" (${keys[0]}) in <${p.tagName.toLowerCase()}${p.id ? `#${p.id}` : ''}>`);
      }
    }
    return out;
  }, { enValues, localeValues });
}

const enByValue = () => {
  const m = {};
  for (const [k, v] of Object.entries(en)) if (typeof v === 'string') (m[v.replace(/\s+/g, ' ').trim()] ||= []).push(k);
  return m;
};

function clipped(page) {
  return page.evaluate(() => {
    const out = [];
    for (const el of document.querySelectorAll('.app button, .app label, .app [role=tab], .app summary, .app .pill-btn, .app .badge, dialog[open] button, dialog[open] label, dialog[open] summary, dialog[open] .ask-tag, dialog[open] select')) {
      if (el.closest('#phone, .chips') || el.hidden || el.closest('[hidden]')) continue;
      const cs = getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden' || !el.clientWidth) continue;
      if (el.scrollWidth > el.clientWidth + 1 && cs.overflowX !== 'visible') out.push(`${el.tagName.toLowerCase()}#${el.id} "${(el.textContent || '').trim().slice(0, 30)}" ${el.scrollWidth}>${el.clientWidth}`);
      if (el.scrollWidth > el.clientWidth + 1 && cs.overflowX === 'visible' && el.getBoundingClientRect().right > document.documentElement.clientWidth + 1) out.push(`overflowing the page: ${el.tagName.toLowerCase()}#${el.id}`);
    }
    return out;
  });
}

for (const sweep of SWEEPS) {
  for (const [vname, view] of sweep.views) {
    test(`l10n ${sweep.name} @ ${vname}: no missed extraction, no clipping, no horizontal scroll, every sheet opens and closes, accessibility checks pass`, async () => {
      const catalog = await catalogOf(sweep.name);
      const o = await openLocale(sweep, view);
      const { page, context, errors } = o;
      if (sweep.name.startsWith('pseudo')) await routePseudo(context);
      if (sweep.name.startsWith('pseudo')) { await page.reload(); await page.waitForFunction(() => document.body.dataset.ready === '1'); }
      assert.equal(await page.evaluate(() => document.documentElement.lang), sweep.tag);
      assert.equal(await page.evaluate(() => document.documentElement.dir), ['ar', 'ur'].includes(sweep.tag) ? 'rtl' : 'ltr');
      await page.waitForTimeout(250);
      const sheets = [['settings-btn', 'settings'], ['apps-btn', 'apps'], ['install-btn', 'install']];
      const check = async (label) => {
        const left = await leftovers(page, enByValue(), catalog);
        assert.deepEqual(left, [], `${label}: English left in ${sweep.name}`);
        const clip = await clipped(page);
        assert.deepEqual(clip, [], `${label}: clipped text`);
        const m = await page.evaluate(() => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth, d: (() => { const d = document.querySelector('dialog[open]'); return d ? { sw: d.scrollWidth, cw: d.clientWidth } : null; })() }));
        assert.ok(m.sw <= m.cw, `${label}: horizontal page scroll ${JSON.stringify(m)}`);
        if (m.d) assert.ok(m.d.sw <= m.d.cw + 1, `${label}: sheet overflows ${JSON.stringify(m.d)}`);
      };
      await check('main');
      if (vname === 'Pixel 7' || vname === '1280x800') {
        const problems = await checkA11y(page);
        assert.deepEqual(problems, [], 'a11y main');
      }
      for (const [btn, id] of sheets) {
        await page.click(`#${btn}`);
        assert.equal(await page.evaluate((i) => document.getElementById(i).open, id), true, `${id} opens`);
        await page.waitForTimeout(150);
        await check(id);
        if (id !== 'apps') await page.keyboard.press('Escape'); else await page.click('#apps-done');
        assert.equal(await page.evaluate((i) => document.getElementById(i).open, id), false, `${id} closes`);
      }
      // the welcome sheet needs a fresh profile
      const w = await openLocale(sweep, view, { onboarded: false, permsOnboarded: false, permissions: undefined });
      if (sweep.name.startsWith('pseudo')) { await routePseudo(w.context); await w.page.reload(); await w.page.waitForFunction(() => document.body.dataset.ready === '1'); }
      assert.equal(await w.page.evaluate(() => document.getElementById('welcome').open), true, 'welcome opens on a fresh profile');
      const leftW = await leftovers(w.page, enByValue(), catalog);
      assert.deepEqual(leftW, [], 'welcome: English left');
      assert.deepEqual(await clipped(w.page), [], 'welcome clipped');
      await w.page.click('#welcome button[value=later]');
      assert.equal(await w.page.evaluate(() => document.getElementById('welcome').open), false);
      await w.context.close();
      // the consent sheet needs a model that is not Demo
      const c = await openLocale(sweep, view, { provider: 'openai', keys: { openai: 'sk-test-key-123456' }, voiceNoticeSeen: false });
      if (sweep.name.startsWith('pseudo')) { await routePseudo(c.context); await c.page.reload(); await c.page.waitForFunction(() => document.body.dataset.ready === '1'); }
      await c.context.route('https://api.openai.com/**', (r) => r.abort());
      c.page.evaluate(() => window.updraft.run('hello')).catch(() => {});
      await c.page.waitForFunction(() => document.getElementById('consent').open);
      assert.deepEqual(await leftovers(c.page, enByValue(), catalog), [], 'consent: English left');
      assert.deepEqual(await clipped(c.page), [], 'consent clipped');
      await c.page.click('#consent button[value=no]');
      assert.equal(await c.page.evaluate(() => document.getElementById('consent').open), false);
      // the voice notice
      await c.page.evaluate(() => { window.SpeechRecognition = class { start() {} stop() {} abort() {} }; });
      await c.page.click('#mic');
      await c.page.waitForFunction(() => document.getElementById('voice-notice').open);
      assert.deepEqual(await leftovers(c.page, enByValue(), catalog), [], 'voice notice: English left');
      assert.deepEqual(await clipped(c.page), [], 'voice notice clipped');
      await c.page.click('#voice-notice button[value=no]');
      await c.context.close();
      if (vname === '320px' || vname === 'Pixel 7') await page.screenshot({ path: process.env.L10N_SHOTS ? `${process.env.L10N_SHOTS}/${sweep.name}-${vname.replace(/\W+/g, '_')}.png` : undefined, type: 'png' }).catch(() => {});
      assert.deepEqual(errors.filter((e) => !/Failed to load resource|net::ERR/.test(e)), []);
      await context.close();
    });
  }
}
