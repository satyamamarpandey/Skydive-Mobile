// The REST client for the optional account feature (docs/ACCOUNTS-SPEC.md 2, 6.4, 9.1). No SDK, no third-party script.
//
// Rules this file enforces (each has a test in tests/unit/account-api.test.mjs):
//  - Hosts are compile-time constants (AC5). No setting, config value or server response can change them.
//  - Credentials travel in the body; the API key is the only query parameter (`key=`), as documented (2.2, 6.4).
//  - Every request: redirect 'error', credentials 'omit', cache 'no-store', referrerPolicy 'strict-origin' (the app's own
//    policy is no-referrer; the key's HTTP-referrer restriction needs the origin, 6.4), a 15 s timeout, a 64 KiB response cap.
//  - No request is ever retried here. A request that carries a password or a one-time value is never repeated by anyone
//    without a new action by the person (3.12).
//  - Nothing is logged, and no error carries the server's message text: a failure is a short code from a fixed vocabulary
//    (AC6, T4). The caller maps codes to catalogue strings.
//
// Every method resolves to { ok: true, status, data } or { ok: false, kind, code, status? } and never rejects.
// kind: 'network' (no answer, timeout, redirect refused), 'server' (5xx), 'bad' (not JSON, too large, wrong shape),
//       'rejected' (the service answered 4xx with a code).

export const TOOLKIT_HOST = 'identitytoolkit.googleapis.com';
export const TOKEN_HOST = 'securetoken.googleapis.com';
export const GOOGLE_AUTH_HOST = 'accounts.google.com'; // the one page the browser is sent to (9.3); never requested by this file
export const MAX_RESPONSE_BYTES = 64 * 1024;
export const TIMEOUT_MS = 15000;

const CODE_RE = /^[A-Z][A-Z0-9_]{2,63}$/;
const LOCALE_RE = /^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}$/;
const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

/** "WEAK_PASSWORD : Password should be at least 6 characters" -> "WEAK_PASSWORD". Anything unexpected -> "UNKNOWN". */
export function errorCode(message) {
  if (typeof message !== 'string') return 'UNKNOWN';
  const head = message.split(/\s*:\s*/, 1)[0].trim();
  return CODE_RE.test(head) ? head : 'UNKNOWN';
}

async function readCapped(res, max) {
  const declared = Number(res.headers?.get?.('content-length'));
  if (Number.isFinite(declared) && declared > max) return null;
  if (res.body && typeof res.body.getReader === 'function') {
    const reader = res.body.getReader();
    const chunks = [];
    let total = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > max) { try { await reader.cancel(); } catch { /* already closed */ } return null; }
      chunks.push(value);
    }
    const all = new Uint8Array(total);
    let at = 0;
    for (const c of chunks) { all.set(c, at); at += c.byteLength; }
    return new TextDecoder().decode(all);
  }
  const text = await res.text();
  return new TextEncoder().encode(text).byteLength > max ? null : text;
}

/** 9.3 step 3: what createAuthUri answered must be Google's code flow, back to our own redirect URI, for our sessionId. */
export function checkAuthUri(data, { sessionId, redirectUri }) {
  if (!isObj(data) || data.sessionId !== sessionId || typeof data.authUri !== 'string' || data.authUri.length > 4096) return { ok: false };
  let u;
  try { u = new URL(data.authUri); } catch { return { ok: false }; }
  const p = u.searchParams;
  if (u.protocol !== 'https:' || u.hostname !== GOOGLE_AUTH_HOST || u.port !== '' || u.username || u.password || !u.pathname.startsWith('/o/oauth2/')) return { ok: false };
  if (p.get('redirect_uri') !== redirectUri || p.get('response_type') !== 'code') return { ok: false };
  // `state` is what ties the answer that comes back to this request on OUR side (AC7): an authUri without one would leave that to
  // the service alone, and any callback with a code would be sent on. No state, or an oversized one: not our flow.
  const state = p.get('state');
  if (typeof state !== 'string' || !state || state.length > 512) return { ok: false };
  return { ok: true, state };
}

/**
 * createAuthApi({ apiKey, fetch, timeoutMs, locale }). `fetch` is injected in tests (tests/helpers/identity-fake.mjs).
 * `locale()` gives the language for the emails Firebase sends (X-Firebase-Locale, 2.2).
 */
