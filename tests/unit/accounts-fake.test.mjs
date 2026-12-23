// The fake identity service tests itself (docs/ACCOUNTS-SPEC.md 13.1, phase AC0b): every request invariant has a request that
// breaks it, every flow of section 3 runs against it, and cases A to G of 3.6 are scripted. If the fake is wrong every
// platform's account tests are wrong, so these tests are the first acceptance gate.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import {
  createIdentityFake, InvariantError, FAKE_API_KEY, FAKE_HOSTS, FAKE_START_MS, toolkitUrl, tokenUrl, GOOGLE_TOKEN_URL, jsonInit, formInit, reverseClientId, totpCode,
} from '../helpers/identity-fake.mjs';
import { validateAccountsConfig } from '../../scripts/accounts-config.mjs';

const PW = 'correct horse battery staple 1';
const PW2 = 'another long passphrase 2';
const sha256hex = (s) => createHash('sha256').update(s).digest('hex');
const sha256url = (s) => createHash('sha256').update(s).digest('base64url');
const SESSION = 'S'.repeat(43);

/** A conforming client's calls, one per row of table 2.2. */
function api(fake, extra = {}) {
  const post = async (method, body, init = {}, v = 'v1') => {
    const r = await fake.fetch(toolkitUrl(method, fake.options.apiKey, v), jsonInit(body, { ...extra, ...init }));
    return { status: r.status, body: await r.json() };
  };
  return {
    post,
    signUp: (email, password = PW) => post('accounts:signUp', { email, password, returnSecureToken: true }),
    signIn: (email, password = PW) => post('accounts:signInWithPassword', { email, password, returnSecureToken: true }),
    lookup: (idToken) => post('accounts:lookup', { idToken }),
    verifyMail: (idToken, locale = 'en') => post('accounts:sendOobCode', { requestType: 'VERIFY_EMAIL', idToken }, { headers: { 'x-firebase-locale': locale } }),
    resetMail: (email, locale = 'en') => post('accounts:sendOobCode', { requestType: 'PASSWORD_RESET', email }, { headers: { 'x-firebase-locale': locale } }),
    changePassword: (idToken, password) => post('accounts:update', { idToken, password, returnSecureToken: true }),
    unlink: (idToken, ids) => post('accounts:update', { idToken, deleteProvider: ids }),
    dropProfile: (idToken) => post('accounts:update', { idToken, deleteAttribute: ['DISPLAY_NAME', 'PHOTO_URL'] }),
    del: (idToken) => post('accounts:delete', { idToken }),
    addPassword: (idToken, email, password = PW) => post('accounts:signUp', { idToken, email, password, returnSecureToken: true }),
    idp: (postBody, idToken) => post('accounts:signInWithIdp', { requestUri: 'http://localhost', postBody, returnSecureToken: true, returnIdpCredential: false, ...(idToken ? { idToken } : {}) }),
    google: (token, idToken) => post('accounts:signInWithIdp', { requestUri: 'http://localhost', postBody: `id_token=${token}&providerId=google.com`, returnSecureToken: true, returnIdpCredential: false, ...(idToken ? { idToken } : {}) }),
    apple: (token, rawNonce, idToken) => post('accounts:signInWithIdp', { requestUri: 'http://localhost', postBody: `id_token=${token}&providerId=apple.com&nonce=${rawNonce}`, returnSecureToken: true, returnIdpCredential: false, ...(idToken ? { idToken } : {}) }),
    refresh: async (refreshToken) => {
      const r = await fake.fetch(tokenUrl(fake.options.apiKey), formInit({ grant_type: 'refresh_token', refresh_token: refreshToken }, extra));
      return { status: r.status, body: await r.json() };
    },
    policy: async () => {
      const r = await fake.fetch(`https://${FAKE_HOSTS.toolkit}/v2/passwordPolicy?key=${fake.options.apiKey}`, { method: 'GET', redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin', ...extra });
      return { status: r.status, body: await r.json() };
    },
  };
}
const msg = (r) => r.body.error?.message ?? '';

// ---------- the defaults agree with the config validator ----------

test('the fake\'s default key, client ids and redirect are accepted by the config validator', () => {
  const f = createIdentityFake();
  const r = validateAccountsConfig({
    schema: 1, projectId: f.options.projectId,
    web: { apiKey: f.options.apiKey, redirectUri: f.options.webRedirectUri.replace('.test/', '.net/'), google: true },
    android: { apiKey: f.options.apiKey, googleServerClientId: f.options.webClientId },
    ios: { apiKey: f.options.apiKey, guide: { googleClientId: f.options.iosClientIds[0], apple: true }, controller: { googleClientId: f.options.iosClientIds[1], apple: true } },
  });
  assert.deepEqual(r.errors, []);
  assert.equal(FAKE_API_KEY.length, 39);
});

// ---------- request invariants (13.1): each one has a request that breaks it ----------

const BAD = {
  'a host that is not an API host (the Google sign-in page is never requested by Updraft code)': (f) => f.fetch(`https://${FAKE_HOSTS.google}/o/oauth2/auth`, { method: 'GET', redirect: 'error' }),
  'appleid.apple.com': (f) => f.fetch(`https://${FAKE_HOSTS.apple}/auth/keys`, { method: 'GET', redirect: 'error' }),
  'another host entirely': (f) => f.fetch(`https://evil.example/v1/accounts:signUp?key=${FAKE_API_KEY}`, jsonInit({ email: 'a@b.co', password: PW, returnSecureToken: true })),
  'http instead of https': (f) => f.fetch(`http://${FAKE_HOSTS.toolkit}/v1/accounts:signUp?key=${FAKE_API_KEY}`, jsonInit({ email: 'a@b.co', password: PW, returnSecureToken: true })),
  'an explicit port': (f) => f.fetch(`https://${FAKE_HOSTS.toolkit}:8443/v1/accounts:signUp?key=${FAKE_API_KEY}`, jsonInit({ email: 'a@b.co', password: PW, returnSecureToken: true })),
  'a GET on a POST method': (f) => f.fetch(toolkitUrl('accounts:lookup'), { method: 'GET', redirect: 'error' }),
  'a PUT': (f) => f.fetch(toolkitUrl('accounts:lookup'), { ...jsonInit({ idToken: 'x' }), method: 'PUT' }),
  'a JSON method sent as a form': (f) => f.fetch(toolkitUrl('accounts:lookup'), formInit({ idToken: 'x' })),
  'a form method sent as JSON': (f) => f.fetch(tokenUrl(), jsonInit({ grant_type: 'refresh_token', refresh_token: 'x' })),
  'a body that is not an object': (f) => f.fetch(toolkitUrl('accounts:lookup'), { ...jsonInit({}), body: '[1]' }),
  'a second query parameter': (f) => f.fetch(`${toolkitUrl('accounts:lookup')}&alt=json`, jsonInit({ idToken: 'x' })),
  'no API key': (f) => f.fetch(`https://${FAKE_HOSTS.toolkit}/v1/accounts:lookup`, jsonInit({ idToken: 'x' })),
  'the key under another name': (f) => f.fetch(`https://${FAKE_HOSTS.toolkit}/v1/accounts:lookup?api_key=${FAKE_API_KEY}`, jsonInit({ idToken: 'x' })),
  'the API key in a header': (f) => f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: 'x' }, { headers: { 'x-goog-api-key': FAKE_API_KEY } })),
  'the API key in the body': (f) => f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: FAKE_API_KEY })),
  'the API key in the path': (f) => f.fetch(`https://${FAKE_HOSTS.toolkit}/v1/${FAKE_API_KEY}/accounts:lookup?key=${FAKE_API_KEY}`, jsonInit({ idToken: 'x' })),
  'a JWT-shaped value in the URL': (f) => f.fetch(`${toolkitUrl('accounts:lookup')}#`.replace('#', '') + '&x=eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4eHh4eHh4eCJ9.c2lnbmF0dXJl', jsonInit({ idToken: 'x' })),
  'a token in the path': (f) => f.fetch(`https://${FAKE_HOSTS.toolkit}/v1/accounts:lookup/eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4eHh4eHh4eCJ9.c2lnbmF0dXJl?key=${FAKE_API_KEY}`, jsonInit({ idToken: 'x' })),
  'a code in the query': (f) => f.fetch(`${toolkitUrl('accounts:lookup')}&code=4/0abcdefghijklmnop`, jsonInit({ idToken: 'x' })),
  'credentials in the URL': (f) => f.fetch(`https://u:p@${FAKE_HOSTS.toolkit}/v1/accounts:lookup?key=${FAKE_API_KEY}`, jsonInit({ idToken: 'x' })),
  'an unknown body field': (f) => f.fetch(toolkitUrl('accounts:signInWithPassword'), jsonInit({ email: 'a@b.co', password: PW, returnSecureToken: true, deviceId: 'abc' })),
  'an unknown method': (f) => f.fetch(toolkitUrl('accounts:signInAnonymously'), jsonInit({ returnSecureToken: true })),
  'createAuthUri with identifier (the enumeration lookup)': (f) => f.fetch(toolkitUrl('accounts:createAuthUri'), jsonInit({ identifier: 'a@b.co', continueUri: f.options.webRedirectUri })),
  'a client secret to Google\'s token endpoint': (f) => f.fetch(GOOGLE_TOKEN_URL, formInit({ client_id: 'x', code: 'y', code_verifier: 'z', grant_type: 'authorization_code', redirect_uri: 'r', client_secret: 'GOCSPX-nope' })),
  'a query on Google\'s token endpoint': (f) => f.fetch(`${GOOGLE_TOKEN_URL}?key=${FAKE_API_KEY}`, formInit({ client_id: 'x', code: 'y', code_verifier: 'z', grant_type: 'authorization_code', redirect_uri: 'r' })),
  'a missing X-Firebase-Locale on sendOobCode': (f) => f.fetch(toolkitUrl('accounts:sendOobCode'), jsonInit({ requestType: 'PASSWORD_RESET', email: 'a@b.co' })),
  'X-Firebase-Locale on another method': (f) => f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: 'x' }, { headers: { 'x-firebase-locale': 'en' } })),
  'VERIFY_EMAIL with an email': (f) => f.fetch(toolkitUrl('accounts:sendOobCode'), jsonInit({ requestType: 'VERIFY_EMAIL', idToken: 'x', email: 'a@b.co' }, { headers: { 'x-firebase-locale': 'en' } })),
  'a cookie header': (f) => f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: 'x' }, { headers: { cookie: 'a=b' } })),
  'following redirects': (f) => f.fetch(toolkitUrl('accounts:lookup'), { ...jsonInit({ idToken: 'x' }), redirect: 'follow' }),
  'no redirect option at all': (f) => f.fetch(toolkitUrl('accounts:lookup'), { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{"idToken":"x"}' }),
  'a body over 64 KiB': (f) => f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: 'x'.repeat(70000) })),
  'signUp without returnSecureToken': (f) => f.fetch(toolkitUrl('accounts:signUp'), jsonInit({ email: 'a@b.co', password: PW })),
  'signInWithIdp with returnIdpCredential true': (f) => f.fetch(toolkitUrl('accounts:signInWithIdp'), jsonInit({ requestUri: 'http://localhost', postBody: 'id_token=a&providerId=google.com', returnSecureToken: true, returnIdpCredential: true })),
  'a postBody field the spec does not list': (f) => f.fetch(toolkitUrl('accounts:signInWithIdp'), jsonInit({ requestUri: 'http://localhost', postBody: 'id_token=a&providerId=google.com&access_token=b', returnSecureToken: true })),
  'a nonce in a Google postBody': (f) => f.fetch(toolkitUrl('accounts:signInWithIdp'), jsonInit({ requestUri: 'http://localhost', postBody: 'id_token=a&providerId=google.com&nonce=n', returnSecureToken: true })),
  'an Apple postBody without the raw nonce': (f) => f.fetch(toolkitUrl('accounts:signInWithIdp'), jsonInit({ requestUri: 'http://localhost', postBody: 'id_token=a&providerId=apple.com', returnSecureToken: true })),
  'sessionId together with a postBody': (f) => f.fetch(toolkitUrl('accounts:signInWithIdp'), jsonInit({ requestUri: 'https://x/', postBody: 'id_token=a&providerId=google.com', sessionId: SESSION, returnSecureToken: true })),
  'deleteAttribute with another attribute': (f) => f.fetch(toolkitUrl('accounts:update'), jsonInit({ idToken: 'x', deleteAttribute: ['EMAIL'] })),
  'a password change without returnSecureToken': (f) => f.fetch(toolkitUrl('accounts:update'), jsonInit({ idToken: 'x', password: PW })),
};

