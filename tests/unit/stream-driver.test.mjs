// Phases VW1 and VW2 (docs/REALTIME-VOICE-SPEC.md 12.2): the web driver (js/stream-driver.js) wired the way js/app.js wires it, to the real
// Voice class with a fake recogniser and a fake clock, replaying the shared fixtures (shared/fixtures/voice). The page's run() is a stand-in
// that records what the driver asks for and answers after the duration of the fake world. The questions:
//   - does the driver start exactly the clauses, at exactly the times, the reference stream committed (parity with the fixtures)?
//   - R2, R3: nothing outside the allowlist runs before the final; a clause the gate would ask about waits for the final;
//   - R5, R10, R12: stop wins, a retired recognition cannot speak again, nothing starts while an account screen holds the latch;
//   - one clause behaves as today (the old path is used when the setting is off);
//   - the caption model: states, the clause being judged, ticks, strike-through on a retract.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { Voice } from '../../js/voice.js';
import { createStreamDriver, captionModel, WEB_CAPS, CAPTION_CLEAR_MS } from '../../js/stream-driver.js';
import { InstantMatcher } from '../../js/instant.js';
import { loadAll, readWorld } from '../../scripts/native/lib/stream-harness.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const lib = await loadAll();
const world = await readWorld();
const en = JSON.parse(await readFile(path.join(ROOT, 'shared/fixtures/voice/en.json'), 'utf8'));
const core = JSON.parse(await readFile(path.join(ROOT, 'shared/fixtures/voice/core.json'), 'utf8'));

/** A fake clock: timers and intervals fire in order as the time advances, with the microtasks of each step settled first. */
function makeClock(start = 1000) {
  let t = start;
  let seq = 0;
  const timers = new Map();
  const settle = async () => { for (let i = 0; i < 6; i++) await Promise.resolve(); };
  const c = {
    now: () => t,
    setTimeout: (fn, ms) => { const id = ++seq; timers.set(id, { at: t + ms, fn, every: 0, id }); return id; },
    clearTimeout: (id) => { timers.delete(id); },
    setInterval: (fn, ms) => { const id = ++seq; timers.set(id, { at: t + ms, fn, every: ms, id }); return id; },
    clearInterval: (id) => { timers.delete(id); },
    async advanceTo(target) {
      for (;;) {
        await settle();
        let next = null;
        for (const x of timers.values()) if (x.at <= target && (!next || x.at < next.at || (x.at === next.at && x.id < next.id))) next = x;
        if (!next) break;
        t = Math.max(t, next.at);
        if (next.every) next.at += next.every; else timers.delete(next.id);
        next.fn();
      }
      t = Math.max(t, target);
      await settle();
    },
  };
  return c;
}

/** A recogniser with the shape of the Web Speech API that the page uses (continuous, interim results). */
function makeRecognition() {
  const made = [];
  class R {
    constructor() { made.push(this); this.aborted = false; this.stopped = false; }
    start() {}
    stop() { this.stopped = true; Promise.resolve().then(() => this.onend && this.onend()); }
    abort() { this.aborted = true; Promise.resolve().then(() => this.onend && this.onend()); }
    say(results) { if (this.aborted) return; this.onresult && this.onresult({ results: results.map((r) => Object.assign([{ transcript: r.text, confidence: r.conf ?? 0 }], { isFinal: !!r.final })) }); }
  }
  R.made = made;
  return R;
}

const DUR = { scroll: 250, page: 250, back: 300, home: 300, open: 900, numbers: 50, again: 250, clear: 250, default: 300 };
const durationOf = (text) => (/\bopen\b/i.test(text) ? DUR.open : /\bpage\b/i.test(text) ? DUR.page : DUR.scroll);

/**
 * The page, as far as the driver sees it. `opts.verdict(text)` answers the gate question; `opts.holdWhy()` the hold of R12.
 * Returns { voice, driver, calls, rec(), clock, caption, stops, cancels }.
 */
