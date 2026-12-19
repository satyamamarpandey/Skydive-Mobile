// The permission model: pure functions over a plain object, no DOM, no
// storage. Everything is off until the user turns it on (deny by default).
//
//   perms = { rev, scannedAt, practice: {id: {enabled, caps, isNew}},
//             real: {slug: {name, catalogId, enabled, caps: {speak}, addedAt}},
//             device: {microphone, camera, liveCamera, screenCapture}, allowUnlisted }

import { PRACTICE_IDS, APP_CAPS, DEFAULT_ON, CAPS, appName, appOffers, REAL_CATALOG, slug } from './apps.js';

const SLUG_RX = /^[a-z0-9][a-z0-9-]{0,39}$/;
const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);
const MAX_REAL = 60;

export function defaultPermissions() {
  return {
    rev: 0,
    scannedAt: null,
    practice: {},
    real: {},
    device: { microphone: true, camera: true, liveCamera: false, screenCapture: false },
    allowUnlisted: false,
  };
}

function cleanName(s) {
  // eslint-disable-next-line no-control-regex
  const t = String(s ?? '').replace(/[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u2028-\u202e\u2060-\u206f\ufeff]/g, '').replace(/\s+/g, ' ').trim();
  return t.slice(0, 40);
}

const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);

/** Builds a clean permissions object from anything. Total: never throws. */
export function normalizePermissions(raw) {
  const out = defaultPermissions();
  try {
    if (!raw || typeof raw !== 'object') return out;
    out.rev = Number.isInteger(raw.rev) && raw.rev >= 0 ? raw.rev : 0;
    out.scannedAt = typeof raw.scannedAt === 'string' ? raw.scannedAt.slice(0, 40) : null;
    const prac = raw.practice && typeof raw.practice === 'object' ? raw.practice : {};
    for (const id of PRACTICE_IDS) {
      if (!own(prac, id)) continue;
      const r = prac[id];
      if (!r || typeof r !== 'object') continue;
      const enabled = r.enabled === true;
      const caps = {};
      const rc = r.caps && typeof r.caps === 'object' ? r.caps : {};
      for (const c of APP_CAPS[id]) caps[c] = enabled && own(rc, c) && rc[c] === true;
      out.practice[id] = { enabled, caps, isNew: r.isNew === true };
    }
    const real = raw.real && typeof raw.real === 'object' ? raw.real : {};
    let n = 0;
    for (const key of Object.keys(real)) {
      if (n >= MAX_REAL) break;
      if (FORBIDDEN_KEYS.has(key) || !SLUG_RX.test(key)) continue;
      const r = real[key];
      if (!r || typeof r !== 'object') continue;
      const name = cleanName(r.name);
      if (!name) continue;
      const cat = typeof r.catalogId === 'string' && REAL_CATALOG.some((c) => c.id === r.catalogId) ? r.catalogId : null;
      const enabled = r.enabled === true;
      out.real[key] = {
        name,
        catalogId: cat,
        enabled,
        caps: { speak: enabled && !!r.caps && r.caps.speak === true },
        addedAt: Number.isFinite(r.addedAt) ? r.addedAt : 0,
      };
      n++;
    }
    const dev = raw.device && typeof raw.device === 'object' ? raw.device : {};
    out.device.microphone = dev.microphone !== false;
    out.device.camera = dev.camera !== false;
    out.device.liveCamera = dev.liveCamera === true; // I16: off until the user turns it on
    out.device.screenCapture = dev.screenCapture === true; // I16 (P3-2): off until the user turns it on
    out.allowUnlisted = raw.allowUnlisted === true;
  } catch {
    return defaultPermissions();
  }
  return out;
}

const bump = (p) => ({ ...p, rev: p.rev + 1 });
const clone = (p) => normalizePermissions(p);

// ---------- queries ----------
export function appEnabled(p, id) {
  return !!p && typeof p === 'object' && !!p.practice && own(p.practice, id) && p.practice[id].enabled === true;
}

