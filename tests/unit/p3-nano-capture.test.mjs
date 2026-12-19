// P3-3: Chrome's built-in model as a provider. P3-2: one frame of a window, tracks stopped at once.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { nanoStream as rawNanoStream, startNanoDownload } from '../../js/nano.js';
import { PROVIDERS, stream, egress, providerLabel, builtinPresent, assertBaseUrl, nanoAvailability } from '../../js/providers.js';

// nano.js takes what it needs from its caller (so the release bundle keeps it a separate chunk); providers.js does that in the page.
const nanoStream = (cfg, req, o = {}) => rawNanoStream(cfg, req, { availability: nanoAvailability, notReady: "Chrome's built-in model is not ready yet. Open Settings to download it.", ...o });
import { captureFrame } from '../../js/capture.js';
import { captureSupported } from '../../js/install.js';
import { defaultPermissions, normalizePermissions, setDevice, revokeAll } from '../../js/permissions.js';

/** A fake LanguageModel. `chunks` are what promptStreaming yields. Records every call. */
function fakeLM({ availability = 'available', chunks = ['a', 'b'], hang = false } = {}) {
  const log = { created: [], prompts: [], destroyed: 0, avail: [] };
  return {
    log,
    async availability(opts) { log.avail.push(opts); return availability; },
    async create(opts = {}) {
      log.created.push(opts);
      if (opts.monitor) { const l = {}; opts.monitor({ addEventListener: (n, f) => { l[n] = f; } }); l.downloadprogress?.({ loaded: 0.5 }); l.downloadprogress?.({ loaded: 7 }); }
      return {
        promptStreaming(messages, o) {
          log.prompts.push({ messages, o });
          const signal = o?.signal;
          return (async function* () {
            for (const c of chunks) {
              if (signal?.aborted) throw Object.assign(new Error('aborted'), { name: 'AbortError' });
              yield c;
              if (hang) await new Promise((r) => { if (signal?.aborted) r(); else signal?.addEventListener('abort', r, { once: true }); });
              if (signal?.aborted) throw Object.assign(new Error('aborted'), { name: 'AbortError' });
            }
          }());
        },
        destroy() { log.destroyed++; },
      };
    },
  };
}
const collect = async (it) => { let s = ''; for await (const c of it) s += c; return s; };
const REQ = { system: 'SYS', messages: [{ role: 'user', content: 'hello' }] };

test('the provider is declared as a built-in local one, with no key and no address', () => {
  const p = PROVIDERS.nano;
  assert.deepEqual([p.needsKey, p.local, p.builtin], [false, true, true]);
  assert.equal(p.base, undefined);
  assert.equal(egress('nano', '', {}), "Nothing leaves this device: Chrome's built-in model runs here.");
  assert.equal(providerLabel('nano'), 'On this device (Chrome built-in AI)');
  assert.equal(builtinPresent({ LanguageModel: {} }), true);
  assert.equal(builtinPresent({}), false);
  assert.throws(() => assertBaseUrl('nano', 'https://evil.example/v1'), /on this device/);
});

test('availability: available, downloadable and downloading are kept; anything else (or a throw) is unavailable', async () => {
  for (const a of ['available', 'downloadable', 'downloading']) assert.equal(await nanoAvailability({ LanguageModel: fakeLM({ availability: a }) }), a);
  assert.equal(await nanoAvailability({ LanguageModel: fakeLM({ availability: 'unavailable' }) }), 'unavailable');
  assert.equal(await nanoAvailability({ LanguageModel: fakeLM({ availability: 'weird' }) }), 'unavailable');
  assert.equal(await nanoAvailability({ LanguageModel: { availability: async () => { throw new Error('x'); } } }), 'unavailable');
  assert.equal(await nanoAvailability({ LanguageModel: undefined }), 'unavailable');
  const lm = fakeLM();
  await nanoAvailability({ LanguageModel: lm, image: true });
  assert.deepEqual(lm.log.avail[0], { expectedInputs: [{ type: 'text' }, { type: 'image' }] });
});

