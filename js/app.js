// Updraft: wires the practice phone, the overlay, the agent, voice, the
// permissions panel and the install flow to the page.

import { PracticePhone, SCREEN_W, SCREEN_H } from './sandbox.js';
import { Overlay } from './overlay.js';
import { Agent } from './agent.js';
import { PROVIDERS, egress, providerHost, isLocalUrl } from './providers.js';
import { createWarmup } from './warmup.js';
import { serviceWorkerUrl } from './dom-safe.js';
import { load, save, forgetKeys, adoptRemember, STORAGE_KEY } from './store.js';
import { Voice, speak, stopSpeaking, speechSupported } from './voice.js';
import { initInstall, canPrompt, promptInstall, onInstallChange, isStandalone, platform, STEPS } from './install.js';
import { describeParts } from './safety.js';
import { parseMarkdown, renderBlocks } from './markdown.js';
import { createAppsPanel } from './permissions-ui.js';
import { appEnabled, canGuide, canSpeak, enabledPracticeIds, revokeAll } from './permissions.js';
import { PRACTICE_IDS } from './apps.js';
import * as audit from './audit.js';
import { originRisk, originMessage } from './origin.js';

export const VERSION = '1.3.0';

if (window.top !== window.self) {
  // Framed by another page: a framing page could overlay Allow or a permission
  // switch. Do not start.
  const box = document.createElement('div');
  box.className = 'framed';
  const a = document.createElement('a');
  a.href = location.href;
  a.target = '_top';
  a.textContent = 'Open Updraft in its own tab';
  box.append(a);
  document.body.replaceChildren(box);
} else {
  start();
}

