// Updraft: wires the practice phone, the overlay, the agent, voice and the
// install flow to the page.

import { PracticePhone, SCREEN_W, SCREEN_H } from './sandbox.js';
import { Overlay } from './overlay.js';
import { Agent } from './agent.js';
import { PROVIDERS, egress } from './providers.js';
import { load, save, forgetKeys } from './store.js';
import { Voice, speak, stopSpeaking, speechSupported } from './voice.js';
import { initInstall, canPrompt, promptInstall, onInstallChange, isStandalone, platform, STEPS } from './install.js';
import { describe } from './safety.js';

export const VERSION = '1.0.0';
const $ = (id) => document.getElementById(id);
const settings = load();
const PACE = { slow: 650, normal: 300, fast: 90 };

// ---------- surfaces ----------
const phoneEl = $('phone');
const phone = new PracticePhone(phoneEl);
const phoneOverlay = new Overlay($('overlay-phone'));
phoneOverlay.setSize(SCREEN_W, SCREEN_H);

const photoOverlay = new Overlay($('overlay-photo'));
const photo = {
  dataUrl: null,
  width: 0,
  height: 0,
  snapshot() { return { kind: 'photo', width: this.width, height: this.height }; },
  image() { return { dataUrl: this.dataUrl }; },
  execute() { return { ok: false, text: 'a screenshot cannot be tapped' }; },
  elementAt() { return null; },
  focused() { return null; },
};
let surface = 'phone';

function fitPhone() {
  const device = $('device');
  const stack = $('phone-stack');
  const r = device.getBoundingClientRect();
  const s = Math.max(0.3, Math.min(r.width / SCREEN_W, r.height / SCREEN_H, 1.4));
  stack.style.transform = `scale(${s})`;
  stack.style.width = `${SCREEN_W}px`;
  stack.style.height = `${SCREEN_H}px`;
  device.style.setProperty('--phone-w', `${SCREEN_W * s}px`);
  device.style.setProperty('--phone-h', `${SCREEN_H * s}px`);
}
new ResizeObserver(fitPhone).observe($('device'));
window.addEventListener('resize', fitPhone);

// ---------- UI pieces ----------
const stepsEl = $('steps');
const STATUS_TEXT = { idle: 'Ready', listening: 'Listening…', thinking: 'Thinking…', working: 'Working…', paused: 'Waiting', error: 'Something went wrong', done: 'Done' };
const ICON = { ok: '✓', planned: '◌', refused: '⛔', error: '!', cancelled: '✕' };

function setStatus(state, text) {
  $('status-dot').className = `status-dot ${state}`;
  $('status-text').textContent = text || STATUS_TEXT[state] || state;
}

function addStep({ desc, status, detail }) {
  const li = document.createElement('li');
  li.className = `step ${status}`;
  li.innerHTML = `<span class="step-icon">${ICON[status] || '·'}</span><span class="step-desc"></span>${detail ? '<small></small>' : ''}`;
  li.querySelector('.step-desc').textContent = desc;
  if (detail) li.querySelector('small').textContent = detail;
  stepsEl.appendChild(li);
  $('steps-count').textContent = `${stepsEl.children.length} steps`;
  li.scrollIntoView?.({ block: 'nearest' });
}

let bubbleTimer;
function say(text) {
  const b = $('bubble');
  b.textContent = text;
  b.hidden = false;
  clearTimeout(bubbleTimer);
  bubbleTimer = setTimeout(() => { b.hidden = true; }, Math.max(4000, text.length * 70));
  if (settings.speakReplies) speak(text, settings.language);
}

