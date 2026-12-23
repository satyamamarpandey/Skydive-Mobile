// T-FLOWS, T-LATCH, T-RATE, T-ENUM, T-TOKEN (vault) and T-SECRETS at unit level (docs/ACCOUNTS-SPEC.md 13.2), against the
// fake identity service. Every flow of section 3 that phase W1 covers: sign-up, pending, verify, sign-in, reset, change
// password, delete (fresh and stale re-authentication), definitive versus transient refresh failure, sign-out.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { makeEnv, PW, PW2, memKv, memStorage } from '../helpers/account-env.mjs';
import { createIdentityFake } from '../helpers/identity-fake.mjs';
import { REAUTH_WINDOW_MS, SEALED_KEY, META_KEY, SEEN_KEY, DAILY_CHECK_MS } from '../../js/account-store.js';
import { LIMITER_KEY } from '../../js/account-rules.js';

const E = 'ada@example.org';
const MIN = 60 * 1000;

async function signedUp(env, email = E) {
  const r = await env.store.signUp(email, PW);
  assert.equal(r.ok, true, JSON.stringify(r));
  return r;
}
async function verified(env, email = E) {
  await signedUp(env, email);
  env.fake.verify(email);
  const r = await env.store.checkVerified();
  assert.deepEqual(r, { ok: true, verified: true });
}

test('sign-up: Pending, the refresh token sealed, one verification mail, nothing else sent', async () => {
  const env = makeEnv();
  const r = await signedUp(env);
  assert.equal(r.mailSent, true);
  const s = env.store.state();
  assert.deepEqual({ status: s.status, email: s.email, emailVerified: s.emailVerified, hasPassword: s.hasPassword }, { status: 'Pending', email: E, emailVerified: false, hasPassword: true });
  assert.equal(env.fake.outbox.length, 1);
  assert.equal(env.fake.outbox[0].type, 'verify');
  assert.deepEqual(env.fake.requests.map((q) => q.key), ['accounts:signUp', 'accounts:sendOobCode']);
  assert.deepEqual(env.events, ['account.signin']);
  const sealed = env.kv.m.get(SEALED_KEY);
  assert.equal(sealed.v, 1);
  const rt = env.bodies.find((b) => b.body.refreshToken).body.refreshToken;
  assert.equal(JSON.stringify(sealed).includes(rt), false, 'the sealed blob has no plaintext');
  assert.ok([...env.kv.m.keys()].every((k) => ['wrap.account', SEALED_KEY, META_KEY, SEEN_KEY].includes(k)), 'only the account keys in the vault store');
  assert.equal(env.kv.m.get('wrap.account').extractable, false);
  assert.deepEqual(env.kv.m.get(META_KEY), { v: 1, email: E, emailVerified: false, providers: ['password'], createdAt: env.kv.m.get(META_KEY).createdAt, lastCheck: 0 });
  env.fake.assertClean();
});

test('sign-up refuses a bad address and a weak password before any request (3.1, 3.10)', async () => {
  const env = makeEnv();
  assert.deepEqual(await env.store.signUp('not-an-email', PW), { ok: false, code: 'emailShape' });
  assert.deepEqual(await env.store.signUp(E, 'short'), { ok: false, code: 'short', min: 12 });
  assert.deepEqual(await env.store.signUp(E, E), { ok: false, code: 'derived' });
  assert.deepEqual(await env.store.signUp(E, 'password1234'), { ok: false, code: 'common' });
  assert.equal(env.fake.requests.length, 0);
  await env.store.loadPasswordPolicy();
  env.fake.options.passwordPolicy.minLength = 16;
  await env.store.loadPasswordPolicy();
  assert.equal(env.store.state().passwordMin, 16);
  assert.deepEqual(await env.store.signUp(E, 'q7w8e9r0t1y2z3'), { ok: false, code: 'short', min: 16 });
  env.fake.options.passwordPolicyAvailable = false;
  await env.store.loadPasswordPolicy();
  assert.equal(env.store.state().passwordMin, 12, 'a failed policy read falls back to the floor');
});

test('EMAIL_EXISTS gives the one sentence of 3.1 step 4 and creates nothing', async () => {
  const env = makeEnv();
  env.fake.createUser({ email: E, password: PW2 });
  assert.deepEqual(await env.store.signUp(E, PW), { ok: false, code: 'exists' });
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(env.kv.m.has(SEALED_KEY), false);
});

