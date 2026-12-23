// The harness of the real-time voice fixtures (shared/fixtures/voice/README.md). It drives js/stream.js (ClauseStream) with the trace of a
// case and the fake world, and returns the events. The Kotlin and Swift harnesses do the same with their own ports.
//
//   runCase(c, worldFile)  ->  { out, needs }
//
// Rules (the README repeats them; all three platforms use them):
//   1. The clock is the trace's. A tick every 50 ms from the first event to 1000 ms after the last. At equal times: feedback of the
//      fake world first, then the inputs in their order, then the tick.
//   2. The fake world answers a `commit` by itself: `done` after the duration of its kind (world.durations), at once `deferred` when the
//      case says the gate would confirm or refuse a streamed clause, `done` with ok false when the case says it fails. A `tail` is answered
//      with `done` only when the case sets `tailMs`.

import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
const js = (rel) => import(pathToFileURL(path.join(ROOT, rel)).href);

let loaded = null;
/** Registers the 14 instant grammars and the 14 stream grammars (what loadGrammars / loadStreamGrammars do in the browser). */
export async function loadAll() {
  if (loaded) return loaded;
  const inst = await js('js/instant.js');
  const stream = await js('js/stream.js');
  const tn = await js('js/textnorm.js');
  const langs = (await readdir(path.join(ROOT, 'js/stream-grammar'))).filter((f) => f.endsWith('.js')).map((f) => f.replace(/\.js$/, '')).sort();
  for (const l of langs) {
    const ig = (await js(`js/instant-grammar/${l}.js`)).default;
    const sg = (await js(`js/stream-grammar/${l}.js`)).default;
    inst.addGrammar(ig);
    stream.addStreamGrammar(sg, ig);
  }
  loaded = { ...stream, fold: tn.fold, langs };
  return loaded;
}

export async function readWorld() {
  return JSON.parse(await readFile(path.join(ROOT, 'shared/fixtures/voice/world.json'), 'utf8'));
}

/** The fake NumberCommands and DeviceMatcher of the world file (platform hooks of ClauseStream), on the folded span. */
export function worldHooks(world, fold) {
  const n = world.numbers;
  const numbers = (f) => {
    if (f === fold(n.show)) return { kind: 'numbers', line: n.showLine, inv: n.hideLine };
    if (f === fold(n.hide)) return { kind: 'numbers', line: n.hideLine, inv: n.showLine };
    const m = new RegExp(`^${fold(n.click)} (\\d{1,3})$`, 'u').exec(f);
    if (m) return { kind: 'click', line: n.clickLine.replace('{n}', m[1]) };
    return null;
  };
  const dev = world.device.map((d) => ({ ...d, f: fold(d.phrase) }));
  const device = (f) => {
    for (const d of dev) {
      if (!d.slot && f === d.f) return { line: d.line, slot: false };
      if (d.slot && f.startsWith(`${d.f} `)) return { line: d.line, slot: true };
    }
    return null;
  };
  return { numbers, device };
}

export function buildStream(c, world, lib) {
  const hooks = worldHooks(world, lib.fold);
  return new lib.ClauseStream({
    langs: c.langs, flavor: c.flavor, config: c.config,
    world: { screen: world.screen, apps: world.apps, numbers: hooks.numbers, device: hooks.device },
  });
}

export async function runCase(c, world, lib, opts = {}) {
  const cs = buildStream(c, world, lib);
  const dur = { ...world.durations, ...(c.world?.durations || {}) };
  const verdicts = c.world?.verdicts || {};
  const tailMs = c.world?.tailMs ?? null;
  const inputs = c.in.map((ev, i) => ({ t: ev.t, o: 1, i, ev }));
  const t0 = inputs.length ? inputs[0].t : 0;
  const tEnd = (inputs.length ? Math.max(...inputs.map((x) => x.t)) : 0) + (opts.tickTail ?? 1000);
  const feedback = []; // { t, o: 0, i, ev }
  let seq = 0;
  let nextTick = t0;
  const out = [];
  const take = () => {
    // the earliest of: feedback, input, tick (in that order at equal times)
    let best = null;
    const pick = (x) => { if (!best || x.t < best.t || (x.t === best.t && (x.o < best.o || (x.o === best.o && x.i < best.i)))) best = x; };
    for (const f of feedback) pick(f);
    for (const x of inputs) pick(x);
    if (nextTick <= tEnd) pick({ t: nextTick, o: 2, i: 0, ev: { t: nextTick, k: 'tick' }, tick: true });
    return best;
  };
  for (;;) {
    const x = take();
    if (!x) break;
    if (x.tick) nextTick += 50;
    else if (x.o === 0) feedback.splice(feedback.indexOf(x), 1);
    else inputs.splice(inputs.indexOf(x), 1);
    if (opts.onFeed) opts.onFeed(x.ev, cs, x.o === 1 ? x.i : -1);
    const events = cs.feed(x.ev);
    for (const e of events) {
      out.push(e);
      if (e.e === 'commit') {
        const v = verdicts[e.id];
        const d = dur[e.kind] ?? dur.default;
        if ((v === 'confirm' || v === 'refuse') && e.phase === 'partial') feedback.push({ t: e.t, o: 0, i: seq++, ev: { t: e.t, k: 'deferred', id: e.id } });
        else if (v === 'refuse') feedback.push({ t: e.t, o: 0, i: seq++, ev: { t: e.t, k: 'done', id: e.id, ok: false } });
        else feedback.push({ t: e.t + d, o: 0, i: seq++, ev: { t: e.t + d, k: 'done', id: e.id, ok: v !== 'fail' } });
      }
      if (e.e === 'tail' && tailMs != null) feedback.push({ t: e.t + tailMs, o: 0, i: seq++, ev: { t: e.t + tailMs, k: 'done', id: 'tail', ok: true } });
    }
  }
  return { out, needs: [...cs.kindsSeen].sort() };
}

/** The events a case is checked against by hand-written expectations (the rest is frozen after reading). */
export const SALIENT = new Set(['commit', 'tail', 'notUnderstood', 'control', 'cancel', 'drop', 'revisedAfterRun', 'deferred']);
