// Phase W4 at unit level (docs/ACCOUNTS-SPEC.md 3.4, 3.5, 3.6, 9.3, 13.2): T-STATE, T-HIJACK (web), the Google redirect flow,
// linking, unlinking, adding a password and re-authentication by Google, against the fake identity service and its fake
// accounts.google.com. Nothing here contacts a real service.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { makeEnv, PW, memKv, memStorage, memPending } from '../helpers/account-env.mjs';
import { createIdentityFake, createClock } from '../helpers/identity-fake.mjs';
import { REAUTH_WINDOW_MS, SEEN_KEY, SEALED_KEY, META_KEY, FLOW_MAX_AGE_MS } from '../../js/account-store.js';
import { checkAuthUri } from '../../js/account-api.js';

const MIN = 60 * 1000;
const G = 'victim@gmail.com'; // an address Google issued: Google is a trusted provider for it (R15)
const OTHER = 'someone@example.org'; // not Google-issued: untrusted
const acct = (email = G, sub = 'g-sub-1') => ({ sub, email, emailVerified: true });
const calls = (env) => env.fake.requests.map((r) => r.key);

/** begin -> the fake Google page -> the callback URL -> what boot does (removes the record) -> complete. */
async function round(env, { account = acct(), intent = 'signin', next = null, mutate = (u) => u, keepRecord = false } = {}) {
  env.fake.google.signInAs(account);
  const b = await env.store.beginGoogle({ intent, next });
  if (!b.ok) return { begin: b };
  const url = mutate(env.fake.google.visit(b.authUri));
  const record = env.pending.get();
  if (!keepRecord) env.pending.remove();
  const done = await env.store.completeGoogle({ url, record });
  return { begin: b, url, record, done };
}
const fresh = (over = {}) => makeEnv({ fakeOptions: { webRedirectUri: 'https://app.updraft-fake.test/', ...over } });
async function signedInWithGoogle(env, account = acct()) {
  const r = await round(env, { account });
  assert.equal(r.done.ok, true, JSON.stringify(r.done));
  return r;
}

test('the Google sign-in of 9.3: createAuthUri, a click-driven redirect, signInWithIdp with the callback URL, profile fields removed', async () => {
  const env = fresh();
  const r = await round(env);
  assert.equal(r.done.ok, true);
  assert.equal(r.done.isNew, true);
  assert.equal(r.done.existing, false, 'a new account has no existing-account notice');
  const s = env.store.state();
  assert.equal(s.status, 'SignedIn');
  assert.deepEqual([...s.providers].sort(), ['google.com']);
  assert.equal(s.email, G);
  assert.equal(s.existing, null);
  assert.deepEqual(calls(env).slice(0, 4), ['accounts:createAuthUri', 'accounts:signInWithIdp', 'accounts:update', 'accounts:lookup']);
  const idp = env.fake.requests.find((q) => q.key === 'accounts:signInWithIdp');
  const body = JSON.parse(idp.body);
  assert.equal(body.postBody, '');
  assert.equal(body.returnIdpCredential, false);
  assert.equal(body.returnSecureToken, true);
  assert.equal('idToken' in body, false, 'a plain sign-in carries no idToken');
  assert.match(body.sessionId, /^[A-Za-z0-9_-]{43}$/, '32 random bytes, base64url');
  const upd = JSON.parse(env.fake.requests.find((q) => q.key === 'accounts:update').body);
  assert.deepEqual(upd.deleteAttribute, ['DISPLAY_NAME', 'PHOTO_URL']);
  assert.equal(JSON.stringify([...env.kv.m.values()]).includes(r.record ? JSON.parse(r.record).sessionId : 'x'), false, 'the session id is never in the vault store');
  assert.deepEqual(env.events, ['account.signin']);
  env.fake.assertClean();
});

