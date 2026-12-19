// P3-6 spoken replies sentence by sentence with barge-in, P3-7 background notification, P3-9 local performance log.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Speaker, Voice, _resetVoices } from '../../js/voice.js';
import { maySpeak, defaultPermissions, reconcile, addRealApp, setRealApp, setRealCap } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';
import { createNotifier, notifySupported, TAG } from '../../js/notify.js';
import { createPerfLog, cleanEntry, PERF_MAX } from '../../js/perflog.js';
import { memoryStorage } from './helpers.mjs';

class Utter { constructor(text) { this.text = text; } }
const v = (name, lang) => ({ name, lang, localService: true });
function synthWith(voices) {
  const s = { spoken: [], cancelled: 0, speaking: false, getVoices: () => voices, addEventListener() {}, cancel() { this.cancelled++; this.spoken.length = 0; this.speaking = false; }, speak(u) { this.spoken.push(u); this.speaking = true; } };
  return s;
}
const speakerFor = (synth, o = {}) => new Speaker({ synth, Utterance: Utter, voices: [v('Alex', 'en-US')], lang: () => 'en-US', rate: () => 1, listening: () => false, ...o });

test('Speaker: sentences of each enqueue are spoken in order, across several enqueues', async () => {
  _resetVoices();
  const synth = synthWith();
  const sp = speakerFor(synth);
  const a = sp.enqueue('First one. Second one.');
  const b = sp.enqueue('Third.');
  const c = sp.enqueue('Fourth sentence! Fifth?');
  assert.deepEqual((await Promise.all([a, b, c])).map((r) => r.spoken), [true, true, true]);
  assert.deepEqual(synth.spoken.map((u) => u.text), ['First one.', 'Second one.', 'Third.', 'Fourth sentence!', 'Fifth?']);
  assert.ok(synth.spoken.every((u) => u.rate === 1 && u.lang === 'en-US'));
});

test('Speaker.cancel() leaves nothing speaking and drops what was queued behind slow voice loading', async () => {
  const synth = synthWith();
  let release;
  const slow = new Promise((r) => { release = r; });
  const sp = new Speaker({ synth, Utterance: Utter, lang: () => 'en-US', listening: () => false, voices: undefined });
  // a synth whose voices arrive late: enqueue, cancel, then the voices arrive
  const late = { ...synth, getVoices: () => [], addEventListener: (n, f) => { if (n === 'voiceschanged') slow.then(f); } };
  const sp2 = new Speaker({ synth: late, Utterance: Utter, voices: undefined, lang: () => 'en-US', listening: () => false });
  const p = sp2.enqueue('Late sentence.');
  sp2.cancel();
  release();
  const r = await Promise.race([p, new Promise((res) => setTimeout(() => res({ timeout: true }), 1200))]);
  assert.equal(synth.spoken.length, 0);
  assert.ok(r.spoken === false);
  void sp;
  // a plain cancel clears the voice
  const s2 = synthWith();
  const sp3 = speakerFor(s2);
  await sp3.enqueue('One. Two. Three.');
  assert.equal(s2.spoken.length, 3);
  sp3.cancel();
  assert.equal(s2.speaking, false);
  assert.equal(s2.spoken.length, 0);
  assert.ok(s2.cancelled >= 1);
  // after a cancel a new enqueue speaks again
  await sp3.enqueue('Again.');
  assert.deepEqual(s2.spoken.map((u) => u.text), ['Again.']);
});

test('while the recogniser is listening nothing is spoken (no self-hearing), and speech resumes after', async () => {
  const synth = synthWith();
  let listening = true;
  const sp = speakerFor(synth, { listening: () => listening });
  assert.deepEqual(await sp.enqueue('Not now.'), { spoken: false, reason: 'listening' });
  assert.equal(synth.spoken.length, 0);
  listening = false;
  assert.equal((await sp.enqueue('Now.')).spoken, true);
});

test('no voice installed for the language: nothing is spoken and the reason says so (text only)', async () => {
  const synth = synthWith();
  const sp = speakerFor(synth, { lang: () => 'ja-JP' });
  assert.deepEqual(await sp.enqueue('こんにちは。'), { spoken: false, reason: 'no-voice' });
  assert.equal(synth.spoken.length, 0);
  assert.deepEqual(await sp.enqueue('   '), { spoken: false, reason: 'none' });
  assert.deepEqual(await new Speaker({ synth: null, Utterance: null, lang: () => '' }).enqueue('x'), { spoken: false, reason: 'none' });
});

