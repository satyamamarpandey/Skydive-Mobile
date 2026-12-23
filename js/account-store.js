// The account state machine (docs/ACCOUNTS-SPEC.md 3, 4, 5): sealed persistence, single-flight refresh, the flows of 3.1 to 3.3,
// 3.7 and 3.12. Pure logic over injected parts (api, vault, kv, latch, limiter, clock), so every flow runs against the fake
// identity service in tests/helpers/identity-fake.mjs with no browser.
//
// What an account is: identity only (K2). Nothing in this file touches settings, permissions, the gate or a run (AC1); the only
// outward effects are the calls of js/account-api.js and the sealed record in the account vault.
//
// States: SignedOut, Pending (a password account whose address is not verified), SignedIn. A network failure never changes the
// state. Phase W4 adds the Google redirect flow (9.3), linking and unlinking (3.5) and the existing-account notice (3.4, 3.6);
// a second factor is phase W5 (an account that has one is refused politely, 3.8).
//
// Result convention: every public async method resolves to { ok: true, ... } or { ok: false, code, ... } and never rejects.
// `code` comes from a fixed vocabulary the UI maps to catalogue strings; no server text is ever passed on (AC6, T4).

import { checkAuthUri } from './account-api.js';
import { checkFirebaseIdToken } from './account-jwt.js';
import { checkEmail, checkPassword, effectiveMinLength } from './account-rules.js';

export const SEALED_KEY = 'account';
export const META_KEY = 'account.meta';
export const REAUTH_WINDOW_MS = 5 * 60 * 1000; // AC9
export const RENEW_BEFORE_MS = 5 * 60 * 1000; // 4.1: renewed when under 5 minutes remain
export const DAILY_CHECK_MS = 24 * 60 * 60 * 1000; // 3.7
export const REFRESH_ATTEMPTS = 3; // 3.12
const MAX_TOKEN_CHARS = 4096;
export const SEEN_KEY = 'account.seen'; // kv: { v, salt, hashes } salted SHA-256 of the last SEEN_MAX localIds, never the ids (3.4 step 4)
export const SEEN_MAX = 8;
export const CHOICE_KEY = 'account.choice'; // kv: 'skip' once the person chose "Continue without an account" (7)
export const FLOW_MAX_AGE_MS = 10 * 60 * 1000; // AC7
const NEXT_ALLOWED = new Set(['delete', 'addpassword', 'fresh', 'account']); // what the screen resumes after a Google re-authentication
const INTENTS = new Set(['signin', 'link', 'reauth']);
const CALLBACK_FORBIDDEN = ['id_token', 'access_token', 'token_type', 'refresh_token'];

const DEFINITIVE_REFRESH = new Set(['TOKEN_EXPIRED', 'USER_DISABLED', 'USER_NOT_FOUND', 'INVALID_REFRESH_TOKEN']);
const CREDENTIAL_CODES = new Set(['INVALID_LOGIN_CREDENTIALS', 'EMAIL_NOT_FOUND', 'INVALID_PASSWORD', 'USER_DISABLED', 'INVALID_EMAIL', 'MISSING_PASSWORD', 'MISSING_EMAIL']);
const WEAK_CODES = new Set(['WEAK_PASSWORD', 'PASSWORD_DOES_NOT_MEET_REQUIREMENTS']);
const GOOGLE_CODES = new Set(['INVALID_IDP_RESPONSE', 'INVALID_SESSION_ID', 'MISSING_SESSION_ID', 'INVALID_CONTINUE_URI', 'INVALID_PROVIDER_ID', 'OPERATION_NOT_ALLOWED', 'INVALID_REQUEST_URI', 'KEY_RESTRICTED']);

const defaultRandomBytes = (n) => globalThis.crypto.getRandomValues(new Uint8Array(n));
const defaultSha256 = async (text) => [...new Uint8Array(await globalThis.crypto.subtle.digest('SHA-256', new TextEncoder().encode(text)))].map((b) => b.toString(16).padStart(2, '0')).join('');
const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const tokenOk = (s) => typeof s === 'string' && s.length > 0 && s.length <= MAX_TOKEN_CHARS;

const b64u = (bytes) => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

/**
 * createAccountStore({ api, vault, kv, latch, limiter, projectId, now, sleep, random, isRunActive, onEvent, onSignedOut,
 *                      redirectUri, pending, randomBytes, sha256 })
 *  api      js/account-api.js createAuthApi(...)
 *  vault    createVault({ kv, aad: 'updraft.account.v1', keyName: 'wrap.account' }) from js/vault.js
 *  kv       { get, put, delete } (js/idb.js openKv('updraft', 'vault'))
 *  latch    js/account-latch.js
 *  limiter  js/account-rules.js createAttemptLimiter(...)
 *  onEvent  (name) => void, called with 'account.signin', 'account.signout', 'account.deleted' only: no identifier (4.2)
 *  onSignedOut  called after every local sign-out; the app uses it to end listening before a wall shows (7.1)
 *  redirectUri  ACCOUNT.web.redirectUri: where Google sends the person back (9.3); absent: no Google flow
 *  pending      { set, remove } for the one-time flow record (sessionStorage['updraft.auth.pending'] in the page, 9.3 step 2); absent: no Google flow
 *  randomBytes  (n) => Uint8Array; sha256  (text) => hex string (webcrypto in the page)
 */
