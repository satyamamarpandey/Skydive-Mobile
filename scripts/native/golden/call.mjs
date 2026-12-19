// One deterministic call, as the recorder and the synthesised corpora both make it (docs/NATIVE-APPS-SPEC.md 2.5).
// The clock is pinned while the function runs; if it reads the clock the pinned time goes in the case.
// The function is run twice (second time on a structured clone): different results mean it is not deterministic.

import { canon, caseHash, NotPlain } from './canon.mjs';

export const PINNED_NOW = 1_700_000_000_000;

const RealDate = globalThis.Date;
let clockReads = 0;
export function pinClock() {
  clockReads = 0;
  globalThis.Date = new Proxy(RealDate, {
    construct(target, args) {
      if (args.length === 0) { clockReads++; return new target(PINNED_NOW); }
      return new target(...args);
    },
    apply(target) { clockReads++; return new target(PINNED_NOW).toString(); },
    get(target, key) {
      if (key === 'now') return () => { clockReads++; return PINNED_NOW; };
      const v = Reflect.get(target, key, target);
      return typeof v === 'function' ? v.bind(target) : v;
    },
  });
}
export const unpinClock = () => { globalThis.Date = RealDate; };
export const readsClock = () => clockReads;

// A value that carries the real wall-clock time (a timestamp a test made with new Date()) differs on every run.
const DAY = 86_400_000;
const ISO = /\b(20\d\d-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z)\b/g;
export function hasWallClock(c, now = RealDate.now()) {
  if (typeof c === 'number') return Math.abs(c - now) < 2 * DAY;
  if (typeof c === 'string') {
    for (const m of c.matchAll(ISO)) if (Math.abs(RealDate.parse(m[1]) - now) < 2 * DAY) return true;
    return false;
  }
  if (Array.isArray(c)) return c.some((x) => hasWallClock(x, now));
  if (c && typeof c === 'object') return Object.values(c).some((x) => hasWallClock(x, now));
  return false;
}

const attempt = (fn, self, args) => {
  try { return { ok: true, value: fn.apply(self, args) }; } catch (e) { return { ok: false, error: e }; }
};
export const errText = (e) => String(e && e.message !== undefined ? e.message : e);

/**
 * Runs fn(...args) once for real and once more on a clone. Returns {outcome, line, skip}: `outcome` is what the caller
 * must give back to its own caller; `line` is the golden case or undefined; `skip` is the reason it was not recorded.
 */
export function evaluate(m, f, fn, self, args) {
  let a;
  try { a = canon(args); } catch (e) {
    return { outcome: attempt(fn, self, args), skip: e instanceof NotPlain ? `argument:${e.what}` : 'argument' };
  }
  if (hasWallClock(a)) return { outcome: attempt(fn, self, args), skip: 'wall-clock' };
  let clone;
  try { clone = structuredClone(args); } catch { return { outcome: attempt(fn, self, args), skip: 'argument:clone' }; }
  pinClock();
  let first; let second; let reads;
  try {
    first = attempt(fn, self, args);
    reads = clockReads;
    second = attempt(fn, self, clone);
  } finally { unpinClock(); }
  const res = { outcome: first };
  let line;
  try {
    if (first.ok) {
      if (first.value && typeof first.value.then === 'function') { res.skip = 'async'; return res; }
      if (!second.ok) { res.skip = 'nondeterministic'; return res; }
      const r = canon(first.value);
      if (JSON.stringify(r) !== JSON.stringify(canon(second.value))) { res.skip = 'nondeterministic'; return res; }
      line = { m, f, a, r };
    } else {
      // An engine error ("Cannot read properties of ...") is JavaScript's own message, not behaviour to port.
      if (first.error instanceof TypeError || first.error instanceof ReferenceError || first.error instanceof RangeError || first.error instanceof SyntaxError) { res.skip = 'engine-error'; return res; }
      if (second.ok || errText(first.error) !== errText(second.error)) { res.skip = 'nondeterministic'; return res; }
      line = { m, f, a, x: errText(first.error) };
    }
  } catch (e) {
    res.skip = e instanceof NotPlain ? `result:${e.what}` : 'result';
    return res;
  }
  if (reads > 0) line.now = PINNED_NOW;
  line.h = caseHash(m, f, a, line.now ?? '');
  res.line = line;
  return res;
}