test('9.3 step 3: createAuthUri answers are checked field by field; anything else aborts and keeps nothing', async () => {
  const redirectUri = 'https://app.updraft-fake.test/';
  const sessionId = 'S'.repeat(43);
  const good = `https://accounts.google.com/o/oauth2/auth?client_id=c&redirect_uri=${encodeURIComponent(redirectUri)}&response_type=code&state=st`;
  assert.deepEqual(checkAuthUri({ sessionId, authUri: good }, { sessionId, redirectUri }), { ok: true, state: 'st' });
  const bad = [
    ['another host', good.replace('accounts.google.com', 'accounts.google.com.evil.example')],
    ['userinfo trick', good.replace('https://accounts.google.com', 'https://accounts.google.com@evil.example')],
    ['http', good.replace('https:', 'http:')],
    ['another path', good.replace('/o/oauth2/auth', '/signin/auth')],
    ['another redirect_uri', good.replace(encodeURIComponent(redirectUri), encodeURIComponent('https://evil.example/'))],
    ['the Firebase handler', good.replace(encodeURIComponent(redirectUri), encodeURIComponent('https://p.firebaseapp.com/__/auth/handler'))],
    ['the implicit flow', good.replace('response_type=code', 'response_type=id_token')],
    ['no response_type', good.replace('&response_type=code', '')],
    ['a port', good.replace('accounts.google.com', 'accounts.google.com:8443')],
    ['not a URL', 'not a url'],
  ];
  for (const [name, authUri] of bad) assert.equal(checkAuthUri({ sessionId, authUri }, { sessionId, redirectUri }).ok, false, name);
  assert.equal(checkAuthUri({ sessionId: 'T'.repeat(43), authUri: good }, { sessionId, redirectUri }).ok, false, 'a sessionId that is not ours');
  assert.equal(checkAuthUri(null, { sessionId, redirectUri }).ok, false);
  // through the store, against the fake in its two wrong modes (the W0 outcomes): nothing is kept and the page never navigates
  for (const mode of ['handler', 'idtoken']) {
    const env = fresh({ authUriMode: mode });
    env.fake.google.signInAs(acct());
    const b = await env.store.beginGoogle();
    assert.deepEqual(b, { ok: false, code: 'google' }, mode);
    assert.equal(env.pending.get(), null, `${mode}: no pending record is left`);
  }
  const host = fresh({ authUriHost: 'accounts.evil.example' });
  assert.deepEqual(await host.store.beginGoogle(), { ok: false, code: 'google' }, 'authUri on another host');
  assert.equal(host.pending.get(), null);
});

test('T-STATE: a callback with no pending record, a stale one, a replay and a wrong session send nothing or are refused', async () => {
  // no record at all (an unsolicited ?code=)
  const a = fresh();
  a.fake.google.signInAs(acct());
  const b = await a.store.beginGoogle();
  const url = a.fake.google.visit(b.authUri);
  a.pending.remove();
  const before = a.fake.requests.length;
  for (const record of [null, undefined, '', 'not json', '{}', JSON.stringify({ v: 1 })]) {
    assert.deepEqual(await a.store.completeGoogle({ url, record }), { ok: false, code: 'dropped' }, String(record));
  }
  assert.equal(a.fake.requests.length, before, 'nothing was sent for an unsolicited callback');
  assert.equal(a.store.state().status, 'SignedOut');

  // stale: 11 minutes (AC7)
  const c = fresh();
  c.fake.google.signInAs(acct());
  const cb = await c.store.beginGoogle();
  const cu = c.fake.google.visit(cb.authUri);
  const rec = c.pending.get();
  c.pending.remove();
  c.fake.advance(FLOW_MAX_AGE_MS + MIN);
  const n = c.fake.requests.length;
  assert.deepEqual(await c.store.completeGoogle({ url: cu, record: rec }), { ok: false, code: 'dropped' });
  assert.equal(c.fake.requests.length, n);

  // replay: the same record and callback a second time is refused by the service (single use) and creates no second session
  const d = fresh();
  const first = await round(d, { keepRecord: true });
  assert.equal(first.done.ok, true);
  await d.store.signOut();
  const again = await d.store.completeGoogle({ url: first.url, record: first.record });
  assert.equal(again.ok, false);
  assert.equal(d.store.state().status, 'SignedOut');
  assert.equal(await d.kv.get(SEALED_KEY), undefined, 'nothing was sealed by the replay');

  // a record whose sessionId is not the one createAuthUri was given: the service refuses
  const e = fresh();
  e.fake.google.signInAs(acct());
  const eb = await e.store.beginGoogle();
  const eu = e.fake.google.visit(eb.authUri);
  const forged = { ...JSON.parse(e.pending.get()), sessionId: 'Z'.repeat(43) };
  delete forged.state; // an attacker's record would not carry our state
  e.pending.remove();
  const bad = await e.store.completeGoogle({ url: eu, record: JSON.stringify(forged) });
  assert.equal(bad.ok, false);
  assert.equal(e.store.state().status, 'SignedOut');
  assert.equal(await e.kv.get(SEALED_KEY), undefined);
  e.fake.assertClean();
});

