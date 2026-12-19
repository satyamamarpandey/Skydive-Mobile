// Saved guides (P3-1, I15). A guide is a screenshot plus the show/say/answer lines of a Guide run, kept in IndexedDB
// (`updraft` / `guides`). It is data: replaying one feeds the saved lines through the same parser and the same gate in
// Guide mode, one step per press of Next. No model is called, nothing is sent, and a guide can change no setting,
// permission, key, provider or routine. An imported file is validated field by field; its picture is decoded and
// re-encoded (which drops metadata and any payload), and its lines are parsed again, never trusted as written.

import { LineParser, GUIDE_VERBS, quote } from './commands.js';
import { cleanText } from './routines.js';
import { blobTooLarge } from './imgdim.js';

export const LIMITS = {
  max: 30,
  title: 60,
  lines: 40,
  line: 300,
  answerLine: 2000, // an answer card is the body of most guides: 300 characters would cut it (documented deviation)
  importBytes: 6 * 1024 * 1024,
  imageBytes: 3 * 1024 * 1024,
  side: 1024,
};
export const FORMAT = 'updraft-guide';
export const IMAGE_TYPES = ['image/jpeg', 'image/png', 'image/webp'];
const ID_RX = /^g[0-9a-z]{8,16}$/;
const APP_RX = /^[@a-z0-9][a-z0-9-]{0,39}$/;
const DATA_URL = /^data:(image\/(?:jpeg|png|webp));base64,([A-Za-z0-9+/]+={0,2})$/;
const isObj = (v) => v && typeof v === 'object' && !Array.isArray(v);

export const newGuideId = (random = Math.random) => {
  let s = 'g';
  while (s.length < 12) s += Math.floor(random() * 36).toString(36);
  return s;
};

const lineMax = (line) => (/^answer\b/i.test(line) ? LIMITS.answerLine : LIMITS.line);

/** One command back to a line, in the form the parser reads. Only what a Guide run shows or says; coordinates scaled. */
export function serializeCommand(cmd, scale = 1) {
  if (!cmd || cmd.error || !cmd.args || cmd.args.element) return null;
  const a = cmd.args;
  const r = (n) => Math.round(Number(n) * scale);
  const lab = (t) => (t ? ` ${quote(String(t))}` : '');
  switch (cmd.verb) {
    case 'say': case 'note': case 'done': case 'answer': return a.text || cmd.verb === 'done' ? `${cmd.verb}${a.text ? ` ${quote(a.text)}` : ''}` : null;
    case 'point': case 'label': return a.x == null ? null : `${cmd.verb} ${r(a.x)} ${r(a.y)}${lab(a.label)}`;
    case 'move': return a.x == null ? null : `move ${r(a.x)} ${r(a.y)}`;
    case 'box': return a.w == null ? null : `box ${r(a.x)} ${r(a.y)} ${Math.max(1, r(a.w))} ${Math.max(1, r(a.h))}${lab(a.label)}${a.keep ? ' keep' : ''}`;
    case 'circle': return a.r == null ? null : `circle ${r(a.x)} ${r(a.y)} ${Math.max(4, r(a.r))}${lab(a.label)}`;
    case 'arrow': return a.x2 == null ? null : `arrow ${r(a.x)} ${r(a.y)} ${r(a.x2)} ${r(a.y2)}${lab(a.label)}`;
    case 'step': return a.k == null || a.x == null ? null : `step ${a.k} ${r(a.x)} ${r(a.y)}${lab(a.label)}`;
    case 'clear': return 'clear';
    case 'wait': return `wait ${Math.round(a.ms)}`;
    default: return null;
  }
}

/** Lines to save from the commands a run executed (say, answer and show verbs only), at most 40. */
export function linesFromRun(executed, scale = 1) {
  const out = [];
  for (const cmd of executed || []) {
    if (!cmd || !['say', 'answer', 'point', 'box', 'circle', 'arrow', 'step', 'label', 'clear', 'move'].includes(cmd.verb)) continue;
    const line = serializeCommand(cmd, scale);
    if (!line || line.length > lineMax(line) || /[\r\n]/.test(line)) continue; // a line the store would refuse is left out, not the whole guide
    out.push(line);
    if (out.length >= LIMITS.lines) break;
  }
  return out;
}

/** Parses saved lines against the picture's size. Lines that do not parse, or are not Guide verbs, are dropped. */
export function parseGuideLines(lines, bounds) {
  const out = [];
  if (!Array.isArray(lines)) return out;
  for (const line of lines.slice(0, LIMITS.lines)) {
    if (typeof line !== 'string' || !line.trim() || line.length > LIMITS.answerLine || line.includes('\n')) continue;
    const p = new LineParser({ elements: null, bounds });
    const cmds = [...p.feed(`${line}\n`)];
    if (cmds.length !== 1) continue;
    const c = cmds[0];
    if (c.error || !GUIDE_VERBS.has(c.verb)) continue;
    out.push(c);
  }
  return out;
}

