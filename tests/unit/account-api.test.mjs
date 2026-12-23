// The REST client (docs/ACCOUNTS-SPEC.md 2, 6.4, 9.1; AC2, AC5, AC6): fixed hosts, request shape, caps, errors, no retry.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createAuthApi, errorCode, TOOLKIT_HOST, TOKEN_HOST, MAX_RESPONSE_BYTES, TIMEOUT_MS } from '../../js/account-api.js';
import { createIdentityFake, FAKE_API_KEY } from '../helpers/identity-fake.mjs';
import { PW } from '../helpers/account-env.mjs';

const mk = (fakeOptions = {}, apiOptions = {}) => {
  const fake = createIdentityFake({ platform: 'web', ...fakeOptions });
  const api = createAuthApi({ apiKey: fake.options.apiKey, fetch: fake.fetch.bind(fake), ...apiOptions });
  return { fake, api };
};
const res = (status, body, headers = {}) => new Response(typeof body === 'string' ? body : JSON.stringify(body), { status, headers });

test('the hosts are the two of 2.1 and nothing can change them', () => {
  assert.equal(TOOLKIT_HOST, 'identitytoolkit.googleapis.com');
  assert.equal(TOKEN_HOST, 'securetoken.googleapis.com');
  assert.equal(MAX_RESPONSE_BYTES, 64 * 1024);
  assert.equal(TIMEOUT_MS, 15000);
  assert.throws(() => createAuthApi({}), /API key/);
  assert.throws(() => createAuthApi({ apiKey: '' }), /API key/);
});

test('every request: https, the key as the only query parameter, redirect error, credentials omit, no-store, strict-origin', async () => {
  const seen = [];
  const api = createAuthApi({ apiKey: 'AIzaTESTKEY', fetch: async (url, init) => { seen.push({ url, init }); return res(200, {}); } });
  await api.signUp({ email: 'a@b.co', password: 'x' });
  await api.refresh('rt');
  await api.passwordPolicy();
  assert.equal(seen.length, 3);
  for (const { url, init } of seen) {
    const u = new URL(url);
    assert.equal(u.protocol, 'https:');
    assert.ok([TOOLKIT_HOST, TOKEN_HOST].includes(u.hostname));
    assert.deepEqual([...u.searchParams.keys()], ['key']);
    assert.equal(u.searchParams.get('key'), 'AIzaTESTKEY');
    assert.equal(init.redirect, 'error');
    assert.equal(init.credentials, 'omit');
    assert.equal(init.cache, 'no-store');
    assert.equal(init.referrerPolicy, 'strict-origin');
    assert.ok(init.signal instanceof AbortSignal);
  }
  assert.equal(seen[0].init.headers['content-type'], 'application/json');
  assert.equal(seen[1].init.headers['content-type'], 'application/x-www-form-urlencoded');
  assert.equal(seen[1].url.split('?')[0], 'https://securetoken.googleapis.com/v1/token');
  assert.equal(seen[2].init.method, 'GET');
  assert.equal(seen[2].init.body, undefined);
  assert.equal(JSON.stringify(seen).includes('password'), true, 'the password is in the body');
  assert.equal(/password=/.test(seen.map((s) => s.url).join(' ')), false, 'and never in a URL');
});

test('every method of 2.2 the web uses is accepted by the strict fake (it asserts host, method, fields and headers on each call)', async () => {
  const { fake, api } = mk();
  const up = await api.signUp({ email: 'a@example.org', password: PW });
  assert.equal(up.ok, true);
  const { idToken } = up.data;
  assert.equal((await api.passwordPolicy()).ok, true);
  assert.equal((await api.lookup(idToken)).data.users[0].email, 'a@example.org');
  assert.equal((await api.sendVerifyEmail(idToken)).ok, true);
  assert.equal(fake.outbox.at(-1).locale, 'en');
  assert.equal((await api.sendPasswordReset('a@example.org')).ok, true);
  assert.equal((await api.sendPasswordReset('nobody@example.org')).ok, true, 'enumeration protection: the same answer');
  assert.equal((await api.signInWithPassword({ email: 'a@example.org', password: PW })).ok, true);
  const ch = await api.changePassword({ idToken, password: `${PW} changed` });
  assert.equal(ch.ok, true);
  assert.equal((await api.refresh(ch.data.refreshToken)).ok, true);
  const drop = await api.dropProfile(ch.data.idToken);
  assert.equal(drop.ok, true);
  const au = await api.createAuthUri({ continueUri: fake.options.webRedirectUri, sessionId: 'S'.repeat(43) });
  assert.equal(au.ok, true);
  assert.equal(new URL(au.data.authUri).hostname, 'accounts.google.com');
  const idp = await api.signInWithIdp({ requestUri: 'https://app.updraft-fake.test/?state=x&code=y', sessionId: 'S'.repeat(43) });
  assert.equal(idp.ok, false, 'the fake refuses a callback it never issued, with a code and nothing else');
  assert.equal(idp.kind, 'rejected');
  fake.verify('a@example.org');
  const fresh = await api.signInWithPassword({ email: 'a@example.org', password: `${PW} changed` });
  assert.equal((await api.unlink({ idToken: fresh.data.idToken, providerIds: ['google.com'] })).ok, false, 'NO_SUCH_PROVIDER, not a crash');
  assert.equal((await api.deleteAccount(fresh.data.idToken)).ok, true);
  fake.assertClean();
});

