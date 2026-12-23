// The recorded fixtures (docs/ACCOUNTS-SPEC.md 13.1, phase AC0b): shared/fixtures/accounts/*.json are request/response pairs
// produced by driving the fake identity service through scripted flows. The Kotlin tests replay them with MockWebServer and the
// Swift tests through a fake AuthTransport, so one behaviour has three consumers (like the golden parity data).
//
//   node --test tests/unit/accounts-fake-fixtures.test.mjs                          check that the committed files are what the fake produces now
//   UPDRAFT_WRITE_FIXTURES=1 node --test tests/unit/accounts-fake-fixtures.test.mjs rewrite them (deterministic: no clock, no randomness)
//
// Every fixture is also replayed here against a fresh fake, so a fixture that does not reproduce can never be committed.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, writeFile, readdir, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { createIdentityFake, toolkitUrl, tokenUrl, GOOGLE_TOKEN_URL, jsonInit, formInit, reverseClientId, FAKE_START_MS } from '../helpers/identity-fake.mjs';

const DIR = fileURLToPath(new URL('../../shared/fixtures/accounts/', import.meta.url));
const PW = 'correct horse battery staple 1';
const PW2 = 'another long passphrase 2';
const ATT = 'attackers own passphrase 1';
const SESSION = 'S'.repeat(43);
const sha256url = (s) => createHash('sha256').update(s).digest('base64url');
const SEED = 'fixtures-1';
const KEPT_HEADERS = ['content-type', 'x-firebase-locale'];