test('a delta stream and a cumulative stream both give the same text', async () => {
  assert.equal(await collect(nanoStream({}, REQ, { LanguageModel: fakeLM({ chunks: ['say "', 'hi"', '\n'] }) })), 'say "hi"\n');
  assert.equal(await collect(nanoStream({}, REQ, { LanguageModel: fakeLM({ chunks: ['say "', 'say "hi"', 'say "hi"\n'] }) })), 'say "hi"\n');
  assert.equal(await collect(nanoStream({}, REQ, { LanguageModel: fakeLM({ chunks: ['', 'a', 'a', 'ab'] }) })), 'ab', 'a repeated cumulative chunk adds nothing');
});

test('the session gets the system prompt, a text-only input by default and an image part only for a picture; it is destroyed every time', async () => {
  const lm = fakeLM();
  await collect(nanoStream({}, REQ, { LanguageModel: lm }));
  assert.deepEqual(lm.log.created[0].initialPrompts, [{ role: 'system', content: 'SYS' }]);
  assert.equal(lm.log.created[0].expectedInputs, undefined);
  assert.deepEqual(lm.log.prompts[0].messages, [{ role: 'user', content: 'hello' }]);
  assert.equal(lm.log.destroyed, 1);
  const png = 'data:image/png;base64,iVBORw0KGgo=';
  const withImg = fakeLM();
  await collect(nanoStream({}, { ...REQ, image: { dataUrl: png } }, { LanguageModel: withImg }));
  assert.deepEqual(withImg.log.created[0].expectedInputs, [{ type: 'text' }, { type: 'image' }]);
  const last = withImg.log.prompts[0].messages.at(-1);
  assert.equal(last.content[0].type, 'text');
  assert.equal(last.content[1].type, 'image');
  assert.ok(last.content[1].value instanceof Blob);
  assert.equal(withImg.log.destroyed, 1);
  // an error inside the stream still destroys the session
  const broken = fakeLM({ chunks: ['x'] });
  const create = broken.create.bind(broken);
  broken.create = async (o) => { const s = await create(o); s.promptStreaming = () => (async function* () { throw new Error('boom'); }()); return s; };
  await assert.rejects(collect(nanoStream({}, REQ, { LanguageModel: broken })), /boom/);
  assert.equal(broken.log.destroyed, 1);
});

test('abort passes the signal through and destroys the session', async () => {
  const lm = fakeLM({ chunks: ['a', 'b', 'c'], hang: true });
  const ac = new AbortController();
  const it = nanoStream({}, { ...REQ, signal: ac.signal }, { LanguageModel: lm });
  const first = await it.next();
  assert.equal(first.value, 'a');
  ac.abort();
  await assert.rejects(it.next(), (e) => e.name === 'AbortError');
  assert.equal(lm.log.destroyed, 1);
  assert.equal(lm.log.created[0].signal, ac.signal);
  assert.equal(lm.log.prompts[0].o.signal, ac.signal);
});

test('a run never starts a download: a model that is not "available" stops with a message', async () => {
  for (const a of ['downloadable', 'downloading', 'unavailable']) {
    const lm = fakeLM({ availability: a });
    await assert.rejects(collect(nanoStream({}, REQ, { LanguageModel: lm })), /not ready/i);
    assert.equal(lm.log.created.length, 0, `${a}: create() was not called`);
  }
});

test('providers.stream() reaches the built-in model with no network and no key', async () => {
  const saved = globalThis.LanguageModel;
  globalThis.LanguageModel = fakeLM({ chunks: ['done "ok"\n'] });
  try {
    const noFetch = () => { throw new Error('no network for a built-in model'); };
    assert.equal(await collect(stream({ provider: 'nano', model: '', key: '', baseUrl: '' }, REQ, noFetch)), 'done "ok"\n');
  } finally { globalThis.LanguageModel = saved; }
});

