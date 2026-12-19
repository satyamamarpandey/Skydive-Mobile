import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  defaultPermissions, normalizePermissions, reconcile, setApp, setCap, applyRecommended, revokeAll, appEnabled, can, canGuide, allowAll,
  addRealApp, removeRealApp, setRealApp, setRealCap, setDevice, setAllowUnlisted, viewScreen, accessSummary,
} from '../../js/permissions.js';
import { PRACTICE_IDS, APP_CAPS, DEFAULT_ON } from '../../js/apps.js';

const scanned = () => reconcile(defaultPermissions(), PRACTICE_IDS);

test('defaults: nothing enabled, nothing allowed', () => {
  const p = defaultPermissions();
  for (const id of PRACTICE_IDS) {
    assert.equal(appEnabled(p, id), false);
    for (const c of APP_CAPS[id]) assert.equal(can(p, id, c), false);
  }
  assert.equal(canGuide(p, 'whatsapp'), false);
  assert.equal(canGuide(p, 'other'), false);
});

test('reconcile: first scan adds six disabled apps; later scans add new ones as New and drop missing ones', () => {
  const p = scanned();
  assert.equal(Object.keys(p.practice).length, 6);
  for (const id of PRACTICE_IDS) { assert.equal(p.practice[id].enabled, false); assert.equal(p.practice[id].isNew, false); }
  assert.ok(p.scannedAt);
  const fewer = reconcile(p, PRACTICE_IDS.filter((i) => i !== 'weather'));
  assert.equal(fewer.practice.weather, undefined);
  const again = reconcile(fewer, PRACTICE_IDS);
  assert.equal(again.practice.weather.enabled, false);
  assert.equal(again.practice.weather.isNew, true);
  assert.ok(again.rev > p.rev);
});

test('setApp grants only the defaults; disabling clears everything (D3)', () => {
  let p = setApp(scanned(), 'messages', true);
  assert.deepEqual(Object.keys(p.practice.messages.caps).filter((c) => p.practice.messages.caps[c]).sort(), [...DEFAULT_ON.messages].sort());
  p = setCap(p, 'messages', 'send', true);
  assert.equal(can(p, 'messages', 'send'), true);
  p = setApp(setApp(p, 'messages', false), 'messages', true);
  assert.equal(can(p, 'messages', 'send'), false);
  assert.equal(can(p, 'messages', 'read'), true);
});

test('setCap ignores disabled apps and capabilities the app does not offer', () => {
  const p = scanned();
  assert.deepEqual(setCap(p, 'messages', 'read', true), p);
  const q = setApp(p, 'notes', true);
  assert.deepEqual(setCap(q, 'notes', 'pay', true), q);
  assert.equal(can(q, 'notes', 'pay'), false);
});

test('applyRecommended: six apps on, no high-risk capability on', () => {
  const p = applyRecommended(defaultPermissions());
  for (const id of PRACTICE_IDS) assert.equal(appEnabled(p, id), true, id);
  for (const [id, caps] of Object.entries(APP_CAPS)) for (const c of caps) {
    assert.equal(can(p, id, c), DEFAULT_ON[id].includes(c), `${id}.${c}`);
  }
  for (const c of ['send', 'call', 'delete', 'pay', 'camera', 'microphone']) {
    for (const id of PRACTICE_IDS) assert.equal(can(p, id, c), false);
  }
});

test('revokeAll: nothing enabled, device off, real list kept but disabled, rev up', () => {
  let p = applyRecommended(defaultPermissions());
  p = addRealApp(p, 'WhatsApp', 'whatsapp');
  p = setAllowUnlisted(p, true);
  const r = revokeAll(p);
  for (const id of PRACTICE_IDS) assert.equal(appEnabled(r, id), false);
  assert.equal(r.device.microphone, false);
  assert.equal(r.device.camera, false);
  assert.equal(r.allowUnlisted, false);
  assert.ok(r.real.whatsapp);
  assert.equal(r.real.whatsapp.enabled, false);
  assert.equal(r.real.whatsapp.caps.speak, false);
  assert.ok(r.rev > p.rev);
});

