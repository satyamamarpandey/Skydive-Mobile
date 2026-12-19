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

import { displayText, fold, matchForms, mixedScript } from './textnorm.js';
import { RISK_WORDS, BACK_WORDS, NO_SPACE } from './risk-words.js';
import { iso, t as L } from './i18n.js';

const escapeRe = (w) => w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/\s+/g, String.raw`\s+`);
const BOUND = (alts) => new RegExp(String.raw`(?<![\p{L}\p{M}\p{N}])(?:${alts})(?![\p{L}\p{M}\p{N}])`, 'iu');
const SUBSTR = (alts) => (alts ? new RegExp(`(?:${alts})`, 'u') : null);

// Compiled once: every shipped language is active at once, whatever the UI language (I12).
function compile(category) {
  const spaced = [];
  const unspaced = [];
  for (const [lang, v] of Object.entries(RISK_WORDS[category])) {
    if (typeof v === 'string') spaced.push(v);
    else for (const w of v) (NO_SPACE.has(lang) ? unspaced : spaced).push(escapeRe(w));
  }
  return { alts: spaced.join('|'), bounded: BOUND(spaced.join('|')), loose: SUBSTR(unspaced.join('|')) };
}
const COMPILED = Object.fromEntries(Object.keys(RISK_WORDS).map((c) => [c, compile(c)]));
const ORDER = ['send', 'delete', 'pay', 'credentials', 'call'];

export const RISK_SEND = COMPILED.send.bounded;
export const RISK_DELETE = COMPILED.delete.bounded;
export const RISK_PAY = COMPILED.pay.bounded;
export const RISK_CRED = COMPILED.credentials.bounded;
export const RISK_CALL = COMPILED.call.bounded;
// The union, so isRisky() keeps working.
export const RISKY = BOUND(ORDER.map((c) => COMPILED[c].alts).join('|'));

