// P2-9 live camera surface, P2-10 on-device translation, idb.js.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createCameraSurface, IDLE_MS } from '../../js/camera.js';
import { translatorAvailable, needsTranslation, pairAvailability, translateBlocks } from '../../js/ondevice.js';
import { openKv } from '../../js/idb.js';
import { Agent } from '../../js/agent.js';
import { allowAll, defaultPermissions, normalizePermissions, setDevice, revokeAll, canGuide } from '../../js/permissions.js';
import { parseMarkdown } from '../../js/markdown.js';
import { memoryStorage } from './helpers.mjs';

const track = () => ({ readyState: 'live', stopped: 0, stop() { this.readyState = 'ended'; this.stopped++; } });
function fixture({ liveCamera = true, vw = 1920, vh = 1080 } = {}) {
  const tracks = [track(), track()];
  const requests = [];
  const mediaDevices = { getUserMedia: async (c) => { requests.push(c); return { getTracks: () => tracks }; } };
  const drawn = [];
  const doc = {
    createElement(tag) {
      assert.equal(tag, 'canvas');
      const c = { width: 0, height: 0, getContext: () => ({ drawImage: (...a) => drawn.push(a) }), toDataURL: (type, q) => { c.q = q; return `data:${type};base64,${c.width}x${c.height}`; } };
      drawn.canvas = c;
      return c;
    },
  };
  const video = { videoWidth: vw, videoHeight: vh, srcObject: null, paused: false, play: async () => {}, pause() { this.paused = true; } };
  const still = { hidden: true, src: '', removeAttribute(a) { if (a === 'src') this.src = ''; } };
  const perms = liveCamera ? setDevice(defaultPermissions(), 'liveCamera', true) : defaultPermissions();
  const timers = [];
  const surface = createCameraSurface({
    video, still, mediaDevices, policy: () => perms, doc, maxSide: 1024,
    setTimeoutImpl: (fn, ms) => { timers.push({ fn, ms }); return timers.length; }, clearTimeoutImpl: () => {},
  });
  return { surface, tracks, requests, video, still, drawn, timers, perms };
}

test('start(): rejects with the permission off, never calls getUserMedia; with it on asks for video only, never audio', async () => {
  const off = fixture({ liveCamera: false });
  await assert.rejects(off.surface.start(), /camera-off/);
  assert.equal(off.requests.length, 0, 'getUserMedia was not called');
  const on = fixture();
  await on.surface.start();
  assert.equal(on.requests.length, 1);
  assert.equal(on.requests[0].audio, false);
  assert.deepEqual(on.requests[0].video, { facingMode: { ideal: 'environment' }, width: { ideal: 1280 } });
  assert.equal(on.surface.live, true);
  assert.ok(on.video.srcObject);
  await assert.rejects(createCameraSurface({ video: {}, still: {}, mediaDevices: {}, policy: () => allowAll() }).start(), /camera-off/, 'allowAll() has no live camera: it is a separate switch');
  await assert.rejects(createCameraSurface({ video: {}, still: {}, mediaDevices: undefined, policy: () => setDevice(defaultPermissions(), 'liveCamera', true) }).start(), /camera-unsupported/);
});

test('freeze(): the long side is at most 1024, JPEG at 0.8, the still is set and the video paused', async () => {
  const f = fixture({ vw: 1920, vh: 1080 });
  await f.surface.start();
  const r = f.surface.freeze();
  assert.deepEqual(r, { width: 1024, height: 576 });
  assert.equal(f.drawn.canvas.q, 0.8);
  assert.match(f.still.src, /^data:image\/jpeg;base64,/);
  assert.equal(f.still.hidden, false);
  assert.equal(f.video.paused, true);
  assert.deepEqual(f.surface.snapshot(), { kind: 'photo', width: 1024, height: 576 });
  assert.equal(f.surface.image().dataUrl, f.still.src);
  const portrait = fixture({ vw: 720, vh: 1280 });
  await portrait.surface.start();
  assert.deepEqual(portrait.surface.freeze(), { width: 576, height: 1024 });
  const small = fixture({ vw: 320, vh: 240 });
  await small.surface.start();
  assert.deepEqual(small.surface.freeze(), { width: 320, height: 240 }, 'never scaled up');
  const early = fixture({ vw: 0, vh: 0 });
  await early.surface.start();
  assert.throws(() => early.surface.freeze(), /camera-not-ready/);
  assert.throws(() => fixture().surface.freeze(), /camera-off/);
});