export function createAuthApi({ apiKey, fetch: fetchImpl = globalThis.fetch, timeoutMs = TIMEOUT_MS, locale = () => 'en' } = {}) {
  if (typeof apiKey !== 'string' || !apiKey) throw new TypeError('createAuthApi needs an API key');
  const key = encodeURIComponent(apiKey);

  async function call(host, path, { json, form, headers = {}, method = 'POST' } = {}) {
    const url = `https://${host}/${path}?key=${key}`;
    const init = { method, redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin', headers: { ...headers } };
    if (json !== undefined) { init.headers['content-type'] = 'application/json'; init.body = JSON.stringify(json); }
    if (form !== undefined) { init.headers['content-type'] = 'application/x-www-form-urlencoded'; init.body = new URLSearchParams(form).toString(); }
    const ctl = new AbortController();
    init.signal = ctl.signal;
    let timedOut = false;
    const timer = setTimeout(() => { timedOut = true; ctl.abort(); }, timeoutMs);
    try {
      let res;
      try {
        const f = fetchImpl;
        res = await f(url, init);
      } catch {
        return { ok: false, kind: 'network', code: timedOut ? 'TIMEOUT' : 'NETWORK' };
      }
      let text;
      try { text = await readCapped(res, MAX_RESPONSE_BYTES); } catch { return { ok: false, kind: 'network', code: timedOut ? 'TIMEOUT' : 'NETWORK', status: res.status }; }
      if (text === null) return { ok: false, kind: 'bad', code: 'RESPONSE_TOO_LARGE', status: res.status };
      if (res.status >= 500) return { ok: false, kind: 'server', code: 'SERVER_ERROR', status: res.status };
      let data = null;
      if (text !== '') {
        try { data = JSON.parse(text); } catch { return { ok: false, kind: 'bad', code: 'BAD_RESPONSE', status: res.status }; }
      }
      if (res.status >= 200 && res.status < 300) {
        if (!isObj(data)) return { ok: false, kind: 'bad', code: 'BAD_RESPONSE', status: res.status };
        return { ok: true, status: res.status, data };
      }
      const msg = isObj(data) && isObj(data.error) ? data.error.message : undefined;
      let code = errorCode(msg);
      if (res.status === 403 && code === 'UNKNOWN' && typeof msg === 'string' && /^Requests from /.test(msg)) code = 'KEY_RESTRICTED';
      // `quota` is a yes/no read from the message; the message itself is never kept or shown (AC6).
      return { ok: false, kind: 'rejected', code, status: res.status, quota: typeof msg === 'string' && /quota/i.test(msg) };
    } finally {
      clearTimeout(timer);
    }
  }

  const toolkit = (method, body, extra) => call(TOOLKIT_HOST, `v1/${method}`, { json: body, ...extra });
  const localeHeader = () => {
    const l = String(locale() || 'en');
    return { 'x-firebase-locale': LOCALE_RE.test(l) ? l : 'en' };
  };

  return {
    signUp: ({ email, password }) => toolkit('accounts:signUp', { email, password, returnSecureToken: true }),
    signInWithPassword: ({ email, password }) => toolkit('accounts:signInWithPassword', { email, password, returnSecureToken: true }),
    /** Gives a Google-only account a password. Only for a verified address (3.5): the caller checks. */
    addPassword: ({ idToken, email, password }) => toolkit('accounts:signUp', { idToken, email, password, returnSecureToken: true }),
    /** Web (9.3): requestUri is the callback URL, sessionId binds it to createAuthUri. postBody stays empty. */
    signInWithIdp: ({ requestUri, sessionId, idToken }) => toolkit('accounts:signInWithIdp', {
      requestUri, postBody: '', sessionId, returnSecureToken: true, returnIdpCredential: false, ...(idToken ? { idToken } : {}),
    }),
    /** Never sent with `identifier` (that is the enumeration lookup, 3.9). */
    createAuthUri: ({ continueUri, sessionId }) => toolkit('accounts:createAuthUri', {
      providerId: 'google.com', continueUri, sessionId, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' },
    }),
    lookup: (idToken) => toolkit('accounts:lookup', { idToken }),
    sendVerifyEmail: (idToken) => toolkit('accounts:sendOobCode', { requestType: 'VERIFY_EMAIL', idToken }, { headers: localeHeader() }),
    sendPasswordReset: (email) => toolkit('accounts:sendOobCode', { requestType: 'PASSWORD_RESET', email }, { headers: localeHeader() }),
    changePassword: ({ idToken, password }) => toolkit('accounts:update', { idToken, password, returnSecureToken: true }),
    unlink: ({ idToken, providerIds }) => toolkit('accounts:update', { idToken, deleteProvider: [...providerIds] }),
    /** After every federated sign-in: data minimisation (12.9). */
    dropProfile: (idToken) => toolkit('accounts:update', { idToken, deleteAttribute: ['DISPLAY_NAME', 'PHOTO_URL'] }),
    deleteAccount: (idToken) => toolkit('accounts:delete', { idToken }),
    passwordPolicy: () => call(TOOLKIT_HOST, 'v2/passwordPolicy', { method: 'GET' }),
    refresh: (refreshToken) => call(TOKEN_HOST, 'v1/token', { form: { grant_type: 'refresh_token', refresh_token: refreshToken } }),
  };
}