function start() {
  const $ = (id) => document.getElementById(id);
  // I13: on a risky origin keys live in memory only, and any already on disk are removed now.
  const appRootPath = new URL('./', document.baseURI).pathname;
  const risk = originRisk({ protocol: location.protocol, hostname: location.hostname, appRootPath });
  const settings = load(undefined, { risky: risk.risky });
  if (risk.risky) save(settings, undefined, { risky: true });
  const saveSettings = () => save(settings, undefined, { risky: risk.risky });
  const PACE = { slow: { pause: 650, fly: 500 }, normal: { pause: 220, fly: 180 }, fast: { pause: 60, fly: 100 }, instant: { pause: 0, fly: 0 } };
  const reducedMotion = () => !!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
  const paceOf = (name) => {
    const p = PACE[name] || PACE.normal;
    return { pause: p.pause, fly: reducedMotion() ? 0 : p.fly };
  };
  const MAX_IMAGE_BYTES = 25 * 1024 * 1024;
  const SHARE_MAX_AGE_MS = 10 * 60 * 1000;
  const perms = () => settings.permissions;

  // ---------- surfaces ----------
  fitPhone();
  const phoneEl = $('phone');
  const phone = new PracticePhone(phoneEl);
  const phoneOverlay = new Overlay($('overlay-phone'));
  phoneOverlay.setSize(SCREEN_W, SCREEN_H);

  const photoOverlay = new Overlay($('overlay-photo'));
  const photo = {
    dataUrl: null,
    width: 0,
    height: 0,
    appKey: '', // what the user says this screenshot is from (a declaration, not verified)
    snapshot() { return { kind: 'photo', width: this.width, height: this.height }; },
    currentApp() { return this.appKey; },
    image() { return { dataUrl: this.dataUrl }; },
    resolve() { return null; },
    execute() { return { ok: false, text: 'a screenshot cannot be tapped' }; },
    elementAt() { return null; },
    focused() { return null; },
  };
  let surface = 'phone';

  // Only sets custom properties: the phone is absolutely placed and can never move its neighbours.
  function fitPhone() {
    const device = $('device');
    const r = device.getBoundingClientRect();
    const sc = Math.max(0.3, Math.min(r.width / SCREEN_W, r.height / SCREEN_H, 1.4));
    device.style.setProperty('--s', String(sc));
    device.style.setProperty('--phone-w', `${SCREEN_W * sc}px`);
    device.style.setProperty('--phone-h', `${SCREEN_H * sc}px`);
  }
  new ResizeObserver(fitPhone).observe($('device'));
  window.addEventListener('resize', fitPhone);

  // ---------- UI pieces ----------
  const stepsEl = $('steps');
  const STATUS_TEXT = { idle: 'Ready', listening: 'Listening…', thinking: 'Thinking…', working: 'Working…', paused: 'Waiting', error: 'Something went wrong', done: 'Done' };
  const ICON = { ok: '✓', planned: '◌', refused: '⛔', error: '!', cancelled: '✕' };

  let stepNo = 0; // steps taken in this run (the first list item is the task itself, numbered 0)
  function setStatus(state, text) {
    $('status-dot').className = `status-dot ${state}`;
    $('status-text').textContent = text || (state === 'working' && agent?.running ? `Working… step ${stepNo + 1}` : STATUS_TEXT[state] || state);
  }

  // Text that came from the screen or the model goes in <bdi>, so bidi controls cannot reorder the sentence.
  function partsNode(parts, fallback) {
    const frag = document.createDocumentFragment();
    for (const p of parts || [{ text: fallback }]) {
      if (p.name !== undefined) {
        const b = document.createElement('bdi');
        b.textContent = p.name;
        frag.append(b);
      } else frag.append(document.createTextNode(p.text));
    }
    return frag;
  }

  function addStep({ desc, parts, status, detail }) {
    const li = document.createElement('li');
    li.className = `step ${status}`;
    const icon = document.createElement('span');
    icon.className = 'step-icon';
    icon.textContent = ICON[status] || '·';
    const d = document.createElement('span');
    d.className = 'step-desc';
    d.append(partsNode(parts, desc));
    if (stepsEl.children.length) stepNo++;
    li.append(icon, d);
    if (detail) {
      const small = document.createElement('small');
      small.textContent = detail;
      li.append(small);
    }
    stepsEl.appendChild(li);
    $('steps-count').textContent = `${stepsEl.children.length} steps`;
    li.scrollIntoView?.({ block: 'nearest' });
  }

  let bubbleTimer;
  function say(text, { spoken = true } = {}) {
    const b = $('bubble');
    b.textContent = text;
    b.hidden = false;
    clearTimeout(bubbleTimer);
    bubbleTimer = setTimeout(() => { b.hidden = true; }, Math.max(4000, text.length * 70));
    // E21: a screenshot reply is spoken only if that app's "speak" permission is on.
    const mayShout = surface === 'phone' || canSpeak(perms(), photo.appKey);
    if (spoken && settings.speakReplies && mayShout) speak(text, settings.language);
  }

  // No carry-over (P1-6): a task string comes only from the ask box, the mic transcript or a chip.
  // Model output (answers, say, notes) is never written into #ask and never passed to run().
  function showAnswer(md) {
    renderBlocks($('answer-body'), parseMarkdown(md));
    $('answer').hidden = false;
  }
  $('answer-close').onclick = () => { $('answer').hidden = true; };

  // Blocked card: a permission refusal ended the run. It has no grant button.
  function showBlocked(b) {
    $('blocked-text').textContent = b.reason;
    $('blocked').hidden = false;
    $('blocked').dataset.app = b.app || '';
    $('blocked-open').hidden = /^limit:/.test(b.code || ''); // a limit is not a permission: nothing to open
  }

  // Confirmation pill: the step waits for you. It never runs by itself: the
  // countdown, Esc, Stop and a closed pill all cancel.
  const CONFIRM_SECONDS = 30;
  const ARM_MS = 700;
  let agentCancelConfirm = null;
  function confirmStep(cmd, decision, target, info = {}) {
    return new Promise((resolve) => {
      const box = $('confirm');
      const yes = $('confirm-yes');
      $('confirm-text').replaceChildren(partsNode(describeParts(cmd, target)), '?');
      // The preview comes from the live target (what would really be sent) and the exact text to be typed.
      // The model's own words about what it is doing never appear here. textContent only.
      const typed = cmd.verb === 'type' && cmd.args ? String(cmd.args.text ?? '') : '';
      $('confirm-preview').textContent = [typed, (target && target.preview) || ''].filter(Boolean).join('\n');
      $('confirm-origin').hidden = !info.modelWritten;
      $('confirm-reason').textContent = `Asks first because ${decision.reason}.`;
      box.hidden = false;
      yes.disabled = true;
      // Allow stays off until the whole preview has been on screen: a long text cannot hide its end below the fold.
      const pv = $('confirm-preview');
      pv.scrollTop = 0;
      let armed = false;
      let seen = false;
      const sync = () => {
        seen = seen || pv.scrollTop + pv.clientHeight >= pv.scrollHeight - 2;
        $('confirm-more').hidden = seen;
        yes.disabled = !(armed && seen);
      };
      sync();
      pv.tabIndex = seen ? -1 : 0; // reachable by keyboard when it has to be scrolled
      pv.onscroll = sync;
      const arm = setTimeout(() => { armed = true; sync(); }, ARM_MS);
      let left = CONFIRM_SECONDS;
      $('confirm-count').textContent = `(${left})`;
      const timer = setInterval(() => {
        left--;
        $('confirm-count').textContent = `(${left})`;
        if (left <= 0) finish(false);
      }, 1000);
      const finish = (ok) => {
        clearInterval(timer);
        clearTimeout(arm);
        box.hidden = true;
        yes.onclick = $('confirm-no').onclick = pv.onscroll = null;
        agentCancelConfirm = null;
        resolve(ok);
      };
      yes.onclick = () => { if (!yes.disabled) finish(true); };
      $('confirm-no').onclick = () => finish(false);
      agentCancelConfirm = () => finish(false);
      $('confirm-no').focus({ preventScroll: true });
    });
  }

  // ---------- the agent ----------
  const agent = new Agent({
    surface: phone,
    overlay: phoneOverlay,
    pace: paceOf(settings.pace).pause,
    fly: paceOf(settings.pace).fly,
    policy: perms,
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
      cancelConfirm: () => agentCancelConfirm?.(),
      paused: (on) => { $('paused').hidden = !on; if (on) setStatus('paused', 'Paused'); },
      say,
      answer: showAnswer,
      confirm: confirmStep,
      blocked: showBlocked,
      done: (r) => {
        setStatus(r.ok ? 'done' : 'paused', r.summary ? `${r.ok ? 'Done' : 'Stopped'}: ${r.summary}` : undefined);
        document.body.dataset.lastResult = JSON.stringify({ ok: r.ok, summary: r.summary, instant: r.instant, blocked: r.blocked || null });
      },
      error: (msg) => {
        setStatus('error', msg.length > 90 ? `${msg.slice(0, 88)}…` : msg);
        addStep({ desc: 'Error', status: 'error', detail: msg });
        document.body.dataset.lastResult = JSON.stringify({ ok: false, summary: msg });
      },
    },
  });

  function applyPace() {
    const p = paceOf(settings.pace);
    agent.pace = p.pause;
    agent.fly = p.fly;
  }

  function setRunning(on) {
    document.body.classList.toggle('running', on);
    if (!on) $('paused').hidden = true;
    $('go').textContent = on ? '■' : '➤';
    $('go').setAttribute('aria-label', on ? 'Stop' : 'Run');
    $('settings-btn').disabled = on; // B7: the modal would hide Stop
    if (!on) showUpdateIfIdle();
    panel.render();
  }

  function askConsent() {
    const p = settings.provider;
    if (p === 'demo') return Promise.resolve(true);
    const host = providerHost(p, settings.baseUrls[p]);
    if (settings.consented[p] === host) return Promise.resolve(true);
    $('consent-text').textContent = egress(p, settings.baseUrls[p]);
    const dlg = $('consent');
    dlg.returnValue = ''; // S2: a stale "yes" from an earlier opening must not count
    return new Promise((resolve) => {
      dlg.onclose = () => {
        dlg.onclose = null;
        const ok = dlg.returnValue === 'yes';
        if (ok) { settings.consented[p] = host; saveSettings(); }
        resolve(ok);
      };
      dlg.showModal();
    });
  }

  async function run(text, { mode: forcedMode } = {}) {
    const task = String(text || '').trim();
    if (!task || agent.running) return;
    if (surface === 'photo') {
      if (!photo.dataUrl) {
        say('Share a screenshot first, or switch to the practice phone.');
        return;
      }
      if (!photo.appKey) {
        say('First tell me which app this screenshot is from.');
        $('photo-app').focus();
        return;
      }
    }
    if ((surface === 'phone' || canGuide(perms(), photo.appKey)) && !(await askConsent())) return;
    stopSpeaking();
    stepsEl.replaceChildren();
    stepNo = 0;
    $('steps-count').textContent = '';
    $('answer').hidden = true;
    $('blocked').hidden = true;
    delete document.body.dataset.lastResult;
    const mode = surface === 'photo' ? 'guide' : forcedMode || settings.mode;
    applyPace();
    try {
      setRunning(true);
      addStep({ desc: `“${task}”`, status: 'ok', detail: `${mode} · ${PROVIDERS[settings.provider]?.label ?? settings.provider}` });
      const res = await agent.run(task, { mode });
      const ft = [...(agent.stats?.firstTokenMs || [])].sort((x, y) => x - y);
      if (settings.provider !== 'demo' && ft.length && res && !res.instant) {
        const first = stepsEl.firstElementChild?.querySelector('small');
        if (first) first.textContent += ` · first reply ${ft[Math.floor((ft.length - 1) / 2)]} ms`;
      }
    } catch (e) {
      agent.ui.error(String(e?.message || e));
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
  const warm = createWarmup();
  const warmNow = () => {
    const p = settings.provider;
    warm({ provider: p, base: settings.baseUrls[p] || '', consentedHost: settings.consented[p], saveData: !!navigator.connection?.saveData });
  };
  ask.addEventListener('focus', warmNow);

  // P1-11: a real touch on the practice phone during a run pauses it. Updraft never resumes by itself.
  $('phone-stack').addEventListener('pointerdown', (e) => { if (e.isTrusted && agent.running) agent.pause('touch'); }, true);
  $('paused-resume').addEventListener('click', () => { agent.resume(); $('paused').hidden = true; });
  $('paused-stop').addEventListener('click', () => stopAll());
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
      // B8: one task in the right mode; the saved mode is not touched.
      b.onclick = () => run(c, { mode: /^how|^where|^what/i.test(c) ? 'guide' : settings.mode === 'guide' ? 'drive' : settings.mode });
      box.appendChild(b);
    }
  }

  const voice = new Voice({
    lang: settings.language,
    allowed: () => perms().device.microphone,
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
    warmNow();
    if (!perms().device.microphone) return;
    if (!speechSupported()) { say('Voice input is not available in this browser. Use your keyboard\'s microphone key, or type.'); return; }
    if (!settings.voiceNoticeSeen) {
      // S10: say once where the audio may go before the first use.
      const dlg = $('voice-notice');
      dlg.returnValue = '';
      dlg.onclose = () => {
        dlg.onclose = null;
        if (dlg.returnValue === 'yes') { settings.voiceNoticeSeen = true; saveSettings(); say('Hold the mic to talk.', { spoken: false }); }
      };
      dlg.showModal();
      return;
    }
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

  // Esc cancels an open confirmation; Esc twice within a second stops everything (as in Freefall).
  let lastEsc = 0;
  window.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    if (!$('confirm').hidden) agentCancelConfirm?.();
    const now = Date.now();
    if (now - lastEsc < 1000) { stopAll(); lastEsc = 0; } else lastEsc = now;
  });

  // ---------- modes and surfaces ----------
  function setMode(mode) {
    settings.mode = mode;
    saveSettings();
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
  function renderPhotoSelect() {
    const sel = $('photo-app');
    const p = perms();
    const opt = (value, text, disabled = false) => Object.assign(document.createElement('option'), { value, textContent: text, disabled });
    const enabled = Object.entries(p.real).filter(([, r]) => r.enabled);
    sel.replaceChildren(opt('', 'Choose…'), ...enabled.map(([k, r]) => opt(k, r.name)), opt('other', 'Another app (not in my list)', !p.allowUnlisted));
    if (!canGuide(p, photo.appKey)) photo.appKey = '';
    sel.value = photo.appKey;
  }
  $('photo-app').addEventListener('change', (e) => { photo.appKey = e.target.value; });
  $('photo-add-app').addEventListener('click', () => openApps());

  async function loadPhoto(file) {
    if (!file || !/^image\//.test(file.type || 'image/')) return;
    if (file.size > MAX_IMAGE_BYTES) { say('That image is larger than 25 MB. Choose a smaller one.', { spoken: false }); return; }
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
      // A new image needs a new declaration, unless exactly one real app is on.
      const on = Object.entries(perms().real).filter(([, r]) => r.enabled).map(([k]) => k);
      photo.appKey = on.length === 1 ? on[0] : '';
      renderPhotoSelect();
      $('photo').src = photo.dataUrl;
      $('photo-frame').style.aspectRatio = `${w} / ${h}`;
      photoOverlay.setSize(w, h);
      photoOverlay.moveTo(w * 0.85, h * 0.9, '', 0);
      $('photo-empty').hidden = true;
      $('photo-frame').hidden = false;
      ask.focus({ preventScroll: true });
    } catch (e) {
      say(e.message, { spoken: false });
    } finally {
      URL.revokeObjectURL(url);
    }
  }
  $('photo-file').addEventListener('change', (e) => loadPhoto(e.target.files[0]));
  // P1-11: Photos and Paste first on iPhone, where the share sheet cannot reach a web app.
  const ios = platform() === 'ios';
  if (ios) {
    $('photo-pick').replaceChildren($('photo-file-label'), $('photo-paste'), $('photo-camera-label'));
    $('photo-file-text').textContent = '🖼 Choose from Photos';
    $('photo-hint').textContent = 'On iPhone: take a screenshot, open Updraft, then tap Choose from Photos.';
    $('photo-hint').hidden = false;
    $('photo-share-hint').hidden = true;
  }
  if (navigator.clipboard?.read) {
    $('photo-paste').hidden = false;
    $('photo-paste').addEventListener('click', async () => {
      try {
        for (const item of await navigator.clipboard.read()) {
          const type = item.types.find((t) => t.startsWith('image/'));
          if (type) { await loadPhoto(new File([await item.getType(type)], 'pasted', { type })); return; }
        }
        say('There is no image on the clipboard. Take a screenshot first, or use "Choose screenshot".', { spoken: false });
      } catch {
        say('Paste was not allowed. Use "Choose screenshot" instead.', { spoken: false });
      }
    });
  }
  $('photo-camera').addEventListener('change', (e) => { if (perms().device.camera) loadPhoto(e.target.files[0]); });
  $('photo-close').addEventListener('click', () => {
    photo.dataUrl = null;
    photo.appKey = '';
    renderPhotoSelect();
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
  // A shared image never runs a task: it still needs an app declaration.
  async function receiveShared() {
    if (!new URLSearchParams(location.search).has('shared')) return;
    try {
      const cache = await caches.open('updraft-share');
      const res = await cache.match('shared-image');
      if (res) {
        await cache.delete('shared-image');
        const at = Number(res.headers.get('x-shared-at') || 0);
        if (at && Date.now() - at <= SHARE_MAX_AGE_MS) {
          setSurface('photo');
          await loadPhoto(new File([await res.blob()], 'shared', { type: res.headers.get('content-type') || 'image/png' }));
        }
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
  let shownProvider = settings.provider;
  function fillSettings() {
    const p = sel.value;
    shownProvider = p;
    const info = PROVIDERS[p];
    $('s-model').value = settings.models[p] || info.defaultModel;
    $('s-model').disabled = p === 'demo';
    $('s-key').value = settings.keys[p] || '';
    $('s-key-tips').hidden = !info.needsKey;
    refreshRemember();
    $('s-key-row').hidden = !info.needsKey && p !== 'custom';
    const hint = $('s-key-hint');
    hint.replaceChildren();
    if (info.keyUrl) {
      const a = document.createElement('a');
      a.href = info.keyUrl;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      a.textContent = new URL(info.keyUrl).host;
      hint.append('Get a key at ', a, '.');
    } else if (p === 'ollama') hint.textContent = 'Run Ollama with OLLAMA_ORIGINS set to this page\'s address so the browser may reach it.';
    $('s-base-row').hidden = !info.local; // I14: hosted providers have a fixed address
    $('s-base').value = settings.baseUrls[p] || info.base || '';
    $('s-provider-hint').textContent = p === 'openrouter'
      ? 'OpenRouter adds one extra network round trip to every step, because its servers do not let browsers remember permission checks. A provider\'s own key is faster.'
      : '';
    $('s-egress').textContent = egress(p, info.local ? $('s-base').value : '');
  }
  function refreshRemember() {
    const box = $('s-remember');
    box.checked = settings.rememberKeys && !risk.risky;
    box.disabled = risk.risky;
    $('s-remember-row').classList.toggle('disabled', risk.risky);
    // The placeholder must say what really happens to a key typed here.
    $('s-key').placeholder = box.checked ? 'Saved in this browser until you forget it' : 'Kept until you close or reload Updraft';
    $('s-remember-hint').textContent = risk.risky
      ? 'Not available on this address: keys are kept for this visit only.'
      : box.checked
        ? 'The key is saved in this browser\'s storage. Anyone with access to this browser profile can read it.'
        : 'The key is kept until you close or reload Updraft.';
  }
  // Another tab turned "remember" off or forgot the keys: this tab must not write them back (I13).
  window.addEventListener('storage', (e) => {
    if (e.storageArea !== localStorage || (e.key !== null && e.key !== STORAGE_KEY)) return;
    adoptRemember(settings, e.key === null ? null : e.newValue);
    if ($('settings').open) refreshRemember();
  });
  $('s-remember').addEventListener('change', () => {
    if (risk.risky) { $('s-remember').checked = false; return; }
    settings.rememberKeys = $('s-remember').checked;
    readProviderFields(shownProvider);
    saveSettings(); // turning it off removes keys from disk at once
    refreshRemember();
  });
  // Reads the fields for provider `p` (B3: the one shown, not the one selected now).
  function readProviderFields(p) {
    if (p !== 'demo') settings.models[p] = $('s-model').value.trim() || PROVIDERS[p].defaultModel;
    const key = $('s-key').value.trim();
    if (key) settings.keys[p] = key; else delete settings.keys[p];
    // I14: only a server on this device can be saved; hosted providers keep their fixed address.
    const base = $('s-base').value.trim();
    if (PROVIDERS[p].local && base && base !== PROVIDERS[p].base && isLocalUrl(base)) settings.baseUrls[p] = base; else delete settings.baseUrls[p];
  }
  function readSettings() {
    readProviderFields(shownProvider);
    settings.provider = sel.value;
    settings.language = $('s-lang').value.trim();
    settings.speakReplies = $('s-speak').checked;
    settings.pace = $('s-pace').value;
    applyPace();
    saveSettings();
  }
  sel.addEventListener('change', () => { readProviderFields(shownProvider); fillSettings(); });
  $('s-base').addEventListener('input', () => {
    const v = $('s-base').value.trim();
    const bad = PROVIDERS[sel.value].local && v && !isLocalUrl(v);
    $('s-provider-hint').textContent = bad ? 'Only a server on this device is allowed (http://localhost or http://127.0.0.1).' : '';
    $('s-egress').textContent = egress(sel.value, bad ? '' : v);
  });
  $('settings-btn').addEventListener('click', () => {
    if (agent.running) return;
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
    saveSettings();
    $('s-key').value = '';
    refreshRemember();
    say('Keys removed from this device.', { spoken: false });
  });
  $('s-reset').addEventListener('click', () => { phone.reset(); phoneOverlay.clear(); say('Practice phone reset.', { spoken: false }); });
  $('s-apps').addEventListener('click', () => { $('settings').close(); openApps({ invoker: $('apps-btn') }); });
  $('s-version').textContent = VERSION;

  // ---------- apps & permissions ----------
  let pendingDemo = false;
  function announceApps(text) {
    const live = $('apps-live');
    live.textContent = '';
    requestAnimationFrame(() => { live.textContent = text; });
  }
  function refreshPermsUI() {
    const p = perms();
    $('apps-badge').textContent = String(enabledPracticeIds(p).length);
    mic.disabled = !p.device.microphone;
    mic.setAttribute('aria-disabled', String(!p.device.microphone));
    $('photo-camera').disabled = !p.device.camera;
    $('photo-camera').closest('label').classList.toggle('disabled', !p.device.camera);
    renderPhotoSelect();
    if (!p.device.microphone) voice.cancel();
    panel.render();
  }
  function setPerms(next, info = {}) {
    settings.permissions = next;
    saveSettings();
    if (info.audit) {
      audit.record({ kind: 'perm', app: info.audit.app || '', outcome: info.audit.on ? 'granted' : 'revoked', desc: info.audit.desc || '' });
    }
    if (info.announce) announceApps(info.announce);
    refreshPermsUI();
  }
  const panel = createAppsPanel({
    dialog: $('apps'),
    title: $('apps-title'),
    body: $('apps-body'),
    live: $('apps-live'),
    doneBtn: $('apps-done'),
    stopBtn: $('apps-stop'),
    getPerms: perms,
    setPerms,
    scanIds: () => phone.listApps(),
    isRunning: () => agent.running,
    stop: stopAll,
    revokeAll: () => {
      stopAll();
      setPerms(revokeAll(perms()), {});
      audit.record({ kind: 'perm', outcome: 'revoked', desc: 'Revoke all' });
      $('blocked').hidden = true;
    },
    audit,
    onClose: () => {
      if (!settings.permsOnboarded) { settings.permsOnboarded = true; saveSettings(); }
      if (pendingDemo) {
        pendingDemo = false;
        if (appEnabled(perms(), 'directory')) { setMode('drive'); run('search for Jev'); }
      }
    },
  });
  function openApps(opts = {}) {
    panel.open({ invoker: document.activeElement, ...opts });
  }
  $('apps-btn').addEventListener('click', () => openApps({ invoker: $('apps-btn') }));
  $('blocked-open').addEventListener('click', () => {
    const app = $('blocked').dataset.app;
    const key = PRACTICE_IDS.includes(app) ? app : perms().real[app] ? `real-${app}` : undefined;
    openApps({ app: key, invoker: $('apps-btn') });
  });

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
  refreshPermsUI();

  if (!settings.onboarded) {
    const w = $('welcome');
    w.returnValue = ''; // S2: no stale value from an earlier opening
    w.onclose = () => {
      w.onclose = null;
      settings.onboarded = true;
      saveSettings();
      pendingDemo = w.returnValue === 'demo';
      openApps({ firstRun: true, invoker: $('apps-btn') });
    };
    w.showModal();
  } else if (!settings.permsOnboarded) {
    openApps({ firstRun: true, migrated: true, invoker: $('apps-btn') });
  }

  // ---------- origin warning ----------
  if (risk.risky) {
    $('origin-text').textContent = originMessage(risk, { hostname: location.hostname, appRootPath });
    $('origin-hide').hidden = risk.insecure; // an insecure page cannot hide it
    $('origin-hide').addEventListener('click', () => { $('origin-warning').hidden = true; });
    $('origin-warning').hidden = false;
  }

  // One-time notices (shown through the bubble, then removed).
  if (settings.notices.includes('keys-remembered') && !risk.risky) {
    say('Your API key is saved on this device, as before. You can change that in Settings.', { spoken: false });
  }
  if (settings.notices.includes('remote-server-removed')) {
    $('notice-title').textContent = 'A saved server was removed';
    $('notice-text').textContent = 'Updraft no longer connects to custom remote servers. The app can now only talk to OpenAI, Anthropic, Google Gemini, OpenRouter and servers running on this device, so a fault in the page cannot send your key anywhere else. Your saved server address was removed and the model was set to Demo. To keep using that server, reach it through a local proxy on this device, or use OpenRouter.';
    $('notice').showModal();
  }
  if (settings.notices.length) { settings.notices = []; saveSettings(); }

  // ---------- update notice ----------
  // A new worker installs in the background and waits. The user decides: nothing reloads by itself.
  let waitingWorker = null;
  let reloadOnTakeover = false;
  let lastUpdateCheck = Date.now();
  function showUpdateIfIdle() {
    if (waitingWorker && !agent.running) $('update-notice').hidden = false;
  }
  $('update-now').addEventListener('click', () => {
    if (!waitingWorker) return;
    reloadOnTakeover = true;
    waitingWorker.postMessage({ type: 'SKIP_WAITING' });
  });
  if ('serviceWorker' in navigator && location.protocol !== 'file:') {
    let reloaded = false;
    navigator.serviceWorker.addEventListener('controllerchange', () => {
      if (reloadOnTakeover && !reloaded) { reloaded = true; location.reload(); }
    });
    navigator.serviceWorker.register(serviceWorkerUrl(), { updateViaCache: 'none' }).then((reg) => {
      const offer = (w) => { waitingWorker = w; showUpdateIfIdle(); };
      if (reg.waiting && navigator.serviceWorker.controller) offer(reg.waiting);
      reg.addEventListener('updatefound', () => {
        const w = reg.installing;
        w?.addEventListener('statechange', () => { if (w.state === 'installed' && navigator.serviceWorker.controller) offer(w); });
      });
      document.addEventListener('visibilitychange', () => {
        if (document.visibilityState !== 'visible' || Date.now() - lastUpdateCheck < 60 * 60 * 1000) return;
        lastUpdateCheck = Date.now();
        reg.update().catch(() => {});
      });
      return receiveShared();
    }).catch(() => {});
  }

  // For tests and debugging in the console. Not the settings object: it holds API keys.
  window.updraft = { agent, phone, run, stopAll, setMode, setSurface, VERSION, permissions: () => structuredClone(perms()) };
  document.body.dataset.ready = '1';
}