test('stop(): stops every track and clears the still; also after 2 minutes without a task', async () => {
  const f = fixture();
  await f.surface.start();
  f.surface.freeze();
  f.surface.stop();
  assert.deepEqual(f.tracks.map((t) => t.stopped), [1, 1]);
  assert.equal(f.surface.live, false);
  assert.equal(f.surface.image().dataUrl, null);
  assert.equal(f.still.src, '');
  assert.equal(f.video.srcObject, null);
  const g = fixture();
  await g.surface.start();
  const idle = g.timers.at(-1);
  assert.equal(idle.ms, IDLE_MS);
  assert.equal(IDLE_MS, 120_000);
  idle.fn();
  assert.deepEqual(g.tracks.map((t) => t.stopped), [1, 1]);
});

test('the camera surface can only point and draw: execute never acts, resolve is null, the app is "@camera"', () => {
  const { surface } = fixture();
  assert.deepEqual(surface.execute({ verb: 'tap' }), { ok: false, text: 'a camera picture cannot be tapped' });
  assert.equal(surface.resolve({ verb: 'tap', args: { x: 1, y: 1 } }), null);
  assert.equal(surface.currentApp(), '@camera');
  assert.equal(surface.elementAt(1, 1), null);
  assert.equal(surface.focused(), null);
  assert.equal(canGuide(setDevice(defaultPermissions(), 'liveCamera', true), '@camera'), true);
  assert.equal(canGuide(defaultPermissions(), '@camera'), false);
  assert.equal(canGuide(allowAll(), '@camera'), false);
  assert.equal(canGuide(revokeAll(setDevice(defaultPermissions(), 'liveCamera', true)), '@camera'), false, 'revokeAll turns it off');
  assert.equal(normalizePermissions({ device: { liveCamera: 'yes' } }).device.liveCamera, false, 'only an explicit true');
  assert.equal(defaultPermissions().device.liveCamera, false, 'off by default');
  assert.equal(setDevice(defaultPermissions(), 'nonsense', true).device.nonsense, undefined);
});

test('agent: a camera task with the permission off never calls the provider; with it on one image part is sent', async () => {
  let calls = 0;
  const bodies = [];
  const streamImpl = async function* (cfg, req) { calls++; bodies.push(req); yield 'say "I see a door"\ndone "ok"\n'; };
  const mk = (perms) => {
    const f = fixture();
    const surface = f.surface;
    const ui = { blocked: (b) => { ui.b = b; } };
    return { a: new Agent({ surface, ui, config: () => ({ provider: 'custom', model: 'm', key: '', language: 'en-US' }), policy: () => perms, streamImpl, pace: 0, fly: 0 }), f };
  };
  const off = mk(defaultPermissions());
  await off.f.surface.start().catch(() => {});
  off.f.surface.dataUrl = 'data:image/jpeg;base64,AAAA';
  off.f.surface.width = 10;
  off.f.surface.height = 10;
  const r = await off.a.run('what is this?', { mode: 'guide' });
  assert.equal(r.ok, false);
  assert.equal(r.blocked.code, 'perm:camera');
  assert.equal(calls, 0, 'the provider was never called');
  const on = mk(setDevice(defaultPermissions(), 'liveCamera', true));
  await on.f.surface.start();
  on.f.surface.freeze();
  const r2 = await on.a.run('what is this?', { mode: 'guide' });
  assert.equal(r2.ok, true);
  assert.equal(calls, 1);
  assert.match(bodies[0].image.dataUrl, /^data:image\/jpeg/);
  assert.equal(bodies[0].system.includes('never act'), true, 'Guide prompt');
  const acting = await (async () => {
    const x = mk(setDevice(defaultPermissions(), 'liveCamera', true));
    await x.f.surface.start();
    x.f.surface.freeze();
    x.a.streamImpl = async function* () { yield 'tap 5 5\n'; };
    return x.a.run('tap it', { mode: 'drive' });
  })();
  assert.equal(acting.ok, false, 'acting verbs are refused on a photo');
  assert.equal(acting.blocked ? acting.blocked.code : acting.summary.includes('cannot'), acting.blocked ? acting.blocked.code : true);
});

