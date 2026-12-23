// ClauseStream: the pure reference of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md, sections 4 to 8).
//
// Input: timed recogniser events and feedback. Output: timed events. It holds no reference to a screen, a model or anything that can act:
// a driver turns `commit` / `tail` / `control` events into the existing calls (the door that exists) and feeds `done` back. The state is
// plain data, so the Kotlin and Swift ports can pass the same fixtures (shared/fixtures/voice).
//
// Rules this file keeps (spec section 2): R2/R3 only the allowlist commits before the final; R4 taint; R5 stop and cancel win at once;
// R10 a retired recognition cannot speak again; R11 every clause text is a raw span of the person's words; R12 nothing commits while a
// run could not start; R13 device phrases are clauses that never run early (hook only: DeviceMatcher does not exist yet).
// Not built (owner decisions): speculative planning, TOTP.

import { InstantMatcher, compileGrammar, grammarOrder } from './instant.js';
import { fold } from './textnorm.js';
import { takeQuoted } from './commands.js';
import enStream from './stream-grammar/en.js';
import enInstant from './instant-grammar/en.js';

export const TICK_MS = 50;
export const HOLD_MS = 150; // A-hold, tail-open and closed (existing)
export const STABLE_MS = 350;
export const STABLE_MIN_MS = 250;
export const STABLE_MAX_MS = 600;
export const CLOSE_HOLD_MS = 100; // closed A-now with a single result
export const OPEN_HOLD_MS = 250; // closed `open`, earlyOpen only
export const SEEN_MIN = 2;
export const CONF_MIN = 0.5;
export const MAX_CLAUSES = 6;
export const MAX_UTTERANCE_CHARS = 300;
export const UNDO_WINDOW_MS = 15_000;
export const PRELUDE_MAX = 6;
export const PRELUDE_CHARS = 120;

/** What may run before the final, by tier (section 5.1). `open` is tier B and needs `earlyOpen`. */
export const NOW_KINDS = new Set(['scroll', 'page', 'again', 'clear', 'undo']);
export const HOLD_KINDS = new Set(['back', 'home', 'numbers']);
export const OPEN_KIND = 'open';
export const ALLOWLIST = new Set([...NOW_KINDS, ...HOLD_KINDS, OPEN_KIND]);

const MARKS = new Set([',', ';', '.', '!', '?', '\u3001', '\u3002', '\uFF0C', '\uFF1B', '\uFF01', '\uFF1F', '\u060C', '\u061B', '\u06D4', '\u0964']);
const CJK = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\u30FC\u3005\u3006]/u;
const WS = /\s/u;

// ---------------------------------------------------------------------------------------------------------------------------------
// Tokens (4.2). Spaced text: maximal runs between white space and the marks above; the marks are items of their own. Han, kana: one item
// per code point (no word segmenter: its boundaries would differ between Node, the JVM and Foundation). `s`/`e` are UTF-16 offsets.

export function tokenize(text) {
  const items = [];
  let cur = -1;
  let i = 0;
  const flush = (end) => {
    if (cur < 0) return;
    const t = text.slice(cur, end);
    const f = fold(t);
    if (f) items.push({ s: cur, e: end, t, f });
    cur = -1;
  };
  for (const ch of text) {
    const n = ch.length;
    if (MARKS.has(ch) || ch === '\n' || ch === '\r') { flush(i); items.push({ s: i, e: i + n, t: ch, f: ch, mark: true }); }
    else if (WS.test(ch)) flush(i);
    else if (CJK.test(ch)) { flush(i); const f = fold(ch); if (f) items.push({ s: i, e: i + n, t: ch, f }); }
    else if (cur < 0) cur = i;
    i += n;
  }
  flush(i);
  return items;
}

/** A phrase of a grammar as an array of folded items, tokenised like the text. */
const phraseOf = (str) => tokenize(fold(str)).filter((x) => !x.mark).map((x) => x.f);
const phrases = (list) => (list || []).map(phraseOf).filter((p) => p.length);

function phraseAt(items, i, ph) {
  if (i + ph.length > items.length) return false;
  for (let k = 0; k < ph.length; k++) if (items[i + k].mark || items[i + k].f !== ph[k]) return false;
  return true;
}
function longestAt(items, i, list) {
  let best = 0;
  for (const ph of list) if (ph.length > best && phraseAt(items, i, ph)) best = ph.length;
  return best;
}
function endsWithPhrase(items, end, ph) { // items[end - ph.length .. end) equals ph
  const a = end - ph.length;
  return a >= 0 && phraseAt(items, a, ph);
}
function containsPhrase(fs, ph) { // fs: array of folded strings
  for (let i = 0; i + ph.length <= fs.length; i++) { let ok = true; for (let k = 0; k < ph.length && ok; k++) ok = fs[i + k] === ph[k]; if (ok) return true; }
  return false;
}