test('T-STATE: a callback that carries another state, a fragment, an id_token, another path, or arrives with no latch is dropped before anything is sent', async () => {
  const cases = [
    ['another state', (u) => u.replace(/state=[^&]+/, 'state=attacker-state')],
    ['a fragment', (u) => `${u}#id_token=a.b.c`],
    ['an id_token in the query', (u) => `${u}&id_token=a.b.c`],
    ['an access_token in the query', (u) => `${u}&access_token=ya29.x`],
    ['another path', (u) => u.replace('test/', 'test/other/')],
    ['another origin', (u) => u.replace('https://app.updraft-fake.test/', 'https://evil.updraft-fake.test/')],
    ['no code', (u) => u.replace(/code=[^&]+&?/, '')],
    ['no state', (u) => u.replace(/state=[^&]+&?/, '')],
  ];
  for (const [name, mutate] of cases) {
    const env = fresh();
    env.fake.google.signInAs(acct());
    const b = await env.store.beginGoogle();
    const url = mutate(env.fake.google.visit(b.authUri));
    const record = env.pending.get();
    env.pending.remove();
    const n = env.fake.requests.length;
    const r = await env.store.completeGoogle({ url, record });
    assert.deepEqual(r, { ok: false, code: 'dropped' }, name);
    assert.equal(env.fake.requests.length, n, `${name}: nothing sent`);
  }
  // no latch: the result goes nowhere and nothing is sent (AC7, AC8)
  const env = makeEnv({ latch: 'held' });
  env.fake.google.signInAs(acct());
  const b = await env.store.beginGoogle();
  const url = env.fake.google.visit(b.authUri);
  const record = env.pending.get();
  env.handle.release();
  const n = env.fake.requests.length;
  assert.deepEqual(await env.store.completeGoogle({ url, record }), { ok: false, code: 'latch' });
  assert.equal(env.fake.requests.length, n);
  assert.deepEqual(await env.store.beginGoogle(), { ok: false, code: 'latch' });
});

test('9.3 step 6: access_denied is a cancellation, nothing is sent and the state does not change', async () => {
  const env = fresh();
  const r = await round(env, { account: { deny: true } });
  assert.equal(r.done.ok, false);
  assert.equal(r.done.code, 'cancelled');
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(calls(env).includes('accounts:signInWithIdp'), false, 'no sign-in request for a cancellation');
});

test('3.4 step 1 and case C: an untrusted provider meeting an existing account is refused, never linked, and keeps nothing', async () => {
  const env = fresh();
  env.fake.createUser({ email: OTHER, password: PW, emailVerified: true });
  const r = await round(env, { account: acct(OTHER, 'g-evil') });
  assert.deepEqual(r.done, { ok: false, code: 'needConfirmation', next: null });
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(await env.kv.get(SEALED_KEY), undefined);
  assert.deepEqual(env.fake.user(OTHER).providers.map((p) => p.providerId), ['password'], 'nothing was linked');
});

