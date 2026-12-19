// Safety gate: every command passes here before it runs. This is the only
// place that decides whether a command runs.
//
// Ported in spirit from Freefall's src/freefall/safety/gate.py and
// decide/local.py (MIT), extended with per-app permissions:
//   1. Mode. Guide shows and never acts: every acting verb is refused in code.
//   2. Permissions (phone surface, fail closed): the front app and the app a
//      tap would open must be enabled, and the capability the target needs
//      (act, send, call, delete, pay, camera, microphone, settings) must be on.
//      A refusal is terminal for the run (code starts with "perm:").
//   3. Risk: structural labels from the practice phone first, then a word
//      fallback on the (normalised) name and dialog text. Risky steps need a
//      confirmation every time, even with the capability on.
//   4. Dry-run plans every action and runs none of them.

import { MUTATING, GUIDE_VERBS } from './commands.js';
import { appEnabled, can } from './permissions.js';
import { CAPS, appName, appOffers, resolveApp } from './apps.js';

const SEND = String.raw`send(?:s|ing)?|submit(?:s|ting)?|submissions?|repl(?:y|ies|ying)|forward(?:s|ing)?|publish(?:es|ing)?|post(?:s|ing)?|tweet(?:s|ing)?|envía|enviar|envoyer|senden`;
const DELETE =
  String.raw`delet(?:e|es|ing|ions?)|remov(?:e|es|ing|al)|eras(?:e|es|ing|ure)|trash(?:es|ing)?|empty(?:ing)?\s+(?:the\s+)?trash|permanently|wipe|factory\s+reset|uninstall(?:s|ing)?|` +
  String.raw`unsubscrib(?:e|es|ing)|borrar|eliminar|supprimer|löschen|` +
  String.raw`cancel(?:s|ing|ling)?\s+(?:my\s+|the\s+|your\s+)?(?:subscriptions?|membership|plan|account|order)`;
const PAY =
  String.raw`buy(?:s|ing)?|purchas(?:e|es|ing)|pay(?:s|ing)?|payments?|checkout|plac(?:e|es|ing)\s+(?:an?\s+|the\s+|your\s+)?orders?|order\s+now|transfer(?:s|ring)?|comprar|pagar|acheter|payer|kaufen|bezahlen`;
const CRED = String.raw`passwords?|passcodes?|pins?|credentials?|(?:api|secret|private)\s+keys?|sign(?:s|ing)?[\s-]*in|log(?:s|ging)?[\s-]*in|logins?`;
const CALL = String.raw`call(?:s|ing)?|dial(?:s|ing)?`;
const wrap = (s) => new RegExp(String.raw`\b(${s})\b`, 'i');

export const RISK_SEND = wrap(SEND);
export const RISK_DELETE = wrap(DELETE);
export const RISK_PAY = wrap(PAY);
export const RISK_CRED = wrap(CRED);
export const RISK_CALL = wrap(CALL);
// The union, so isRisky() keeps working.
export const RISKY = wrap([SEND, DELETE, PAY, CRED, CALL].join('|'));

