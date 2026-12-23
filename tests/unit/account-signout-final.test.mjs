// Sign-out is final (docs/ACCOUNTS-SPEC.md 3.7): an answer of the identity service that arrives after it is dropped, never adopted or
// stored. And the existing-account notice (3.4 step 4) is stored before the later calls of a Google sign-in. Against the fake service.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { makeEnv, memKv, PW, PW2 } from '../helpers/account-env.mjs';
import { createIdentityFake } from '../helpers/identity-fake.mjs';
import { SEALED_KEY, META_KEY, RENEW_BEFORE_MS } from '../../js/account-store.js';

const G = 'victim@gmail.com';
const REDIRECT = 'https://app.updraft-fake.test/';

/** The fake service, with one method's answer held back until release(): the request has reached the service, the answer has not. */
function heldFake(opts = {}) {
  const fake = createIdentityFake({ platform: 'web', webRedirectUri: REDIRECT, ...opts });
  const real = fake.fetch.bind(fake);
  let want = null;
  fake.hold = (match) => {
    let arrived;
    let release;
    const reached = new Promise((r) => { arrived = r; });
    const gate = new Promise((r) => { release = r; });
    want = { match, arrived, gate };
    return { reached, release };
  };
  fake.fetch = async (url, init) => {
    const res = await real(url, init);
    if (want && new URL(String(url)).pathname.endsWith(want.match)) {
      const w = want;
      want = null;
      w.arrived();
      await w.gate;
    }
    return res;
  };
  return fake;
}

const setup = (opts) => makeEnv({ fake: heldFake(opts) });
const account = { sub: 'g-sub-1', email: G, emailVerified: true };

async function googleRound(env, intent = 'signin') {
  env.fake.google.signInAs(account);
  const b = await env.store.beginGoogle({ intent });
  assert.equal(b.ok, true, JSON.stringify(b));
  const url = env.fake.google.visit(b.authUri);
  const record = env.pending.get();
  env.pending.remove();
  return { url, record };
}

async function verifiedPasswordUser(env) {
  assert.equal((await env.store.signUp(G, PW)).ok, true);
  env.fake.verify(G);
  assert.equal((await env.store.checkVerified()).ok, true);
}

/** Starts `op`, signs out while the answer of `match` is still on its way, lets it arrive, and checks that nothing came back. */
async function signOutWhile(env, match, op) {
  const h = env.fake.hold(match);
  const running = op();
  await Promise.race([h.reached, running.then((r) => { throw new Error(`${match} was never asked: ${JSON.stringify(r)}`); })]);
  await env.store.signOut();
  h.release();
  const result = await running;
  const s = env.store.state();
  assert.equal(s.status, 'SignedOut');
  assert.equal(s.email, '');
  assert.deepEqual([...s.providers], []);
  assert.equal(s.existing, null);
  assert.equal(env.store.hasRecentAuth(), false);
  assert.equal(await env.kv.get(SEALED_KEY), undefined, 'no sealed session is stored');
  assert.equal(await env.kv.get(META_KEY), undefined, 'no account facts are stored');
  assert.equal(await env.store.idToken(), null);
  assert.equal(result.ok, false, JSON.stringify(result));
  return result;
}

test('a refresh answered after sign-out is dropped', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  env.fake.clock.advance(60 * 60 * 1000 - RENEW_BEFORE_MS + 1000);
  await signOutWhile(env, '/token', () => env.store.checkVerified());
});

test('a lookup answered after sign-out is dropped', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  await signOutWhile(env, 'accounts:lookup', () => env.store.dailyCheck({ force: true }));
});

test('a password change answered after sign-out is dropped', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  await signOutWhile(env, 'accounts:update', () => env.store.changePassword(PW2));
});

test('an added password answered after sign-out is dropped', async () => {
  const env = setup();
  env.fake.google.signInAs(account);
  assert.equal((await env.store.completeGoogle(await googleRound(env))).ok, true);
  await signOutWhile(env, 'accounts:signUp', () => env.store.addPassword(PW));
});

test('a password re-authentication answered after sign-out is dropped', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  await signOutWhile(env, 'accounts:signInWithPassword', () => env.store.reauthenticate(PW));
});

for (const intent of ['link', 'reauth']) {
  test(`a Google ${intent} answered after sign-out is dropped`, async () => {
    const env = setup();
    await verifiedPasswordUser(env);
    const cb = await googleRound(env, intent);
    await signOutWhile(env, 'accounts:signInWithIdp', () => env.store.completeGoogle(cb));
  });
}

test('an unlink answered after sign-out is reported as signed out', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  assert.equal((await env.store.completeGoogle(await googleRound(env, 'link'))).ok, true);
  const r = await signOutWhile(env, 'accounts:update', () => env.store.unlinkProvider('google.com'));
  assert.equal(r.code, 'signedOut');
});