test('verification: "I have verified" is false until the hosted page was opened, then the state is SignedIn', async () => {
  const env = makeEnv();
  await signedUp(env);
  assert.deepEqual(await env.store.checkVerified(), { ok: true, verified: false });
  assert.equal(env.store.state().status, 'Pending');
  env.fake.verify(E);
  assert.deepEqual(await env.store.checkVerified(), { ok: true, verified: true });
  const s = env.store.state();
  assert.equal(s.status, 'SignedIn');
  assert.equal(s.emailVerified, true);
  assert.equal(env.kv.m.get(META_KEY).emailVerified, true);
  assert.deepEqual(s.providers, ['password']);
});

test('resend: one per 60 s and five per day, the first mail counted; no mail when the limiter says wait', async () => {
  const env = makeEnv();
  await signedUp(env);
  const again = await env.store.resendVerification();
  assert.equal(again.code, 'wait');
  assert.ok(again.waitMs > 0 && again.waitMs <= MIN);
  assert.equal(env.fake.outbox.length, 1);
  for (let i = 0; i < 4; i++) { env.fake.advance(MIN); assert.deepEqual(await env.store.resendVerification(), { ok: true }); }
  assert.equal(env.fake.outbox.length, 5);
  env.fake.advance(MIN);
  const day = await env.store.resendVerification();
  assert.equal(day.code, 'dayLimit');
  assert.equal(env.fake.outbox.length, 5);
});

test('sign-in: restores across an app restart from the sealed blob; the ID token is not stored anywhere', async () => {
  const a = makeEnv();
  await verified(a);
  const idTok = a.bodies.filter((b) => b.body.idToken).at(-1).body.idToken;
  const b = makeEnv({ fake: a.fake, kv: a.kv, storage: a.storage });
  assert.equal(b.store.state().status, 'SignedOut', 'nothing is read before init()');
  const s = await b.store.init();
  assert.deepEqual({ status: s.status, email: s.email }, { status: 'SignedIn', email: E });
  assert.equal(JSON.stringify([...a.kv.m.values()].map((v) => (v instanceof CryptoKey ? 'key' : v))).includes(idTok), false);
  const before = a.fake.requests.length;
  assert.ok(await b.store.idToken(), 'a fresh token comes from a refresh');
  assert.equal(a.fake.requests.length, before + 1);
  assert.equal(a.fake.requests.at(-1).key, 'token');
});

test('sign-in errors: unknown address, wrong password and a disabled user all give the one answer (T-ENUM, 3.2)', async () => {
  const env = makeEnv();
  env.fake.createUser({ email: E, password: PW, emailVerified: true });
  env.fake.createUser({ email: 'off@example.org', password: PW, emailVerified: true });
  env.fake.disable('off@example.org');
  const answers = [];
  for (const [email, pw] of [['nobody@example.org', PW], [E, 'wrong wrong wrong'], ['off@example.org', PW]]) {
    env.fake.advance(5 * MIN);
    answers.push(await env.store.signIn(email, pw));
  }
  assert.deepEqual(answers, [{ ok: false, code: 'credentials' }, { ok: false, code: 'credentials' }, { ok: false, code: 'credentials' }]);
  assert.equal(env.store.state().status, 'SignedOut');
  env.fake.options.enumerationProtection = false; // an older project: the service itself says EMAIL_NOT_FOUND / INVALID_PASSWORD
  env.fake.advance(5 * MIN);
  assert.deepEqual(await env.store.signIn('nobody@example.org', PW), { ok: false, code: 'credentials' });
  env.fake.advance(5 * MIN);
  assert.deepEqual(await env.store.signIn(E, 'wrong wrong wrong'), { ok: false, code: 'credentials' });
});