export function createAccountStore({
  api, vault, kv, latch, limiter, projectId,
  now = () => Date.now(), sleep = (ms) => new Promise((r) => setTimeout(r, ms)), random = Math.random,
  isRunActive = () => false, onEvent = () => {}, onSignedOut = () => {},
  redirectUri = '', pending = null, randomBytes = defaultRandomBytes, sha256 = defaultSha256,
}) {
  // ---------- memory (the ID token lives here and nowhere else, 4.1) ----------
  let status = 'SignedOut';
  let rt = null;
  let uid = null;
  let idToken = null;
  let idExp = 0;
  let email = '';
  let emailVerified = false;
  let providers = [];
  let createdAt = null;
  let lastCheck = 0;
  let recentAuth = null; // { at, uid }
  let existing = null; // the existing-account notice (3.4 step 4): { createdAt, used: [providerId] } until answered
  let policyMin = 0;
  let busy = false;
  let refreshP = null;
  let initP = null;
  let writeChain = Promise.resolve();
  let epoch = 0; // moves whenever the session is emptied
  const listeners = new Set();

  const snapshot = () => Object.freeze({
    status, email, emailVerified, providers: Object.freeze([...providers]), createdAt,
    hasPassword: providers.includes('password'), busy, passwordMin: effectiveMinLength(policyMin),
    existing: existing ? Object.freeze({ createdAt: existing.createdAt, used: Object.freeze([...existing.used]) }) : null,
  });
  const emit = () => { const s = snapshot(); for (const fn of [...listeners]) { try { fn(s); } catch { /* a listener must not break the store */ } } };

  const event = (name) => { try { onEvent(name); } catch { /* the log is best-effort */ } };

  // ---------- sealed persistence (4.2) ----------
  const queue = (job) => (writeChain = writeChain.then(job, job));
  function persist() {
    return queue(async () => {
      if (!rt || !uid) return;
      await kv.put(SEALED_KEY, await vault.seal({ rt, uid }));
      await kv.put(META_KEY, { v: 1, email, emailVerified, providers: [...providers], createdAt, lastCheck, ...(existing ? { existing: { createdAt: existing.createdAt, used: [...existing.used] } } : {}) });
    });
  }

  function dropMemory() {
    rt = null; uid = null; idToken = null; idExp = 0; email = ''; emailVerified = false; providers = []; createdAt = null;
    lastCheck = 0; recentAuth = null; existing = null; status = 'SignedOut';
    refreshP = null; // a refresh of the old session is not the answer for a new one
    epoch += 1;
  }

  const gone = () => ({ ok: false, code: rt ? 'generic' : 'signedOut' });

  /** An answer to a request made before the session was emptied is dropped: it signs nobody in and ends no newer session. */
  async function ask(request) {
    const at = epoch;
    const r = await request;
    return epoch === at ? r : { ok: false, kind: 'gone' };
  }

  /** False when somebody signed out while the old session was ending: then nothing new is taken in. */
  async function replaceSession() {
    const done = localSignOut();
    const at = epoch;
    await done;
    return epoch === at;
  }

  /** Queued behind writes already on their way, so a late one cannot put the session back. */
  const wipeStorage = () => queue(async () => {
    try { await vault.destroy(); } catch { /* nothing to destroy */ }
    try { await kv.delete(SEALED_KEY); } catch { /* nothing to delete */ }
    try { await kv.delete(META_KEY); } catch { /* nothing to delete */ }
  });

  /** Local sign-out: works offline, never waits for the network (AC3). */
  async function localSignOut(name = 'account.signout') {
    const was = status !== 'SignedOut';
    dropMemory();
    try { pending?.remove(); } catch { /* no sessionStorage: there is no flow to clear */ } // 3.7
    emit();
    await wipeStorage();
    if (was) event(name);
    try { onSignedOut(); } catch { /* the wall is best-effort here; Stop paths are separate */ }
  }

  // ---------- tokens ----------
  /** Validates a token response (4.3) and takes it into memory. { ok } or { ok: false, code: 'badToken' }. */
  function adopt({ localId, idTokenValue, refreshToken }) {
    if (!tokenOk(idTokenValue) || !tokenOk(refreshToken) || typeof localId !== 'string') return { ok: false, code: 'badToken' };
    const c = checkFirebaseIdToken(idTokenValue, { projectId, localId, now: now() });
    if (!c.ok) return { ok: false, code: 'badToken' };
    if (uid !== null && uid !== localId) return { ok: false, code: 'mismatch' };
    uid = localId;
    rt = refreshToken;
    idToken = idTokenValue;
    idExp = c.claims.exp * 1000;
    if (typeof c.claims.email === 'string' && c.claims.email) email = c.claims.email;
    if (typeof c.claims.email_verified === 'boolean') emailVerified = c.claims.email_verified;
    return { ok: true, claims: c.claims };
  }

  function setStatusFromFacts() {
    status = rt ? (emailVerified ? 'SignedIn' : 'Pending') : 'SignedOut';
  }

  function mapFailure(r, { password = false } = {}) {
    if (r.kind === 'gone') return gone();
    if (r.kind === 'network') return { ok: false, code: 'network' };
    if (r.kind === 'server') return { ok: false, code: 'network' };
    if (r.kind === 'bad') return { ok: false, code: 'generic' };
    if (r.code === 'TOO_MANY_ATTEMPTS_TRY_LATER') { if (password) limiter.recordTooMany(); return { ok: false, code: r.quota ? 'quota' : 'tooMany' }; }
    if (r.code === 'EMAIL_EXISTS') return { ok: false, code: 'exists' };
    if (CREDENTIAL_CODES.has(r.code)) return { ok: false, code: 'credentials' };
    if (WEAK_CODES.has(r.code)) return { ok: false, code: 'weak' };
    if (r.code === 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN') return { ok: false, code: 'reauth' };
    if (r.code === 'FEDERATED_USER_ID_ALREADY_LINKED') return { ok: false, code: 'linkedElsewhere' };
    if (GOOGLE_CODES.has(r.code)) return { ok: false, code: 'google' };
    return { ok: false, code: 'generic' };
  }

  // ---------- the install's memory of which accounts it has held (3.4 step 4) ----------
  async function loadSeen() {
    let seen = null;
    try { seen = await kv.get(SEEN_KEY); } catch { seen = null; }
    if (isObj(seen) && typeof seen.salt === 'string' && seen.salt && Array.isArray(seen.hashes)) return { v: 1, salt: seen.salt, hashes: seen.hashes.filter((h) => typeof h === 'string').slice(-SEEN_MAX) };
    return { v: 1, salt: b64u(randomBytes(16)), hashes: [] };
  }
  const hashId = (salt, localId) => sha256(`${salt}|${localId}`);
  async function hasSeen(localId) {
    const seen = await loadSeen();
    return seen.hashes.includes(await hashId(seen.salt, localId));
  }
  async function rememberSeen(localId) {
    try {
      const seen = await loadSeen();
      const h = await hashId(seen.salt, localId);
      seen.hashes = [...seen.hashes.filter((x) => x !== h), h].slice(-SEEN_MAX);
      await kv.put(SEEN_KEY, seen);
    } catch { /* the notice is a safety net; losing the list only means one more notice */ }
  }

  async function exclusive(fn) {
    if (busy) return { ok: false, code: 'busy' };
    busy = true;
    emit();
    try { return await fn(); } catch { return { ok: false, code: 'generic' }; } finally { busy = false; emit(); }
  }

  const needLatch = () => (latch.held() ? null : { ok: false, code: 'latch' });
  const waitPassword = () => { const w = limiter.passwordWaitMs(); return w > 0 ? { ok: false, code: 'wait', waitMs: w } : null; };

  // ---------- refresh (single flight, 4.1) ----------
  async function doRefresh() {
    if (!rt) return { ok: false, code: 'signedOut' };
    const token = rt;
    const at = epoch;
    let last = { ok: false, code: 'network' };
    for (let attempt = 1; attempt <= REFRESH_ATTEMPTS; attempt++) {
      const r = await ask(api.refresh(token));
      if (r.kind === 'gone') return gone();
      if (r.ok) {
        const d = r.data;
        const got = adopt({ localId: d.user_id, idTokenValue: d.id_token, refreshToken: d.refresh_token });
        if (!got.ok) { await localSignOut(); return { ok: false, code: 'signedOut' }; }
        setStatusFromFacts();
        await persist().catch(() => {}); // storage trouble must not break a flow that already worked
        emit();
        return { ok: true };
      }
      if (r.kind === 'rejected' && DEFINITIVE_REFRESH.has(r.code)) { await localSignOut(); return { ok: false, code: 'signedOut' }; }
      last = mapFailure(r);
      if (r.kind === 'rejected') return last; // a 4xx that is not definitive: not worth repeating
      if (attempt < REFRESH_ATTEMPTS) await sleep(Math.round((300 + random() * 700) * attempt));
      if (epoch !== at) return gone(); // the old token is not sent again
    }
    return last;
  }
  function refreshNow() {
    if (refreshP) return refreshP;
    const p = doRefresh().finally(() => { if (refreshP === p) refreshP = null; });
    refreshP = p;
    return p;
  }

  /** A valid ID token, renewed when under 5 minutes remain; null when signed out or the service cannot be reached. */
  async function freshIdToken() {
    if (!rt) return null;
    if (idToken && idExp - now() > RENEW_BEFORE_MS) return idToken;
    const r = await refreshNow();
    return r.ok ? idToken : null;
  }

  /** accounts:lookup -> facts about the account. Updates emailVerified and the provider list. */
  async function lookup() {
    const at = epoch;
    const tok = await freshIdToken();
    if (!tok) return { ok: false, code: rt ? 'network' : 'signedOut' };
    const r = await ask(api.lookup(tok));
    if (!r.ok) {
      if (r.kind === 'rejected' && r.code === 'USER_NOT_FOUND') { await localSignOut(); return { ok: false, code: 'signedOut' }; }
      return mapFailure(r);
    }
    const u = Array.isArray(r.data.users) ? r.data.users[0] : null;
    if (!isObj(u) || u.localId !== uid) return { ok: false, code: 'generic' };
    if (u.disabled === true) { await localSignOut(); return { ok: false, code: 'signedOut' }; }
    emailVerified = u.emailVerified === true;
    if (typeof u.email === 'string' && u.email) email = u.email;
    providers = Array.isArray(u.providerUserInfo) ? [...new Set(u.providerUserInfo.map((p) => p && p.providerId).filter((p) => typeof p === 'string'))] : providers;
    const made = Number(u.createdAt);
    createdAt = Number.isFinite(made) && made > 0 ? made : createdAt;
    setStatusFromFacts();
    await persist().catch(() => {}); // storage trouble must not break a flow that already worked
    if (epoch !== at) return gone();
    emit();
    return { ok: true, emailVerified, providers: [...providers], createdAt };
  }

  // ---------- public API ----------
  const store = {
    state: snapshot,
    onChange(fn) { listeners.add(fn); return () => listeners.delete(fn); },

    /** Loads the sealed session. A blob that will not open (tampered, key gone) signs out and wipes (T-TOKEN). Never throws. */
    init() {
      initP ||= (async () => {
        const at = epoch;
        let sealed;
        try { sealed = await kv.get(SEALED_KEY); } catch { return snapshot(); } // storage unreadable: stay signed out, wipe nothing
        if (!sealed) return snapshot();
        const obj = await vault.open(sealed);
        let meta = null;
        try { meta = await kv.get(META_KEY); } catch { meta = null; }
        if (epoch !== at) return snapshot(); // signed out while the session was being read
        if (!obj || !tokenOk(obj.rt) || typeof obj.uid !== 'string' || !obj.uid) { await wipeStorage(); return snapshot(); }
        rt = obj.rt;
        uid = obj.uid;
        email = isObj(meta) && typeof meta.email === 'string' ? meta.email : '';
        emailVerified = isObj(meta) && meta.emailVerified === true;
        providers = isObj(meta) && Array.isArray(meta.providers) ? meta.providers.filter((p) => typeof p === 'string') : [];
        createdAt = isObj(meta) && Number.isFinite(meta.createdAt) ? meta.createdAt : null;
        lastCheck = isObj(meta) && Number.isFinite(meta.lastCheck) ? meta.lastCheck : 0;
        const ex = isObj(meta) ? meta.existing : null;
        existing = isObj(ex) && Array.isArray(ex.used) ? { createdAt: Number.isFinite(ex.createdAt) ? ex.createdAt : null, used: ex.used.filter((p) => typeof p === 'string').slice(0, 8) } : null;
        setStatusFromFacts();
        emit();
        return snapshot();
      })();
      return initP;
    },

    /** Reads the service's password policy; it can raise the floor of 12, never lower it (3.10). Failure keeps the floor. */
    async loadPasswordPolicy() {
      const r = await api.passwordPolicy();
      const min = r.ok && isObj(r.data.customStrengthOptions) ? r.data.customStrengthOptions.minPasswordLength : 0;
      policyMin = Number.isInteger(min) && min > 0 ? min : 0;
      emit();
      return { ok: true, min: effectiveMinLength(policyMin) };
    },

    /** 3.1: sign up, seal the refresh token, state Pending, send the verification link once. */
    signUp(rawEmail, password) {
      return exclusive(async () => {
        const blocked = needLatch() || waitPassword();
        if (blocked) return blocked;
        const addr = String(rawEmail ?? '').trim();
        const e = checkEmail(addr);
        if (!e.ok) return { ok: false, code: e.reason };
        const p = checkPassword(password, { email: addr, policyMin });
        if (!p.ok) return { ok: false, code: p.reason, ...(p.min ? { min: p.min } : {}) };
        const r = await ask(api.signUp({ email: addr, password }));
        if (!latch.held()) return { ok: false, code: 'latch' }; // AC7: a result is accepted only while the screen is open
        if (!r.ok) {
          const m = mapFailure(r, { password: true });
          if (m.code === 'weak') limiter.recordPasswordFailure();
          return m;
        }
        limiter.recordPasswordSuccess();
        if (rt && !(await replaceSession())) return gone(); // a new account replaces the old session; the screens only offer sign-up when signed out
        const got = adopt({ localId: r.data.localId, idTokenValue: r.data.idToken, refreshToken: r.data.refreshToken });
        if (!got.ok) { dropMemory(); return { ok: false, code: 'generic' }; }
        email = typeof email === 'string' && email ? email : addr;
        emailVerified = false;
        providers = ['password'];
        createdAt = now();
        status = 'Pending';
        recentAuth = { at: now(), uid };
        const mine = epoch;
        try { await persist(); } catch { await localSignOut(); return { ok: false, code: 'generic' }; }
        await rememberSeen(r.data.localId);
        if (epoch !== mine) return gone();
        event('account.signin');
        emit();
        const mail = await sendVerificationInner();
        if (epoch !== mine) return gone();
        return { ok: true, mailSent: mail.ok };
      });
    },

    /** 3.2: sign in. Every credential failure is one code (AC10). */
    signIn(rawEmail, password) {
      return exclusive(async () => {
        const blocked = needLatch() || waitPassword();
        if (blocked) return blocked;
        const addr = String(rawEmail ?? '').trim();
        const e = checkEmail(addr);
        if (!e.ok || typeof password !== 'string' || password === '') return { ok: false, code: e.ok ? 'credentials' : e.reason };
        const r = await ask(api.signInWithPassword({ email: addr, password }));
        if (!latch.held()) return { ok: false, code: 'latch' };
        if (!r.ok) {
          const m = mapFailure(r, { password: true });
          if (m.code === 'credentials') limiter.recordPasswordFailure();
          return m;
        }
        if (typeof r.data.mfaPendingCredential === 'string') return { ok: false, code: 'mfa' }; // 3.8: refused politely, nothing kept
        limiter.recordPasswordSuccess();
        if (rt && r.data.localId !== uid && !(await replaceSession())) return gone(); // another account on top of this one: the old session ends first
        uid = null;
        const got = adopt({ localId: r.data.localId, idTokenValue: r.data.idToken, refreshToken: r.data.refreshToken });
        if (!got.ok) { dropMemory(); return { ok: false, code: 'generic' }; }
        providers = ['password'];
        setStatusFromFacts();
        recentAuth = { at: now(), uid };
        const mine = epoch;
        try { await persist(); } catch { await localSignOut(); return { ok: false, code: 'generic' }; }
        await rememberSeen(r.data.localId);
        if (epoch !== mine) return gone();
        event('account.signin');
        emit();
        await lookup(); // best effort: providers, creation date, a verified flag newer than the token's
        if (epoch !== mine) return gone();
        return { ok: true, verified: emailVerified };
      });
    },

    /** 3.7: this device only. Offline-safe, no latch needed (AC3). */
    async signOut() { await localSignOut('account.signout'); return { ok: true }; },

    /** "I have verified" (3.1 step 5): refresh, then lookup. */
    checkVerified() {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        const ref = await refreshNow();
        if (!ref.ok) return ref;
        const l = await lookup();
        if (!l.ok) return l;
        return { ok: true, verified: emailVerified };
      });
    },

    /** "Send again": one per 60 s, five per day (3.12). */
    resendVerification() {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        const m = await sendVerificationInner();
        return m;
      });
    },

    /** 3.3: whatever the service answers, the person sees one sentence. Only a network failure or a rate limit is different. */
    sendReset(rawEmail) {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        const addr = String(rawEmail ?? '').trim();
        const e = checkEmail(addr);
        if (!e.ok) return { ok: false, code: e.reason };
        const w = limiter.emailWait('reset');
        if (w.dayLimit) return { ok: false, code: 'dayLimit', waitMs: w.waitMs };
        if (w.waitMs > 0) return { ok: false, code: 'wait', waitMs: w.waitMs };
        const r = await api.sendPasswordReset(addr);
        if (!r.ok && (r.kind === 'network' || r.kind === 'server')) return { ok: false, code: 'network' };
        limiter.recordEmail('reset');
        if (!r.ok && r.code === 'TOO_MANY_ATTEMPTS_TRY_LATER') return { ok: false, code: r.quota ? 'quota' : 'tooMany' };
        return { ok: true };
      });
    },

    /** Re-authentication with the password (AC9). The new response must be the same account (localId equal). */
    reauthenticate(password) {
      return exclusive(async () => {
        const blocked = needLatch() || waitPassword();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        if (!providers.includes('password')) return { ok: false, code: 'noPassword' };
        if (typeof password !== 'string' || password === '') return { ok: false, code: 'credentials' };
        const r = await ask(api.signInWithPassword({ email, password }));
        if (!latch.held()) return { ok: false, code: 'latch' };
        if (!r.ok) {
          const m = mapFailure(r, { password: true });
          if (m.code === 'credentials') limiter.recordPasswordFailure();
          return m;
        }
        if (typeof r.data.mfaPendingCredential === 'string') return { ok: false, code: 'mfa' };
        if (r.data.localId !== uid) return { ok: false, code: 'mismatch' }; // another account: nothing is taken from it
        limiter.recordPasswordSuccess();
        const got = adopt({ localId: r.data.localId, idTokenValue: r.data.idToken, refreshToken: r.data.refreshToken });
        if (!got.ok) return { ok: false, code: 'generic' };
        recentAuth = { at: now(), uid };
        await persist().catch(() => {}); // storage trouble must not break a flow that already worked
        emit();
        return { ok: true };
      });
    },

    /** True while a re-authentication made in this foreground session, at most 5 minutes ago, by this account, still counts. */
    hasRecentAuth() { return !!recentAuth && recentAuth.uid === uid && uid !== null && now() - recentAuth.at <= REAUTH_WINDOW_MS && now() >= recentAuth.at; },
    /** The screen closed or the page went to the background: the next sensitive step asks again. */
    forgetRecentAuth() { recentAuth = null; },

    /** 3.7: change password and sign other devices out. Needs a recent re-authentication (AC9). */
    changePassword(newPassword) {
      return exclusive(async () => {
        const blocked = needLatch() || waitPassword();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        if (!providers.includes('password')) return { ok: false, code: 'noPassword' };
        if (!store.hasRecentAuth()) return { ok: false, code: 'reauth' };
        const p = checkPassword(newPassword, { email, policyMin });
        if (!p.ok) return { ok: false, code: p.reason, ...(p.min ? { min: p.min } : {}) };
        const tok = await freshIdToken();
        if (!tok) return { ok: false, code: rt ? 'network' : 'signedOut' };
        const r = await ask(api.changePassword({ idToken: tok, password: newPassword }));
        if (!r.ok) return mapFailure(r, { password: true });
        const got = adopt({ localId: r.data.localId, idTokenValue: r.data.idToken, refreshToken: r.data.refreshToken }); // the old pair is dead (R15)
        if (!got.ok) { await localSignOut(); return { ok: false, code: 'generic' }; }
        limiter.recordPasswordSuccess();
        recentAuth = { at: now(), uid };
        await persist().catch(() => {}); // storage trouble must not break a flow that already worked
        emit();
        return { ok: true };
      });
    },

    /** 3.7: delete the account record, then sign out locally. Needs a recent re-authentication (AC9). */
    deleteAccount() {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        if (!store.hasRecentAuth()) return { ok: false, code: 'reauth' };
        const tok = await freshIdToken();
        if (!tok) return { ok: false, code: rt ? 'offline' : 'signedOut' };
        const r = await api.deleteAccount(tok);
        if (!r.ok) {
          if (r.kind === 'network' || r.kind === 'server') return { ok: false, code: 'offline' };
          if (r.code === 'CREDENTIAL_TOO_OLD_LOGIN_AGAIN') { recentAuth = null; return { ok: false, code: 'reauth' }; }
          if (r.code !== 'USER_NOT_FOUND') return mapFailure(r);
        }
        await localSignOut('account.deleted');
        return { ok: true };
      });
    },

    // ---------- Google on the web (9.3, K6), linking (3.5) and the existing-account notice (3.4, 3.6) ----------

    /**
     * Steps 2 and 3 of 9.3: a one-time record, createAuthUri, and every check of its answer. Resolves { ok: true, authUri }; the
     * screen then does location.assign(authUri) from a real click. Nothing is kept when any check fails.
     * intent: 'signin' | 'link' | 'reauth'. next: where the screen resumes after a re-authentication (a short fixed name).
     */
    beginGoogle({ intent = 'signin', next = null } = {}) {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        if (!redirectUri || !pending || !INTENTS.has(intent)) return { ok: false, code: 'google' };
        if (next !== null && !NEXT_ALLOWED.has(next)) return { ok: false, code: 'generic' };
        let record;
        try {
          if (intent === 'signin') {
            if (rt) return { ok: false, code: 'generic' }; // the screens only offer it signed out
            record = { v: 1, intent, startedAt: now() };
          } else {
            if (!rt || !uid) return { ok: false, code: 'signedOut' };
            if (intent === 'link' && !store.hasRecentAuth()) return { ok: false, code: 'reauth' }; // AC9
            const seen = await loadSeen();
            record = { v: 1, intent, startedAt: now(), salt: seen.salt, uid: await hashId(seen.salt, uid), ...(intent === 'link' ? { authAt: recentAuth.at } : {}) };
          }
          if (next) record.next = next;
          record.sessionId = b64u(randomBytes(32));
        } catch { return { ok: false, code: 'google' }; }
        const r = await ask(api.createAuthUri({ continueUri: redirectUri, sessionId: record.sessionId }));
        if (!r.ok) return mapFailure(r);
        const checked = checkAuthUri(r.data, { sessionId: record.sessionId, redirectUri });
        if (!checked.ok) { pending.remove(); return { ok: false, code: 'google' }; }
        record.state = checked.state; // always present: checkAuthUri refuses an authUri without one
        try { pending.set(JSON.stringify(record)); } catch { return { ok: false, code: 'google' }; } // no sessionStorage: no Google flow
        return { ok: true, authUri: r.data.authUri };
      });
    },

    /**
     * Step 5 of 9.3. `url` is the copy js/account-boot.js took of the address bar, `record` the text of the pending record it
     * removed from sessionStorage first (single use). Everything is checked before anything is sent; a callback that does not
     * pass is dropped with { ok: false, code: 'dropped' } and nothing leaves the device (AC7, T-STATE).
     */
    completeGoogle({ url, record }) {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        const drop = { ok: false, code: 'dropped' };
        let rec;
        try { rec = JSON.parse(String(record)); } catch { return drop; }
        const t = now();
        if (!isObj(rec) || rec.v !== 1 || !INTENTS.has(rec.intent) || typeof rec.sessionId !== 'string' || rec.sessionId.length < 32 || rec.sessionId.length > 128) return drop;
        if (!Number.isFinite(rec.startedAt) || t - rec.startedAt > FLOW_MAX_AGE_MS || t < rec.startedAt - 60000) return drop;
        if (rec.next !== undefined && !NEXT_ALLOWED.has(rec.next)) return drop;
        if (typeof rec.state !== 'string' || !rec.state) return drop; // a record without our state cannot bind a callback to this request (AC7)
        let cb;
        try { cb = new URL(String(url)); } catch { return drop; }
        if (!redirectUri || `${cb.origin}${cb.pathname}` !== redirectUri || cb.hash !== '' || cb.username || cb.password) return drop;
        for (const k of CALLBACK_FORBIDDEN) if (cb.searchParams.has(k)) return drop; // the implicit flow is never accepted (Appendix A is not this spec)
        const state = cb.searchParams.get('state');
        if (state !== rec.state) return drop;
        const linkish = rec.intent !== 'signin';
        if (linkish) {
          if (!rt || !uid || typeof rec.uid !== 'string' || typeof rec.salt !== 'string') return drop;
          if ((await hashId(rec.salt, uid)) !== rec.uid) return drop; // another account is signed in now
          if (rec.intent === 'link' && !(Number.isFinite(rec.authAt) && t - rec.authAt <= REAUTH_WINDOW_MS && t >= rec.authAt)) return { ok: false, code: 'reauth' };
        } else if (rt) return drop;
        const next = rec.next ?? null;
        if (cb.searchParams.has('error')) return { ok: false, code: cb.searchParams.get('error') === 'access_denied' ? 'cancelled' : 'google', next }; // 9.3 step 6: nothing sent
        if (!cb.searchParams.get('code') || !state) return drop;
        const tok = rec.intent === 'link' ? await freshIdToken() : null;
        if (rec.intent === 'link' && !tok) return { ok: false, code: rt ? 'network' : 'signedOut', next };
        const r = await ask(api.signInWithIdp({ requestUri: cb.href, sessionId: rec.sessionId, ...(tok ? { idToken: tok } : {}) }));
        if (!latch.held()) return { ok: false, code: 'latch' }; // AC7: accepted only while a screen holds the latch
        if (!r.ok) {
          const m = mapFailure(r);
          if (r.code === 'EMAIL_EXISTS') return { ok: false, code: rec.intent === 'link' ? 'linkedElsewhere' : 'needConfirmation', next };
          return { ...m, next };
        }
        const d = r.data;
        if (d.needConfirmation === true) return { ok: false, code: 'needConfirmation', next }; // 3.4 step 1: never link automatically; the response is discarded
        if (typeof d.mfaPendingCredential === 'string') return { ok: false, code: 'mfa', next }; // 3.8
        if (rec.intent === 'signin' && rt && d.localId !== uid && !(await replaceSession())) return gone();
        if (rec.intent === 'signin') uid = null;
        const got = adopt({ localId: d.localId, idTokenValue: d.idToken, refreshToken: d.refreshToken });
        if (!got.ok) { if (rec.intent === 'signin') dropMemory(); return { ok: false, code: got.code === 'mismatch' ? 'mismatch' : 'generic', next }; }
        // oauthAccessToken, oauthIdToken, rawUserInfo, names and photo are never read; the profile fields are removed at the service (12.9)
        const mine = epoch;
        const seenBefore = await hasSeen(uid);
        if (epoch !== mine) return gone();
        const isNew = d.isNewUser === true; // absent counts as an existing account
        if (!providers.some((p) => p == 'google.com')) providers = [...providers, 'google.com'];
        setStatusFromFacts();
        recentAuth = { at: now(), uid };
        // 3.4 step 4: stored before the calls below, so a page that goes away cannot lose it (the id counts as seen from here on)
        const notice = rec.intent === 'signin' && !isNew && !seenBefore;
        if (rec.intent === 'signin') existing = notice ? { createdAt: null, used: ['google.com'] } : null;
        try { await persist(); } catch { await localSignOut(); return { ok: false, code: 'generic', next }; }
        if (epoch !== mine) return gone();
        await rememberSeen(uid);
        if (epoch !== mine) return gone();
        if (rec.intent === 'signin') event('account.signin');
        emit();
        await api.dropProfile(idToken); // best effort: the result is not needed
        const l = await lookup(); // providers, creation date, a verified flag newer than the token's
        if (epoch !== mine) return gone();
        if (notice && existing && l.ok) { // null when already answered
          existing = { createdAt, used: ['google.com'] };
          await persist().catch(() => {});
          emit();
        }
        return { ok: true, intent: rec.intent, next, isNew, existing: !!existing };
      });
    },

    /** 7: the onboarding choice is remembered ('skip'); nothing nags afterwards. */
    async choice() { try { return (await kv.get(CHOICE_KEY)) === 'skip' ? 'skip' : null; } catch { return null; } },
    async setChoice(v) { try { if (v === 'skip') await kv.put(CHOICE_KEY, 'skip'); else await kv.delete(CHOICE_KEY); } catch { /* the choice is a courtesy */ } return { ok: true }; },

    /** "It is mine" (3.4 step 4): the banner goes away. */
    async acknowledgeExisting() {
      if (!existing) return { ok: true };
      existing = null;
      await persist().catch(() => {});
      emit();
      return { ok: true };
    },

    /** 3.5 "Remove a method": refused when it is the last one; needs a recent re-authentication (AC9). */
    unlinkProvider(providerId) {
      return exclusive(async () => {
        const blocked = needLatch();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        if (!['password', 'google.com'].includes(providerId) || !providers.includes(providerId)) return { ok: false, code: 'generic' };
        if (providers.length <= 1) return { ok: false, code: 'lastMethod' };
        if (!store.hasRecentAuth()) return { ok: false, code: 'reauth' };
        const tok = await freshIdToken();
        if (!tok) return { ok: false, code: rt ? 'network' : 'signedOut' };
        const r = await ask(api.unlink({ idToken: tok, providerIds: [providerId] }));
        if (!r.ok) return mapFailure(r);
        const l = await lookup();
        return l.ok ? { ok: true } : l;
      });
    },

    /** 3.5 "Add a password": only for a verified address, with a recent re-authentication (AC9). */
    addPassword(password) {
      return exclusive(async () => {
        const blocked = needLatch() || waitPassword();
        if (blocked) return blocked;
        if (!rt) return { ok: false, code: 'signedOut' };
        if (providers.includes('password')) return { ok: false, code: 'generic' };
        if (!emailVerified) return { ok: false, code: 'unverified' };
        if (!store.hasRecentAuth()) return { ok: false, code: 'reauth' };
        const p = checkPassword(password, { email, policyMin });
        if (!p.ok) return { ok: false, code: p.reason, ...(p.min ? { min: p.min } : {}) };
        const tok = await freshIdToken();
        if (!tok) return { ok: false, code: rt ? 'network' : 'signedOut' };
        const r = await ask(api.addPassword({ idToken: tok, email, password }));
        if (!r.ok) return mapFailure(r, { password: true });
        const got = adopt({ localId: r.data.localId, idTokenValue: r.data.idToken, refreshToken: r.data.refreshToken });
        if (!got.ok) { await localSignOut(); return { ok: false, code: 'generic' }; }
        limiter.recordPasswordSuccess();
        recentAuth = { at: now(), uid };
        await lookup(); // best effort: the provider list
        emit();
        return { ok: true };
      });
    },

    /** 3.7: at most once per 24 h on app start or foreground, never while a run is active, never in the way of the UI. */
    async dailyCheck({ force = false } = {}) {
      if (!rt) return { ok: true, skipped: true };
      if (isRunActive()) return { ok: true, skipped: true };
      if (!force && now() - lastCheck < DAILY_CHECK_MS && now() >= lastCheck) return { ok: true, skipped: true };
      const ref = await refreshNow();
      if (!ref.ok) return ref;
      const l = await lookup();
      if (!l.ok) return l;
      lastCheck = now();
      await persist().catch(() => {}); // storage trouble must not break a flow that already worked
      return { ok: true };
    },

    /** The ID token for a future feature that talks to a service of its own. Today nothing calls it (K2). */
    idToken: freshIdToken,
  };

  async function sendVerificationInner() {
    const w = limiter.emailWait('verify');
    if (w.dayLimit) return { ok: false, code: 'dayLimit', waitMs: w.waitMs };
    if (w.waitMs > 0) return { ok: false, code: 'wait', waitMs: w.waitMs };
    const tok = await freshIdToken();
    if (!tok) return { ok: false, code: rt ? 'network' : 'signedOut' };
    const r = await api.sendVerifyEmail(tok);
    if (!r.ok) {
      if (r.kind === 'network' || r.kind === 'server') return { ok: false, code: 'network' };
      limiter.recordEmail('verify');
      if (r.code === 'TOO_MANY_ATTEMPTS_TRY_LATER') return { ok: false, code: r.quota ? 'quota' : 'tooMany' };
      return { ok: false, code: 'generic' };
    }
    limiter.recordEmail('verify');
    return { ok: true };
  }

  return store;
}
