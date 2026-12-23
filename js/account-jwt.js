// Token parsing and claim checks (docs/ACCOUNTS-SPEC.md 4.3).
//
// No client verifies an RS256 signature locally, on purpose, and nothing here relies on one: Identity Toolkit verifies the
// tokens it accepts, and the Firebase ID token is only ever sent back to Google. These checks bind a response to OUR request
// (project, nonce, audience) and catch configuration mistakes. Because account state is never an input to a gate (AC1), a
// forged token that passed would change a label on a screen and nothing else.
//
// A token is split on dots (exactly three parts), decoded with a strict base64url decoder, parsed as JSON, at most 8 KiB.
// Clock skew allowance 300 s, applied to `iat` and `auth_time` only: an `exp` in the past is never forgiven.

export const MAX_JWT_BYTES = 8 * 1024;
export const SKEW_SECONDS = 300;

const B64URL = /^[A-Za-z0-9_-]*$/;
const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

/** Strict base64url (RFC 4648 section 5, no padding, no whitespace, no standard-alphabet characters). Uint8Array or null. */
export function decodeBase64Url(s) {
  if (typeof s !== 'string' || !B64URL.test(s) || s.length % 4 === 1) return null;
  const std = s.replace(/-/g, '+').replace(/_/g, '/');
  try {
    const bin = atob(std + '='.repeat((4 - (std.length % 4)) % 4));
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  } catch { return null; }
}

function jsonPart(s) {
  const bytes = decodeBase64Url(s);
  if (!bytes || bytes.length === 0) return null;
  try {
    const v = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    return isObj(v) ? v : null;
  } catch { return null; }
}

/** { header, claims } or null for anything that is not a well-formed three-part token under 8 KiB. */
export function parseJwt(token) {
  if (typeof token !== 'string' || token.length === 0 || token.length > MAX_JWT_BYTES) return null;
  if (new TextEncoder().encode(token).byteLength > MAX_JWT_BYTES) return null;
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  if (!B64URL.test(parts[2])) return null;
  const header = jsonPart(parts[0]);
  const claims = jsonPart(parts[1]);
  return header && claims ? { header, claims } : null;
}

/** Equal strings, compared without stopping at the first difference. */
export function constantTimeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const x = new TextEncoder().encode(a);
  const y = new TextEncoder().encode(b);
  let diff = x.length ^ y.length;
  const n = Math.max(x.length, y.length);
  for (let i = 0; i < n; i++) diff |= (x[i] ?? 0) ^ (y[i] ?? 0);
  return diff === 0;
}

const fail = (reason) => ({ ok: false, reason });
const num = (v) => typeof v === 'number' && Number.isFinite(v);

/**
 * The Firebase ID token the service gave us.
 * alg RS256; iss https://securetoken.google.com/<projectId>; aud <projectId>; sub non-empty, at most 128 characters and equal
 * to the response's localId; exp in the future; iat and auth_time not in the future.
 * now: milliseconds. Returns { ok: true, claims } or { ok: false, reason }.
 */
export function checkFirebaseIdToken(token, { projectId, localId, now = Date.now(), skewSeconds = SKEW_SECONDS } = {}) {
  const t = parseJwt(token);
  if (!t) return fail('malformed');
  const { header, claims: c } = t;
  if (header.alg !== 'RS256') return fail('alg');
  if (c.iss !== `https://securetoken.google.com/${projectId}`) return fail('iss');
  if (c.aud !== projectId) return fail('aud');
  if (typeof c.sub !== 'string' || c.sub === '' || c.sub.length > 128) return fail('sub');
  if (typeof localId !== 'string' || c.sub !== localId) return fail('sub');
  const nowSec = Math.floor(now / 1000);
  if (!num(c.exp) || c.exp <= nowSec) return fail('exp');
  if (!num(c.iat) || c.iat > nowSec + skewSeconds) return fail('iat');
  if (!num(c.auth_time) || c.auth_time > nowSec + skewSeconds) return fail('auth_time');
  return { ok: true, claims: c };
}

const GOOGLE_ISS = new Set(['https://accounts.google.com', 'accounts.google.com']);

/**
 * A Google ID token (Android and iOS credential steps; the web uses the broker and never sees one): iss accounts.google.com;
 * aud the configured client id; nonce equal to the one of this request (constant-time); exp in the future;
 * email_verified present; azp, when `azp` is given, equal to it. The web build carries this for the shared test list only.
 */
export function checkGoogleIdToken(token, { audience, nonce, azp, now = Date.now() } = {}) {
  const t = parseJwt(token);
  if (!t) return fail('malformed');
  const { header, claims: c } = t;
  if (header.alg !== 'RS256') return fail('alg');
  if (!GOOGLE_ISS.has(c.iss)) return fail('iss');
  if (typeof audience !== 'string' || c.aud !== audience) return fail('aud');
  if (azp !== undefined && c.azp !== undefined && c.azp !== azp) return fail('azp');
  if (typeof nonce !== 'string' || nonce === '' || !constantTimeEqual(String(c.nonce ?? ''), nonce)) return fail('nonce');
  if (!num(c.exp) || c.exp <= Math.floor(now / 1000)) return fail('exp');
  if (!Object.hasOwn(c, 'email_verified')) return fail('email_verified');
  return { ok: true, claims: c };
}