/** Imported lines, parsed and written out again in canonical form (a new, clean string for each). */
export function cleanLines(lines, bounds) {
  const out = [];
  for (const c of parseGuideLines(lines, bounds)) {
    const s = serializeCommand(c, 1);
    if (s && s.length <= lineMax(s)) out.push(s);
    if (out.length >= LIMITS.lines) break;
  }
  return out;
}

const cleanApp = (v) => (typeof v === 'string' && APP_RX.test(v) ? v : '');
const cleanLocale = (v) => (typeof v === 'string' && /^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,2}$/.test(v) ? v : '');

/** A stored or built record, checked field by field, or null. The picture must already be a Blob. */
export function validateGuide(g) {
  if (!isObj(g) || g.v !== 1) return null;
  const title = cleanText(g.title, LIMITS.title);
  if (!title || typeof g.id !== 'string' || !ID_RX.test(g.id)) return null;
  const Blob_ = globalThis.Blob;
  if (!Blob_ || !(g.image instanceof Blob_) || !IMAGE_TYPES.includes(g.image.type) || g.image.size > LIMITS.imageBytes || g.image.size < 1) return null;
  if (!Array.isArray(g.commands) || g.commands.length > LIMITS.lines) return null;
  const commands = [];
  for (const c of g.commands) {
    if (typeof c !== 'string' || c.length > LIMITS.answerLine || (c.length > LIMITS.line && !/^answer\b/i.test(c)) || /[\n\r]/.test(c)) return null;
    commands.push(c);
  }
  return {
    id: g.id, v: 1, title, app: cleanApp(g.app), createdAt: Number.isFinite(g.createdAt) ? g.createdAt : 0, locale: cleanLocale(g.locale), image: g.image, commands, imported: g.imported === true,
  };
}

/** IndexedDB-backed list of guides over a kv ({ get, put, delete, keys }). */
export function createGuideStore({ kv }) {
  const list = async () => {
    let keys = [];
    try { keys = (await kv.keys()).filter((k) => typeof k === 'string' && ID_RX.test(k)); } catch { return []; }
    const out = [];
    for (const k of keys) {
      try { const g = validateGuide(await kv.get(k)); if (g) out.push(g); } catch { /* skip an unreadable record */ }
    }
    return out.sort((a, b) => b.createdAt - a.createdAt);
  };
  return {
    list,
    async get(id) { return typeof id === 'string' && ID_RX.test(id) ? validateGuide(await kv.get(id)) : null; },
    async delete(id) { if (typeof id === 'string' && ID_RX.test(id)) await kv.delete(id); },
    /**
     * Saves a guide. At 30, the oldest is removed first, and only when `confirmRemove(oldest)` resolves true.
     * Returns { ok: true, guide } or { ok: false, reason: 'invalid' | 'full' }.
     */
    async save(guide, { confirmRemove = async () => false } = {}) {
      const g = validateGuide(guide);
      if (!g) return { ok: false, reason: 'invalid' };
      const all = await list();
      if (all.length >= LIMITS.max) {
        const oldest = all[all.length - 1];
        if (!(await confirmRemove(oldest))) return { ok: false, reason: 'full' };
        await kv.delete(oldest.id);
      }
      await kv.put(g.id, g);
      return { ok: true, guide: g };
    },
  };
}

/** The picture of a Blob as a data URL. */
export async function blobToDataUrl(blob) {
  const buf = new Uint8Array(await blob.arrayBuffer());
  let s = '';
  for (let i = 0; i < buf.length; i += 0x8000) s += String.fromCharCode(...buf.subarray(i, i + 0x8000));
  return `data:${blob.type};base64,${btoa(s)}`;
}

export function dataUrlToBlob(url) {
  const m = DATA_URL.exec(String(url));
  if (!m) return null;
  const bin = atob(m[2]);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Blob([bytes], { type: m[1] });
}

/**
 * Decodes a picture and draws it again as a JPEG of at most `side` pixels on the long side. Anything the file carried
 * besides the pixels (metadata, appended data) is gone. Browser only; tests inject their own.
 * Resolves { blob, width, height, scale } where scale is the factor applied to the source size.
 */
export async function reencodeImage(source, { side = LIMITS.side, quality = 0.82, doc = globalThis.document } = {}) {
  const blob = source instanceof Blob ? source : dataUrlToBlob(source);
  if (!blob) throw new Error('image');
  if (await blobTooLarge(blob)) throw Object.assign(new Error('dimensions'), { code: 'dimensions' }); // decompression bomb: refused before any decode
  const bmp = await createImageBitmap(blob);
  try {
    const scale = Math.min(1, side / Math.max(bmp.width, bmp.height));
    const w = Math.max(1, Math.round(bmp.width * scale));
    const h = Math.max(1, Math.round(bmp.height * scale));
    const c = doc.createElement('canvas');
    c.width = w;
    c.height = h;
    c.getContext('2d').drawImage(bmp, 0, 0, w, h);
    const out = await new Promise((res) => c.toBlob(res, 'image/jpeg', quality));
    if (!out) throw new Error('image');
    return { blob: out, width: w, height: h, scale };
  } finally { bmp.close?.(); }
}