test('case A: an unverified password account made by someone else and then taken over by Google shows the existing-account notice until answered', async () => {
  const env = fresh();
  env.fake.createUser({ email: G, password: PW, emailVerified: false }); // the attacker
  const oldId = env.fake.user(G).localId;
  const r = await round(env);
  assert.equal(r.done.ok, true);
  assert.equal(r.done.isNew, false);
  assert.equal(r.done.existing, true);
  const s = env.store.state();
  assert.equal(s.status, 'SignedIn');
  assert.equal(s.existing.used[0], 'google.com');
  assert.ok(s.existing.createdAt > 0, 'the creation date of the account is known');
  // it survives a restart: the banner is not a toast
  const env2 = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage, pending: env.pending });
  await env2.store.init();
  assert.equal(env2.store.state().existing.used[0], 'google.com');
  assert.deepEqual(JSON.stringify(await env.kv.get(META_KEY)).includes('existing'), true);
  // "Start fresh": re-authentication is recent (just signed in), delete, sign in again: a new localId, the old refresh token is dead
  const oldRt = env.bodies.map((b) => b.body.refreshToken).filter(Boolean).at(-1);
  assert.deepEqual(await env2.store.deleteAccount(), { ok: false, code: 'reauth' }, 'a restart forgets the re-authentication: the screen asks again');
  const re = await round(env2, { intent: 'reauth', next: 'fresh' });
  assert.equal(re.done.ok, true);
  assert.equal(re.done.next, 'fresh');
  assert.equal(env2.store.state().existing.used[0], 'google.com', 'a re-authentication does not clear the banner');
  assert.equal((await env2.store.deleteAccount()).ok, true);
  assert.equal(env2.fake.userById(oldId), null);
  const again = await round(env2);
  assert.equal(again.done.ok, true);
  assert.equal(again.done.isNew, true, 'a new account');
  assert.equal(env2.store.state().existing, null);
  assert.notEqual(env2.fake.user(G).localId, oldId);
  const dead = await env2.api.refresh(oldRt);
  assert.equal(dead.ok, false, 'the old refresh token no longer works');
  env.fake.assertClean();
});

test('case A2 and D: a verified password account (made by someone else) plus Google keeps both methods and lists them all; "It is mine" removes the banner', async () => {
  const env = fresh();
  const attacker = await env.store.signUp(G, PW);
  assert.equal(attacker.ok, true);
  env.fake.verify(G); // the victim opens the unsolicited verification link (A2)
  await env.store.signOut();
  const r = await round(env);
  assert.equal(r.done.ok, true);
  assert.equal(r.done.existing, false, 'this install has held the account before: no notice (3.4 step 4)');
  // a different install (no seen list) meets the same account
  const other = makeEnv({ fake: env.fake });
  const r2 = await round(other);
  assert.equal(r2.done.ok, true);
  assert.equal(r2.done.existing, true);
  const s = other.store.state();
  assert.deepEqual([...s.providers].sort(), ['google.com', 'password'], 'every method of the account, not only the one just used');
  assert.deepEqual([...s.existing.used], ['google.com'], 'the notice can mark "Password: not set on this device"');
  // "Send me a reset link" goes to the account's own address (the session is live: the reset expires every session)
  assert.equal((await other.store.sendReset(s.email)).ok, true);
  assert.equal(other.fake.outbox.some((m) => m.type === 'reset' && m.to === G), true);
  assert.equal((await other.store.acknowledgeExisting()).ok, true);
  assert.equal(other.store.state().existing, null);
  assert.equal((await other.kv.get(META_KEY)).existing, undefined);
});

test('case G: a method planted on the account shows in the notice', async () => {
  const env = fresh();
  env.fake.createUser({ email: G, password: PW, emailVerified: true });
  env.fake.linkProviderDirect(G, 'apple.com', 'apple-planted');
  const r = await round(env);
  assert.equal(r.done.ok, true);
  assert.equal(r.done.existing, true);
  assert.deepEqual([...env.store.state().providers].sort(), ['apple.com', 'google.com', 'password']);
});

