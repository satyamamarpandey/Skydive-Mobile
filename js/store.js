// Settings, kept in this browser's localStorage only. Keys never leave the
// device except in requests to the provider they belong to.
//
// Schema 2 adds permissions (deny by default) and binds consent to a host.
// The v1 blob is migrated once and then removed, so API keys do not sit in
// two places. Schema 3 (P0) adds `rememberKeys`: API keys reach disk only while
// that switch is on and the origin is not risky (I13). Schema 4 (P1) removes remote
// custom server addresses: `baseUrls` can only hold a server on this device (I14).
// Schema 5 (P2) adds the app language, the speech language (was `language`), theme, microphone
// mode, speech rate and magnifier, and moves remembered keys into an encrypted vault: on disk
// `keys` is always {} and `keysEnc` holds the sealed blob while "remember" is on (I13).
// Schema 6 (P3) adds routines (at most 20, user-made, re-gated at every run), the lessons done, the background
// notification switch and the passkey lock (a credential id and a salt: no secret); `keysEnc.v` may be 2 (passkey).

import { PROVIDERS, isLocalUrl } from './providers.js';
import { defaultPermissions, normalizePermissions } from './permissions.js';
import { SUPPORTED } from './i18n.js';
import { validSpeechLang } from './voice.js';
import { sanitizeRoutines } from './routines.js';

export const SCHEMA = 6;
export const KNOWN_NOTICES = ['keys-remembered', 'remote-server-removed', 'vault-unavailable'];
export const THEMES = ['auto', 'dark', 'light', 'contrast'];
export const MIC_MODES = ['toggle', 'hold'];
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
  uiLocale: '', // '' = automatic
  speechLang: '',
  theme: 'auto',
  micMode: 'toggle',
  speechRate: 1,
  magnifier: false,
  keysEnc: null,
  routines: [],
  lessonsDone: [],
  notifyDone: false,
  passkey: null,
  consented: {}, // { [provider]: '<host the user agreed to>' }
  voiceNoticeSeen: false,
  stream: true, // REALTIME-VOICE-SPEC V1: act on a spoken command clause by clause on the practice phone while the person is still speaking
  earlyOpen: true, // tier B (owner decision 1): `open` of a permitted app before the final, with every condition of 5.2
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

/** Schema 4 to 5: `language` becomes `speechLang`; the new fields get their defaults. Plaintext keys stay in memory only (see unlockKeys). */
export function migrate4to5(blob) {
  if (!isObj(blob)) return blob;
  if (Number(blob.schema) >= 5) return blob;
  const { language, ...rest } = blob;
  let speechLang = '';
  if (typeof language === 'string' && language) {
    try { speechLang = new Intl.Locale(language).toString(); } catch { speechLang = ''; }
  }
  return { ...rest, schema: 5, uiLocale: '', speechLang, theme: 'auto', micMode: 'toggle', speechRate: 1, magnifier: false, keysEnc: null };
}

/** Schema 5 to 6: the new fields get their defaults (nothing is switched on). */
export function migrate5to6(blob) {
  if (!isObj(blob)) return blob;
  if (Number(blob.schema) >= 6) return blob;
  return { ...blob, schema: 6, routines: [], lessonsDone: [], notifyDone: false, passkey: null };
}

const B64 = /^[A-Za-z0-9+/]+={0,2}$/;
const B64URL = /^[A-Za-z0-9_-]{1,1024}$/;
function cleanSealed(x) {
  if (!isObj(x) || (x.v !== 1 && x.v !== 2) || typeof x.iv !== 'string' || typeof x.ct !== 'string') return null;
  if (x.iv.length > 24 || x.ct.length > 16384 || !B64.test(x.iv) || !B64.test(x.ct)) return null;
  return { v: x.v, iv: x.iv, ct: x.ct };
}

function cleanPasskey(x) {
  if (!isObj(x) || typeof x.credId !== 'string' || !B64URL.test(x.credId) || typeof x.salt !== 'string' || x.salt.length > 64 || !B64.test(x.salt)) return null;
  return { credId: x.credId, salt: x.salt };
}

const LESSON_ID = /^[a-z][a-z-]{1,30}$/;