test('normalizePermissions survives hostile input', () => {
  const hostile = JSON.parse(`{"practice": {"__proto__": {"enabled": true}, "evil": {"enabled": true}, "messages": {"enabled": "yes", "caps": {"send": 1}}, "notes": {"enabled": true, "caps": {"delete": true, "pay": true}}},
    "real": {"<x>": {"name": "bad"}, "__proto__": {"name": "x"}, "ok-app": {"name": ${JSON.stringify('a\u0000b'.repeat(50))}, "enabled": true, "caps": {"speak": true}}}, "rev": -5, "device": {"microphone": "no"}}`);
  const p = normalizePermissions(hostile);
  assert.deepEqual(Object.keys(p.practice).sort(), ['messages', 'notes']);
  assert.equal(p.practice.messages.enabled, false);
  assert.equal(p.practice.messages.caps.send, false);
  assert.equal(p.practice.notes.caps.pay, undefined);
  assert.equal(p.practice.notes.caps.delete, true);
  assert.equal({}.enabled, undefined);
  assert.deepEqual(Object.keys(p.real), ['ok-app']);
  assert.ok(p.real['ok-app'].name.length <= 40);
  assert.doesNotMatch(p.real['ok-app'].name, /[\u0000-\u001f]/);
  assert.equal(p.rev, 0);
  assert.equal(p.device.microphone, true);
  for (const bad of [null, undefined, 5, 'x', [], { practice: 7, real: [] }]) assert.doesNotThrow(() => normalizePermissions(bad));
});

test('real apps: add, collide, toggle, speak, remove, cap at 60', () => {
  let p = defaultPermissions();
  p = addRealApp(p, 'My Notes App');
  p = addRealApp(p, 'My Notes App');
  assert.deepEqual(Object.keys(p.real), ['my-notes-app', 'my-notes-app-2']);
  p = addRealApp(p, 'My bank', 'my-bank');
  assert.equal(p.real['my-bank'].caps.speak, false); // sensitive entries default to silent
  p = setRealApp(p, 'my-notes-app', false);
  assert.equal(canGuide(p, 'my-notes-app'), false);
  assert.equal(setRealCap(p, 'my-notes-app', 'speak', true).real['my-notes-app'].caps.speak, false);
  p = setRealApp(p, 'my-notes-app', true);
  assert.equal(canGuide(p, 'my-notes-app'), true);
  p = removeRealApp(p, 'my-notes-app');
  assert.equal(p.real['my-notes-app'], undefined);
  let big = defaultPermissions();
  for (let i = 0; i < 80; i++) big = addRealApp(big, `App number ${i}`);
  assert.equal(Object.keys(big.real).length, 60);
  assert.equal(setDevice(p, 'microphone', false).device.microphone, false);
  assert.equal(canGuide(setAllowUnlisted(p, true), 'other'), true);
});

const raw = (appId, extra = {}) => ({
  kind: 'phone', width: 360, height: 720, app: 'x', appId,
  elements: [
    { id: 1, role: 'app', name: 'Messages', opens: 'messages', app: 'home' },
    { id: 2, role: 'app', name: 'Shop', opens: 'shop', app: 'home' },
    { id: 3, role: 'text', name: 'Ava: secret words', sens: true, value: 'v', app: appId },
    { id: 4, role: 'button', name: 'Send', app: appId },
  ],
  ...extra,
});

test('viewScreen: blocked front app, home filtering, read off, read on', () => {
  const none = defaultPermissions();
  const b = viewScreen(raw('messages'), none);
  assert.equal(b.blocked, true);
  assert.equal(b.elements.length, 0);

  const some = setApp(scanned(), 'messages', true);
  const home = viewScreen(raw('home'), some);
  assert.deepEqual(home.elements.map((e) => e.id), [1, 3, 4]); // icon 2 (Shop, off) is dropped; ids are not renumbered

  let readOff = setCap(some, 'messages', 'read', false);
  const v = viewScreen(raw('messages'), readOff);
  assert.equal(v.redacted, true);
  assert.equal(v.elements[2].name, '[hidden]');
  assert.equal(v.elements[2].value, undefined);
  assert.equal(v.elements[2].hidden, true);
  assert.equal(v.elements[3].name, 'Send');
  assert.doesNotMatch(JSON.stringify(v), /secret words/);

  const r = raw('messages');
  const on = viewScreen(r, some);
  assert.deepEqual(on.elements, r.elements);
  assert.deepEqual(viewScreen({ kind: 'photo', width: 1, height: 2 }, none), { kind: 'photo', width: 1, height: 2 });
});

test('viewScreen copies elements and keeps the node reference', () => {
  const node = { tag: 'x' };
  const r = raw('messages');
  Object.defineProperty(r.elements[3], 'node', { value: node, enumerable: false });
  const v = viewScreen(r, setApp(scanned(), 'messages', true));
  assert.notEqual(v.elements[3], r.elements[3]);
  assert.equal(v.elements[3].node, node);
});

test('accessSummary lists allowed and not permitted apps', () => {
  const p = setApp(setApp(scanned(), 'directory', true), 'notes', true);
  const t = accessSummary(p);
  assert.match(t, /Apps you may use: Directory \(read content, tap, type and scroll\), Notes/);
  assert.match(t, /Not permitted, do not open or use: Messages, Settings, Shop, Weather\./);
  assert.match(t, /done "blocked"/);
  assert.match(accessSummary(defaultPermissions()), /Apps you may use: none/);
  assert.equal(can(allowAll(), 'shop', 'pay'), true);
});