test('the sign-in methods say what 2.2 says: returnSecureToken, no identifier on createAuthUri, an empty postBody with a sessionId', async () => {
  const bodies = [];
  const api = createAuthApi({ apiKey: 'k', fetch: async (url, init) => { bodies.push([url.split('?')[0].split('/').slice(-1)[0], JSON.parse(init.body)]); return res(200, {}); } });
  await api.signUp({ email: 'a@b.co', password: 'p' });
  await api.signInWithPassword({ email: 'a@b.co', password: 'p' });
  await api.createAuthUri({ continueUri: 'https://app.example.org/', sessionId: 's' });
  await api.signInWithIdp({ requestUri: 'https://app.example.org/?code=c', sessionId: 's', idToken: 'link-me' });
  await api.sendVerifyEmail('tok');
  const by = Object.fromEntries(bodies);
  assert.equal(by['accounts:signUp'].returnSecureToken, true);
  assert.equal(by['accounts:signInWithPassword'].returnSecureToken, true);
  assert.deepEqual(by['accounts:createAuthUri'], { providerId: 'google.com', continueUri: 'https://app.example.org/', sessionId: 's', authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } });
  assert.equal('identifier' in by['accounts:createAuthUri'], false);
  assert.deepEqual(by['accounts:signInWithIdp'], { requestUri: 'https://app.example.org/?code=c', postBody: '', sessionId: 's', returnSecureToken: true, returnIdpCredential: false, idToken: 'link-me' });
  assert.deepEqual(by['accounts:sendOobCode'], { requestType: 'VERIFY_EMAIL', idToken: 'tok' });
});

test('errors become short codes from a fixed vocabulary; the server\'s text is never kept', async () => {
  assert.equal(errorCode('WEAK_PASSWORD : Password should be at least 6 characters'), 'WEAK_PASSWORD');
  assert.equal(errorCode('EMAIL_EXISTS'), 'EMAIL_EXISTS');
  assert.equal(errorCode('Some sentence the server wrote'), 'UNKNOWN');
  assert.equal(errorCode('<script>alert(1)</script>'), 'UNKNOWN');
  assert.equal(errorCode(undefined), 'UNKNOWN');
  assert.equal(errorCode('ab'), 'UNKNOWN');
  const { fake, api } = mk();
  fake.createUser({ email: 'a@example.org', password: PW });
  const r = await api.signUp({ email: 'a@example.org', password: PW });
  assert.deepEqual(r, { ok: false, kind: 'rejected', code: 'EMAIL_EXISTS', status: 400, quota: false });
  const wrong = await api.signInWithPassword({ email: 'a@example.org', password: 'wrong password!!' });
  assert.equal(wrong.code, 'INVALID_LOGIN_CREDENTIALS');
  assert.equal(JSON.stringify(wrong).includes('wrong password'), false);
  const evil = createAuthApi({ apiKey: 'k', fetch: async () => res(400, { error: { code: 400, message: 'tokenvalue-1234567890 and a sentence' } }) });
  assert.equal(JSON.stringify(await evil.lookup('x')).includes('tokenvalue'), false);
  const quota = createAuthApi({ apiKey: 'k', fetch: async () => res(400, { error: { message: 'TOO_MANY_ATTEMPTS_TRY_LATER : Exceeded the daily quota' } }) });
  assert.deepEqual(await quota.sendPasswordReset('a@b.co'), { ok: false, kind: 'rejected', code: 'TOO_MANY_ATTEMPTS_TRY_LATER', status: 400, quota: true });
  const blocked = createAuthApi({ apiKey: 'k', fetch: async () => res(403, { error: { code: 403, message: 'Requests from referer <empty> are blocked.' } }) });
  assert.equal((await blocked.lookup('x')).code, 'KEY_RESTRICTED');
});

