// Settings, kept in this browser's localStorage only. Keys never leave the
// device except in requests to the provider they belong to.
//
// Schema 2 adds permissions (deny by default) and binds consent to a host.
// The v1 blob is migrated once and then removed, so API keys do not sit in
// two places.

import { PROVIDERS } from './providers.js';
import { defaultPermissions, normalizePermissions } from './permissions.js';

export const SCHEMA = 2;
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
  permissions: defaultPermissions(),
};

const fresh = () => ({ ...structuredClone(DEFAULTS), permissions: defaultPermissions() });
const isObj = (v) => v && typeof v === 'object' && !Array.isArray(v);

function sanitize(v) {
  const base = fresh();
  if (!isObj(v)) return base;
  const out = { ...base, ...v };
  // Only string values survive; an unknown provider falls back to the offline demo.
  for (const k of ['models', 'keys', 'baseUrls']) {
    out[k] = {};
    if (isObj(v[k])) for (const [p, x] of Object.entries(v[k])) if (typeof x === 'string' && Object.hasOwn(PROVIDERS, p)) out[k][p] = x;
  }
  if (typeof v.provider !== 'string' || !Object.hasOwn(PROVIDERS, v.provider)) out.provider = 'demo';
  // Consent is bound to a host string; anything else (the old boolean) is dropped.
  out.consented = {};
  if (isObj(v.consented)) for (const [p, h] of Object.entries(v.consented)) if (typeof h === 'string' && h) out.consented[p] = h;
  out.schema = SCHEMA;
  out.permissions = normalizePermissions(v.permissions);
  return out;
}

export function load(storage = globalThis.localStorage) {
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
      const clean = sanitize({ ...s, consented: {}, permissions: defaultPermissions(), permsOnboarded: false });
      save(clean, storage);
      storage.removeItem?.(old);
      return clean;
    }
    return fresh();
  } catch {
    return fresh();
  }
}

export function save(settings, storage = globalThis.localStorage) {
  try {
    // Never overwrite what a newer version of the app wrote.
    const existing = storage?.getItem(KEY);
    if (existing) {
      try {
        if (Number(JSON.parse(existing).schema) > SCHEMA) return;
      } catch { /* corrupt: overwrite */ }
    }
    storage?.setItem(KEY, JSON.stringify(settings));
  } catch {
    /* private mode or full storage: settings last for this visit only */
  }
}

export function forgetKeys(settings) {
  settings.keys = {};
  settings.consented = {};
  return settings;
}