// A small, safe Markdown subset for the answer card: headings, lists, bold.
function renderMarkdown(md) {
  const esc = (s) => s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
  const inline = (s) => esc(s).replace(/\*\*(.+?)\*\*/g, '<b>$1</b>').replace(/`(.+?)`/g, '<code>$1</code>');
  const out = [];
  let list = null;
  const close = () => { if (list) { out.push(`</${list}>`); list = null; } };
  for (const line of String(md).split('\n')) {
    let m;
    if ((m = /^#{1,3}\s+(.*)$/.exec(line))) { close(); out.push(`<h3>${inline(m[1])}</h3>`); }
    else if ((m = /^\s*\d+[.)]\s+(.*)$/.exec(line))) { if (list !== 'ol') { close(); out.push('<ol>'); list = 'ol'; } out.push(`<li>${inline(m[1])}</li>`); }
    else if ((m = /^\s*[-*•]\s+(.*)$/.exec(line))) { if (list !== 'ul') { close(); out.push('<ul>'); list = 'ul'; } out.push(`<li>${inline(m[1])}</li>`); }
    else if (!line.trim()) close();
    else { close(); out.push(`<p>${inline(line)}</p>`); }
  }
  close();
  return out.join('');
}

function showAnswer(md) {
  $('answer-body').innerHTML = renderMarkdown(md);
  $('answer').hidden = false;
}
$('answer-close').onclick = () => { $('answer').hidden = true; };

// Confirmation pill: the step waits for you. It never runs by itself: when
// the countdown ends, the step is cancelled.
const CONFIRM_SECONDS = 30;
function confirmStep(cmd, reason) {
  return new Promise((resolve) => {
    const box = $('confirm');
    $('confirm-text').textContent = `${describe(cmd)}?`;
    $('confirm-reason').textContent = `Asks first because ${reason}.`;
    box.hidden = false;
    let left = CONFIRM_SECONDS;
    $('confirm-count').textContent = `(${left})`;
    const timer = setInterval(() => {
      left--;
      $('confirm-count').textContent = `(${left})`;
      if (left <= 0) finish(false);
    }, 1000);
    const finish = (ok) => {
      clearInterval(timer);
      box.hidden = true;
      $('confirm-yes').onclick = $('confirm-no').onclick = null;
      agentCancelConfirm = null;
      resolve(ok);
    };
    $('confirm-yes').onclick = () => finish(true);
    $('confirm-no').onclick = () => finish(false);
    agentCancelConfirm = () => finish(false);
    $('confirm-yes').focus({ preventScroll: true });
  });
}
let agentCancelConfirm = null;

// ---------- the agent ----------
const agent = new Agent({
  surface: phone,
  overlay: phoneOverlay,
  pace: PACE[settings.pace] ?? 300,
  config: () => ({
    provider: settings.provider,
    model: settings.models[settings.provider] || PROVIDERS[settings.provider]?.defaultModel,
    key: settings.keys[settings.provider] || '',
    baseUrl: settings.baseUrls[settings.provider] || '',
    language: settings.language,
  }),
  ui: {
    state: (s, label) => setStatus(s, s === 'paused' && label ? label : undefined),
    step: addStep,
    say,
    answer: showAnswer,
    confirm: confirmStep,
    done: (r) => {
      setStatus(r.ok ? 'done' : 'paused', r.summary ? `${r.ok ? 'Done' : 'Stopped'}: ${r.summary}` : undefined);
      document.body.dataset.lastResult = JSON.stringify({ ok: r.ok, summary: r.summary, instant: r.instant });
    },
    error: (msg) => {
      setStatus('error', msg.length > 90 ? `${msg.slice(0, 88)}…` : msg);
      addStep({ desc: 'Error', status: 'error', detail: msg });
      document.body.dataset.lastResult = JSON.stringify({ ok: false, summary: msg });
    },
  },
});

function setRunning(on) {
  document.body.classList.toggle('running', on);
  $('go').textContent = on ? '■' : '➤';
  $('go').setAttribute('aria-label', on ? 'Stop' : 'Run');
}

function askConsent() {
  const p = settings.provider;
  if (p === 'demo' || settings.consented[p]) return Promise.resolve(true);
  $('consent-text').textContent = egress(p, settings.baseUrls[p]);
  const dlg = $('consent');
  return new Promise((resolve) => {
    dlg.onclose = () => {
      const ok = dlg.returnValue === 'yes';
      if (ok) { settings.consented[p] = true; save(settings); }
      resolve(ok);
    };
    dlg.showModal();
  });
}

async function run(text) {
  const task = String(text || '').trim();
  if (!task || agent.running) return;
  if (surface === 'photo' && !photo.dataUrl) {
    say('Share a screenshot first, or switch to the practice phone.');
    return;
  }
  if (!(await askConsent())) return;
  stopSpeaking();
  stepsEl.replaceChildren();
  $('steps-count').textContent = '';
  $('answer').hidden = true;
  delete document.body.dataset.lastResult;
  const mode = surface === 'photo' ? 'guide' : settings.mode;
  agent.pace = PACE[settings.pace] ?? 300;
  setRunning(true);
  addStep({ desc: `“${task}”`, status: 'ok', detail: `${mode} · ${PROVIDERS[settings.provider].label}` });
  try {
    await agent.run(task, { mode });
  } finally {
    setRunning(false);
    $('ask').value = '';
    autoGrow();
  }
}

function stopAll() {
  agent.stop();
  agentCancelConfirm?.();
  stopSpeaking();
  voice.cancel();
}

// ---------- ask box, mic, chips ----------
const ask = $('ask');
function autoGrow() {
  ask.style.height = 'auto';
  ask.style.height = `${Math.min(120, ask.scrollHeight)}px`;
}
ask.addEventListener('input', autoGrow);
ask.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    $('ask-form').requestSubmit();
  }
});
$('ask-form').addEventListener('submit', (e) => {
  e.preventDefault();
  if (agent.running) stopAll();
  else run(ask.value);
});

