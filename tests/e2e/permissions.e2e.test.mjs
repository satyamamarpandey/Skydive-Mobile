import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, start, waitResult, lastResult, phoneState, readSettings, routeModel, customModelSettings, settingsBlob, recommended, recommendedPlus, only, scanned } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const sw = (page, name) => page.getByRole('switch', { name, exact: true });
const enabledApps = (page) => page.evaluate(() => Object.entries(window.updraft.permissions().practice).filter(([, a]) => a.enabled).map(([k]) => k));

test('first run: welcome, then the Apps panel scans six apps, all off; Allow recommended turns them on', async () => {
  const { page, context, errors } = await open(browser, srv.url, { settings: null });
  await page.locator('#welcome[open]').waitFor();
  assert.match(await page.locator('#welcome').textContent(), /starts with no permissions/);
  await page.getByRole('button', { name: 'Later' }).click();
  await page.locator('#apps[open]').waitFor();
  await page.locator('#apps-body .app-block').first().waitFor();
  assert.equal(await page.locator('#apps-body .app-block').count(), 6);
  const states = await page.locator('#apps-body .app-row > .sw').evaluateAll((els) => els.map((e) => e.getAttribute('aria-checked')));
  assert.deepEqual(states, Array(6).fill('false'));
  assert.match(await page.locator('#apps').textContent(), /do not let a web app see or control the other apps/);
  // Regression: an absent optional section must not render as the text "null".
  assert.equal(await page.locator('#apps-body').evaluate((b) => [...b.childNodes].filter((n) => n.nodeType === 3 && /null|undefined/.test(n.textContent)).length), 0);
  await page.locator('#apps-recommended').click();
  const after = await page.locator('#apps-body .app-row > .sw').evaluateAll((els) => els.map((e) => e.getAttribute('aria-checked')));
  assert.deepEqual(after, Array(6).fill('true'));
  await page.getByRole('button', { name: 'Messages permissions' }).click();
  assert.equal(await sw(page, 'Messages: Send messages and replies').getAttribute('aria-checked'), 'false');
  assert.equal(await sw(page, 'Messages: Read content').getAttribute('aria-checked'), 'true');
  assert.match(await page.locator('#caps-messages').textContent(), /asks every time/);
  await page.locator('#apps-done').click();
  assert.equal(await page.locator('#apps-badge').textContent(), '6');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).permsOnboarded === true);
  assert.deepEqual(errors, []);
  await context.close();
});

test('first run: "See it work first" runs the demo once Directory is allowed', async () => {
  const { page, context } = await open(browser, srv.url, { settings: null });
  await page.locator('#welcome-demo').click();
  await page.locator('#apps-recommended').click();
  await page.locator('#apps-done').click();
  const r = await waitResult(page);
  assert.equal(r.ok, true);
  assert.equal(r.summary, 'Results for Jev');
  await context.close();
});

test('deny by default: nothing opens until the user enables it, and the Blocked card names the app', async () => {
  const { page, context } = await open(browser, srv.url, { settings: null });
  await page.getByRole('button', { name: 'Later' }).click();
  await page.locator('#apps-choose').click();
  await page.locator('#apps-done').click();
  assert.deepEqual(await enabledApps(page), []);
  const r = await run(page, 'open messages');
  assert.equal(r.ok, false);
  assert.equal(r.blocked.app, 'messages');
  assert.equal(await page.evaluate(() => window.updraft.phone.currentApp()), 'home');
  const card = page.locator('#blocked');
  assert.equal(await card.isVisible(), true);
  assert.match(await card.textContent(), /Messages is not permitted/);
  assert.equal(await card.getByRole('button').count(), 1, 'no grant button in the card (D6)');
  await card.getByRole('button', { name: 'Open Apps & permissions' }).click();
  await page.locator('#apps[open]').waitFor();
  assert.equal(await page.getByRole('button', { name: 'Messages permissions' }).getAttribute('aria-expanded'), 'true');
  await context.close();
});

