// The web driver of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md 3, 5 to 8; phases VW1 and VW2).
//
// ClauseStream (js/stream.js) is pure: timed recogniser events in, timed events out. This file turns its events into the calls the page
// already has, through the one door that exists (the page's run(), which is today's path with the gate, the confirmation and the
// practice phone) and feeds the results back. It holds no Surface, no Hands, no gate and no provider: everything it can do is a function
// the page hands it. It starts nothing a typed sentence could not start (R6): a clause that is not in the allowlist is not run before
// the final, a clause the gate would confirm or refuse is deferred to the final, and the tail is today's run().
//
// Web specifics (the other two platforms have their own drivers):
//  - the recognition is one-shot, as today: when the utterance ends (the recogniser's final, or the stream's own StableText) the page
//    cancels the recognition and the microphone goes idle (R10). The stream goes on draining what is left of that utterance.
//  - the tail task is the raw span of the final transcript from the tail's first word to its last (R11: the person's own words). The
//    clauses before it already ran through the local path, so the planner is not asked to do them again (the Android prelude exists for
//    the same reason; here the span makes it unnecessary).
//  - the caption is app chrome, never persisted and never logged (R8); it is built from the stream's own state.

import { ClauseStream, segmentFinal, TICK_MS } from './stream.js';

export const CAPTION_CLEAR_MS = 1500; // rule: the caption goes 1.5 s after the utterance ends
export const IDLE_GRACE_MS = 400; // after the microphone went idle the page waits this long for the engine's own final
/** What the practice phone's instant matcher can do (js/instant.js). `open` is tier B: only with `earlyOpen`, and only for a permitted app. */
export const WEB_CAPS = Object.freeze(['scroll', 'page', 'again', 'clear', 'open']);

const STATE_KEYS = { LISTENING: 'voice.state.listening', HEARING: 'voice.state.hearing', ACTING: 'voice.state.acting', THINKING: 'voice.state.thinking', CONFIRM: 'voice.state.confirm', SPEAKING: 'voice.state.listening', PAUSED: 'ui.status.paused' };

/**
 * The model the caption is drawn from: the state of section 8 and the text of the utterance cut into its clauses, each with a status.
 * Pure: a function of the stream and a few facts. `parts[i].status`: gap (a connective or mark), judged (the clause being heard), tail,
 * waiting, running, done, failed, struck (retracted or cancelled).
 */
export function captionModel(stream, extra = {}) {
  const u = extra.utt ?? stream.utt;
  const seg = u && u.seg;
  const state = stream.state;
  const model = { state, key: STATE_KEYS[state] ?? null, text: '', parts: [], note: extra.note || '', thinking: '' };
  if (!seg || !u.text) return model;
  const text = seg.text;
  model.text = text;
  const kill = typeof stream._killIndex === 'function' ? stream._killIndex(seg.clauses) : -1;
  const cancelled = extra.cancelled || new Set();
  let at = 0;
  const last = seg.clauses.length - 1;
  seg.clauses.forEach((c, i) => {
    if (c.s > at) model.parts.push({ text: text.slice(at, c.s), status: 'gap' });
    const entry = u.ledger.find((e) => e.pos === i);
    let status;
    if (c.role === 'skip' || i < kill || i < u.fence || cancelled.has(i + 1)) status = 'struck';
    else if (entry) status = entry.done === true ? 'done' : entry.done === false ? 'failed' : 'running';
    else if (c.role === 'tail') status = 'tail';
    else if (i === last && !u.ended) status = 'judged';
    else status = 'waiting';
    model.parts.push({ text: c.text, status });
    at = c.e;
    if (c.role === 'tail' && state === 'THINKING') model.thinking = c.text;
  });
  if (at < text.length) model.parts.push({ text: text.slice(at), status: 'gap' });
  return model;
}

/**
 * createStreamDriver(options) -> the driver. Everything the page supplies is a function, so the driver is testable in Node with a fake
 * recogniser and a fake clock (tests/unit/stream-driver.test.mjs).
 *
 *  config()      { stream, earlyOpen, stableMs }  read at the start of every listening session
 *  langs()       language tags, most specific first
 *  world()       { apps: [{ names, permitted, sensitive }], screen }  read at the start of every listening session
 *  app()         the app in front of the practice phone ('home' or an id)
 *  eligible()    true while the page can stream at all (practice phone, Drive mode); false: today's path, nothing here
 *  verdict(text) 'run' | 'defer' | 'none': would the gate let this clause run now, with no question and no model? ('run' only)
 *  run(text, { streamed, append })  the page's run(): resolves to the agent's result, or undefined when nothing ran
 *  stop()        the page's stopAll()
 *  cancel()      answers a pending confirmation "no", else stops a run that is going
 *  hold()        null, or why a run could not start: 'confirm', 'run', 'account'
 *  endRecognition()  voice.cancel(): the recognition of this utterance is retired (R10)
 *  ui            { caption(model|null), tick(), end() }  end(): the session is over (the page clears the transcript it put in the ask box)
 *  clock         { now, setInterval, clearInterval } (tests)
 */