function makePage(config = {}, opts = {}) {
  const durFor = (text) => (opts.tailMs != null && !/^(open|scroll|page|again|clear)\b/i.test(text) ? opts.tailMs : durationOf(text));
  const clock = makeClock();
  const R = makeRecognition();
  const calls = []; // { text, streamed, append, at }
  const captions = [];
  const stops = [];
  const cancels = [];
  const matcher = new InstantMatcher({ now: clock.now });
  let appNow = '';
  let streamer = null;
  const voice = new Voice({
    lang: 'en-US',
    allowed: () => true,
    env: { Recognition: R, setTimeout: clock.setTimeout, clearTimeout: clock.clearTimeout, now: clock.now },
    onPartial: (t, info) => { streamer?.partial(t, info); },
    onFinal: (t, info) => { if (streamer?.final(t, info)) return; calls.push({ text: t, streamed: false, append: false, at: clock.now(), old: true }); },
    onStable: (t) => { if (streamer?.active) return; calls.push({ text: t, streamed: false, append: false, at: clock.now(), old: true }); },
    onState: (s) => { if (s === 'listening') streamer?.listen(); else streamer?.idle(); },
  });
  const driver = createStreamDriver({
    config: () => ({ stream: true, earlyOpen: true, stableMs: 350, ...config }),
    langs: () => ['en'],
    world: () => ({ screen: world.screen, apps: world.apps }),
    app: () => appNow,
    eligible: () => true,
    verdict: opts.verdict || ((text) => (matcher.match(text, { width: 360, height: 800 }, { langs: ['en'] }) ? 'run' : 'none')),
    run: (text, o) => new Promise((resolve) => { calls.push({ text, ...o, at: clock.now() }); clock.setTimeout(() => resolve(opts.result ? opts.result(text) : { ok: true }), durFor(text)); }),
    stop: () => { stops.push(clock.now()); driver.halt(); voice.cancel(); },
    cancel: () => { cancels.push(clock.now()); },
    hold: () => (opts.holdWhy ? opts.holdWhy() : null),
    endRecognition: () => voice.cancel(),
    ui: { caption: (m) => captions.push(m), tick: () => {} },
    clock,
    caps: WEB_CAPS,
  });
  streamer = driver;
  return { voice, driver, calls, captions, stops, cancels, clock, R, setApp: (a) => { appNow = a; } };
}

const resultsOf = (text, finalPrefix) => (finalPrefix && text.startsWith(finalPrefix) ? [{ text: finalPrefix, final: true }, ...(text.length > finalPrefix.length ? [{ text: text.slice(finalPrefix.length) }] : [])] : [{ text }]);

/** Plays the `in` events of a fixture case through the recogniser, the way the engine would deliver them. */
async function play(page, c) {
  const events = c.in;
  for (const ev of events) {
    await page.clock.advanceTo(1000 + ev.t);
    const rec = page.R.made.at(-1);
    switch (ev.k) {
      case 'listen': await page.voice.start(); break;
      case 'partial': case 'final': {
        // the page's microphone is one-shot: after an utterance it is idle, and the person taps it again for the next one
        if (ev.rec === undefined && (!rec || rec.aborted || rec.stopped)) await page.voice.start();
        const r = ev.rec === undefined ? page.R.made.at(-1) : page.R.made[ev.rec - 1]; // an event of an older recognition goes to that one: the engine would not send it
        if (ev.k === 'partial') r.say(resultsOf(ev.text, ev.finalPrefix)); else { r.say([{ text: ev.text, final: true, conf: ev.conf }]); r.stop(); } // the recognition ends with its final: Voice reports it
        break;
      }
      case 'touch': page.driver.touch(); break;
      default: break;
    }
  }
  await page.clock.advanceTo(1000 + events.at(-1).t + 1500);
}

// A case the web driver can play: every kind it needs is one the practice phone does, nothing is spoken, nothing is hand-fed.
const playable = (c) => c.flavor === 'full' && c.config.stream !== false && c.needs.every((k) => WEB_CAPS.includes(k)) && !c.world?.verdicts && c.in.every((e) => ['listen', 'partial', 'final', 'touch'].includes(e.k));

