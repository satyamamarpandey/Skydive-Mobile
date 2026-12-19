// P3-8 passkey lock (derive, seal, open, store guards) and P3-4 lessons (predicates, runner never acts).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { deriveKey, createSealer, registerPasskey, assertPrf } from '../../js/passkey.js';
import { passkeySupported } from '../../js/install.js';
import { load, save, persistKeys, unlockKeys, openSealedKeys } from '../../js/store.js';
import { createVault } from '../../js/vault.js';
import { LESSONS, LESSON_IDS, lessonById, createLessonRunner } from '../../js/lessons.js';
import { memoryStorage } from './helpers.mjs';

const subtle = webcrypto.subtle;
const PRF = new Uint8Array(32).map((_, i) => i + 1);
const rnd = (n) => webcrypto.getRandomValues(new Uint8Array(n));

test('derive, seal, open: a fixed PRF output gives one key; another output cannot open it; the blob is version 2', async () => {
  const key = await deriveKey(PRF, { subtle });
  assert.equal(key.extractable, false);
  const sealer = createSealer(key, { subtle, random: rnd });
  const sealed = await sealer.seal({ openai: 'sk-test-1', gemini: 'AIza-test' });
  assert.deepEqual(Object.keys(sealed).sort(), ['ct', 'iv', 'v']);
  assert.equal(sealed.v, 2);
  assert.doesNotMatch(JSON.stringify(sealed), /sk-test-1/);
  assert.deepEqual(await sealer.open(sealed), { openai: 'sk-test-1', gemini: 'AIza-test' });
  assert.deepEqual(await createSealer(await deriveKey(PRF.slice(), { subtle }), { subtle }).open(sealed), { openai: 'sk-test-1', gemini: 'AIza-test' }, 'the same output gives the same key');
  const other = createSealer(await deriveKey(new Uint8Array(32).fill(9), { subtle }), { subtle });
  assert.equal(await other.open(sealed), null);
  // tampering, wrong version, wrong shape: never a throw, always null
  const bad = [{ ...sealed, ct: sealed.ct.slice(0, -4) + 'AAAA' }, { ...sealed, v: 1 }, { ...sealed, iv: 'AA==' }, null, 'x', { v: 2 }, { v: 2, iv: 5, ct: 5 }];
  for (const b of bad) assert.equal(await sealer.open(b), null);
  await assert.rejects(deriveKey(new Uint8Array(4), { subtle }), /usable secret/);
  await assert.rejects(deriveKey(null, { subtle }));
  // an array of keys is not an object of keys
  const arr = await sealer.seal(['x']);
  assert.equal(await sealer.open(arr), null);
  assert.equal(await sealer.destroy(), undefined);
});

test('a version 1 blob (IndexedDB key) and a version 2 blob (passkey) are not interchangeable', async () => {
  const kv = new Map();
  const vault = createVault({ kv: { get: async (k) => kv.get(k), put: async (k, v) => { kv.set(k, v); }, delete: async (k) => { kv.delete(k); } }, subtle, random: rnd });
  const v1 = await vault.seal({ openai: 'sk-1' });
  const sealer = createSealer(await deriveKey(PRF, { subtle }), { subtle });
  assert.equal(await sealer.open(v1), null);
  assert.equal(await vault.open(await sealer.seal({ openai: 'sk-1' })), null);
});

test('settings with a passkey blob: it loads, stays closed on start (locked), and persistKeys leaves the sealed blob alone', async () => {
  const sealer = createSealer(await deriveKey(PRF, { subtle }), { subtle });
  const blob = await sealer.seal({ openai: 'sk-live-key' });
  const st = memoryStorage();
  const s = load(st);
  Object.assign(s, { provider: 'openai', rememberKeys: true, keysEnc: blob, passkey: { credId: 'cred_id-1', salt: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=' } });
  save(s, st);
  const again = load(st);
  assert.deepEqual(again.keysEnc, blob);
  assert.equal(again.keysEnc.v, 2);
  let opened = 0;
  const r = await unlockKeys(again, async () => { opened++; return { open: async () => ({ openai: 'x' }) }; }, { storage: st });
  assert.deepEqual(r, { ok: true, locked: true });
  assert.equal(opened, 0, 'the IndexedDB vault is not even opened');
  assert.deepEqual(again.keys, {});
  // a save while locked (Settings closed with nothing typed) must not wipe the blob
  assert.deepEqual(await persistKeys(again, null, { storage: st, locked: true }), { ok: true, locked: true });
  assert.deepEqual(load(st).keysEnc, blob);
  // unlocking puts the keys in memory; a typed key wins
  again.keys.gemini = 'typed';
  assert.equal(await openSealedKeys(again, sealer), true);
  assert.deepEqual(again.keys, { gemini: 'typed', openai: 'sk-live-key' });
  assert.equal(await openSealedKeys(again, createSealer(await deriveKey(new Uint8Array(32), { subtle }), { subtle })), false);
  // sealed again with the passkey: version stays 2 and the plaintext never reaches storage
  const p = await persistKeys(again, sealer, { storage: st });
  assert.equal(p.ok, true);
  assert.equal(load(st).keysEnc.v, 2);
  assert.doesNotMatch(st.getItem('updraft.settings.v2'), /sk-live-key|typed/);
  // a keysEnc version other than 1 or 2 is dropped on load
  const junk = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 6, rememberKeys: true, keysEnc: { v: 3, iv: 'AAAAAAAAAAAAAAAA', ct: 'AAAA' } }) });
  assert.equal(load(junk).keysEnc, null);
});

