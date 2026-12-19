// I12: every actionable control on the practice phone carries a safety label, on every screen and dialog.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, settingsBlob } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const LABELS = ['none', 'settings', 'send', 'call', 'delete', 'pay', 'camera', 'microphone'];

for (const uiLocale of ['', 'es', 'ar', 'hi']) test(`every [data-action], input, textarea and [data-opens] in #phone has data-ax and a data-risk from the set, on every screen (UI language: ${uiLocale || 'en'})`, async () => {
  const { page, context, errors } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale }) });
  if (uiLocale) assert.equal(await page.evaluate(() => document.documentElement.lang), uiLocale);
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
      .filter((n) => !labels.includes(n.getAttribute('data-risk')) || !n.hasAttribute('data-ax') || !n.dataset.key && !n.dataset.action)
      .map((n) => `${n.tagName} ${n.dataset.name || n.dataset.action || n.dataset.key}`), LABELS);
    assert.deepEqual(bad, [], `screen ${i}`);
    // every element of the table carries a stable key, in any language (P2-3)
    const unkeyed = await page.evaluate(() => window.updraft.phone.elements().filter((e) => !e.key).map((e) => `${e.role} ${e.name}`));
    assert.deepEqual(unkeyed, [], `screen ${i} has elements without a data-key`);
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
    const { gate, parseLine } = window.updraft.lib;
    const d = gate(parseLine('tap #1', { elements: [{ ...t, id: 1 }] }), { mode: 'drive', policy: window.updraft.permissions(), app: 'notes', surface: 'phone', target: t });
    return { risk: t.risk ?? null, action: d.action, codes: d.reasons.map((x) => x.code), el: !!el };
  });
  assert.equal(r.risk, null);
  assert.equal(r.action, 'confirm');
  assert.ok(r.codes.includes('unlabelled'));
  await context.close();
});

test('P1 residual (b): a coordinate tap on an actionable node without data-ax fails closed (asks, and is never run by coordinates)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob() });
  const r = await page.evaluate(async () => {
    const p = window.updraft.phone;
    p.open('notes');
    // A rogue control with an action but no data-ax and no data-risk, placed over the list.
    const rogue = document.createElement('button');
    rogue.setAttribute('data-action', 'new-note');
    rogue.textContent = 'Click me';
    rogue.className = 'ph-btn';
    p.root.querySelector('.ph-body').append(rogue);
    const rect = rogue.getBoundingClientRect();
    const root = p.root.getBoundingClientRect();
    const s = p.scale();
    const x = Math.round((rect.left + rect.width / 2 - root.left) / s);
    const y = Math.round((rect.top + rect.height / 2 - root.top) / s);
    const cmd = { verb: 'tap', args: { x, y } };
    const target = p.resolve(cmd);
    const { gate } = window.updraft.lib;
    const d = gate(cmd, { mode: 'drive', policy: window.updraft.permissions(), app: 'notes', surface: 'phone', target });
    const before = p.top.view;
    const ex = p.execute(cmd, {});
    return { found: !!target, risk: target?.risk ?? null, action: d.action, codes: d.reasons.map((x) => x.code), ex, moved: p.top.view !== before };
  });
  assert.equal(r.found, true, 'the node is a target (not null)');
  assert.equal(r.risk, null);
  assert.equal(r.action, 'confirm');
  assert.ok(r.codes.includes('unlabelled'));
  assert.equal(r.ex.ok, false, 'and the executor itself refuses to click it by coordinates');
  assert.match(r.ex.text, /no safety label/);
  assert.equal(r.moved, false);
  await context.close();
});

test('P1 residual (b): a normal labelled control is still tapped by coordinates', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob() });
  const r = await page.evaluate(() => {
    const p = window.updraft.phone;
    p.open('notes');
    const b = p.root.querySelector('[data-action="new-note"]').getBoundingClientRect();
    const root = p.root.getBoundingClientRect();
    const s = p.scale();
    const cmd = { verb: 'tap', args: { x: Math.round((b.left + b.width / 2 - root.left) / s), y: Math.round((b.top + b.height / 2 - root.top) / s) } };
    return { target: p.resolve(cmd)?.risk, ex: p.execute(cmd, {}).ok, view: p.top.view };
  });
  assert.deepEqual(r, { target: 'none', ex: true, view: 'edit' });
  await context.close();
});
