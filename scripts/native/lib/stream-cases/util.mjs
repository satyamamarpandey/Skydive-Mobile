// Helpers to write fixture cases (docs/REALTIME-VOICE-SPEC.md 11.2). A case holds the trace (`in`), the hand-derived expectation (`expect`)
// and notes. The generator runs the reference on `in`; the output must contain exactly the salient events of `expect` (commit, tail,
// control, cancel, drop, deferred, revisedAfterRun, notUnderstood), in order, with the fields given. Everything else (state, done, final)
// is frozen after being read.

export const BASE = { stream: true, earlyOpen: true, stableMs: 350, speculate: false };

export function mk({ id, lang = 'en', langs, flavor = 'full', config = {}, world, inputs, expect, note }) {
  return { id, lang, langs: langs || [lang], flavor, config: { ...BASE, ...config }, ...(world ? { world } : {}), in: [{ t: 0, k: 'listen' }, ...inputs], expect, note };
}

/** One partial per chunk: the text is the chunks so far, joined. */
export function partials(chunks, t0, step, join = ' ', extra = {}) {
  return chunks.map((_, i) => ({ t: t0 + i * step, k: 'partial', text: chunks.slice(0, i + 1).join(join), ...extra }));
}
export const timeOf = (t0, step, i) => t0 + i * step;
export const fin = (t, text, extra = {}) => ({ t, k: 'final', text, conf: 0.9, ...extra });

export const K = (t, id, text, kind, line, phase = 'partial') => ({ t, e: 'commit', id, text, kind, line, phase });
export const TL = (t, task, prelude = []) => ({ t, e: 'tail', task, prelude });
export const NU = (t, text, done = [], extra = {}) => ({ t, e: 'notUnderstood', text, done, ...extra });
export const CTL = (t, c) => ({ t, e: 'control', c });
export const CAN = (t, ids, why) => ({ t, e: 'cancel', ids, why });
export const DROP = (t, why) => ({ t, e: 'drop', why });
export const DEF = (t, id) => ({ t, e: 'deferred', id });
export const REV = (t, id) => ({ t, e: 'revisedAfterRun', id });

/** The command lines of the instant grammar for the fake screen (360 x 800): a notch is 120, a page is 85 percent of the height. */
export const SD = 'scroll 180 400 0 360';
export const SU = 'scroll 180 400 0 -360';
export const PGD = 'scroll 180 400 0 680';
export const BACK = 'press back';
export const HOME = 'press home';