test('a sign-up, a sign-in and a Google sign-in answered after sign-out sign nobody in', async () => {
  const up = setup();
  await signOutWhile(up, 'accounts:signUp', () => up.store.signUp(G, PW));
  const inn = setup();
  inn.fake.createUser({ email: G, password: PW, emailVerified: true });
  await signOutWhile(inn, 'accounts:signInWithPassword', () => inn.store.signIn(G, PW));
  const go = setup();
  const cb = await googleRound(go);
  await signOutWhile(go, 'accounts:signInWithIdp', () => go.store.completeGoogle(cb));
  assert.deepEqual(go.events, []);
});

test('the Google address of a flow begun before sign-out is not kept (3.7: clear pending flow state)', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  env.fake.google.signInAs(account);
  await signOutWhile(env, 'accounts:createAuthUri', () => env.store.beginGoogle({ intent: 'link' }));
  assert.equal(env.pending.get(), null);
});

test('a write still on its way at sign-out cannot put the session back', async () => {
  const kv = memKv();
  const put = kv.put;
  let slow = null;
  kv.put = async (k, v) => {
    if (slow && k === SEALED_KEY) { const s = slow; slow = null; s.arrived(); await s.gate; }
    return put(k, v);
  };
  const env = makeEnv({ fake: heldFake(), kv });
  await verifiedPasswordUser(env);
  let release;
  let arrived;
  const reached = new Promise((r) => { arrived = r; });
  slow = { arrived, gate: new Promise((r) => { release = r; }) };
  const running = env.store.reauthenticate(PW);
  await reached;
  const out = env.store.signOut();
  await new Promise((r) => setImmediate(r));
  release();
  await Promise.all([running, out]);
  assert.equal(await kv.get(SEALED_KEY), undefined);
  assert.equal(await kv.get(META_KEY), undefined);
});

test('a refresh still waiting from an ended session is not handed to the next one, and cannot end it', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  env.fake.clock.advance(60 * 60 * 1000);
  const h = env.fake.hold('/token');
  const old = env.store.idToken();
  await h.reached;
  await env.store.signOut();
  assert.equal((await env.store.signIn(G, PW)).ok, true);
  env.fake.clock.advance(60 * 60 * 1000);
  assert.ok(await env.store.idToken(), 'the new session refreshes on its own');
  h.release();
  assert.equal(await old, null);
  assert.equal(env.store.state().status, 'SignedIn');
});

const preexisting = (env) => env.fake.createUser({ email: G, password: PW, emailVerified: true });

test('3.4 step 4: the existing-account notice is stored before the calls that follow the sign-in', async () => {
  const env = setup();
  preexisting(env);
  const cb = await googleRound(env);
  const h = env.fake.hold('accounts:update'); // the profile removal, the first call after the sign-in
  const running = env.store.completeGoogle(cb);
  await h.reached;
  // the page goes away here: what a restart finds is what is stored now
  const again = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage });
  await again.store.init();
  assert.deepEqual([...again.store.state().existing.used], ['google.com']);
  h.release();
  assert.equal((await running).existing, true);
});

test('3.4 step 4: the notice survives a failed lookup, and an answer given meanwhile stays answered', async () => {
  const env = setup();
  preexisting(env);
  env.fake.inject('accounts:lookup', { networkError: true });
  const r = await env.store.completeGoogle(await googleRound(env));
  assert.equal(r.existing, true);
  assert.ok((await env.kv.get(META_KEY)).existing);

  const other = setup();
  preexisting(other);
  const cb = await googleRound(other);
  const h = other.fake.hold('accounts:lookup');
  const running = other.store.completeGoogle(cb);
  await h.reached;
  await other.store.acknowledgeExisting();
  h.release();
  assert.equal((await running).existing, false);
  assert.equal((await other.kv.get(META_KEY)).existing, undefined);
});

test('3.4 step 4: an answer without isNewUser still shows the notice to an install that never held the account', async () => {
  const fake = heldFake();
  const real = fake.fetch;
  fake.fetch = async (url, init) => {
    const res = await real(url, init);
    if (!String(url).includes('accounts:signInWithIdp')) return res;
    const body = await res.json();
    delete body.isNewUser;
    return new Response(JSON.stringify(body), { status: res.status, headers: res.headers });
  };
  const env = makeEnv({ fake });
  preexisting(env);
  assert.equal((await env.store.completeGoogle(await googleRound(env))).existing, true);
});

test('a lookup of an ended session cannot sign the next one out', async () => {
  const env = setup();
  await verifiedPasswordUser(env);
  env.fake.inject('accounts:lookup', { error: 'USER_NOT_FOUND' });
  const h = env.fake.hold('accounts:lookup');
  const old = env.store.dailyCheck({ force: true });
  await h.reached;
  await env.store.signOut();
  assert.equal((await env.store.signIn(G, PW)).ok, true);
  h.release();
  assert.equal((await old).ok, false);
  assert.equal(env.store.state().status, 'SignedIn');
});
