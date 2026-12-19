// Translations (P2-1, I15). English is compiled in and needs no fetch. Other catalogs are
// untrusted data: fetched from this origin, validated key by key, merged over English, and only
// ever rendered with textContent. A catalog can change words and nothing else.

import en from './locale-en.js';
import { showBidi } from './textnorm.js';

export const SUPPORTED = ['en', 'es', 'hi', 'pt-BR', 'id', 'ar', 'fr', 'bn', 'ru', 'ja', 'zh-Hans', 'de', 'tr', 'ur'];
export const RTL = new Set(['ar', 'he', 'fa', 'ur']);
export const EN = en;
// Catalogs a native speaker has reviewed. Empty until the owner does the review; the Settings list marks the others (beta).
export const REVIEWED = new Set();

const PLURAL_FORMS = new Set(['zero', 'one', 'two', 'few', 'many', 'other']);
const MAX_LEN = 600;
// eslint-disable-next-line no-control-regex
const BAD_CHARS = /[\u0000-\u001f\u007f-\u009f\u202A-\u202E\u2066-\u2069]/u;
const PARAM_RX = /\{(\w+)\}/g;
// Direction marks are ordinary in right-to-left text; every other character that cannot be seen (zero-width and tag
// characters, line separators, private use, blank look-alikes: the set showBidi() marks) has no place in a
// translation and could carry text nobody reviews into a task or a label. A joiner inside a word is spelling.
const MARKS = /[\u200E\u200F\u061C]/g;
const hasHidden = (v) => { const x = v.replace(MARKS, ''); return showBidi(x) !== x; };

const params = (s) => [...String(s).matchAll(PARAM_RX)].map((m) => m[1]).sort().join(',');
const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

/** The setting if supported; else navigator.languages by exact tag, then by language subtag; else en. */
export function pickLocale(setting, navLanguages = []) {
  if (typeof setting === 'string' && SUPPORTED.includes(setting)) return setting;
  const langs = Array.isArray(navLanguages) ? navLanguages.filter((l) => typeof l === 'string') : [];
  for (const l of langs) {
    const hit = SUPPORTED.find((s) => s.toLowerCase() === l.toLowerCase());
    if (hit) return hit;
    const base = l.split('-')[0].toLowerCase();
    const sub = SUPPORTED.find((s) => s.toLowerCase() === base) || SUPPORTED.find((s) => s.split('-')[0].toLowerCase() === base);
    if (sub) return sub;
  }
  return 'en';
}

function okString(v, expectParams) {
  return typeof v === 'string' && v.length > 0 && v.length <= MAX_LEN && !BAD_CHARS.test(v) && !hasHidden(v) && params(v) === expectParams;
}

/** { catalog, dropped }: only keys that exist in English, with the same shape and placeholders. */
export function validateCatalog(obj, enCat = en) {
  const catalog = Object.create(null);
  const dropped = [];
  if (!isObj(obj)) return { catalog, dropped: ['(not an object)'] };
  for (const key of Object.keys(obj)) {
    if (key === '_meta') continue;
    if (!Object.hasOwn(enCat, key)) { dropped.push(key); continue; }
    const v = obj[key];
    const ref = enCat[key];
    if (typeof ref === 'string') {
      if (okString(v, params(ref))) catalog[key] = v; else dropped.push(key);
    } else {
      const want = params(ref.other);
      const forms = isObj(v) ? Object.keys(v) : [];
      if (isObj(v) && forms.includes('other') && forms.every((f) => PLURAL_FORMS.has(f) && okString(v[f], want))) {
        catalog[key] = Object.fromEntries(forms.map((f) => [f, v[f]]));
      } else dropped.push(key);
    }
  }
  return { catalog, dropped };
}

const state = { tag: 'en', cat: Object.create(null), meta: {}, listeners: new Set(), rules: null };

/** Fetches and validates locales/<tag>.json. Never throws: any failure leaves English. */
export async function loadLocale(tag, fetchImpl = globalThis.fetch) {
  if (tag === 'en' || !SUPPORTED.includes(tag)) return { tag: 'en', catalog: Object.create(null), meta: {}, dropped: [] };
  try {
    const res = await fetchImpl(new URL(`locales/${tag}.json`, globalThis.document?.baseURI || 'http://localhost/').href, { cache: 'no-cache', credentials: 'same-origin' });
    if (!res.ok) throw new Error('catalog');
    const raw = JSON.parse(await res.text());
    const { catalog, dropped } = validateCatalog(raw, en);
    return { tag, catalog, meta: isObj(raw) && isObj(raw._meta) ? { reviewed: raw._meta.reviewed === true } : { reviewed: false }, dropped };
  } catch {
    return { tag: 'en', catalog: Object.create(null), meta: {}, dropped: [] };
  }
}