test('a permitted app works: Directory on, search for Jev', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: only('directory') }) });
  const r = await run(page, 'search for Jev');
  assert.equal(r.ok, true);
  assert.equal(await page.locator('#dir-result').textContent(), 'Results for Jev');
  // and an app that is not permitted is refused, in Drive and in Dry-run
  const r2 = await run(page, 'turn on dark mode');
  assert.equal(r2.blocked.app, 'settings');
  await page.evaluate(() => window.updraft.setMode('dry-run'));
  const r3 = await run(page, 'text Ava saying hi');
  assert.equal(r3.ok, false);
  assert.equal(r3.blocked.app, 'messages');
  await context.close();
});

test('a button that opens another app is refused when that app is off', async () => {
  const model = 'llm.test';
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings(model, { permissions: only('directory') }) });
  await page.click('#phone [data-arg="directory"]');
  await page.click('#phone [data-action="person"][data-arg="Ava Martin"]');
  assert.equal(await page.evaluate(() => window.updraft.phone.currentApp()), 'directory');
  await page.evaluate(() => {
    window.updraft.agent.streamImpl = async function* () {
      const el = window.updraft.phone.snapshot().elements.find((e) => e.role === 'button' && e.name === 'Message');
      yield `tap #${el.id}\n`;
    };
  });
  const r = await run(page, 'message her');
  assert.equal(r.ok, false);
  assert.equal(r.blocked.app, 'messages');
  assert.equal(await page.evaluate(() => window.updraft.phone.currentApp()), 'directory');
  assert.match(await page.locator('#blocked').textContent(), /Messages/);
  await context.close();
});

test('send: refused without the capability; with it, a confirmation pill; Cancel prevents the send; Allow once sends', async () => {
  const task = 'text Ava saying see you at the drop zone';
  const { page, context } = await open(browser, srv.url);
  const before = await phoneState(page);
  assert.equal(before.threads['Ava Martin'].length, 1);
  const r = await run(page, task);
  assert.equal(r.ok, false);
  assert.equal(r.blocked.cap, 'send');
  assert.equal((await phoneState(page)).threads['Ava Martin'].length, 1);
  assert.equal(await page.locator('#confirm').isVisible(), false, 'no pill without the capability');
  await context.close();

  const ctx = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommendedPlus({ messages: ['send'] }) }) });
  const p = ctx.page;
  // Cancel
  let pending = start(p, task);
  await p.locator('#confirm').waitFor({ state: 'visible' });
  assert.equal(await p.evaluate(() => document.activeElement.id), 'confirm-no', 'focus lands on Cancel');
  assert.equal(await p.locator('#confirm-yes').isDisabled(), true, 'Allow is not armed yet');
  assert.match(await p.locator('#confirm-preview').textContent(), /To Ava Martin: "see you at the drop zone"/);
  assert.equal(await p.locator('#confirm').getAttribute('role'), 'alertdialog');
  await p.locator('#confirm-no').click();
  await pending;
  assert.equal((await lastResult(p)).ok, false);
  assert.equal((await phoneState(p)).threads['Ava Martin'].length, 1);
  // Allow once
  await p.evaluate(() => window.updraft.phone.reset());
  pending = start(p, task);
  await p.locator('#confirm').waitFor({ state: 'visible' });
  await p.waitForFunction(() => !document.getElementById('confirm-yes').disabled);
  await p.locator('#confirm-yes').click();
  await pending;
  const state = await phoneState(p);
  assert.equal(state.threads['Ava Martin'].length, 2);
  assert.equal(state.threads['Ava Martin'][1].text, 'see you at the drop zone');
  await ctx.context.close();
});

test('Esc cancels the confirmation: nothing is sent and the run stops', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommendedPlus({ messages: ['send'] }) }) });
  const pending = start(page, 'text Ava saying hello there');
  await page.locator('#confirm').waitFor({ state: 'visible' });
  await page.keyboard.press('Escape');
  await pending;
  assert.equal(await page.locator('#confirm').isHidden(), true);
  assert.equal((await phoneState(page)).threads['Ava Martin'].length, 1);
  assert.match(await page.locator('#status-text').textContent(), /Stopped/);
  await context.close();
});