// ---- WebAuthn with a fake credentials container ----
const buf = (bytes) => new Uint8Array(bytes).buffer;
function fakeCredentials({ prfEnabled = true, getFails = false, createFails = false, noResults = false } = {}) {
  const log = { create: [], get: [] };
  return {
    log,
    async create(o) {
      log.create.push(o);
      if (createFails) throw new Error('NotAllowedError');
      return { rawId: buf([1, 2, 3, 250, 251]), getClientExtensionResults: () => (prfEnabled ? { prf: { enabled: true } } : {}) };
    },
    async get(o) {
      log.get.push(o);
      if (getFails) throw new Error('NotAllowedError');
      return { getClientExtensionResults: () => (noResults ? { prf: {} } : { prf: { results: { first: buf(PRF) } } }) };
    },
  };
}

test('registerPasskey creates a user-verified credential with PRF, reads the secret once, and returns only an id and a salt', async () => {
  const c = fakeCredentials();
  const made = await registerPasskey({ credentials: c, rpId: 'localhost', random: rnd });
  const pk = c.log.create[0].publicKey;
  assert.equal(pk.rp.id, 'localhost');
  assert.equal(pk.authenticatorSelection.userVerification, 'required');
  assert.deepEqual(pk.extensions, { prf: {} });
  assert.deepEqual(Object.keys(made.passkey).sort(), ['credId', 'salt']);
  assert.match(made.passkey.credId, /^[A-Za-z0-9_-]+$/);
  assert.equal(Buffer.from(made.passkey.salt, 'base64').length, 32);
  assert.deepEqual([...made.prf], [...PRF]);
  const g = c.log.get[0].publicKey;
  assert.equal(g.userVerification, 'required');
  assert.equal(g.rpId, 'localhost');
  assert.equal(g.allowCredentials.length, 1);
  assert.deepEqual(Buffer.from(g.extensions.prf.eval.first), Buffer.from(made.passkey.salt, 'base64'));
  await assert.rejects(registerPasskey({ credentials: fakeCredentials({ prfEnabled: false }), rpId: 'localhost' }), /no-prf/);
  await assert.rejects(registerPasskey({ credentials: fakeCredentials({ createFails: true }), rpId: 'localhost' }), /cancelled/);
});

test('registerPasskey passes excludeCredentials for earlier credential ids, and reuses one the authenticator still holds', async () => {
  // no earlier id: an empty list (not missing)
  const c0 = fakeCredentials();
  await registerPasskey({ credentials: c0, rpId: 'localhost', random: rnd });
  assert.deepEqual(c0.log.create[0].publicKey.excludeCredentials, []);
  // earlier ids (duplicates and junk dropped) go through as bytes
  const c1 = fakeCredentials();
  await registerPasskey({ credentials: c1, rpId: 'localhost', random: rnd, exclude: ['AQID-vs', 'AQID-vs', '', null, 5] });
  const ex = c1.log.create[0].publicKey.excludeCredentials;
  assert.equal(ex.length, 1);
  assert.equal(ex[0].type, 'public-key');
  assert.deepEqual([...new Uint8Array(ex[0].id)], [1, 2, 3, 250, 251]);
  // the authenticator already has it: InvalidStateError -> that credential is used again, no second one is made
  const c2 = fakeCredentials();
  const create = c2.create;
  c2.create = async (o) => { await create(o); throw Object.assign(new Error('exists'), { name: 'InvalidStateError' }); };
  const made = await registerPasskey({ credentials: c2, rpId: 'localhost', random: rnd, exclude: ['AQID-vs'] });
  assert.equal(made.passkey.credId, 'AQID-vs');
  assert.equal(Buffer.from(made.passkey.salt, 'base64').length, 32);
  assert.deepEqual([...made.prf], [...PRF]);
  assert.equal(c2.log.get.length, 1);
  assert.deepEqual([...new Uint8Array(c2.log.get[0].publicKey.allowCredentials[0].id)], [1, 2, 3, 250, 251]);
  // InvalidStateError with nothing excluded is still a cancelled prompt
  const c3 = fakeCredentials();
  c3.create = async () => { throw Object.assign(new Error('x'), { name: 'InvalidStateError' }); };
  await assert.rejects(registerPasskey({ credentials: c3, rpId: 'localhost' }), /cancelled/);
});