export function can(p, id, cap) {
  return appEnabled(p, id) && appOffers(id, cap) && p.practice[id].caps?.[cap] === true;
}

/** May Guide explain a screenshot the user says is from `key` ('other' = not in the list)? */
export function canGuide(p, key) {
  if (!p || typeof p !== 'object') return false;
  if (key === '@camera') return !!p.device && p.device.liveCamera === true; // the live camera has its own switch (I16)
  if (key === 'other') return p.allowUnlisted === true;
  return !!key && !!p.real && own(p.real, key) && p.real[key].enabled === true;
}

export function canSpeak(p, key) {
  return canGuide(p, key) && key !== 'other' && p.real[key].caps?.speak === true;
}

/**
 * E21: may a reply be spoken aloud on this surface? The practice phone and the camera: yes. A screenshot: only if that
 * app's "speak" permission is on. (A captured window is a screenshot.)
 */
export function maySpeak(p, surface, appKey = '') {
  if (surface === 'phone' || surface === 'camera') return true;
  return surface === 'photo' && canSpeak(p, appKey);
}

export function enabledPracticeIds(p) {
  return PRACTICE_IDS.filter((id) => appEnabled(p, id));
}

/** Test helper: everything on. */
export function allowAll() {
  const p = defaultPermissions();
  for (const id of PRACTICE_IDS) {
    p.practice[id] = { enabled: true, caps: Object.fromEntries(APP_CAPS[id].map((c) => [c, true])), isNew: false };
  }
  return p;
}

// ---------- mutators (pure: return a new object, rev + 1) ----------
export function reconcile(p, scannedIds, now = new Date()) {
  const first = !p.scannedAt;
  const q = clone(p);
  const ids = PRACTICE_IDS.filter((id) => scannedIds.includes(id));
  for (const id of ids) {
    if (!q.practice[id]) q.practice[id] = { enabled: false, caps: Object.fromEntries(APP_CAPS[id].map((c) => [c, false])), isNew: !first };
  }
  for (const id of Object.keys(q.practice)) if (!ids.includes(id)) delete q.practice[id];
  q.scannedAt = now.toISOString();
  q.rev = p.rev + 1;
  return q;
}

export function setApp(p, id, enabled) {
  if (!APP_CAPS[id]) return p;
  const q = clone(p);
  q.rev = p.rev + 1;
  const caps = Object.fromEntries(APP_CAPS[id].map((c) => [c, false]));
  if (enabled) for (const c of DEFAULT_ON[id]) caps[c] = true;
  q.practice[id] = { enabled: !!enabled, caps, isNew: false };
  return q;
}

export function setCap(p, id, cap, on) {
  if (!appEnabled(p, id) || !appOffers(id, cap)) return p;
  const q = clone(p);
  q.practice[id].caps[cap] = on === true;
  q.practice[id].isNew = false;
  q.rev = p.rev + 1;
  return q;
}

export function applyRecommended(p) {
  let q = p;
  if (!PRACTICE_IDS.every((id) => q.practice[id])) q = reconcile(q, PRACTICE_IDS);
  for (const id of PRACTICE_IDS) q = setApp(q, id, true);
  return q;
}

export function addRealApp(p, name, catalogId = null) {
  const clean = cleanName(name);
  if (!clean) return p;
  if (Object.keys(p.real).length >= MAX_REAL) return p;
  const cat = catalogId ? REAL_CATALOG.find((c) => c.id === catalogId) : null;
  if (cat && p.real[cat.id]) return p;
  let key = slug(clean);
  if (cat) key = cat.id;
  else if (p.real[key]) {
    let i = 2;
    while (p.real[`${key.slice(0, 36)}-${i}`]) i++;
    key = `${key.slice(0, 36)}-${i}`;
  }
  const q = clone(p);
  q.real[key] = { name: clean, catalogId: cat ? cat.id : null, enabled: true, caps: { speak: !(cat && cat.sensitive) }, addedAt: Date.now() };
  q.rev = p.rev + 1;
  return q;
}

