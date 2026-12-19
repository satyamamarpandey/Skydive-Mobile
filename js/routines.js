// Routines (P3-5, I15): a name, a task and a mode the user saved. A routine stores no permission, no confirmation
// answer and no key. Running one is exactly typing its task: the same planner, permissions, gate, confirmations
// (the per-task limit included) and consent. Nothing but a click on "Run" in the Routines sheet starts one.

export const MAX_ROUTINES = 20;
export const MAX_NAME = 40;
export const MAX_TASK = 300;
export const ROUTINE_MODES = ['dry-run', 'drive', 'guide'];

const isObj = (v) => v && typeof v === 'object' && !Array.isArray(v);
// Control characters, bidi overrides and isolates, zero-width spaces, line separators and tags go; joiners (spelling) stay.
// eslint-disable-next-line no-control-regex
const HIDDEN = /[\u0000-\u001f\u007f-\u009f\u200b\u200e\u200f\u2028-\u202e\u2060-\u2069\ufeff\u061c\u{e0000}-\u{e007f}]/gu;

/** Plain text of at most `max` characters: no hidden characters, single spaces. */
export function cleanText(s, max) {
  return String(s ?? '').replace(HIDDEN, ' ').replace(/\s+/g, ' ').trim().slice(0, max).trim();
}

const ID_RX = /^[a-z0-9]{6,16}$/;

export function newId(random = Math.random) {
  let s = 'r';
  while (s.length < 10) s += Math.floor(random() * 36).toString(36);
  return s;
}

/** One routine from anything, or null. */
export function cleanRoutine(r) {
  if (!isObj(r)) return null;
  const name = cleanText(r.name, MAX_NAME);
  const task = cleanText(r.task, MAX_TASK);
  if (!name || !task) return null;
  const id = typeof r.id === 'string' && ID_RX.test(r.id) ? r.id : null;
  return { id, name, task, mode: ROUTINE_MODES.includes(r.mode) ? r.mode : 'drive' };
}

/** A clean list: at most 20, unique ids (a missing or repeated id gets a new one). Never throws. */
export function sanitizeRoutines(list, random = Math.random) {
  const out = [];
  if (!Array.isArray(list)) return out;
  const seen = new Set();
  for (const raw of list) {
    if (out.length >= MAX_ROUTINES) break;
    const r = cleanRoutine(raw);
    if (!r) continue;
    while (!r.id || seen.has(r.id)) r.id = newId(random);
    seen.add(r.id);
    out.push(r);
  }
  return out;
}

/** Adds a routine made by the user. Returns { list, routine } or { list, error: 'full' | 'empty' }. */
export function addRoutine(list, { name, task, mode }, random = Math.random) {
  const cur = sanitizeRoutines(list, random);
  if (cur.length >= MAX_ROUTINES) return { list: cur, error: 'full' };
  const r = cleanRoutine({ name: name || task, task, mode });
  if (!r) return { list: cur, error: 'empty' };
  r.id = newId(random);
  while (cur.some((x) => x.id === r.id)) r.id = newId(random);
  return { list: [...cur, r], routine: r };
}

export function renameRoutine(list, id, name) {
  const n = cleanText(name, MAX_NAME);
  return sanitizeRoutines(list).map((r) => (r.id === id && n ? { ...r, name: n } : r));
}

export function removeRoutine(list, id) {
  return sanitizeRoutines(list).filter((r) => r.id !== id);
}

/**
 * Runs a routine: its task goes to the normal `run(task, { mode })` and nothing else goes with it. No answer to a
 * confirmation, no permission and no key is stored or passed.
 */
export function runRoutine(routine, run) {
  const r = cleanRoutine(routine);
  if (!r) return Promise.resolve(undefined);
  return run(r.task, { mode: r.mode });
}