test('password reset: the same answer for an existing and an unknown address; only the existing one gets a mail (T-ENUM, 3.3)', async () => {
  const env = makeEnv();
  env.fake.createUser({ email: E, password: PW, emailVerified: true });
  const a = await env.store.sendReset(E);
  env.fake.advance(MIN);
  const b = await env.store.sendReset('nobody@example.org');
  assert.deepEqual(a, { ok: true });
  assert.deepEqual(b, { ok: true });
  assert.deepEqual(env.fake.outbox.map((m) => [m.to, m.type]), [[E, 'reset']]);
  assert.deepEqual(await env.store.sendReset('x'), { ok: false, code: 'emailShape' });
  env.fake.inject('accounts:sendOobCode', { error: 'SOMETHING_UNEXPECTED' });
  env.fake.advance(MIN);
  assert.deepEqual(await env.store.sendReset(E), { ok: true }, 'an unexpected service error still shows the same sentence');
  env.fake.inject('accounts:sendOobCode', { networkError: true });
  env.fake.advance(MIN);
  assert.deepEqual(await env.store.sendReset(E), { ok: false, code: 'network' });
  env.fake.inject('accounts:sendOobCode', { error: 'TOO_MANY_ATTEMPTS_TRY_LATER' });
  env.fake.advance(MIN);
  assert.deepEqual(await env.store.sendReset(E), { ok: false, code: 'tooMany' });
  assert.equal(env.fake.requests.some((q) => q.key === 'accounts:createAuthUri'), false, 'no enumeration lookup, ever');
});

test('reset limiter: one per 60 s, five per day', async () => {
  const env = makeEnv();
  assert.deepEqual(await env.store.sendReset(E), { ok: true });
  assert.equal((await env.store.sendReset(E)).code, 'wait');
  for (let i = 0; i < 4; i++) { env.fake.advance(MIN); assert.equal((await env.store.sendReset(E)).ok, true); }
  env.fake.advance(MIN);
  assert.equal((await env.store.sendReset(E)).code, 'dayLimit');
});

test('change password: needs a recent re-authentication; the new pair is stored; the old refresh token dies (R15)', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.advance(REAUTH_WINDOW_MS + 1);
  assert.equal(env.store.hasRecentAuth(), false);
  assert.deepEqual(await env.store.changePassword(PW2), { ok: false, code: 'reauth' });
  assert.deepEqual(await env.store.reauthenticate('wrong wrong wrong'), { ok: false, code: 'credentials' });
  env.fake.advance(5000);
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: true });
  assert.equal(env.store.hasRecentAuth(), true);
  assert.deepEqual(await env.store.changePassword('short'), { ok: false, code: 'short', min: 12 });
  const oldRt = env.bodies.filter((b) => b.body.refreshToken || b.body.refresh_token).map((b) => b.body.refreshToken || b.body.refresh_token).at(-1);
  assert.equal(env.fake.hasRefreshToken(oldRt), true, 'the refresh token in use before the change');
  assert.deepEqual(await env.store.changePassword(PW2), { ok: true });
  assert.equal(env.fake.hasRefreshToken(oldRt), true, 'the fake keeps old tokens in its table...');
  const refreshed = await env.api.refresh(oldRt);
  assert.equal(refreshed.ok, false, '...but they no longer work after a password change');
  assert.equal(env.store.state().status, 'SignedIn');
  // the stored pair is the new one: a restart still works
  const b = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage });
  assert.equal((await b.store.init()).status, 'SignedIn');
  assert.ok(await b.store.idToken());
  env.fake.advance(10 * MIN);
  assert.equal((await makeEnv({ fake: env.fake }).store.signIn(E, PW2)).ok, true, 'the new password works');
});

test('re-authentication must be the same account (localId equal) and counts only for 5 minutes (AC9)', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.createUser({ email: 'other@example.org', password: PW2, emailVerified: true });
  const other = await env.api.signInWithPassword({ email: 'other@example.org', password: PW2 });
  assert.equal(other.ok, true);
  env.fake.advance(REAUTH_WINDOW_MS + 1);
  assert.equal(env.store.hasRecentAuth(), false);
  // the service answers the re-authentication with ANOTHER account's tokens: nothing is taken from it
  env.fake.inject('accounts:signInWithPassword', { body: other.data });
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: false, code: 'mismatch' });
  assert.equal(env.store.hasRecentAuth(), false, 'no freshness was earned');
  assert.equal(env.store.state().email, E);
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: true });
  assert.equal(env.store.hasRecentAuth(), true);
  env.fake.advance(REAUTH_WINDOW_MS);
  assert.equal(env.store.hasRecentAuth(), true, 'exactly 5 minutes is still inside');
  env.fake.advance(1);
  assert.equal(env.store.hasRecentAuth(), false);
  assert.deepEqual(await env.store.deleteAccount(), { ok: false, code: 'reauth' });
  assert.deepEqual(await env.store.changePassword(PW2), { ok: false, code: 'reauth' });
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: true });
  env.store.forgetRecentAuth();
  assert.equal(env.store.hasRecentAuth(), false, 'closing the screen forgets it');
});