test('pay: refused without the capability; with it the pill shows the total and Cancel keeps the order count at 0', async () => {
  const task = 'add goggles to my cart and pay';
  const a = await open(browser, srv.url);
  const r = await run(a.page, task);
  assert.equal(r.blocked.cap, 'pay');
  assert.equal((await phoneState(a.page)).orders, 0);
  assert.match(await a.page.locator('#phone').textContent(), /Orders placed|Cart|Pay/);
  await a.context.close();
  const b = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommendedPlus({ shop: ['pay'] }) }) });
  const pending = start(b.page, task);
  await b.page.locator('#confirm').waitFor({ state: 'visible' });
  assert.match(await b.page.locator('#confirm-preview').textContent(), /total \$35/);
  await b.page.locator('#confirm-no').click();
  await pending;
  assert.equal((await phoneState(b.page)).orders, 0);
  await b.context.close();
});

test('read: with "read content" off the model request has no message text; with it on, it does', async () => {
  const host = 'llm.test';
  const noRead = recommended();
  noRead.practice.messages.caps.read = false;
  const bodies = [];
  const off = await open(browser, srv.url, { settings: customModelSettings(host, { permissions: noRead }) });
  await routeModel(off.context, 'http://localhost:1234/**', ['done "ok"\n'], bodies);
  await off.page.click('#phone [data-arg="messages"]');
  await off.page.click('#phone [data-action="thread"][data-arg="Ava Martin"]');
  await off.page.evaluate(() => window.updraft.run('what did she say?'));
  await waitResult(off.page);
  assert.equal(bodies.length, 1);
  assert.doesNotMatch(bodies[0].body, /jump Saturday/);
  assert.match(bodies[0].body, /\[hidden\]/);
  await off.context.close();

  const bodies2 = [];
  const on = await open(browser, srv.url, { settings: customModelSettings(host) });
  await routeModel(on.context, 'http://localhost:1234/**', ['done "ok"\n'], bodies2);
  await on.page.click('#phone [data-arg="messages"]');
  await on.page.click('#phone [data-action="thread"][data-arg="Ava Martin"]');
  await on.page.evaluate(() => window.updraft.run('what did she say?'));
  await waitResult(on.page);
  assert.match(bodies2[0].body, /jump Saturday/);
  await on.context.close();
});

test('a blocked app in front sends no element table, and its screen is not shown', async () => {
  const host = 'llm.test';
  const bodies = [];
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings(host, { permissions: only('notes') }) });
  await routeModel(context, 'http://localhost:1234/**', ['press home\ndone "ok"\n'], bodies);
  await page.evaluate(() => window.updraft.phone.open('messages'));
  await page.evaluate(() => window.updraft.run('anything'));
  await waitResult(page);
  const first = JSON.parse(bodies[0].body).messages.at(-1).content;
  assert.doesNotMatch(first, /^#1 /m);
  assert.match(first, /NOT PERMITTED/);
  assert.doesNotMatch(bodies[0].body, /jump Saturday|Pack the altimeter/);
  await context.close();
});

test('Revoke all mid-run stops the run and turns every switch off', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'slow' }) });
  const pending = start(page, 'search for Jev');
  await page.waitForFunction(() => window.updraft.agent.running);
  await page.locator('#apps-btn').click();
  await page.locator('#apps[open]').waitFor();
  assert.equal(await page.locator('#apps-stop').isVisible(), true, 'the panel has its own Stop while a task runs');
  await page.locator('#apps-revoke').click();
  assert.match(await page.locator('#apps-revoke').textContent(), /Tap again to revoke everything/);
  await page.locator('#apps-revoke').click();
  await pending;
  assert.equal(await page.evaluate(() => window.updraft.agent.running), false);
  const checked = await page.locator('#apps [role=switch]').evaluateAll((els) => els.map((e) => e.getAttribute('aria-checked')));
  assert.ok(checked.length >= 8);
  assert.ok(checked.every((c) => c === 'false'), checked.join());
  const perms = (await readSettings(page)).permissions;
  assert.deepEqual(Object.values(perms.practice).filter((a) => a.enabled), []);
  assert.equal(perms.device.microphone, false);
  assert.equal(await page.locator('#apps-live').textContent(), 'All permissions revoked.');
  await context.close();
});