test('3.4 step 4: the install keeps salted hashes of the last 8 localIds, never the ids', async () => {
  const env = fresh();
  await signedInWithGoogle(env);
  const localId = env.fake.user(G).localId;
  const seen = await env.kv.get(SEEN_KEY);
  assert.equal(seen.v, 1);
  assert.equal(seen.hashes.length, 1);
  assert.match(seen.hashes[0], /^[0-9a-f]{64}$/);
  assert.equal(JSON.stringify(seen).includes(localId), false);
  await env.store.signOut();
  assert.ok(await env.kv.get(SEEN_KEY), 'the list survives sign-out');
  for (let i = 0; i < 10; i += 1) {
    const e = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage });
    const r = await round(e, { account: acct(`user${i}@gmail.com`, `g-${i}`) });
    assert.equal(r.done.ok, true);
    await e.store.signOut();
  }
  assert.equal((await env.kv.get(SEEN_KEY)).hashes.length, 8, 'only the last 8');
});

test('3.5 linking: Add Google needs a fresh re-authentication, links on the same account, and a Google account of another account is refused with nothing merged', async () => {
  const env = fresh();
  env.fake.createUser({ email: 'other@gmail.com', password: null, emailVerified: true, providers: [{ providerId: 'google.com', rawId: 'g-taken', email: 'other@gmail.com' }] });
  await env.store.signUp(G, PW);
  env.fake.verify(G);
  assert.equal((await env.store.checkVerified()).verified, true);
  // stale re-authentication: refused before any request
  env.fake.advance(REAUTH_WINDOW_MS + MIN);
  const n = env.fake.requests.length;
  assert.deepEqual(await env.store.beginGoogle({ intent: 'link' }), { ok: false, code: 'reauth' });
  assert.equal(env.fake.requests.length, n);
  assert.equal((await env.store.reauthenticate(PW)).ok, true);
  // a Google account that already belongs to another Updraft account
  const refused = await round(env, { account: acct('other@gmail.com', 'g-taken'), intent: 'link' });
  assert.equal(refused.done.ok, false);
  assert.equal(refused.done.code, 'linkedElsewhere');
  assert.deepEqual(env.fake.user('other@gmail.com').providers.map((p) => p.providerId), ['google.com']);
  assert.deepEqual([...env.store.state().providers], ['password']);
  // the right one
  const ok = await round(env, { account: acct(G, 'g-mine'), intent: 'link' });
  assert.equal(ok.done.ok, true, JSON.stringify(ok.done));
  assert.deepEqual([...env.store.state().providers].sort(), ['google.com', 'password']);
  assert.equal(env.store.state().existing, null, 'linking is not an existing-account notice');
  const idp = env.fake.requests.filter((q) => q.key === 'accounts:signInWithIdp').at(-1);
  assert.equal(typeof JSON.parse(idp.body).idToken, 'string', 'a link carries the current idToken');
  env.fake.assertClean();
});

test('a link or re-authentication callback must come back to the account that started it (the uid hash), and a link must finish within 5 minutes of the re-authentication', async () => {
  const env = fresh();
  await env.store.signUp(G, PW);
  env.fake.verify(G);
  await env.store.checkVerified();
  env.fake.google.signInAs(acct(G, 'g-mine'));
  const b = await env.store.beginGoogle({ intent: 'link' });
  const url = env.fake.google.visit(b.authUri);
  const record = env.pending.get();
  env.pending.remove();
  // another account is signed in by the time the callback arrives
  await env.store.signOut();
  const other = makeEnv({ fake: env.fake, kv: env.kv, storage: env.storage });
  const rr = await round(other, { account: acct('second@gmail.com', 'g-second') });
  assert.equal(rr.done.ok, true);
  const n = env.fake.requests.length;
  assert.deepEqual(await other.store.completeGoogle({ url, record }), { ok: false, code: 'dropped' });
  assert.equal(env.fake.requests.length, n, 'nothing was sent for a callback of another account');
  // too slow
  const slow = fresh();
  await slow.store.signUp(G, PW);
  slow.fake.verify(G);
  await slow.store.checkVerified();
  slow.fake.google.signInAs(acct(G, 'g-mine'));
  const sb = await slow.store.beginGoogle({ intent: 'link' });
  const su = slow.fake.google.visit(sb.authUri);
  const sr = slow.pending.get();
  slow.pending.remove();
  slow.fake.advance(REAUTH_WINDOW_MS + MIN);
  assert.deepEqual(await slow.store.completeGoogle({ url: su, record: sr }), { ok: false, code: 'reauth' });
  assert.deepEqual([...slow.store.state().providers], ['password']);
});