const CHIPS = {
  phone: ['search for Jev', 'text Ava saying see you at the drop zone', 'turn on dark mode', 'note pack the altimeter', 'add goggles to my cart and pay', 'scroll down', 'how do I turn on Bluetooth?'],
  photo: ['How do I turn on dark mode here?', 'Where is the search button?', 'What does this screen do?'],
};
function renderChips() {
  const box = $('chips');
  box.replaceChildren();
  for (const c of CHIPS[surface]) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'chip';
    b.textContent = c;
    b.onclick = () => {
      if (/^how|^where|^what/i.test(c) && surface === 'phone') setMode('guide');
      else if (surface === 'phone' && settings.mode === 'guide') setMode('drive');
      run(c);
    };
    box.appendChild(b);
  }
}

const voice = new Voice({
  lang: settings.language,
  onPartial: (t) => { ask.value = t; autoGrow(); },
  onFinal: (t) => run(t),
  onState: (s) => {
    $('mic').classList.toggle('on', s === 'listening');
    setStatus(s === 'listening' ? 'listening' : 'idle');
    (surface === 'phone' ? phoneOverlay : photoOverlay).setState(s === 'listening' ? 'listening' : 'idle');
  },
  onError: (m) => say(m),
});
const mic = $('mic');
if (!speechSupported()) {
  mic.classList.add('unsupported');
  mic.title = 'Voice input is not supported in this browser. Type instead, or use your keyboard\'s dictation key.';
}
let holding = false;
mic.addEventListener('pointerdown', (e) => {
  e.preventDefault();
  if (!speechSupported()) { say('Voice input is not available in this browser. Use your keyboard\'s microphone key, or type.'); return; }
  if (agent.running) stopAll();
  stopSpeaking();
  holding = true;
  voice.lang = settings.language;
  voice.start();
  mic.setPointerCapture?.(e.pointerId);
});
const release = () => { if (holding) { holding = false; voice.stop(); } };
mic.addEventListener('pointerup', release);
mic.addEventListener('pointercancel', release);
mic.addEventListener('contextmenu', (e) => e.preventDefault());

// Esc twice within a second stops everything (as in Freefall).
let lastEsc = 0;
window.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape') return;
  const now = Date.now();
  if (now - lastEsc < 1000) { stopAll(); lastEsc = 0; } else lastEsc = now;
});

// ---------- modes and surfaces ----------
function setMode(mode) {
  settings.mode = mode;
  save(settings);
  for (const b of document.querySelectorAll('[data-mode]')) b.setAttribute('aria-checked', String(b.dataset.mode === mode));
  document.body.dataset.mode = mode;
}
for (const b of document.querySelectorAll('[data-mode]')) {
  b.addEventListener('click', () => {
    if (agent.running) return;
    if (surface === 'photo' && b.dataset.mode !== 'guide') { say('Screenshots are explained in Guide mode: Updraft cannot tap your real apps.'); return; }
    setMode(b.dataset.mode);
  });
}