test('every invariant: a request that breaks it is recorded and throws InvariantError; nothing is answered', async () => {
  for (const [what, call] of Object.entries(BAD)) {
    const f = createIdentityFake();
    await assert.rejects(() => call(f), (e) => e instanceof InvariantError && e.violations.length > 0, what);
    assert.ok(f.violations.length > 0, `${what}: recorded`);
    assert.throws(() => f.assertClean(), InvariantError, `${what}: assertClean fails`);
    f.clearViolations();
    f.assertClean();
  }
});

test('with strict off a violation is recorded but the call still goes through (for tests that probe the fake itself)', async () => {
  const f = createIdentityFake({ strict: false });
  const r = await f.fetch(toolkitUrl('accounts:lookup'), { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{"idToken":"x"}' });
  assert.equal(r.status, 400);
  assert.ok(f.violations.some((v) => /redirect/.test(v)));
});

test('a conforming request breaks nothing, and the fake answers like the service', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const r = await a.signUp('person@example.com');
  assert.equal(r.status, 200);
  f.assertClean();
  assert.equal(f.requests.length, 1);
  assert.equal(f.requests[0].query.key, FAKE_API_KEY);
});

test('platform headers of 6.4: Android needs package + upper-case SHA-1, iOS the bundle id, web the strict-origin referrer policy', async () => {
  const body = { email: 'a@example.com', password: PW, returnSecureToken: true };
  const and = createIdentityFake({ platform: 'android' });
  await assert.rejects(() => and.fetch(toolkitUrl('accounts:signUp'), jsonInit(body)), /X-Android-Package/);
  await assert.rejects(() => and.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { headers: { 'x-android-package': 'dev.updraft.android', 'x-android-cert': 'ab:cd' } })), /SHA-1/);
  await assert.rejects(() => and.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { headers: { 'x-android-package': 'dev.updraft.android', 'x-android-cert': 'a'.repeat(40) } })), /SHA-1/, 'lower-case is refused');
  const okInit = jsonInit(body, { headers: { 'x-android-package': 'dev.updraft.android', 'x-android-cert': 'AB'.repeat(20) }, credentials: undefined });
  assert.equal((await and.fetch(toolkitUrl('accounts:signUp'), okInit)).status, 200);
  const ios = createIdentityFake({ platform: 'ios' });
  await assert.rejects(() => ios.fetch(toolkitUrl('accounts:signUp'), jsonInit(body)), /X-Ios-Bundle-Identifier/);
  assert.equal((await ios.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { headers: { 'x-ios-bundle-identifier': 'dev.updraft.ios' } }))).status, 200);
  const web = createIdentityFake({ platform: 'web' });
  await assert.rejects(() => web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { referrerPolicy: 'no-referrer' })), /referrerPolicy/);
  await assert.rejects(() => web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { credentials: 'include' })), /credentials/);
  await assert.rejects(() => web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { cache: 'default' })), /cache/);
  assert.equal((await web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body))).status, 200);
  // only iOS talks to Google's token endpoint
  await assert.rejects(() => web.fetch(GOOGLE_TOKEN_URL, formInit({ client_id: 'x', code: 'y', code_verifier: 'z', grant_type: 'authorization_code', redirect_uri: 'r' })), /iOS only/);
});