class Rec {
  constructor(name, description, opts = {}) {
    this.name = name;
    this.description = description;
    this.opts = opts;
    this.fake = createIdentityFake({ seed: SEED, ...opts });
    this.steps = [];
  }
  async call(url, init) {
    const headers = {};
    for (const [k, v] of Object.entries(init.headers ?? {})) if (KEPT_HEADERS.includes(k.toLowerCase())) headers[k.toLowerCase()] = v;
    const isForm = headers['content-type']?.startsWith('application/x-www-form-urlencoded');
    const r = await this.fake.fetch(url, init);
    const text = await r.text();
    this.steps.push({
      type: 'request',
      request: { method: init.method ?? 'GET', url, headers, bodyFormat: init.body === undefined ? 'none' : isForm ? 'form' : 'json', body: init.body === undefined ? null : isForm ? String(init.body) : JSON.parse(init.body) },
      response: { status: r.status, body: text ? JSON.parse(text) : null },
    });
    return { status: r.status, body: text ? JSON.parse(text) : null };
  }
  post(method, body, { v = 'v1', headers = {} } = {}) { return this.call(toolkitUrl(method, this.fake.options.apiKey, v), jsonInit(body, { headers })); }
  refresh(refreshToken) { return this.call(tokenUrl(this.fake.options.apiKey), formInit({ grant_type: 'refresh_token', refresh_token: refreshToken })); }
  get(url) { return this.call(url, { method: 'GET', redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin' }); }
  signUp(email, password = PW) { return this.post('accounts:signUp', { email, password, returnSecureToken: true }); }
  signIn(email, password = PW) { return this.post('accounts:signInWithPassword', { email, password, returnSecureToken: true }); }
  lookup(idToken) { return this.post('accounts:lookup', { idToken }); }
  verifyMail(idToken, locale = 'en') { return this.post('accounts:sendOobCode', { requestType: 'VERIFY_EMAIL', idToken }, { headers: { 'x-firebase-locale': locale } }); }
  resetMail(email, locale = 'en') { return this.post('accounts:sendOobCode', { requestType: 'PASSWORD_RESET', email }, { headers: { 'x-firebase-locale': locale } }); }
  /** Something that happens outside the app. `fn` applies it to the fake; `data` is what a replayer needs to repeat it. */
  world(event, data, fn) { const out = fn ? fn(this.fake) : undefined; this.steps.push({ type: 'world', event, ...data, ...(out === undefined ? {} : { result: out }) }); return out; }
  googleToken(claims, extra) { return this.world('googleIdToken', { claims, extra: extra ?? {} }, (f) => f.google.idToken(claims, extra)); }
  googleIdp(token, idToken) { return this.post('accounts:signInWithIdp', { requestUri: 'http://localhost', postBody: `id_token=${token}&providerId=google.com`, returnSecureToken: true, returnIdpCredential: false, ...(idToken ? { idToken } : {}) }); }
  finish() {
    return {
      schema: 1, name: this.name, description: this.description,
      fake: { projectId: this.fake.options.projectId, apiKey: this.fake.options.apiKey, seed: SEED, startMs: FAKE_START_MS, webRedirectUri: this.fake.options.webRedirectUri, webClientId: this.fake.options.webClientId, iosClientIds: this.fake.options.iosClientIds, appleAudiences: this.fake.options.appleAudiences, options: this.opts },
      steps: this.steps,
    };
  }
}

const SCENARIOS = {
  async 'email-signup-verify-signin'() {
    const r = new Rec('email-signup-verify-signin', 'Sign-up, the verification mail, the hosted page, lookup, sign-in and refresh (3.1, 3.2). The address is not verified until the world step "verify".');
    const up = await r.signUp('person@example.com');
    await r.verifyMail(up.body.idToken, 'de');
    const before = await r.lookup(up.body.idToken);
    r.world('verify', { email: 'person@example.com' }, (f) => { f.verify('person@example.com'); });
    const after = await r.lookup(up.body.idToken);
    const si = await r.signIn('person@example.com');
    await r.refresh(si.body.refreshToken);
    assert.equal(before.body.users[0].emailVerified, false);
    assert.equal(after.body.users[0].emailVerified, true);
    return r.finish();
  },
  async 'signin-errors-and-enumeration'() {
    const r = new Rec('signin-errors-and-enumeration', 'One failure for an unknown address and a wrong password; a disabled user; the service\'s own rate limit; the same answer to a reset request for a known and an unknown address (3.2, 3.3, 3.9).');
    await r.signUp('known@example.com');
    await r.signIn('nobody@example.com');
    await r.signIn('known@example.com', 'a wrong password 1234');
    r.world('inject', { match: 'accounts:signInWithPassword', spec: { error: 'TOO_MANY_ATTEMPTS_TRY_LATER' }, times: 1 }, (f) => { f.inject('accounts:signInWithPassword', { error: 'TOO_MANY_ATTEMPTS_TRY_LATER' }); });
    await r.signIn('known@example.com');
    await r.resetMail('known@example.com');
    await r.resetMail('unknown@example.com');
    r.world('disable', { email: 'known@example.com' }, (f) => { f.disable('known@example.com'); });
    await r.signIn('known@example.com');
    return r.finish();
  },
  async 'weak-passwords-and-policy'() {
    const r = new Rec('weak-passwords-and-policy', 'The password policy endpoint and the service refusing a short password and a duplicate address (2.2, 3.10).');
    await r.get(`https://identitytoolkit.googleapis.com/v2/passwordPolicy?key=${r.fake.options.apiKey}`);
    await r.signUp('a@example.com', 'short');
    await r.signUp('a@example.com');
    await r.signUp('A@example.com', PW2);
    await r.signUp('not-an-address');
    return r.finish();
  },
  async 'reset-and-change-password'() {
    const r = new Rec('reset-and-change-password', 'A reset on the hosted page and a password change both expire every older token; the old refresh token then fails with TOKEN_EXPIRED (3.3, 3.7).');
    const up = await r.signUp('a@example.com');
    const second = await r.signIn('a@example.com');
    await r.resetMail('a@example.com', 'es');
    r.world('reset', { email: 'a@example.com', newPassword: PW2 }, (f) => { f.reset('a@example.com', PW2); });
    await r.refresh(up.body.refreshToken);
    const si = await r.signIn('a@example.com', PW2);
    await r.post('accounts:update', { idToken: si.body.idToken, password: PW, returnSecureToken: true });
    await r.refresh(si.body.refreshToken);
    await r.refresh(second.body.refreshToken);
    return r.finish();
  },
  async 'refresh-rotation-and-failures'() {
    const r = new Rec('refresh-rotation-and-failures', 'Refresh rotates the refresh token (the old one stops working); a 503 and a network error are transient, the token is kept; USER_DISABLED and USER_NOT_FOUND are definitive (3.7, 3.12).');
    const up = await r.signUp('a@example.com');
    r.world('advance', { ms: 1800000 }, (f) => { f.advance(1800000); });
    const one = await r.refresh(up.body.refreshToken);
    await r.refresh(up.body.refreshToken);
    r.world('inject', { match: 'token', spec: { status: 503 }, times: 2 }, (f) => { f.inject('token', { status: 503 }, { times: 2 }); });
    await r.refresh(one.body.refresh_token);
    await r.refresh(one.body.refresh_token);
    const two = await r.refresh(one.body.refresh_token);
    r.world('disable', { email: 'a@example.com' }, (f) => { f.disable('a@example.com'); });
    await r.refresh(two.body.refresh_token);
    r.world('enable', { email: 'a@example.com' }, (f) => { f.enable('a@example.com'); });
    r.world('remove', { email: 'a@example.com' }, (f) => { f.remove('a@example.com'); });
    await r.refresh(two.body.refresh_token);
    return r.finish();
  },
  async 'delete-account'() {
    const r = new Rec('delete-account', 'Deletion needs a sign-in less than 5 minutes old (AC9); after re-authentication it succeeds and every token answers USER_NOT_FOUND (3.7).');
    const up = await r.signUp('a@example.com');
    r.world('advance', { ms: 360000 }, (f) => { f.advance(360000); });
    await r.post('accounts:delete', { idToken: up.body.idToken });
    const fresh = await r.signIn('a@example.com');
    await r.post('accounts:delete', { idToken: fresh.body.idToken });
    await r.refresh(fresh.body.refreshToken);
    await r.lookup(fresh.body.idToken);
    return r.finish();
  },
  async 'google-native'() {
    const r = new Rec('google-native', 'Google sign-in on Android and iOS: the app holds a Google ID token and sends it with providerId google.com. New user, same user again, linking to a signed-in account, removing name and photo, unlinking (2.2, 3.4, 3.5).');
    const t1 = r.googleToken({ sub: 'g-1', email: 'new.user@gmail.com', name: 'New User', picture: 'https://example.com/p.png', nonce: 'nonce-0123456789abcdef' });
    const g1 = await r.googleIdp(t1);
    await r.post('accounts:update', { idToken: g1.body.idToken, deleteAttribute: ['DISPLAY_NAME', 'PHOTO_URL'] });
    await r.lookup(g1.body.idToken);
    const t2 = r.googleToken({ sub: 'g-1', email: 'new.user@gmail.com' });
    await r.googleIdp(t2);
    const pw = await r.signUp('pw.user@example.com');
    const t3 = r.googleToken({ sub: 'g-2', email: 'pw.user@example.com' });
    const linked = await r.googleIdp(t3, pw.body.idToken);
    await r.post('accounts:update', { idToken: linked.body.idToken, deleteProvider: ['google.com'] });
    const t4 = r.googleToken({ sub: 'g-1', email: 'other@gmail.com' });
    await r.googleIdp(t4, pw.body.idToken);
    return r.finish();
  },
  async 'google-add-password'() {
    const r = new Rec('google-add-password', 'A Google-only account adds a password with signUp + idToken, the form enumeration protection requires (2.2, 3.5); then signs in with it.');
    const t = r.googleToken({ sub: 'g-1', email: 'g.user@gmail.com' });
    const g = await r.googleIdp(t);
    const add = await r.post('accounts:signUp', { idToken: g.body.idToken, email: 'g.user@gmail.com', password: PW, returnSecureToken: true });
    await r.post('accounts:signUp', { idToken: add.body.idToken, email: 'g.user@gmail.com', password: PW, returnSecureToken: true });
    await r.signIn('g.user@gmail.com');
    return r.finish();
  },
  async 'hijack-case-a-prehijack'() {
    const r = new Rec('hijack-case-a-prehijack', '3.6 case A. An attacker signs up with the victim\'s address; the victim later uses Google. The password method disappears, the account is the attacker\'s record. "Start fresh" (delete, sign in again) yields a new localId.');
    r.world('createUser', { email: 'victim@gmail.com', password: ATT, emailVerified: false }, (f) => { f.createUser({ email: 'victim@gmail.com', password: ATT }); return undefined; });
    const t = r.googleToken({ sub: 'g-victim', email: 'victim@gmail.com' });
    const g = await r.googleIdp(t);
    const lk = await r.lookup(g.body.idToken);
    await r.signIn('victim@gmail.com', ATT);
    const again = await r.googleIdp(r.googleToken({ sub: 'g-victim', email: 'victim@gmail.com' }));
    await r.post('accounts:delete', { idToken: again.body.idToken });
    const fresh = await r.googleIdp(r.googleToken({ sub: 'g-victim', email: 'victim@gmail.com' }));
    assert.equal(g.body.isNewUser, false);
    assert.equal(fresh.body.isNewUser, true);
    assert.notEqual(fresh.body.localId, g.body.localId);
    assert.deepEqual(lk.body.users[0].providerUserInfo.map((p) => p.providerId), ['google.com']);
    return r.finish();
  },
  async 'hijack-case-a2-verified-by-victim'() {
    const r = new Rec('hijack-case-a2-verified-by-victim', '3.6 case A2. The victim opens the attacker\'s verification link; a later Google sign-in keeps both methods, and lookup lists them (the existing-account notice shows "Password: not set on this device").');
    const att = await r.signUp('victim@gmail.com', ATT);
    await r.verifyMail(att.body.idToken);
    r.world('verify', { email: 'victim@gmail.com' }, (f) => { f.verify('victim@gmail.com'); });
    const g = await r.googleIdp(r.googleToken({ sub: 'g-victim', email: 'victim@gmail.com' }));
    const lk = await r.lookup(g.body.idToken);
    await r.resetMail('victim@gmail.com');
    r.world('reset', { email: 'victim@gmail.com', newPassword: PW2 }, (f) => { f.reset('victim@gmail.com', PW2); });
    await r.refresh(att.body.refreshToken);
    assert.deepEqual(lk.body.users[0].providerUserInfo.map((p) => p.providerId).sort(), ['google.com', 'password']);
    return r.finish();
  },
  async 'hijack-case-c-needs-confirmation'() {
    const r = new Rec('hijack-case-c-needs-confirmation', '3.6 case C. A Google account on a domain Google did not issue meets a verified password account: needConfirmation, no tokens, nothing linked. The client must discard the response and stay signed out.');
    const up = await r.signUp('boss@corp.example');
    await r.verifyMail(up.body.idToken);
    r.world('verify', { email: 'boss@corp.example' }, (f) => { f.verify('boss@corp.example'); });
    const g = await r.googleIdp(r.googleToken({ sub: 'g-attacker', email: 'boss@corp.example' }));
    assert.equal(g.body.needConfirmation, true);
    await r.lookup(up.body.idToken);
    return r.finish();
  },
  async 'hijack-case-d-both-methods'() {
    const r = new Rec('hijack-case-d-both-methods', '3.6 case D. A verified password account and a Google account with a Google-issued address end on one account with both methods.');
    const up = await r.signUp('same@gmail.com');
    await r.verifyMail(up.body.idToken);
    r.world('verify', { email: 'same@gmail.com' }, (f) => { f.verify('same@gmail.com'); });
    const g = await r.googleIdp(r.googleToken({ sub: 'g-same', email: 'same@gmail.com' }));
    assert.equal(g.body.localId, up.body.localId);
    await r.lookup(g.body.idToken);
    return r.finish();
  },
  async 'hijack-case-g-planted-method'() {
    const r = new Rec('hijack-case-g-planted-method', '3.6 case G. A Google method was linked to the account by calling the API directly. lookup lists it; the client shows it in the existing-account notice.');
    const up = await r.signUp('g@gmail.com');
    r.world('linkProviderDirect', { email: 'g@gmail.com', providerId: 'google.com', rawId: 'attacker-google-sub' }, (f) => { f.linkProviderDirect('g@gmail.com', 'google.com', 'attacker-google-sub'); });
    await r.lookup(up.body.idToken);
    const g = await r.googleIdp(r.googleToken({ sub: 'victim-google-sub', email: 'g@gmail.com' }));
    await r.lookup(g.body.idToken);
    return r.finish();
  },
  async 'apple-signin-and-revocation'() {
    const r = new Rec('apple-signin-and-revocation', 'Sign in with Apple: the identity token carries the lowercase hex SHA-256 of the raw nonce, the request carries the raw nonce (4.3, 11.3). Revocation with the authorization code (3.7 step 3).');
    const raw = 'raw-nonce-0123456789abcdef0123456789abcdef';
    const tok = r.world('appleIdentityToken', { claims: { sub: 'apple-1', email: 'x@privaterelay.appleid.com' }, rawNonce: raw }, (f) => f.apple.identityToken({ sub: 'apple-1', email: 'x@privaterelay.appleid.com', nonce: raw }));
    const a = await r.post('accounts:signInWithIdp', { requestUri: 'http://localhost', postBody: `id_token=${tok}&providerId=apple.com&nonce=${raw}`, returnSecureToken: true, returnIdpCredential: false });
    const code = r.world('appleAuthorizationCode', { sub: 'apple-1' }, (f) => f.apple.authorizationCode('apple-1'));
    await r.post('accounts:revokeToken', { providerId: 'apple.com', tokenType: 'CODE', token: code, idToken: a.body.idToken }, { v: 'v2' });
    await r.post('accounts:delete', { idToken: a.body.idToken });
    return r.finish();
  },
  async 'web-google-brokered'() {
    const r = new Rec('web-google-brokered', 'The web flow of 9.3: createAuthUri, the browser at Google (world), then signInWithIdp with the callback URL and the sessionId. Includes a replay and a callback with the wrong sessionId.', { platform: 'web' });
    const start = await r.post('accounts:createAuthUri', { providerId: 'google.com', continueUri: r.fake.options.webRedirectUri, sessionId: SESSION, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } });
    const callback = r.world('googleVisit', { authUri: start.body.authUri, account: { sub: 'g-web', email: 'web.user@gmail.com' } }, (f) => f.google.visit(start.body.authUri, { sub: 'g-web', email: 'web.user@gmail.com' }));
    await r.post('accounts:signInWithIdp', { requestUri: callback, sessionId: 'T'.repeat(43), returnSecureToken: true, returnIdpCredential: false });
    const ok = await r.post('accounts:signInWithIdp', { requestUri: callback, sessionId: SESSION, returnSecureToken: true, returnIdpCredential: false });
    await r.post('accounts:signInWithIdp', { requestUri: callback, sessionId: SESSION, returnSecureToken: true, returnIdpCredential: false });
    assert.equal(ok.status, 200);
    return r.finish();
  },
  async 'ios-google-pkce'() {
    const r = new Rec('ios-google-pkce', 'The iOS flow of 11.2: the authorization URL (state, nonce, S256 challenge), the callback with RFC 9207 iss, the code exchange at Google\'s token endpoint, then signInWithIdp. The fixed random values are in the world steps; a replaying client must be given them.');
    const clientId = r.fake.options.iosClientIds[0];
    const redirect = `${reverseClientId(clientId)}:/oauth2redirect`;
    const verifier = 'V'.repeat(43);
    const rnd = { state: 'st-0123456789abcdef0123456789abcdef', nonce: 'nonce-0123456789abcdef0123456789', verifier };
    const url = `https://accounts.google.com/o/oauth2/v2/auth?${new URLSearchParams({ client_id: clientId, redirect_uri: redirect, response_type: 'code', scope: 'openid email', state: rnd.state, nonce: rnd.nonce, code_challenge: sha256url(verifier), code_challenge_method: 'S256', prompt: 'select_account' })}`;
    const callback = r.world('googleAuthorizeIos', { random: rnd, url, account: { sub: 'g-ios', email: 'ios.user@gmail.com' } }, (f) => f.google.authorizeIos(url, { sub: 'g-ios', email: 'ios.user@gmail.com' }));
    const code = new URL(callback).searchParams.get('code');
    const wrong = await r.call(GOOGLE_TOKEN_URL, formInit({ client_id: clientId, code, code_verifier: 'W'.repeat(43), grant_type: 'authorization_code', redirect_uri: redirect }));
    assert.equal(wrong.body.error, 'invalid_grant');
    const cb2 = r.world('googleAuthorizeIos', { random: rnd, url, account: { sub: 'g-ios', email: 'ios.user@gmail.com' } }, (f) => f.google.authorizeIos(url, { sub: 'g-ios', email: 'ios.user@gmail.com' }));
    const tokens = await r.call(GOOGLE_TOKEN_URL, formInit({ client_id: clientId, code: new URL(cb2).searchParams.get('code'), code_verifier: verifier, grant_type: 'authorization_code', redirect_uri: redirect }));
    const g = await r.googleIdp(tokens.body.id_token);
    assert.equal(g.status, 200);
    return r.finish();
  },
  async 'pending-second-factor'() {
    const r = new Rec('pending-second-factor', 'An account with a second factor answers mfaPendingCredential and no tokens. Clients built before phase 5 must show "This account uses two-step sign-in, which this version does not support yet" and stay signed out (3.8). Finalize is included for the later phase.');
    await r.signUp('mfa@example.com');
    r.world('enableTotp', { email: 'mfa@example.com' }, (f) => { f.enableTotp('mfa@example.com'); });
    const pw = await r.signIn('mfa@example.com');
    assert.ok(pw.body.mfaPendingCredential);
    const code = r.world('totpNow', { email: 'mfa@example.com' }, (f) => f.totpNow('mfa@example.com'));
    await r.post('accounts/mfaSignIn:finalize', { mfaPendingCredential: pw.body.mfaPendingCredential, totpVerificationInfo: { verificationCode: code } }, { v: 'v2' });
    return r.finish();
  },
};

export async function buildFixtures() {
  const out = new Map();
  for (const [name, build] of Object.entries(SCENARIOS)) out.set(`${name}.json`, `${JSON.stringify(await build(), null, 1)}\n`);
  return out;
}

const README = `# Account fixtures

Recorded request/response pairs of the fake identity service (tests/helpers/identity-fake.mjs, docs/ACCOUNTS-SPEC.md 13.1).
They are produced by tests/unit/accounts-fake-fixtures.test.mjs and rewritten with \`UPDRAFT_WRITE_FIXTURES=1\`. Do not edit by
hand: the web test fails when a file differs from what the fake produces. (web-strings.json is not a recorded flow: it stages the web UI
strings, see tests/unit/accounts-strings.test.mjs.)

Each file is one scripted flow:

\`\`\`
{ "schema": 1, "name", "description",
  "fake": { projectId, apiKey, seed, startMs, webRedirectUri, webClientId, iosClientIds, appleAudiences, options },
  "steps": [ step, ... ] }
\`\`\`

A step is one of

- \`{"type":"request","request":{method,url,headers,bodyFormat,body},"response":{status,body}}\` one HTTPS call the app makes.
  \`url\` is the real URL (host, path, \`?key=\`). \`headers\` holds only content-type and X-Firebase-Locale: platform headers
  (6.4) are the platform's own and are not part of the contract here. \`bodyFormat\` is \`json\` (body is an object), \`form\`
  (body is the urlencoded string) or \`none\` (GET). \`response.body\` is the parsed JSON the service answered.
- \`{"type":"world","event":...}\` something that happens outside the app: \`verify\`, \`reset\`, \`advance\` (milliseconds on the
  fake clock), \`inject\` (a service error, once or \`times\`), \`disable\`, \`enable\`, \`remove\`, \`createUser\`,
  \`linkProviderDirect\`, \`enableTotp\`, \`totpNow\`, \`googleIdToken\`, \`appleIdentityToken\`, \`appleAuthorizationCode\`,
  \`googleVisit\`, \`googleAuthorizeIos\`. A \`result\` field is what the app receives from that event (the Google ID token its
  credential port returns, the callback URL the browser returns, a TOTP code).

Replaying on a platform: feed the \`world\` results to the fake credential port or browser, make the client perform each
\`request\` step in order, answer it with the recorded \`response\` (MockWebServer, or a fake AuthTransport) and compare what the
client sent with the recorded request (method, path, \`key\`, the body fields). The ID tokens, refresh tokens and codes are fake
and deterministic. The clock starts at \`startMs\` and moves only by \`advance\` steps: a client under test must use an injected
clock set the same way.
`;

test('the committed fixtures are exactly what the fake produces; UPDRAFT_WRITE_FIXTURES=1 rewrites them', async () => {
  const built = await buildFixtures();
  built.set('README.md', README);
  if (process.env.UPDRAFT_WRITE_FIXTURES === '1') {
    await mkdir(DIR, { recursive: true });
    for (const [f, text] of built) await writeFile(path.join(DIR, f), text);
  }
  const HAND_KEPT = ['web-strings.json']; // staged UI strings, tests/unit/accounts-strings.test.mjs
  const have = (await readdir(DIR)).filter((f) => !HAND_KEPT.includes(f)).sort();
  assert.deepEqual(have, [...built.keys()].sort(), 'the set of files');
  for (const [f, text] of built) assert.equal(await readFile(path.join(DIR, f), 'utf8'), text, `${f} is stale: run UPDRAFT_WRITE_FIXTURES=1 node --test tests/unit/accounts-fake-fixtures.test.mjs`);
});

test('fixtures regenerate deterministically: two builds are byte-identical', async () => {
  const a = await buildFixtures();
  const b = await buildFixtures();
  assert.deepEqual([...a.entries()], [...b.entries()]);
  assert.ok(a.size >= 15);
});

/** Applies a recorded world step to a fresh fake and returns what the app would receive. */
function applyWorld(f, s) {
  switch (s.event) {
    case 'verify': return f.verify(s.email) && undefined;
    case 'reset': return f.reset(s.email, s.newPassword) && undefined;
    case 'advance': return f.advance(s.ms) && undefined;
    case 'inject': return f.inject(s.match, s.spec, { times: s.times ?? 1 });
    case 'disable': return f.disable(s.email);
    case 'enable': return f.enable(s.email);
    case 'remove': return f.remove(s.email);
    case 'createUser': return f.createUser({ email: s.email, password: s.password, emailVerified: s.emailVerified }) && undefined;
    case 'linkProviderDirect': return f.linkProviderDirect(s.email, s.providerId, s.rawId) && undefined;
    case 'enableTotp': return f.enableTotp(s.email) && undefined;
    case 'totpNow': return f.totpNow(s.email);
    case 'googleIdToken': return f.google.idToken(s.claims, s.extra);
    case 'appleIdentityToken': return f.apple.identityToken({ ...s.claims, nonce: s.rawNonce });
    case 'appleAuthorizationCode': return f.apple.authorizationCode(s.sub);
    case 'googleVisit': return f.google.visit(s.authUri, s.account);
    case 'googleAuthorizeIos': return f.google.authorizeIos(s.url, s.account);
    default: throw new Error(`unknown world event ${s.event}`);
  }
}

test('every fixture replays against a fresh fake: same requests, same responses, same world results', async () => {
  const files = (await readdir(DIR)).filter((f) => f.endsWith('.json') && f !== 'web-strings.json').sort();
  assert.ok(files.length >= 15);
  for (const file of files) {
    const fx = JSON.parse(await readFile(path.join(DIR, file), 'utf8'));
    assert.equal(fx.schema, 1);
    assert.equal(fx.name, file.replace(/\.json$/, ''));
    const f = createIdentityFake({ seed: fx.fake.seed, ...fx.fake.options });
    assert.equal(f.clock.now(), fx.fake.startMs);
    let nRequests = 0;
    for (const [i, s] of fx.steps.entries()) {
      const at = `${file} step ${i}`;
      if (s.type === 'world') {
        const out = applyWorld(f, s);
        if ('result' in s) assert.equal(out, s.result, `${at}: ${s.event}`);
        continue;
      }
      assert.equal(s.type, 'request', at);
      nRequests += 1;
      const { request: q, response: p } = s;
      const init = q.bodyFormat === 'form'
        ? formInit(Object.fromEntries(new URLSearchParams(q.body)), { headers: q.headers })
        : q.method === 'GET' ? { method: 'GET', redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin' }
          : jsonInit(q.body, { headers: q.headers });
      const r = await f.fetch(q.url, init);
      assert.equal(r.status, p.status, `${at}: status`);
      assert.deepEqual(await r.json(), p.body, `${at}: body`);
    }
    f.assertClean();
    assert.ok(nRequests >= 3, `${file} has requests`);
  }
});

test('the fixtures hold only fake credentials and no real-looking secret: no GOCSPX, no PEM, fake API key only, example hosts only', async () => {
  const files = (await readdir(DIR)).filter((f) => f.endsWith('.json') && f !== 'web-strings.json');
  for (const file of files) {
    const text = await readFile(path.join(DIR, file), 'utf8');
    assert.doesNotMatch(text, /GOCSPX-|-----BEGIN|client_secret/, file);
    for (const m of text.matchAll(/AIza[0-9A-Za-z_-]{35}/g)) assert.equal(m[0], createIdentityFake().options.apiKey, `${file}: only the fake key`);
    for (const m of text.matchAll(/"(?:idToken|refreshToken|access_token|refresh_token|id_token)": "([^"]+)"/g)) assert.match(m[1], /^(?:AMf-fake-rt-|fake-access-token-|[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$)/, `${file}: token shape`);
    const claims = (t) => JSON.parse(Buffer.from(t.split('.')[1], 'base64url'));
    for (const m of text.matchAll(/"idToken": "([^"]+)"/g)) assert.equal(claims(m[1]).aud, createIdentityFake().options.projectId, file);
  }
});

test('the fixtures cover the cases the platform tests must replay: T-FLOWS, T-ENUM, T-HIJACK A, A2, C, D, G, T-STATE inputs, T-TOKEN inputs', async () => {
  const names = (await readdir(DIR)).filter((f) => f.endsWith('.json') && f !== 'web-strings.json').map((f) => f.replace(/\.json$/, ''));
  for (const want of ['email-signup-verify-signin', 'signin-errors-and-enumeration', 'weak-passwords-and-policy', 'reset-and-change-password', 'refresh-rotation-and-failures', 'delete-account', 'google-native', 'google-add-password',
    'hijack-case-a-prehijack', 'hijack-case-a2-verified-by-victim', 'hijack-case-c-needs-confirmation', 'hijack-case-d-both-methods', 'hijack-case-g-planted-method', 'apple-signin-and-revocation', 'web-google-brokered', 'ios-google-pkce', 'pending-second-factor']) {
    assert.ok(names.includes(want), want);
  }
  // the definitive and the transient refresh failures are all there
  const all = (await Promise.all(names.map((n) => readFile(path.join(DIR, `${n}.json`), 'utf8')))).join('\n');
  for (const code of ['TOKEN_EXPIRED', 'USER_DISABLED', 'USER_NOT_FOUND', 'INVALID_REFRESH_TOKEN', 'INVALID_LOGIN_CREDENTIALS', 'TOO_MANY_ATTEMPTS_TRY_LATER', 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN', 'EMAIL_EXISTS', 'needConfirmation', 'mfaPendingCredential', 'FEDERATED_USER_ID_ALREADY_LINKED', 'INVALID_SESSION_ID', 'invalid_grant']) assert.ok(all.includes(code), code);
});