test('delete: refused without a fresh re-authentication, then the record is gone, the device is signed out and wiped', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.advance(REAUTH_WINDOW_MS + 1000);
  assert.deepEqual(await env.store.deleteAccount(), { ok: false, code: 'reauth' });
  assert.equal(env.fake.users().length, 1);
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: true });
  assert.deepEqual(await env.store.deleteAccount(), { ok: true });
  assert.equal(env.fake.users().length, 0);
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(env.kv.m.has(SEALED_KEY) || env.kv.m.has(META_KEY) || env.kv.m.has('wrap.account'), false, 'sealed blob, display data and vault key are all gone');
  assert.ok(env.events.includes('account.deleted'));
  assert.equal(env.signedOut.n, 1, 'the sign-out hook ran');
});

test('delete with a stale sign-in on the service side: CREDENTIAL_TOO_OLD_LOGIN_AGAIN sends the person back to re-authentication once', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.inject('accounts:delete', { error: 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN' });
  assert.deepEqual(await env.store.deleteAccount(), { ok: false, code: 'reauth' });
  assert.equal(env.store.hasRecentAuth(), false, 'the local claim of freshness is dropped too');
  assert.equal(env.fake.users().length, 1);
  assert.deepEqual(await env.store.reauthenticate(PW), { ok: true });
  assert.deepEqual(await env.store.deleteAccount(), { ok: true });
});

test('delete offline: the answer is the offline sentence and nothing changes', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.setMode('offline');
  assert.deepEqual(await env.store.deleteAccount(), { ok: false, code: 'offline' });
  assert.equal(env.store.state().status, 'SignedIn');
  assert.equal(env.kv.m.has(SEALED_KEY), true);
});

test('sign-out works offline, with the service hanging, and without the latch (AC3)', async () => {
  const env = makeEnv({ latch: 'free' });
  const online = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage });
  await verified(online);
  env.fake.setMode('hang');
  const before = env.fake.requests.length;
  const t0 = Date.now();
  const b = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage, latch: 'free' });
  await b.store.init();
  assert.equal(b.store.state().status, 'SignedIn');
  assert.deepEqual(await b.store.signOut(), { ok: true });
  assert.ok(Date.now() - t0 < 1000);
  assert.equal(env.fake.requests.length, before, 'no request');
  assert.equal(b.store.state().status, 'SignedOut');
  assert.equal(b.kv.m.has('wrap.account'), false);
  assert.deepEqual(b.events, ['account.signout']);
  assert.equal(b.signedOut.n, 1);
  assert.equal((await b.store.signOut()).ok, true, 'signing out twice is fine');
  assert.deepEqual(b.events, ['account.signout'], 'and logs once');
});

test('refresh failures: a network failure or 5xx keeps the session; the four definitive ones sign out (3.7, 2.2)', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.advance(56 * MIN);
  const tokenCalls = () => env.fake.requests.filter((q) => q.key === 'token').length;
  const t0 = tokenCalls();
  for (const spec of [{ networkError: true }, { status: 503 }]) {
    env.fake.inject('token', spec, { times: 3 });
    assert.equal(await env.store.idToken(), null);
    assert.equal(env.store.state().status, 'SignedIn', JSON.stringify(spec));
    assert.equal(env.kv.m.has(SEALED_KEY), true);
  }
  assert.equal(tokenCalls() - t0, 6, 'three attempts per trigger, then it waits');
  assert.ok(await env.store.idToken(), 'the next trigger works');
  for (const code of ['TOKEN_EXPIRED', 'USER_DISABLED', 'USER_NOT_FOUND', 'INVALID_REFRESH_TOKEN']) {
    const e = makeEnv();
    await verified(e);
    e.fake.advance(56 * MIN);
    e.fake.inject('token', { error: code });
    assert.equal(await e.store.idToken(), null, code);
    assert.equal(e.store.state().status, 'SignedOut', code);
    assert.equal(e.kv.m.has(SEALED_KEY), false, code);
    assert.equal(e.signedOut.n, 1, code);
  }
});

