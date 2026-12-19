// Local activity log: the newest 300 entries, in this browser only. It is
// never sent anywhere and never put in a prompt. It never stores typed text
// or private content (see auditDescribe).

const KEY = 'updraft.audit.v1';
export const MAX_ENTRIES = 300;

function read(storage) {
  try {
    const raw = storage?.getItem(KEY);
    const v = raw ? JSON.parse(raw) : [];
    return Array.isArray(v) ? v : [];
  } catch {
    return [];
  }
}

/** Appends one entry. Never throws. */
export function record(entry, storage = globalThis.localStorage) {
  try {
    const e = {
      t: Date.now(),
      kind: 'cmd',
      surface: 'phone',
      app: '',
      verb: '',
      risk: '',
      outcome: 'ran',
      confirmed: false,
      code: '',
      desc: '',
      ...entry,
    };
    const list = read(storage);
    list.push(e);
    storage?.setItem(KEY, JSON.stringify(list.slice(-MAX_ENTRIES)));
    return e;
  } catch {
    return null;
  }
}

/** Newest first. */
export function list({ app, limit = 50 } = {}, storage = globalThis.localStorage) {
  const all = read(storage).slice().reverse();
  return (app ? all.filter((e) => e.app === app) : all).slice(0, limit);
}

export function clear(storage = globalThis.localStorage) {
  try {
    storage?.removeItem(KEY);
  } catch { /* nothing to clear */ }
}

/**
 * One line for the log. Typed text is never stored, private (sens) targets are
 * written as [content], and say/note/answer text is dropped.
 */
export function auditDescribe(cmd, target = null) {
  const a = cmd?.args || {};
  const el = a.element || target || null;
  const what = el ? `${el.role} "${el.sens ? '[content]' : String(el.name || '').slice(0, 40)}"` : '';
  switch (cmd?.verb) {
    case 'tap': return el ? `Tap ${what}` : `Tap at ${a.x}, ${a.y}`;
    case 'double': return el ? `Double-tap ${what}` : `Double-tap at ${a.x}, ${a.y}`;
    case 'long': return el ? `Long-press ${what}` : `Long-press at ${a.x}, ${a.y}`;
    case 'press': return a.element ? `Press ${what}` : `Press ${a.key}`;
    case 'type': return `Type ${String(a.text ?? '').length} characters${el ? ` into ${what}` : ''}`;
    case 'focus': return `Focus ${what}`;
    case 'scroll': return 'Scroll';
    case 'drag': return 'Swipe';
    case 'open': return `Open ${String(a.name || '').slice(0, 40)}`;
    case 'say': return 'Say';
    case 'note': return 'Note';
    case 'answer': return 'Answer';
    case 'done': return 'Done';
    default: return cmd?.verb ? cmd.verb[0].toUpperCase() + cmd.verb.slice(1) : '';
  }
}