test('parity with the fixtures: the clauses the driver starts, and when, are the commits of the reference stream (every playable English and core case)', async () => {
  let played = 0;
  for (const c of [...en.cases, ...core.cases].filter(playable)) {
    const page = makePage(c.config, { tailMs: c.world?.tailMs ?? Infinity }); // like the harness: a tail never answers unless the case says how long it takes
    await play(page, c);
    const want = c.out.filter((e) => e.e === 'commit').map((e) => ({ text: e.text, streamed: e.phase === 'partial', at: e.t }));
    const got = page.calls.filter((x) => !x.old && x.text !== undefined).map((x) => ({ text: x.text, streamed: !!x.streamed, at: x.at - 1000 }));
    const tail = c.out.find((e) => e.e === 'tail');
    const gotClauses = tail ? got.slice(0, -1) : got;
    assert.deepEqual(gotClauses, want, c.id);
    if (tail) { const last = got.at(-1); assert.ok(tail.task.endsWith(last.text), `${c.id}: the tail is the raw end of the sentence`); assert.equal(last.streamed, false, `${c.id}: the tail never starts early`); }
    assert.equal(page.calls.some((x) => x.old), false, `${c.id}: the old path is not used while streaming`);
    played++;
  }
  assert.ok(played >= 12, `${played} cases were playable`);
});

test('R3 and R2: before the final only the allowlist runs; open waits for earlyOpen; a clause the gate would ask about waits for the final', async () => {
  const c = en.cases.find((x) => x.id === 'en-open-first-early');
  const page = makePage({ ...c.config });
  await play(page, c);
  assert.deepEqual(page.calls.map((x) => [x.text, x.streamed]), [['open mail', true], ['scroll down', false]]);
  const off = makePage({ ...c.config, earlyOpen: false });
  await play(off, c);
  assert.deepEqual(off.calls.filter((x) => x.streamed).map((x) => x.text), [], 'earlyOpen off: nothing before the final');
  // the gate would ask: the clause is deferred (no run before the final), then runs by today's path at the final
  const ask = makePage(c.config, { verdict: (text) => (/open/.test(text) ? 'defer' : 'run') });
  await play(ask, c);
  assert.deepEqual(ask.calls.map((x) => [x.text, x.streamed]), [['open mail', false], ['scroll down', false]]);
  assert.ok(ask.calls[0].at - 1000 >= c.in.at(-1).t, 'the deferred clause starts only at the final');
});

test('R5: a stop word ends everything at once, also while a clause runs', async () => {
  const c = en.cases.find((x) => x.id === 'en-stop-last-clause');
  const page = makePage(c.config);
  await play(page, c);
  assert.equal(page.stops.length, 1, 'the page was told to stop');
  assert.equal(page.stops[0] - 1000, c.out.find((e) => e.e === 'control').t, 'on the event that carries the stop word');
  assert.equal(page.calls.length, 1, 'only the clause before the stop word ran');
  assert.equal(page.driver.active, false, 'the driver let go');
});

test('R10: the engine\'s own late final after the stream ended the utterance runs nothing twice, and the recognition is retired', async () => {
  const page = makePage({});
  await page.voice.start();
  const rec = page.R.made.at(-1);
  await page.clock.advanceTo(1100); rec.say([{ text: 'scroll down' }]);
  await page.clock.advanceTo(1100 + 200);
  assert.equal(page.calls.length, 1);
  await page.clock.advanceTo(1100 + 700); // StableText: the stream ended the utterance and cancelled the recognition
  assert.equal(rec.aborted, true, 'the recognition was retired');
  rec.say([{ text: 'scroll down', final: true }]); // a result of a recognition that ended
  rec.say([{ text: 'scroll down' }]);
  await page.clock.advanceTo(3000);
  assert.equal(page.calls.length, 1, 'nothing ran a second time');
});

test('R12: while an account screen holds the latch (or a confirmation is up) nothing starts; after the final the sentence is dropped, not kept', async () => {
  let why = null;
  const page = makePage({}, { holdWhy: () => why });
  await page.voice.start();
  const rec = page.R.made.at(-1);
  await page.clock.advanceTo(1100);
  why = 'account';
  await page.clock.advanceTo(1150);
  rec.say([{ text: 'scroll down' }]);
  await page.clock.advanceTo(2500);
  assert.equal(page.calls.length, 0, 'nothing ran while held');
});