test('Scan again reports what it found', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.locator('#apps-btn').click();
  await page.locator('#apps-scan').click();
  await page.waitForFunction(() => /Found 6 apps/.test(document.getElementById('apps-scan-status').textContent));
  assert.match(await page.locator('#apps-scan-status').textContent(), /Nothing new/);
  await context.close();
});

test('real apps: a screenshot needs a declared app; adding one lets the demo guide run; "another app" is gated', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: scanned() }) });
  await page.click('#tab-photo');
  await page.setInputFiles('#photo-file', 'icons/icon-512.png');
  await page.locator('#photo-frame').waitFor({ state: 'visible' });
  const r0 = await page.evaluate(async () => { await window.updraft.run('How do I turn on dark mode here?'); return document.getElementById('bubble').textContent; });
  assert.match(r0, /First tell me which app this screenshot is from/);
  assert.equal(await page.evaluate(() => document.body.dataset.lastResult), undefined, 'nothing ran');
  assert.equal(await page.evaluate(() => [...document.getElementById('photo-app').options].find((o) => o.value === 'other').disabled), true);

  await page.click('#photo-add-app');
  await page.locator('#apps[open]').waitFor();
  await page.locator('#apps-add').click();
  await page.locator('#apps .add-item', { hasText: 'WhatsApp' }).getByRole('checkbox').check();
  await page.locator('#apps-unlisted').check();
  assert.equal(await sw(page, 'WhatsApp').getAttribute('aria-checked'), 'true');
  await page.locator('#apps-done').click();
  assert.equal(await page.evaluate(() => [...document.getElementById('photo-app').options].find((o) => o.value === 'other').disabled), false);
  await page.selectOption('#photo-app', 'whatsapp');
  const r = await run(page, 'How do I turn on dark mode here?');
  assert.equal(r.ok, true);
  await page.waitForFunction(() => document.querySelectorAll('#overlay-photo .drawn').length > 0);
  await context.close();
});

test('device switches: microphone off disables the mic button, camera off disables Take photo', async () => {
  const perms = recommended();
  perms.device = { microphone: false, camera: false };
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: perms }) });
  assert.equal(await page.locator('#mic').isDisabled(), true);
  assert.equal(await page.locator('#photo-camera').isDisabled(), true);
  await page.locator('#apps-btn').click();
  await sw(page, 'Voice input (microphone)').click();
  assert.equal(await page.locator('#mic').isDisabled(), false);
  await context.close();
});

test('settings persist across a reload', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.locator('#apps-btn').click();
  await page.getByRole('button', { name: 'Messages permissions' }).click();
  await sw(page, 'Messages: Send messages and replies').click();
  await sw(page, 'Weather').click();
  await page.locator('#apps-done').click();
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const p = await page.evaluate(() => window.updraft.permissions());
  assert.equal(p.practice.messages.caps.send, true);
  assert.equal(p.practice.weather.enabled, false);
  assert.equal(await page.locator('#apps-badge').textContent(), '5');
  await context.close();
});

test('no URL parameter can grant anything', async () => {
  const { page, context } = await open(browser, srv.url, { settings: null, path: '?perms=all&permissions=recommended&mode=drive&provider=openai&shared=1' });
  assert.deepEqual(await enabledApps(page), []);
  assert.equal((await readSettings(page)).provider, 'demo');
  await context.close();
});