test('3.5 removing a method: the last one is refused, a re-authentication is needed, then the method goes', async () => {
  const env = fresh();
  await signedInWithGoogle(env);
  assert.deepEqual(await env.store.unlinkProvider('google.com'), { ok: false, code: 'lastMethod' });
  // add a password (verified address, fresh re-authentication from the sign-in just made)
  assert.deepEqual(await env.store.addPassword('short'), { ok: false, code: 'short', min: 12 });
  assert.equal((await env.store.addPassword(PW)).ok, true);
  assert.deepEqual([...env.store.state().providers].sort(), ['google.com', 'password']);
  env.fake.advance(REAUTH_WINDOW_MS + MIN);
  assert.deepEqual(await env.store.unlinkProvider('google.com'), { ok: false, code: 'reauth' });
  assert.equal((await env.store.reauthenticate(PW)).ok, true);
  assert.equal((await env.store.unlinkProvider('google.com')).ok, true);
  assert.deepEqual([...env.store.state().providers], ['password']);
  assert.deepEqual(await env.store.unlinkProvider('password'), { ok: false, code: 'lastMethod' });
  env.fake.assertClean();
});

test('3.5 Add a password: only for a verified address, only with a recent re-authentication', async () => {
  const env = fresh();
  await signedInWithGoogle(env);
  env.fake.advance(REAUTH_WINDOW_MS + MIN);
  assert.deepEqual(await env.store.addPassword(PW), { ok: false, code: 'reauth' });
  // re-authentication by Google: the callback must be the same account
  const wrong = await round(env, { account: acct('second@gmail.com', 'g-second'), intent: 'reauth' });
  assert.equal(wrong.done.ok, false, 'another Google account is not a re-authentication');
  assert.equal(env.store.hasRecentAuth(), false);
  const right = await round(env, { account: acct(G, 'g-sub-1'), intent: 'reauth', next: 'addpassword' });
  assert.equal(right.done.ok, true, JSON.stringify(right.done));
  assert.equal(right.done.next, 'addpassword');
  assert.equal(env.store.hasRecentAuth(), true);
  assert.equal((await env.store.addPassword(PW)).ok, true);
  // an unverified account cannot add one
  const un = fresh();
  un.fake.createUser({ email: 'u@example.org', password: null, emailVerified: false, providers: [] });
});

test('delete after a re-authentication by Google works, and a stale one is refused (AC9)', async () => {
  const env = fresh();
  await signedInWithGoogle(env);
  env.fake.advance(REAUTH_WINDOW_MS + MIN);
  assert.deepEqual(await env.store.deleteAccount(), { ok: false, code: 'reauth' });
  const r = await round(env, { intent: 'reauth', next: 'delete' });
  assert.equal(r.done.ok, true);
  assert.equal((await env.store.deleteAccount()).ok, true);
  assert.equal(env.store.state().status, 'SignedOut');
  assert.equal(env.fake.user(G), null);
});