function setSurface(name) {
  if (agent.running) return;
  surface = name;
  for (const t of document.querySelectorAll('[data-surface]')) t.setAttribute('aria-selected', String(t.dataset.surface === name));
  $('surface-phone').hidden = name !== 'phone';
  $('surface-photo').hidden = name !== 'photo';
  document.body.dataset.surface = name;
  agent.setSurface(name === 'phone' ? phone : photo);
  agent.overlay = name === 'phone' ? phoneOverlay : photoOverlay;
  for (const b of document.querySelectorAll('[data-mode]')) b.disabled = name === 'photo' && b.dataset.mode !== 'guide';
  if (name === 'photo') {
    for (const b of document.querySelectorAll('[data-mode]')) b.setAttribute('aria-checked', String(b.dataset.mode === 'guide'));
  } else setMode(settings.mode);
  renderChips();
  if (name === 'phone') requestAnimationFrame(fitPhone);
}
for (const t of document.querySelectorAll('[data-surface]')) t.addEventListener('click', () => setSurface(t.dataset.surface));

// ---------- screenshots ----------
const MAX_SIDE = 1280;
async function loadPhoto(file) {
  if (!file || !/^image\//.test(file.type || 'image/')) return;
  const url = URL.createObjectURL(file);
  try {
    const img = await new Promise((res, rej) => {
      const i = new Image();
      i.onload = () => res(i);
      i.onerror = () => rej(new Error('That file is not an image this browser can read.'));
      i.src = url;
    });
    const s = Math.min(1, MAX_SIDE / Math.max(img.naturalWidth, img.naturalHeight));
    const w = Math.round(img.naturalWidth * s);
    const h = Math.round(img.naturalHeight * s);
    const c = document.createElement('canvas');
    c.width = w;
    c.height = h;
    c.getContext('2d').drawImage(img, 0, 0, w, h);
    photo.dataUrl = c.toDataURL('image/jpeg', 0.85);
    photo.width = w;
    photo.height = h;
    $('photo').src = photo.dataUrl;
    $('photo-frame').style.aspectRatio = `${w} / ${h}`;
    photoOverlay.setSize(w, h);
    photoOverlay.moveTo(w * 0.85, h * 0.9, '', 0);
    $('photo-empty').hidden = true;
    $('photo-frame').hidden = false;
    ask.focus({ preventScroll: true });
  } catch (e) {
    say(e.message);
  } finally {
    URL.revokeObjectURL(url);
  }
}
$('photo-file').addEventListener('change', (e) => loadPhoto(e.target.files[0]));
$('photo-camera').addEventListener('change', (e) => loadPhoto(e.target.files[0]));
$('photo-close').addEventListener('click', () => {
  photo.dataUrl = null;
  $('photo').removeAttribute('src');
  $('photo-frame').hidden = true;
  $('photo-empty').hidden = false;
  $('photo-file').value = '';
  $('photo-camera').value = '';
});
// Paste a screenshot from the clipboard.
window.addEventListener('paste', (e) => {
  const item = [...(e.clipboardData?.items || [])].find((i) => i.type.startsWith('image/'));
  if (!item) return;
  setSurface('photo');
  loadPhoto(item.getAsFile());
});
// Share target: the OS share sheet opens Updraft with ?shared=1 (see sw.js).
async function receiveShared() {
  if (!new URLSearchParams(location.search).has('shared')) return;
  try {
    const cache = await caches.open('updraft-share');
    const res = await cache.match('shared-image');
    if (res) {
      await cache.delete('shared-image');
      setSurface('photo');
      await loadPhoto(new File([await res.blob()], 'shared', { type: res.headers.get('content-type') || 'image/png' }));
    }
  } catch { /* no share */ }
  history.replaceState(null, '', location.pathname);
}

// ---------- settings ----------
const sel = $('s-provider');
for (const [id, p] of Object.entries(PROVIDERS)) {
  const o = document.createElement('option');
  o.value = id;
  o.textContent = p.label;
  sel.appendChild(o);
}
function fillSettings() {
  const p = sel.value;
  const info = PROVIDERS[p];
  $('s-model').value = settings.models[p] || info.defaultModel;
  $('s-model').disabled = p === 'demo';
  $('s-key').value = settings.keys[p] || '';
  $('s-key-row').hidden = !info.needsKey && p !== 'custom';
  $('s-key-hint').innerHTML = info.keyUrl ? `Get a key at <a href="${info.keyUrl}" target="_blank" rel="noopener">${new URL(info.keyUrl).host}</a>. It is kept in this browser only.` : p === 'ollama' ? 'Run Ollama with OLLAMA_ORIGINS set to this page\'s address so the browser may reach it.' : '';
  $('s-base-row').hidden = !(p === 'ollama' || p === 'custom' || p === 'openai' || p === 'openrouter');
  $('s-base').value = settings.baseUrls[p] || info.base || '';
  $('s-egress').textContent = egress(p, $('s-base').value);
}
function readSettings() {
  const p = sel.value;
  settings.provider = p;
  if (p !== 'demo') settings.models[p] = $('s-model').value.trim() || PROVIDERS[p].defaultModel;
  const key = $('s-key').value.trim();
  if (key !== (settings.keys[p] || '')) { settings.consented[p] = false; }
  if (key) settings.keys[p] = key; else delete settings.keys[p];
  const base = $('s-base').value.trim();
  if (base && base !== PROVIDERS[p].base) settings.baseUrls[p] = base; else delete settings.baseUrls[p];
  settings.language = $('s-lang').value.trim();
  settings.speakReplies = $('s-speak').checked;
  settings.pace = $('s-pace').value;
  save(settings);
}
sel.addEventListener('change', fillSettings);
$('s-base').addEventListener('input', () => { $('s-egress').textContent = egress(sel.value, $('s-base').value); });
$('settings-btn').addEventListener('click', () => {
  sel.value = settings.provider;
  $('s-lang').value = settings.language;
  $('s-speak').checked = settings.speakReplies;
  $('s-pace').value = settings.pace;
  fillSettings();
  $('settings').showModal();
});
$('settings').addEventListener('close', () => readSettings());
$('s-forget').addEventListener('click', () => {
  forgetKeys(settings);
  save(settings);
  $('s-key').value = '';
  say('Keys removed from this device.');
});
$('s-reset').addEventListener('click', () => { phone.reset(); phoneOverlay.clear(); say('Practice phone reset.'); });
$('s-version').textContent = VERSION;

// ---------- install ----------
initInstall();
function refreshInstall() {
  const installed = isStandalone();
  $('install-btn').hidden = installed;
  $('install-now').hidden = !canPrompt();
  $('install-done').hidden = !installed;
  const steps = STEPS[platform()] || STEPS.desktop;
  $('install-steps').replaceChildren(...steps.map((s) => Object.assign(document.createElement('li'), { textContent: s })));
  $('install-steps').hidden = canPrompt() || installed;
  document.body.dataset.platform = platform();
}
onInstallChange(refreshInstall);
$('install-btn').addEventListener('click', () => { refreshInstall(); $('install').showModal(); });
$('install-now').addEventListener('click', async () => {
  const outcome = await promptInstall();
  if (outcome === 'accepted') $('install').close();
  refreshInstall();
});

// ---------- start ----------
setMode(settings.mode === 'guide' || settings.mode === 'dry-run' ? settings.mode : 'drive');
setSurface(new URLSearchParams(location.search).get('surface') === 'photo' ? 'photo' : 'phone');
refreshInstall();
setStatus('idle');

if (!settings.onboarded) {
  const w = $('welcome');
  w.onclose = () => {
    settings.onboarded = true;
    save(settings);
    if (w.returnValue === 'demo') {
      setMode('drive');
      run('search for Jev');
    }
  };
  w.showModal();
}

if ('serviceWorker' in navigator && location.protocol !== 'file:') {
  navigator.serviceWorker.register('sw.js').then(() => receiveShared()).catch(() => {});
}

// For tests and debugging in the console.
window.updraft = { agent, phone, settings, run, stopAll, setMode, setSurface, VERSION };
document.body.dataset.ready = '1';