test('API key restrictions behave like the console: a wrong key, a wrong package or certificate, a wrong bundle id, a wrong referrer are refused by the service', async () => {
  const body = { email: 'a@example.com', password: PW, returnSecureToken: true };
  const f = createIdentityFake();
  const wrong = await f.fetch(toolkitUrl('accounts:signUp', `AIza${'X'.repeat(35)}`), jsonInit(body));
  assert.equal(wrong.status, 400);
  const and = createIdentityFake({ platform: 'android', allowedAndroid: { packageName: 'dev.updraft.android', certs: ['AB'.repeat(20)] } });
  const h = (pkg, cert) => jsonInit(body, { headers: { 'x-android-package': pkg, 'x-android-cert': cert } });
  assert.equal((await and.fetch(toolkitUrl('accounts:signUp'), h('dev.updraft.android', 'CD'.repeat(20)))).status, 403);
  assert.equal((await and.fetch(toolkitUrl('accounts:signUp'), h('com.other', 'AB'.repeat(20)))).status, 403);
  assert.equal((await and.fetch(toolkitUrl('accounts:signUp'), h('dev.updraft.android', 'AB'.repeat(20)))).status, 200);
  const ios = createIdentityFake({ platform: 'ios', allowedIosBundles: ['dev.updraft.ios'] });
  assert.equal((await ios.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { headers: { 'x-ios-bundle-identifier': 'dev.other' } }))).status, 403);
  const web = createIdentityFake({ platform: 'web', allowedReferrer: 'https://app.updraft-fake.test/' });
  assert.equal((await web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body))).status, 403, 'no Referer header is sent by the node fetch: blocked like an unrestricted referrer');
  assert.equal((await web.fetch(toolkitUrl('accounts:signUp'), jsonInit(body, { headers: { referer: 'https://app.updraft-fake.test/' } }))).status, 200);
});

// ---------- flows of section 3 ----------

test('sign-up, verification mail, verify, lookup: the account is unverified until the hosted page is opened', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('Person@Example.com');
  assert.equal(up.status, 200);
  assert.equal(up.body.email, 'person@example.com');
  assert.ok(up.body.idToken && up.body.refreshToken);
  assert.equal(up.body.expiresIn, '3600');
  let lk = await a.lookup(up.body.idToken);
  assert.equal(lk.body.users[0].emailVerified, false);
  assert.deepEqual(lk.body.users[0].providerUserInfo.map((p) => p.providerId), ['password']);
  assert.equal((await a.verifyMail(up.body.idToken, 'de')).status, 200);
  assert.equal(f.outbox.length, 1);
  assert.deepEqual({ to: f.outbox[0].to, type: f.outbox[0].type, locale: f.outbox[0].locale }, { to: 'person@example.com', type: 'verify', locale: 'de' });
  f.verify('person@example.com');
  lk = await a.lookup(up.body.idToken);
  assert.equal(lk.body.users[0].emailVerified, true, 'the same ID token sees it (lookup reads the account)');
  assert.throws(() => f.verify('person@example.com'), /no verification mail/, 'single use');
  f.assertClean();
});

test('sign-up errors: EMAIL_EXISTS, weak password under the policy, invalid email, daily and hourly limits', async () => {
  const f = createIdentityFake();
  const a = api(f);
  assert.equal((await a.signUp('a@example.com')).status, 200);
  assert.equal(msg(await a.signUp('A@example.com', PW2)), 'EMAIL_EXISTS');
  assert.match(msg(await a.signUp('b@example.com', 'short')), /^PASSWORD_DOES_NOT_MEET_REQUIREMENTS/);
  assert.equal(msg(await a.signUp('not-an-email')), 'INVALID_EMAIL');
  const lax = createIdentityFake({ passwordPolicy: null });
  assert.match(msg(await api(lax).signUp('b@example.com', '12345')), /^WEAK_PASSWORD/);
  assert.equal((await api(lax).signUp('b@example.com', '123456')).status, 200);
  const limited = createIdentityFake({ perIpPerHour: { signUp: 2, createAuthUri: 120 } });
  const l = api(limited);
  await l.signUp('a1@example.com'); await l.signUp('a2@example.com');
  assert.equal(msg(await l.signUp('a3@example.com')), 'TOO_MANY_ATTEMPTS_TRY_LATER');
  limited.advance(3600000);
  assert.equal((await l.signUp('a3@example.com')).status, 200, 'the hour rolls over');
  const off = createIdentityFake({ passwordSignIn: false });
  assert.equal(msg(await api(off).signUp('a@example.com')), 'OPERATION_NOT_ALLOWED');
});

test('sign-in: one error for unknown address, wrong password; a disabled user is USER_DISABLED; with enumeration protection off the codes differ', async () => {
  const f = createIdentityFake();
  const a = api(f);
  await a.signUp('a@example.com');
  assert.equal(msg(await a.signIn('nobody@example.com')), 'INVALID_LOGIN_CREDENTIALS');
  assert.equal(msg(await a.signIn('a@example.com', 'wrong password here')), 'INVALID_LOGIN_CREDENTIALS');
  assert.equal((await a.signIn('a@example.com')).status, 200);
  f.disable('a@example.com');
  assert.equal(msg(await a.signIn('a@example.com')), 'USER_DISABLED');
  const open = createIdentityFake({ enumerationProtection: false });
  const o2 = api(open);
  await o2.signUp('a@example.com');
  assert.equal(msg(await o2.signIn('nobody@example.com')), 'EMAIL_NOT_FOUND');
  assert.equal(msg(await o2.signIn('a@example.com', 'wrong password here')), 'INVALID_PASSWORD');
});

test('T-ENUM at the service: reset answers the same for a known and an unknown address and sends mail only to the real one', async () => {
  const f = createIdentityFake();
  const a = api(f);
  await a.signUp('known@example.com');
  const known = await a.resetMail('known@example.com');
  const unknown = await a.resetMail('unknown@example.com');
  assert.equal(known.status, 200);
  assert.equal(unknown.status, 200);
  assert.deepEqual(Object.keys(known.body).sort(), Object.keys(unknown.body).sort());
  assert.deepEqual(f.outbox.map((m) => m.to), ['known@example.com']);
  const open = createIdentityFake({ enumerationProtection: false });
  assert.equal(msg(await api(open).resetMail('unknown@example.com')), 'EMAIL_NOT_FOUND');
});

test('refresh: rotation (the old refresh token dies), the new ID token works, auth_time is kept', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  f.advance(1800000);
  const r1 = await a.refresh(up.body.refreshToken);
  assert.equal(r1.status, 200);
  assert.notEqual(r1.body.refresh_token, up.body.refreshToken);
  assert.equal(r1.body.id_token, r1.body.access_token);
  assert.equal(msg(await a.refresh(up.body.refreshToken)), 'INVALID_REFRESH_TOKEN', 'single use: a second refresh with the old token fails');
  const claims = JSON.parse(Buffer.from(r1.body.id_token.split('.')[1], 'base64url'));
  assert.equal(claims.auth_time, Math.floor(FAKE_START_MS / 1000), 'a refresh does not renew the sign-in time');
  assert.ok(claims.iat > claims.auth_time);
  assert.equal((await a.lookup(r1.body.id_token)).status, 200);
  const keep = createIdentityFake({ rotateRefresh: false });
  const k = api(keep);
  const u = await k.signUp('a@example.com');
  assert.equal((await k.refresh(u.body.refreshToken)).body.refresh_token, u.body.refreshToken);
  assert.equal(msg(await a.refresh('garbage')), 'INVALID_REFRESH_TOKEN');
});

test('the ID token is a well-formed three-part JWT with the claims of 4.3 and the fake rejects an edited or expired one', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  const [h, p, s] = up.body.idToken.split('.');
  const head = JSON.parse(Buffer.from(h, 'base64url'));
  const c = JSON.parse(Buffer.from(p, 'base64url'));
  assert.equal(head.alg, 'RS256');
  assert.equal(c.iss, `https://securetoken.google.com/${f.options.projectId}`);
  assert.equal(c.aud, f.options.projectId);
  assert.equal(c.sub, up.body.localId);
  assert.ok(c.sub.length > 0 && c.sub.length <= 128);
  assert.equal(c.exp - c.iat, 3600);
  assert.ok(c.auth_time <= c.iat);
  const edited = `${h}.${Buffer.from(JSON.stringify({ ...c, email: 'x@example.com' })).toString('base64url')}.${s}`;
  assert.equal(msg(await a.lookup(edited)), 'INVALID_ID_TOKEN');
  assert.equal(msg(await a.lookup('a.b.c')), 'INVALID_ID_TOKEN');
  assert.equal(msg(await a.lookup('nonsense')), 'INVALID_ID_TOKEN');
  f.advance(3600 * 1000 + 1000);
  assert.equal(msg(await a.lookup(up.body.idToken)), 'TOKEN_EXPIRED');
});

