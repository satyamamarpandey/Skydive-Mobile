// The fake identity service (docs/ACCOUNTS-SPEC.md 13.1). One in-memory implementation of every method of 2.2, used as
//   - an injected `fetch` in web unit tests          fake.fetch(url, init)
//   - a local HTTP server for Playwright e2e         await fake.listen()  -> { origin, rewrite(url), close() }
//   - the source of recorded request/response pairs  shared/fixtures/accounts/*.json (built by tests/unit/accounts-fake-fixtures.test.mjs)
// that the Kotlin (MockWebServer) and Swift (fake AuthTransport) tests replay. No dependency, no network, no real Google.
//
// It stands in for Identity Toolkit, Secure Token, Google's token endpoint and Google's sign-in page, with the behaviour the
// spec relies on (3.6): one account per email, trusted and untrusted providers, needConfirmation, refresh rotation,
// validSince, an email outbox with verify(email) / reset(email, newPassword) standing in for the hosted page, a password
// policy, rate limits and error injection per method, a brokered web Google flow with a fake accounts.google.com, an iOS
// code + PKCE flow, Apple identity tokens, Apple token revocation, and a pending second factor.
//
// ASSERTIONS ON EVERY REQUEST (13.1). A request that breaks one is recorded in fake.violations and, through fetch(), makes
// the call throw an InvariantError so the test that caused it fails:
//   host in the allowlist of 2.1 (only the three API hosts; nothing ever fetches accounts.google.com or appleid.apple.com),
//   https, method and content type, no redirect-following / cookies / cache (AC5) on the injected fetch, body under 64 KiB,
//   no JWT-shaped, code-shaped or password-shaped value in the URL, anything the fake ever issued or was sent as a secret
//   absent from the URL, the API key only as `key=` (never in a path, header or body), required headers of 6.4 per
//   platform, X-Firebase-Locale on sendOobCode, no unknown body field (AC2), createAuthUri never with `identifier` (3.9),
//   no client_secret to Google's token endpoint, no unlink of the last method (the client refuses locally, 3.5), a password
//   added to an unverified address (3.5), returnSecureToken / returnIdpCredential as 2.2 says.
//
// WHAT IS NOT REAL. Tokens carry an RS256 header but are signed with a fixed HMAC so the fake can reject a forged or edited
// one the way Google does; the clients verify no signature (4.3). TOTP enrolment (phase 5) is not implemented: enableTotp()
// marks an account as having a second factor so the pending-credential path and mfaSignIn:finalize can be exercised. Body
// shapes marked (unverified) in the spec (revokeToken, mfaSignIn) are as written there. Disabled users: lookup answers with
// disabled:true, refresh answers USER_DISABLED; whether the real service differs is unverified.

import { createHash, createHmac } from 'node:crypto';
import http from 'node:http';

const API_HOSTS = Object.freeze({ toolkit: 'identitytoolkit.googleapis.com', token: 'securetoken.googleapis.com', oauth: 'oauth2.googleapis.com' });
export const FAKE_HOSTS = Object.freeze({ ...API_HOSTS, google: 'accounts.google.com', apple: 'appleid.apple.com' });
export const MAX_BODY_BYTES = 64 * 1024;
export const FAKE_API_KEY = `AIza${'FakeKey'.repeat(5)}`; // 4 + 35 characters, passes the config validator
export const FAKE_START_MS = Date.UTC(2026, 11, 23, 9, 0, 0);

export class InvariantError extends Error {
  constructor(violations) { super(`identity fake: request breaks ${violations.length} invariant(s): ${violations.join('; ')}`); this.name = 'InvariantError'; this.violations = violations; }
}