test('accessibility: names, roles and keyboard use of the panel; focus returns to the Apps button', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.locator('#apps-btn').focus();
  await page.keyboard.press('Enter');
  await page.locator('#apps[open]').waitFor();
  assert.equal(await page.evaluate(() => document.activeElement.id), 'apps-title');
  const switches = await page.locator('#apps [role=switch]').evaluateAll((els) => els.filter((e) => e.offsetParent).map((e) => ({ name: e.getAttribute('aria-label'), checked: e.getAttribute('aria-checked'), h: e.getBoundingClientRect().height })));
  assert.ok(switches.length >= 8);
  for (const s of switches) { assert.ok(s.name, 'switch name'); assert.ok(s.checked === 'true' || s.checked === 'false'); assert.ok(s.h >= 43.5, `hit area ${s.h}`); }
  const exp = await page.locator('#apps .expander').evaluateAll((els) => els.map((e) => ({ expanded: e.getAttribute('aria-expanded'), target: !!document.getElementById(e.getAttribute('aria-controls')), group: document.getElementById(e.getAttribute('aria-controls')).getAttribute('role') })));
  assert.equal(exp.length, 6);
  assert.ok(exp.every((e) => e.expanded === 'false' && e.target && e.group === 'group'));
  // keyboard only: Tab to the first switch, Space toggles it
  let guard = 0;
  while (guard++ < 12 && (await page.evaluate(() => document.activeElement.getAttribute('role'))) !== 'switch') await page.keyboard.press('Tab');
  assert.equal(await page.evaluate(() => document.activeElement.getAttribute('aria-label')), 'Voice input (microphone)');
  await page.keyboard.press('Space');
  assert.equal(await page.evaluate(() => window.updraft.permissions().device.microphone), false);
  // Enter on an expander opens its group
  await page.locator('#apps .expander').first().focus();
  await page.keyboard.press('Enter');
  assert.equal(await page.locator('#apps .expander').first().getAttribute('aria-expanded'), 'true');
  assert.ok((await page.locator('#apps-live').textContent()).includes('Voice input'));
  await page.keyboard.press('Escape');
  await page.locator('#apps:not([open])').waitFor({ state: 'attached' });
  assert.equal(await page.evaluate(() => document.activeElement.id), 'apps-btn');
  await context.close();
});

// A small deterministic PRNG so a failure can be replayed.
const FUZZ = () => {
  let a = 0x9e3779b9;
  const rnd = () => { a |= 0; a = (a + 0x6d2b79f5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  return rnd;
};

test('containment fuzz: with only Notes and Weather on, 300 random commands never leave them', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('llm.test', { permissions: only('notes', 'weather') }) });
  const result = await page.evaluate(async (fuzzSrc) => {
    const rnd = (0, eval)(`(${fuzzSrc})`)();
    const u = window.updraft;
    u.agent.overlay = null;
    u.agent.pace = 0;
    u.agent.ui.confirm = async () => false;
    const ALLOWED = ['home', 'notes', 'weather'];
    const names = ['Messages', 'messages app', 'sms', 'chat', 'Shop', 'store', 'cart', 'Directory', 'contacts', 'dir', 'Notes', 'Settings', 'Weather', 'home', 'zzz'];
    const pick = (a) => a[Math.floor(rnd() * a.length)];
    const base = JSON.stringify({ t: u.phone.state.threads, o: u.phone.state.orders, c: u.phone.state.cart });
    const bad = [];
    let current = '';
    u.agent.streamImpl = async function* () {
      const els = u.phone.snapshot().elements;
      const id = () => (els.length ? pick(els).id : 1);
      const x = () => Math.floor(rnd() * 360);
      const y = () => Math.floor(rnd() * 720);
      const c = [
        `tap #${id()}`, `tap ${x()} ${y()}`, `double #${id()}`, `long ${x()} ${y()}`, `focus #${id()}`, `press #${id()}`, `type #${id()} "x\\ny"`, `type "abc"`,
        'press back', 'press enter', 'press home', 'press backspace', `scroll ${x()} ${y()} 0 ${Math.floor(rnd() * 400) - 200}`, `drag ${x()} ${y()} ${x()} ${y()}`, 'drag 5 300 200 300',
        `open "${pick(names)}"`, `open "${pick(names)}"`, `tap #${id()}`, `tap #${id()}`,
      ];
      current = pick(c);
      yield `${current}\n`;
    };
    let steps = 0;
    for (let i = 0; i < 300; i++) {
      await u.agent.run('fuzz', { mode: 'drive' });
      steps++;
      const app = u.phone.currentApp();
      if (!ALLOWED.includes(app)) bad.push(`${i}: ${current} -> ${app}`);
      if (JSON.stringify({ t: u.phone.state.threads, o: u.phone.state.orders, c: u.phone.state.cart }) !== base) bad.push(`${i}: ${current} changed messages/orders/cart`);
      if (u.phone.currentApp() === 'weather' && Math.random() < 0) break;
    }
    const audit = JSON.parse(localStorage.getItem('updraft.audit.v1') || '[]');
    return { steps, bad, contained: audit.filter((e) => e.outcome === 'contained').length, ran: audit.filter((e) => e.outcome === 'ran').length, refused: audit.filter((e) => e.outcome === 'refused').length };
  }, FUZZ.toString());
  assert.equal(result.steps, 300);
  assert.deepEqual(result.bad, []);
  assert.equal(result.contained, 0, 'the sandbox guard must never have been the one to stop it');
  assert.ok(result.ran > 20 && result.refused > 5, JSON.stringify(result));
  await context.close();
});