test('the download starts only when asked and reports progress between 0 and 1', async () => {
  const lm = fakeLM();
  const seen = [];
  await startNanoDownload({ LanguageModel: lm, onProgress: (f) => seen.push(f) });
  assert.deepEqual(seen, [0.5, 1]);
  assert.equal(lm.log.destroyed, 1);
});

// ---------- screen capture ----------
function fakeCapture({ w = 3200, h = 1800, fail = null, ready = true } = {}) {
  const tracks = [{ stopped: 0, stop() { this.stopped++; } }, { stopped: 0, stop() { this.stopped++; } }];
  const calls = [];
  const mediaDevices = { async getDisplayMedia(c) { calls.push(c); if (fail) throw Object.assign(new Error(fail), { name: fail }); return { getTracks: () => tracks }; } };
  const drawn = [];
  const doc = {
    createElement(tag) {
      if (tag === 'video') return { videoWidth: ready ? w : 0, videoHeight: ready ? h : 0, readyState: ready ? 4 : 0, play: async () => {}, set srcObject(v) { this._s = v; }, get srcObject() { return this._s; } };
      return { width: 0, height: 0, getContext: () => ({ drawImage: (...a) => drawn.push(a) }), toBlob: (cb, type) => cb(new Blob(['x'], { type })) };
    },
  };
  return { tracks, calls, mediaDevices, doc, drawn };
}

test('captureFrame: one frame, at most 1600 px, every track stopped, asks for video only', async () => {
  const f = fakeCapture();
  const blob = await captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc });
  assert.equal(blob.type, 'image/jpeg');
  assert.deepEqual(f.calls, [{ video: true, audio: false }]);
  assert.deepEqual(f.tracks.map((t) => t.stopped > 0), [true, true]);
  assert.equal(f.drawn.length, 1);
  assert.deepEqual([f.drawn[0][3], f.drawn[0][4]], [1600, 900]);
});

test('captureFrame: tracks are stopped on every failure too, and a dismissed picker is "cancelled"', async () => {
  const dismissed = fakeCapture({ fail: 'NotAllowedError' });
  await assert.rejects(captureFrame({ mediaDevices: dismissed.mediaDevices, doc: dismissed.doc }), /cancelled/);
  const never = fakeCapture({ ready: false });
  await assert.rejects(captureFrame({ mediaDevices: never.mediaDevices, doc: never.doc, timeoutMs: 80 }), /capture/);
  assert.deepEqual(never.tracks.map((t) => t.stopped > 0), [true, true]);
});

test('captureSupported: only on a desktop platform with the API', () => {
  const md = { getDisplayMedia() {} };
  for (const platformName of ['desktop', 'desktop-firefox', 'mac-safari']) assert.equal(captureSupported({ mediaDevices: md, platformName }), true, platformName);
  for (const platformName of ['ios', 'android', 'samsung', 'android-firefox']) assert.equal(captureSupported({ mediaDevices: md, platformName }), false, platformName);
  assert.equal(captureSupported({ mediaDevices: {}, platformName: 'desktop' }), false);
  assert.equal(captureSupported({ mediaDevices: undefined, platformName: 'desktop' }), false);
});

test('device.screenCapture is off by default, only the switch can turn it on, and Revoke all turns it off', () => {
  assert.equal(defaultPermissions().device.screenCapture, false);
  assert.equal(normalizePermissions({ device: { screenCapture: 'yes' } }).device.screenCapture, false);
  assert.equal(normalizePermissions({ device: { screenCapture: true } }).device.screenCapture, true);
  const on = setDevice(defaultPermissions(), 'screenCapture', true);
  assert.equal(on.device.screenCapture, true);
  assert.equal(revokeAll(on).device.screenCapture, false);
  assert.equal(setDevice(on, 'screenCapture', 'true').device.screenCapture, false, 'only a real true turns it on');
});