test('refresh is single flight: five callers, one request', async () => {
  const env = makeEnv();
  await verified(env);
  env.fake.advance(56 * MIN);
  const n = env.fake.requests.length;
  const toks = await Promise.all([1, 2, 3, 4, 5].map(() => env.store.idToken()));
  assert.equal(env.fake.requests.length, n + 1);
  assert.ok(toks.every((t) => t && t === toks[0]));
  assert.equal(await env.store.idToken(), toks[0], 'with more than 5 minutes left nothing is requested');
  assert.equal(env.fake.requests.length, n + 1);
  env.fake.advance(56 * MIN);
  assert.notEqual(await env.store.idToken(), toks[0], 'under 5 minutes left: renewed');
});

test('a user removed or disabled at the service signs this device out at the next daily check; the check runs once a day and not during a run', async () => {
  let running = false;
  const env = makeEnv();
  env.store; // eslint-disable-line no-unused-expressions
  await verified(env);
  let n = env.fake.requests.length;
  assert.deepEqual(await env.store.dailyCheck(), { ok: true }, 'first check: lastCheck is 0');
  assert.equal(env.fake.requests.length, n + 2, 'one refresh, one lookup');
  n = env.fake.requests.length;
  assert.deepEqual(await env.store.dailyCheck(), { ok: true, skipped: true });
  env.fake.advance(DAILY_CHECK_MS - 1);
  assert.equal((await env.store.dailyCheck()).skipped, true);
  assert.equal(env.fake.requests.length, n);
  env.fake.advance(1);
  assert.deepEqual(await env.store.dailyCheck(), { ok: true });
  env.fake.disable(E);
  env.fake.advance(DAILY_CHECK_MS);
  assert.equal((await env.store.dailyCheck()).ok, false);
  assert.equal(env.store.state().status, 'SignedOut');
  // not during a run
  const busy = makeEnv();
  const store2 = (await import('../../js/account-store.js')).createAccountStore({
    api: busy.api, vault: busy.vault, kv: busy.kv, latch: busy.latch, limiter: busy.limiter, projectId: busy.fake.options.projectId, now: busy.fake.clock.now, isRunActive: () => running,
  });
  await busy.store.signUp(E, PW);
  await store2.init();
  running = true;
  const m = busy.fake.requests.length;
  assert.deepEqual(await store2.dailyCheck({ force: true }), { ok: true, skipped: true });
  assert.equal(busy.fake.requests.length, m);
  // a network failure at the daily check changes nothing
  running = false;
  busy.fake.setMode('offline');
  assert.equal((await store2.dailyCheck({ force: true })).code, 'network');
  assert.equal(store2.state().status, 'Pending');
});

test('the vault: a tampered sealed blob, a missing key or a wrong shape signs out and wipes (T-TOKEN)', async () => {
  for (const damage of [
    (kv) => { const s = kv.m.get(SEALED_KEY); const u = Buffer.from(s.ct, 'base64'); u[0] ^= 1; kv.m.set(SEALED_KEY, { ...s, ct: u.toString('base64') }); },
    (kv) => kv.m.delete('wrap.account'),
    (kv) => kv.m.set(SEALED_KEY, { v: 9, iv: 'x', ct: 'y' }),
    (kv) => kv.m.set(SEALED_KEY, 'garbage'),
  ]) {
    const a = makeEnv();
    await verified(a);
    damage(a.kv);
    const b = makeEnv({ fake: a.fake, kv: a.kv, storage: a.storage });
    assert.equal((await b.store.init()).status, 'SignedOut');
    assert.equal(b.kv.m.has(SEALED_KEY), false);
    assert.equal(b.kv.m.has('wrap.account'), false);
  }
});