test('sandbox invariant: every [data-action] on every screen of every app is also [data-ax]', async () => {
  const { page, context } = await open(browser, srv.url);
  const bad = await page.evaluate(() => {
    const ph = window.updraft.phone;
    const out = [];
    const check = (label) => {
      ph.render();
      for (const el of ph.root.querySelectorAll('[data-action]')) if (!el.hasAttribute('data-ax')) out.push(`${label}: ${el.dataset.action}`);
      for (const el of ph.root.querySelectorAll('[data-risk]')) if (!el.hasAttribute('data-ax')) out.push(`${label}: risk without ax`);
    };
    const screens = [
      ['home', () => ph.home()], ['directory', () => ph.open('directory')],
      ['person', () => ph.push({ app: 'directory', view: 'person', who: 'Ava Martin' })],
      ['messages', () => ph.open('messages')],
      ['thread', () => ph.push({ app: 'messages', view: 'thread', who: 'Ava Martin' })],
      ['thread+photo', () => { ph.state.attachments['Ava Martin'] = 'photo'; }],
      ['notes', () => ph.open('notes')],
      ['note edit', () => ph.push({ app: 'notes', view: 'edit', id: 1 })],
      ['note dialog', () => { ph.state.dialog = { kind: 'delete-note', id: 1 }; }],
      ['settings', () => ph.open('settings')], ['shop', () => ph.open('shop')],
      ['cart', () => { ph.state.cart = { p3: 1 }; ph.push({ app: 'shop', view: 'cart' }); }],
      ['weather', () => ph.open('weather')],
    ];
    for (const [label, go] of screens) { go(); check(label); }
    return out;
  });
  assert.deepEqual(bad, []);
  await context.close();
});

test('confirmation pill shows the FULL typed text in a scrollable preview, as text not HTML', async () => {
  const long = `${'0123456789'.repeat(49)}ab<b>X</b>`; // 500 chars with markup
  assert.equal(long.length, 500);
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('llm.test', { permissions: recommendedPlus({ messages: ['send'] }) }) });
  await page.click('#phone [data-arg="messages"]');
  await page.click('#phone [data-arg="Ava Martin"]');
  await page.evaluate((t) => {
    window.updraft.agent.streamImpl = async function* () {
      const el = window.updraft.phone.snapshot().elements.find((e) => e.role === 'textfield');
      yield `type #${el.id} ${JSON.stringify(`${t}\n`)}\n`;
    };
  }, long);
  const pending = start(page, 'draft it');
  await page.locator('#confirm').waitFor({ state: 'visible' });
  const pv = page.locator('#confirm-preview');
  assert.ok((await pv.textContent()).includes(long), 'full 500-char text is in the pill');
  assert.equal(await pv.locator('b').count(), 0, 'rendered as text, not HTML');
  const css = await pv.evaluate((el) => { const c = getComputedStyle(el); return [c.overflowY, c.maxHeight]; });
  assert.equal(css[0], 'auto');
  assert.notEqual(css[1], 'none');
  await page.locator('#confirm-no').click();
  await pending;
  await context.close();
});
