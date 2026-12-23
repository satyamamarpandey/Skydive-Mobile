// Local rules of the optional account feature (docs/ACCOUNTS-SPEC.md 3.1, 3.10, 3.12): email shape, password rules, and the
// courtesy rate limiter. Pure except for the limiter's small store. None of this is a security boundary (anyone can call the
// REST API directly): it keeps honest mistakes and runaway scripts from hitting the service and says plainly what is wrong.

import { COMMON_PASSWORDS } from './account-common.js';

export const MIN_PASSWORD = 12;
export const MAX_PASSWORD = 128;
const COMMON = new Set(COMMON_PASSWORDS);

const CONTROL = /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/;
const SPACE = /\s/;

/** Email shape (3.1): one @, at most 254 bytes, no control characters, no spaces, a dotted domain. Never says the address exists. */
export function checkEmail(email) {
  if (typeof email !== 'string' || email === '') return { ok: false, reason: 'emailShape' };
  if (new TextEncoder().encode(email).byteLength > 254) return { ok: false, reason: 'emailShape' };
  if (CONTROL.test(email) || SPACE.test(email)) return { ok: false, reason: 'emailShape' };
  const at = email.indexOf('@');
  if (at < 1 || at !== email.lastIndexOf('@') || at === email.length - 1) return { ok: false, reason: 'emailShape' };
  const domain = email.slice(at + 1);
  if (!domain.includes('.') || domain.startsWith('.') || domain.endsWith('.') || domain.includes('..')) return { ok: false, reason: 'emailShape' };
  return { ok: true };
}

/** The floor a client enforces: 12, raised (never lowered) by the service's policy, capped at 128 so it can be met. */
export function effectiveMinLength(policyMin) {
  const p = Number.isInteger(policyMin) && policyMin > 0 ? policyMin : 0;
  return Math.min(MAX_PASSWORD, Math.max(MIN_PASSWORD, p));
}

/**
 * Password rules (3.10). The bytes typed are the bytes sent: no normalisation, no trimming.
 * Returns { ok: true } or { ok: false, reason, min? } with reason one of
 * 'short' (min says how long), 'long', 'derived' (the address, its local part or "updraft", case-folded), 'common' (bundled list).
 */
export function checkPassword(password, { email = '', policyMin = 0 } = {}) {
  if (typeof password !== 'string') return { ok: false, reason: 'short', min: effectiveMinLength(policyMin) };
  const min = effectiveMinLength(policyMin);
  const len = [...password].length;
  if (len < min) return { ok: false, reason: 'short', min };
  if (len > MAX_PASSWORD) return { ok: false, reason: 'long', max: MAX_PASSWORD };
  const folded = password.toLowerCase();
  const addr = String(email).trim().toLowerCase();
  const local = addr.split('@')[0];
  if (folded === 'updraft' || (addr && folded === addr) || (local && folded === local)) return { ok: false, reason: 'derived' };
  if (COMMON.has(folded)) return { ok: false, reason: 'common' };
  return { ok: true };
}

// ---------- the courtesy limiter (3.12) ----------

const MIN = 60 * 1000;
export const BACKOFF_CAP_MS = 60 * 1000;
export const FAILURE_FORGET_MS = 15 * MIN;
export const TOO_MANY_PAUSE_MS = 5 * MIN;
export const EMAIL_GAP_MS = 60 * 1000;
export const EMAIL_PER_DAY = 5;
const DAY = 24 * 60 * MIN;
export const LIMITER_KEY = 'updraft.account.limiter';

const memoryStorage = () => { const m = new Map(); return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => { m.set(k, String(v)); }, removeItem: (k) => { m.delete(k); } }; };
function defaultStorage() {
  try { if (globalThis.localStorage) return globalThis.localStorage; } catch { /* blocked */ }
  return memoryStorage();
}

/**
 * One limiter per install. Persisted OUTSIDE the vault and holding no account data: only counts and times, under its own
 * localStorage key (never in the settings blob, so settings export and diagnostics cannot carry it).
 *
 * Password attempts: after each failure wait 1, 2, 4 ... up to 60 s; forgotten after 15 minutes without a failure and on success.
 * TOO_MANY_ATTEMPTS_TRY_LATER: a 5 minute pause for every password request.
 * Emails (per kind: 'verify' and 'reset'): one per 60 s, five per rolling day, the first one included.
 */
export function createAttemptLimiter({ now = () => Date.now(), storage = defaultStorage() } = {}) {
  const fresh = () => ({ f: 0, last: 0, until: 0, mail: { verify: [], reset: [] } });
  const clampTime = (v, t, ahead = 0) => (typeof v === 'number' && Number.isFinite(v) && v >= 0 ? Math.min(v, t + ahead) : 0);
  function load() {
    const t = now();
    const s = fresh();
    try {
      const raw = JSON.parse(storage.getItem(LIMITER_KEY) ?? 'null');
      if (raw && typeof raw === 'object') {
        s.f = Number.isInteger(raw.f) && raw.f > 0 ? Math.min(raw.f, 64) : 0;
        s.last = clampTime(raw.last, t);
        s.until = clampTime(raw.until, t, TOO_MANY_PAUSE_MS); // a clock set back cannot stretch a pause
        for (const k of ['verify', 'reset']) {
          const list = Array.isArray(raw.mail?.[k]) ? raw.mail[k] : [];
          s.mail[k] = list.map((x) => clampTime(x, t)).filter((x) => x > 0 && t - x < DAY).slice(-EMAIL_PER_DAY);
        }
      }
    } catch { /* unreadable: start fresh */ }
    if (s.f > 0 && t - s.last >= FAILURE_FORGET_MS) s.f = 0;
    return s;
  }
  function save(s) { try { storage.setItem(LIMITER_KEY, JSON.stringify(s)); } catch { /* the limiter is a courtesy */ } }
  const delayFor = (failures) => (failures <= 0 ? 0 : Math.min(BACKOFF_CAP_MS, 1000 * 2 ** (failures - 1)));

  return {
    /** Milliseconds until the next password request may be sent (0: now). */
    passwordWaitMs() {
      const s = load();
      const t = now();
      return Math.max(0, s.until - t, s.f > 0 ? s.last + delayFor(s.f) - t : 0);
    },
    recordPasswordFailure() { const s = load(); s.f += 1; s.last = now(); save(s); },
    recordPasswordSuccess() { const s = load(); s.f = 0; s.last = 0; s.until = 0; save(s); },
    recordTooMany() { const s = load(); s.until = now() + TOO_MANY_PAUSE_MS; save(s); },
    /** { waitMs, dayLimit } for the next email of this kind. dayLimit: five already went out in the last 24 hours. */
    emailWait(kind) {
      const s = load();
      const t = now();
      const list = s.mail[kind] ?? [];
      const gap = list.length ? Math.max(0, list[list.length - 1] + EMAIL_GAP_MS - t) : 0;
      if (list.length >= EMAIL_PER_DAY) return { waitMs: Math.max(gap, list[0] + DAY - t), dayLimit: true };
      return { waitMs: gap, dayLimit: false };
    },
    recordEmail(kind) {
      const s = load();
      const list = s.mail[kind] ?? [];
      list.push(now());
      s.mail[kind] = list.slice(-EMAIL_PER_DAY);
      save(s);
    },
    clear() { try { storage.removeItem(LIMITER_KEY); } catch { /* nothing to remove */ } },
  };
}