test('the key vault and the account vault cannot open each other\'s blobs (separate key name and AAD, 4.2)', async () => {
  const { createVault } = await import('../../js/vault.js');
  const { webcrypto } = await import('node:crypto');
  const kv = memKv();
  const keys = createVault({ kv, subtle: webcrypto.subtle });
  const acct = createVault({ kv, aad: 'updraft.account.v1', keyName: 'wrap.account', subtle: webcrypto.subtle });
  const a = await acct.seal({ rt: 'r', uid: 'u' });
  const k = await keys.seal({ openai: 'sk-1' });
  assert.deepEqual(await acct.open(a), { rt: 'r', uid: 'u' });
  assert.deepEqual(await keys.open(k), { openai: 'sk-1' });
  assert.notEqual(kv.m.get('wrap'), kv.m.get('wrap.account'));
  // same key, other AAD: refuses
  const sameKeyOtherAad = createVault({ kv, aad: 'something.else', keyName: 'wrap.account', subtle: webcrypto.subtle });
  assert.equal(await sameKeyOtherAad.open(a), null);
  kv.m.set('wrap', kv.m.get('wrap.account'));
  assert.equal(await keys.open(a), null, 'even with the same key bytes the AAD differs');
  await acct.destroy();
  assert.equal(kv.m.has('wrap.account'), false);
  assert.equal(kv.m.has('wrap'), true, 'destroying the account vault leaves the key vault alone');
});

test('the latch (AC7, AC8): no screen open means no sign-in, sign-up, reset, verify, delete; and a result that arrives after the screen closed is dropped', async () => {
  const env = makeEnv({ latch: 'free' });
  for (const [name, call] of [
    ['signUp', () => env.store.signUp(E, PW)], ['signIn', () => env.store.signIn(E, PW)], ['sendReset', () => env.store.sendReset(E)],
    ['reauthenticate', () => env.store.reauthenticate(PW)], ['changePassword', () => env.store.changePassword(PW2)],
    ['deleteAccount', () => env.store.deleteAccount()], ['checkVerified', () => env.store.checkVerified()], ['resend', () => env.store.resendVerification()],
  ]) assert.deepEqual(await call(), { ok: false, code: 'latch' }, name);
  assert.equal(env.fake.requests.length, 0);
  // release while a request is in flight
  const slow = makeEnv();
  let release;
  const gate = new Promise((r) => { release = r; });
  const realFetch = slow.fake.fetch.bind(slow.fake);
  slow.api = null;
  const { createAuthApi } = await import('../../js/account-api.js');
  const { createAccountStore } = await import('../../js/account-store.js');
  const api = createAuthApi({ apiKey: slow.fake.options.apiKey, fetch: async (u, i) => { const r = await realFetch(u, i); await gate; return r; } });
  const store = createAccountStore({ api, vault: slow.vault, kv: slow.kv, latch: slow.latch, limiter: slow.limiter, projectId: slow.fake.options.projectId, now: slow.fake.clock.now });
  const p = store.signUp(E, PW);
  await new Promise((r) => setTimeout(r, 20));
  slow.handle.release();
  release();
  assert.deepEqual(await p, { ok: false, code: 'latch' });
  assert.equal(store.state().status, 'SignedOut');
  assert.equal(slow.kv.m.has(SEALED_KEY), false, 'the result went nowhere');
});

test('one operation at a time: a double submit is refused, not sent twice', async () => {
  const env = makeEnv();
  const [a, b] = await Promise.all([env.store.signUp(E, PW), env.store.signUp(E, PW)]);
  assert.equal([a, b].filter((r) => r.ok).length, 1);
  assert.equal([a, b].find((r) => !r.ok).code, 'busy');
  assert.equal(env.fake.requests.filter((q) => q.key === 'accounts:signUp').length, 1);
});