function sanitize(input) {
  const base = fresh();
  if (!isObj(input)) return base;
  const v = migrate5to6(migrate4to5(migrate3to4(migrate2to3(input))));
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
  out.uiLocale = typeof v.uiLocale === 'string' && SUPPORTED.includes(v.uiLocale) ? v.uiLocale : '';
  out.speechLang = validSpeechLang(v.speechLang);
  out.theme = THEMES.includes(v.theme) ? v.theme : 'auto';
  out.micMode = MIC_MODES.includes(v.micMode) ? v.micMode : 'toggle';
  out.speechRate = Number.isFinite(v.speechRate) ? Math.min(2, Math.max(0.5, Math.round(v.speechRate * 10) / 10)) : 1;
  out.magnifier = v.magnifier === true;
  out.keysEnc = cleanSealed(v.keysEnc);
  out.routines = sanitizeRoutines(v.routines);
  out.lessonsDone = Array.isArray(v.lessonsDone) ? [...new Set(v.lessonsDone.filter((x) => typeof x === 'string' && LESSON_ID.test(x)))].slice(0, 10) : [];
  out.notifyDone = v.notifyDone === true;
  out.stream = v.stream !== false;
  out.earlyOpen = v.earlyOpen !== false;
  out.passkey = cleanPasskey(v.passkey);
  // No downgrade (P3-8): under a passkey lock only a passkey-sealed blob (v 2) is ever opened, and a v 2 blob whose
  // passkey record is gone can never be opened. Either mismatch means the stored blob is not ours: drop it.
  if (out.keysEnc && (out.keysEnc.v === 2) !== !!out.passkey) out.keysEnc = null;
  delete out.language;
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
    // I13: plaintext keys never reach disk. The sealed blob stays only while "remember" is on and the origin is not risky.
    const keep = settings.rememberKeys === true && !risky;
    storage?.setItem(KEY, JSON.stringify({ ...settings, keys: {}, keysEnc: keep ? settings.keysEnc || null : null }));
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
  settings.keysEnc = null;
  settings.consented = {};
  settings.rememberKeys = false;
  settings.passkey = null; // with the sealed keys gone there is nothing left to lock: a lost passkey must not lock the person out
  return settings;
}

const hasKeys = (keys) => isObj(keys) && Object.values(keys).some((x) => typeof x === 'string' && !!x);

/**
 * Writes the keys to disk, sealed (P2-12). Called after a key or the switch changes. Without the
 * switch, or on a risky origin, nothing sealed is kept. If the vault cannot be used, "remember" goes off
 * and the key lives for this visit only. Returns { ok, reason? }.
 */
export async function persistKeys(settings, vault, { storage = globalThis.localStorage, risky = false, locked = false } = {}) {
  const write = () => save(settings, storage, { risky });
  // Passkey lock not opened yet (P3-8): the sealed blob on disk is the only copy of the keys. Leave it alone.
  if (locked && settings.rememberKeys && settings.keysEnc && !risky) return { ok: true, locked: true };
  if (!settings.rememberKeys || risky || !hasKeys(settings.keys)) {
    settings.keysEnc = null;
    if (!settings.rememberKeys) await vault?.destroy?.();
    write();
    return { ok: true };
  }
  try {
    if (!vault) throw new Error('no vault');
    settings.keysEnc = await vault.seal(settings.keys);
    write();
    return { ok: true };
  } catch {
    settings.rememberKeys = false;
    settings.keysEnc = null;
    write();
    return { ok: false, reason: 'vault-unavailable' };
  }
}

/**
 * Start-up: opens the sealed keys into memory. Plaintext keys found on disk by a migration (schema 4)
 * are kept in memory and sealed now, and the plaintext is removed in the same write.
 * A missing or unreadable vault key (storage cleared) just means no remembered key: not an error.
 */
export async function unlockKeys(settings, getVault, { storage = globalThis.localStorage, risky = false } = {}) {
  if (!settings.rememberKeys || risky) return { ok: true };
  // A passkey-sealed blob (v 2) stays closed until the person unlocks it at their first run that needs a key (P3-8).
  if (settings.keysEnc && settings.keysEnc.v === 2) return { ok: true, locked: true };
  if (settings.keysEnc) {
    let keys = null;
    try { keys = await (await getVault()).open(settings.keysEnc); } catch { keys = null; }
    if (keys) {
      for (const [p, k] of Object.entries(keys)) if (Object.hasOwn(PROVIDERS, p) && typeof k === 'string' && k && !settings.keys[p]) settings.keys[p] = k;
    } else {
      settings.keysEnc = null;
      save(settings, storage, { risky });
    }
    return { ok: true };
  }
  if (hasKeys(settings.keys)) {
    let vault = null;
    try { vault = await getVault(); } catch { vault = null; }
    return persistKeys(settings, vault, { storage, risky });
  }
  return { ok: true };
}

/**
 * Opens a passkey-sealed blob (version 2) into memory with `sealer` (passkey.js createSealer). Keys already typed this
 * visit win. Returns true when the keys were opened; false leaves everything as it was.
 */
export async function openSealedKeys(settings, sealer) {
  if (!settings.keysEnc || settings.keysEnc.v !== 2) return false;
  const keys = await sealer.open(settings.keysEnc);
  if (!keys) return false;
  for (const [p, k] of Object.entries(keys)) if (Object.hasOwn(PROVIDERS, p) && typeof k === 'string' && k && !settings.keys[p]) settings.keys[p] = k;
  return true;
}