test('change password: the response carries a new pair, every old token expires (R15), the old password stops working', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  const other = await a.signIn('a@example.com'); // a second device
  const ch = await a.changePassword(up.body.idToken, PW2);
  assert.equal(ch.status, 200);
  assert.ok(ch.body.idToken && ch.body.refreshToken);
  assert.equal(msg(await a.lookup(up.body.idToken)), 'TOKEN_EXPIRED');
  assert.equal(msg(await a.refresh(other.body.refreshToken)), 'TOKEN_EXPIRED', 'T-FLOWS: the old refresh token then fails');
  assert.equal(msg(await a.signIn('a@example.com', PW)), 'INVALID_LOGIN_CREDENTIALS');
  assert.equal((await a.signIn('a@example.com', PW2)).status, 200);
  assert.equal((await a.lookup(ch.body.idToken)).status, 200);
  assert.match(msg(await a.changePassword(ch.body.idToken, 'short')), /^PASSWORD_DOES_NOT_MEET/);
});

test('the hosted reset page: sets the password, verifies the address and expires every session', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  assert.throws(() => f.reset('a@example.com', PW2), /no reset mail/);
  await a.resetMail('a@example.com', 'fr');
  assert.equal(f.outbox.at(-1).locale, 'fr');
  f.reset('a@example.com', PW2);
  assert.equal(f.user('a@example.com').emailVerified, true);
  assert.equal(msg(await a.refresh(up.body.refreshToken)), 'TOKEN_EXPIRED');
  assert.equal((await a.signIn('a@example.com', PW2)).status, 200);
  await a.resetMail('a@example.com');
  assert.throws(() => f.reset('a@example.com', 'short'), /refuses that password/);
});

test('email quotas: verification and reset mails are limited per day and the day rolls over', async () => {
  const f = createIdentityFake({ emailsPerDay: { verify: 2, reset: 1 } });
  const a = api(f);
  const up = await a.signUp('a@example.com');
  assert.equal((await a.verifyMail(up.body.idToken)).status, 200);
  assert.equal((await a.verifyMail(up.body.idToken)).status, 200);
  assert.match(msg(await a.verifyMail(up.body.idToken)), /^TOO_MANY_ATTEMPTS_TRY_LATER/);
  assert.equal((await a.resetMail('a@example.com')).status, 200);
  assert.match(msg(await a.resetMail('a@example.com')), /^TOO_MANY_ATTEMPTS_TRY_LATER/);
  f.advance(86400000);
  assert.equal((await a.resetMail('a@example.com')).status, 200);
});

test('password policy endpoint: minimum length, and a project without one answers CONFIGURATION_NOT_FOUND', async () => {
  const f = createIdentityFake();
  const p = await api(f).policy();
  assert.equal(p.status, 200);
  assert.equal(p.body.customStrengthOptions.minPasswordLength, 12);
  assert.equal(p.body.enforcementState, 'ENFORCE');
  assert.equal(msg(await api(createIdentityFake({ passwordPolicyAvailable: false })).policy()), 'CONFIGURATION_NOT_FOUND');
  assert.equal((await api(createIdentityFake({ passwordPolicy: { enforce: true, minLength: 16 } })).policy()).body.customStrengthOptions.minPasswordLength, 16);
});

test('delete: needs a recent sign-in (CREDENTIAL_TOO_OLD_LOGIN_AGAIN), then the account and every refresh token are gone', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  f.advance(6 * 60 * 1000);
  assert.equal(msg(await a.del(up.body.idToken)), 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN');
  const fresh = await a.signIn('a@example.com'); // re-authentication
  assert.equal(fresh.body.localId, up.body.localId);
  assert.equal((await a.del(fresh.body.idToken)).status, 200);
  assert.equal(msg(await a.refresh(fresh.body.refreshToken)), 'USER_NOT_FOUND');
  assert.equal(msg(await a.refresh(up.body.refreshToken)), 'USER_NOT_FOUND');
  assert.equal(msg(await a.lookup(fresh.body.idToken)), 'USER_NOT_FOUND');
  assert.equal(msg(await a.signIn('a@example.com')), 'INVALID_LOGIN_CREDENTIALS');
  assert.equal(f.users().length, 0);
});

test('a disabled user: refresh answers USER_DISABLED (definitive), lookup reports disabled:true', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  f.disable('a@example.com');
  assert.equal(msg(await a.refresh(up.body.refreshToken)), 'USER_DISABLED');
  assert.equal((await a.lookup(up.body.idToken)).body.users[0].disabled, true);
});

test('unlink and profile removal: deleteProvider removes one method; the last one may not be sent; deleteAttribute drops name and photo', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('Pat@gmail.com');
  await a.verifyMail(up.body.idToken);
  f.verify('pat@gmail.com');
  const tok = f.google.idToken({ sub: 'g-pat', email: 'pat@gmail.com', name: 'Pat Example', picture: 'https://example.com/p.png' });
  const g = await a.google(tok);
  assert.equal(g.body.isNewUser, false);
  assert.equal(g.body.displayName, 'Pat Example');
  let lk = (await a.lookup(g.body.idToken)).body.users[0];
  assert.equal(lk.displayName, 'Pat Example');
  assert.deepEqual(lk.providerUserInfo.map((p) => p.providerId).sort(), ['google.com', 'password']);
  assert.equal((await a.dropProfile(g.body.idToken)).status, 200);
  lk = (await a.lookup(g.body.idToken)).body.users[0];
  assert.equal(lk.displayName, undefined);
  assert.equal(lk.photoUrl, undefined);
  assert.equal((await a.unlink(g.body.idToken, ['google.com'])).status, 200);
  await assert.rejects(() => a.unlink(g.body.idToken, ['password']), /last method/);
  f.clearViolations();
  assert.equal(msg(await a.unlink(g.body.idToken, ['apple.com'])), 'NO_SUCH_PROVIDER');
});

test('adding a password to a Google account: needs the idToken form, refuses an unverified address in the client, EMAIL_EXISTS when one exists', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const g = await a.google(f.google.idToken({ sub: 'g1', email: 'gg@gmail.com' }));
  assert.equal(g.body.isNewUser, true);
  assert.equal(g.body.emailVerified, true);
  const add = await a.addPassword(g.body.idToken, 'gg@gmail.com');
  assert.equal(add.status, 200);
  assert.deepEqual(f.snapshot()[0].providers, ['google.com', 'password']);
  assert.equal(msg(await a.addPassword(add.body.idToken, 'gg@gmail.com')), 'EMAIL_EXISTS');
  assert.equal((await a.signIn('gg@gmail.com')).status, 200);
  const up = await a.signUp('plain@example.com');
  await assert.rejects(() => a.addPassword(up.body.idToken, 'plain@example.com'), /unverified/);
  f.clearViolations();
  await assert.rejects(() => a.addPassword(g.body.idToken, 'other@gmail.com'), /own email/);
});

// ---------- error injection, offline, hang ----------

test('error injection per method: a code, a 5xx, a network error, once or several times, after a skip', async () => {
  const f = createIdentityFake();
  const a = api(f);
  f.inject('accounts:signInWithPassword', { error: 'TOO_MANY_ATTEMPTS_TRY_LATER' });
  assert.equal(msg(await a.signIn('a@example.com')), 'TOO_MANY_ATTEMPTS_TRY_LATER');
  assert.equal(msg(await a.signIn('a@example.com')), 'INVALID_LOGIN_CREDENTIALS', 'times defaults to 1');
  f.inject('token', { status: 503 }, { times: 2 });
  const up = await a.signUp('a@example.com');
  assert.equal((await a.refresh(up.body.refreshToken)).status, 503);
  assert.equal((await a.refresh(up.body.refreshToken)).status, 503);
  assert.equal((await a.refresh(up.body.refreshToken)).status, 200, 'the refresh token was not consumed by the failures');
  f.inject('accounts:lookup', { networkError: true });
  await assert.rejects(() => a.lookup(up.body.idToken), /fetch failed/);
  f.inject('*', { error: 'USER_DISABLED' }, { skip: 1 });
  assert.equal((await a.signIn('a@example.com')).status, 200);
  assert.equal(msg(await a.signIn('a@example.com')), 'USER_DISABLED');
  f.inject('accounts:lookup', { body: { weird: true }, status: 200 });
  assert.deepEqual((await a.lookup(up.body.idToken)).body, { weird: true });
  f.clearInjections();
  f.inject('token', { error: 'INVALID_REFRESH_TOKEN' });
  assert.equal(msg(await a.refresh('x')), 'INVALID_REFRESH_TOKEN');
});

