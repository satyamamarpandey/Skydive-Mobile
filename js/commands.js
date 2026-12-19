// Line-command grammar and incremental parser.
//
// Ported from Freefall's src/freefall/commands.py (MIT) and adapted to a
// touch screen. One command per line; each line runs as soon as its newline
// arrives, while the model keeps writing.
//
//   tap X Y              (alias: click)        double X Y
//   long X Y             (long press)          drag X1 Y1 X2 Y2
//   scroll X Y DX DY     (DY > 0 scrolls down)  type "text"
//   press KEY            (enter, back, home, backspace, tab)
//   tap #N | press #N    type #N "text"         focus #N
//   open "App"           wait MS
//   say "reply"          note "text"            done "summary"
//   point X Y "label" | point #N "label"       (Guide: show, never act)
//   box X Y W H "label" | box #N "label"       (highlight = box)
//   circle X Y R "label" | circle #N "label"
//   arrow X1 Y1 X2 Y2 "label" | arrow #N "label"
//   step K X Y "label" | step K #N "label"
//   label X Y "text"     answer "markdown"      clear
//
// Coordinates are screen pixels (origin top-left) of the screen the model was
// shown. The parser is lenient with what models actually write: bullets,
// numbering, backticks, code fences, commas between numbers, `tap(10, 20)`
// and smart quotes are accepted. Prose lines that do not start with a verb are
// ignored and kept in `LineParser.prose`.

export const MAX_WAIT_MS = 10_000;
export const MAX_TYPE_CHARS = 2_000;
export const MAX_LABEL_CHARS = 120;
export const MAX_ANSWER_CHARS = 4_000;

export const VERBS = new Set([
  'tap', 'double', 'long', 'drag', 'scroll', 'type', 'press', 'focus', 'open', 'wait',
  'say', 'note', 'done', 'point', 'box', 'circle', 'arrow', 'step', 'label', 'answer', 'clear', 'move',
]);

export const VERB_ALIASES = {
  click: 'tap', touch: 'tap', select: 'tap',
  doubleclick: 'double', double_click: 'double', dblclick: 'double', doubletap: 'double', double_tap: 'double',
  longpress: 'long', long_press: 'long', hold: 'long',
  swipe: 'drag',
  key: 'press', keypress: 'press', hotkey: 'press',
  write: 'type', input: 'type',
  sleep: 'wait', pause: 'wait',
  finish: 'done', complete: 'done',
  highlight: 'box', rect: 'box', rectangle: 'box',
  launch: 'open',
  hover: 'move',
};

// Commands that change the outside world (used by the safety gate and modes).
export const MUTATING = new Set(['tap', 'double', 'long', 'drag', 'scroll', 'type', 'press', 'focus', 'open']);
// Commands that only show something on the overlay.
export const SHOW_VERBS = new Set(['point', 'box', 'circle', 'arrow', 'step', 'label', 'answer', 'clear', 'move']);
// Everything Guide mode lets through. Anything else is refused in code, so a
// verb added later is refused in Guide until it is listed here.
export const GUIDE_VERBS = new Set(['say', 'note', 'done', 'wait', ...SHOW_VERBS]);

export const KEYS = new Set(['enter', 'back', 'home', 'backspace', 'tab', 'escape', 'space', 'up', 'down', 'left', 'right']);
const KEY_ALIASES = {
  return: 'enter', go: 'enter', submit: 'enter', search: 'enter',
  esc: 'escape', del: 'backspace', delete: 'backspace',
  arrowup: 'up', arrowdown: 'down', arrowleft: 'left', arrowright: 'right',
};

export function quote(text) {
  const s = String(text).replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\n/g, '\\n').replace(/\t/g, '\\t');
  return `"${s}"`;
}

function unquoteBody(s) {
  let out = '';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '\\' && i + 1 < s.length) {
      const n = s[++i];
      out += n === 'n' ? '\n' : n === 't' ? '\t' : n;
    } else out += c;
  }
  return out;
}