test('rate limits: failures back off 1 s, 2 s without a request in between; TOO_MANY_ATTEMPTS pauses 5 minutes; no automatic retry (T-RATE)', async () => {
  const env = makeEnv();
  env.fake.createUser({ email: E, password: PW, emailVerified: true });
  assert.deepEqual(await env.store.signIn(E, 'wrong wrong wrong'), { ok: false, code: 'credentials' });
  const n = env.fake.requests.length;
  const w = await env.store.signIn(E, PW);
  assert.equal(w.code, 'wait');
  assert.ok(w.waitMs > 0 && w.waitMs <= 1000);
  assert.equal(env.fake.requests.length, n, 'the correct password was not even sent during the wait');
  env.fake.advance(1000);
  assert.deepEqual(await env.store.signIn(E, 'wrong again again'), { ok: false, code: 'credentials' });
  assert.equal((await env.store.signIn(E, PW)).waitMs, 2000);
  env.fake.advance(2000);
  env.fake.inject('accounts:signInWithPassword', { error: 'TOO_MANY_ATTEMPTS_TRY_LATER' });
  assert.deepEqual(await env.store.signIn(E, PW), { ok: false, code: 'tooMany' });
  const n2 = env.fake.requests.length;
  env.fake.advance(299 * 1000);
  assert.equal((await env.store.signIn(E, PW)).code, 'wait');
  assert.equal(env.fake.requests.length, n2);
  env.fake.advance(1000);
  assert.equal((await env.store.signIn(E, PW)).ok, true, 'after 5 minutes it goes through');
  // a network failure on a password request is not retried
  const e2 = makeEnv();
  e2.fake.createUser({ email: E, password: PW, emailVerified: true });
  e2.fake.inject('accounts:signInWithPassword', { networkError: true }, { times: 5 });
  assert.deepEqual(await e2.store.signIn(E, PW), { ok: false, code: 'network' });
  assert.equal(e2.fake.requests.filter((q) => q.key === 'accounts:signInWithPassword').length, 1);
});

test('an account with a second factor is refused politely and nothing is kept (3.8)', async () => {
  const env = makeEnv();
  env.fake.createUser({ email: E, password: PW, emailVerified: true });
  env.fake.enableTotp(E);
  assert.deepEqual(await env.store.signIn(E, PW), { ok: false, code: 'mfa' });
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(env.kv.m.has(SEALED_KEY), false);
  assert.deepEqual(env.events, []);
});

test('a token the service sends for another project or another account is refused, not stored (4.3)', async () => {
  const env = makeEnv();
  const { createAccountStore } = await import('../../js/account-store.js');
  const wrongProject = createAccountStore({ api: env.api, vault: env.vault, kv: env.kv, latch: env.latch, limiter: env.limiter, projectId: 'some-other-project', now: env.fake.clock.now });
  assert.deepEqual(await wrongProject.signUp(E, PW), { ok: false, code: 'generic' });
  assert.equal(wrongProject.state().status, 'SignedOut');
  assert.equal(env.kv.m.has(SEALED_KEY), false);
});

test('T-SECRETS (unit): after a full session no token, code or password is in any result, event, stored plain value or limiter record', async () => {
  const env = makeEnv();
  const results = [];
  results.push(await env.store.signUp(E, PW));
  results.push(await env.store.signIn(E, 'wrong wrong wrong'));
  env.fake.verify(E);
  results.push(await env.store.checkVerified());
  results.push(await env.store.sendReset(E));
  env.fake.advance(5 * MIN);
  results.push(await env.store.reauthenticate(PW));
  results.push(await env.store.changePassword(PW2));
  results.push(await env.store.resendVerification());
  results.push(env.store.state());
  results.push(await env.store.deleteAccount());
  const plain = JSON.stringify({ results, events: env.events, limiter: [...env.storage.m.entries()], kv: [...env.kv.m.entries()].map(([k, v]) => [k, v instanceof CryptoKey ? 'CryptoKey' : v]) });
  const secrets = env.fake.secretValues();
  assert.ok(secrets.length > 10);
  for (const s of secrets) {
    if (s === E) continue;
    assert.equal(plain.includes(s), false, `a secret value (${s.slice(0, 6)}…) leaked`);
  }
  assert.equal(plain.includes('wrong wrong wrong'), false);
  assert.ok(env.storage.m.has(LIMITER_KEY));
  env.fake.assertClean();
});

test('init never throws: unreadable storage leaves the store signed out and wipes nothing', async () => {
  const env = makeEnv();
  await verified(env);
  const broken = { ...env.kv, get: async () => { throw new Error('IndexedDB is not available'); } };
  const b = makeEnv({ fake: env.fake, kv: broken, storage: env.storage });
  assert.equal((await b.store.init()).status, 'SignedOut');
  assert.equal(env.kv.m.has(SEALED_KEY), true);
});