const b64u = (buf) => Buffer.from(buf).toString('base64url');
const sha256 = (s) => createHash('sha256').update(s).digest();
const JWT_SHAPE = /[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*/;
const lc = (s) => String(s).toLowerCase();
const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

/** A clock the tests can move. */
export function createClock(start = FAKE_START_MS) {
  let t = start;
  return { now: () => t, advance: (ms) => { t += ms; return t; }, set: (ms) => { t = ms; } };
}

/** Allowed body fields per method (13.1: "no unknown field"). `req` fields are required by the service. */
const BODY = {
  'accounts:signUp': { allow: ['email', 'password', 'returnSecureToken', 'idToken'] },
  'accounts:signInWithPassword': { allow: ['email', 'password', 'returnSecureToken'] },
  'accounts:signInWithIdp': { allow: ['requestUri', 'postBody', 'returnSecureToken', 'returnIdpCredential', 'idToken', 'sessionId'] },
  'accounts:createAuthUri': { allow: ['providerId', 'continueUri', 'sessionId', 'authFlowType', 'customParameter'] },
  'accounts:lookup': { allow: ['idToken'] },
  'accounts:sendOobCode': { allow: ['requestType', 'idToken', 'email'] },
  'accounts:update': { allow: ['idToken', 'password', 'returnSecureToken', 'deleteProvider', 'deleteAttribute'] },
  'accounts:delete': { allow: ['idToken'] },
  'v2/accounts:revokeToken': { allow: ['providerId', 'tokenType', 'token', 'idToken'] },
  'v2/accounts/mfaSignIn:finalize': { allow: ['mfaPendingCredential', 'totpVerificationInfo'] },
};
const FORM = {
  token: ['grant_type', 'refresh_token'],
  'oauth2/token': ['client_id', 'code', 'code_verifier', 'grant_type', 'redirect_uri'],
};
const IDP_POST_BODY_KEYS = ['id_token', 'providerId', 'nonce'];

function reverseClientId(clientId) {
  // Google's iOS URL scheme: com.googleusercontent.apps.<the part of the client id before ".apps.googleusercontent.com">
  return `com.googleusercontent.apps.${String(clientId).replace(/\.apps\.googleusercontent\.com$/, '')}`;
}
export { reverseClientId };

// ---------- TOTP (RFC 6238, SHA-1, 30 s, 6 digits) with the fake's clock ----------
export function totpCode(secretBytes, ms, step = 30000) {
  const counter = Math.floor(ms / step);
  const msg = Buffer.alloc(8);
  msg.writeBigUInt64BE(BigInt(counter));
  const h = createHmac('sha1', secretBytes).update(msg).digest();
  const o = h[h.length - 1] & 0xf;
  const n = ((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3];
  return String(n % 1e6).padStart(6, '0');
}

export function createIdentityFake(options = {}) {
  const o = {
    projectId: 'updraft-fake-1',
    apiKey: FAKE_API_KEY,
    platform: 'any', // 'web' | 'android' | 'ios' | 'any': which key-restriction headers 6.4 requires
    seed: 'identity-fake-1',
    clock: createClock(),
    enumerationProtection: true, // 3.9, R8
    linkSameEmail: true, // "Link accounts that use the same email" (3.6)
    passwordSignIn: true,
    passwordPolicy: { enforce: true, minLength: 12 }, // R16; null: no policy endpoint, floor of 6 from the service
    passwordPolicyAvailable: true,
    webRedirectUri: 'https://app.updraft-fake.test/',
    webClientId: '100000000001-webclientfake1.apps.googleusercontent.com',
    iosClientIds: ['100000000002-iosguidefake1.apps.googleusercontent.com', '100000000003-ioscontrollerfake.apps.googleusercontent.com'],
    appleAudiences: ['dev.updraft.ios', 'dev.updraft.ios.controller'],
    googleIssuedDomains: ['gmail.com', 'googlemail.com'], // addresses Google issued: Google is a trusted provider for them (R15)
    revokeOnOverwrite: false, // case A: the docs do not say the attacker's refresh token dies (unverified)
    rotateRefresh: true, // 13.1: refresh rotation; the old refresh token stops working
    recentLoginSeconds: 300, // CREDENTIAL_TOO_OLD_LOGIN_AGAIN beyond this (AC9)
    perIpPerHour: { signUp: 100, createAuthUri: 120 }, // R14
    emailsPerDay: { verify: 1000, reset: 150 }, // R14
    authUriMode: 'code', // 'code' | 'handler' | 'idtoken': what createAuthUri answers (W0, 9.3)
    authUriHost: FAKE_HOSTS.google,
    allowedAndroid: null, // { packageName, certs: ['SHA1HEX'] }: key restriction; null = any
    allowedIosBundles: null, // ['dev.updraft.ios', ...]
    allowedReferrer: null, // 'https://app.updraft-fake.test/' (origin + "/"): key restriction on the web key
    strict: true, // fetch() throws on an invariant violation
    corsOrigin: '*',
    ...options,
  };
  o.passwordPolicy = options.passwordPolicy === undefined ? o.passwordPolicy : options.passwordPolicy;
  const clock = o.clock;
  const now = () => clock.now();
  const nowSec = () => Math.floor(now() / 1000);

  // ---------- state ----------
  const users = new Map(); // localId -> user
  const refreshTokens = new Map(); // token -> { localId, uv, authTime, signInProvider }
  const outbox = [];
  const requests = [];
  const violations = [];
  const secrets = new Set(); // every value that must never appear in a URL
  const issued = new Set(); // every token, code and id the fake handed out (tests search logs for these)
  const authSessions = new Map(); // web broker: state -> { sessionId, createdAt }
  const codes = new Map(); // google codes: code -> { kind, account, state, clientId, redirectUri, challenge, nonce, expiresAt, used }
  const appleCodes = new Map(); // authorization code -> { sub, revoked }
  const injections = [];
  const counters = { n: 0, ipHour: new Map(), emailDay: new Map(), uid: 0 };
  let mode = 'online'; // 'online' | 'offline' | 'hang'
  let googleChoice = null;
  const ids = { rtN: 0 };

  const rand = (label, bytes = 18) => { counters.n += 1; return b64u(sha256(`${o.seed}|${label}|${counters.n}`)).slice(0, Math.ceil(bytes * 4 / 3)); };
  const newLocalId = () => { counters.uid += 1; return b64u(sha256(`${o.seed}|uid|${counters.uid}`)).replace(/[-_]/g, 'x').slice(0, 28); };
  const note = (v) => { issued.add(v); secrets.add(v); return v; };

  // ---------- tokens ----------
  const SIGNING_KEY = `${o.seed}|signing`;
  const sign = (head, payload) => b64u(createHmac('sha256', SIGNING_KEY).update(`${head}.${payload}`).digest());
  function jwt(claims, extraHeader = {}) {
    const head = b64u(JSON.stringify({ alg: 'RS256', kid: 'fake-kid-1', typ: 'JWT', ...extraHeader }));
    const payload = b64u(JSON.stringify(claims));
    return `${head}.${payload}.${sign(head, payload)}`;
  }
  function parseJwt(tok) {
    if (typeof tok !== 'string') return null;
    const p = tok.split('.');
    if (p.length !== 3) return null;
    try {
      if (sign(p[0], p[1]) !== p[2]) return null;
      return { header: JSON.parse(Buffer.from(p[0], 'base64url')), claims: JSON.parse(Buffer.from(p[1], 'base64url')) };
    } catch { return null; }
  }

  function mintSession(user, signInProvider, authTime = nowSec()) {
    const iat = nowSec();
    const claims = {
      iss: `https://securetoken.google.com/${o.projectId}`, aud: o.projectId, auth_time: authTime, user_id: user.localId, sub: user.localId,
      iat, exp: iat + 3600, email: user.email, email_verified: user.emailVerified, uv: user.sessionVersion,
      firebase: { identities: identities(user), sign_in_provider: signInProvider },
    };
    const idToken = note(jwt(claims));
    ids.rtN += 1;
    const refreshToken = note(`AMf-fake-rt-${ids.rtN}-${rand('rt', 24)}`);
    refreshTokens.set(refreshToken, { localId: user.localId, uv: user.sessionVersion, authTime, signInProvider });
    return { idToken, refreshToken, expiresIn: '3600' };
  }
  function identities(user) {
    const r = {};
    if (user.email) r.email = [user.email];
    for (const p of user.providers) if (p.providerId !== 'password') r[p.providerId] = [p.rawId];
    return r;
  }

  // ---------- users ----------
  const normEmail = (e) => String(e).trim().toLowerCase();
  const byEmail = (email) => [...users.values()].find((u) => u.email === normEmail(email));
  const emailShape = (e) => typeof e === 'string' && /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(e) && Buffer.byteLength(e) <= 254;
  function createUser({ email, password = null, emailVerified = false, providers = [] }) {
    const u = {
      localId: newLocalId(), email: normEmail(email), emailVerified, password, providers: [], disabled: false, createdAt: now(), lastLoginAt: now(),
      validSince: nowSec(), sessionVersion: 1, displayName: '', photoUrl: '', passwordUpdatedAt: password ? now() : 0, mfa: null, appleRevoked: false,
    };
    if (password !== null) { u.providers.push({ providerId: 'password', rawId: u.email }); secrets.add(password); }
    for (const p of providers) u.providers.push({ ...p });
    users.set(u.localId, u);
    return u;
  }
  function providerUserInfo(u) {
    return u.providers.map((p) => {
      const r = { providerId: p.providerId, federatedId: p.providerId === 'password' ? u.email : p.rawId, rawId: p.providerId === 'password' ? u.email : p.rawId, email: p.providerId === 'password' ? u.email : (p.email ?? u.email) };
      if (p.providerId !== 'password') { if (u.displayName) r.displayName = u.displayName; if (u.photoUrl) r.photoUrl = u.photoUrl; }
      return r;
    });
  }
  function userFromIdToken(idToken, { recent = false } = {}) {
    const t = parseJwt(idToken);
    if (!t || t.header.alg !== 'RS256') return { err: 'INVALID_ID_TOKEN' };
    const c = t.claims;
    if (c.iss !== `https://securetoken.google.com/${o.projectId}` || c.aud !== o.projectId) return { err: 'INVALID_ID_TOKEN' };
    if (c.exp * 1000 <= now()) return { err: 'TOKEN_EXPIRED' };
    const u = users.get(c.sub);
    if (!u) return { err: 'USER_NOT_FOUND' };
    if (c.uv !== u.sessionVersion) return { err: 'TOKEN_EXPIRED' };
    if (recent && nowSec() - c.auth_time > o.recentLoginSeconds) return { err: 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN' };
    return { user: u, claims: c };
  }

  // ---------- responses ----------
  const ok = (body, status = 200) => ({ status, body });
  const err = (message, status = 400, extra = {}) => ({ status, body: { error: { code: status, message, errors: [{ message, domain: 'global', reason: 'invalid' }], ...extra } } });
  const tokenErr = (message) => ({ status: 400, body: { error: { code: 400, message, status: 'INVALID_ARGUMENT' } } });
  const oauthErr = (e, d) => ({ status: 400, body: { error: e, error_description: d } });

  function bump(map, key, limit) {
    const n = (map.get(key) ?? 0) + 1;
    map.set(key, n);
    return n > limit;
  }
  const hourKey = (what) => `${what}|${Math.floor(now() / 3600000)}`;
  const dayKey = (what) => `${what}|${Math.floor(now() / 86400000)}`;

  function policyFailure(password) {
    if (typeof password !== 'string' || password === '') return 'MISSING_PASSWORD';
    if (o.passwordPolicy && o.passwordPolicy.enforce) {
      if ([...password].length < o.passwordPolicy.minLength) return `PASSWORD_DOES_NOT_MEET_REQUIREMENTS : Missing password requirements: [Password must contain at least ${o.passwordPolicy.minLength} characters]`;
      return null;
    }
    return password.length < 6 ? 'WEAK_PASSWORD : Password should be at least 6 characters' : null;
  }

  function sessionResponse(user, kind, signInProvider, extra = {}) {
    const s = mintSession(user, signInProvider);
    user.lastLoginAt = now();
    return { kind, localId: user.localId, email: user.email, idToken: s.idToken, refreshToken: s.refreshToken, expiresIn: s.expiresIn, ...extra };
  }
  function mfaPending(user) {
    const pending = note(`fake-mfa-pending-${rand('mfa', 18)}`);
    mfaPendings.set(pending, { localId: user.localId, expiresAt: now() + 600000 });
    return { mfaPendingCredential: pending, mfaInfo: [{ mfaEnrollmentId: `mfa-${user.localId.slice(0, 8)}`, displayName: 'Authenticator', enrolledAt: new Date(now()).toISOString(), totpInfo: {} }] };
  }
  const mfaPendings = new Map();

  // ---------- Identity Toolkit methods ----------
  const toolkit = {
    'accounts:signUp'(b, req) {
      if (typeof b.idToken === 'string') return addPassword(b);
      if (!o.passwordSignIn) return err('OPERATION_NOT_ALLOWED');
      if (bump(counters.ipHour, hourKey('signUp'), o.perIpPerHour.signUp)) return err('TOO_MANY_ATTEMPTS_TRY_LATER');
      if (!emailShape(b.email)) return err('INVALID_EMAIL');
      const bad = policyFailure(b.password);
      if (bad) return err(bad);
      if (byEmail(b.email)) return err('EMAIL_EXISTS');
      const u = createUser({ email: b.email, password: b.password });
      return ok(sessionResponse(u, 'identitytoolkit#SignupNewUserResponse', 'password'));
    },
    'accounts:signInWithPassword'(b) {
      if (!o.passwordSignIn) return err('OPERATION_NOT_ALLOWED');
      if (typeof b.email !== 'string' || typeof b.password !== 'string') return err('MISSING_EMAIL');
      const u = byEmail(b.email);
      const hasPw = u && u.password !== null && u.providers.some((p) => p.providerId === 'password');
      if (!hasPw) return err(o.enumerationProtection ? 'INVALID_LOGIN_CREDENTIALS' : (u ? 'INVALID_PASSWORD' : 'EMAIL_NOT_FOUND'));
      if (u.password !== b.password) return err(o.enumerationProtection ? 'INVALID_LOGIN_CREDENTIALS' : 'INVALID_PASSWORD');
      if (u.disabled) return err('USER_DISABLED');
      if (u.mfa) return ok({ kind: 'identitytoolkit#VerifyPasswordResponse', ...mfaPending(u) });
      return ok(sessionResponse(u, 'identitytoolkit#VerifyPasswordResponse', 'password', { displayName: u.displayName, registered: true }));
    },
    'accounts:createAuthUri'(b) {
      if (bump(counters.ipHour, hourKey('createAuthUri'), o.perIpPerHour.createAuthUri)) return err('TOO_MANY_ATTEMPTS_TRY_LATER');
      if (b.providerId !== 'google.com') return err('INVALID_PROVIDER_ID');
      if (b.continueUri !== o.webRedirectUri) return err('INVALID_CONTINUE_URI');
      if (typeof b.sessionId !== 'string' || b.sessionId.length < 16) return err('MISSING_SESSION_ID');
      const state = note(`fakestate-${rand('state', 18)}`);
      authSessions.set(state, { sessionId: b.sessionId, createdAt: now(), used: false });
      secrets.add(b.sessionId);
      const q = new URLSearchParams();
      q.set('client_id', o.webClientId);
      q.set('redirect_uri', o.authUriMode === 'handler' ? `https://${o.projectId}.firebaseapp.com/__/auth/handler` : o.webRedirectUri);
      q.set('response_type', o.authUriMode === 'idtoken' ? 'id_token' : 'code');
      q.set('scope', 'openid email');
      q.set('state', state);
      if (b.customParameter && b.customParameter.prompt) q.set('prompt', String(b.customParameter.prompt));
      return ok({ kind: 'identitytoolkit#CreateAuthUriResponse', authUri: `https://${o.authUriHost}/o/oauth2/auth?${q}`, providerId: 'google.com', registered: false, forExistingProvider: false, sessionId: b.sessionId });
    },
    'accounts:signInWithIdp'(b) {
      const current = typeof b.idToken === 'string' ? userFromIdToken(b.idToken, { recent: true }) : null;
      if (current && current.err) return err(current.err);
      const a = resolveIdp(b);
      if (a.err) return err(a.err);
      return idpSignIn(a.assertion, current ? current.user : null);
    },
    'accounts:lookup'(b) {
      const r = userFromIdToken(b.idToken);
      if (r.err) return err(r.err);
      const u = r.user;
      const rec = {
        localId: u.localId, email: u.email, emailVerified: u.emailVerified, providerUserInfo: providerUserInfo(u), validSince: String(u.validSince),
        lastLoginAt: String(u.lastLoginAt), createdAt: String(u.createdAt), lastRefreshAt: new Date(now()).toISOString(),
      };
      if (u.password !== null) { rec.passwordHash = 'fake-hash'; rec.passwordUpdatedAt = u.passwordUpdatedAt; }
      if (u.displayName) rec.displayName = u.displayName;
      if (u.photoUrl) rec.photoUrl = u.photoUrl;
      if (u.disabled) rec.disabled = true;
      if (u.mfa) rec.mfaInfo = [{ mfaEnrollmentId: `mfa-${u.localId.slice(0, 8)}`, displayName: 'Authenticator', enrolledAt: new Date(u.createdAt).toISOString(), totpInfo: {} }];
      return ok({ kind: 'identitytoolkit#GetAccountInfoResponse', users: [rec] });
    },
    'accounts:sendOobCode'(b, req) {
      const locale = req.headers['x-firebase-locale'] ?? '';
      if (b.requestType === 'VERIFY_EMAIL') {
        const r = userFromIdToken(b.idToken);
        if (r.err) return err(r.err);
        if (bump(counters.emailDay, dayKey('verify'), o.emailsPerDay.verify)) return err('TOO_MANY_ATTEMPTS_TRY_LATER : Exceeded the daily quota for verification emails');
        outbox.push({ to: r.user.email, type: 'verify', locale, code: note(`oob-${rand('oob', 18)}`), at: now(), used: false });
        return ok({ kind: 'identitytoolkit#GetOobConfirmationCodeResponse', email: r.user.email });
      }
      if (b.requestType === 'PASSWORD_RESET') {
        if (!emailShape(b.email)) return err('INVALID_EMAIL');
        const u = byEmail(b.email);
        if (!u) return o.enumerationProtection ? ok({ kind: 'identitytoolkit#GetOobConfirmationCodeResponse', email: normEmail(b.email) }) : err('EMAIL_NOT_FOUND');
        if (bump(counters.emailDay, dayKey('reset'), o.emailsPerDay.reset)) return err('TOO_MANY_ATTEMPTS_TRY_LATER : Exceeded the daily quota for reset emails');
        outbox.push({ to: u.email, type: 'reset', locale, code: note(`oob-${rand('oob', 18)}`), at: now(), used: false });
        return ok({ kind: 'identitytoolkit#GetOobConfirmationCodeResponse', email: u.email });
      }
      return err('INVALID_REQ_TYPE');
    },
    'accounts:update'(b) {
      const r = userFromIdToken(b.idToken, { recent: true });
      if (r.err) return err(r.err);
      const u = r.user;
      if (b.password !== undefined) {
        if (!u.providers.some((p) => p.providerId === 'password')) return err('OPERATION_NOT_ALLOWED');
        const bad = policyFailure(b.password);
        if (bad) return err(bad);
        u.password = b.password;
        secrets.add(b.password);
        u.passwordUpdatedAt = now();
        u.validSince = nowSec();
        u.sessionVersion += 1; // R15: every old token expires
      }
      if (Array.isArray(b.deleteProvider)) {
        for (const id of b.deleteProvider) {
          const before = u.providers.length;
          u.providers = u.providers.filter((p) => p.providerId !== id);
          if (u.providers.length === before) return err('NO_SUCH_PROVIDER');
          if (id === 'password') u.password = null;
        }
      }
      if (Array.isArray(b.deleteAttribute)) {
        for (const a of b.deleteAttribute) { if (a === 'DISPLAY_NAME') u.displayName = ''; else if (a === 'PHOTO_URL') u.photoUrl = ''; else return err('INVALID_ARGUMENT'); }
      }
      const res = { kind: 'identitytoolkit#SetAccountInfoResponse', localId: u.localId, email: u.email, providerUserInfo: providerUserInfo(u), passwordHash: u.password !== null ? 'fake-hash' : undefined };
      if (b.returnSecureToken) {
        const s = mintSession(u, r.claims.firebase.sign_in_provider, r.claims.auth_time);
        Object.assign(res, { idToken: s.idToken, refreshToken: s.refreshToken, expiresIn: s.expiresIn });
      }
      return ok(res);
    },
    'accounts:delete'(b) {
      const r = userFromIdToken(b.idToken, { recent: true });
      if (r.err) return err(r.err);
      users.delete(r.user.localId); // old refresh tokens then answer USER_NOT_FOUND, like the service
      return ok({ kind: 'identitytoolkit#DeleteAccountResponse' });
    },
    'v2/passwordPolicy'() {
      if (!o.passwordPolicyAvailable || !o.passwordPolicy) return err('CONFIGURATION_NOT_FOUND', 400);
      return ok({
        customStrengthOptions: { minPasswordLength: o.passwordPolicy.minLength, maxPasswordLength: 4096 },
        allowedNonAlphanumericCharacters: [...'^$*.[]{}()?"!@#%&/\\,><\':;|_~`+='],
        enforcementState: o.passwordPolicy.enforce ? 'ENFORCE' : 'OFF', forceUpgradeOnSignin: false,
        schemaVersion: 1,
      });
    },
    'v2/accounts:revokeToken'(b) {
      const r = userFromIdToken(b.idToken);
      if (r.err) return err(r.err);
      if (b.providerId !== 'apple.com') return err('INVALID_PROVIDER_ID');
      const link = r.user.providers.find((p) => p.providerId === 'apple.com');
      const code = appleCodes.get(b.token);
      if (!link || !code || code.sub !== link.rawId || code.revoked || code.used) return err('INVALID_IDP_RESPONSE');
      code.used = true;
      r.user.appleRevoked = true;
      return ok({});
    },
    'v2/accounts/mfaSignIn:finalize'(b) {
      const p = mfaPendings.get(b.mfaPendingCredential);
      if (!p || p.expiresAt <= now()) return err('INVALID_MFA_PENDING_CREDENTIAL');
      const u = users.get(p.localId);
      if (!u || !u.mfa) return err('INVALID_MFA_PENDING_CREDENTIAL');
      const v = b.totpVerificationInfo && b.totpVerificationInfo.verificationCode;
      if (typeof v !== 'string' || ![-1, 0, 1].some((d) => totpCode(u.mfa.secret, now() + d * 30000) === v)) return err('INVALID_CODE');
      mfaPendings.delete(b.mfaPendingCredential);
      return ok(sessionResponse(u, 'identitytoolkit#FinalizeMfaSignInResponse', p.provider ?? 'password'));
    },
  };

  function addPassword(b) {
    const r = userFromIdToken(b.idToken, { recent: true });
    if (r.err) return err(r.err);
    const u = r.user;
    if (u.providers.some((p) => p.providerId === 'password')) return err('EMAIL_EXISTS');
    const bad = policyFailure(b.password);
    if (bad) return err(bad);
    u.password = b.password;
    secrets.add(b.password);
    u.passwordUpdatedAt = now();
    u.providers.push({ providerId: 'password', rawId: u.email });
    const s = mintSession(u, r.claims.firebase.sign_in_provider, r.claims.auth_time);
    return ok({ kind: 'identitytoolkit#SignupNewUserResponse', localId: u.localId, email: u.email, idToken: s.idToken, refreshToken: s.refreshToken, expiresIn: s.expiresIn });
  }

  // ---------- federated sign-in (3.4, 3.6) ----------
  const trusted = (providerId, email, verified) => {
    if (!verified) return false;
    if (providerId === 'apple.com') return true;
    if (providerId === 'google.com') return o.googleIssuedDomains.includes(String(email).split('@')[1]);
    return false;
  };

  function resolveIdp(b) {
    const pb = new URLSearchParams(typeof b.postBody === 'string' ? b.postBody : '');
    // web, brokered: requestUri is the callback URL, sessionId binds it to createAuthUri
    if (typeof b.sessionId === 'string') {
      let cb;
      try { cb = new URL(b.requestUri); } catch { return { err: 'INVALID_IDP_RESPONSE' }; }
      const state = cb.searchParams.get('state');
      const code = cb.searchParams.get('code');
      if (`${cb.origin}${cb.pathname}` !== o.webRedirectUri || !state || !code || cb.searchParams.has('id_token') || cb.hash) return { err: 'INVALID_IDP_RESPONSE' };
      const sess = authSessions.get(state);
      if (!sess || sess.used || sess.sessionId !== b.sessionId || now() - sess.createdAt > 600000) return { err: 'INVALID_SESSION_ID' };
      const c = codes.get(code);
      if (!c || c.kind !== 'broker' || c.used || c.state !== state || c.expiresAt <= now()) return { err: 'INVALID_IDP_RESPONSE' };
      sess.used = true;
      c.used = true;
      return { assertion: { providerId: 'google.com', rawId: c.account.sub, email: normEmail(c.account.email), emailVerified: c.account.emailVerified !== false, displayName: c.account.name ?? '', photoUrl: c.account.picture ?? '' } };
    }
    const providerId = pb.get('providerId');
    if (providerId !== 'google.com' && providerId !== 'apple.com') return { err: 'INVALID_PROVIDER_ID' };
    const token = pb.get('id_token');
    const t = parseJwt(token);
    if (!t) return { err: 'INVALID_IDP_RESPONSE' };
    const c = t.claims;
    if (c.exp * 1000 <= now()) return { err: 'INVALID_IDP_RESPONSE' };
    if (providerId === 'google.com') {
      if (!['https://accounts.google.com', 'accounts.google.com'].includes(c.iss) || ![o.webClientId, ...o.iosClientIds].includes(c.aud)) return { err: 'INVALID_IDP_RESPONSE' };
      return { assertion: { providerId, rawId: c.sub, email: normEmail(c.email), emailVerified: c.email_verified === true || c.email_verified === 'true', displayName: c.name ?? '', photoUrl: c.picture ?? '' } };
    }
    if (providerId === 'apple.com') {
      if (c.iss !== 'https://appleid.apple.com' || !o.appleAudiences.includes(c.aud)) return { err: 'INVALID_IDP_RESPONSE' };
      const raw = pb.get('nonce');
      if (!raw || c.nonce !== sha256(raw).toString('hex')) return { err: 'INVALID_IDP_RESPONSE' };
      secrets.add(raw);
      return { assertion: { providerId, rawId: c.sub, email: normEmail(c.email), emailVerified: c.email_verified === true || c.email_verified === 'true', displayName: '', photoUrl: '' } };
    }
    return { err: 'INVALID_PROVIDER_ID' };
  }

  function idpSignIn(a, current) {
    const kind = 'identitytoolkit#VerifyAssertionResponse';
    const linkedOwner = [...users.values()].find((u) => u.providers.some((p) => p.providerId === a.providerId && p.rawId === a.rawId));
    const sameEmail = byEmail(a.email);
    const base = { federatedId: a.rawId, providerId: a.providerId, email: a.email, emailVerified: a.emailVerified };
    const finish = (u, isNewUser) => {
      if (a.displayName) u.displayName = a.displayName;
      if (a.photoUrl) u.photoUrl = a.photoUrl;
      if (u.disabled) return err('USER_DISABLED');
      if (u.mfa) return ok({ kind, ...mfaPending(u) });
      return ok(sessionResponse(u, kind, a.providerId, {
        ...base, emailVerified: u.emailVerified, isNewUser, displayName: u.displayName, fullName: u.displayName, photoUrl: u.photoUrl,
        rawUserInfo: JSON.stringify({ email: a.email, name: u.displayName, picture: u.photoUrl, id: a.rawId }),
        oauthIdToken: 'dropped-by-the-client', oauthAccessToken: 'dropped-by-the-client',
      }));
    };
    if (current) { // linking (3.5)
      if (linkedOwner && linkedOwner.localId !== current.localId) return err('FEDERATED_USER_ID_ALREADY_LINKED');
      if (sameEmail && sameEmail.localId !== current.localId) return err('EMAIL_EXISTS');
      if (!current.providers.some((p) => p.providerId === a.providerId)) current.providers.push({ providerId: a.providerId, rawId: a.rawId, email: a.email });
      if (a.email === current.email && trusted(a.providerId, a.email, a.emailVerified)) current.emailVerified = true;
      return finish(current, false);
    }
    if (linkedOwner) return finish(linkedOwner, false);
    if (!sameEmail || !o.linkSameEmail) {
      if (sameEmail && !o.linkSameEmail) return err('EMAIL_EXISTS');
      const u = createUser({ email: a.email, emailVerified: a.emailVerified, providers: [{ providerId: a.providerId, rawId: a.rawId, email: a.email }] });
      return finish(u, true);
    }
    if (!trusted(a.providerId, a.email, a.emailVerified)) {
      // case C and G: an untrusted method meeting an existing account never signs in and never links
      return ok({ kind, needConfirmation: true, email: a.email, federatedId: a.rawId, providerId: a.providerId, verifiedProvider: sameEmail.providers.map((p) => p.providerId), errorMessage: 'NEED_CONFIRMATION' });
    }
    if (!sameEmail.emailVerified) { // case A: a trusted provider overwrites the untrusted method
      const had = sameEmail.providers.some((p) => p.providerId === 'password');
      sameEmail.providers = sameEmail.providers.filter((p) => p.providerId !== 'password');
      sameEmail.password = null;
      sameEmail.emailVerified = true;
      if (had && o.revokeOnOverwrite) { sameEmail.sessionVersion += 1; sameEmail.validSince = nowSec(); }
    }
    sameEmail.providers.push({ providerId: a.providerId, rawId: a.rawId, email: a.email });
    return finish(sameEmail, false);
  }

  // ---------- Secure Token ----------
  function refresh(form) {
    if (form.get('grant_type') !== 'refresh_token') return tokenErr('INVALID_GRANT_TYPE');
    const rt = form.get('refresh_token');
    const rec = refreshTokens.get(rt);
    if (!rec) return tokenErr('INVALID_REFRESH_TOKEN');
    const u = users.get(rec.localId);
    if (!u) return tokenErr('USER_NOT_FOUND');
    if (u.disabled) return tokenErr('USER_DISABLED');
    if (rec.uv !== u.sessionVersion) return tokenErr('TOKEN_EXPIRED');
    const s = mintSession(u, rec.signInProvider, rec.authTime);
    if (o.rotateRefresh) refreshTokens.delete(rt); else { refreshTokens.delete(s.refreshToken); s.refreshToken = rt; refreshTokens.set(rt, rec); }
    return ok({ access_token: s.idToken, expires_in: s.expiresIn, token_type: 'Bearer', refresh_token: s.refreshToken, id_token: s.idToken, user_id: u.localId, project_id: '000000000000' });
  }

  // ---------- Google's token endpoint (iOS code + PKCE, 11.2) ----------
  function googleToken(form) {
    if (form.get('grant_type') !== 'authorization_code') return oauthErr('unsupported_grant_type', 'Invalid grant_type');
    const c = codes.get(form.get('code'));
    if (!c || c.kind !== 'ios' || c.used || c.expiresAt <= now()) return oauthErr('invalid_grant', 'Bad Request');
    c.used = true;
    if (form.get('client_id') !== c.clientId || form.get('redirect_uri') !== c.redirectUri) return oauthErr('invalid_grant', 'Bad Request');
    const verifier = form.get('code_verifier') ?? '';
    secrets.add(verifier);
    if (b64u(sha256(verifier)) !== c.challenge) return oauthErr('invalid_grant', 'Invalid code verifier.');
    const idToken = googleIdToken({ ...c.account, aud: c.clientId, azp: c.clientId, nonce: c.nonce });
    return ok({ access_token: note(`fake-access-token-${rand("at", 24)}`), expires_in: 3599, scope: 'openid https://www.googleapis.com/auth/userinfo.email', token_type: 'Bearer', id_token: idToken });
  }

  function googleIdToken({ sub, email, emailVerified = true, name, picture, aud, azp, nonce, iss = 'https://accounts.google.com', expiresInSec = 3600, ...rest }) {
    const iat = nowSec();
    const claims = { iss, aud, sub, email, email_verified: emailVerified, iat, exp: iat + expiresInSec, ...(azp ? { azp } : {}), ...(nonce ? { nonce } : {}), ...(name ? { name } : {}), ...(picture ? { picture } : {}), ...rest };
    return note(jwt(claims));
  }

  // ---------- the fake accounts.google.com ----------
  const google = {
    /** The account the next sign-in page picks: { sub, email, emailVerified?, name?, picture? } or { deny: true }. */
    signInAs(account) { googleChoice = account; },
    /** Android (Credential Manager): the ID token the app receives. aud defaults to the web client id. */
    idToken(account, extra = {}) { return googleIdToken({ aud: o.webClientId, ...account, ...extra }); },
    /** Web: simulates the browser at the sign-in page. Returns the callback URL the page would redirect to. */
    visit(authUri, account = googleChoice) {
      const u = new URL(authUri);
      if (u.hostname !== o.authUriHost || !u.pathname.startsWith('/o/oauth2/')) throw new Error('not a Google authorization URL');
      const p = u.searchParams;
      if (p.get('client_id') !== o.webClientId) throw new Error('unknown client_id');
      const redirect = p.get('redirect_uri');
      if (redirect !== o.webRedirectUri) throw new Error('redirect_uri_mismatch');
      const state = p.get('state');
      if (!account) throw new Error('no account chosen: call fake.google.signInAs()');
      const cb = new URL(redirect);
      if (account.deny) { cb.searchParams.set('error', 'access_denied'); cb.searchParams.set('state', state); return cb.href; }
      const code = note(`4/0fake-${rand('code', 24)}`);
      codes.set(code, { kind: 'broker', account, state, expiresAt: now() + 600000, used: false });
      cb.searchParams.set('state', state);
      cb.searchParams.set('code', code);
      cb.searchParams.set('scope', 'email openid https://www.googleapis.com/auth/userinfo.email');
      cb.searchParams.set('authuser', '0');
      cb.searchParams.set('prompt', 'consent');
      return cb.href;
    },
    /** iOS: simulates ASWebAuthenticationSession on Google's v2 authorization endpoint. Returns the callback URL. */
    authorizeIos(authUrl, account = googleChoice) {
      const u = new URL(authUrl);
      const p = u.searchParams;
      if (u.origin !== `https://${FAKE_HOSTS.google}` || u.pathname !== '/o/oauth2/v2/auth') throw new Error('not Google\'s v2 authorization endpoint');
      const clientId = p.get('client_id');
      if (!o.iosClientIds.includes(clientId)) throw new Error('unknown iOS client_id');
      const redirect = p.get('redirect_uri');
      if (redirect !== `${reverseClientId(clientId)}:/oauth2redirect`) throw new Error('redirect_uri_mismatch');
      for (const [k, v] of [['response_type', 'code'], ['code_challenge_method', 'S256']]) if (p.get(k) !== v) throw new Error(`bad ${k}`);
      if (!p.get('code_challenge') || !p.get('state') || !p.get('nonce')) throw new Error('state, nonce and code_challenge are required');
      if (!account) throw new Error('no account chosen: call fake.google.signInAs()');
      const cb = new URL(redirect);
      if (account.deny) { cb.searchParams.set('error', 'access_denied'); cb.searchParams.set('state', p.get('state')); return cb.href; }
      const code = note(`4/0fake-ios-${rand('code', 24)}`);
      codes.set(code, { kind: 'ios', account, clientId, redirectUri: redirect, challenge: p.get('code_challenge'), nonce: p.get('nonce'), expiresAt: now() + 600000, used: false });
      cb.searchParams.set('state', p.get('state'));
      cb.searchParams.set('code', code);
      cb.searchParams.set('scope', 'email openid');
      cb.searchParams.set('iss', 'https://accounts.google.com'); // RFC 9207
      return cb.href;
    },
  };

  const apple = {
    /** A Sign in with Apple identity token. nonce is the RAW nonce; the token carries its lowercase hex SHA-256 (4.3). */
    identityToken({ sub, email, emailVerified = true, aud = o.appleAudiences[0], nonce, iss = 'https://appleid.apple.com', expiresInSec = 3600, ...rest }) {
      const iat = nowSec();
      return note(jwt({ iss, aud, sub, email, email_verified: emailVerified, iat, exp: iat + expiresInSec, ...(nonce ? { nonce: sha256(nonce).toString('hex'), nonce_supported: true } : {}), ...rest }));
    },
    authorizationCode(sub) { const c = note(`fake-apple-code-${rand('ac', 18)}`); appleCodes.set(c, { sub, revoked: false, used: false }); return c; },
  };

  // ---------- request checking (13.1) ----------
  function methodKey(host, path, method) {
    if (host === API_HOSTS.toolkit) return path.replace(/^\/(?:v1\/)?/, '');
    if (host === API_HOSTS.token) return path === '/v1/token' ? 'token' : `securetoken${path}`;
    if (host === API_HOSTS.oauth) return path === '/token' ? 'oauth2/token' : `oauth2${path}`;
    return `${host}${path}`;
  }

  function checkRequest(req, init) {
    const v = [];
    const { url, headers } = req;
    const host = url.hostname;
    if (url.protocol !== 'https:') v.push('not https');
    if (url.username || url.password) v.push('credentials in the URL');
    if (url.port) v.push('explicit port');
    const hostOk = Object.values(API_HOSTS).includes(host);
    if (!hostOk) v.push(`host ${host} is not one of the API hosts of 2.1 (Updraft code never requests accounts.google.com or appleid.apple.com)`);
    if (host === API_HOSTS.oauth && o.platform !== 'ios' && o.platform !== 'any') v.push('oauth2.googleapis.com is used by iOS only');
    const key = methodKey(host, url.pathname, req.method);
    const isGet = key === 'v2/passwordPolicy';
    if (hostOk) {
      if (isGet && req.method !== 'GET') v.push('passwordPolicy is a GET');
      if (!isGet && req.method !== 'POST') v.push(`method ${req.method} (all methods are POST except passwordPolicy)`);
    }
    // content type and body
    const ctype = (headers['content-type'] ?? '').split(';')[0].trim().toLowerCase();
    const bytes = Buffer.byteLength(req.body ?? '', 'utf8');
    if (bytes > MAX_BODY_BYTES) v.push(`body of ${bytes} bytes exceeds 64 KiB`);
    let body = null;
    let form = null;
    if (hostOk && !isGet) {
      const wantForm = host !== API_HOSTS.toolkit;
      if (ctype !== (wantForm ? 'application/x-www-form-urlencoded' : 'application/json')) v.push(`content type "${ctype}"`);
      if (wantForm) { form = new URLSearchParams(req.body ?? ''); } else {
        try { body = JSON.parse(req.body ?? ''); if (!isObj(body)) throw new Error('x'); } catch { v.push('body is not a JSON object'); body = null; }
      }
    } else if (isGet && req.body) v.push('GET with a body');
    // URL: query, secrets
    const qkeys = [...url.searchParams.keys()];
    if (host === API_HOSTS.toolkit || host === API_HOSTS.token) {
      if (qkeys.length !== 1 || qkeys[0] !== 'key' || url.searchParams.getAll('key').length !== 1) v.push(`query must be exactly key=<API key> (got ${qkeys.join(',') || 'nothing'})`);
      if (!url.searchParams.get('key')) v.push('API key missing');
    } else if (hostOk && url.search) v.push('Google\'s token endpoint takes no query');
    const urlText = (() => { try { return decodeURIComponent(`${url.pathname}${url.search}`); } catch { return `${url.pathname}${url.search}`; } })();
    const keyValue = url.searchParams.get('key');
    const urlNoKey = keyValue ? urlText.replace(`key=${keyValue}`, '') : urlText;
    if (JWT_SHAPE.test(urlNoKey)) v.push('a JWT-shaped value in the URL');
    if (/(?:^|[\/=&])4\/0[\w-]{10,}/.test(urlNoKey) || /\b(?:code|password|token|refresh_token|id_token|idToken|access_token|code_verifier|sessionId|nonce)=/.test(urlNoKey)) v.push('a credential-named parameter or code-shaped value in the URL');
    for (const s of secrets) if (typeof s === 'string' && s.length >= 8 && urlNoKey.includes(s)) { v.push('a password, token, code or id that the fake issued or was sent appears in the URL'); break; }
    const apiKey = o.apiKey;
    if (urlNoKey.includes(apiKey)) v.push('the API key appears outside key=');
    for (const [h, val] of Object.entries(headers)) if (String(val).includes(apiKey)) v.push(`the API key appears in header ${h}`);
    if (req.body && String(req.body).includes(apiKey)) v.push('the API key appears in the body');
    for (const h of ['authorization', 'cookie', 'x-goog-api-key']) if (h in headers) v.push(`header ${h} must not be sent`);
    // required headers of 6.4
    if (hostOk && (host === API_HOSTS.toolkit || host === API_HOSTS.token)) {
      if (o.platform === 'android') {
        if (!headers['x-android-package']) v.push('X-Android-Package missing (6.4)');
        if (!/^[0-9A-F]{40}$/.test(headers['x-android-cert'] ?? '')) v.push('X-Android-Cert must be the signing certificate SHA-1, upper-case hex without colons (6.4)');
      }
      if (o.platform === 'ios' && !headers['x-ios-bundle-identifier']) v.push('X-Ios-Bundle-Identifier missing (6.4)');
      if (o.platform === 'web' && init && init.referrerPolicy !== 'strict-origin') v.push('referrerPolicy "strict-origin" is required on account requests (6.4)');
    }
    if (key === 'accounts:sendOobCode' && !(headers['x-firebase-locale'] ?? '').trim()) v.push('X-Firebase-Locale missing on sendOobCode (2.2)');
    if (key !== 'accounts:sendOobCode' && 'x-firebase-locale' in headers) v.push('X-Firebase-Locale is for sendOobCode only');
    // injected fetch options (AC5, 9.1)
    if (init) {
      if (init.redirect !== 'error') v.push('redirects must not be followed: redirect: "error" (AC5)');
      if (o.platform === 'web') {
        if (init.credentials !== 'omit') v.push('credentials: "omit" is required (9.1)');
        if (init.cache !== 'no-store') v.push('cache: "no-store" is required (9.1)');
      }
    }
    // fields
    if (body && BODY[key]) {
      for (const f of Object.keys(body)) if (!BODY[key].allow.includes(f)) v.push(`unknown field "${f}" in ${key} (AC2)`);
      semantic(key, body, v);
    } else if (body && hostOk && !BODY[key]) v.push(`${key} is not a method of 2.2`);
    if (form) {
      const allow = FORM[key];
      if (!allow) v.push(`${key} is not a method of 2.2`); else for (const f of new Set(form.keys())) if (!allow.includes(f)) v.push(`unknown form field "${f}" in ${key}${f === 'client_secret' ? ' (no client secret ever ships, AC11)' : ''}`);
    }
    return v;
  }

  function semantic(key, b, v) {
    const str = (f) => typeof b[f] === 'string';
    if (key === 'accounts:createAuthUri' && 'identifier' in b) v.push('createAuthUri sent with identifier (the enumeration lookup, 3.9)');
    if (key === 'accounts:signUp') {
      if (b.returnSecureToken !== true && !str('idToken')) v.push('signUp needs returnSecureToken:true');
      if (str('idToken')) {
        const r = userFromIdToken(b.idToken);
        if (r.user && b.email !== r.user.email) v.push('signUp with idToken must carry the account\'s own email');
        if (r.user && !r.user.emailVerified) v.push('a password must not be added to an unverified address (3.5)');
      }
    }
    if (key === 'accounts:signInWithPassword' && b.returnSecureToken !== true) v.push('signInWithPassword needs returnSecureToken:true');
    if (key === 'accounts:signInWithIdp') {
      if (b.returnSecureToken !== true) v.push('signInWithIdp needs returnSecureToken:true');
      if ('returnIdpCredential' in b && b.returnIdpCredential !== false) v.push('returnIdpCredential must be false');
      if (str('postBody') && b.postBody !== '') {
        const pb = new URLSearchParams(b.postBody);
        for (const k of new Set(pb.keys())) if (!IDP_POST_BODY_KEYS.includes(k)) v.push(`unknown postBody field "${k}" (AC2)`);
        if (!pb.get('id_token') || !pb.get('providerId')) v.push('postBody needs id_token and providerId');
        if (pb.get('providerId') === 'apple.com' && !pb.get('nonce')) v.push('Apple postBody needs the raw nonce');
        if (pb.get('providerId') === 'google.com' && pb.has('nonce')) v.push('Google postBody carries no nonce (2.2)');
      }
      if (!str('requestUri')) v.push('signInWithIdp needs requestUri');
      if (str('sessionId') && (b.postBody ?? '') !== '') v.push('the web flow sends sessionId and an empty postBody');
    }
    if (key === 'accounts:update') {
      if (b.password !== undefined && b.returnSecureToken !== true) v.push('a password change needs returnSecureToken:true (the new pair must be stored)');
      if (Array.isArray(b.deleteProvider)) {
        const r = userFromIdToken(b.idToken);
        if (r.user && r.user.providers.every((p) => b.deleteProvider.includes(p.providerId))) v.push('unlinking the last method: the client refuses locally (3.5)');
      }
      if (b.deleteAttribute !== undefined && !(Array.isArray(b.deleteAttribute) && b.deleteAttribute.every((a) => a === 'DISPLAY_NAME' || a === 'PHOTO_URL'))) v.push('deleteAttribute must be a list of DISPLAY_NAME / PHOTO_URL');
    }
    if (key === 'accounts:sendOobCode') {
      if (b.requestType === 'VERIFY_EMAIL' && (!str('idToken') || 'email' in b)) v.push('VERIFY_EMAIL carries idToken and no email');
      if (b.requestType === 'PASSWORD_RESET' && (!str('email') || 'idToken' in b)) v.push('PASSWORD_RESET carries email and no idToken');
    }
  }

  // ---------- dispatch ----------
  function dispatch(req) {
    const host = req.url.hostname;
    const key = methodKey(host, req.url.pathname, req.method);
    const apiKeyParam = req.url.searchParams.get('key');
    if ((host === API_HOSTS.toolkit || host === API_HOSTS.token) && apiKeyParam !== o.apiKey) return err('API key not valid. Please pass a valid API key.', 400, { status: 'INVALID_ARGUMENT' });
    if (host === API_HOSTS.toolkit || host === API_HOSTS.token) {
      if (o.allowedAndroid && req.headers['x-android-package']) {
        if (req.headers['x-android-package'] !== o.allowedAndroid.packageName || !o.allowedAndroid.certs.includes(req.headers['x-android-cert'])) return err('Requests from this Android client application are blocked.', 403);
      } else if (o.allowedAndroid && o.platform === 'android') return err('Requests from this Android client application <empty> are blocked.', 403);
      if (o.allowedIosBundles && !o.allowedIosBundles.includes(req.headers['x-ios-bundle-identifier'])) return err('Requests from this iOS client application are blocked.', 403);
      if (o.allowedReferrer && req.headers.referer !== o.allowedReferrer) return err('Requests from referer <empty> are blocked.', 403);
    }
    const injected = takeInjection(key);
    if (injected) {
      if (injected.networkError) return { networkError: true };
      if (injected.hang) return { hang: true };
      if (injected.body !== undefined) return { status: injected.status ?? 200, body: injected.body, headers: injected.headers };
      if (injected.error) return host === API_HOSTS.token ? { ...tokenErr(injected.error), status: injected.status ?? 400 } : err(injected.error, injected.status ?? 400);
      if (injected.status) return { status: injected.status, body: injected.status >= 500 ? { error: { code: injected.status, message: 'Internal error encountered.', status: 'INTERNAL' } } : {} };
    }
    if (host === API_HOSTS.toolkit) {
      const fn = toolkit[key];
      if (!fn) return err('NOT_FOUND', 404);
      let body = {};
      if (req.method === 'POST') { try { body = JSON.parse(req.body ?? '{}'); } catch { return err('INVALID_JSON', 400); } }
      return fn(body, req);
    }
    if (host === API_HOSTS.token && key === 'token') return refresh(new URLSearchParams(req.body ?? ''));
    if (host === API_HOSTS.oauth && key === 'oauth2/token') return googleToken(new URLSearchParams(req.body ?? ''));
    return err('NOT_FOUND', 404);
  }

  function takeInjection(key) {
    for (const inj of injections) {
      if (inj.match !== '*' && inj.match !== key) continue;
      if (inj.skip > 0) { inj.skip -= 1; continue; }
      if (inj.times <= 0) continue;
      inj.times -= 1;
      return inj.spec;
    }
    return null;
  }

  function record(req) {
    const entry = {
      n: requests.length + 1, at: now(), method: req.method, host: req.url.hostname, path: req.url.pathname, key: methodKey(req.url.hostname, req.url.pathname, req.method),
      query: Object.fromEntries(req.url.searchParams), headers: { ...req.headers }, body: req.body ?? null,
    };
    requests.push(entry);
    if (req.body) { // everything a person typed counts as a secret from now on (AC6 tests search for it)
      try { const j = JSON.parse(req.body); for (const f of ['password', 'idToken', 'refreshToken', 'sessionId', 'mfaPendingCredential']) if (typeof j[f] === 'string') secrets.add(j[f]); } catch { /* form */ }
      try { const p = new URLSearchParams(req.body); for (const f of ['refresh_token', 'code', 'code_verifier']) if (p.get(f)) secrets.add(p.get(f)); } catch { /* json */ }
    }
    return entry;
  }

  function normaliseHeaders(h) {
    const out = {};
    if (!h) return out;
    if (typeof h.forEach === 'function' && !Array.isArray(h)) h.forEach((v, k) => { out[lc(k)] = String(v); });
    else if (Array.isArray(h)) for (const [k, v] of h) out[lc(k)] = String(v);
    else for (const [k, v] of Object.entries(h)) out[lc(k)] = String(v);
    return out;
  }

  const toResponse = (r) => new Response(r.body === undefined ? null : JSON.stringify(r.body), { status: r.status, headers: { 'content-type': 'application/json; charset=UTF-8', ...(r.headers ?? {}) } });

  async function serve(req, signal) {
    if (mode === 'offline') throw new TypeError('fetch failed (the fake is offline)');
    const r = mode === 'hang' ? { hang: true } : dispatch(req); // a hanging request never reaches the service: nothing is created
    if (r.networkError) throw new TypeError('fetch failed (injected network error)');
    if (r.hang) {
      return new Promise((_, reject) => {
        const abort = () => reject(Object.assign(new Error('The operation was aborted.'), { name: 'AbortError' }));
        if (signal) { if (signal.aborted) abort(); else signal.addEventListener('abort', abort, { once: true }); }
      });
    }
    return toResponse(r);
  }

  // ---------- public API ----------
  const fake = {
    options: o,
    clock,
    requests,
    violations,
    outbox,
    google,
    apple,
    get mode() { return mode; },
    setMode(m) { if (!['online', 'offline', 'hang'].includes(m)) throw new Error('mode'); mode = m; },

    /** fetch-compatible. Breaking an invariant throws InvariantError (and is recorded) when options.strict. */
    async fetch(input, init = {}) {
      let url;
      try { url = new URL(typeof input === 'string' ? input : input.url ?? String(input)); } catch { throw new TypeError('Invalid URL'); }
      const req = {
        method: String(init.method ?? 'GET').toUpperCase(), url, headers: normaliseHeaders(init.headers),
        body: init.body === undefined || init.body === null ? undefined : (typeof init.body === 'string' ? init.body : String(init.body)),
      };
      if (init.body instanceof URLSearchParams && !req.headers['content-type']) req.headers['content-type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
      record(req);
      const bad = checkRequest(req, init);
      if (bad.length) { violations.push(...bad.map((m) => `${requests.at(-1).key}: ${m}`)); if (o.strict) throw new InvariantError(bad); }
      return serve(req, init.signal);
    },
    clearViolations() { violations.length = 0; },
    assertClean() { if (violations.length) throw new InvariantError(violations.slice()); },

    /** Error injection: fake.inject('accounts:signInWithPassword', { error: 'TOO_MANY_ATTEMPTS_TRY_LATER', times: 1 }).
     *  spec: { error } | { status } | { body, status } | { networkError: true } | { hang: true }; times (default 1), skip (default 0). */
    inject(match, spec, { times = 1, skip = 0 } = {}) { injections.push({ match, spec, times: spec.times ?? times, skip: spec.skip ?? skip }); },
    clearInjections() { injections.length = 0; },

    // ---- the world: what the "hosted page", the owner's console and an attacker can do ----
    /** The hosted verification page: the person opens the link in the latest unused verify mail for `email`. */
    verify(email) {
      const m = [...outbox].reverse().find((x) => x.to === normEmail(email) && x.type === 'verify' && !x.used);
      if (!m) throw new Error('no verification mail for that address');
      m.used = true;
      const u = byEmail(email);
      if (u) u.emailVerified = true;
      return u;
    },
    /** The hosted reset page: sets the password, verifies the address, expires every session (R15). */
    reset(email, newPassword) {
      const m = [...outbox].reverse().find((x) => x.to === normEmail(email) && x.type === 'reset' && !x.used);
      if (!m) throw new Error('no reset mail for that address');
      const u = byEmail(email);
      if (!u) throw new Error('no such account');
      const bad = policyFailure(newPassword);
      if (bad) throw new Error(`the hosted page refuses that password: ${bad}`);
      m.used = true;
      u.password = newPassword;
      secrets.add(newPassword);
      if (!u.providers.some((p) => p.providerId === 'password')) u.providers.push({ providerId: 'password', rawId: u.email });
      u.emailVerified = true;
      u.passwordUpdatedAt = now();
      u.validSince = nowSec();
      u.sessionVersion += 1;
      return u;
    },
    /** Sign-up by someone else, with no client involved (an attacker calling the REST API, or a seeded account). */
    createUser({ email, password = null, emailVerified = false, providers = [] }) { return createUser({ email, password, emailVerified, providers }); },
    /** Case G: a method planted on an account by calling the API directly. */
    linkProviderDirect(email, providerId, rawId, providerEmail) {
      const u = byEmail(email);
      if (!u) throw new Error('no such account');
      u.providers.push({ providerId, rawId, email: providerEmail ?? u.email });
      return u;
    },
    disable(email) { const u = byEmail(email); u.disabled = true; },
    enable(email) { const u = byEmail(email); u.disabled = false; },
    remove(email) { const u = byEmail(email); if (u) users.delete(u.localId); },
    /** Marks the account as having a second factor; returns the secret bytes so a test can compute codes (phase 5 builds enrolment). */
    enableTotp(email) { const u = byEmail(email); u.mfa = { secret: sha256(`${o.seed}|totp|${u.localId}`).subarray(0, 20) }; return u.mfa.secret; },
    totpNow(email) { return totpCode(byEmail(email).mfa.secret, now()); },
    advance(ms) { return clock.advance(ms); },
    user(email) { return byEmail(email) ?? null; },
    userById(id) { return users.get(id) ?? null; },
    users() { return [...users.values()]; },
    hasRefreshToken(t) { return refreshTokens.has(t); },
    /** Every token, code and id the fake issued, and every password or code it was sent: tests search logs and the DOM for these (AC6). */
    secretValues() { return [...secrets, ...issued].filter((s) => typeof s === 'string' && s.length >= 8); },
    /** Plain data about the world for assertions: no secrets. */
    snapshot() {
      return [...users.values()].map((u) => ({ localId: u.localId, email: u.email, emailVerified: u.emailVerified, providers: u.providers.map((p) => p.providerId).sort(), disabled: u.disabled, hasPassword: u.password !== null, sessionVersion: u.sessionVersion }));
    },
    appleRevoked(email) { return !!byEmail(email)?.appleRevoked; },

    // ---- HTTP server for e2e ----
    /** Starts a loopback server. URLs are `<origin>/<real host><real path>`: use rewrite(realUrl) or route a page's fetches. */
    async listen(port = 0) {
      const server = http.createServer(async (rq, rs) => {
        const cors = { 'access-control-allow-origin': o.corsOrigin, 'access-control-allow-headers': 'content-type, x-firebase-locale, x-android-package, x-android-cert, x-ios-bundle-identifier', 'access-control-allow-methods': 'GET, POST, OPTIONS', 'access-control-max-age': '600' };
        if (rq.method === 'OPTIONS') { rs.writeHead(204, cors); rs.end(); return; }
        const chunks = [];
        for await (const c of rq) { chunks.push(c); if (chunks.reduce((n, x) => n + x.length, 0) > MAX_BODY_BYTES + 1024) break; }
        const m = /^\/([a-z0-9.-]+)(\/.*)$/.exec(rq.url ?? '');
        if (!m) { rs.writeHead(404, cors); rs.end(); return; }
        const url = new URL(`https://${m[1]}${m[2]}`);
        if (m[1] === FAKE_HOSTS.google && rq.method === 'GET') { // the fake sign-in page: picks the chosen account and redirects
          try {
            const loc = url.pathname === '/o/oauth2/v2/auth' ? google.authorizeIos(url.href) : google.visit(url.href);
            rs.writeHead(302, { ...cors, location: loc }); rs.end();
          } catch (e) { rs.writeHead(400, { ...cors, 'content-type': 'text/plain' }); rs.end(String(e.message)); }
          return;
        }
        const req = { method: rq.method, url, headers: normaliseHeaders(rq.headers), body: chunks.length ? Buffer.concat(chunks).toString('utf8') : undefined };
        delete req.headers.host; delete req.headers.connection; delete req.headers['content-length']; delete req.headers.origin; delete req.headers['accept-encoding'];
        record(req);
        const bad = checkRequest(req, null);
        if (bad.length) { violations.push(...bad.map((x) => `${requests.at(-1).key}: ${x}`)); rs.writeHead(400, { ...cors, 'content-type': 'application/json' }); rs.end(JSON.stringify({ error: { code: 400, message: 'FAKE_INVARIANT', errors: bad.map((x) => ({ message: x })) } })); return; }
        if (mode === 'offline') { rq.socket.destroy(); return; }
        const r = mode === 'hang' ? { hang: true } : dispatch(req);
        if (r.networkError) { rq.socket.destroy(); return; }
        if (r.hang) return; // never answers: the client's 15 s timeout is the test
        rs.writeHead(r.status, { ...cors, 'content-type': 'application/json; charset=UTF-8', ...(r.headers ?? {}) });
        rs.end(r.body === undefined ? '' : JSON.stringify(r.body));
      });
      await new Promise((res) => server.listen(port, '127.0.0.1', res));
      const origin = `http://127.0.0.1:${server.address().port}`;
      return {
        origin,
        rewrite(real) { const u = new URL(real); return `${origin}/${u.host}${u.pathname}${u.search}`; },
        close() { return new Promise((res) => { server.closeAllConnections?.(); server.close(res); }); },
      };
    },
  };
  return fake;
}

/** The request the spec's table (2.2) calls a conforming client's: a helper for tests that want a client-shaped call without
 *  a client. Never used by the fake itself. */
export function toolkitUrl(method, key = FAKE_API_KEY, v = 'v1') { return `https://${API_HOSTS.toolkit}/${v}/${method}?key=${key}`; }
export function tokenUrl(key = FAKE_API_KEY) { return `https://${API_HOSTS.token}/v1/token?key=${key}`; }
export const GOOGLE_TOKEN_URL = `https://${API_HOSTS.oauth}/token`;
export function jsonInit(body, extra = {}) {
  const { headers = {}, ...rest } = extra;
  return { method: 'POST', body: JSON.stringify(body), redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin', ...rest, headers: { 'content-type': 'application/json', ...headers } };
}
export function formInit(fields, extra = {}) {
  const { headers = {}, ...rest } = extra;
  return { method: 'POST', body: new URLSearchParams(fields).toString(), redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin', ...rest, headers: { 'content-type': 'application/x-www-form-urlencoded', ...headers } };
}
