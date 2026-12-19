// Settings, kept in this browser's localStorage only. Keys never leave the
// device except in requests to the provider they belong to.

const KEY = 'updraft.settings.v1';

export const DEFAULTS = {
  provider: 'demo',
  models: {},
  keys: {},
  baseUrls: {},
  mode: 'drive',
  speakReplies: false,
  language: '',
  consented: {},
  onboarded: false,
  pace: 'normal',
};

export function load(storage = globalThis.localStorage) {
  try {
    const raw = storage?.getItem(KEY);
    if (!raw) return structuredClone(DEFAULTS);
    const v = JSON.parse(raw);
    return { ...structuredClone(DEFAULTS), ...v };
  } catch {
    return structuredClone(DEFAULTS);
  }
}

export function save(settings, storage = globalThis.localStorage) {
  try {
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
