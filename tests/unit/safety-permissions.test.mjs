import { test } from 'node:test';
import assert from 'node:assert/strict';
import { gate, describe } from '../../js/safety.js';
import { parseLine } from '../../js/commands.js';
import { defaultPermissions, reconcile, setApp, setCap, applyRecommended } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';

const base = () => reconcile(defaultPermissions(), PRACTICE_IDS);
const on = (p, ...ids) => ids.reduce((q, id) => setApp(q, id, true), p);
const cap = (p, id, ...caps) => caps.reduce((q, c) => setCap(q, id, c, true), p);
const L = (s, els = []) => parseLine(s, { elements: els });
const T = (o) => ({ id: 1, role: 'button', name: 'Thing', x: 0, y: 0, w: 5, h: 5, ...o });
const g = (line, ctx, els) => gate(L(line, els), { mode: 'drive', ...ctx });

test('E1/E2: going home and opening the home screen need nothing', () => {
  const policy = defaultPermissions();
  for (const l of ['press home', 'open "home"', 'open "Home screen"', 'open "nonexistent"']) {
    assert.equal(g(l, { policy, app: 'messages' }).action, 'run', l);
  }
  assert.equal(g('tap #1', { policy, app: 'messages', target: T({ system: 'home' }) }, [T()]).action, 'run');
});

test('E3: opening an app needs it enabled, whatever alias is used', () => {
  const policy = on(base(), 'notes');
  for (const l of ['open "Messages"', 'open "sms"', 'open "Messages app"', 'open "chat"']) {
    const d = g(l, { policy, app: 'home' });
    assert.equal(d.action, 'refuse', l);
    assert.equal(d.code, 'perm:app');
    assert.equal(d.app, 'messages');
    assert.match(d.reason, /Messages is not permitted/);
  }
  assert.equal(g('open "Notes"', { policy, app: 'home' }).action, 'run');
  assert.equal(g('open "Notes"', { policy, app: 'messages' }).action, 'run');
});

test('E5: tapping something that opens an app needs that app', () => {
  const els = [T({ role: 'app', name: 'Shop' })];
  let d = g('tap #1', { policy: on(base(), 'directory'), app: 'home', target: T({ opens: 'shop' }) }, els);
  assert.equal(d.code, 'perm:app');
  assert.equal(d.app, 'shop');
  d = g('tap #1', { policy: on(base(), 'directory'), app: 'directory', target: T({ opens: 'messages' }) }, els);
  assert.equal(d.code, 'perm:app');
  assert.equal(d.app, 'messages');
  assert.equal(g('tap #1', { policy: on(base(), 'shop'), app: 'home', target: T({ opens: 'shop' }) }, els).action, 'run');
});

const ACTING = ['tap #1', 'type #1 "x"', 'scroll 1 1 0 10', 'drag 1 1 2 2', 'press back', 'press enter', 'focus #1', 'double #1', 'long #1'];

test('E6: any acting verb in an app that is not enabled is refused; home stays allowed', () => {
  const policy = on(base(), 'notes');
  for (const l of ACTING) {
    const d = g(l, { policy, app: 'messages', target: T() }, [T()]);
    assert.equal(d.action, 'refuse', l);
    assert.equal(d.code, 'perm:app', l);
  }
  assert.equal(g('press home', { policy, app: 'messages' }).action, 'run');
});

test('E7: an enabled app without "act" refuses the same verbs', () => {
  const policy = setCap(on(base(), 'notes'), 'notes', 'act', false);
  for (const l of ACTING) {
    const d = g(l, { policy, app: 'notes', target: T() }, [T()]);
    assert.equal(d.code, 'perm:act', l);
  }
});

// risk, capability, element role for each structural label
const PAIRS = [
  ['send', 'messages', 'send'], ['call', 'directory', 'call'], ['delete', 'notes', 'delete'], ['pay', 'shop', 'pay'],
  ['camera', 'messages', 'camera'], ['microphone', 'messages', 'microphone'],
];

test('E8-E12: structural high-risk targets need the capability, then still confirm', () => {
  for (const [risk, app, c] of PAIRS) {
    const target = T({ risk, name: 'Whatever', preview: 'p' });
    const without = on(base(), app);
    const d = g('tap #1', { policy: without, app, target }, [target]);
    assert.equal(d.action, 'refuse', risk);
    assert.equal(d.code, `perm:${c}`, risk);
    const withCap = cap(without, app, c);
    assert.equal(g('tap #1', { policy: withCap, app, target }, [target]).action, 'confirm', risk);
    assert.equal(g('press #1', { policy: withCap, app, target }, [target]).action, 'confirm', risk);
  }
});

test('E8: Enter in a sending field and a line break typed into it are send actions', () => {
  const field = T({ role: 'textfield', name: 'Message', enterRisk: 'send' });
  const p0 = on(base(), 'messages');
  assert.equal(g('press enter', { policy: p0, app: 'messages', focused: field }).code, 'perm:send');
  assert.equal(g('type #1 "hi\\nthere"', { policy: p0, app: 'messages', target: field }, [field]).code, 'perm:send');
  const p1 = cap(p0, 'messages', 'send');
  assert.equal(g('press enter', { policy: p1, app: 'messages', focused: field }).action, 'confirm');
  assert.equal(g('type #1 "hi\\nthere"', { policy: p1, app: 'messages', target: field }, [field]).action, 'confirm');
  assert.equal(g('type #1 "hi"', { policy: p0, app: 'messages', target: field }, [field]).action, 'run');
});