// Pulls the first quoted string out of `rest`. Returns [text, remainder] or null.
export function takeQuoted(rest) {
  const s = rest.trimStart();
  if (!s.startsWith('"')) return null;
  for (let i = 1; i < s.length; i++) {
    if (s[i] === '\\') { i++; continue; }
    if (s[i] === '"') return [unquoteBody(s.slice(1, i)), s.slice(i + 1).trim()];
  }
  // Unterminated: models sometimes forget the closing quote. Take the rest.
  return [unquoteBody(s.slice(1)), ''];
}

export function normalizeKey(k) {
  const key = String(k || '').trim().toLowerCase();
  const n = KEY_ALIASES[key] || key;
  return KEYS.has(n) ? n : null;
}

// Strips what models add around a command: bullets, numbering, backticks,
// fences, smart quotes, `verb(1, 2)` call syntax and commas between numbers.
export function cleanLine(line) {
  // Smart and language-specific quotes to straight ones (« » ‹ › 「 」 『 』 „ ‚ ＂ too), then bullets and numbering
  // (ASCII, Arabic-Indic and Devanagari digits; - * • · – — ・ as bullets).
  let s = String(line).replace(/[\u201c\u201d\u201e\u201f\u2033\u00ab\u00bb\u2039\u203a\u300c\u300d\u300e\u300f\uff02]/g, '"').replace(/[\u2018\u2019\u201a]/g, "'").trim();
  if (/^(```|~~~)/.test(s)) return '';
  s = s.replace(/^(?:[-*\u2022\u00b7\u2013\u2014\u30fb>]+\s*|[\d\u0660-\u0669\u06f0-\u06f9\u0966-\u096f]{1,3}[.)\u06d4\u0964]\s+)/u, '').trim();
  s = s.replace(/^`+|`+$/g, '').trim();
  // verb(1, 2) -> verb 1 2
  const call = s.match(/^([a-z_#]+)\s*\((.*)\)\s*$/i);
  if (call) s = `${call[1]} ${call[2]}`;
  // commas between numbers outside quotes
  const q = s.indexOf('"');
  const head = q < 0 ? s : s.slice(0, q);
  const tail = q < 0 ? '' : s.slice(q);
  s = head.replace(/(\d)\s*,\s*(?=-?\d)/g, '$1 ') + tail;
  return s.trim();
}

const NUM = /^-?\d+(?:\.\d+)?$/;

function nums(tokens, n) {
  if (tokens.length < n) return null;
  const out = [];
  for (let i = 0; i < n; i++) {
    if (!NUM.test(tokens[i])) return null;
    out.push(Math.round(Number(tokens[i])));
  }
  return out;
}

function splitArgs(rest) {
  // Everything up to the first quote, split on spaces; the quoted label after.
  const q = rest.indexOf('"');
  const head = (q < 0 ? rest : rest.slice(0, q)).trim();
  const quoted = q < 0 ? null : takeQuoted(rest.slice(q));
  const tokens = head ? head.split(/\s+/) : [];
  return { tokens, text: quoted ? quoted[0] : null, after: quoted ? quoted[1] : '' };
}

function elementRef(tok, elements) {
  const m = /^#(\d{1,5})$/.exec(tok || '');
  if (!m) return undefined; // not an element reference
  const id = Number(m[1]);
  if (!elements) return { error: `element #${id}: no element table this turn` };
  const el = elements.find((e) => e.id === id);
  if (!el) return { error: `element #${id} is not in the table` };
  return { element: el };
}

function err(raw, message) {
  return { error: message, raw };
}

function label(text) {
  return text == null ? '' : String(text).slice(0, MAX_LABEL_CHARS);
}

/**
 * Parses one line. Returns a command `{verb, args, raw}`, `{error, raw}` for
 * a line that starts with a verb but is malformed, or `null` for prose.
 * `opts.elements` is the element table the model was shown this turn.
 * `opts.bounds` = {width, height} rejects coordinates outside the screen.
 */
export function parseLine(line, opts = {}) {
  const raw = cleanLine(line);
  if (!raw) return null;
  const m = /^([a-z_]+)\b\s*(.*)$/is.exec(raw);
  if (!m) return null;
  let verb = m[1].toLowerCase();
  let rest = m[2];
  let extra = {};
  if (verb === 'ink') {
    const m2 = /^([a-z_]+)\b\s*(.*)$/is.exec(rest);
    if (!m2) return null;
    verb = m2[1].toLowerCase();
    rest = m2[2];
  }
  if (verb === 'rightclick' || verb === 'right_click') extra = { long: true };
  verb = VERB_ALIASES[verb] || verb;
  if (extra.long) verb = 'long';
  if (!VERBS.has(verb)) return null;

  const { elements, bounds } = opts;
  const { tokens, text, after } = splitArgs(rest);
  const inBounds = (pts) => {
    if (!bounds) return true;
    for (let i = 0; i < pts.length; i += 2) {
      const x = pts[i];
      const y = pts[i + 1];
      if (x < 0 || y < 0 || x > bounds.width || y > bounds.height) return false;
    }
    return true;
  };
  const cmd = (args) => ({ verb, args, raw });
  const ref = elementRef(tokens[0], elements);
  if (ref && ref.error) return err(raw, ref.error);

  switch (verb) {
    case 'tap': case 'double': case 'long': case 'move': {
      if (ref) return cmd({ element: ref.element });
      const p = nums(tokens, 2);
      if (!p) return err(raw, `${verb} needs X Y or #N`);
      if (!inBounds(p)) return err(raw, `${verb} ${p.join(' ')} is outside the screen`);
      return cmd({ x: p[0], y: p[1] });
    }
    case 'drag': {
      const p = nums(tokens, 4);
      if (!p) return err(raw, 'drag needs X1 Y1 X2 Y2');
      if (!inBounds(p)) return err(raw, 'drag is outside the screen');
      return cmd({ x: p[0], y: p[1], x2: p[2], y2: p[3] });
    }
    case 'scroll': {
      // scroll X Y DX DY, or the shorthand scroll down|up [PX]
      const dir = (tokens[0] || '').toLowerCase();
      if (dir === 'down' || dir === 'up') {
        const px = NUM.test(tokens[1] || '') ? Math.abs(Number(tokens[1])) : 300;
        const cx = bounds ? Math.round(bounds.width / 2) : 0;
        const cy = bounds ? Math.round(bounds.height / 2) : 0;
        return cmd({ x: cx, y: cy, dx: 0, dy: dir === 'down' ? px : -px });
      }
      const p = nums(tokens, 4);
      if (!p) return err(raw, 'scroll needs X Y DX DY');
      if (!inBounds(p.slice(0, 2))) return err(raw, 'scroll is outside the screen');
      return cmd({ x: p[0], y: p[1], dx: p[2], dy: p[3] });
    }
    case 'type': {
      if (text == null) return err(raw, 'type needs "text"');
      if (text.length > MAX_TYPE_CHARS) return err(raw, `type is longer than ${MAX_TYPE_CHARS} characters`);
      if (ref) return cmd({ element: ref.element, text });
      return cmd({ text });
    }
    case 'press': {
      if (ref) return cmd({ element: ref.element });
      const key = normalizeKey(tokens[0]);
      if (!key) return err(raw, `press: unknown key ${tokens[0] || ''}`.trim());
      return cmd({ key });
    }
    case 'focus': {
      if (!ref) return err(raw, 'focus needs #N');
      return cmd({ element: ref.element });
    }
    case 'open': {
      const name = text != null ? text : tokens.join(' ');
      if (!name.trim()) return err(raw, 'open needs "App"');
      return cmd({ name: name.trim().slice(0, 60) });
    }
    case 'wait': {
      const p = nums(tokens, 1);
      if (!p) return err(raw, 'wait needs MS');
      return cmd({ ms: Math.max(0, Math.min(MAX_WAIT_MS, p[0])) });
    }
    case 'say': case 'note': case 'done': {
      const t = text != null ? text : rest.trim();
      if (verb !== 'done' && !t) return err(raw, `${verb} needs "text"`);
      return cmd({ text: t.slice(0, verb === 'note' ? 500 : 600) });
    }
    case 'answer': {
      const t = text != null ? text : rest.trim();
      if (!t) return err(raw, 'answer needs "text"');
      return cmd({ text: t.slice(0, MAX_ANSWER_CHARS) });
    }
    case 'clear':
      return cmd({});
    case 'point': case 'label': {
      if (ref) return cmd({ element: ref.element, label: label(text) });
      const p = nums(tokens, 2);
      if (!p) return err(raw, `${verb} needs X Y or #N`);
      if (!inBounds(p)) return err(raw, `${verb} is outside the screen`);
      if (verb === 'label' && !text) return err(raw, 'label needs "text"');
      return cmd({ x: p[0], y: p[1], label: label(text) });
    }
    case 'box': {
      if (ref) return cmd({ element: ref.element, label: label(text), keep: /\bkeep\b/.test(after) });
      const p = nums(tokens, 4);
      if (!p) return err(raw, 'box needs X Y W H or #N');
      if (p[2] <= 0 || p[3] <= 0) return err(raw, 'box needs a positive size');
      if (!inBounds([p[0], p[1], p[0] + p[2], p[1] + p[3]])) return err(raw, 'box is outside the screen');
      return cmd({ x: p[0], y: p[1], w: p[2], h: p[3], label: label(text), keep: /\bkeep\b/.test(after) });
    }
    case 'circle': {
      if (ref) return cmd({ element: ref.element, label: label(text) });
      const p = nums(tokens, 3);
      if (!p) return err(raw, 'circle needs X Y R or #N');
      if (!inBounds(p.slice(0, 2))) return err(raw, 'circle is outside the screen');
      return cmd({ x: p[0], y: p[1], r: Math.max(4, p[2]), label: label(text) });
    }
    case 'arrow': {
      if (ref) return cmd({ element: ref.element, label: label(text) });
      const p = nums(tokens, 4);
      if (!p) return err(raw, 'arrow needs X1 Y1 X2 Y2 or #N');
      if (!inBounds(p)) return err(raw, 'arrow is outside the screen');
      return cmd({ x: p[0], y: p[1], x2: p[2], y2: p[3], label: label(text) });
    }
    case 'step': {
      const k = nums(tokens, 1);
      if (!k || k[0] < 1 || k[0] > 99) return err(raw, 'step needs K (1-99)');
      const r2 = elementRef(tokens[1], elements);
      if (r2 && r2.error) return err(raw, r2.error);
      if (r2) return cmd({ k: k[0], element: r2.element, label: label(text) });
      const p = nums(tokens.slice(1), 2);
      if (!p) return err(raw, 'step needs K X Y or K #N');
      if (!inBounds(p)) return err(raw, 'step is outside the screen');
      return cmd({ k: k[0], x: p[0], y: p[1], label: label(text) });
    }
    default:
      return null;
  }
}

/** Center of a command's target, from coordinates or its element. */
export function targetPoint(cmd) {
  const a = cmd.args || {};
  if (a.element) return { x: a.element.x + a.element.w / 2, y: a.element.y + a.element.h / 2 };
  if (a.w != null) return { x: a.x + a.w / 2, y: a.y + a.h / 2 };
  if (a.x != null) return { x: a.x, y: a.y };
  return null;
}

/**
 * Incremental parser: feed streamed chunks, get back each complete line's
 * command as soon as its newline arrives.
 */
export class LineParser {
  constructor(opts = {}) {
    this.opts = opts;
    this.buf = '';
    this.prose = [];
    this.errors = [];
    this.count = 0;
  }

  feed(chunk) {
    this.buf += chunk;
    const out = [];
    let nl;
    while ((nl = this.buf.indexOf('\n')) >= 0) {
      const line = this.buf.slice(0, nl);
      this.buf = this.buf.slice(nl + 1);
      this._one(line, out);
    }
    return out;
  }

  flush() {
    const out = [];
    if (this.buf.trim()) this._one(this.buf, out);
    this.buf = '';
    return out;
  }

  _one(line, out) {
    if (!line.trim()) return;
    const c = parseLine(line, this.opts);
    if (c == null) {
      this.prose.push(line.trim());
      return;
    }
    c.index = this.count++;
    if (c.error) this.errors.push(c);
    out.push(c);
  }
}

/** Parses a whole reply at once (tests, instant commands). */
export function parseAll(text, opts = {}) {
  const p = new LineParser(opts);
  return [...p.feed(text), ...p.flush()];
}
