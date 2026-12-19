// Instant commands: a small grammar matched before any model call.
// Ported from Freefall's src/freefall/instant.py (MIT). A match becomes
// ordinary command lines that go through the same safety gate and mode as
// model output. No model, network or key is needed.
//
//   scroll up|down [N|a bit|a lot]    -> scroll
//   page up|down                      -> scroll a page
//   go back | back                    -> press back
//   go home | home                    -> press home
//   open <app>                        -> open "<app>"
//   type <text>                       -> type "<text>"
//   press <key>                       -> press <key>
//   again | a little more             -> repeat the last scroll (within 15 s)
//   stop | clear                      -> clear drawings

import { quote, normalizeKey } from './commands.js';

export const REPEAT_WINDOW_MS = 15_000;
const NOTCH = 120;
const PAGE_FRACTION = 0.85;

// Words that make a phrase a task for the model rather than an instant command.
const TASKY = /\b(and|then|in|into|on|onto|to|with|for|from|at|about|after|before|until|so|that|which|if)\b|[,;:!?]/i;
const POLITE = /^(?:please\s+|hey\s+\w+[,\s]+|can you\s+|could you\s+)+/i;
const SCROLL = /^scroll\s+(up|down)(?:\s+(?:by\s+)?(\d{1,3})(?:\s+(?:times|notches|steps|lines))?|\s+(a\s+(?:little\s+)?bit|a\s+little|a\s+lot|more))?$/i;
const PAGE = /^(?:page\s+(up|down)|(?:scroll|go)\s+(up|down)\s+(?:a|one)\s+(?:page|screen))$/i;
const OPEN = /^(?:open|launch)\s+(?:the\s+)?([\w .'&+-]{1,40}?)(?:\s+app)?$/i;

export class InstantMatcher {
  constructor({ now = () => Date.now() } = {}) {
    this.now = now;
    this.lastScroll = null;
  }

  /** Returns command text (one command per line) or null. */
  match(phrase, screen = { width: 360, height: 640 }) {
    let p = String(phrase || '').trim().replace(/[.!]+$/, '').replace(POLITE, '').replace(/\s+please$/i, '').trim();
    if (!p) return null;
    const cx = Math.round(screen.width / 2);
    const cy = Math.round(screen.height / 2);
    const low = p.toLowerCase();

    // "type ..." keeps everything after the verb verbatim, TASKY or not.
    const t = /^type\s+(.+)$/i.exec(p);
    if (t && !/^(a|an|the|my)\s+(reply|message|note|email)\b/i.test(t[1])) {
      return `type ${quote(t[1].replace(/^["']|["']$/g, ''))}\n`;
    }

    if (low === 'again' || low === 'a little more' || low === 'more' || low === 'keep going') {
      const last = this.lastScroll;
      if (!last || this.now() - last.at > REPEAT_WINDOW_MS) return null;
      const dy = low === 'a little more' ? Math.round(last.dy / 2) : last.dy;
      return this._scroll(cx, cy, dy);
    }

    const goTo = /^go\s+to\s+(?:the\s+)?([\w'&+-]{1,30})(?:\s+app)?$/i.exec(p);
    if (goTo && !/^(sleep|bed|work|school)$/i.test(goTo[1])) return `open ${quote(goTo[1])}\n`;

    if (TASKY.test(p)) return null;

    let m = SCROLL.exec(p);
    if (m) {
      const sign = m[1].toLowerCase() === 'down' ? 1 : -1;
      let notches = 3;
      if (m[2]) notches = Math.min(30, Math.max(1, Number(m[2])));
      else if (m[3]) notches = /lot/i.test(m[3]) ? 8 : /more/i.test(m[3]) ? 3 : 1;
      return this._scroll(cx, cy, sign * notches * NOTCH);
    }
    m = PAGE.exec(p);
    if (m) {
      const dir = (m[1] || m[2]).toLowerCase();
      return this._scroll(cx, cy, (dir === 'down' ? 1 : -1) * Math.round(screen.height * PAGE_FRACTION));
    }
    if (/^(?:go\s+)?back$/i.test(p)) return 'press back\n';
    if (/^(?:go\s+)?home(?:\s+screen)?$/i.test(p)) return 'press home\n';
    if (/^(?:clear|erase)(?:\s+(?:the\s+)?(?:drawings?|screen|marks?))?$/i.test(p)) return 'clear\n';
    m = /^press\s+(\w+)$/i.exec(p);
    if (m && normalizeKey(m[1])) return `press ${normalizeKey(m[1])}\n`;
    m = OPEN.exec(p);
    if (m) return `open ${quote(m[1].trim())}\n`;
    return null;
  }

  _scroll(x, y, dy) {
    this.lastScroll = { dy, at: this.now() };
    return `scroll ${x} ${y} 0 ${dy}\n`;
  }
}