test('offline rejects like fetch; hang never answers but obeys the client\'s abort (T-OFFLINE)', async () => {
  const f = createIdentityFake();
  const a = api(f);
  f.setMode('offline');
  await assert.rejects(() => a.signUp('a@example.com'), /offline/);
  f.setMode('hang');
  const ac = new AbortController();
  const p = f.fetch(toolkitUrl('accounts:signUp'), jsonInit({ email: 'a@example.com', password: PW, returnSecureToken: true }, { signal: ac.signal }));
  let settled = false;
  p.then(() => { settled = true; }, () => { settled = true; });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(settled, false, 'hangs');
  ac.abort();
  await assert.rejects(p, { name: 'AbortError' });
  const pre = new AbortController();
  pre.abort();
  await assert.rejects(f.fetch(toolkitUrl('accounts:signUp'), jsonInit({ email: 'b@example.com', password: PW, returnSecureToken: true }, { signal: pre.signal })), { name: 'AbortError' });
  f.inject('accounts:lookup', { hang: true });
  f.setMode('online');
  const ac2 = new AbortController();
  const h = f.fetch(toolkitUrl('accounts:lookup'), jsonInit({ idToken: 'x' }, { signal: ac2.signal }));
  setTimeout(() => ac2.abort(), 10);
  await assert.rejects(h, { name: 'AbortError' });
  assert.equal(f.users().length, 0, 'nothing was created while the fake was unreachable');
});

// ---------- 3.6: cases A to G ----------

const googleSignIn = async (f, email, sub, extra = {}) => api(f).google(f.google.idToken({ sub, email, ...extra }));

test('T-HIJACK case A: the classic pre-hijack. The trusted provider overwrites the attacker\'s password; the attacker\'s refresh token may still work (unverified); start fresh gives a new localId and kills every old token', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const attacker = await a.signUp('victim@gmail.com', 'attackers own passphrase 1');
  const attackerLocal = attacker.body.localId;
  const g = await googleSignIn(f, 'victim@gmail.com', 'g-victim');
  assert.equal(g.status, 200);
  assert.equal(g.body.isNewUser, false, 'the account already existed');
  assert.equal(g.body.localId, attackerLocal, 'the victim lands in the account the attacker created');
  assert.equal(g.body.emailVerified, true);
  const lk = (await a.lookup(g.body.idToken)).body.users[0];
  assert.deepEqual(lk.providerUserInfo.map((p) => p.providerId), ['google.com'], 'the password method is gone');
  assert.equal(typeof lk.createdAt, 'string');
  assert.equal(msg(await a.signIn('victim@gmail.com', 'attackers own passphrase 1')), 'INVALID_LOGIN_CREDENTIALS');
  const alive = await a.refresh(attacker.body.refreshToken);
  assert.equal(alive.status, 200, 'the docs do not say the attacker\'s session is revoked: the fake models it alive');
  // start fresh: re-authenticate, delete, sign in again
  const re = await googleSignIn(f, 'victim@gmail.com', 'g-victim');
  assert.equal((await a.del(re.body.idToken)).status, 200);
  const fresh = await googleSignIn(f, 'victim@gmail.com', 'g-victim');
  assert.equal(fresh.body.isNewUser, true);
  assert.notEqual(fresh.body.localId, attackerLocal);
  assert.equal(msg(await a.refresh(alive.body.refresh_token)), 'USER_NOT_FOUND', 'every old refresh token dies');
  // and the other model of the service
  const strict = createIdentityFake({ revokeOnOverwrite: true });
  const sa = api(strict);
  const at2 = await sa.signUp('victim@gmail.com', 'attackers own passphrase 1');
  await googleSignIn(strict, 'victim@gmail.com', 'g-victim');
  assert.equal(msg(await sa.refresh(at2.body.refreshToken)), 'TOKEN_EXPIRED');
});

test('T-HIJACK case A2: the victim opens the attacker\'s verification link; the address is verified, the attacker\'s password stays, a later Google sign-in keeps both methods', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const attacker = await a.signUp('victim@gmail.com', 'attackers own passphrase 1');
  await a.verifyMail(attacker.body.idToken);
  f.verify('victim@gmail.com'); // "the victim" (or an agent in the victim's mail app) opens the link
  assert.equal(f.user('victim@gmail.com').emailVerified, true);
  const g = await googleSignIn(f, 'victim@gmail.com', 'g-victim');
  assert.equal(g.body.localId, attacker.body.localId);
  const lk = (await a.lookup(g.body.idToken)).body.users[0];
  assert.deepEqual(lk.providerUserInfo.map((p) => p.providerId).sort(), ['google.com', 'password'], 'the existing-account notice must list both');
  assert.equal((await a.signIn('victim@gmail.com', 'attackers own passphrase 1')).status, 200, 'the attacker can still sign in');
  // send me a reset link: the real owner resets, which expires every session including the attacker's
  await a.resetMail('victim@gmail.com');
  f.reset('victim@gmail.com', PW2);
  assert.equal(msg(await a.refresh(attacker.body.refreshToken)), 'TOKEN_EXPIRED');
  assert.equal(msg(await a.signIn('victim@gmail.com', 'attackers own passphrase 1')), 'INVALID_LOGIN_CREDENTIALS');
});

test('T-HIJACK case B: the reverse. Sign-up with a Google account\'s address answers EMAIL_EXISTS; a reset mail goes to the real address only', async () => {
  const f = createIdentityFake();
  const a = api(f);
  await googleSignIn(f, 'owner@gmail.com', 'g-owner');
  assert.equal(msg(await a.signUp('owner@gmail.com', 'attackers own passphrase 1')), 'EMAIL_EXISTS');
  await a.resetMail('owner@gmail.com');
  assert.deepEqual(f.outbox.map((m) => m.to), ['owner@gmail.com']);
});

test('T-HIJACK case C: a Google account on a domain Google did not issue meets a verified password account: needConfirmation, nothing signs in, nothing links, no tokens', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('boss@corp.example', PW);
  await a.verifyMail(up.body.idToken);
  f.verify('boss@corp.example');
  const before = JSON.stringify(f.snapshot());
  const g = await googleSignIn(f, 'boss@corp.example', 'g-attacker');
  assert.equal(g.status, 200);
  assert.equal(g.body.needConfirmation, true);
  assert.equal(g.body.idToken, undefined);
  assert.equal(g.body.refreshToken, undefined);
  assert.equal(g.body.localId, undefined);
  assert.equal(JSON.stringify(f.snapshot()), before, 'nothing changed');
  // an unverified Google email is untrusted even on a gmail address
  const g2 = await googleSignIn(f, 'boss@corp.example', 'g-attacker', { emailVerified: false });
  assert.equal(g2.body.needConfirmation, true);
  // and the same attacker, signing in with an unverified-email Google token on an address that has no account, creates a separate account
  const lonely = await googleSignIn(f, 'new@corp.example', 'g-new');
  assert.equal(lonely.body.isNewUser, true);
});

test('T-HIJACK case D: a verified password account and a Google account with a Google-issued address end on the same account, both methods kept', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('same@gmail.com', PW);
  await a.verifyMail(up.body.idToken);
  f.verify('same@gmail.com');
  const g = await googleSignIn(f, 'same@gmail.com', 'g-same');
  assert.equal(g.body.localId, up.body.localId);
  assert.equal(g.body.isNewUser, false);
  assert.deepEqual(f.snapshot()[0].providers, ['google.com', 'password']);
  assert.equal(f.users().length, 1);
  // the second time, the linked Google subject finds the account by itself
  const again = await googleSignIn(f, 'same@gmail.com', 'g-same');
  assert.equal(again.body.localId, up.body.localId);
});