test('assertPrf: one assertion gives the secret; a cancelled or failed one says "cancelled"; a bad stored passkey is refused before any prompt', async () => {
  const c = fakeCredentials();
  const pk = { credId: 'AQID-vs', salt: Buffer.alloc(32, 7).toString('base64') };
  assert.deepEqual([...(await assertPrf({ credentials: c, passkey: pk, rpId: 'localhost', random: rnd }))], [...PRF]);
  assert.equal(c.log.get.length, 1);
  await assert.rejects(assertPrf({ credentials: fakeCredentials({ getFails: true }), passkey: pk, rpId: 'localhost' }), /cancelled/);
  await assert.rejects(assertPrf({ credentials: fakeCredentials({ noResults: true }), passkey: pk, rpId: 'localhost' }), /cancelled/);
  for (const bad of [null, {}, { credId: 5, salt: 'x' }]) {
    const c2 = fakeCredentials();
    await assert.rejects(assertPrf({ credentials: c2, passkey: bad }), /cancelled/);
    assert.equal(c2.log.get.length, 0);
  }
});

test('passkeySupported: only when the browser reports extension:prf as true', async () => {
  assert.equal(await passkeySupported({ getClientCapabilities: async () => ({ 'extension:prf': true }) }), true);
  assert.equal(await passkeySupported({ getClientCapabilities: async () => ({ 'extension:prf': false }) }), false);
  assert.equal(await passkeySupported({ getClientCapabilities: async () => ({}) }), false);
  assert.equal(await passkeySupported({ getClientCapabilities: async () => { throw new Error('x'); } }), false);
  assert.equal(await passkeySupported({}), false);
  assert.equal(await passkeySupported(undefined), false);
});

// ---------- lessons ----------
const state = (over = {}) => ({
  stack: [{ app: 'home' }], directory: { query: '', results: null }, threads: { 'Ava Martin': [{ from: 'them', text: 'hi' }], 'Jev Patel': [] }, drafts: {}, attachments: {},
  notes: [{ id: 1, text: 'a' }], nextNote: 2, noteDraft: '', dialog: null, toggles: { dark: false, wifi: true }, cart: {}, orders: 0, city: 'SF', log: [], ...over,
});
const at = (...frames) => ({ stack: [{ app: 'home' }, ...frames] });

test('there are five lessons, each with steps that name a keyed control and a catalog sentence', () => {
  assert.deepEqual(LESSON_IDS, ['send-message', 'dark-mode', 'write-note', 'add-to-cart', 'find-contact']);
  for (const l of LESSONS) {
    assert.ok(l.steps.length >= 2);
    for (const s of l.steps) {
      assert.match(s.say, /^lesson\.[a-z]+\.\d$/);
      assert.match(s.point, /^[a-z]+(\.[a-z-]+)+$/);
      assert.equal(typeof s.done, 'function');
    }
  }
  assert.equal(lessonById('nope'), null);
  // the cart lesson stops before Pay: its last step is read-only and cannot complete by itself
  const cart = lessonById('add-to-cart');
  assert.equal(cart.steps.at(-1).ack, true);
  assert.equal(cart.steps.at(-1).done(), false);
});