test('on-device translation: availability, detection threshold, per-block translation that keeps structure; hostile output stays text', async () => {
  const g = {
    LanguageDetector: { create: async () => ({ detect: async () => [{ detectedLanguage: 'en', confidence: 0.9 }] }) },
    Translator: { availability: async ({ sourceLanguage, targetLanguage }) => (targetLanguage === 'es' ? 'available' : 'downloadable'), create: async () => ({ translate: async (s) => `[es] ${s}` }) },
  };
  assert.equal(translatorAvailable(g), true);
  assert.equal(translatorAvailable({}), false);
  assert.equal(translatorAvailable({ Translator: {} }), false);
  assert.deepEqual(await needsTranslation('hello', 'es', g), { lang: 'en', confidence: 0.9 });
  assert.equal(await needsTranslation('hello', 'en', g), null, 'same language as the interface');
  assert.equal(await needsTranslation('hello', 'en-GB', g), null);
  assert.equal(await needsTranslation('', 'es', g), null);
  assert.equal(await needsTranslation('hola', 'es', {}), null, 'no API: no button, no error');
  const low = { ...g, LanguageDetector: { create: async () => ({ detect: async () => [{ detectedLanguage: 'fr', confidence: 0.6 }] }) } };
  assert.equal(await needsTranslation('bonjour', 'es', low), null, 'confidence must be above 0.6');
  assert.equal(await pairAvailability('en', 'es', g), 'available');
  assert.equal(await pairAvailability('en', 'ar', g), 'downloadable');
  assert.equal(await pairAvailability('en', 'es', { Translator: { availability: async () => { throw new Error('x'); } } }), 'unavailable');
  const blocks = parseMarkdown('## Title\n1. **Open** it\n2. Tap\n\nA paragraph');
  const out = await translateBlocks(blocks, 'en', 'es', g);
  assert.deepEqual(out.map((b) => b.type), ['h3', 'ol', 'p']);
  assert.equal(out[0].runs[0].text, '[es] Title');
  assert.deepEqual(out[1].items.map((it) => it[0].text), ['[es] Open it', '[es] Tap']);
  const hostile = await translateBlocks(blocks, 'en', 'es', { Translator: { create: async () => ({ translate: async () => '<img src=x onerror=alert(1)>' }) } });
  assert.ok(hostile.every((b) => (b.runs ? b.runs.every((r) => r.type === 'text') : b.items.every((it) => it.every((r) => r.type === 'text')))), 'only text runs: the renderer makes text nodes');
});

test('idb.js rejects cleanly when IndexedDB is unavailable', async () => {
  const kv = openKv('updraft', 'vault', undefined);
  for (const op of [() => kv.get('a'), () => kv.put('a', 1), () => kv.delete('a'), () => kv.keys()]) await assert.rejects(op(), /not available/);
  const throwing = openKv('updraft', 'vault', { open() { throw new Error('SecurityError'); } });
  await assert.rejects(throwing.get('a'), /SecurityError/);
  void memoryStorage;
});
