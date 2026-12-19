// Settings, kept in this browser's localStorage only. Keys never leave the
// device except in requests to the provider they belong to.
//
// Schema 2 adds permissions (deny by default) and binds consent to a host.
// The v1 blob is migrated once and then removed, so API keys do not sit in
// two places. Schema 3 (P0) adds `rememberKeys`: API keys reach disk only while
// that switch is on and the origin is not risky (I13). Schema 4 (P1) removes remote
// custom server addresses: `baseUrls` can only hold a server on this device (I14).

import { PROVIDERS, isLocalUrl } from './providers.js';
import { defaultPermissions, normalizePermissions } from './permissions.js';

export const SCHEMA = 4;
export const KNOWN_NOTICES = ['keys-remembered', 'remote-server-removed'];
const KEY = 'updraft.settings.v2';
const OLD_KEYS = ['updraft.settings.v1'];

export const DEFAULTS = {
  schema: SCHEMA,
  provider: 'demo',
  models: {},
  keys: {},
  baseUrls: {},
  mode: 'drive',
  speakReplies: false,
  language: '',
  consented: {}, // { [provider]: '<host the user agreed to>' }
  voiceNoticeSeen: false,
  onboarded: false,
  permsOnboarded: false,
  pace: 'normal',
  rememberKeys: false,
  notices: [], // one-time messages still to show (ids from KNOWN_NOTICES)
  permissions: defaultPermissions(),
};

const fresh = () => ({ ...structuredClone(DEFAULTS), permissions: defaultPermissions() });
const isObj = (v) => v && typeof v === 'object' && !Array.isArray(v);

/** Schema 2 to 3: people who already had keys on disk keep them, and are told once. */
export function migrate2to3(blob) {
  if (!isObj(blob)) return blob;
  if (Number(blob.schema) >= 3) return blob;
  const hasKeys = !!isObj(blob.keys) && Object.values(blob.keys).some((x) => typeof x === 'string' && !!x);
  const notices = Array.isArray(blob.notices) ? [...blob.notices] : [];
  if (hasKeys && !notices.includes('keys-remembered')) notices.push('keys-remembered');
  return { ...blob, schema: 3, rememberKeys: hasKeys, notices };
}

/** Schema 3 to 4: only a local server address survives; what depended on a removed one is reset. */
export function migrate3to4(blob) {
  if (!isObj(blob)) return blob;
  if (Number(blob.schema) >= 4) return blob;
  const notices = Array.isArray(blob.notices) ? [...blob.notices] : [];
  const consented = isObj(blob.consented) ? { ...blob.consented } : {};
  const keys = isObj(blob.keys) ? { ...blob.keys } : {};
  const baseUrls = {};
  let provider = blob.provider;
  let told = false;
  if (isObj(blob.baseUrls)) {
    for (const [p, url] of Object.entries(blob.baseUrls)) {
      if (PROVIDERS[p]?.local && typeof url === 'string' && isLocalUrl(url)) { baseUrls[p] = url; continue; }
      if (typeof url === 'string' && url) told = true; // a real address was removed; junk is dropped silently
      delete consented[p];
      if (p === 'custom' || p === 'ollama') delete keys[p];
      if (provider === p) provider = 'demo';
    }
  }
  if (told && !notices.includes('remote-server-removed')) notices.push('remote-server-removed');
  return { ...blob, schema: 4, provider, baseUrls, consented, keys, notices };
}

function sanitize(input) {
  const base = fresh();
  if (!isObj(input)) return base;
  const v = migrate3to4(migrate2to3(input));
  const out = { ...base, ...v };
  out.rememberKeys = v.rememberKeys === true;
  out.notices = Array.isArray(v.notices) ? [...new Set(v.notices.filter((n) => typeof n === 'string' && KNOWN_NOTICES.includes(n)))] : [];
  // Only string values survive; an unknown provider falls back to the offline demo.
  for (const k of ['models', 'keys', 'baseUrls']) {
    out[k] = {};
    if (isObj(v[k])) for (const [p, x] of Object.entries(v[k])) if (typeof x === 'string' && Object.hasOwn(PROVIDERS, p)) out[k][p] = x;
  }
  // I14: a stored server address is only ever a server on this device, whatever wrote the blob.
  for (const p of Object.keys(out.baseUrls)) if (!PROVIDERS[p].local || !isLocalUrl(out.baseUrls[p])) delete out.baseUrls[p];
  if (typeof v.provider !== 'string' || !Object.hasOwn(PROVIDERS, v.provider)) out.provider = 'demo';
  // Consent is bound to a host string; anything else (the old boolean) is dropped.
  out.consented = {};
  if (isObj(v.consented)) for (const [p, h] of Object.entries(v.consented)) if (typeof h === 'string' && h) out.consented[p] = h;
  out.schema = SCHEMA;
  out.permissions = normalizePermissions(v.permissions);
  return out;
}

/** risky: the origin cannot be trusted with keys, so they live in memory only (I13). */
export function load(storage = globalThis.localStorage, { risky = false } = {}) {
  const s = loadRaw(storage, risky);
  if (risky) s.rememberKeys = false;
  return s;
}

function loadRaw(storage, risky) {
  try {
    const raw = storage?.getItem(KEY);
    if (raw) {
      const v = JSON.parse(raw);
      if (isObj(v) && Number(v.schema) > SCHEMA) return fresh(); // a newer version wrote this: leave it alone
      return sanitize(v);
    }
    for (const old of OLD_KEYS) {
      const rawOld = storage?.getItem(old);
      if (!rawOld) continue;
      const v = JSON.parse(rawOld);
      if (!isObj(v)) break;
      const s = fresh();
      for (const k of ['provider', 'models', 'keys', 'baseUrls', 'mode', 'speakReplies', 'language', 'onboarded', 'pace']) {
        if (k in v) s[k] = structuredClone(v[k]);
      }
      const clean = sanitize({ ...s, schema: 2, consented: {}, permissions: defaultPermissions(), permsOnboarded: false });
      save(clean, storage, { risky });
      storage.removeItem?.(old);
      return clean;
    }
    return fresh();
  } catch {
    return fresh();
  }
}

/** Keys are written only while the switch is on and the origin is not risky. */
export function save(settings, storage = globalThis.localStorage, { risky = false } = {}) {
  try {
    // Never overwrite what a newer version of the app wrote.
    const existing = storage?.getItem(KEY);
    if (existing) {
      try {
        if (Number(JSON.parse(existing).schema) > SCHEMA) return;
      } catch { /* corrupt: overwrite */ }
    }
    const keep = settings.rememberKeys === true && !risky;
    storage?.setItem(KEY, JSON.stringify(keep ? settings : { ...settings, keys: {} }));
  } catch {
    /* private mode or full storage: settings last for this visit only */
  }
}

/**
 * Another tab wrote the stored settings (raw: the new value, null when removed).
 * If "remember" is no longer on there, it goes off here too, so this tab's next
 * save cannot put keys back on disk (I13). Never turns it on, never copies keys.
 */
export function adoptRemember(settings, raw) {
  let on = false;
  try {
    const v = JSON.parse(raw);
    on = isObj(v) && v.rememberKeys === true;
  } catch { /* corrupt: off */ }
  if (!on) settings.rememberKeys = false;
  return settings;
}
export const STORAGE_KEY = KEY;

export function forgetKeys(settings) {
  settings.keys = {};
  settings.consented = {};
  settings.rememberKeys = false;
  return settings;
}
