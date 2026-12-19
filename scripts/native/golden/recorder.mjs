// The recorder that the generated shims call (docs/NATIVE-APPS-SPEC.md 2.5). It runs in the test process.
//
// Every wrapped call is:
//   - skipped (and counted) when an argument is not plain data, when the result is not plain data, when it is
//     asynchronous, or when the interface language is not English (so a state-dependent string is never recorded);
//   - run once for real, then once more on a structured clone with the same pinned clock; two different results
//     mean the function is not deterministic and the call is skipped;
//   - written as {m, f, a, r} or {m, f, a, x} when it threw.
// Classes are recorded as sessions: constructor arguments plus the ordered calls and results.

import { writeFileSync } from 'node:fs';
import { canon, caseHash, NotPlain } from './canon.mjs';
import { evaluate, errText, pinClock, unpinClock, readsClock, PINNED_NOW } from './call.mjs';
import * as i18n from '../../../js/i18n.js';

const out = process.env.UPDRAFT_GOLDEN_OUT;
const cases = [];
const sessions = [];
const skipped = {};
const skip = (why) => { skipped[why] = (skipped[why] || 0) + 1; };

const english = () => {
  try { return i18n.locale() === 'en'; } catch { return true; }
};

const attempt = (fn, self, args) => {
  try { return { ok: true, value: fn.apply(self, args) }; } catch (e) { return { ok: false, error: e }; }
};

export function wrapFn(m, f, fn) {
  const wrapped = function (...args) {
    if (!out) return fn.apply(this, args);
    if (!english()) { skip('locale'); return fn.apply(this, args); }
    const { outcome, line, skip: why } = evaluate(m, f, fn, this, args);
    if (line) cases.push(line); else if (why) skip(why);
    if (outcome.ok) return outcome.value;
    throw outcome.error;
  };
  Object.defineProperty(wrapped, 'name', { value: f });
  return wrapped;
}

export function wrapClass(m, f, Real, { methods = [], state = [] } = {}) {
  const methodSet = new Set(methods);
  const proxy = new Proxy(Real, {
    construct(target, args, newTarget) {
      const inst = Reflect.construct(target, args, newTarget === proxy ? target : newTarget);
      if (!out) return inst;
      let a;
      try { a = canon(args); } catch (e) { skip(`session:${e instanceof NotPlain ? e.what : 'argument'}`); return inst; }
      const session = { m, f, a, calls: [], valid: true, inst, state };
      sessions.push(session);
      return new Proxy(inst, {
        get(t, key) {
          const v = Reflect.get(t, key, t);
          if (typeof key !== 'string' || !methodSet.has(key) || typeof v !== 'function') return v;
          return (...margs) => {
            if (!session.valid) return v.apply(t, margs);
            if (!english()) { session.valid = false; skip('session:locale'); return v.apply(t, margs); }
            let ca;
            try { ca = canon(margs); } catch { session.valid = false; skip('session:argument'); return v.apply(t, margs); }
            pinClock();
            let res; let reads;
            try { res = attempt(v, t, margs); reads = readsClock(); } finally { unpinClock(); }
            try {
              const call = { f: key, a: ca };
              if (reads > 0) call.t = PINNED_NOW; // the matcher read the clock: the case says what time it saw
              if (res.ok) call.r = canon(res.value); else call.x = errText(res.error);
              session.calls.push(call);
            } catch { session.valid = false; skip('session:result'); }
            if (res.ok) return res.value;
            throw res.error;
          };
        },
      });
    },
  });
  return proxy;
}

function flush() {
  if (!out) return;
  const lines = [...cases];
  for (const s of sessions) {
    if (!s.valid || s.calls.length === 0) continue;
    let st;
    try { st = Object.fromEntries(s.state.map((k) => [k, canon(s.inst[k])])); } catch { st = undefined; }
    const line = { m: s.m, f: s.f, k: 'session', a: s.a, calls: s.calls };
    if (st && s.state.length) line.state = st;
    line.h = caseHash(s.m, s.f, [s.a, s.calls], '');
    lines.push(line);
  }
  writeFileSync(out, JSON.stringify({ lines, skipped }));
}
process.on('exit', flush);
