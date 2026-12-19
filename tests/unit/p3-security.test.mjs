// P3 security review (after 5ba481f): one regression test per finding. Each of these failed before its fix.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { captureFrame } from '../../js/capture.js';
import { load, save, forgetKeys } from '../../js/store.js';
import { cleanEntry, createPerfLog } from '../../js/perflog.js';
import { classify } from '../../js/safety.js';
import { linesFromRun, validateGuide, parseGuideLines } from '../../js/guides.js';
import { memoryStorage } from './helpers.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ---------- screen capture (I16): the same class of race as the camera fix in fe23816 ----------
function fakeCapture({ grantAfter = 0, play = async () => {}, ready = true } = {}) {
  const tracks = [{ stopped: 0, stop() { this.stopped++; } }];
  const calls = [];
  const drawn = [];
  const mediaDevices = { async getDisplayMedia(c) { calls.push(c); if (grantAfter) await sleep(grantAfter); return { getTracks: () => tracks }; } };
  const doc = {
    createElement(tag) {
      if (tag === 'video') return { videoWidth: ready ? 800 : 0, videoHeight: ready ? 600 : 0, readyState: ready ? 4 : 0, play, set srcObject(v) { this._s = v; }, get srcObject() { return this._s; } };
      return { width: 0, height: 0, getContext: () => ({ drawImage: (...a) => drawn.push(a) }), toBlob: (cb, type) => cb(new Blob(['x'], { type })) };
    },
  };
  return { tracks, calls, drawn, mediaDevices, doc };
}

test('capture: a grant that arrives after the permission was turned off takes no frame and stops the stream', async () => {
  const f = fakeCapture({ grantAfter: 40 });
  let on = true;
  const p = captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc, allowed: () => on });
  on = false; // "Revoke all" (or the switch) while the browser's picker is still open
  await assert.rejects(p, /cancelled/);
  assert.equal(f.drawn.length, 0, 'no frame is taken');
  assert.ok(f.tracks[0].stopped > 0, 'the stream is stopped');
});

test('capture: the permission going off while waiting for the first frame also stops it', async () => {
  const f = fakeCapture({ ready: false });
  let on = true;
  const p = captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc, allowed: () => on, timeoutMs: 2000 });
  const t0 = Date.now();
  setTimeout(() => { on = false; }, 60);
  await assert.rejects(p, /cancelled/);
  assert.ok(Date.now() - t0 < 1000, 'stopped at once, not at the timeout');
  assert.equal(f.drawn.length, 0);
  assert.ok(f.tracks[0].stopped > 0);
});

test('capture: a video that never starts playing does not keep the stream open', async () => {
  const f = fakeCapture({ play: () => new Promise(() => {}) }); // play() never settles (a minimised window sends no frame)
  const p = captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc, timeoutMs: 80 }).then(() => 'frame', (e) => e.message);
  const r = await Promise.race([p, sleep(1500).then(() => 'hung')]);
  assert.notEqual(r, 'hung', 'captureFrame must settle');
  assert.ok(f.tracks[0].stopped > 0, 'the stream is stopped');
});

test('capture: a second press while the picker is open starts nothing', async () => {
  const f = fakeCapture({ grantAfter: 40 });
  const first = captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc });
  await assert.rejects(captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc }), /cancelled/);
  assert.equal(f.calls.length, 1, 'getDisplayMedia is asked once');
  assert.equal((await first).type, 'image/jpeg');
  // and it is free again afterwards
  assert.equal((await captureFrame({ mediaDevices: f.mediaDevices, doc: f.doc })).type, 'image/jpeg');
});