test('T-HIJACK case E: login CSRF and session fixation. A callback only works with the sessionId of the createAuthUri that produced its state, once, within 10 minutes', async () => {
  const f = createIdentityFake({ platform: 'web' });
  const a = api(f);
  f.google.signInAs({ sub: 'g-e', email: 'e@gmail.com' });
  const start = async (sessionId = SESSION) => (await a.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: f.options.webRedirectUri, sessionId, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } })).body;
  const finish = (cb, sessionId = SESSION, extra = {}) => a.post('accounts:signInWithIdp', { requestUri: cb, sessionId, returnSecureToken: true, returnIdpCredential: false, ...extra });
  const s1 = await start();
  const cb1 = f.google.visit(s1.authUri);
  // fixation: another session id with a code that is not ours
  assert.equal(msg(await finish(cb1, 'T'.repeat(43))), 'INVALID_SESSION_ID');
  const ok = await finish(cb1);
  assert.equal(ok.status, 200);
  assert.equal(ok.body.isNewUser, true);
  // replay
  assert.equal(msg(await finish(cb1)), 'INVALID_SESSION_ID');
  // a callback built by someone else, with an unknown state
  const forged = new URL(cb1); forged.searchParams.set('state', 'fakestate-unknown');
  assert.equal(msg(await finish(forged.href)), 'INVALID_SESSION_ID');
  // stale: 11 minutes
  const s2 = await start();
  const cb2 = f.google.visit(s2.authUri);
  f.advance(11 * 60 * 1000);
  assert.equal(msg(await finish(cb2)), 'INVALID_SESSION_ID');
  // a code that belongs to another state
  const sA = await start('A'.repeat(43));
  const sB = await start('B'.repeat(43));
  const cbA = new URL(f.google.visit(sA.authUri));
  const cbB = new URL(f.google.visit(sB.authUri));
  const swapped = new URL(cbA.href); swapped.searchParams.set('code', cbB.searchParams.get('code'));
  assert.equal(msg(await finish(swapped.href, 'A'.repeat(43))), 'INVALID_IDP_RESPONSE');
  // an id_token in the callback is not the code flow
  const withToken = new URL(cbA.href); withToken.searchParams.set('id_token', 'x');
  assert.equal(msg(await finish(withToken.href, 'A'.repeat(43))), 'INVALID_IDP_RESPONSE');
  // a callback to another origin
  const elsewhere = cbA.href.replace('app.updraft-fake.test', 'evil.example');
  assert.equal(msg(await finish(elsewhere, 'A'.repeat(43))), 'INVALID_IDP_RESPONSE');
  f.assertClean();
});

test('T-HIJACK case F: a stolen session cannot change the password, link or delete after 5 minutes, and the real owner\'s reset expires it', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('f@gmail.com', PW);
  await a.verifyMail(up.body.idToken);
  f.verify('f@gmail.com');
  const stolen = up.body;
  f.advance(6 * 60 * 1000);
  assert.equal(msg(await a.changePassword(stolen.idToken, 'attackers new passphrase 3')), 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN');
  assert.equal(msg(await a.google(f.google.idToken({ sub: 'g-att', email: 'att@gmail.com' }), stolen.idToken)), 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN');
  assert.equal(msg(await a.del(stolen.idToken)), 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN');
  assert.equal((await a.lookup(stolen.idToken)).status, 200, 'reads still work: that is the residual risk');
  await a.resetMail('f@gmail.com');
  f.reset('f@gmail.com', PW2);
  assert.equal(msg(await a.refresh(stolen.refreshToken)), 'TOKEN_EXPIRED');
  assert.equal(msg(await a.lookup(stolen.idToken)), 'TOKEN_EXPIRED');
});

test('T-HIJACK case G: a method planted directly on the account shows up in lookup; an untrusted sign-in still gets needConfirmation; a trusted one keeps all methods', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('g@gmail.com', PW);
  f.linkProviderDirect('g@gmail.com', 'google.com', 'attacker-google-sub');
  const lk = (await a.lookup(up.body.idToken)).body.users[0];
  assert.deepEqual(lk.providerUserInfo.map((p) => p.providerId).sort(), ['google.com', 'password']);
  const planted = (await a.lookup(up.body.idToken)).body.users[0].providerUserInfo.find((p) => p.providerId === 'google.com');
  assert.equal(planted.rawId, 'attacker-google-sub');
  // the attacker signs in through the planted method and lands in the account
  const att = await googleSignIn(f, 'g@gmail.com', 'attacker-google-sub');
  assert.equal(att.body.localId, up.body.localId);
  // the victim, with a different Google subject: the unverified account is overwritten (case A), the planted link stays
  const vic = await googleSignIn(f, 'g@gmail.com', 'victim-google-sub');
  assert.equal(vic.body.localId, up.body.localId);
  const after = (await a.lookup(vic.body.idToken)).body.users[0].providerUserInfo.map((p) => `${p.providerId}:${p.rawId}`).sort();
  assert.deepEqual(after, ['google.com:attacker-google-sub', 'google.com:victim-google-sub'], 'both Google subjects are on the account until the victim starts fresh');
  const corp = await a.signUp('h@corp.example', PW);
  f.linkProviderDirect('h@corp.example', 'google.com', 'planted-2');
  const other = await googleSignIn(f, 'h@corp.example', 'someone-else');
  assert.equal(other.body.needConfirmation, true);
  assert.equal(corp.status, 200);
});

test('linking (3.5): Add Google works with the current idToken; a Google account that belongs to another account is FEDERATED_USER_ID_ALREADY_LINKED; an address of another account is EMAIL_EXISTS', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const one = await a.signUp('one@example.com');
  const linked = await a.google(f.google.idToken({ sub: 'g-one', email: 'other-address@gmail.com' }), one.body.idToken);
  assert.equal(linked.status, 200);
  assert.equal(linked.body.localId, one.body.localId, 'the linked account keeps its own address');
  assert.deepEqual(f.user('one@example.com').providers.map((p) => p.providerId).sort(), ['google.com', 'password']);
  const two = await a.signUp('two@example.com');
  assert.equal(msg(await a.google(f.google.idToken({ sub: 'g-one', email: 'other-address@gmail.com' }), two.body.idToken)), 'FEDERATED_USER_ID_ALREADY_LINKED');
  assert.equal(msg(await a.google(f.google.idToken({ sub: 'g-two', email: 'one@example.com' }), two.body.idToken)), 'EMAIL_EXISTS');
  assert.equal(f.users().length, 2, 'nothing merged, ever');
});

// ---------- the credential steps ----------

test('Google ID tokens (Android, iOS): iss, aud and signature are checked like Identity Toolkit does; the raw token never matches a forged one', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const good = f.google.idToken({ sub: 's1', email: 'a@gmail.com', nonce: 'n-1' });
  assert.equal((await a.google(good)).status, 200);
  const bad = {
    'wrong audience': f.google.idToken({ sub: 's1', email: 'a@gmail.com' }, { aud: 'someone-else.apps.googleusercontent.com' }),
    'wrong issuer': f.google.idToken({ sub: 's1', email: 'a@gmail.com' }, { iss: 'https://evil.example' }),
    expired: f.google.idToken({ sub: 's1', email: 'a@gmail.com' }, { expiresInSec: -10 }),
    'edited claim': (() => { const [h, p, s] = good.split('.'); return `${h}.${Buffer.from(JSON.stringify({ ...JSON.parse(Buffer.from(p, 'base64url')), email: 'b@gmail.com' })).toString('base64url')}.${s}`; })(),
    'not a JWT': 'abc',
  };
  for (const [what, tok] of Object.entries(bad)) assert.equal(msg(await a.google(tok)), 'INVALID_IDP_RESPONSE', what);
  const ios = f.google.idToken({ sub: 's2', email: 'i@gmail.com' }, { aud: f.options.iosClientIds[0], azp: f.options.iosClientIds[0] });
  assert.equal((await a.google(ios)).status, 200);
  assert.equal(msg(await a.idp('id_token=x&providerId=facebook.com')), 'INVALID_PROVIDER_ID');
});