test('failure kinds: network, timeout, 5xx, not JSON, wrong shape, too large; none is retried', async () => {
  let calls = 0;
  const make = (fn, opts = {}) => createAuthApi({ apiKey: 'k', fetch: async (...a) => { calls += 1; return fn(...a); }, ...opts });
  assert.deepEqual(await make(() => { throw new TypeError('fetch failed'); }).signInWithPassword({ email: 'a@b.co', password: 'p' }), { ok: false, kind: 'network', code: 'NETWORK' });
  assert.equal(calls, 1, 'a request that carries a password is never repeated by the client (3.12)');
  assert.deepEqual(await make(() => res(503, 'oops')).lookup('t'), { ok: false, kind: 'server', code: 'SERVER_ERROR', status: 503 });
  assert.deepEqual(await make(() => res(200, 'not json')).lookup('t'), { ok: false, kind: 'bad', code: 'BAD_RESPONSE', status: 200 });
  assert.deepEqual(await make(() => res(200, '[1]')).lookup('t'), { ok: false, kind: 'bad', code: 'BAD_RESPONSE', status: 200 });
  assert.deepEqual(await make(() => res(200, JSON.stringify({ a: 'x'.repeat(MAX_RESPONSE_BYTES) }))).lookup('t'), { ok: false, kind: 'bad', code: 'RESPONSE_TOO_LARGE', status: 200 });
  assert.equal((await make(() => res(200, '{}', { 'content-length': String(MAX_RESPONSE_BYTES + 1) })).lookup('t')).code, 'RESPONSE_TOO_LARGE', 'declared size is enough');
  const edge = '{"a":"' + 'x'.repeat(MAX_RESPONSE_BYTES - 8) + '"}';
  assert.equal(new TextEncoder().encode(edge).length, MAX_RESPONSE_BYTES);
  assert.equal((await make(() => res(200, edge)).lookup('t')).ok, true, 'exactly 64 KiB is allowed');
  assert.equal((await make(() => new Response(null, { status: 204 })).lookup('t')).code, 'BAD_RESPONSE', '2xx with no object');
  const hang = make((url, init) => new Promise((_, reject) => init.signal.addEventListener('abort', () => reject(Object.assign(new Error('aborted'), { name: 'AbortError' })))), { timeoutMs: 30 });
  assert.deepEqual(await hang.lookup('t'), { ok: false, kind: 'network', code: 'TIMEOUT' });
  const redirect = make(() => { throw new TypeError('redirect mode is set to error'); });
  assert.equal((await redirect.lookup('t')).kind, 'network', 'a refused redirect is a network failure, and nothing is followed');
});

test('a hanging service ends in a timeout, not a hang (the fake in hang mode)', async () => {
  const { fake, api } = mk({}, { timeoutMs: 40 });
  fake.setMode('hang');
  assert.equal((await api.signUp({ email: 'a@example.org', password: PW })).code, 'TIMEOUT');
  fake.setMode('offline');
  assert.equal((await api.signUp({ email: 'a@example.org', password: PW })).code, 'NETWORK');
  fake.setMode('online');
  assert.equal(fake.users().length, 0, 'nothing was created while it hung');
});

test('the locale header is sanitised and defaults to English', async () => {
  const sent = [];
  const mkLocale = (l) => createAuthApi({ apiKey: 'k', locale: () => l, fetch: async (u, init) => { sent.push(init.headers['x-firebase-locale']); return res(200, {}); } });
  await mkLocale('pt-BR').sendPasswordReset('a@b.co');
  await mkLocale('zh-Hans').sendPasswordReset('a@b.co');
  await mkLocale('en\r\nX-Evil: 1').sendPasswordReset('a@b.co');
  await mkLocale('').sendPasswordReset('a@b.co');
  await mkLocale(undefined).sendPasswordReset('a@b.co');
  assert.deepEqual(sent, ['pt-BR', 'zh-Hans', 'en', 'en', 'en']);
});

test('the fake\'s key is what the validator expects; a wrong key is rejected by the service, not special-cased by the client', async () => {
  const fake = createIdentityFake({ platform: 'web' });
  assert.match(FAKE_API_KEY, /^AIza[0-9A-Za-z_-]{35}$/);
  const bad = createAuthApi({ apiKey: 'AIzaWRONG', fetch: fake.fetch.bind(fake) });
  const r = await bad.passwordPolicy();
  assert.equal(r.ok, false);
  assert.equal(r.kind, 'rejected');
});
