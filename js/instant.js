// Instant commands: a small grammar matched before any model call.
// Ported from Freefall's src/freefall/instant.py (MIT). A match becomes
// ordinary command lines that go through the same safety gate and mode as
// model output. No model, network or key is needed.
//
//   scroll up|down [N|a bit|a lot]    -> scroll
//   page up|down                      -> scroll a page
//   go back | back                    -> press back
//   go home | home                    -> press home
//   open <app>                        -> open "<app>"
//   type <text>                       -> type "<text>"
//   press <key>                       -> press <key>
//   again | a little more             -> repeat the last scroll (within 15 s)
//   stop | clear                      -> clear drawings
//
// P2-6: the phrases live in per-language grammars (js/instant-grammar/*.js). The output is always the
// same English command lines. English is built in; the other grammars load on demand (setGrammars).

import { quote, normalizeKey } from './commands.js';
import { fold } from './textnorm.js';
import en from './instant-grammar/en.js';

export const REPEAT_WINDOW_MS = 15_000;
const NOTCH = 120;
const PAGE_FRACTION = 0.85;
const TRAILING = /[.!?\u0964\u06D4\u3002\u061F\uFF01\uFF1F\s]+$/u;
const TASKY_PUNCT = /[,;:!?\u060C\u061B\u3001\uFF0C\uFF1B\uFF1A]/u;
const NAME_RX = /^[\p{L}\p{M}\p{N} .'&+-]{1,40}$/u;
const GOTO_RX = /^[\p{L}\p{M}\p{N}'&+-]{1,30}$/u;

const EARLY = new Set(['scroll', 'page', 'again', 'clear']);

/** Any decimal digit to its ASCII digit (Arabic-Indic, Devanagari, fullwidth …). */
export function asciiDigits(s) {
  return String(s).replace(/\p{Nd}/gu, (c) => {
    let z = c.codePointAt(0);
    const cp = z;
    while (/\p{Nd}/u.test(String.fromCodePoint(z - 1))) z--;
    return String((cp - z) % 10);
  });
}

const F = (list) => (list || []).map((x) => fold(x)).filter(Boolean);
const phraseKey = (p) => p.split(' ');

/** Folds every phrase of a grammar and builds the lookup tables. */
export function compileGrammar(g) {
  const c = {
    lang: g.lang,
    polite: F(g.polite),
    politeEnd: F(g.politeEnd || g.polite),
    politeNamed: F(g.politeNamed),
    tasky: new Set(F(g.tasky)),
    back: new Set(F(g.back)),
    home: new Set(F(g.home)),
    open: F(g.open),
    openFinal: F(g.openFinal),
    articles: new Set(F(g.articles)),
    appWord: new Set(F(g.appWord)),
    goto: F(g.goto),
    gotoNot: new Set(F(g.gotoNot)),
    type: F(g.type),
    typeTask: F(g.typeTask),
    typeFinal: F(g.typeFinal),
    nospace: g.nospace === true, // written without spaces (Chinese, Japanese): matched on the string, not on words
    taskySub: F(g.tasky),
    press: F(g.press),
    pressFinal: F(g.pressFinal),
    again: new Set(F(g.again)),
    more: new Set(F(g.more)),
    clear: new Set(F(g.clear)),
    keys: {},
    scroll: null,
  };
  for (const [k, words] of Object.entries(g.keys || {})) for (const w of F(words)) c.keys[w] = k;
  const sc = g.scroll || {};
  const tags = new Map();
  const add = (tag, list) => { for (const ph of F(list)) tags.set(ph, tag); };
  add('V', sc.verbs);
  add('PV', (sc.pageVerbs || []).filter((v) => !(sc.verbs || []).includes(v)));
  add('U', sc.up);
  add('D', sc.down);
  add('UV', sc.upVerbs);
  add('DV', sc.downVerbs);
  add('LITTLE', sc.little);
  add('LOT', sc.lot);
  add('MORE', sc.more);
  add('PAGE', sc.page);
  add('DET', sc.determiners);
  add('FILL', sc.fillers);
  for (const [n, words] of Object.entries(g.numberWords || {})) for (const w of F(words)) tags.set(w, `N${n}`);
  c.scroll = { tags, max: Math.max(1, ...[...tags.keys()].map((k) => k.split(' ').length)) };
  return c;
}

const GRAMMARS = new Map([['en', compileGrammar(en)]]);

/** Registers a grammar (loaded on demand for another language). */
export function addGrammar(g) {
  GRAMMARS.set(g.lang, compileGrammar(g));
}
export const hasGrammar = (lang) => GRAMMARS.has(lang);

const langOf = (tag) => String(tag || '').toLowerCase().split('-')[0];

/** [speech language, UI language, 'en'] without repeats: the order grammars are tried in. */
export function grammarOrder(langs) {
  const out = [];
  for (const l of [...(Array.isArray(langs) ? langs : []), 'en']) {
    const k = langOf(l);
    if (k && !out.includes(k)) out.push(k);
  }
  return out;
}

/** Longest phrase at token i from a set of phrases (arrays of tokens). */
function startsWithPhrase(tokens, i, phrases) {
  let best = 0;
  for (const ph of phrases) {
    const w = phraseKey(ph);
    if (w.length > best && w.every((x, k) => tokens[i + k] === x)) best = w.length;
  }
  return best;
}

/** Length in tokens of the longest phrase that ends the token list, or 0. */
function startsWithSuffix(tokens, phrases) {
  let best = 0;
  for (const ph of phrases) {
    const w = phraseKey(ph);
    if (w.length > best && w.length <= tokens.length && w.every((x, k) => tokens[tokens.length - w.length + k] === x)) best = w.length;
  }
  return best;
}

function tokenize(s) {
  return [...String(s).matchAll(/\S+/gu)].map((m) => ({ text: m[0], index: m.index }));
}

export class InstantMatcher {
  constructor({ now = () => Date.now() } = {}) {
    this.now = now;
    this.lastScroll = null;
  }

  /** Returns command text (one command per line) or null. opts.langs: language tags, most specific first. */
  match(phrase, screen = { width: 360, height: 640 }, opts = {}) {
    const r = this._run(phrase, screen, opts);
    return r ? r.out : null;
  }

  /** Like match(), but only for scroll, page, again/more and clear: nothing that opens, types, presses or goes back. */
  matchEarly(phrase, screen = { width: 360, height: 640 }, opts = {}) {
    const keep = this.lastScroll;
    const r = this._run(phrase, screen, opts, true);
    if (opts.peek) this.lastScroll = keep; // a peek must not count as a scroll
    return r && EARLY.has(r.kind) ? r.out : null;
  }

  _run(phrase, screen, opts, earlyOnly = false) {
    const raw = String(phrase || '').trim();
    if (!raw) return null;
    for (const lang of grammarOrder(opts.langs)) {
      const g = GRAMMARS.get(lang);
      if (!g) continue;
      const r = g.nospace ? this._matchCompact(g, raw, screen, earlyOnly) : this._matchWith(g, raw, screen, earlyOnly);
      if (r) return r;
    }
    return null;
  }

  _matchWith(g, raw, screen, earlyOnly) {
    // Digits to ASCII, trailing punctuation off, polite words off both ends. Offsets stay tied to `orig`.
    let orig = asciiDigits(raw).replace(/[\u2018\u2019\u02BC]/g, "'").replace(TRAILING, '').trim();
    if (!orig) return null;
    let toks = tokenize(orig);
    let folded = toks.map((t) => fold(t.text));
    const strip = (front) => {
      for (;;) {
        let n = 0;
        const cmp = folded.map((w) => w.replace(/[,;:]+$/u, '')); // "por favor, abre notas"
        if (front) {
          n = startsWithPhrase(cmp, 0, g.polite);
          if (!n && g.politeNamed.includes(cmp[0]) && folded.length > 2) n = 2; // "hey jarvis, ..."
        }
        else {
          for (const ph of g.politeEnd) {
            const w = phraseKey(ph);
            if (w.length > n && w.length < folded.length && w.every((x, k) => folded[folded.length - w.length + k] === x)) n = w.length;
          }
        }
        if (!n || n >= folded.length) return;
        if (front) { toks = toks.slice(n); folded = folded.slice(n); } else { toks = toks.slice(0, toks.length - n); folded = folded.slice(0, folded.length - n); }
      }
    };
    strip(true);
    strip(false);
    if (!toks.length) return null;
    const last = toks[toks.length - 1];
    orig = orig.slice(toks[0].index, last.index + last.text.length);
    const base = toks[0].index;
    const rel = toks.map((t) => ({ text: t.text, index: t.index - base }));
    const p = folded.join(' ');
    if (!p) return null;
    const cx = Math.round(screen.width / 2);
    const cy = Math.round(screen.height / 2);
    const done = (kind, out) => ({ kind, out });

    // "type ..." keeps everything after the verb verbatim (from the original phrase), tasky or not.
    if (!earlyOnly) {
      const n = startsWithPhrase(folded, 0, g.type);
      if (n && rel[n]) {
        const restFold = folded.slice(n).join(' ');
        const task = g.typeTask.some((ph) => restFold === ph || restFold.startsWith(`${ph} `));
        if (!task) return done('type', `type ${quote(orig.slice(rel[n].index).replace(/^["'«“]|["'»”]$/g, ''))}\n`);
      }
    }

    // Verb-final languages (Turkish, Bengali, Urdu): the text comes first and the verb last ("merhaba yaz").
    if (!earlyOnly && g.typeFinal.length) {
      const nf = startsWithSuffix(folded, g.typeFinal);
      if (nf && nf < folded.length) {
        const textFold = folded.slice(0, folded.length - nf).join(' ');
        const textToks = folded.slice(0, folded.length - nf);
        // A clause word ("ve", "और") or an open-verb inside the text means a task for the model, not plain text to type.
        const task = g.typeTask.some((ph) => textFold === ph || textFold.endsWith(` ${ph}`)) || textToks.some((w) => g.tasky.has(w) || g.openFinal.includes(w));
        const lastTok = rel[folded.length - nf - 1];
        if (!task) return done('type', `type ${quote(orig.slice(0, lastTok.index + lastTok.text.length).replace(/^["'«“]|["'»”]$/g, ''))}\n`);
      }
    }

    if (g.again.has(p) || g.more.has(p)) {
      const last = this.lastScroll;
      if (!last || this.now() - last.at > REPEAT_WINDOW_MS) return null;
      const dy = g.more.has(p) ? Math.round(last.dy / 2) : last.dy;
      return done('again', this._scroll(cx, cy, dy));
    }

    if (!earlyOnly && g.goto.length) {
      const n = startsWithPhrase(folded, 0, g.goto);
      if (n) {
        let i = n;
        if (g.articles.has(folded[i]) && folded.length > i + 1) i++;
        let end = folded.length;
        if (end - 1 > i && g.appWord.has(folded[end - 1])) end--;
        if (end - i === 1 && GOTO_RX.test(rel[i].text) && !g.gotoNot.has(folded[i])) return done('open', `open ${quote(rel[i].text)}\n`);
      }
    }

    // Whole-phrase commands and the strict scroll grammar come before the "is this a task?" test:
    // their own words (a preposition in "rola para baixo") must not turn them into tasks.
    if (g.clear.has(p)) return done('clear', 'clear\n');
    const sc = this._scrollOf(g, folded);
    if (sc) {
      const dy = sc.page ? sc.sign * Math.round(screen.height * PAGE_FRACTION) : sc.sign * sc.notches * NOTCH;
      return done(sc.page ? 'page' : 'scroll', this._scroll(cx, cy, dy));
    }
    if (earlyOnly) return null;
    if (g.back.has(p)) return done('back', 'press back\n');
    if (g.home.has(p)) return done('home', 'press home\n');

    let n = startsWithPhrase(folded, 0, g.press);
    let keyWord = n && folded.length === n + 1 ? folded[n] : null;
    if (!keyWord) {
      for (const ph of g.pressFinal) {
        const w = phraseKey(ph);
        if (folded.length === w.length + 1 && w.every((x, k) => folded[1 + k] === x)) { keyWord = folded[0]; break; }
      }
    }
    if (keyWord) {
      const key = g.keys[keyWord] || (g.lang === 'en' ? normalizeKey(keyWord) : null);
      if (key) return done('press', `press ${normalizeKey(key) || key}\n`);
    }

    if (folded.some((w) => g.tasky.has(w)) || TASKY_PUNCT.test(orig)) return null;

    // open <app>, with the verb first (most languages) or last (Hindi).
    let from = 0;
    let to = folded.length;
    n = startsWithPhrase(folded, 0, g.open);
    if (n) from = n;
    else {
      for (const ph of g.openFinal) {
        const w = phraseKey(ph);
        if (w.length < folded.length && w.every((x, k) => folded[folded.length - w.length + k] === x)) { to = folded.length - w.length; break; }
      }
      if (to === folded.length) return null;
    }
    if (from < to && g.articles.has(folded[from]) && to - from > 1) from++;
    if (to - from > 1 && g.appWord.has(folded[to - 1])) to--;
    if (to - from < 1) return null;
    const name = orig.slice(rel[from].index, rel[to - 1].index + rel[to - 1].text.length).trim();
    if (!NAME_RX.test(name)) return null;
    return done('open', `open ${quote(name)}\n`);
  }

  /**
   * Languages written without spaces (P3-10): polite words, prefixes (open, type, press) and suffixes (open, type, press)
   * are found on the string itself. Anything with a "task" word inside, or a clause mark, goes to the model.
   */
  _matchCompact(g, raw, screen, earlyOnly) {
    let orig = asciiDigits(raw).replace(TRAILING, '').trim();
    if (!orig) return null;
    let f = fold(orig);
    const aligned = f.length === orig.length;
    for (let guard = 0; guard < 4; guard++) {
      let n = 0;
      let m = 0;
      for (const ph of g.polite) if (f.startsWith(ph) && ph.length > n) n = ph.length;
      for (const ph of g.politeEnd) if (f.endsWith(ph) && ph.length > m) m = ph.length;
      if ((!n && !m) || n + m >= f.length) break;
      const trim = (str) => str.slice(n, str.length - m).trim();
      f = trim(f);
      if (aligned) orig = trim(orig);
    }
    const body = aligned ? orig : f; // what a typed text is cut from
    const compact = f.replace(/\s+/gu, '');
    if (!compact) return null;
    const cx = Math.round(screen.width / 2);
    const cy = Math.round(screen.height / 2);
    const done = (kind, out) => ({ kind, out });
    const longest = (list, test) => list.filter(test).sort((a, b) => b.length - a.length)[0];
    const isTask = (rest) => g.typeTask.some((ph) => rest === ph || rest.startsWith(ph));

    if (!earlyOnly) {
      const pre = longest(g.type, (ph) => f.startsWith(ph) && f.length > ph.length);
      if (pre) {
        const rest = body.slice(pre.length).trim();
        if (rest && !isTask(f.slice(pre.length).trim())) return done('type', `type ${quote(rest.replace(/^["'«“「『]|["'»”」』]$/gu, ''))}\n`);
      }
      const suf = longest(g.typeFinal, (ph) => f.endsWith(ph) && f.length > ph.length);
      if (suf) {
        const rest = body.slice(0, body.length - suf.length).trim();
        const restFold = fold(rest);
        if (rest && !g.typeTask.some((ph) => restFold === ph || restFold.endsWith(ph))) return done('type', `type ${quote(rest.replace(/^["'«“「『]|["'»”」』]$/gu, ''))}\n`);
      }
    }
    if (g.again.has(compact) || g.more.has(compact)) {
      const last = this.lastScroll;
      if (!last || this.now() - last.at > REPEAT_WINDOW_MS) return null;
      return done('again', this._scroll(cx, cy, g.more.has(compact) ? Math.round(last.dy / 2) : last.dy));
    }
    if (g.clear.has(compact)) return done('clear', 'clear\n');
    // scroll: the whole string cut into known words, longest first
    const { tags } = g.scroll;
    const maxLen = Math.max(1, ...[...tags.keys()].map((k) => k.length));
    const toks = [];
    for (let i = 0; i < compact.length;) {
      let hit = null;
      for (let w = Math.min(maxLen, compact.length - i); w >= 1; w--) {
        const part = compact.slice(i, i + w);
        if (tags.has(part)) { hit = part; break; }
      }
      if (!hit) { const d = /^\d{1,3}/.exec(compact.slice(i)); if (d) hit = d[0]; else { toks.length = 0; break; } }
      toks.push(hit);
      i += hit.length;
    }
    if (toks.length) {
      const sc = this._scrollOf(g, toks);
      if (sc) {
        const dy = sc.page ? sc.sign * Math.round(screen.height * PAGE_FRACTION) : sc.sign * sc.notches * NOTCH;
        return done(sc.page ? 'page' : 'scroll', this._scroll(cx, cy, dy));
      }
    }
    if (earlyOnly) return null;
    if (g.back.has(compact)) return done('back', 'press back\n');
    if (g.home.has(compact)) return done('home', 'press home\n');
    const key = (w) => g.keys[w] || null;
    const pp = longest(g.press, (ph) => compact.startsWith(ph) && key(compact.slice(ph.length)));
    if (pp) return done('press', `press ${normalizeKey(key(compact.slice(pp.length))) || key(compact.slice(pp.length))}\n`);
    const pf = longest(g.pressFinal, (ph) => compact.endsWith(ph) && key(compact.slice(0, compact.length - ph.length)));
    if (pf) return done('press', `press ${normalizeKey(key(compact.slice(0, compact.length - pf.length))) || key(compact.slice(0, compact.length - pf.length))}\n`);
    if (g.taskySub.some((w) => compact.includes(w)) || TASKY_PUNCT.test(orig)) return null;
    let name = null;
    const op = longest(g.open, (ph) => f.startsWith(ph) && f.length > ph.length);
    if (op) name = body.slice(op.length).trim();
    else {
      const of = longest(g.openFinal, (ph) => f.endsWith(ph) && f.length > ph.length);
      if (of) name = body.slice(0, body.length - of.length).trim();
    }
    if (name == null) return null;
    for (const w of g.appWord) if (name.length > w.length && fold(name).endsWith(w)) { name = name.slice(0, name.length - w.length).trim(); break; }
    return name && NAME_RX.test(name) ? done('open', `open ${quote(name)}\n`) : null;
  }

  /** Tags every token; null unless the phrase is exactly a scroll or page command. */
  _scrollOf(g, tokens) {
    const { tags, max } = g.scroll;
    if (!tags.size) return null;
    const seq = [];
    for (let i = 0; i < tokens.length;) {
      let hit = null;
      for (let w = Math.min(max, tokens.length - i); w >= 1; w--) {
        const tag = tags.get(tokens.slice(i, i + w).join(' '));
        if (tag) { hit = { tag, w }; break; }
      }
      if (!hit) {
        if (/^\d{1,3}$/.test(tokens[i])) hit = { tag: `N${Math.min(30, Math.max(1, Number(tokens[i])))}`, w: 1 };
        else return null;
      }
      seq.push(hit.tag);
      i += hit.w;
    }
    const count = (f) => seq.filter(f).length;
    const nums = seq.filter((x) => /^N\d+$/.test(x));
    const up = count((x) => x === 'U' || x === 'UV');
    const down = count((x) => x === 'D' || x === 'DV');
    if (up + down !== 1) return null;
    const sign = down ? 1 : -1;
    if (seq.includes('PAGE')) {
      const verbs = count((x) => x === 'V' || x === 'PV' || x === 'UV' || x === 'DV');
      if (count((x) => x === 'PAGE') !== 1 || verbs > 1 || count((x) => x === 'DET') > 1 || nums.length || count((x) => x === 'LITTLE' || x === 'LOT' || x === 'MORE')) return null;
      return { page: true, sign };
    }
    // a scroll verb (or a verb that carries the direction) is required
    if (!count((x) => x === 'V' || x === 'UV' || x === 'DV')) return null;
    if (count((x) => x === 'V' || x === 'UV' || x === 'DV') > 1 || nums.length > 1) return null;
    const amounts = count((x) => x === 'LITTLE' || x === 'LOT' || x === 'MORE');
    if (amounts > 1 || (amounts && nums.length) || count((x) => x === 'DET')) return null;
    let notches = 3;
    if (nums.length) notches = Number(nums[0].slice(1));
    else if (seq.includes('LOT')) notches = 8;
    else if (seq.includes('LITTLE')) notches = 1;
    else if (seq.includes('MORE')) notches = 3;
    return { page: false, sign, notches: Math.min(30, Math.max(1, notches)) };
  }

  _scroll(x, y, dy) {
    this.lastScroll = { dy, at: this.now() };
    return `scroll ${x} ${y} 0 ${dy}\n`;
  }
}


const LOADERS = {
  es: () => import('./instant-grammar/es.js'),
  hi: () => import('./instant-grammar/hi.js'),
  pt: () => import('./instant-grammar/pt.js'),
  id: () => import('./instant-grammar/id.js'),
  ar: () => import('./instant-grammar/ar.js'),
  fr: () => import('./instant-grammar/fr.js'),
  bn: () => import('./instant-grammar/bn.js'),
  ru: () => import('./instant-grammar/ru.js'),
  ja: () => import('./instant-grammar/ja.js'),
  zh: () => import('./instant-grammar/zh.js'),
  de: () => import('./instant-grammar/de.js'),
  tr: () => import('./instant-grammar/tr.js'),
  ur: () => import('./instant-grammar/ur.js'),
};

/** Loads the grammars for these languages (those not built in). Never throws. */
export async function loadGrammars(langs) {
  for (const l of grammarOrder(langs)) {
    if (GRAMMARS.has(l) || !LOADERS[l]) continue;
    try { addGrammar((await LOADERS[l]()).default); } catch { /* English still works */ }
  }
}