test('E21 still applies: a screenshot app without "speak" is never read aloud; the phone and the camera may be', () => {
  let p = reconcile(defaultPermissions(), PRACTICE_IDS);
  p = addRealApp(p, 'Banking', null);
  const key = Object.keys(p.real)[0];
  p = setRealCap(setRealApp(p, key, true), key, 'speak', false);
  assert.equal(maySpeak(p, 'photo', key), false, 'enabled for screenshots, but "speak" is off');
  assert.equal(maySpeak(setRealCap(p, key, 'speak', true), 'photo', key), true);
  assert.equal(maySpeak(p, 'photo', 'other'), false);
  assert.equal(maySpeak(p, 'photo', ''), false);
  assert.equal(maySpeak(p, 'phone', ''), true);
  assert.equal(maySpeak(p, 'camera', '@camera'), true);
  assert.equal(maySpeak(null, 'photo', key), false);
});

test('on-device recognition is preferred only when the language pack is already installed; a download is never started', async () => {
  const made = [];
  const calls = [];
  const R = class { constructor() { made.push(this); } start() {} stop() {} abort() {} };
  R.available = async (o) => { calls.push(o); return o.processLocally ? 'available' : 'available'; };
  R.install = () => { throw new Error('install must never be called'); };
  const voice = new Voice({ lang: 'de-DE', env: { Recognition: R } });
  assert.equal(await voice.start(), true);
  assert.equal(made[0].processLocally, true);
  assert.deepEqual(calls.map((c) => c.processLocally), [false, true]);
  assert.deepEqual(calls[1], { langs: ['de-DE'], processLocally: true });
  voice.cancel();
  // pack not installed ('downloadable'): the recogniser still starts, in the cloud, with no flag
  const R2 = class { constructor() { made.push(this); } start() {} stop() {} abort() {} };
  R2.available = async (o) => (o.processLocally ? 'downloadable' : 'available');
  await new Promise((r) => setTimeout(r, 5));
  assert.equal(await new Voice({ lang: 'de-DE', env: { Recognition: R2 } }).start(), true);
  assert.equal(made.at(-1).processLocally, undefined);
});

// ---------- notifications ----------
function notifierEnv({ hidden = true, permission = 'granted', enabled = true } = {}) {
  const log = { notes: [], badge: [], clears: 0, closed: 0 };
  const reg = { showNotification: async (title, o) => { log.notes.push([title, o]); }, getNotifications: async () => [{ close() { log.closed++; } }] };
  const nav = { setAppBadge: async (n) => { log.badge.push(n); }, clearAppBadge: async () => { log.clears++; } };
  const t = (k) => `T:${k}`;
  const n = createNotifier({ doc: { hidden }, nav, env: { Notification: Object.assign(function N() {}, { permission }), navigator: { serviceWorker: {} }, ServiceWorkerRegistration: Object.assign(function R() {}, { prototype: { showNotification() {} } }) }, getRegistration: async () => reg, enabled: () => enabled, t });
  return { n, log };
}

test('a hidden page: the badge and one notification with a fixed string; the visible page: nothing', async () => {
  const { n, log } = notifierEnv();
  await n.runEnded(true);
  await n.runEnded(false);
  await n.waiting();
  assert.deepEqual(log.badge, [1, 1, 1]);
  assert.deepEqual(log.notes.map(([title, o]) => [title, o.body, o.tag, o.renotify]), [['Updraft', 'T:notify.finished', TAG, false], ['Updraft', 'T:notify.stopped', TAG, false], ['Updraft', 'T:notify.waiting', TAG, false]]);
  for (const [, o] of log.notes) assert.deepEqual(Object.keys(o).sort(), ['body', 'renotify', 'tag'], 'no data, no icon built from content');
  const vis = notifierEnv({ hidden: false });
  assert.deepEqual([await vis.n.runEnded(true), await vis.n.waiting()], [false, false]);
  assert.deepEqual([vis.log.badge, vis.log.notes], [[], []]);
});

test('setting off or permission not granted: the badge only, no notification; clear() removes both', async () => {
  const off = notifierEnv({ enabled: false });
  await off.n.runEnded(true);
  assert.deepEqual([off.log.badge, off.log.notes.length], [[1], 0]);
  const denied = notifierEnv({ permission: 'denied' });
  await denied.n.runEnded(true);
  assert.equal(denied.log.notes.length, 0);
  await denied.n.clear();
  assert.deepEqual([denied.log.clears, denied.log.closed], [1, 1]);
});