function forms(tag) {
  try { return new Intl.PluralRules(tag); } catch { return new Intl.PluralRules('en'); }
}

/** Marks a value as text from the screen or the model: tParts() hands it back to the page for <bdi>. */
export class Iso {
  constructor(v) { this.v = String(v ?? ''); }
  toString() { return this.v; }
}
export const iso = (v) => new Iso(v);

function entry(key) {
  if (Object.hasOwn(state.cat, key)) return state.cat[key];
  return Object.hasOwn(en, key) ? en[key] : undefined;
}

function template(key, p) {
  let v = entry(key);
  if (v === undefined) return null;
  if (typeof v === 'object') {
    const n = p && p.count !== undefined ? Number(p.count) : 0;
    const rules = (state.rules ||= forms(state.tag));
    const cat = rules.select(Number.isFinite(n) ? n : 0);
    v = v[cat] ?? v.other;
  }
  return v;
}

/** The text for a key. Unknown key: the key itself (a test forbids that in shipped code). */
export function t(key, p = {}) {
  const v = template(key, p);
  if (v === null) return key;
  return v.replace(PARAM_RX, (m, name) => (p && Object.hasOwn(p, name) ? String(p[name]) : m));
}

/** Like t(), as pieces: strings, and { name } for Iso values, so the page can wrap them in <bdi>. */
export function tParts(key, p = {}) {
  const v = template(key, p);
  if (v === null) return [key];
  const out = [];
  let last = 0;
  for (const m of v.matchAll(PARAM_RX)) {
    if (m.index > last) out.push(v.slice(last, m.index));
    const val = p && Object.hasOwn(p, m[1]) ? p[m[1]] : m[0];
    out.push(val instanceof Iso ? { name: val.v } : (globalThis.Node && val instanceof globalThis.Node ? val : String(val)));
    last = m.index + m[0].length;
  }
  if (last < v.length) out.push(v.slice(last));
  return out;
}

export const has = (key) => Object.hasOwn(en, key);
export const locale = () => state.tag;
export const isRtl = (tag = state.tag) => RTL.has(String(tag).split('-')[0]);
export const meta = () => state.meta;

const ATTRS = new Set(['aria-label', 'placeholder', 'title', 'alt']);

/** [data-i18n] -> textContent; data-i18n-attr="aria-label:key;title:key" -> allow-listed attributes. */
export function applyI18n(root = globalThis.document) {
  if (!root) return;
  for (const el of root.querySelectorAll('[data-i18n]')) el.textContent = t(el.dataset.i18n);
  for (const el of root.querySelectorAll('[data-i18n-attr]')) {
    for (const pair of el.dataset.i18nAttr.split(';')) {
      const [attr, key] = pair.split(':').map((x) => x.trim());
      if (attr && key && ATTRS.has(attr)) el.setAttribute(attr, t(key));
    }
  }
}

export function onLocale(fn) {
  state.listeners.add(fn);
  return () => state.listeners.delete(fn);
}

/** Loads a locale, makes it current, sets <html lang dir>, applies the static strings and tells the panels. */
export async function setLocale(tag, { fetchImpl, doc = globalThis.document } = {}) {
  const want = SUPPORTED.includes(tag) ? tag : 'en';
  const got = await loadLocale(want, fetchImpl);
  state.tag = got.tag;
  state.cat = got.catalog;
  state.meta = got.meta;
  state.rules = null;
  if (doc?.documentElement) {
    doc.documentElement.lang = state.tag;
    doc.documentElement.dir = isRtl(state.tag) ? 'rtl' : 'ltr';
    applyI18n(doc);
  }
  for (const fn of [...state.listeners]) { try { fn(state.tag); } catch { /* a panel failing must not stop the others */ } }
  return state.tag;
}

/** For unit tests: use a catalog directly. */
export function _useCatalog(tag, catalog = Object.create(null)) {
  state.tag = tag;
  state.cat = catalog;
  state.rules = null;
}

export function fmtNumber(n, opts) {
  try { return new Intl.NumberFormat(state.tag, opts).format(n); } catch { return String(n); }
}

export function fmtList(items, type = 'conjunction', width = 'long') {
  try { return new Intl.ListFormat(state.tag, { style: width, type }).format(items); } catch { return items.join(', '); }
}

/** The name of a language in that language ("português (Brasil)"). */
export function langName(tag, inTag = tag) {
  try {
    const n = new Intl.DisplayNames([inTag], { type: 'language' }).of(tag);
    return n ? n.charAt(0).toLocaleUpperCase(inTag) + n.slice(1) : tag;
  } catch { return tag; }
}