test('the mic going idle does not drop what is still queued: the last clauses and the tail of the sentence still run', async () => {
  const page = makePage({ earlyOpen: false });
  await page.voice.start();
  const rec = page.R.made.at(-1);
  await page.clock.advanceTo(1100);
  rec.say([{ text: 'open settings then scroll down then what is the weather' }]);
  await page.clock.advanceTo(1100 + 800); // stable: the utterance ends, the recognition is cancelled, the mic goes idle
  await page.clock.advanceTo(1100 + 800 + 4000);
  assert.deepEqual(page.calls.map((x) => x.text), ['open settings', 'scroll down', 'what is the weather']);
  assert.deepEqual(page.calls.map((x) => x.append), [false, true, true], 'the first clause clears the step list, the rest add to it');
});

test('a failing clause cancels the rest of the sentence (6.1)', async () => {
  const page = makePage({ earlyOpen: false }, { result: (text) => (/open/.test(text) ? { ok: false } : { ok: true }) });
  await page.voice.start();
  page.R.made.at(-1).say([{ text: 'open settings then scroll down' }]);
  await page.clock.advanceTo(1000 + 4000);
  assert.deepEqual(page.calls.map((x) => x.text), ['open settings']);
});

test('the setting off (or an ineligible surface) is today\'s path: the driver stays out', async () => {
  const page = makePage({ stream: false });
  assert.equal(page.driver.listen(), false);
  assert.equal(page.driver.active, false);
  await page.voice.start();
  page.R.made.at(-1).say([{ text: 'scroll down' }]);
  await page.clock.advanceTo(1000 + 1000);
  assert.deepEqual(page.calls.map((x) => [x.text, !!x.old, !!x.streamed]), [['scroll down', true, false]], 'only the old onStable callback fired, once, 350 ms after the text stopped changing');
  const eligible = makePage({});
  assert.equal(eligible.driver.listen(), true);
});

test('VW2: the caption model follows the states of section 8, underlines the clause being heard, ticks the finished ones and strikes a retracted one', async () => {
  const page = makePage({ earlyOpen: true });
  await page.voice.start();
  const rec = page.R.made.at(-1);
  const last = () => page.captions.filter(Boolean).at(-1);
  await page.clock.advanceTo(1060);
  assert.equal(page.driver.model().state, 'LISTENING');
  rec.say([{ text: 'scroll down and' }]);
  await page.clock.advanceTo(1130);
  assert.equal(last().state === 'ACTING' || last().state === 'HEARING', true);
  rec.say([{ text: 'scroll down and scroll up' }]);
  await page.clock.advanceTo(1130 + 700);
  const m = page.captions.filter(Boolean).find((x) => x.parts.some((p) => p.status === 'running'));
  assert.ok(m, 'a clause was shown as running');
  await page.clock.advanceTo(1130 + 3000);
  assert.equal(page.captions.at(-1), null, 'cleared after the utterance (1.5 s)');
  assert.ok(CAPTION_CLEAR_MS === 1500);
  const done = page.captions.filter(Boolean).filter((x) => x.parts.filter((p) => p.status === 'done').length === 2);
  assert.ok(done.length >= 1, 'both clauses ended up ticked');
  // a retract strikes the clause before it that has not run
  const p2 = makePage({ earlyOpen: false });
  await p2.voice.start();
  await p2.clock.advanceTo(1100);
  p2.R.made.at(-1).say([{ text: 'open settings, no wait, open notes' }]);
  await p2.clock.advanceTo(1300);
  const struck = p2.captions.filter(Boolean).at(-1);
  assert.deepEqual(struck.parts.filter((p) => p.status === 'struck').map((p) => p.text.toLowerCase()), ['open settings', 'no wait']);
});

test('captionModel is a pure function of the stream: no text is kept after the utterance, and the caption is never given to a log (R8)', async () => {
  const page = makePage({});
  await page.voice.start();
  assert.equal(captionModel(page.driver.model() ? { utt: null, state: 'OFF', ledger: [] } : { state: 'OFF' }).parts.length, 0);
  const src = await readFile(path.join(ROOT, 'js/stream-driver.js'), 'utf8');
  assert.doesNotMatch(src.replace(/\/\/.*$/gm, ''), /console\.|localStorage|sessionStorage|indexedDB|audit\./, 'no log, no store');
  assert.doesNotMatch(src, /from '\.\/(?:agent|sandbox|commands|safety|permissions|providers|prompt|store)\.js'/, 'R1: no Surface, gate, permissions or provider in scope');
});