test('notifySupported needs Notification, a service worker and showNotification', () => {
  const full = { Notification() {}, navigator: { serviceWorker: {} }, ServiceWorkerRegistration: Object.assign(function R() {}, { prototype: { showNotification() {} } }) };
  assert.equal(notifySupported(full), true);
  assert.equal(notifySupported({ ...full, Notification: undefined }), false);
  assert.equal(notifySupported({ ...full, navigator: {} }), false);
  assert.equal(notifySupported({ ...full, ServiceWorkerRegistration: Object.assign(function R() {}, { prototype: {} }) }), false);
  assert.equal(notifySupported({}), false);
});

// ---------- performance log ----------
test('perflog: a ring of 50, the whitelist of fields, no task, no host, no key', () => {
  const st = memoryStorage();
  const log = createPerfLog({ storage: st, now: () => 5 });
  for (let i = 0; i < PERF_MAX + 7; i++) log.record({ provider: 'demo', model: 'scripted', mode: 'drive', surface: 'phone', turns: 1, commands: i, firstTokenMs: [i], totalMs: 10, instant: false, ok: true });
  const all = log.entries();
  assert.equal(all.length, PERF_MAX);
  assert.equal(all[0].commands, 7, 'the oldest seven were dropped');
  assert.equal(all.at(-1).commands, PERF_MAX + 6);
  log.record({ provider: 'openai', model: 'gpt', task: 'pay Ava $50', text: 'secret', host: 'api.openai.com', key: 'sk-secret-key-123456', url: 'https://x', turns: 2, commands: 3, firstTokenMs: [100, 200], totalMs: 500, ok: true });
  const e = log.entries().at(-1);
  assert.deepEqual(Object.keys(e).sort(), ['commands', 'firstTokenMs', 'instant', 'mode', 'model', 'ok', 'provider', 'surface', 't', 'totalMs', 'turns']);
  assert.doesNotMatch(st.getItem('updraft.perf.v1'), /pay Ava|secret|api\.openai\.com|https:/);
  // a key typed into the model field never reaches the log
  log.record({ provider: 'custom', model: 'sk-abcdefghijklmnopqrstuvwxyz0123', turns: 1 });
  assert.doesNotMatch(st.getItem('updraft.perf.v1'), /sk-abcdefghijklmnopqrstuvwxyz0123/);
  assert.deepEqual(cleanEntry({ mode: 'root', surface: '<x>', turns: -4, firstTokenMs: 'no', ok: 'yes' }), { t: 0, provider: '', model: '', mode: 'drive', surface: 'phone', turns: 0, commands: 0, firstTokenMs: [], totalMs: 0, instant: false, ok: false });
});

test('perflog: a throwing or full storage is swallowed, and a corrupt blob reads as empty', () => {
  const throwing = { getItem() { throw new Error('denied'); }, setItem() { throw new Error('quota'); }, removeItem() { throw new Error('denied'); } };
  const log = createPerfLog({ storage: throwing });
  assert.doesNotThrow(() => { log.record({ provider: 'demo' }); log.clear(); });
  assert.deepEqual(log.entries(), []);
  assert.deepEqual(log.summary(), []);
  assert.deepEqual(createPerfLog({ storage: memoryStorage({ 'updraft.perf.v1': '{not json' }) }).entries(), []);
  assert.deepEqual(createPerfLog({ storage: memoryStorage({ 'updraft.perf.v1': '{"a":1}' }) }).entries(), []);
  assert.deepEqual(createPerfLog({ storage: undefined }).entries(), []);
});

test('perflog summary: median and worst first reply per provider; diagnostics hold the entries and no secret', () => {
  const st = memoryStorage();
  const log = createPerfLog({ storage: st });
  for (const ms of [300, 100, 200, 900]) log.record({ provider: 'openai', firstTokenMs: [ms, 5], ok: true });
  log.record({ provider: 'demo', instant: true, firstTokenMs: [], ok: true });
  const sum = Object.fromEntries(log.summary().map((s) => [s.provider, s]));
  assert.deepEqual(sum.openai, { provider: 'openai', runs: 4, medianMs: 200, worstMs: 900 });
  assert.deepEqual(sum.demo, { provider: 'demo', runs: 1, medianMs: null, worstMs: null });
  const d = JSON.parse(log.diagnostics({ version: '1.5.1', build: 'abc123def456', locale: 'es', userAgent: 'UA', displayMode: 'standalone' }));
  assert.deepEqual(Object.keys(d), ['version', 'build', 'locale', 'userAgent', 'displayMode', 'entries']);
  assert.equal(d.entries.length, 5);
  log.clear();
  assert.deepEqual(log.entries(), []);
});