export function removeRealApp(p, key) {
  if (!own(p.real, key)) return p;
  const q = clone(p);
  delete q.real[key];
  q.rev = p.rev + 1;
  return q;
}

export function setRealApp(p, key, enabled) {
  if (!own(p.real, key)) return p;
  const q = clone(p);
  const cat = REAL_CATALOG.find((c) => c.id === q.real[key].catalogId);
  q.real[key].enabled = !!enabled;
  q.real[key].caps.speak = !!enabled && !(cat && cat.sensitive);
  q.rev = p.rev + 1;
  return q;
}

export function setRealCap(p, key, cap, on) {
  if (!own(p.real, key) || cap !== 'speak' || !p.real[key].enabled) return p;
  const q = clone(p);
  q.real[key].caps.speak = on === true;
  q.rev = p.rev + 1;
  return q;
}

export function setDevice(p, which, on) {
  if (which !== 'microphone' && which !== 'camera' && which !== 'liveCamera' && which !== 'screenCapture') return p;
  const q = clone(p);
  q.device[which] = on === true;
  q.rev = p.rev + 1;
  return q;
}

export function setAllowUnlisted(p, on) {
  const q = clone(p);
  q.allowUnlisted = on === true;
  q.rev = p.rev + 1;
  return q;
}

export function revokeAll(p) {
  const q = clone(p);
  for (const id of Object.keys(q.practice)) {
    q.practice[id].enabled = false;
    for (const c of Object.keys(q.practice[id].caps)) q.practice[id].caps[c] = false;
    q.practice[id].isNew = false;
  }
  for (const k of Object.keys(q.real)) {
    q.real[k].enabled = false;
    q.real[k].caps.speak = false;
  }
  q.device.microphone = false;
  q.device.camera = false;
  q.device.liveCamera = false;
  q.device.screenCapture = false;
  q.allowUnlisted = false;
  q.rev = p.rev + 1;
  return q;
}

// ---------- what the model sees ----------
/**
 * The model view of a raw screen. Pure. Element ids are not renumbered.
 * Returned elements are copies; the non-enumerable `node` is carried over so
 * the surface can still find the DOM node.
 */
export function viewScreen(raw, policy) {
  if (!raw || raw.kind === 'photo') return raw;
  const front = raw.appId || 'home';
  const copy = (e) => {
    const c = { ...e };
    if (e.node !== undefined) Object.defineProperty(c, 'node', { value: e.node, enumerable: false });
    return c;
  };
  if (front !== 'home' && !appEnabled(policy, front)) {
    return { ...raw, app: appName(front), blocked: true, elements: [] };
  }
  const els = raw.elements || [];
  if (front === 'home') {
    return { ...raw, elements: els.filter((e) => !e.opens || appEnabled(policy, e.opens)).map(copy) };
  }
  if (can(policy, front, 'read')) return { ...raw, elements: els.map(copy) };
  return {
    ...raw,
    app: appName(front),
    redacted: true,
    elements: els.map((e) => {
      const c = copy(e);
      if (e.sens) {
        c.name = '[hidden]';
        delete c.value;
        c.hidden = true;
      }
      return c;
    }),
  };
}

/** The "access" block of the turn message (advisory; the gate is the control). */
export function accessSummary(p) {
  const on = [];
  const off = [];
  for (const id of PRACTICE_IDS) {
    if (appEnabled(p, id)) {
      const caps = APP_CAPS[id].filter((c) => can(p, id, c)).map((c) => CAPS[c].label.toLowerCase());
      on.push(`${appName(id)} (${caps.join(', ') || 'no actions'})`);
    } else off.push(appName(id));
  }
  const lines = [];
  lines.push(on.length ? `Apps you may use: ${on.join(', ')}.` : 'Apps you may use: none.');
  if (off.length) lines.push(`Not permitted, do not open or use: ${off.join(', ')}.`);
  lines.push('If the task needs an app or an action that is not permitted, do not look for another way. Write say "This needs <permission> for <App>." and then done "blocked".');
  return lines.join('\n');
}