export function createStreamDriver({
  config, langs, world, app = () => '', eligible = () => true, verdict, run, stop, cancel = () => {}, hold = () => null,
  endRecognition = () => {}, ui = {}, clock = {}, caps = WEB_CAPS,
}) {
  const now = clock.now || (() => performance.now());
  const setIv = clock.setInterval || ((fn, ms) => setInterval(fn, ms));
  const setTo = clock.setTimeout || ((fn, ms) => setTimeout(fn, ms));
  const clearTo = clock.clearTimeout || ((h) => clearTimeout(h));
  const clearIv = clock.clearInterval || ((h) => clearInterval(h));
  let cs = null;
  let timer = null;
  let t0 = 0;
  let micOpen = false;
  let idleAt = 0;
  let lastApp = null;
  let lastHold = null;
  let active = false;
  let ran = 0; // clauses of this utterance already run through run(): the first clears the step list, the rest append
  const runningIds = new Set();
  const cancelled = new Set();
  let shown = null; // { utt }: the utterance the caption shows
  let note = '';
  let clearAt = 0;
  let lastModelKey = '';
  let capTimer = null; // the caption of a session that has ended goes 1.5 s later (R8: shown, never kept)
  let lastRec = null; // the recogniser's id of the recognition being heard now
  const retired = new Set(); // ids of recognitions whose utterance ended: R10, whatever they still deliver is dropped

  const tNow = () => Math.max(0, Math.round(now() - t0));
  const cfg = () => { const c = config(); return { stream: c.stream !== false, earlyOpen: c.earlyOpen !== false, stableMs: c.stableMs }; };

  function draw() {
    if (!active || !cs) return;
    const model = captionModel(cs, { utt: shown?.utt, cancelled, note });
    const key = JSON.stringify([model.state, model.parts, model.note]);
    if (key === lastModelKey) return;
    lastModelKey = key;
    try { ui.caption?.(model); } catch { /* the caption is chrome */ }
  }

  function feed(ev) {
    if (!cs) return;
    const events = cs.feed({ ...ev, t: tNow() });
    // the utterance that the caption shows: the open one while it has text, else the one still draining
    const u = cs.utt;
    if (u && u.results > 0 && u.text) shown = { utt: u };
    for (const e of events) handle(e);
    draw();
  }

  function handle(e) {
    switch (e.e) {
      case 'commit': startClause(e); break;
      case 'tail': startTail(e); break;
      case 'control': try { if (e.c === 'stop') stop(); else cancel(); } catch { /* the page's own stop must not break the driver */ } break;
      case 'cancel': for (const id of e.ids || []) cancelled.add(id); break;
      case 'final': if (lastRec !== null) retired.add(lastRec); try { endRecognition(); } catch { /* already ended */ } clearAt = 0; if (e.lowConfidence) note = 'misheard'; break;
      case 'drop': if (e.why === 'busy') note = 'busy'; break;
      case 'revisedAfterRun': note = 'revised'; break;
      case 'state': if (e.s === 'LISTENING' || e.s === 'OFF') { if (!clearAt) clearAt = now() + CAPTION_CLEAR_MS; } else clearAt = 0; break;
      default: break;
    }
  }

  function startClause(e) {
    const partial = e.phase === 'partial';
    if (partial && verdict(e.text) !== 'run') { // 5.2 rule 5: the gate would ask or refuse: nothing happens now; it is judged again at the final
      queueMicrotask(() => feed({ k: 'deferred', id: e.id }));
      return;
    }
    if (partial) { try { ui.tick?.(); } catch { /* haptic is optional */ } }
    runningIds.add(e.id);
    const append = ran++ > 0;
    Promise.resolve().then(() => run(e.text, { streamed: partial, append })).then(
      (r) => finish(e.id, !!r && r.ok !== false && !r.blocked),
      () => finish(e.id, false),
    );
  }

  function startTail(e) {
    // R11: the raw span of the final transcript from the tail's first word to the end. The clauses before it ran locally.
    let span = e.task;
    try {
      const c = cfg();
      const seg = segmentFinal(e.task, { langs: langs(), flavor: 'full', config: c, world: world(), caps: new Set(caps) });
      const tail = seg.clauses.find((x) => x.role === 'tail');
      if (tail && tail.text) span = tail.text;
    } catch { /* the whole transcript is the safe fallback */ }
    runningIds.add('tail');
    const append = ran++ > 0;
    Promise.resolve().then(() => run(span, { streamed: false, append })).then(
      (r) => finish('tail', !!r && r.ok !== false && !r.blocked),
      () => finish('tail', false),
    );
  }

  function finish(id, ok) {
    runningIds.delete(id);
    feed({ k: 'done', id, ok });
  }

  function onTick() {
    if (!cs) return;
    const a = app();
    if (a !== lastApp) { lastApp = a; feed({ k: 'screen', app: a }); }
    const h = hold({ own: runningIds.size > 0 }); // own: a run this driver started is not a reason to hold
    if (h !== lastHold) { lastHold = h; feed(h ? { k: 'hold', on: true, why: h } : { k: 'hold', on: false }); }
    feed({ k: 'tick' });
    if (!micOpen && drained() && now() - idleAt >= IDLE_GRACE_MS) end();
    else if (clearAt && now() >= clearAt && drained() && !micOpen) { shown = null; note = ''; clearAt = 0; lastModelKey = ''; try { ui.caption?.(null); } catch { /* chrome */ } }
  }

  /** Nothing of the last utterance is left to run, and the open one has no text. */
  function drained() {
    if (!cs) return true;
    const u = cs.utt;
    return !cs.drain && !cs.tailRunning && runningIds.size === 0 && !(u && u.results > 0 && !u.ended);
  }

  function end() {
    if (timer != null) { clearIv(timer); timer = null; }
    if (cs) feed({ k: 'stopListening' });
    cs = null;
    active = false;
    shown = null;
    note = '';
    lastModelKey = '';
    clearAt = 0;
    ran = 0;
    cancelled.clear();
    runningIds.clear();
    retired.clear();
    lastRec = null;
    try { ui.end?.(); } catch { /* chrome */ } // the page clears the transcript it showed in the ask box
    // the last caption stays 1.5 s, struck and ticked as it ended, then goes
    if (capTimer != null) clearTo(capTimer);
    capTimer = setTo(() => { capTimer = null; try { ui.caption?.(null); } catch { /* chrome */ } }, CAPTION_CLEAR_MS);
  }

  const driver = {
    /** True while a listening session is being driven. When false the page keeps today's path for everything. */
    get active() { return active; },
    /** A listening session starts (the recogniser is running). Returns false when streaming is not on for this surface or setting. */
    listen() {
      const c = cfg();
      if (!c.stream || !eligible()) return false;
      if (active) { micOpen = true; return true; }
      cs = new ClauseStream({ langs: langs(), flavor: 'full', config: c, world: world(), caps: new Set(caps) });
      if (capTimer != null) { clearTo(capTimer); capTimer = null; }
      t0 = now();
      active = true;
      micOpen = true;
      ran = 0;
      lastApp = null;
      lastHold = null;
      lastModelKey = '';
      cancelled.clear();
      shown = null;
      note = '';
      clearAt = 0;
      feed({ k: 'listen' });
      timer = setIv(onTick, TICK_MS);
      return true;
    },
    /** A partial result of the recogniser. */
    partial(text, info = {}) {
      if (!active) return;
      if (info.rec !== undefined) { if (retired.has(info.rec)) return; lastRec = info.rec; }
      feed({ k: 'partial', text, ...(info.finalPrefix ? { finalPrefix: info.finalPrefix } : {}) });
    },
    /** The recogniser's own final (its recognition ended with this text). */
    final(text, info = {}) {
      if (!active) return false;
      if (info.rec !== undefined) { if (retired.has(info.rec)) return true; lastRec = info.rec; }
      feed({ k: 'final', text, ...(typeof info.conf === 'number' ? { conf: info.conf } : {}) });
      return true;
    },
    /** The microphone went idle (the recognition ended or was cancelled). The stream finishes what is left before it lets go. */
    idle() {
      if (!active) return;
      micOpen = false;
      idleAt = now();
    },
    touch() { if (active) feed({ k: 'touch' }); },
    /** The page's Stop: everything of this utterance is dropped at once. */
    halt() { if (active) { feed({ k: 'touch' }); end(); } },
    /** For tests and the page: the live model of the caption. */
    model() { return cs ? captionModel(cs, { utt: shown?.utt, cancelled, note }) : null; },
    tick: onTick,
  };
  return driver;
}