export const BACKS_OUT =
  /^(cancel|no|not now|don['’]?t\b.*|keep\b.*|close|back|dismiss|never mind|cancelar|cerrar|annuler|fermer|non|abbrechen|schließen|nein)$/i;
const LEADING_BACK = /^(cancelar|cancel|not now|never mind|don['’]?t|dismiss|cerrar|close|annuler|fermer|abbrechen|schließen|keep|back|non|nein|no)\b/i;

export function isRisky(text) {
  return !!text && RISKY.test(String(text));
}

/** NFKC, no format or control characters, single spaces. */
export function normText(s) {
  return String(s ?? '')
    .normalize('NFKC')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/[\p{Cf}\p{Cc}]/gu, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function classify(text) {
  const t = normText(text);
  if (!t) return null;
  if (RISK_SEND.test(t)) return 'send';
  if (RISK_DELETE.test(t)) return 'delete';
  if (RISK_PAY.test(t)) return 'pay';
  if (RISK_CRED.test(t)) return 'credentials';
  if (RISK_CALL.test(t)) return 'call';
  return null;
}

function backsOut(name) {
  if (!name || !BACKS_OUT.test(name)) return false;
  return !classify(name.replace(LEADING_BACK, ''));
}

export const MODES = ['dry-run', 'drive', 'guide'];

const STRUCTURAL = new Set(['send', 'call', 'delete', 'pay', 'camera', 'microphone']);
const PHRASE = {
  send: 'sends a message',
  call: 'places a call',
  delete: 'deletes something',
  pay: 'places an order',
  camera: 'attaches a photo',
  microphone: 'records a voice message',
  credentials: 'involves a password or sign-in',
};

const enterRiskOf = (el) => (el ? el.enterRisk || (el.sends ? 'send' : '') || '' : '');

/** What a command lands on and what it needs. Returns {cap, confirm, reasons}. */
function riskOf(cmd, T, focused) {
  const a = cmd.args || {};
  const verb = cmd.verb;
  const reasons = [];
  let cap = null;
  let confirm = false;
  const clicks = verb === 'tap' || verb === 'double' || verb === 'long' || (verb === 'press' && a.element);

  if (verb === 'type') {
    const field = a.element ? T : focused || T;
    if (/\n/.test(a.text || '')) {
      reasons.push('the text has a line break, which presses Enter');
      const er = enterRiskOf(field);
      if (er) cap = er;
    }
    if (field && (field.secure || field.role === 'password')) reasons.push('this types into a password field');
  }
  if (verb === 'press' && a.key === 'enter') {
    const er = enterRiskOf(focused);
    if (er) {
      cap = er;
      reasons.push(`Enter in ${focused.name || 'this field'} ${PHRASE[er] ? PHRASE[er] : 'sends it'}`);
    }
  }
  if (clicks && T) {
    const name = normText(T.name);
    if (T.risk === 'none') {
      /* labelled as harmless: the word fallback is not applied */
    } else if (T.risk === 'settings') {
      cap = 'settings';
    } else if (STRUCTURAL.has(T.risk)) {
      cap = T.risk;
      reasons.push(`"${name}" ${PHRASE[T.risk]}`);
    } else if (!backsOut(name)) {
      let c = classify(name);
      let via = name;
      if (!c && T.dialog) { c = classify(T.dialog); via = `dialog: ${normText(T.dialog)}`; }
      if (c === 'credentials') reasons.push(`"${name}" involves a password or sign-in`);
      else if (c) { cap = c; reasons.push(`"${name}" can ${c === 'pay' ? 'pay' : c} (${via})`); }
    }
  }
  if (reasons.length) confirm = true;
  return { cap, confirm, reasons };
}

const refuse = (reason, code, extra = {}) => ({ action: 'refuse', reason, code, ...extra });

/**
 * Decides what happens to one command.
 * Returns {action: 'run' | 'simulate' | 'confirm' | 'refuse', reason, code, app, cap, risk}.
 * ctx: {mode, policy, app (front app id), target (live Target or null),
 *       focused, surface ('phone'|'photo'), elementAt(x, y) (legacy)}.
 */
export function gate(cmd, ctx = {}) {
  if (!cmd || cmd.error) return refuse(cmd ? cmd.error : 'empty', 'parse');
  const mode = ctx.mode || 'dry-run';
  const verb = cmd.verb;
  if (mode === 'guide' && !GUIDE_VERBS.has(verb)) return refuse('Guide mode shows and never acts', 'mode:guide');
  if (!MUTATING.has(verb)) return { action: 'run', reason: '', code: '' };
  if (ctx.surface === 'photo') return refuse('A screenshot cannot be tapped', 'mode:photo');

  // ---------- permission stage (fail closed) ----------
  const P = ctx.policy;
  if (!P || typeof P !== 'object') return refuse('Permissions could not be read, so nothing runs.', 'perm:policy');
  const a = cmd.args || {};
  let T = ctx.target;
  if (T === undefined) {
    T = a.element || null;
    if (!T && a.x != null && typeof ctx.elementAt === 'function') T = ctx.elementAt(a.x, a.y);
  }
  const focused = ctx.focused || null;
  const F = typeof ctx.app === 'string' ? ctx.app : '';
  const notPermitted = (id) => refuse(`${appName(id)} is not permitted. Turn it on in Apps & permissions.`, 'perm:app', { app: id });
  const lacks = (cap, id) => refuse(`${appName(id)} does not have "${CAPS[cap].label}" permission.`, `perm:${cap}`, { app: id, cap });

  let skipToRisk = false;
  if (verb === 'press' && a.key === 'home') skipToRisk = true;
  else if (T && T.system === 'home') skipToRisk = true;
  else if (verb === 'open') {
    const A = resolveApp(a.name);
    if (A === 'home' || A === null) skipToRisk = true;
    else if (!appEnabled(P, A)) return notPermitted(A);
    else skipToRisk = true;
  }

  let risk = { cap: null, confirm: false, reasons: [] };
  if (!skipToRisk) {
    if (!F) return refuse('Permissions could not be read, so nothing runs.', 'perm:policy');
    if (F !== 'home' && !appEnabled(P, F)) return notPermitted(F);
    if (T && T.opens && !appEnabled(P, T.opens)) return notPermitted(T.opens);
    if (F !== 'home') {
      if (!can(P, F, 'act')) return lacks('act', F);
      risk = riskOf(cmd, T, focused);
      if (risk.cap && appOffers(F, risk.cap) && !can(P, F, risk.cap)) return lacks(risk.cap, F);
    } else {
      risk = riskOf(cmd, T, focused);
      risk.cap = null; // nothing risky is reachable from the home screen itself
    }
  }

  const reasonText = risk.reasons.join('; ');
  const meta = { app: F, cap: risk.cap, risk: risk.cap || '' };
  if (mode === 'dry-run') {
    return { action: 'simulate', reason: risk.confirm ? `would ask first: ${reasonText}` : 'dry run', code: '', ...meta };
  }
  if (risk.confirm) return { action: 'confirm', reason: reasonText, code: '', ...meta };
  return { action: 'run', reason: '', code: '', ...meta };
}

/** Human-readable line for the confirmation pill and the steps list. */
export function describe(cmd, target = null) {
  const a = cmd.args || {};
  const el = a.element || (['tap', 'double', 'long'].includes(cmd.verb) ? target : null);
  const what = el ? `${el.role} "${el.name}"` : '';
  const tgt = a.element || target;
  switch (cmd.verb) {
    case 'tap': return el ? `Tap ${what}` : `Tap at ${a.x}, ${a.y}`;
    case 'double': return el ? `Double-tap ${what}` : `Double-tap at ${a.x}, ${a.y}`;
    case 'long': return el ? `Long-press ${what}` : `Long-press at ${a.x}, ${a.y}`;
    case 'press': return a.element ? `Press ${what}` : `Press ${a.key}`;
    case 'type': return tgt ? `Type "${trim(a.text)}" into ${tgt.role} "${tgt.name}"` : `Type "${trim(a.text)}"`;
    case 'focus': return `Focus ${what}`;
    case 'scroll': return `Scroll ${a.dy > 0 ? 'down' : a.dy < 0 ? 'up' : a.dx > 0 ? 'right' : 'left'}`;
    case 'drag': return `Swipe ${a.x},${a.y} → ${a.x2},${a.y2}`;
    case 'open': return `Open ${a.name}`;
    case 'wait': return `Wait ${a.ms} ms`;
    case 'say': return `Say "${trim(a.text, 80)}"`;
    case 'note': return `Note "${trim(a.text, 80)}"`;
    case 'done': return `Done${a.text ? `: ${trim(a.text, 80)}` : ''}`;
    case 'point': return `Point ${a.element ? `at ${what}` : `at ${a.x}, ${a.y}`}${a.label ? ` "${a.label}"` : ''}`;
    case 'answer': return 'Answer';
    case 'clear': return 'Clear drawings';
    default: return `${cmd.verb[0].toUpperCase()}${cmd.verb.slice(1)}${a.element ? ` ${what}` : ''}${a.label ? ` "${a.label}"` : ''}`;
  }
}

function trim(s, n = 40) {
  const t = String(s || '').replace(/\n/g, '⏎');
  return t.length > n ? `${t.slice(0, n - 1)}…` : t;
}
