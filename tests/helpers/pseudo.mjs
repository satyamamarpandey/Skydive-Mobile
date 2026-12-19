// Pseudo-locales for tests only (P2-8). Generated from English at test time and served in place of a real catalog:
//   expanded  every string wrapped [!! … !!], vowels accented, about 40% longer (words that can wrap)
//   fakeRtl   every string wrapped in U+200F marks with Hebrew padding (a right-to-left stress test)
// Placeholders such as {name} are kept exactly, so validateCatalog accepts the result.
import en from '../../js/locale-en.js';

const ACCENT = { a: 'á', e: 'é', i: 'í', o: 'ó', u: 'ú', A: 'Á', E: 'É', I: 'Í', O: 'Ó', U: 'Ú' };
const FILL_LATIN = ['lorem', 'ipsum', 'dolor', 'sit', 'amet'];
const FILL_HEBREW = ['אבגד', 'הוזח', 'טיכל', 'מנסע'];
const MAX = 590;

const mapOutsideBraces = (s, fn) => s.split(/(\{\w+\})/).map((part) => (/^\{\w+\}$/.test(part) ? part : fn(part))).join('');

function pad(len, words) {
  let out = '';
  for (let i = 0; out.length < len; i++) out += ` ${words[i % words.length]}`;
  return out;
}

function mapValue(v, fn) {
  if (typeof v === 'string') return fn(v);
  return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, fn(x)]));
}

export function expanded() {
  const fn = (s) => {
    const core = mapOutsideBraces(s, (p) => p.replace(/[aeiouAEIOU]/g, (c) => ACCENT[c]));
    const room = Math.max(0, MAX - (core.length + 8));
    const extra = pad(Math.min(Math.ceil(s.length * 0.4), room), FILL_LATIN);
    return `[!! ${core}${extra} !!]`;
  };
  const out = { _meta: { reviewed: false, source: 'pseudo-expanded' } };
  for (const [k, v] of Object.entries(en)) out[k] = mapValue(v, fn);
  return out;
}

export function fakeRtl() {
  const fn = (s) => {
    const room = Math.max(0, MAX - (s.length + 2));
    return `\u200F${s}${pad(Math.min(Math.ceil(s.length * 0.4), room), FILL_HEBREW)}\u200F`;
  };
  const out = { _meta: { reviewed: false, source: 'pseudo-rtl' } };
  for (const [k, v] of Object.entries(en)) out[k] = mapValue(v, fn);
  return out;
}

/** Serves the pseudo catalogs in place of locales/es.json (expanded) and locales/ar.json (fake RTL) for a Playwright context. */
export async function routePseudo(context, { es = true, ar = true } = {}) {
  const json = (body) => ({ status: 200, headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  if (es) await context.route('**/locales/es.json', (r) => r.fulfill(json(expanded())));
  if (ar) await context.route('**/locales/ar.json', (r) => r.fulfill(json(fakeRtl())));
}
