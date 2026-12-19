// I12: every actionable control on the practice phone carries a safety label, on every screen and dialog.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, settingsBlob } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const LABELS = ['none', 'settings', 'send', 'call', 'delete', 'pay', 'camera', 'microphone'];

test('every [data-action], input, textarea and [data-opens] in #phone has a data-risk from the set, on every screen', async () => {
  const { page, context, errors } = await open(browser, srv.url, { settings: settingsBlob() });
  const screens = [
    () => window.updraft.phone.home(),
    () => window.updraft.phone.open('directory'),
    () => { const p = window.updraft.phone; p.state.directory.results = null; p.push({ app: 'directory', view: 'person', who: 'Ava Martin' }); },
    () => { const p = window.updraft.phone; p.open('directory'); p.state.directory.query = 'a'; p._action('search', null); },
    () => window.updraft.phone.open('messages'),
    () => { const p = window.updraft.phone; p.open('messages'); p.push({ app: 'messages', view: 'thread', who: 'Ava Martin' }); },
    () => { const p = window.updraft.phone; p.open('messages'); p.push({ app: 'messages', view: 'thread', who: 'Ava Martin' }); p.state.attachments['Ava Martin'] = 'photo'; p.render(); },
    () => window.updraft.phone.open('notes'),
    () => { const p = window.updraft.phone; p.open('notes'); p._action('new-note', null); },
    () => { const p = window.updraft.phone; p.open('notes'); p._action('edit-note', { dataset: { arg: '1' } }); },
    () => { const p = window.updraft.phone; p.open('notes'); p._action('edit-note', { dataset: { arg: '1' } }); p._action('ask-delete-note', null); },
    () => window.updraft.phone.open('settings'),
    () => window.updraft.phone.open('shop'),
    () => { const p = window.updraft.phone; p.open('shop'); p.state.cart = { p1: 1, p3: 2 }; p.push({ app: 'shop', view: 'cart' }); },
    () => { const p = window.updraft.phone; p.open('shop'); p.state.cart = {}; p.push({ app: 'shop', view: 'cart' }); },
    () => window.updraft.phone.open('weather'),
  ];
  let checked = 0;
  for (const [i, go] of screens.entries()) {
    await page.evaluate(go);
    const bad = await page.evaluate((labels) => [...document.querySelectorAll('#phone [data-action], #phone input, #phone textarea, #phone [data-opens]')]
      .filter((n) => !labels.includes(n.getAttribute('data-risk')))
      .map((n) => `${n.tagName} ${n.dataset.name || n.dataset.action || n.dataset.key}`), LABELS);
    assert.deepEqual(bad, [], `screen ${i}`);
    checked += await page.locator('#phone [data-action], #phone input, #phone textarea, #phone [data-opens]').count();
  }
  assert.ok(checked > 60, `checked ${checked} controls`);
  assert.deepEqual(errors, []);
  await context.close();
});

test('the live target of an actionable control is never unlabelled; text rows are labelled none', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob() });
  const out = await page.evaluate(() => {
    const p = window.updraft.phone;
    const res = [];
    for (const open of ['home', 'directory', 'messages', 'notes', 'settings', 'shop', 'weather']) {
      if (open === 'home') p.home(); else p.open(open);
      for (const e of p.elements()) res.push({ name: e.name, role: e.role, risk: e.risk });
    }
    return res;
  });
  assert.ok(out.length > 40);
  assert.ok(out.every((e) => typeof e.risk === 'string' && e.risk.length > 0), JSON.stringify(out.filter((e) => !e.risk)));
  await context.close();
});

test('the unlabelled rule is live: an actionable control without data-risk asks, even if harmless', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob() });
  const r = await page.evaluate(async () => {
    const p = window.updraft.phone;
    p.open('notes');
    const btn = p.root.querySelector('[data-action="new-note"]');
    btn.removeAttribute('data-risk');
    const el = p.elementAt(0, 0);
    const t = p._target(btn, p.root.getBoundingClientRect(), p.scale());
    const { gate } = await import('/js/safety.js');
    const { parseLine } = await import('/js/commands.js');
    const d = gate(parseLine('tap #1', { elements: [{ ...t, id: 1 }] }), { mode: 'drive', policy: window.updraft.permissions(), app: 'notes', surface: 'phone', target: t });
    return { risk: t.risk ?? null, action: d.action, codes: d.reasons.map((x) => x.code), el: !!el };
  });
  assert.equal(r.risk, null);
  assert.equal(r.action, 'confirm');
  assert.ok(r.codes.includes('unlabelled'));
  await context.close();
});