// ---------- passkey lock (P3-8) ----------
const PASSKEY = { credId: 'cred_id-1', salt: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=' };
const BLOB = (v) => ({ v, iv: 'AAAAAAAAAAAAAAAA', ct: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA' });
const stored = (over) => {
  const st = memoryStorage();
  const s = load(st);
  Object.assign(s, { provider: 'openai', rememberKeys: true, ...over });
  save(s, st);
  return load(st);
};

test('passkey: "Forget keys" also removes a lock whose passkey may be lost (no permanent lockout)', () => {
  const s = stored({ keysEnc: BLOB(2), passkey: PASSKEY });
  assert.deepEqual(s.passkey, PASSKEY);
  forgetKeys(s);
  assert.equal(s.keysEnc, null);
  assert.equal(s.passkey, null, 'with the sealed keys gone there is nothing left to lock');
});

test('passkey: no downgrade. A version 1 blob beside a passkey is not opened, and a version 2 blob without one is dropped', () => {
  assert.equal(stored({ keysEnc: BLOB(1), passkey: PASSKEY }).keysEnc, null, 'v1 swapped in under a passkey lock');
  assert.equal(stored({ keysEnc: BLOB(2), passkey: null }).keysEnc, null, 'v2 with the passkey record stripped');
  assert.deepEqual(stored({ keysEnc: BLOB(2), passkey: PASSKEY }).keysEnc, BLOB(2));
  assert.deepEqual(stored({ keysEnc: BLOB(1), passkey: null }).keysEnc, BLOB(1));
});

// ---------- diagnostics (P3-9, I13) ----------
test('perflog: a key typed into the model field never reaches the log, whatever its prefix', () => {
  const keys = ['gsk_' + 'a1B2c3D4'.repeat(6), 'xai-' + 'Zz9'.repeat(20), 'hf_' + 'abcdefghijklmnopqrstuvwxyz012345', 'r8_' + 'Q'.repeat(37), 'AKIA' + 'ABCDEFGHIJKLMNOP' + 'QRSTUVWX'];
  for (const k of keys) assert.equal(cleanEntry({ provider: 'custom', model: k }).model, '', k);
  const st = memoryStorage();
  const log = createPerfLog({ storage: st });
  log.record({ provider: 'custom', model: keys[0], mode: 'drive', surface: 'phone' });
  assert.doesNotMatch(log.diagnostics({}), /gsk_/);
  // ordinary model names stay
  for (const m of ['gpt-5.2-mini', 'anthropic/claude-haiku-5.5', 'qwen2.5vl:latest', 'meta-llama/Llama-3.2-11B-Vision-Instruct', 'gemini-2.5-flash', 'ft:gpt-4o-mini-2024-07-18:org::9abcDEF']) assert.equal(cleanEntry({ model: m }).model, m, m);
});

// ---------- risk words for the second language wave (P3-10, I12) ----------
test('gate words: everyday Bengali and Urdu forms of send, delete and pay are recognised', () => {
  const want = {
    send: ['পাঠিয়ে দিন', 'সেন্ড', 'প্রেরণ করুন', 'জমা দিন', 'بھیج دیں', 'سینڈ', 'جمع کرائیں', 'روانہ کریں'],
    delete: ['মুছে দিন', 'ডিলেট', 'রিমুভ'],
    pay: ['পে করুন', 'অর্ডার দিন', 'চেকআউট', 'পরিশোধ', 'پے کریں', 'چیک آؤٹ'],
  };
  for (const [cap, words] of Object.entries(want)) for (const w of words) assert.equal(classify(w), cap, w);
  // back words still back out
  for (const w of ['বাতিল', 'منسوخ']) assert.equal(classify(w), null, w);
});

// ---------- saved guides (P3-1) ----------
test('guides: one odd line from a run (a carriage return in the text) is left out; it does not make the whole guide unsaveable', () => {
  const executed = [
    { verb: 'say', args: { text: 'first\rsecond' } },
    { verb: 'point', args: { x: 10, y: 10, label: 'Here' } },
    { verb: 'answer', args: { text: 'All done' } },
  ];
  const commands = linesFromRun(executed, 1);
  assert.deepEqual(commands, ['point 10 10 "Here"', 'answer "All done"']);
  const g = validateGuide({ id: 'g12345678901', v: 1, title: 'T', app: '', createdAt: 1, locale: 'en', image: new Blob(['x'], { type: 'image/jpeg' }), commands, imported: false });
  assert.ok(g, 'the guide is valid');
  assert.equal(parseGuideLines(g.commands, { width: 100, height: 100 }).length, 2);
});
