// Local performance log (P3-9). A ring of the last 50 runs in localStorage. Nothing here is ever sent anywhere.
// An entry holds numbers and a few short fixed words: never the task, the screen, a host or a key (I13).

export const PERF_KEY = 'updraft.perf.v1';
export const PERF_MAX = 50;
const MODES = new Set(['drive', 'dry-run', 'guide']);
const SURFACES = new Set(['phone', 'photo', 'camera']);
const num = (v, max = 1e9) => (Number.isFinite(v) ? Math.min(max, Math.max(0, Math.round(v))) : 0);
// A value that looks like a key is dropped whole (a key typed into the model field must never reach the log).
// Known prefixes, and any unbroken run of 24 or more letters, digits and underscores: no model name has one, every key does.
const SECRETISH = /sk-[\w-]{8,}|AIza[\w-]{16,}|Bearer|api[_-]?key|[A-Za-z0-9_]{24,}/i;
const word = (v, n) => (SECRETISH.test(String(v ?? '')) ? '' : String(v ?? '').replace(/[^\w.:/@+-]/g, '').slice(0, n));

/** The whitelisted shape of one entry. Any other field of `e` is dropped. */
export function cleanEntry(e) {
  const o = e && typeof e === 'object' ? e : {};
  return {
    t: num(o.t, 8.64e15),
    provider: word(o.provider, 20),
    model: word(o.model, 60),
    mode: MODES.has(o.mode) ? o.mode : 'drive',
    surface: SURFACES.has(o.surface) ? o.surface : 'phone',
    turns: num(o.turns, 99),
    commands: num(o.commands, 999),
    firstTokenMs: Array.isArray(o.firstTokenMs) ? o.firstTokenMs.slice(0, 8).map((x) => num(x, 600000)) : [],
    totalMs: num(o.totalMs, 3.6e6),
    instant: o.instant === true,
    ok: o.ok === true,
  };
}

const median = (xs) => {
  const s = [...xs].sort((a, b) => a - b);
  return s.length ? s[Math.floor((s.length - 1) / 2)] : null;
};

export function createPerfLog({ storage = globalThis.localStorage, key = PERF_KEY, now = () => Date.now() } = {}) {
  const read = () => {
    try {
      const raw = storage?.getItem(key);
      const v = raw ? JSON.parse(raw) : [];
      return Array.isArray(v) ? v.slice(-PERF_MAX).map(cleanEntry) : [];
    } catch { return []; }
  };
  const write = (list) => {
    try { storage?.setItem(key, JSON.stringify(list.slice(-PERF_MAX))); } catch { /* private mode or full: the log is best effort */ }
  };
  return {
    entries: read,
    record(entry) {
      try {
        const list = read();
        list.push(cleanEntry({ t: now(), ...entry }));
        write(list);
        return true;
      } catch { return false; }
    },
    clear() {
      try { storage?.removeItem(key); } catch { /* nothing to clear */ }
    },
    /** Per provider: runs, median and worst "first reply" (the first token of the first turn), in ms. Instant runs have none. */
    summary() {
      const by = new Map();
      for (const e of read()) {
        const s = by.get(e.provider) || { provider: e.provider, runs: 0, firsts: [] };
        s.runs++;
        if (e.firstTokenMs.length) s.firsts.push(e.firstTokenMs[0]);
        by.set(e.provider, s);
      }
      return [...by.values()].map((s) => ({ provider: s.provider, runs: s.runs, medianMs: median(s.firsts), worstMs: s.firsts.length ? Math.max(...s.firsts) : null }));
    },
    /** What "Copy diagnostics" puts on the clipboard. */
    diagnostics({ version = '', build = '', locale = '', userAgent = '', displayMode = '' } = {}) {
      return JSON.stringify({ version, build, locale, userAgent, displayMode, entries: read() }, null, 2);
    },
  };
}