const PUNCT = /[^\p{L}\p{Nd}\p{M}\p{Cf}\s'\u2019]/gu;
function cleanTokens(raw) {
  return fold(String(raw).replace(PUNCT, ' ').replace(/\u2019/g, "'")).split(' ').filter(Boolean);
}
function dropFill(tokens, fills) {
  const sorted = [...fills].sort((a, b) => b.length - a.length);
  const out = [];
  for (let i = 0; i < tokens.length;) {
    const hit = sorted.find((f) => i + f.length <= tokens.length && f.every((x, k) => tokens[i + k] === x));
    if (hit) i += hit.length; else out.push(tokens[i++]);
  }
  return out;
}
// ---------------------------------------------------------------------------------------------------------------------------------
// Grammar data (4.1). Compiled once per language; the active set for a utterance is the list for grammarOrder(langs) (English last).

const STREAMS = new Map();

export function compileStream(sg, ig) {
  const inst = compileGrammar(ig);
  const first = (list) => (list || []).map((p) => phraseOf(p)[0]).filter(Boolean);
  const scrollTags = [...inst.scroll.tags.entries()];
  const verbPhrases = scrollTags.filter(([, tag]) => ['V', 'PV', 'UV', 'DV'].includes(tag)).map(([ph]) => ph);
  const instantWords = new Set([
    ...first(inst.open), ...first(inst.goto), ...first(inst.type), ...first(inst.press), ...first(verbPhrases),
    ...first([...inst.back]), ...first([...inst.home]), ...first([...inst.clear]), ...first([...inst.again]), ...first([...inst.more]),
  ]);
  // clause-final verb phrases of verb-last languages (4.4): open, press, scroll verbs, back, home (type is never cut)
  const finals = phrases([
    ...inst.openFinal, ...inst.pressFinal, ...verbPhrases, ...inst.back, ...inst.home, ...inst.clear, ...inst.again,
  ]);
  const frames = (sg.frames || []).map((f) => ({ kind: f.kind, first: phraseOf(f.parts[0]), last: phraseOf(f.parts[1]) }));
  const ctl = sg.control || { stop: [], cancel: [], fill: [] };
  return {
    lang: sg.lang,
    order: sg.order === 'ov' ? 'ov' : 'vo',
    nospace: inst.nospace,
    seq: phrases(sg.seq),
    and: phrases(sg.and),
    prefixConj: (sg.prefixConj || []).map((x) => fold(x)).filter(Boolean),
    converb: phrases(sg.converb),
    starters: new Set([...first(sg.starters)]),
    instantWords,
    neg: phrases(sg.neg),
    retract: phrases(sg.retract),
    refer: phrases(sg.refer),
    undo: phrases(sg.undo),
    amountTail: phrases(sg.amountTail),
    frames,
    frameFill: new Set((sg.frameFill || []).map((x) => fold(x))),
    finals,
    politeEnd: phrases(inst.politeEnd),
    articles: inst.articles,
    appWord: inst.appWord,
    tasky: inst.tasky,
    inst,
    control: { stop: ctl.stop.map(cleanTokens), cancel: ctl.cancel.map(cleanTokens), fill: ctl.fill.map(cleanTokens).filter((x) => x.length), compact: ctl.compact === true },
  };
}

export function addStreamGrammar(sg, ig) { STREAMS.set(sg.lang, compileStream(sg, ig)); }
addStreamGrammar(enStream, enInstant);
export const hasStreamGrammar = (lang) => STREAMS.has(lang);

const LOADERS = ['es', 'hi', 'pt', 'id', 'ar', 'fr', 'bn', 'ru', 'ja', 'zh', 'de', 'tr', 'ur'];
/** Loads the stream grammars (and the instant grammars they are compiled with) for these languages. Never throws; English still works. */
export async function loadStreamGrammars(langs) {
  for (const l of grammarOrder(langs)) {
    if (STREAMS.has(l) || !LOADERS.includes(l)) continue;
    try {
      const [sg, ig] = await Promise.all([import(`./stream-grammar/${l}.js`), import(`./instant-grammar/${l}.js`)]);
      addStreamGrammar(sg.default, ig.default);
    } catch { /* a missing stream grammar means one clause: today's path */ }
  }
}

// ---------------------------------------------------------------------------------------------------------------------------------
// Stop and cancel (port of SpokenControl.kt; section 7.1). Words are data of the stream grammar (`control`).

/** 'stop' | 'cancel' | null for a whole text (at most 40 characters). A stop word wins over a cancel word in any language. */
export function parseControl(text, active) {
  const raw = String(text ?? '').trim();
  if (!raw || raw.length > 40) return null;
  const toks = cleanTokens(raw);
  if (!toks.length) return null;
  let cancel = false;
  for (const g of active) {
    const w = g.control;
    const same = (a, b) => (w.compact ? a.join('') === b.join('') : a.join(' ') === b.join(' '));
    const bare = dropFill(toks, w.fill);
    if (w.stop.some((p) => same(p, toks) || same(p, bare))) return 'stop';
    if (w.cancel.some((p) => same(p, toks) || same(p, bare))) cancel = true;
  }
  return cancel ? 'cancel' : null;
}

// ---------------------------------------------------------------------------------------------------------------------------------
// The segmentation and the classifier. Pure functions of (text, world, memory): nothing is carried over between calls but the ledger.

/** The kinds the instant matcher can name, with the tier a clause of that kind has (5.1). */
function tierOf(kind) {
  if (NOW_KINDS.has(kind)) return 'now';
  if (HOLD_KINDS.has(kind)) return 'hold';
  if (kind === OPEN_KIND) return 'open';
  return 'none';
}

export class ClauseStream {
  /**
   * @param {object} o
   * @param {string[]} o.langs language tags, most specific first (English is always tried last)
   * @param {'full'|'play'} o.flavor play has no tail task (V9)
   * @param {object} o.config { stream, earlyOpen, stableMs }
   * @param {object} o.world { apps: [{names, permitted, sensitive}], screen: {width, height}, numbers(foldedSpan), device(foldedSpan) }
   * @param {Set<string>} [o.caps] kinds the driver can do (default: everything the matcher knows)
   */
  constructor({ langs = ['en'], flavor = 'full', config = {}, world = {}, caps = null } = {}) {
    this.langs = langs;
    this.flavor = flavor;
    this.cfg = {
      stream: config.stream !== false,
      earlyOpen: config.earlyOpen !== false, // owner decision 1: on by default, a setting turns it off
      stableMs: Math.min(STABLE_MAX_MS, Math.max(STABLE_MIN_MS, Number(config.stableMs) || STABLE_MS)),
    };
    this.world = world;
    this.screen = world.screen || { width: 360, height: 800 };
    this.caps = caps;
    this.t = 0;
    this.matcher = new InstantMatcher({ now: () => this.t });
    this.active = grammarOrder(langs).map((l) => STREAMS.get(l)).filter(Boolean);
    this.apps = (world.apps || []).map((a) => ({ permitted: a.permitted !== false, sensitive: a.sensitive === true, names: (a.names || [a.name]).map((n) => fold(n)), phrases: (a.names || [a.name]).map(phraseOf) }));
    this.kindsSeen = new Set();
    // listening session state
    this.out = [];
    this.listening = false;
    this.recCounter = 0;
    this.rec = 0;
    this.speaking = false;
    this.holdOn = null; // { why }
    this.app = '';
    this.last = null; // last action of the listening session { kind, line, at, app } (undo, 7.4)
    this.realMem = null; // the instant matcher's memory of the last scroll
    this.state = 'OFF';
    this.drain = null;
    this.tailRunning = false;
    this.utt = null;
    this.lastTickT = 0;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // public entry

  feed(ev) {
    this.out = [];
    this.t = ev.t;
    switch (ev.k) {
      case 'listen': this._listen(); break;
      case 'stopListening': this._stopListening(); break;
      case 'partial': this._result(ev, false); break;
      case 'final': this._result(ev, true); break;
      case 'hold': this.holdOn = ev.on ? { why: ev.why || 'service' } : null; break;
      case 'speaking': this._speaking(!!ev.on); break;
      case 'touch': this._touch(); break;
      case 'screen': this.app = ev.app || ''; break;
      case 'done': this._done(ev); break;
      case 'deferred': this._deferred(ev); break;
      case 'tick': this._tick(); break;
      default: break;
    }
    this._pump();
    this._syncState();
    return this.out;
  }

  _emit(e, fields = {}) { this.out.push({ t: this.t, e, ...fields }); }

  // ----------------------------------------------------------------------------------------------------------------------------
  // recognition lifecycle

  _newRec() {
    this.rec = ++this.recCounter;
    this.utt = { rec: this.rec, text: '', results: 0, changedAt: 0, track: [], seg: null, ledger: [], deferred: new Set(), diverged: false, fence: 0, ctl: new Set(), tainted: false, dead: false, ended: false, orphan: new Set(), finalPrefix: 0 };
  }
  _listen() {
    if (this.listening) return;
    this.listening = true;
    this._newRec();
  }
  _stopListening() {
    if (!this.listening) return;
    const ids = this._queuedIds();
    if (ids.length) this._emit('cancel', { ids, why: 'listening' });
    this.listening = false;
    this.drain = null;
    this.tailRunning = false;
    this.utt = null;
    this.last = null;
    this.speaking = false;
  }
  _retire() { // R10: the recognition ended; its id is retired and a new one starts
    this._newRec();
  }

  _speaking(on) {
    this.speaking = on;
    if (on && this.listening && this.utt) {
      const ids = this._queuedIds();
      this.utt.tainted = true;
      if (ids.length) this._emit('cancel', { ids, why: 'tainted' });
    }
  }

  _touch() {
    if (!this.listening) return;
    const ids = this._queuedIds();
    if (ids.length) this._emit('cancel', { ids, why: 'touch' });
    if (this.utt && this.utt.seg) this.utt.fence = this.utt.seg.clauses.length;
    this.drain = null;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // a recogniser result

  _result(ev, isFinal) {
    if (!this.listening) return;
    const rec = ev.rec ?? this.rec;
    if (rec !== this.rec) { this._emit('drop', { why: 'stale' }); return; } // R10
    const u = this.utt;
    if (!u.results && !u.start) u.start = { last: this.last, mem: this.realMem };
    const text = String(ev.text ?? '').trim();
    // R5: stop and cancel before anything else (taint, busy, held)
    const seg = this._segment(text, { final: isFinal, u });
    const ctl = this._controls(u, text, seg);
    if (ctl === 'stop') return; // the recognition was retired
    if (u.tainted) { // R4
      if (!ctl) this._emit('drop', { why: 'tainted' });
      if (isFinal) this._retire();
      return;
    }
    if (this._busy()) {
      if (!ctl) this._emit('drop', { why: 'busy' });
      if (isFinal) this._retire();
      return;
    }
    if (!text && isFinal) { this._retire(); return; }
    this._track(u, text, seg, ev);
    this._align(u, seg, isFinal);
    if (isFinal) this._endUtterance(u, text, seg, ev.conf, null);
  }

  _busy() { return this.tailRunning || !!this.drain; }

  _running(u) { return u ? u.ledger.filter((e) => e.done === null).length : 0; }

  _tick() {
    if (!this.listening) return;
    const u = this.utt;
    if (!u.tainted && u.results > 0 && u.text && this.t - u.changedAt >= this.cfg.stableMs) { // StableText: the end of the utterance
      const seg = u.seg;
      this._endUtterance(u, u.text, seg, undefined, 'stable');
    }
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // seen and age per clause position (5.2)

  _track(u, text, seg, ev) {
    if (text !== u.text) u.changedAt = this.t;
    u.text = text;
    u.results++;
    u.seg = seg;
    u.finalPrefix = typeof ev.finalPrefix === 'string' ? ev.finalPrefix.trim().length : 0;
    u.unstableFrom = Number.isFinite(ev.unstableFrom) ? ev.unstableFrom : null;
    const prev = u.track;
    u.track = seg.clauses.map((c, i) => (prev[i] && prev[i].f === c.f ? { f: c.f, seen: prev[i].seen + 1, first: prev[i].first } : { f: c.f, seen: 1, first: this.t }));
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // the ledger (5.3)

  _align(u, seg, isFinal) {
    if (u.diverged || !u.ledger.length) return;
    for (const e of u.ledger) {
      const c = seg.clauses[e.pos];
      if (c && c.role === 'local' && (c.f === e.f || c.line === e.line)) continue;
      if (c && ['scroll', 'page', 'again'].includes(e.kind)) {
        const r = this._amountTail(c.f, e.f);
        if (r) { if (r === 'full' && !u.orphan.has(e.id)) { u.orphan.add(e.id); this._emit('drop', { why: 'orphan' }); } continue; }
      }
      u.diverged = true;
      this._emit('revisedAfterRun', { id: e.id });
      return;
    }
  }

  /** 'full' | 'prefix' | null: is `cf` the ledger text followed only by amount-tail words (a scroll that is being extended)? */
  _amountTail(cf, ef) {
    if (!cf.startsWith(`${ef} `)) return null;
    const rest = tokenize(cf.slice(ef.length + 1)).filter((x) => !x.mark);
    if (!rest.length) return null;
    const lists = this.active.flatMap((g) => g.amountTail);
    let i = 0;
    while (i < rest.length) {
      const n = longestAt(rest, i, lists);
      if (!n) break;
      i += n;
    }
    if (i === rest.length) return 'full';
    const tail = rest.slice(i).map((x) => x.f);
    if (lists.some((ph) => ph.length > tail.length && tail.every((w, k) => ph[k] === w))) return 'prefix';
    return null;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // stop, cancel (7.1)

  _controls(u, text, seg) {
    // form 1: the whole text
    const whole = parseControl(text, this.active);
    const hits = [];
    if (whole) hits.push({ c: whole, idx: -1 });
    else if (!u.tainted) {
      // form 2: a clause that is itself a stop or cancel word. A stop word stops wherever it stands; a cancel word only ends
      // something when it is the last clause and a boundary precedes it or something already ran; elsewhere it is a retract fence.
      const cl = seg.clauses;
      cl.forEach((c, i) => {
        if (c.ctl === 'stop') hits.push({ c: 'stop', idx: i });
        else if (c.ctl === 'cancel' && i === cl.length - 1 && (i > 0 || u.ledger.length)) hits.push({ c: 'cancel', idx: i });
      });
    }
    if (!hits.length) return null;
    const stop = hits.find((h) => h.c === 'stop');
    const h = stop || hits[0];
    const key = `${h.c}:${h.idx}`;
    if (h.c === 'cancel' && u.ctl.has(key)) return 'cancel'; // already acted on: the utterance goes on
    u.ctl.add(key);
    this._emit('control', { c: h.c });
    const ids = this._queuedIds(u, seg, true);
    if (ids.length) this._emit('cancel', { ids, why: h.c });
    this.drain = null;
    this.tailRunning = false;
    if (h.c === 'stop') { this._retire(); return 'stop'; }
    u.fence = h.idx < 0 ? 0 : h.idx; // what stood before the cancel word is cleared; what comes after is a new queue (the word itself never runs)
    return 'cancel';
  }

  /** Ids (position + 1) of the clauses that would still run: not committed, not dead, in the open utterance and in the queue of an ended one. */
  _queuedIds(u = this.utt, seg = null, ignoreKill = false) {
    const ids = [];
    const s = seg || u?.seg;
    if (u && !u.ended && s) {
      const kill = ignoreKill ? -1 : this._killIndex(s.clauses);
      s.clauses.forEach((c, i) => {
        if (c.role === 'skip' || i < u.fence || i < kill) return;
        if (u.ledger.some((e) => e.pos === i)) return;
        ids.push(i + 1);
      });
    }
    const d = this.drain;
    if (d && (!u || d.utt === u || !seg)) { for (const i of d.remaining) ids.push(i + 1); if (d.tail && !d.tailStarted) ids.push(d.tail.i + 1); }
    return [...new Set(ids)].sort((a, b) => a - b);
  }

  _killIndex(clauses) { // 7.2: a retract (or a referential correction) kills every clause before it
    let k = -1;
    clauses.forEach((c, i) => { if (c.kind === 'retract' || c.kind === 'refer' || (c.kind === 'control' && c.ctl === 'cancel')) k = i; });
    return k;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // feedback from the runner

  _entry(id) {
    for (const u of [this.utt, this.drain?.utt]) { const e = u?.ledger.find((x) => x.id === id); if (e) return { u, e }; }
    return null;
  }
  _done(ev) {
    if (ev.id === 'tail') {
      this.tailRunning = false;
      this._emit('done', { id: 'tail', ok: ev.ok !== false });
      if (this.drain && this.drain.tailStarted) this.drain = null;
      return;
    }
    const r = this._entry(ev.id);
    this._emit('done', { id: ev.id, ok: ev.ok !== false });
    if (!r) return;
    r.e.done = ev.ok !== false;
    if (!r.e.done) { // 6.1: the rest of the utterance is not run
      const ids = this._queuedIds(r.u).filter((i) => i > r.e.id);
      const d = this.drain && this.drain.utt === r.u ? this.drain : null;
      if (ids.length) this._emit('cancel', { ids, why: 'failed' });
      r.u.dead = true;
      if (d) this.drain = null;
    }
  }
  _deferred(ev) { // 5.2 condition 5: the gate said confirm or refuse; the clause did not run and waits for the final
    const r = this._entry(ev.id);
    this._emit('deferred', { id: ev.id });
    if (!r) return;
    r.u.ledger.splice(r.u.ledger.indexOf(r.e), 1);
    r.u.deferred.add(r.e.pos);
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // commits

  _cond(u) { // conditions 2 of 5.2 and R12 that every commit before the final needs
    return this.listening && !u.tainted && !u.diverged && !u.dead && !this.holdOn && !this.speaking && !this._busy();
  }

  _pump() {
    if (!this.listening) return;
    this._pumpDrain();
    const u = this.utt;
    if (!u || !u.seg || u.results === 0 || !this._cond(u)) return;
    const c = this._nextClause(u, u.seg);
    if (!c) return;
    if (!this._allowedNow(u, c)) return;
    this._commit(u, c, 'partial');
  }

  /** The first live local clause that has not run, or null when the queue is blocked (a tail, a running clause, a deferral). */
  _nextClause(u, seg) {
    const kill = this._killIndex(seg.clauses);
    for (let i = 0; i < seg.clauses.length; i++) {
      const c = seg.clauses[i];
      if (c.role === 'skip') continue;
      if (i < u.fence || i < kill) continue;
      if (c.role === 'tail') return null;
      const e = u.ledger.find((x) => x.pos === i);
      if (e) { if (e.done !== true) return null; continue; }
      if (u.deferred.has(i)) return null;
      return c;
    }
    return null;
  }

  _allowedNow(u, c) {
    const tier = c.tier;
    if (tier === 'none') return false;
    if (tier === 'open' && !(this.cfg.stream && this.cfg.earlyOpen)) return false;
    const tr = u.track[c.i];
    if (!tr) return false;
    if (u.unstableFrom != null && c.e > u.unstableFrom) return false; // 5.2 condition 3 (engine reports an unstable suffix)
    const age = this.t - tr.first;
    const inFinalPrefix = u.finalPrefix > 0 && c.e <= u.finalPrefix; // web: wholly inside isFinal results
    if (tier === 'now') return c.closed ? (inFinalPrefix || tr.seen >= SEEN_MIN || age >= CLOSE_HOLD_MS) : true;
    if (tier === 'hold') return inFinalPrefix || age >= HOLD_MS;
    if (tier === 'open') {
      if (!c.closed) return false; // B tail-open: never
      if (!this._openOk(c)) return false;
      return inFinalPrefix || (tr.seen >= SEEN_MIN && age >= OPEN_HOLD_MS);
    }
    return false;
  }

  /** Tier B: the name resolves to exactly one app that is permitted and not sensitive. */
  _openOk(c) {
    const m = /^open (.*)$/s.exec(c.line);
    const q = m ? takeQuoted(m[1]) : null;
    if (!q) return false;
    const name = fold(q[0]);
    const hits = this.apps.filter((a) => a.names.includes(name));
    return hits.length === 1 && hits[0].permitted && !hits[0].sensitive;
  }

  _commit(u, c, phase) {
    let id = c.i + 1;
    if (u.ledger.some((e) => e.id === id)) id = Math.max(...u.ledger.map((e) => e.id)) + 1; // a diverged utterance runs a clause again at its final
    const entry = { id, pos: c.i, kind: c.kind, line: c.line, f: c.f, text: c.text, done: null, phase };
    u.ledger.push(entry);
    // memory of the matcher (the real one, for `again`)
    if (['scroll', 'page', 'again'].includes(c.kind)) this.realMem = this._memAfter(c.text);
    this.last = { kind: c.kind, line: c.line, inv: c.inv || null, at: this.t, app: this.app };
    this._emit('commit', { id, text: c.text, kind: c.kind, line: c.line, phase });
  }

  _memAfter(span) {
    const keep = this.matcher.lastScroll;
    this.matcher.lastScroll = this.realMem;
    this.matcher._run(span, this.screen, { langs: this.langs });
    const after = this.matcher.lastScroll;
    this.matcher.lastScroll = keep;
    return after;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // the end of an utterance (6.2)

  _endUtterance(u, text, seg, conf, via) {
    if (u.ended) return;
    u.ended = true;
    const heldNow = !!this.holdOn;
    this._emit('final', { text, ...(via ? { via } : {}), ...(conf !== undefined && conf < CONF_MIN ? { lowConfidence: true } : {}) });
    this._retire();
    if (heldNow) { this._emit('drop', { why: 'held' }); return; } // R12: the final is not run
    if (!text) return;
    // a final in a diverged utterance: each ledger entry consumes, in order, the first not yet consumed final clause with the same line
    const final = this._segment(text, { final: true, u });
    this._align(u, final, true);
    const kill = this._killIndex(final.clauses);
    const consumed = new Set();
    if (u.diverged) {
      for (const e of u.ledger) {
        const j = final.clauses.findIndex((c, i) => c.role === 'local' && !consumed.has(i) && c.line === e.line);
        if (j >= 0) consumed.add(j);
      }
    } else for (const e of u.ledger) consumed.add(e.pos);
    const remaining = [];
    let tail = null;
    for (let i = 0; i < final.clauses.length; i++) {
      const c = final.clauses[i];
      if (c.role === 'skip' || i < u.fence || i < kill) continue;
      if (c.role === 'tail') { tail = c; break; }
      if (!consumed.has(i)) remaining.push(i);
    }
    if (u.dead) return;
    if (remaining.length || tail || this._running(u) > 0) this.drain = { utt: u, seg: final, text, remaining, tail, tailStarted: false };
  }

  _pumpDrain() {
    const d = this.drain;
    if (!d || this.tailRunning || this._running(d.utt) > 0) return;
    if (d.utt.dead) { this.drain = null; return; }
    if (d.remaining.length) {
      if (this.holdOn) return; // R12: a run could not start
      const i = d.remaining.shift();
      this._commit(d.utt, d.seg.clauses[i], 'final');
      return;
    }
    if (d.tail && !d.tailStarted) {
      if (this.holdOn) return;
      d.tailStarted = true;
      const prelude = d.utt.ledger.filter((e) => e.done === true).slice(-PRELUDE_MAX).map((e) => e.line.slice(0, PRELUDE_CHARS));
      if (this.flavor === 'play') {
        this._emit('notUnderstood', { text: d.tail.text, done: prelude, ...(d.tail.kind === 'refer' ? { refer: true } : {}) });
        this.drain = null;
        return;
      }
      this.tailRunning = true;
      this.last = { kind: 'model', line: '', at: this.t, app: this.app };
      this._emit('tail', { task: d.text, prelude });
      return;
    }
    this.drain = null;
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // the states of section 8

  _syncState() {
    let s;
    const u = this.utt;
    if (!this.listening) s = 'OFF';
    else if (this.speaking) s = 'SPEAKING';
    else if (this.holdOn && this.holdOn.why === 'confirm') s = 'CONFIRM';
    else if (this.tailRunning) s = 'THINKING';
    else if (this._running(u) + this._running(this.drain?.utt) > 0 || (this.drain && (this.drain.remaining.length || (this.drain.tail && !this.drain.tailStarted)))) s = 'ACTING';
    else if (u && u.results > 0 && u.text && !u.tainted) s = 'HEARING';
    else s = 'LISTENING';
    if (s !== this.state) { this.state = s; this._emit('state', { s }); }
  }

  // ----------------------------------------------------------------------------------------------------------------------------
  // segmentation (4.4)

  /**
   * Cuts a transcript into clauses. Recomputed from scratch on every result (4.4). `final` waives rule 4 (a weak connective needs no
   * command-like word to its right). The memory of the last scroll and of the last action is threaded through the clauses as if each
   * had run, so "scroll down and again" and "scroll down then undo" classify as the runner will see them.
   */
  _segment(text, { final = false, u = null } = {}) {
    const items = this._items(text);
    const n = items.length;
    const clauses = [];
    const st = u?.start; // the memory as it was when the utterance began: a clause that ran must not change how it classifies
    const ctx = { mem: st ? st.mem : this.realMem, last: st ? st.last : this.last };
    const connAll = this._connectives();
    let pos = 0;
    while (pos < n) {
      for (;;) { // leading marks and connectives belong to neither clause
        if (pos >= n) break;
        if (items[pos].mark || items[pos].conj) { pos++; continue; }
        const L = longestAt(items, pos, connAll.map((c) => c.ph));
        if (L && !this._connIsCommand(text, items, pos, clauses.length, final, ctx, connAll)) { pos += L; continue; }
        break;
      }
      if (pos >= n) break;
      const c = this._scanClause(text, items, pos, clauses.length, final, ctx, connAll);
      c.i = clauses.length;
      clauses.push(c);
      pos = c.next;
    }
    // "click N" keeps today's 150 ms hold only as the whole utterance (5.1)
    for (const c of clauses) if (c.kind === 'click') c.tier = clauses.length === 1 && !c.closed ? 'hold' : 'none';
    return { text, items, clauses };
  }

  _items(text) {
    const items = tokenize(text);
    const conj = this.active.flatMap((g) => g.prefixConj);
    if (!conj.length) return items;
    const out = [];
    for (const it of items) {
      let hit = null;
      if (!it.mark && it.t.length > 1) {
        for (const p of conj) {
          if (it.f.startsWith(p) && it.f.length > p.length && it.t.length > p.length) {
            const rest = it.f.slice(p.length);
            if (this.active.some((g) => g.starters.has(rest) || g.instantWords.has(rest))) { hit = p; break; }
          }
        }
      }
      if (hit) {
        out.push({ s: it.s, e: it.s + hit.length, t: it.t.slice(0, hit.length), f: hit, conj: true });
        out.push({ s: it.s + hit.length, e: it.e, t: it.t.slice(hit.length), f: it.f.slice(hit.length) });
      } else out.push(it);
    }
    return out;
  }

  _connectives() {
    const list = [];
    for (const g of this.active) {
      for (const ph of g.seq) list.push({ ph, type: 'seq', order: g.order });
      for (const ph of g.and) list.push({ ph, type: 'and', order: g.order });
    }
    return list;
  }

  _longestConn(items, i, connAll) {
    let best = null;
    for (const c of connAll) if (phraseAt(items, i, c.ph) && (!best || c.ph.length > best.ph.length || (c.ph.length === best.ph.length && c.type === 'seq' && best.type !== 'seq'))) best = c;
    return best;
  }

  _scanClause(text, items, start, index, final, ctx, connAll) {
    const n = items.length;
    const mk = (a, b, next, closed, lc, extra = {}) => this._clause(text, items, a, b, next, closed, lc, ctx, extra);
    // a referential correction ("no, I mean the other one") at the start of a clause: a tail that also retracts (7.3)
    if (!this.cfg.stream) return mk(start, n, n, false, null);
    const rf = this.active.reduce((m, g) => Math.max(m, longestAt(items, start, g.refer)), 0);
    if (rf) return mk(start, n, n, false, { k: 'refer' });
    // a retract word at the start of a clause, followed at once by a new command: "no wait open mail" (7.2)
    const rt = this.active.reduce((m, g) => Math.max(m, longestAt(items, start, g.retract)), 0);
    if (rt && start + rt < n && !items[start + rt].mark && !this._longestConn(items, start + rt, connAll)) {
      const probe = this._scanClause(text, items, start + rt, index + 1, final, { ...ctx }, connAll);
      if (probe.role === 'local') return mk(start, start + rt, start + rt, true, { k: 'retract' });
    }
    const limited = !this.cfg.stream || index >= MAX_CLAUSES - 1;
    if (!limited) {
      for (let p = start + 1; p <= n; p++) {
        const cands = this._candidates(items, start, p, final, connAll);
        for (const cand of cands) {
          if (cand.at >= 0 && items[cand.at] && items[cand.at].s >= MAX_UTTERANCE_CHARS) continue;
          const keepMem = ctx.mem; const keepLast = ctx.last;
          const left = this._span(text, items, start, p);
          const lc = this._classify(left, ctx);
          if (!lc) { ctx.mem = keepMem; ctx.last = keepLast; continue; }
          if (lc.k === 'local' && (lc.kind === 'type' || lc.slot)) { ctx.mem = keepMem; ctx.last = keepLast; return mk(start, n, n, false, null, { whole: true }); }
          if (cand.type === 'and' || cand.type === 'seq') {
            if (this._appWindow(items, cand)) { ctx.mem = keepMem; ctx.last = keepLast; continue; } // rule 3
          }
          if (cand.order === 'ov' && (cand.type === 'and' || cand.type === 'verbend') && this._typeFinalAhead(items, cand.next)) { ctx.mem = keepMem; ctx.last = keepLast; continue; }
          let closed = true;
          if (cand.type === 'and' && cand.order === 'vo') {
            const right = items[cand.next];
            if (!right) { if (!final) { closed = false; } } // pending: closes nothing yet
            else if (!final && !this._isStarter(right.f)) { ctx.mem = keepMem; ctx.last = keepLast; continue; } // rule 4
          }
          if (!closed) return mk(start, p, n, false, lc, { pending: true, lcDone: true });
          // a connective that is also the first word of a command ("再来一次", Hindi "और") starts the next clause instead of being dropped
          const next = (cand.type === 'seq' || cand.type === 'and') && this._connIsCommand(text, items, cand.at, index + 1, final, ctx, connAll) ? cand.at : cand.next;
          return mk(start, p, next, true, lc, { lcDone: true });
        }
      }
    }
    return mk(start, n, n, false, null, { whole: true });
  }

  /** True when the clause that starts at the connective itself is a command (the connective is also an instant word). */
  _connIsCommand(text, items, at, index, final, ctx, connAll) {
    if (!this._isInstantWord(items[at].f)) return false;
    const probe = this._scanClause(text, items, at, index, final, { mem: ctx.mem, last: ctx.last }, connAll.filter((c) => c.ph.length && !phraseAt(items, at, c.ph)));
    return probe.role === 'local';
  }

  _isInstantWord(f) { return this.active.some((g) => g.instantWords.has(f)); }

  _isStarter(f) { return this.active.some((g) => g.starters.has(f) || g.instantWords.has(f)); }

  _typeFinalAhead(items, from) {
    const fs = items.slice(from).filter((x) => !x.mark);
    if (!fs.length) return false;
    return this.active.some((g) => g.inst.typeFinal.some((p) => endsWithPhrase(fs, fs.length, phraseOf(p).length ? phraseOf(p) : [p])));
  }

  /** Candidates at the gap before item p (leftEnd = p), in the order the spec lists them. */
  _candidates(items, start, p, final, connAll) {
    const n = items.length;
    const out = [];
    // a converb or a clause-final verb phrase ends at item p - 1 (verb-last languages)
    for (const g of this.active) {
      for (const ph of g.converb) if (endsWithPhrase(items, p, ph) && p - ph.length >= start && p < n && !this._negAhead(items, p)) out.push({ type: 'converb', leftEnd: p, next: p, at: p - 1, order: g.order });
      if (g.order === 'ov' && p < n && !items[p].mark) {
        for (const ph of g.finals) {
          if (endsWithPhrase(items, p, ph) && p - ph.length >= start) {
            // the longest match: a longer verb phrase that starts at the same place and runs on through the next items is not ended here
            if (g.finals.some((p2) => p2.length > ph.length && phraseAt(items, p - ph.length, p2))) continue;
            const rest = items.slice(p).filter((x) => !x.mark).map((x) => x.f);
            const polite = g.politeEnd.some((pp) => pp.length === rest.length && pp.every((w, k) => rest[k] === w));
            if (!polite && !this._negAhead(items, p)) { out.push({ type: 'verbend', leftEnd: p, next: p, at: p - 1, order: g.order }); break; }
          }
        }
      }
    }
    if (p < n) {
      const it = items[p];
      if (it.mark) out.push({ type: 'mark', leftEnd: p, next: p + 1, at: p, order: 'vo' });
      else if (it.conj) out.push({ type: 'prefix', leftEnd: p, next: p + 1, at: p, order: 'vo' });
      else {
        const c = this._longestConn(items, p, connAll);
        if (c) out.push({ type: c.type, leftEnd: p, next: p + c.ph.length, at: p, len: c.ph.length, order: c.order });
      }
    }
    return out.map((c) => ({ ...c, leftEnd: p }));
  }

  /**
   * Verb-last languages put the negation after the verb ("स्क्रॉल मत करो", "スクロールしないで"): a cut after the verb would leave the
   * negation in the next clause and the command in front of it would run. So no verb-end or converb cut is made while a negation stands
   * in the text that follows, up to the next mark or connective. (A rule added to 4.4: the stricter reading of rule 3.)
   */
  _negAhead(items, from) {
    const connAll = this._connectives();
    for (let i = from; i < items.length; i++) {
      if (items[i].mark || this._longestConn(items, i, connAll)) return false;
      if (this.active.some((g) => g.neg.some((ph) => phraseAt(items, i, ph)))) return true;
    }
    return false;
  }

  /** Rule 3: a permitted app whose name contains the window around a connective is not cut at it. */
  _appWindow(items, cand) {
    const a = Math.max(0, cand.at - 1);
    const b = Math.min(items.length, cand.next + 1);
    const win = items.slice(a, b).filter((x) => !x.mark).map((x) => x.f);
    if (win.length < 2) return false;
    return this.apps.some((app) => app.permitted && app.phrases.some((ph) => containsPhrase(ph, win)));
  }

  _span(text, items, a, b) { return text.slice(items[a].s, items[b - 1].e).trim(); }

  _clause(text, items, a, b, next, closed, lc, ctx, extra) {
    const s = items[a].s;
    const e = items[b - 1].e;
    const raw = text.slice(s, e).trim();
    const c = { a, b, s, e: s + raw.length, text: raw, f: items.slice(a, b).filter((x) => !x.mark).map((x) => x.f).join(' '), next, closed, pending: !!extra.pending, kind: null, role: 'tail', tier: 'none', line: null };
    if (!lc) lc = this._classify(raw, ctx);
    if (lc && lc.k === 'refer') { c.kind = 'refer'; c.role = 'tail'; return c; }
    if (!lc) return c;
    if (lc.k === 'control') { c.kind = 'control'; c.role = 'skip'; c.ctl = lc.c; return c; }
    if (lc.k === 'retract') { c.kind = 'retract'; c.role = 'skip'; return c; }
    // local
    c.kind = lc.kind; c.role = 'local'; c.line = lc.line; c.tier = lc.tier; c.inv = lc.inv;
    if (lc.slot) c.slot = true;
    this.kindsSeen.add(lc.kind);
    return c;
  }
  // ----------------------------------------------------------------------------------------------------------------------------
  // the classifier (4.3). null | {k:'control',c} | {k:'retract'} | {k:'local', kind, line, tier, inv, slot}

  _classify(span, ctx) {
    const raw = String(span).trim();
    if (!raw) return null;
    // 1. stop and cancel
    const ctl = parseControl(raw, this.active);
    if (ctl) return { k: 'control', c: ctl };
    // 2. corrections: the whole span, after the polite words
    const toks = cleanTokens(raw);
    for (const g of this.active) {
      const bare = dropFill(toks, g.control.fill);
      const eq = (ph) => (g.nospace ? ph.join('') === bare.join('') : ph.join(' ') === bare.join(' '));
      if (g.retract.some(eq)) return { k: 'retract' };
      if (g.undo.some(eq)) return this._undo(ctx);
    }
    const items = tokenize(fold(raw)).filter((x) => !x.mark).map((x) => x.f);
    // 3. negation: nothing local
    if (this.active.some((g) => g.neg.some((ph) => containsPhrase(items, ph)))) return null;
    const f = fold(raw);
    // 4. numbers (platform hook; the PWA has none)
    const num = this.world.numbers ? this.world.numbers(f) : null;
    if (num) return this._local(num.kind, num.line, ctx, { inv: num.inv });
    // 7. device phrases (R13; platform hook): asked before the instant matcher
    const dev = this.world.device ? this.world.device(f) : null;
    if (dev) return this._local('device', dev.line, ctx, { slot: dev.slot === true });
    // 5. the instant matcher (a peek: the memory of the last scroll is the one threaded through this segmentation)
    const keep = this.matcher.lastScroll;
    this.matcher.lastScroll = ctx.mem;
    const r = this.matcher._run(raw, this.screen, { langs: this.langs });
    const after = this.matcher.lastScroll;
    this.matcher.lastScroll = keep;
    if (r) {
      const line = r.out.replace(/\n$/, '');
      const lc = this._local(r.kind, line, ctx, {});
      if (lc && ['scroll', 'page', 'again'].includes(r.kind)) ctx.mem = after;
      return lc;
    }
    // 6. two-part verbs (German "mach X auf")
    return this._frame(raw, items, ctx);
  }

  _local(kind, line, ctx, extra) {
    if (this.caps && !this.caps.has(kind)) return null;
    const tier = tierOf(kind);
    ctx.last = { kind, line, inv: extra.inv || null, at: this.t, app: this.app };
    return { k: 'local', kind, line, tier, ...extra };
  }

  _frame(raw, fs, ctx) {
    for (const g of this.active) {
      for (const fr of g.frames) {
        if (fs.length < fr.first.length + fr.last.length) continue;
        if (!fr.first.every((w, k) => fs[k] === w)) continue;
        if (!fr.last.every((w, k) => fs[fs.length - fr.last.length + k] === w)) continue;
        const mid = fs.slice(fr.first.length, fs.length - fr.last.length);
        if (fr.kind === 'open') {
          if (!mid.length || mid.some((w) => g.tasky.has(w))) continue;
          const toks = tokenize(raw).filter((x) => !x.mark);
          let a = fr.first.length;
          const b = toks.length - fr.last.length;
          if (b - a > 1 && g.articles.has(toks[a].f)) a++;
          if (b - a < 1) continue;
          const name = raw.slice(toks[a].s, toks[b - 1].e).trim();
          if (!/^[\p{L}\p{M}\p{N} .'&+-]{1,40}$/u.test(name)) continue;
          return this._local('open', `open "${name.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`, ctx, {});
        }
        if ((fr.kind === 'back' || fr.kind === 'home') && mid.every((w) => g.frameFill.has(w)) && mid.length <= 2) {
          return this._local(fr.kind, fr.kind === 'back' ? 'press back' : 'press home', ctx, {});
        }
      }
    }
    return null;
  }

  /** "undo" (7.4): local only for the last streamed or instant action of this session, in the window, in the same app. */
  _undo(ctx) {
    const l = ctx.last;
    if (!l || this.t - l.at > UNDO_WINDOW_MS || l.app !== this.app) return null;
    if (['scroll', 'page', 'again'].includes(l.kind)) {
      const m = /^scroll (-?\d+) (-?\d+) 0 (-?\d+)$/.exec(l.line);
      if (!m) return null;
      return this._local('undo', `scroll ${m[1]} ${m[2]} 0 ${-Number(m[3])}`, ctx, { inv: null, sourceKind: l.kind });
    }
    if (l.kind === 'numbers' && l.inv) return this._local('undo', l.inv, ctx, {});
    if (['open', 'back', 'home', 'clear'].includes(l.kind)) { // "I can't undo that. Say back or home.": a local answer, never early
      const lc = this._local('undo', 'undo-none', ctx, {});
      if (lc) lc.tier = 'none';
      return lc;
    }
    return null; // a tap, a type or a model run: not local
  }
}

/** Test and tool entry: segmentation without a stream (a fresh one, the final transcript). */
export function segmentFinal(text, opts = {}) {
  const cs = new ClauseStream(opts);
  cs.t = opts.t ?? 0;
  return cs._segment(String(text ?? '').trim(), { final: true });
}