test('Sign in with Apple: the token\'s nonce is the lowercase hex SHA-256 of the raw nonce, which the request carries; audience is a bundle id; Apple is always trusted', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const raw = 'raw-nonce-0123456789abcdef0123456789abcdef';
  const tok = f.apple.identityToken({ sub: 'apple-1', email: 'x@privaterelay.appleid.com', nonce: raw });
  const claims = JSON.parse(Buffer.from(tok.split('.')[1], 'base64url'));
  assert.equal(claims.nonce, sha256hex(raw));
  const ok = await a.apple(tok, raw);
  assert.equal(ok.status, 200);
  assert.equal(ok.body.isNewUser, true);
  assert.equal(msg(await a.apple(tok, 'a-different-raw-nonce-0000000000000000')), 'INVALID_IDP_RESPONSE');
  assert.equal(msg(await a.apple(f.apple.identityToken({ sub: 'a2', email: 'y@example.com', nonce: raw, aud: 'dev.other' }), raw)), 'INVALID_IDP_RESPONSE');
  assert.equal(msg(await a.apple(f.apple.identityToken({ sub: 'a2', email: 'y@example.com', nonce: raw, iss: 'https://evil.example' }), raw)), 'INVALID_IDP_RESPONSE');
  // trusted for any address: a pre-created unverified account is overwritten, like case A
  const pre = await a.signUp('victim@example.com', 'attackers own passphrase 1');
  const ap = await a.apple(f.apple.identityToken({ sub: 'apple-v', email: 'victim@example.com', nonce: raw }), raw);
  assert.equal(ap.body.localId, pre.body.localId);
  assert.deepEqual(f.user('victim@example.com').providers.map((p) => p.providerId), ['apple.com']);
});

test('Apple revocation: needs the account\'s own Apple link and a fresh authorization code, once', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const raw = 'raw-nonce-0123456789abcdef0123456789abcdef';
  const ap = await a.apple(f.apple.identityToken({ sub: 'apple-1', email: 'x@example.com', nonce: raw }), raw);
  const revoke = (token, idToken = ap.body.idToken) => a.post('accounts:revokeToken', { providerId: 'apple.com', tokenType: 'CODE', token, idToken }, {}, 'v2');
  assert.equal(f.appleRevoked('x@example.com'), false);
  const code = f.apple.authorizationCode('apple-1');
  assert.equal((await revoke(code)).status, 200);
  assert.equal(f.appleRevoked('x@example.com'), true);
  assert.equal(msg(await revoke(code)), 'INVALID_IDP_RESPONSE', 'a code is single use');
  assert.equal(msg(await revoke(f.apple.authorizationCode('someone-else'))), 'INVALID_IDP_RESPONSE');
});

test('web brokered flow: createAuthUri answers the Google URL of 9.3 (code flow, our redirect, select_account); the modes of W0 can be simulated', async () => {
  const f = createIdentityFake({ platform: 'web' });
  const a = api(f);
  const r = await a.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: f.options.webRedirectUri, sessionId: SESSION, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } });
  assert.equal(r.status, 200);
  assert.equal(r.body.sessionId, SESSION);
  const u = new URL(r.body.authUri);
  assert.equal(u.protocol, 'https:');
  assert.equal(u.hostname, 'accounts.google.com');
  assert.ok(u.pathname.startsWith('/o/oauth2/'));
  assert.equal(u.searchParams.get('redirect_uri'), f.options.webRedirectUri);
  assert.equal(u.searchParams.get('response_type'), 'code');
  assert.equal(u.searchParams.get('prompt'), 'select_account');
  assert.equal(u.searchParams.get('client_id'), f.options.webClientId);
  assert.equal(msg(await a.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: 'https://evil.example/', sessionId: SESSION })), 'INVALID_CONTINUE_URI');
  assert.equal(msg(await a.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: f.options.webRedirectUri, sessionId: 'short' })), 'MISSING_SESSION_ID');
  const handler = createIdentityFake({ platform: 'web', authUriMode: 'handler' });
  const h = new URL((await api(handler).post('accounts:createAuthUri', { providerId: 'google.com', continueUri: handler.options.webRedirectUri, sessionId: SESSION })).body.authUri);
  assert.match(h.searchParams.get('redirect_uri'), /\/__\/auth\/handler$/);
  const idt = createIdentityFake({ platform: 'web', authUriMode: 'idtoken' });
  assert.equal(new URL((await api(idt).post('accounts:createAuthUri', { providerId: 'google.com', continueUri: idt.options.webRedirectUri, sessionId: SESSION })).body.authUri).searchParams.get('response_type'), 'id_token');
  const other = createIdentityFake({ platform: 'web', authUriHost: 'evil.example' });
  assert.equal(new URL((await api(other).post('accounts:createAuthUri', { providerId: 'google.com', continueUri: other.options.webRedirectUri, sessionId: SESSION })).body.authUri).hostname, 'evil.example');
  const lim = createIdentityFake({ platform: 'web', perIpPerHour: { signUp: 100, createAuthUri: 1 } });
  const la = api(lim);
  const body = { providerId: 'google.com', continueUri: lim.options.webRedirectUri, sessionId: SESSION };
  await la.post('accounts:createAuthUri', body);
  assert.equal(msg(await la.post('accounts:createAuthUri', body)), 'TOO_MANY_ATTEMPTS_TRY_LATER');
});

test('the fake sign-in page: denial comes back as error=access_denied with the state; a wrong redirect_uri or client is refused', async () => {
  const f = createIdentityFake({ platform: 'web' });
  const a = api(f);
  const r = (await a.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: f.options.webRedirectUri, sessionId: SESSION })).body;
  const denied = new URL(f.google.visit(r.authUri, { deny: true }));
  assert.equal(denied.searchParams.get('error'), 'access_denied');
  assert.ok(denied.searchParams.get('state'));
  assert.equal(denied.searchParams.get('code'), null);
  assert.throws(() => f.google.visit(r.authUri), /no account chosen/);
  const bad = new URL(r.authUri); bad.searchParams.set('redirect_uri', 'https://evil.example/');
  assert.throws(() => f.google.visit(bad.href, { sub: 'x', email: 'x@gmail.com' }), /redirect_uri_mismatch/);
  const bad2 = new URL(r.authUri); bad2.searchParams.set('client_id', 'nope');
  assert.throws(() => f.google.visit(bad2.href, { sub: 'x', email: 'x@gmail.com' }), /unknown client_id/);
});

test('iOS code + PKCE: the authorization URL is validated, the code is bound to the client, the redirect and the verifier; the ID token carries our nonce, aud and azp', async () => {
  const f = createIdentityFake({ platform: 'ios' });
  const a = api(f, { headers: { 'x-ios-bundle-identifier': 'dev.updraft.ios' } });
  const clientId = f.options.iosClientIds[0];
  const redirect = `${reverseClientId(clientId)}:/oauth2redirect`;
  assert.equal(redirect, 'com.googleusercontent.apps.100000000002-iosguidefake1:/oauth2redirect');
  const verifier = randomBytes(32).toString('base64url');
  const q = (o = {}) => new URLSearchParams({ client_id: clientId, redirect_uri: redirect, response_type: 'code', scope: 'openid email', state: 'st-0123456789abcdef', nonce: 'nonce-0123456789abcdef', code_challenge: sha256url(verifier), code_challenge_method: 'S256', prompt: 'select_account', ...o });
  const url = (o) => `https://accounts.google.com/o/oauth2/v2/auth?${q(o)}`;
  const account = { sub: 'g-ios', email: 'ios@gmail.com' };
  for (const [what, o, re] of [['plain challenge', { code_challenge_method: 'plain' }, /code_challenge_method/], ['token response', { response_type: 'token' }, /response_type/], ['wrong scheme', { redirect_uri: 'dev.updraft:/oauth2redirect' }, /redirect_uri/], ['unknown client', { client_id: 'nope' }, /client_id/], ['no state', { state: '' }, /state/]]) {
    assert.throws(() => f.google.authorizeIos(url(o), account), re, what);
  }
  const cb = new URL(f.google.authorizeIos(url(), account));
  assert.equal(`${cb.protocol}${cb.pathname}`, 'com.googleusercontent.apps.100000000002-iosguidefake1:/oauth2redirect');
  assert.equal(cb.searchParams.get('state'), 'st-0123456789abcdef');
  assert.equal(cb.searchParams.get('iss'), 'https://accounts.google.com', 'RFC 9207');
  const code = cb.searchParams.get('code');
  const exchange = async (fields) => { const r = await f.fetch(GOOGLE_TOKEN_URL, formInit({ client_id: clientId, code, code_verifier: verifier, grant_type: 'authorization_code', redirect_uri: redirect, ...fields })); return { status: r.status, body: await r.json() }; };
  assert.equal((await exchange({ code_verifier: randomBytes(32).toString('base64url') })).body.error, 'invalid_grant', 'a wrong verifier');
  assert.equal((await exchange({})).body.error, 'invalid_grant', 'the failed attempt consumed the code');
  const cb2 = new URL(f.google.authorizeIos(url(), account));
  const code2 = cb2.searchParams.get('code');
  assert.equal((await exchange({ code: code2, client_id: f.options.iosClientIds[1] })).body.error, 'invalid_grant', 'another app\'s client id');
  const cb3 = new URL(f.google.authorizeIos(url(), account));
  const tokens = await exchange({ code: cb3.searchParams.get('code') });
  assert.equal(tokens.status, 200);
  assert.deepEqual(Object.keys(tokens.body).sort(), ['access_token', 'expires_in', 'id_token', 'scope', 'token_type']);
  const claims = JSON.parse(Buffer.from(tokens.body.id_token.split('.')[1], 'base64url'));
  assert.deepEqual([claims.iss, claims.aud, claims.azp, claims.nonce, claims.email_verified], ['https://accounts.google.com', clientId, clientId, 'nonce-0123456789abcdef', true]);
  const g = await a.google(tokens.body.id_token);
  assert.equal(g.status, 200);
  assert.equal(g.body.isNewUser, true);
  const denied = new URL(f.google.authorizeIos(url(), { deny: true }));
  assert.equal(denied.searchParams.get('error'), 'access_denied');
  f.assertClean();
});