export const BACKS_OUT =
  /^(cancel|no|not now|don['’]?t\b.*|keep\b.*|close|back|dismiss|never mind)$/i;
const LEADING_BACK = /^(cancel|not now|never mind|don['’]?t|dismiss|close|keep|back|no)\b/i;
const BACK_SET = new Set(Object.values(BACK_WORDS).flat());

export { displayText as normText };

/** The category of risk a text names, in any shipped language, or null. */
export function classify(text) {
  if (!text) return null;
  for (const form of matchForms(text)) {
    if (!form) continue;
    for (const c of ORDER) {
      const { bounded, loose } = COMPILED[c];
      if (bounded.test(form) || (loose && loose.test(form))) return c;
    }
  }
  return null;
}

export function isRisky(text) {
  return classify(text) !== null;
}

function backsOut(name) {
  const t = displayText(name);
  if (!t || mixedScript(t)) return false;
  if (BACKS_OUT.test(t) && !classify(t.replace(LEADING_BACK, ''))) return true;
  return BACK_SET.has(fold(t)) && classify(t) === null;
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

const R = (code, text, params = {}) => ({ code, text, params });

/**
 * What a command lands on and what it needs. Returns {cap, confirm, reasons}.
 * Each reason is {code, params, text}: a stable code for the interface, English text for the model and the log.
 * On the phone surface an actionable target without a structural risk label never runs without a
 * confirmation (I12, E22): labelled controls are always gated, unlabelled controls always ask.
 */
function riskOf(cmd, T, focused, surface) {
  const a = cmd.args || {};
  const verb = cmd.verb;
  const reasons = [];
  let cap = null;
  const clicks = verb === 'tap' || verb === 'double' || verb === 'long' || (verb === 'press' && a.element);

  if (verb === 'type') {
    const field = a.element ? T : focused || T;
    if (/\n/.test(a.text || '')) {
      reasons.push(R('linebreak', 'the text has a line break, which presses Enter'));
      const er = enterRiskOf(field);
      if (er) cap = er;
    }
    if (field && (field.secure || field.role === 'password')) reasons.push(R('secure-field', 'this types into a password field'));
  }
  if (verb === 'press' && a.key === 'enter') {
    const er = enterRiskOf(focused);
    if (er) {
      cap = er;
      reasons.push(R(`enter:${er}`, `Enter in ${displayText(focused.name) || 'this field'} ${PHRASE[er] ? PHRASE[er] : 'sends it'}`, { name: displayText(focused.name) }));
    }
  }
  if (clicks && T) {
    const name = displayText(T.name);
    if (T.risk === 'none') {
      /* labelled as harmless: the word fallback is not applied */
    } else if (T.risk === 'settings') {
      cap = 'settings';
    } else if (STRUCTURAL.has(T.risk)) {
      cap = T.risk;
      reasons.push(R(`label:${T.risk}`, `"${name}" ${PHRASE[T.risk]}`, { name }));
    } else {
      // No (known) label: judge the words, in every shipped language.
      let c = classify(name);
      let via = name;
      if (!c && T.dialog) { c = classify(T.dialog); via = `dialog: ${displayText(T.dialog)}`; }
      if (backsOut(name)) c = null; // removes the capability need, not the confirmation
      if (c === 'credentials') reasons.push(R('credentials', `"${name}" involves a password or sign-in`, { name }));
      else if (c) { cap = c; reasons.push(R(`word:${c}`, `"${name}" can ${c === 'pay' ? 'pay' : c} (${via})`, { category: c, name })); }
      if (mixedScript(name)) reasons.push(R('mixed-script', `"${name}" mixes alphabets, which can hide what it does`, { name }));
      if (surface === 'phone') reasons.push(R('unlabelled', 'this control has no safety label'));
    }
  }
  return { cap, confirm: reasons.length > 0, reasons };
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
      risk = riskOf(cmd, T, focused, ctx.surface);
      if (risk.cap && appOffers(F, risk.cap) && !can(P, F, risk.cap)) return lacks(risk.cap, F);
    } else {
      risk = riskOf(cmd, T, focused, ctx.surface);
      risk.cap = null; // nothing risky is reachable from the home screen itself
    }
  }

  const reasonText = risk.reasons.map((r) => r.text).join('; ');
  const meta = { app: F, cap: risk.cap, risk: risk.cap || '', reasons: risk.reasons.map(({ code, params }) => ({ code, params })) };
  if (mode === 'dry-run') {
    return { action: 'simulate', reason: risk.confirm ? `would ask first: ${reasonText}` : 'dry run', code: '', ...meta };
  }
  if (risk.confirm) return { action: 'confirm', reason: reasonText, code: '', ...meta };
  return { action: 'run', reason: '', code: '', ...meta };
}

const NAME_MAX = 80;
const T_ = (text) => ({ text });
const N_ = (name, max = NAME_MAX) => ({ name: cut(displayText(String(name ?? '').replace(/\n/g, '⏎')), max) });

/**
 * The description of a command as parts: {text} for fixed words, {name} for anything that came from the
 * screen or the model. The interface wraps each {name} in <bdi> so bidi controls cannot reorder the sentence.
 */
export function describeParts(cmd, target = null) {
  const a = cmd.args || {};
  const el = a.element || (['tap', 'double', 'long'].includes(cmd.verb) ? target : null);
  const what = el ? [T_(`${el.role} "`), N_(el.name), T_('"')] : [];
  const tgt = a.element || target;
  switch (cmd.verb) {
    case 'tap': return el ? [T_('Tap '), ...what] : [T_(`Tap at ${a.x}, ${a.y}`)];
    case 'double': return el ? [T_('Double-tap '), ...what] : [T_(`Double-tap at ${a.x}, ${a.y}`)];
    case 'long': return el ? [T_('Long-press '), ...what] : [T_(`Long-press at ${a.x}, ${a.y}`)];
    case 'press': return a.element ? [T_('Press '), ...what] : [T_(`Press ${a.key}`)];
    case 'type': return tgt ? [T_('Type "'), N_(a.text, 40), T_(`" into ${tgt.role} "`), N_(tgt.name), T_('"')] : [T_('Type "'), N_(a.text, 40), T_('"')];
    case 'focus': return [T_('Focus '), ...what];
    case 'scroll': return [T_(`Scroll ${a.dy > 0 ? 'down' : a.dy < 0 ? 'up' : a.dx > 0 ? 'right' : 'left'}`)];
    case 'drag': return [T_(`Swipe ${a.x},${a.y} → ${a.x2},${a.y2}`)];
    case 'open': return [T_('Open '), N_(a.name)];
    case 'wait': return [T_(`Wait ${a.ms} ms`)];
    case 'say': return [T_('Say "'), N_(a.text), T_('"')];
    case 'note': return [T_('Note "'), N_(a.text), T_('"')];
    case 'done': return a.text ? [T_('Done: '), N_(a.text)] : [T_('Done')];
    case 'point': return [T_(`Point ${a.element ? 'at ' : `at ${a.x}, ${a.y}`}`), ...(a.element ? what : []), ...(a.label ? [T_(' "'), N_(a.label), T_('"')] : [])];
    case 'answer': return [T_('Answer')];
    case 'clear': return [T_('Clear drawings')];
    default: return [T_(`${cmd.verb[0].toUpperCase()}${cmd.verb.slice(1)}${a.element ? ' ' : ''}`), ...(a.element ? what : []), ...(a.label ? [T_(' "'), N_(a.label), T_('"')] : [])];
  }
}

/**
 * The same description as a localisation key and parameters: t(key, params) in the interface.
 * Text from the screen or the model is wrapped with iso() so the page can put it in <bdi>.
 */
export function describeI18n(cmd, target = null) {
  const a = cmd.args || {};
  const el = a.element || (['tap', 'double', 'long'].includes(cmd.verb) ? target : null);
  const role = (r) => L(`role.${['button', 'textfield', 'switch', 'row', 'text', 'heading', 'app'].includes(r) ? r : 'element'}`);
  const nm = (x, max = NAME_MAX) => iso(cut(displayText(String(x ?? '').replace(/\n/g, '⏎')), max));
  const withEl = (key, extra = {}) => ({ key, params: { role: role(el.role), name: nm(el.name), ...extra } });
  const tgt = a.element || target;
  switch (cmd.verb) {
    case 'tap': case 'double': case 'long':
      return el ? withEl(`desc.${cmd.verb}.el`) : { key: `desc.${cmd.verb}.xy`, params: { x: a.x, y: a.y } };
    case 'press': return a.element ? withEl('desc.press.el') : { key: 'desc.press.key', params: { key: a.key } };
    case 'type': return tgt ? { key: 'desc.type.into', params: { text: nm(a.text, 40), role: role(tgt.role), name: nm(tgt.name) } } : { key: 'desc.type.plain', params: { text: nm(a.text, 40) } };
    case 'focus': return el ? withEl('desc.focus') : { key: 'desc.other', params: { verb: 'Focus' } };
    case 'scroll': return { key: `desc.scroll.${a.dy > 0 ? 'down' : a.dy < 0 ? 'up' : a.dx > 0 ? 'right' : 'left'}`, params: {} };
    case 'drag': return { key: 'desc.drag', params: { x: a.x, y: a.y, x2: a.x2, y2: a.y2 } };
    case 'open': return { key: 'desc.open', params: { name: nm(a.name) } };
    case 'wait': return { key: 'desc.wait', params: { ms: a.ms } };
    case 'say': return { key: 'desc.say', params: { text: nm(a.text) } };
    case 'note': return { key: 'desc.note', params: { text: nm(a.text) } };
    case 'done': return a.text ? { key: 'desc.done.with', params: { text: nm(a.text) } } : { key: 'desc.done', params: {} };
    case 'point': return el || a.element ? { key: 'desc.point.el', params: { role: role((a.element || el).role), name: nm((a.element || el).name) } } : { key: 'desc.point.xy', params: { x: a.x, y: a.y } };
    case 'answer': return { key: 'desc.answer', params: {} };
    case 'clear': return { key: 'desc.clear', params: {} };
    default: return { key: 'desc.other', params: { verb: describe(cmd, target) } };
  }
}

/** Human-readable line for the confirmation pill and the steps list. */
export function describe(cmd, target = null) {
  return describeParts(cmd, target).map((p) => p.text ?? p.name).join('');
}

function cut(t, n) {
  return t.length > n ? `${t.slice(0, n - 1)}…` : t;
}