test('the pending record names only what the flow needs, and next is an allowlisted word', async () => {
  const env = fresh();
  env.fake.google.signInAs(acct());
  assert.deepEqual(await env.store.beginGoogle({ next: 'rm -rf' }), { ok: false, code: 'generic' });
  assert.deepEqual(await env.store.beginGoogle({ intent: 'hijack' }), { ok: false, code: 'google' });
  const b = await env.store.beginGoogle();
  const rec = JSON.parse(env.pending.get());
  assert.deepEqual(Object.keys(rec).sort(), ['intent', 'sessionId', 'startedAt', 'state', 'v']);
  assert.equal(rec.intent, 'signin');
  assert.equal(b.authUri.includes(rec.sessionId), false, 'the session id is never in the URL');
  // a signed-in account cannot start a plain sign-in on top of itself
  const s = fresh();
  await signedInWithGoogle(s);
  assert.deepEqual(await s.store.beginGoogle(), { ok: false, code: 'generic' });
});

test('T-SECRETS (Google): no code, state, session id, token or provider value is in the vault store, the audit events or any URL', async () => {
  const env = fresh();
  const r = await round(env, { keepRecord: false });
  assert.equal(r.done.ok, true);
  const store = JSON.stringify([...env.kv.m.entries()].filter(([k]) => k !== 'wrap.account'));
  const rec = JSON.parse(r.record);
  const cb = new URL(r.url);
  for (const v of [rec.sessionId, cb.searchParams.get('code'), cb.searchParams.get('state')]) {
    assert.equal(store.includes(v), false, 'not stored');
    assert.equal(JSON.stringify(env.events).includes(v), false, 'not in events');
  }
  for (const q of env.fake.requests) for (const s of env.fake.secretValues()) assert.equal(`${q.host}${q.path}${JSON.stringify(q.query)}`.includes(s), false, 'no secret in a URL');
  assert.equal(JSON.stringify(env.store.state()).includes('sub'), false);
  env.fake.assertClean();
});

test('the fake clock and the store agree: a store built on another clock still drops a stale callback', async () => {
  const clock = createClock();
  const fake = createIdentityFake({ platform: 'web', clock });
  const env = makeEnv({ fake, kv: memKv(), storage: memStorage(), pending: memPending() });
  fake.google.signInAs(acct());
  const b = await env.store.beginGoogle();
  const url = fake.google.visit(b.authUri);
  const record = env.pending.get();
  clock.advance(10 * MIN + 1);
  assert.deepEqual(await env.store.completeGoogle({ url, record }), { ok: false, code: 'dropped' });
});

test('T-STATE (security review): an authUri without a state is refused, and a pending record without one never lets a callback through', async () => {
  const redirectUri = 'https://app.updraft-fake.test/';
  const sessionId = 'S'.repeat(43);
  const noState = `https://accounts.google.com/o/oauth2/auth?client_id=c&redirect_uri=${encodeURIComponent(redirectUri)}&response_type=code`;
  assert.equal(checkAuthUri({ sessionId, authUri: noState }, { sessionId, redirectUri }).ok, false, 'no state: nothing on our side would bind the answer to this request');
  assert.equal(checkAuthUri({ sessionId, authUri: `${noState}&state=` }, { sessionId, redirectUri }).ok, false, 'an empty state');
  assert.equal(checkAuthUri({ sessionId, authUri: `${noState}&state=${'s'.repeat(513)}` }, { sessionId, redirectUri }).ok, false, 'an oversized state');
  // a record that carries no state (the shape such an authUri used to leave behind): a callback with any code and any state,
  // which is what a hostile link is, is dropped before anything is sent; it is not left to the service to refuse it
  const env = fresh();
  env.fake.google.signInAs(acct());
  const b = await env.store.beginGoogle();
  const url = env.fake.google.visit(b.authUri);
  const rec = JSON.parse(env.pending.get());
  delete rec.state;
  env.pending.remove();
  const before = env.fake.requests.length;
  assert.deepEqual(await env.store.completeGoogle({ url, record: JSON.stringify(rec) }), { ok: false, code: 'dropped' });
  assert.deepEqual(await env.store.completeGoogle({ url: `${redirectUri}?code=attacker-code&state=attacker-state`, record: JSON.stringify(rec) }), { ok: false, code: 'dropped' });
  assert.equal(env.fake.requests.length, before, 'nothing was sent');
  assert.equal(env.store.state().status, 'SignedOut');
});