test('each lesson step passes on the right phone state and not on the wrong one', () => {
  const base = state();
  const s = (id, i) => lessonById(id).steps[i].done;
  assert.equal(s('send-message', 0)(base, null, base), false);
  assert.equal(s('send-message', 0)(state(at({ app: 'messages' })), null, base), true);
  assert.equal(s('send-message', 1)(state(at({ app: 'messages' })), null, base), false);
  assert.equal(s('send-message', 1)(state(at({ app: 'messages' }, { app: 'messages', view: 'thread', who: 'Ava Martin' })), null, base), true);
  assert.equal(s('send-message', 2)(state({ drafts: { 'Ava Martin': '  ' } }), null, base), false);
  assert.equal(s('send-message', 2)(state({ drafts: { 'Ava Martin': 'hi' } }), null, base), true);
  assert.equal(s('send-message', 3)(state(), null, base), false);
  assert.equal(s('send-message', 3)(state({ threads: { 'Ava Martin': [{ from: 'them', text: 'hi' }, { from: 'me', text: 'x' }] } }), null, base), true);
  assert.equal(s('dark-mode', 1)(state(), null, base), false);
  assert.equal(s('dark-mode', 1)(state({ toggles: { dark: true } }), null, base), true);
  assert.equal(s('write-note', 1)(state(at({ app: 'notes' }, { app: 'notes', view: 'edit', id: null })), null, base), true);
  assert.equal(s('write-note', 2)(state({ noteDraft: 'abc' }), null, base), true);
  assert.equal(s('write-note', 3)(state(), null, base), false);
  assert.equal(s('write-note', 3)(state({ notes: [{ id: 2, text: 'n' }, { id: 1, text: 'a' }] }), null, base), true);
  assert.equal(s('add-to-cart', 1)(state({ cart: { p3: 1 } }), null, base), true);
  assert.equal(s('add-to-cart', 1)(state({ cart: { p1: 1 } }), null, base), false, 'only the goggles count');
  assert.equal(s('add-to-cart', 2)(state(at({ app: 'shop' }, { app: 'shop', view: 'cart' })), null, base), true);
  assert.equal(s('find-contact', 1)(state({ directory: { query: 'Jev', results: null } }), null, base), true);
  assert.equal(s('find-contact', 2)(state({ directory: { query: 'Jev', results: [] } }), null, base), true);
  assert.equal(s('find-contact', 3)(state(at({ app: 'directory' }, { app: 'directory', view: 'person', who: 'Jev Patel' })), null, base), true);
});

test('the runner follows scripted states, points at each control, finishes, and never calls execute or the agent', () => {
  const calls = { execute: 0 };
  const phone = { state: state(), execute() { calls.execute++; }, tap() { calls.execute++; } };
  const lesson = lessonById('dark-mode');
  const pointed = [];
  const said = [];
  const done = [];
  const runner = createLessonRunner({
    lesson, getState: () => phone.state, say: (key, o) => said.push([key, o.n, o.total]), point: (key, arg) => pointed.push([key, arg]), onComplete: (id) => done.push(id),
  });
  runner.start();
  assert.deepEqual(said, [['lesson.dark.1', 1, 2]]);
  assert.deepEqual(pointed, [['home.app.settings', undefined]]);
  runner.change({ action: 'toggle' });
  assert.equal(runner.index, 0, 'a change that does not finish the step does not advance');
  phone.state = state(at({ app: 'settings' }));
  runner.change({ action: 'open' });
  assert.equal(runner.index, 1);
  assert.deepEqual(said.at(-1), ['lesson.dark.2', 2, 2]);
  assert.deepEqual(pointed.at(-1), ['settings.toggle.dark', undefined]);
  phone.state = state({ ...at({ app: 'settings' }), toggles: { dark: true } });
  runner.change({ action: 'toggle', arg: 'dark' });
  assert.deepEqual(done, ['dark-mode']);
  assert.equal(runner.active, false);
  assert.equal(calls.execute, 0, 'the lesson never acts');
  runner.change({});
  assert.deepEqual(done, ['dark-mode'], 'a finished lesson ignores further changes');
});

test('a step that is already done is skipped over, an ack step waits for Next, and stop() ends the lesson without completing it', () => {
  const lesson = lessonById('add-to-cart');
  const done = [];
  const stopped = [];
  const phone = { state: state({ ...at({ app: 'shop' }), cart: { p3: 1 } }) };
  const r = createLessonRunner({ lesson, getState: () => phone.state, onComplete: (i) => done.push(i), onStop: () => stopped.push(1) });
  r.start();
  r.change({});
  assert.equal(r.index, 2, 'the shop is open and the goggles are in the cart: on to the cart');
  phone.state = state({ ...at({ app: 'shop' }, { app: 'shop', view: 'cart' }), cart: { p3: 1 } });
  r.change({});
  assert.equal(r.index, 3);
  r.change({ action: 'pay' });
  assert.equal(r.index, 3, 'nothing a tap does can finish the read-only step');
  assert.deepEqual(done, []);
  r.ack();
  assert.deepEqual(done, ['add-to-cart']);
  const r2 = createLessonRunner({ lesson: lessonById('write-note'), getState: () => state(), onComplete: (i) => done.push(i), onStop: () => stopped.push(1) });
  r2.start();
  r2.stop();
  r2.stop();
  assert.deepEqual([done.length, stopped.length, r2.active], [1, 1, false]);
  r2.ack();
});