test('pending second factor: sign-in answers mfaPendingCredential, no tokens; finalize needs the right TOTP code; a wrong code and an old pending credential fail', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('mfa@example.com');
  const secret = f.enableTotp('mfa@example.com');
  const pw = await a.signIn('mfa@example.com');
  assert.equal(pw.status, 200);
  assert.ok(pw.body.mfaPendingCredential);
  assert.equal(pw.body.idToken, undefined);
  assert.equal(pw.body.refreshToken, undefined);
  const fin = (code, pending = pw.body.mfaPendingCredential) => a.post('accounts/mfaSignIn:finalize', { mfaPendingCredential: pending, totpVerificationInfo: { verificationCode: code } }, {}, 'v2');
  assert.equal(msg(await fin('000000')), 'INVALID_CODE');
  assert.equal(totpCode(secret, f.clock.now()), f.totpNow('mfa@example.com'));
  assert.equal(totpCode(Buffer.from('12345678901234567890'), 59000, 30000).length, 6);
  const done = await fin(f.totpNow('mfa@example.com'));
  assert.equal(done.status, 200);
  assert.ok(done.body.idToken);
  assert.equal(msg(await fin(f.totpNow('mfa@example.com'))), 'INVALID_MFA_PENDING_CREDENTIAL', 'single use');
  const old = await a.signIn('mfa@example.com');
  f.advance(11 * 60 * 1000);
  assert.equal(msg(await fin(f.totpNow('mfa@example.com'), old.body.mfaPendingCredential)), 'INVALID_MFA_PENDING_CREDENTIAL');
  const g = await googleSignIn(f, 'mfa@example.com', 'x');
  assert.ok(g.status === 200);
  assert.ok(up.status === 200);
  // Google sign-in into an account with a second factor is pending as well
  const f2 = createIdentityFake();
  const gg = await googleSignIn(f2, 'm2@gmail.com', 'gm2');
  assert.equal(gg.status, 200);
  f2.enableTotp('m2@gmail.com');
  assert.ok((await googleSignIn(f2, 'm2@gmail.com', 'gm2')).body.mfaPendingCredential);
});

// ---------- bookkeeping the platform tests rely on ----------

test('secretValues lists what the fake issued and was sent, so a log or a DOM can be searched; URLs never carry them', async () => {
  const f = createIdentityFake();
  const a = api(f);
  const up = await a.signUp('a@example.com');
  await a.signIn('a@example.com', 'a wrong password 1234');
  const all = f.secretValues();
  for (const v of [PW, 'a wrong password 1234', up.body.idToken, up.body.refreshToken]) assert.ok(all.includes(v), `contains ${v.slice(0, 10)}`);
  for (const r of f.requests) for (const v of all) assert.equal(`${r.path}${JSON.stringify(r.query)}`.includes(v), false);
  assert.equal(f.requests.every((r) => Object.keys(r.query).join() === 'key'), true);
  // a request that smuggles one of them into the URL is caught by value, not only by shape
  await assert.rejects(() => f.fetch(`${toolkitUrl('accounts:lookup')}&x=${encodeURIComponent('a wrong password 1234')}`, jsonInit({ idToken: up.body.idToken })), /password|credential|query/);
});

test('determinism: the same script on two fakes yields byte-identical requests and responses', async () => {
  const run = async () => {
    const f = createIdentityFake();
    const a = api(f);
    const out = [];
    const up = await a.signUp('a@example.com'); out.push(up);
    out.push(await a.verifyMail(up.body.idToken));
    f.verify('a@example.com');
    out.push(await a.signIn('a@example.com'));
    out.push(await a.refresh(up.body.refreshToken));
    out.push(await a.google(f.google.idToken({ sub: 'g', email: 'z@gmail.com' })));
    return JSON.stringify([out, f.requests]);
  };
  assert.equal(await run(), await run());
  const f1 = createIdentityFake({ seed: 'one' });
  const f2 = createIdentityFake({ seed: 'two' });
  assert.notEqual((await api(f1).signUp('a@example.com')).body.refreshToken, (await api(f2).signUp('a@example.com')).body.refreshToken);
});

test('the clock is the fake\'s own: nothing reads the wall clock', async () => {
  const f = createIdentityFake();
  const up = await api(f).signUp('a@example.com');
  const c = JSON.parse(Buffer.from(up.body.idToken.split('.')[1], 'base64url'));
  assert.equal(c.iat, Math.floor(FAKE_START_MS / 1000));
  f.advance(1000);
  assert.equal(f.clock.now(), FAKE_START_MS + 1000);
});

// ---------- the HTTP server for e2e ----------

test('listen(): the same service over HTTP; invariants are enforced there too; the fake sign-in page redirects; offline and hang behave', async () => {
  const f = createIdentityFake({ platform: 'web' });
  const srv = await f.listen();
  try {
    const url = (u) => srv.rewrite(u);
    const post = (u, body, headers = {}) => fetch(url(u), { method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body: JSON.stringify(body) });
    const pre = await fetch(url(toolkitUrl('accounts:signUp')), { method: 'OPTIONS' });
    assert.equal(pre.status, 204);
    assert.match(pre.headers.get('access-control-allow-headers'), /x-firebase-locale/);
    const up = await post(toolkitUrl('accounts:signUp'), { email: 'http@example.com', password: PW, returnSecureToken: true });
    assert.equal(up.status, 200);
    const j = await up.json();
    assert.equal(j.email, 'http@example.com');
    f.assertClean();
    const bad = await post(toolkitUrl('accounts:signUp'), { email: 'x@example.com', password: PW, returnSecureToken: true, extra: 1 });
    assert.equal(bad.status, 400);
    assert.equal((await bad.json()).error.message, 'FAKE_INVARIANT');
    assert.equal(f.violations.length > 0, true);
    assert.throws(() => f.assertClean(), InvariantError);
    f.clearViolations();
    // the sign-in page
    const r = await (await post(toolkitUrl('accounts:createAuthUri'), { providerId: 'google.com', continueUri: f.options.webRedirectUri, sessionId: SESSION, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } })).json();
    f.google.signInAs({ sub: 'g-http', email: 'h@gmail.com' });
    const page = await fetch(url(r.authUri), { redirect: 'manual' });
    assert.equal(page.status, 302);
    const loc = new URL(page.headers.get('location'));
    assert.equal(`${loc.origin}${loc.pathname}`, f.options.webRedirectUri);
    const done = await post(toolkitUrl('accounts:signInWithIdp'), { requestUri: loc.href, sessionId: SESSION, returnSecureToken: true, returnIdpCredential: false });
    assert.equal(done.status, 200);
    assert.equal((await fetch(url('https://accounts.google.com/nothing'), { redirect: 'manual' })).status, 400);
    assert.equal((await fetch(`${srv.origin}/nohost`)).status, 404);
    f.setMode('offline');
    await assert.rejects(() => post(toolkitUrl('accounts:lookup'), { idToken: 'x' }));
    f.setMode('online');
    f.inject('accounts:lookup', { error: 'USER_NOT_FOUND' });
    assert.equal((await (await post(toolkitUrl('accounts:lookup'), { idToken: 'x' })).json()).error.message, 'USER_NOT_FOUND');
    f.assertClean();
  } finally { await srv.close(); }
});