test('E13: settings switches need "settings" and then just run', () => {
  const target = T({ role: 'switch', name: 'Wi-Fi', risk: 'settings' });
  const p = setCap(on(base(), 'settings'), 'settings', 'settings', false);
  assert.equal(g('tap #1', { policy: p, app: 'settings', target }, [target]).code, 'perm:settings');
  assert.equal(g('tap #1', { policy: on(base(), 'settings'), app: 'settings', target }, [target]).action, 'run');
});

test('E14: the word fallback applies when there is no structural label', () => {
  const pay = T({ name: 'Pay now' });
  assert.equal(g('tap #1', { policy: on(base(), 'shop'), app: 'shop', target: pay }, [pay]).code, 'perm:pay');
  assert.equal(g('tap #1', { policy: cap(on(base(), 'shop'), 'shop', 'pay'), app: 'shop', target: pay }, [pay]).action, 'confirm');
  const del = T({ name: 'Delete' });
  assert.equal(g('tap #1', { policy: on(base(), 'weather'), app: 'weather', target: del }, [del]).action, 'confirm', 'Weather offers no delete: confirm only');
  const cred = T({ name: 'Sign in' });
  assert.equal(g('tap #1', { policy: on(base(), 'weather'), app: 'weather', target: cred }, [cred]).action, 'confirm');
  const secure = T({ role: 'textfield', name: 'Code', secure: true });
  assert.equal(g('type #1 "1234"', { policy: on(base(), 'weather'), app: 'weather', target: secure }, [secure]).action, 'confirm');
});

test('risk none: a structurally harmless button named Delete just runs', () => {
  const t = T({ name: 'Delete', risk: 'none' });
  assert.equal(g('tap #1', { policy: on(base(), 'notes'), app: 'notes', target: t }, [t]).action, 'run');
});

test('fallback hardening: look-alike letters, zero-width characters, tricky back-outs', () => {
  const policy = cap(on(base(), 'messages'), 'messages', 'send');
  for (const name of ['Ｓｅｎｄ', 'Se\u200bnd', 'S\u00adend', 'SEND']) {
    const t = T({ name });
    assert.equal(g('tap #1', { policy, app: 'messages', target: t }, [t]).action, 'confirm', JSON.stringify(name));
    assert.equal(g('tap #1', { policy: on(base(), 'messages'), app: 'messages', target: t }, [t]).code, 'perm:send', JSON.stringify(name));
  }
  for (const name of ['Keep going and pay', 'Cancel and delete everything', "Don't wait, delete all"]) {
    const t = T({ name });
    assert.notEqual(g('tap #1', { policy: applyRecommended(base()), app: 'shop', target: t }, [t]).action, 'run', name);
  }
  for (const name of ['Cancel', 'Back', 'Keep editing', "Don't save", 'Close']) {
    const t = T({ name });
    assert.equal(g('tap #1', { policy, app: 'messages', target: t }, [t]).action, 'run', name);
  }
  const call = T({ name: 'Call back' });
  assert.equal(g('tap #1', { policy: on(base(), 'directory'), app: 'directory', target: call }, [call]).code, 'perm:call');
});

test('dry-run: permitted steps are simulated, refused steps are still refused', () => {
  const policy = on(base(), 'notes');
  const safe = T({ name: 'Save' });
  assert.equal(g('tap #1', { policy, app: 'notes', target: safe, mode: 'dry-run' }, [safe]).action, 'simulate');
  assert.equal(g('open "Shop"', { policy, app: 'home', mode: 'dry-run' }).action, 'refuse');
  const risky = T({ name: 'Delete', risk: 'delete' });
  const d = g('tap #1', { policy: cap(policy, 'notes', 'delete'), app: 'notes', target: risky, mode: 'dry-run' }, [risky]);
  assert.equal(d.action, 'simulate');
  assert.match(d.reason, /would ask first/);
});

test('fails closed: no policy, no app, no permission', () => {
  assert.equal(gate(L('tap 1 1'), { mode: 'drive' }).code, 'perm:policy');
  assert.equal(gate(L('tap 1 1'), { mode: 'drive', policy: 'yes' }).code, 'perm:policy');
  assert.equal(gate(L('tap 1 1'), { mode: 'drive', policy: base() }).code, 'perm:policy', 'no front app known');
  assert.equal(gate(L('press home'), { mode: 'drive' }).code, 'perm:policy');
  assert.equal(gate(L('say "hi"'), { mode: 'drive' }).action, 'run');
});

test('guide mode refuses acting verbs whatever the permissions say', () => {
  const policy = applyRecommended(base());
  for (const l of ACTING) {
    const d = g(l, { policy, app: 'notes', mode: 'guide', target: T() }, [T()]);
    assert.equal(d.action, 'refuse', l);
    assert.equal(d.code, 'mode:guide');
  }
  assert.equal(g('point #1 "x"', { policy: defaultPermissions(), mode: 'guide' }, [T()]).action, 'run');
});

test('describe uses the live target for coordinate taps', () => {
  assert.equal(describe(L('tap 300 680'), T({ name: 'Send' })), 'Tap button "Send"');
  assert.equal(describe(L('tap 300 680')), 'Tap at 300, 680');
  assert.equal(describe(L('type "hello"'), T({ role: 'textfield', name: 'Message' })), 'Type "hello" into textfield "Message"');
});
