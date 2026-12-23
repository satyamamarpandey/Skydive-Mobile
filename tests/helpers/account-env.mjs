// A complete in-memory environment for the web account modules: the fake identity service (tests/helpers/identity-fake.mjs),
// the real REST client, the real vault on webcrypto, a Map-backed IndexedDB stand-in, the latch, the limiter and the store, all
// on the fake's clock. Used by the account-* unit tests and nothing else.
import { webcrypto, createHash } from 'node:crypto';
import { createIdentityFake } from './identity-fake.mjs';
import { createAuthApi } from '../../js/account-api.js';
import { createVault } from '../../js/vault.js';
import { createAuthLatch } from '../../js/account-latch.js';
import { createAttemptLimiter } from '../../js/account-rules.js';
import { createAccountStore } from '../../js/account-store.js';

export const PW = 'correct horse battery staple 1';
export const PW2 = 'another long passphrase 2';

export const memKv = () => {
  const m = new Map();
  return { m, get: async (k) => m.get(k), put: async (k, v) => { m.set(k, v); }, delete: async (k) => { m.delete(k); }, keys: async () => [...m.keys()] };
};
/** A stand-in for sessionStorage['updraft.auth.pending']. */
export const memPending = () => { const box = { value: null }; return { box, get: () => box.value, set: (v) => { box.value = v; }, remove: () => { box.value = null; } }; };
export const memStorage = () => {
  const m = new Map();
  return { m, getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { m.set(k, String(v)); }, removeItem: (k) => { m.delete(k); } };
};

/** Every JSON response body the client received, so a test can hold on to tokens the store keeps private. */
export function recordingFetch(fake) {
  const bodies = [];
  const f = async (url, init) => {
    const res = await fake.fetch(url, init);
    try { bodies.push({ url: String(url), body: await res.clone().json() }); } catch { /* not JSON */ }
    return res;
  };
  f.bodies = bodies;
  return f;
}

/**
 * makeEnv({ fake, kv, storage, pending, latch: 'held' | 'free', fakeOptions }) -> { fake, api, kv, vault, latch, handle, limiter, storage, store, events, signedOut, bodies }.
 * Pass the same `fake`, `kv` and `storage` to a second makeEnv to model an app restart.
 */
export function makeEnv({ fake = null, kv = memKv(), storage = memStorage(), pending = memPending(), latch: latchMode = 'held', fakeOptions = {}, timeoutMs, sleep = async () => {} } = {}) {
  const f = fake ?? createIdentityFake({ platform: 'web', ...fakeOptions });
  const rec = recordingFetch(f);
  const api = createAuthApi({ apiKey: f.options.apiKey, fetch: rec, ...(timeoutMs ? { timeoutMs } : {}), locale: () => 'en' });
  const vault = createVault({ kv, aad: 'updraft.account.v1', keyName: 'wrap.account', subtle: webcrypto.subtle, random: (n) => webcrypto.getRandomValues(new Uint8Array(n)) });
  const latch = createAuthLatch();
  const handle = latchMode === 'held' ? latch.acquire('test') : null;
  const limiter = createAttemptLimiter({ now: f.clock.now, storage });
  const events = [];
  const signedOut = { n: 0 };
  const store = createAccountStore({
    api, vault, kv, latch, limiter, projectId: f.options.projectId, now: f.clock.now, sleep, random: () => 0.5,
    onEvent: (e) => events.push(e), onSignedOut: () => { signedOut.n += 1; },
    redirectUri: f.options.webRedirectUri, pending, randomBytes: (n) => webcrypto.getRandomValues(new Uint8Array(n)), sha256: async (t) => createHash('sha256').update(t).digest('hex'),
  });
  return { fake: f, pending, api, kv, vault, latch, handle, limiter, storage, store, events, signedOut, bodies: rec.bodies };
}