/** The text of a `.updraft-guide.json` file. */
export async function exportGuide(guide) {
  const g = validateGuide(guide);
  if (!g) throw new Error('invalid guide');
  return JSON.stringify({ format: FORMAT, v: 1, title: g.title, app: g.app, createdAt: g.createdAt, locale: g.locale, image: await blobToDataUrl(g.image), commands: g.commands }, null, 1);
}

/**
 * A guide from the text of a file. Throws Error with `.code`: 'size' (over 6 MB), 'format', 'image', 'dimensions' (over 8192 px a side or 40 megapixels).
 * `reencode(blob)` -> { blob, width, height } is the decoder (reencodeImage in the page). Fields not listed here are ignored,
 * so a file cannot carry settings, permissions or routines. The result is marked imported.
 */
export async function importGuide(text, { size = String(text).length, reencode = reencodeImage, now = () => Date.now(), random = Math.random } = {}) {
  const fail = (code) => Object.assign(new Error(code), { code });
  if (size > LIMITS.importBytes) throw fail('size');
  let j;
  try { j = JSON.parse(String(text)); } catch { throw fail('format'); }
  if (!isObj(j) || j.format !== FORMAT || j.v !== 1) throw fail('format');
  if (typeof j.title !== 'string' || !Array.isArray(j.commands) || typeof j.image !== 'string') throw fail('format');
  const title = cleanText(j.title, LIMITS.title);
  if (!title) throw fail('format');
  const blob = dataUrlToBlob(j.image);
  if (!blob || blob.size > LIMITS.importBytes) throw fail('image');
  if (await blobTooLarge(blob)) throw fail('dimensions'); // header says huge: never decoded
  let img;
  try { img = await reencode(blob); } catch (e) { throw fail(e?.code === 'dimensions' ? 'dimensions' : 'image'); }
  if (!img || !img.blob || img.blob.size > LIMITS.imageBytes) throw fail('image');
  const commands = cleanLines(j.commands, { width: img.width, height: img.height });
  const guide = validateGuide({
    id: newGuideId(random), v: 1, title, app: cleanApp(j.app), createdAt: now(), locale: cleanLocale(j.locale), image: img.blob, commands, imported: true,
  });
  if (!guide) throw fail('format');
  return guide;
}

const VISUAL = new Set(['point', 'box', 'circle', 'arrow', 'step']);

/** Groups commands into steps: each ends with an annotation (point, box, circle, arrow, step); trailing text is one last step. */
export function groupSteps(cmds) {
  const steps = [];
  let cur = [];
  for (const c of cmds) {
    cur.push(c);
    if (VISUAL.has(c.verb)) { steps.push(cur); cur = []; }
  }
  if (cur.length) steps.push(cur);
  return steps;
}

/**
 * A replay over saved lines. The lines are parsed against the picture's size, only Guide verbs survive, and every
 * command goes through `gate` in Guide mode again when it runs: a refusal skips it. `hooks`: { say, answer, show, clear }.
 * Previous replays from the start up to the earlier step. Nothing here calls a model or the network.
 */
export function createReplay({ commands, bounds, gate, perms = () => null, hooks = {} }) {
  const steps = groupSteps(parseGuideLines(commands, bounds));
  let index = 0; // steps shown
  const runCmd = (c) => {
    const d = gate(c, { mode: 'guide', policy: perms(), surface: 'photo', app: '' });
    if (!d || d.action !== 'run') return false;
    if (c.verb === 'say') hooks.say?.(c.args.text);
    else if (c.verb === 'answer') hooks.answer?.(c.args.text);
    else if (c.verb === 'clear') hooks.clear?.();
    else if (VISUAL.has(c.verb) || c.verb === 'label' || c.verb === 'move') hooks.show?.(c);
    return true;
  };
  const play = (n) => { for (const c of steps[n]) runCmd(c); };
  return {
    get count() { return steps.length; },
    get index() { return index; },
    next() {
      if (index >= steps.length) return false;
      play(index);
      index++;
      return true;
    },
    prev() {
      if (index <= 0) return false;
      hooks.clear?.();
      hooks.reset?.();
      index--;
      for (let i = 0; i < index; i++) play(i);
      return true;
    },
    reset() {
      hooks.clear?.();
      hooks.reset?.();
      index = 0;
    },
  };
}
