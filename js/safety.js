// Safety gate: every command passes here before it runs.
//
// Ported in spirit from Freefall's src/freefall/safety/gate.py and
// decide/local.py (MIT):
//   1. Mode. Guide shows and never acts: every acting verb is refused in code.
//      Dry-run plans every action and runs none of them.
//   2. Always-confirm rules: typed text with a line break (it presses Enter
//      mid-text, which can send), typing into a password field.
//   3. Risk words: sending, deleting, paying, credentials. The target's own
//      name, the typed text and the dialog it sits in are checked.
//   4. A button that backs out (Cancel, Close, Back) is never risky.

import { MUTATING, GUIDE_VERBS } from './commands.js';

// Irreversible, high-risk actions only. Forms spelled out so a longer word
// that merely starts the same way ("postcard", "payload", "spending") never
// matches. Past participles stay out: they name folders and states.
export const RISKY = new RegExp(
  String.raw`\b(send(?:s|ing)?|submit(?:s|ting)?|submissions?|repl(?:y|ies|ying)|forward(?:s|ing)?|` +
    String.raw`publish(?:es|ing)?|post(?:s|ing)?|tweet(?:s|ing)?|delet(?:e|es|ing|ions?)|remov(?:e|es|ing|al)|` +
    String.raw`eras(?:e|es|ing|ure)|trash(?:es|ing)?|empty(?:ing)?\s+(?:the\s+)?trash|permanently|wipe|factory\s+reset|` +
    String.raw`uninstall(?:s|ing)?|buy(?:s|ing)?|purchas(?:e|es|ing)|pay(?:s|ing)?|` +
    String.raw`payments?|checkout|plac(?:e|es|ing)\s+(?:an?\s+|the\s+|your\s+)?orders?|order\s+now|transfer(?:s|ring)?|` +
    String.raw`passwords?|passcodes?|pins?|credentials?|(?:api|secret|private)\s+keys?|` +
    String.raw`unsubscrib(?:e|es|ing)|sign(?:s|ing)?[\s-]*in|log(?:s|ging)?[\s-]*in|logins?|` +
    String.raw`envía|enviar|borrar|eliminar|comprar|pagar|envoyer|supprimer|acheter|payer|senden|löschen|kaufen|bezahlen|` +
    String.raw`cancel(?:s|ing|ling)?\s+(?:my\s+|the\s+|your\s+)?(?:subscriptions?|membership|plan|account|order))\b`,
  'i',
);

export const BACKS_OUT =
  /^(cancel|no|not now|don['’]?t\b.*|keep\b.*|close|back|dismiss|never mind|cancelar|cerrar|annuler|fermer|non|abbrechen|schließen|nein)$/i;

export function isRisky(text) {
  return !!text && RISKY.test(String(text));
}

export const MODES = ['dry-run', 'drive', 'guide'];

/**
 * Decides what happens to one command.
 * Returns {action: 'run' | 'simulate' | 'confirm' | 'refuse', reason}.
 * `ctx.mode` is one of MODES. `ctx.focused` is the element that has focus
 * (for a bare `type "..."`), `ctx.elementAt(x, y)` resolves a coordinate tap.
 */
export function gate(cmd, ctx = {}) {
  if (!cmd || cmd.error) return { action: 'refuse', reason: cmd ? cmd.error : 'empty' };
  const mode = ctx.mode || 'dry-run';
  const verb = cmd.verb;
  if (mode === 'guide' && !GUIDE_VERBS.has(verb)) {
    return { action: 'refuse', reason: 'Guide mode shows and never acts' };
  }
  if (!MUTATING.has(verb)) return { action: 'run', reason: '' };

  const a = cmd.args || {};
  let target = a.element || null;
  if (!target && a.x != null && typeof ctx.elementAt === 'function') target = ctx.elementAt(a.x, a.y);
  if (!target && verb === 'type') target = ctx.focused || null;
  if (!target && verb === 'press' && a.key === 'enter') target = ctx.focused || null;

  const reasons = [];
  const name = target ? `${target.name || ''}` : '';
  const backsOut = name && BACKS_OUT.test(name.trim());

  if (verb === 'type') {
    if (/\n/.test(a.text || '')) reasons.push('the text has a line break, which presses Enter');
    if (target && (target.secure || target.role === 'password')) reasons.push('this types into a password field');
  }
  if (verb === 'press' && a.key === 'enter' && target && target.sends) {
    reasons.push(`Enter in ${target.name || 'this field'} sends it`);
  }
  if (!backsOut && (verb === 'tap' || verb === 'double' || verb === 'long' || (verb === 'press' && a.element))) {
    if (isRisky(name)) reasons.push(`"${name}" can send, delete, pay or sign in`);
    else if (target && target.dialog && isRisky(target.dialog)) reasons.push(`it is in a dialog: "${target.dialog}"`);
  }
  if (verb === 'open' && isRisky(a.name)) reasons.push(`opening "${a.name}"`);

  if (mode === 'dry-run') {
    return { action: 'simulate', reason: reasons.length ? `would ask first: ${reasons.join('; ')}` : 'dry run' };
  }
  if (reasons.length) return { action: 'confirm', reason: reasons.join('; ') };
  return { action: 'run', reason: '' };
}

/** Human-readable line for the confirmation pill and the steps list. */
export function describe(cmd) {
  const a = cmd.args || {};
  const el = a.element;
  const what = el ? `${el.role} "${el.name}"` : '';
  switch (cmd.verb) {
    case 'tap': return el ? `Tap ${what}` : `Tap at ${a.x}, ${a.y}`;
    case 'double': return el ? `Double-tap ${what}` : `Double-tap at ${a.x}, ${a.y}`;
    case 'long': return el ? `Long-press ${what}` : `Long-press at ${a.x}, ${a.y}`;
    case 'press': return el ? `Press ${what}` : `Press ${a.key}`;
    case 'type': return el ? `Type "${trim(a.text)}" into ${what}` : `Type "${trim(a.text)}"`;
    case 'focus': return `Focus ${what}`;
    case 'scroll': return `Scroll ${a.dy > 0 ? 'down' : a.dy < 0 ? 'up' : a.dx > 0 ? 'right' : 'left'}`;
    case 'drag': return `Swipe ${a.x},${a.y} → ${a.x2},${a.y2}`;
    case 'open': return `Open ${a.name}`;
    case 'wait': return `Wait ${a.ms} ms`;
    case 'say': return `Say "${trim(a.text, 80)}"`;
    case 'note': return `Note "${trim(a.text, 80)}"`;
    case 'done': return `Done${a.text ? `: ${trim(a.text, 80)}` : ''}`;
    case 'point': return `Point ${el ? `at ${what}` : `at ${a.x}, ${a.y}`}${a.label ? ` "${a.label}"` : ''}`;
    case 'answer': return 'Answer';
    case 'clear': return 'Clear drawings';
    default: return `${cmd.verb[0].toUpperCase()}${cmd.verb.slice(1)}${el ? ` ${what}` : ''}${a.label ? ` "${a.label}"` : ''}`;
  }
}

function trim(s, n = 40) {
  const t = String(s || '').replace(/\n/g, '⏎');
  return t.length > n ? `${t.slice(0, n - 1)}…` : t;
}
