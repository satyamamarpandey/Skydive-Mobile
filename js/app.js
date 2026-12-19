// Updraft: wires the practice phone, the overlay, the agent, voice, the
// permissions panel and the install flow to the page.

import { PracticePhone, SCREEN_W, SCREEN_H } from './sandbox.js';
import { Overlay } from './overlay.js';
import { Agent, MAX_CONFIRMS_PER_RUN } from './agent.js';
import { PROVIDERS, egress, providerHost, isLocalUrl, providerLabel, builtinPresent, nanoAvailability } from './providers.js';
import { createWarmup } from './warmup.js';
import { serviceWorkerUrl } from './dom-safe.js';
import { load, save, forgetKeys, adoptRemember, persistKeys, unlockKeys, openSealedKeys, STORAGE_KEY } from './store.js';
import { Voice, Speaker, speak, speechSupported, SPEECH_LANGS, speechTag } from './voice.js';
import { initInstall, canPrompt, promptInstall, onInstallChange, isStandalone, platform, captureSupported, passkeySupported, STEPS } from './install.js';
import { describeI18n, gate } from './safety.js';
import { parseLine } from './commands.js';
import { renderSafe, ALLOWED_TAGS } from './dom-safe.js';
import { parseMarkdown, renderBlocks } from './markdown.js';
import { createAppsPanel } from './permissions-ui.js';
import { appEnabled, canGuide, maySpeak, enabledPracticeIds, revokeAll } from './permissions.js';
import { PRACTICE_IDS } from './apps.js';
import * as audit from './audit.js';
import { originRisk, originMessage } from './origin.js';
import { showBidi } from './textnorm.js';
import { t as L, tParts, iso, has, SUPPORTED, REVIEWED, pickLocale, setLocale, onLocale, langName, locale } from './i18n.js';
import { loadGrammars } from './instant.js';
import { createGuideStore, createReplay, exportGuide, importGuide, reencodeImage, linesFromRun, newGuideId, LIMITS as GUIDE_LIMITS } from './guides.js';

export const VERSION = '1.5.0';

if (window.top !== window.self) {
  // Framed by another page: a framing page could overlay Allow or a permission
  // switch. Do not start.
  const box = document.createElement('div');
  box.className = 'framed';
  const a = document.createElement('a');
  a.href = location.href;
  a.target = '_top';
  a.textContent = L('ui.framed');
  box.append(a);
  document.body.replaceChildren(box);
} else {
  start().catch((e) => console.error(e));
}

async function start() {
  const $ = (id) => document.getElementById(id);
  // I13: on a risky origin keys live in memory only, and any already on disk are removed now.
  const appRootPath = new URL('./', document.baseURI).pathname;
  const risk = originRisk({ protocol: location.protocol, hostname: location.hostname, appRootPath });
  const settings = load(undefined, { risky: risk.risky });
  // P3-3: the built-in model is offered only where the browser has it; a saved choice of it elsewhere falls back to Demo.
  if (settings.provider === 'nano' && !builtinPresent()) settings.provider = 'demo';
  if (risk.risky) save(settings, undefined, { risky: true });
  const saveSettings = () => save(settings, undefined, { risky: risk.risky });

  // ---------- language, theme and keys come first (P2-1, P2-12) ----------
  const htmlEl = document.documentElement;
  const wanted = pickLocale(settings.uiLocale, navigator.languages);
  const applyTheme = () => { htmlEl.dataset.theme = settings.theme || 'auto'; };
  applyTheme();
  if (wanted !== 'en') {
    htmlEl.classList.add('i18n-wait'); // the app stays hidden until the catalog is in, or 1.5 s
    await Promise.race([setLocale(wanted), new Promise((r) => setTimeout(r, 1500))]);
    htmlEl.classList.remove('i18n-wait');
  } else {
    await setLocale('en');
  }
  // The vault modules are only loaded when a key has to be opened, written or removed.
  let vaultP = null;
  const getVault = () => {
    vaultP ||= Promise.all([import('./vault.js'), import('./idb.js')]).then(([v, i]) => v.createVault({ kv: i.openKv('updraft', 'vault') }));
    return vaultP;
  };
  // ---------- optional passkey lock (P3-8) ----------
  // The sealed keys (version 2) stay closed until the person unlocks them once, at the first run that needs a key.
  let passkeySealer = null; // opened for this page load only; never stored
  let unlockP = null;
  const hasTypedKeys = () => Object.values(settings.keys).some(Boolean);
  const passkeyLocked = () => !!settings.passkey && !passkeySealer && settings.rememberKeys && !risk.risky && settings.keysEnc?.v === 2;
  /** The passkey sealer, after one user-verified assertion (asked once per page load). null when cancelled or impossible. */
  const ensureSealer = () => {
    if (passkeySealer) return Promise.resolve(passkeySealer);
    if (!settings.passkey) return Promise.resolve(null);
    unlockP ||= (async () => {
      try {
        const pk = await import('./passkey.js');
        const prf = await pk.assertPrf({ passkey: settings.passkey });
        const sealer = pk.createSealer(await pk.deriveKey(prf));
        await openSealedKeys(settings, sealer);
        passkeySealer = sealer;
        // Settings may be open with an empty key field (the key was locked): show what was just unlocked, so closing the sheet cannot drop it.
        const shown = settings.keys[$('s-provider').value];
        if ($('settings').open && shown && !$('s-key').value) $('s-key').value = shown;
        return sealer;
      } catch { return null; }
    })().finally(() => { unlockP = null; });
    return unlockP;
  };
  // Writes are queued: two quick changes (the Remember box, then the passkey switch) must not finish out of order.
  let storing = Promise.resolve();
  const storeKeys = () => (storing = storing.then(storeKeysNow, storeKeysNow));
  const storeKeysNow = async () => {
    if (settings.passkey) {
      if (settings.rememberKeys && !risk.risky && !passkeySealer && !hasTypedKeys() && settings.keysEnc?.v === 2) return { ok: true, locked: true }; // still locked, nothing new to write
      if (settings.rememberKeys && !risk.risky && (hasTypedKeys() || passkeySealer)) {
        const sealer = await ensureSealer();
        if (!sealer) { say(L('passkey.cancelled'), { spoken: false }); return { ok: false, reason: 'passkey-cancelled' }; }
        return persistKeys(settings, sealer, { risky: risk.risky });
      }
      return persistKeys(settings, null, { risky: risk.risky });
    }
    const had = !!settings.keysEnc;
    const wantsVault = (settings.rememberKeys && !risk.risky) || had;
    let vault = null;
    if (wantsVault) { try { vault = await getVault(); } catch { vault = null; } }
    const r = await persistKeys(settings, vault, { risky: risk.risky });
    if (!r.ok && r.reason === 'vault-unavailable') say(L('ui.keys.vaultUnavailable'), { spoken: false });
    return r;
  };
  const unlock = await unlockKeys(settings, getVault, { risky: risk.risky });
  if (unlock && unlock.ok === false && unlock.reason === 'vault-unavailable' && !settings.notices.includes('vault-unavailable')) settings.notices.push('vault-unavailable');

  const PACE = { slow: { pause: 650, fly: 500 }, normal: { pause: 220, fly: 180 }, fast: { pause: 60, fly: 100 }, instant: { pause: 0, fly: 0 } };
  const reducedMotion = () => !!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
  const paceOf = (name) => {
    const p = PACE[name] || PACE.normal;
    return { pause: p.pause, fly: reducedMotion() ? 0 : p.fly };
  };
  const MAX_IMAGE_BYTES = 25 * 1024 * 1024;
  const SHARE_MAX_AGE_MS = 10 * 60 * 1000;
  const perms = () => settings.permissions;
  // The languages the instant grammars are tried in: the speech language, then the app language, then English.
  const speechBase = () => (speechTag(settings.speechLang, locale()) || 'en').split('-')[0];
  const grammarLangs = () => [speechBase(), locale().split('-')[0], 'en'];
  await loadGrammars(grammarLangs());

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
  const nano = { status: 'checking' }; // Chrome's built-in model: 'checking' | 'available' | 'downloadable' | 'downloading' | 'unavailable'
  function providerListed(id) { return id !== 'nano' || (builtinPresent() && nano.status !== 'unavailable'); }
  let camera = null; // the live camera surface, created on first use (js/camera.js)
  let cameraOverlay = null;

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
  const ICON = { ok: '✓', planned: '◌', refused: '⛔', error: '!', cancelled: '✕' };
  const STATUS_LABELS = { 'Waiting for you': 'ui.status.waitingYou', Blocked: 'ui.status.blocked', Stopped: 'ui.status.stopped', Paused: 'ui.paused.label', 'Dry run': 'gate.dry' };

  // The companion's own labels ("Waiting for you", "Dry run") come from the agent in English: show them in the app language.
  const localizeLabel = (txt) => (STATUS_LABELS[txt] ? L(STATUS_LABELS[txt]) : txt);
  phoneOverlay.localize = localizeLabel;
  photoOverlay.localize = localizeLabel;

  let stepNo = 0; // steps taken in this run (the first list item is the task itself, numbered 0)
  let statusState = 'idle';
  function setStatus(state, text) {
    statusState = state;
    $('status-dot').className = `status-dot ${state}`;
    const known = text && STATUS_LABELS[text] ? L(STATUS_LABELS[text]) : text;
    $('status-text').textContent = known || (state === 'working' && agent?.running ? L('ui.status.workingStep', { n: stepNo + 1 }) : has(`ui.status.${state}`) ? L(`ui.status.${state}`) : state);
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

  /** A localised sentence as nodes: text nodes, with every iso() value in <bdi>. */
  function tNode(key, params) {
    const frag = document.createDocumentFragment();
    for (const piece of tParts(key, params)) {
      if (typeof piece === 'string') frag.append(document.createTextNode(piece));
      else if (piece instanceof Node) frag.append(piece);
      else if (piece) { const b = document.createElement('bdi'); b.textContent = piece.name; frag.append(b); }
    }
    return frag;
  }
  const describeNode = (cmd, target) => {
    const d = describeI18n(cmd, target);
    return tNode(d.key, d.params);
  };

  const reasonParams = (p) => ({ ...p, name: iso(p?.name ?? '') });
  const reasonNodes = (decision) => {
    const items = (decision.reasons || []).filter((r) => has(`gate.${r.code}`));
    if (!items.length) return document.createTextNode(decision.reason || '');
    const frag = document.createDocumentFragment();
    items.forEach((r, i) => {
      if (i) frag.append(document.createTextNode('; '));
      frag.append(tNode(`gate.${r.code}`, reasonParams(r.params)));
    });
    return frag;
  };
  const plainReason = (decision) => {
    const items = (decision.reasons || []).filter((r) => has(`gate.${r.code}`));
    return items.length ? items.map((r) => L(`gate.${r.code}`, r.params)).join('; ') : decision.reason || '';
  };

  /** The text of a permission refusal or a limit, in the current language. */
  function blockedText(b) {
    const code = b.code || '';
    const app = PRACTICE_IDS.includes(b.app) ? L(`apps.${b.app}`) : b.app || '';
    if (code === 'perm:app') return L('blocked.perm.app', { app });
    if (code === 'perm:policy') return L('blocked.perm.policy');
    if (code === 'perm:photo') return L(b.app ? 'blocked.perm.photo' : 'blocked.perm.photoNone');
    if (code === 'perm:camera') return L('blocked.perm.camera');
    if (code === 'limit:confirm') return L('blocked.limit.confirm', { n: MAX_CONFIRMS_PER_RUN });
    const m = /^perm:(\w+)$/.exec(code);
    if (m && has(`caps.${m[1]}.label`)) return L('blocked.perm.cap', { app, cap: L(`caps.${m[1]}.label`) });
    return b.reason || L('blocked.other');
  }

  // A decision's reason as shown under a step (refusals by code, dry-run plans, and so on).
  function decisionDetail(d, fallback) {
    if (!d) return fallback;
    if (d.action === 'simulate') return d.reason === 'dry run' ? L('gate.dry') : L('gate.wouldAsk', { reason: plainReason({ ...d, reason: d.reason.replace(/^would ask first: /, '') }) });
    if (d.action === 'refuse') {
      if (/^perm:|^limit:/.test(d.code || '')) return blockedText({ code: d.code, app: d.app, cap: d.cap, reason: d.reason });
      if (has(`gate.${d.code}`)) return L(`gate.${d.code}`);
    }
    return fallback;
  }

  function addStep({ desc, parts, loc, status, detail, detailKey, decision }) {
    const li = document.createElement('li');
    li.className = `step ${status}`;
    const icon = document.createElement('span');
    icon.className = 'step-icon';
    icon.textContent = ICON[status] || '·';
    icon.setAttribute('aria-hidden', 'true');
    const d = document.createElement('span');
    d.className = 'step-desc';
    d.setAttribute('dir', 'auto');
    d.append(loc && has(loc.key) ? tNode(loc.key, loc.params) : partsNode(parts, desc));
    if (stepsEl.children.length) stepNo++;
    li.append(icon, d);
    const text = detailKey ? L(detailKey) : decisionDetail(decision, detail);
    if (text) {
      const small = document.createElement('small');
      small.setAttribute('dir', 'auto');
      small.textContent = text;
      li.append(small);
    }
    stepsEl.appendChild(li);
    $('steps-count').textContent = L('ui.steps.count', { count: stepsEl.children.length });
    li.scrollIntoView?.({ block: 'nearest' });
  }

  let bubbleTimer;
  let noVoiceShown = false;
  function say(text, { spoken = true } = {}) {
    const b = $('bubble');
    b.textContent = text;
    b.hidden = false;
    clearTimeout(bubbleTimer);
    bubbleTimer = setTimeout(() => { b.hidden = true; }, Math.max(4000, text.length * 70));
    // E21: a screenshot reply is spoken only if that app's "speak" permission is on.
    if (spoken && settings.speakReplies && maySpeak(perms(), surface, photo.appKey)) speakOut(text);
  }
  // P3-6: sentence by sentence, in order, cut at once by any barge-in (mic, typing, Stop, a new run, a pause); silent while listening.
  const speaker = new Speaker({
    lang: () => speechTag(settings.speechLang, locale()),
    rate: () => settings.speechRate,
    listening: () => !!(voice.rec || voice._starting),
  });
  async function speakOut(text) {
    const r = await speaker.enqueue(text);
    if (r.reason === 'no-voice' && !noVoiceShown) {
      noVoiceShown = true;
      say(L('voice.noVoice', { lang: langName(speechTag(settings.speechLang, locale())) }), { spoken: false });
    }
    return r;
  }

  // No carry-over (P1-6): a task string comes only from the ask box, the mic transcript or a chip.
  // Model output (answers, say, notes) is never written into #ask and never passed to run().
  let lastAnswer = null;
  const saveGuideBtn = $('answer-save'); // removed from the page where there is no IndexedDB
  const blocksText = (blocks) => blocks.map((b) => b.text ?? (b.items || []).map((it) => it.map((r) => r.text).join('')).join(' ')).join('\n');
  function showAnswer(md, { spoken = true } = {}) {
    const blocks = parseMarkdown(md);
    lastAnswer = { blocks };
    renderBlocks($('answer-body'), blocks);
    $('answer').hidden = false;
    saveGuideBtn.hidden = true; // "Save guide" appears only when a Guide run on a picture has ended (P3-1)
    offerTranslate(blocks);
    if (spoken && settings.speakReplies && maySpeak(perms(), surface, photo.appKey)) speakOut(blocksText(blocks));
  }
  $('answer-close').onclick = () => { $('answer').hidden = true; };

  // Blocked card: a permission refusal ended the run. It has no grant button.
  function showBlocked(b) {
    $('blocked-text').textContent = blockedText(b);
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
    tell('waiting');
    return new Promise((resolve) => {
      const box = $('confirm');
      const yes = $('confirm-yes');
      $('confirm-text').replaceChildren(describeNode(cmd, target), L('ui.question'));
      // The preview comes from the live target (what would really be sent) and the exact text to be typed.
      // The model's own words about what it is doing never appear here. textContent only; bidi controls are shown, not obeyed.
      const typed = cmd.verb === 'type' && cmd.args ? String(cmd.args.text ?? '') : '';
      $('confirm-preview').textContent = showBidi([typed, (target && target.preview) || ''].filter(Boolean).join('\n'));
      $('confirm-origin').hidden = !info.modelWritten;
      $('confirm-reason').replaceChildren(tNode('ui.confirm.because', { reason: reasonNodes(decision) }));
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
      language: speechTag(settings.speechLang, locale()),
      langs: grammarLangs(),
    }),
    ui: {
      state: (s, label) => setStatus(s, s === 'paused' && label ? label : undefined),
      step: addStep,
      cancelConfirm: () => agentCancelConfirm?.(),
      paused: (on) => { $('paused').hidden = !on; if (on) { speaker.cancel(); setStatus('paused', 'Paused'); } },
      say: (text, o) => say(o?.key && has(o.key) ? L(o.key) : text),
      answer: showAnswer,
      confirm: confirmStep,
      blocked: showBlocked,
      done: (r) => {
        setStatus(r.ok ? 'done' : 'paused', r.summary ? L(r.ok ? 'ui.status.doneWith' : 'ui.status.stoppedWith', { summary: r.summary }) : undefined);
        document.body.dataset.lastResult = JSON.stringify({ ok: r.ok, summary: r.summary, instant: r.instant, blocked: r.blocked || null });
        tell('end', r.ok);
      },
      error: (msg) => {
        setStatus('error', msg.length > 90 ? `${msg.slice(0, 88)}…` : msg);
        addStep({ desc: L('ui.steps.error'), status: 'error', detail: msg });
        document.body.dataset.lastResult = JSON.stringify({ ok: false, summary: msg });
        tell('end', false);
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
    $('go-glyph').textContent = on ? '■' : '➤';
    $('go-glyph').classList.toggle('glyph-dir', !on);
    $('go').setAttribute('aria-label', on ? L('ui.stop') : L('ui.run'));
    $('settings-btn').disabled = on; // B7: the modal would hide Stop
    if (!on) showUpdateIfIdle();
    panel.render();
  }

  function askConsent() {
    const p = settings.provider;
    if (p === 'demo' || PROVIDERS[p]?.builtin) return Promise.resolve(true); // nothing leaves the device
    const host = providerHost(p, settings.baseUrls[p]);
    if (settings.consented[p] === host) return Promise.resolve(true);
    $('consent-text').textContent = egress(p, settings.baseUrls[p], { camera: perms().device.liveCamera === true });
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

  async function run(text, { mode: forcedMode, intent = null } = {}) {
    const task = String(text || '').trim();
    if (!task || agent.running) return;
    if (surface === 'photo') {
      if (!photo.dataUrl) {
        say(L('ui.photo.needShot'));
        return;
      }
      if (!photo.appKey) {
        say(L('ui.photo.needApp'));
        $('photo-app').focus();
        return;
      }
    }
    if (surface === 'camera' && (!camera || !camera.live || !canGuide(perms(), '@camera'))) {
      say(L('camera.off'), { spoken: false });
      return;
    }
    const askable = surface === 'phone' || canGuide(perms(), surface === 'camera' ? '@camera' : photo.appKey);
    // P3-8: remembered keys sealed by a passkey open once per page load, at the first run that needs one. Cancel: the run does not start.
    if (askable && PROVIDERS[settings.provider]?.needsKey && !settings.keys[settings.provider] && passkeyLocked() && !(await ensureSealer())) {
      say(L('passkey.cancelled'), { spoken: false });
      return;
    }
    if (askable && !(await askConsent())) return;
    speaker.cancel();
    lessonRunner?.stop();
    closeReplay();
    lastRunGuide = null;
    stepsEl.replaceChildren();
    stepNo = 0;
    $('steps-count').textContent = '';
    $('answer').hidden = true;
    $('blocked').hidden = true;
    delete document.body.dataset.lastResult;
    const mode = surface !== 'phone' ? 'guide' : forcedMode || settings.mode;
    applyPace();
    try {
      // I16: a camera frame is captured only now, because the user submitted a task on this surface.
      if (surface === 'camera') {
        try {
          const f = camera.freeze();
          cameraOverlay.setSize(f.width, f.height);
          cameraOverlay.moveTo(f.width * 0.85, f.height * 0.9, '', 0);
        } catch {
          say(L('camera.denied'), { spoken: false });
          return;
        }
      }
      setRunning(true);
      addStep({ desc: `“${task}”`, status: 'ok', detail: `${mode} · ${providerLabel(settings.provider)}` });
      // The picture this run looks at, kept only so "Save guide" can store it (nothing is written unless the person presses it).
      const shot = surface === 'photo' ? { dataUrl: photo.dataUrl, width: photo.width, height: photo.height, app: photo.appKey } : surface === 'camera' ? { dataUrl: camera.dataUrl, width: camera.width, height: camera.height, app: '@camera' } : null;
      const res = await agent.run(task, { mode, intent });
      recordPerf(res, mode);
      if (shot && shot.dataUrl && mode === 'guide' && res?.ok && !$('answer').hidden && agent.executed.length) {
        lastRunGuide = { ...shot, task, executed: [...agent.executed] };
        saveGuideBtn.hidden = false;
      }
      const ft = [...(agent.stats?.firstTokenMs || [])].sort((x, y) => x - y);
      if (settings.provider !== 'demo' && ft.length && res && !res.instant) {
        const first = stepsEl.firstElementChild?.querySelector('small');
        if (first) first.textContent += ` · ${ft[Math.floor((ft.length - 1) / 2)]} ms`;
      }
    } catch (e) {
      agent.ui.error(String(e?.message || e));
    } finally {
      setRunning(false);
      $('ask').value = '';
      autoGrow();
      refreshRoutineBtn();
      camera?.touch();
    }
  }

  function stopAll() {
    agent.stop();
    agentCancelConfirm?.();
    speaker.cancel();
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
  $('skip-link').addEventListener('click', (e) => { e.preventDefault(); ask.focus(); });

  // P1-11: a real touch on the practice phone during a run pauses it. Updraft never resumes by itself.
  $('phone-stack').addEventListener('pointerdown', (e) => { if (e.isTrusted && agent.running) agent.pause('touch'); }, true);
  $('paused-resume').addEventListener('click', () => { agent.resume(); $('paused').hidden = true; });
  $('paused-stop').addEventListener('click', () => stopAll());
  ask.addEventListener('keydown', (e) => {
    speaker.cancel(); // any key in the ask box is barge-in (P3-6)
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

  // Chips: the label (in the app language) is the task; the intent tells the Demo model what it means.
  const CHIPS = {
    phone: [
      { id: 'search', intent: { kind: 'search', q: 'Jev' } },
      { id: 'message', intent: { kind: 'message', who: 'Ava', text: 'chips.messageText' } },
      { id: 'dark', intent: { kind: 'toggle', id: 'dark', want: true } },
      { id: 'note', intent: { kind: 'note', text: 'chips.noteText' } },
      { id: 'cart', intent: { kind: 'buy', item: 'p3', pay: true } },
      { id: 'scroll' },
      { id: 'bluetooth', guide: true, intent: { kind: 'how', topic: 'settings', id: 'bluetooth' } },
      { id: 'describe', guide: true, task: 'chips.describeTask', intent: { kind: 'how', topic: 'other' } },
      { id: 'lessons', open: 'lessons' },
      { id: 'routines', open: 'routines' },
    ],
    photo: [{ id: 'photo.dark', guide: true }, { id: 'photo.search', guide: true }, { id: 'photo.what', guide: true }, { id: 'translate', guide: true, task: 'chips.translateTask' }, { id: 'describe', guide: true, task: 'chips.describeTask' }, { id: 'guides', open: 'guides' }],
    camera: [{ id: 'translate', guide: true, task: 'chips.translateTask' }, { id: 'describe', guide: true, task: 'chips.describeTask' }, { id: 'photo.what', guide: true }, { id: 'guides', open: 'guides' }],
  };
  function renderChips() {
    const box = $('chips');
    box.replaceChildren();
    for (const c of CHIPS[surface] || []) {
      if (c.open === 'guides' && !window.indexedDB) continue;
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'chip';
      const label = L(`chips.${c.id}`);
      b.textContent = label;
      if (c.open) { // not a task: opens a sheet
        b.onclick = () => ({ lessons: openLessons, routines: openRoutines, guides: openGuides })[c.open]();
        box.appendChild(b);
        continue;
      }
      const task = c.task ? L(c.task, { lang: langName(locale()) }) : label;
      // The intent's text fields name catalog keys, so the typed text is in the app language too.
      const intent = c.intent ? Object.fromEntries(Object.entries(c.intent).map(([k, v]) => [k, typeof v === 'string' && v.startsWith('chips.') ? L(v) : v])) : null;
      // B8: one task in the right mode; the saved mode is not touched.
      b.onclick = () => run(task, { mode: c.guide ? 'guide' : settings.mode === 'guide' ? 'drive' : settings.mode, intent });
      box.appendChild(b);
    }
  }

  const mic = $('mic');
  let iosNoVoice = false;
  const voice = new Voice({
    lang: speechTag(settings.speechLang, locale(), navigator.language),
    allowed: () => perms().device.microphone,
    onPartial: (t) => { ask.value = t; askFromPerson = true; refreshRoutineBtn(); autoGrow(); },
    onFinal: (t) => run(t),
    onStable: (t) => {
      // P2-15: scroll, page, again/more and clear can run while the person is still speaking.
      if (surface !== 'phone' || agent.running || settings.mode === 'guide') return;
      const cmd = agent.instant.matchEarly(t, { width: SCREEN_W, height: SCREEN_H }, { langs: grammarLangs(), peek: true });
      if (cmd) { voice.cancel(); run(t); }
    },
    onUnavailable: (tag) => { setMicOn(false); say(L('voice.langUnavailable', { lang: langName(tag) }), { spoken: false }); ask.focus(); },
    onStartFailure: () => {
      // Standalone iPhone: the page cannot use the recogniser. Show the keyboard microphone instead.
      if (ios && isStandalone() && perms().device.microphone) {
        iosNoVoice = true;
        mic.hidden = true;
        say(L('voice.useKeyboard'), { spoken: false });
        ask.focus();
      }
    },
    onState: (s) => {
      setMicOn(s === 'listening');
      setStatus(s === 'listening' ? 'listening' : 'idle');
      (surface === 'phone' ? phoneOverlay : surface === 'camera' ? cameraOverlay : photoOverlay)?.setState(s === 'listening' ? 'listening' : 'idle');
    },
    onError: (code, detail) => say(code === 'denied' ? L('voice.denied') : L('voice.error', { error: detail || code }), { spoken: false }),
  });
  function setMicOn(on) {
    mic.classList.toggle('on', on);
    mic.setAttribute('aria-pressed', String(on));
    mic.setAttribute('aria-label', L(on ? 'ui.mic.stop' : 'ui.mic.start'));
  }
  if (!speechSupported()) {
    mic.classList.add('unsupported');
    mic.title = L('ui.mic.unsupported');
  }
  let holding = false;
  let suppressClickUntil = 0;
  async function beginListening() {
    if (!perms().device.microphone || iosNoVoice) return false;
    if (!speechSupported()) { say(L('voice.notAvailable'), { spoken: false }); return false; }
    if (!settings.voiceNoticeSeen) {
      // S10: say once where the audio may go before the first use.
      const dlg = $('voice-notice');
      dlg.returnValue = '';
      dlg.onclose = () => {
        dlg.onclose = null;
        if (dlg.returnValue === 'yes') { settings.voiceNoticeSeen = true; saveSettings(); say(L(settings.micMode === 'hold' ? 'ui.mic.holdHint' : 'ui.mic.tapHint'), { spoken: false }); }
      };
      dlg.showModal();
      return false;
    }
    if (agent.running) stopAll();
    speaker.cancel();
    voice.lang = speechTag(settings.speechLang, locale(), navigator.language);
    return voice.start();
  }
  function toggleMic() {
    warmNow();
    speaker.cancel();
    if (voice.rec || voice._starting) { voice.stop(); return; }
    beginListening();
  }
  // Hold mode: press to talk, release to send. Toggle mode (default): tap to start, tap to stop.
  mic.addEventListener('pointerdown', (e) => {
    warmNow();
    speaker.cancel();
    if (settings.micMode !== 'hold') return;
    e.preventDefault();
    holding = true;
    beginListening().then((ok) => { if (!ok) holding = false; else if (!holding) voice.stop(); });
    mic.setPointerCapture?.(e.pointerId);
  });
  const release = () => { if (holding) { holding = false; voice.stop(); } };
  mic.addEventListener('pointerup', release);
  mic.addEventListener('pointercancel', release);
  mic.addEventListener('click', (e) => {
    if ((e.detail === 0 && Date.now() < suppressClickUntil) || settings.micMode === 'hold') return; // the click a key press can synthesise
    toggleMic();
  });
  // The keyboard always toggles, in both modes.
  mic.addEventListener('keydown', (e) => {
    if ((e.key === 'Enter' || e.key === ' ') && !e.repeat) {
      e.preventDefault();
      suppressClickUntil = Date.now() + 400;
      toggleMic();
    }
  });
  mic.addEventListener('keyup', (e) => { if (e.key === ' ') e.preventDefault(); });
  mic.addEventListener('contextmenu', (e) => e.preventDefault());
  setMicOn(false);

  // Esc cancels an open confirmation; Esc twice within a second stops everything (as in Freefall).
  let lastEsc = 0;
  window.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    if (!$('confirm').hidden) agentCancelConfirm?.();
    const now = Date.now();
    if (now - lastEsc < 1000) { stopAll(); lastEsc = 0; } else lastEsc = now;
  });

  // ---------- modes and surfaces ----------
  function paintModes(active) {
    for (const b of document.querySelectorAll('.modes [data-mode]')) {
      const on = b.dataset.mode === active;
      b.setAttribute('aria-checked', String(on));
      b.tabIndex = on ? 0 : -1;
    }
  }
  function setMode(mode) {
    settings.mode = mode;
    saveSettings();
    paintModes(mode);
    document.body.dataset.mode = mode;
  }
  for (const b of document.querySelectorAll('.modes [data-mode]')) {
    b.addEventListener('click', () => {
      if (agent.running) return;
      if (surface !== 'phone' && b.dataset.mode !== 'guide') { say(L('ui.mode.photoNote')); return; }
      setMode(b.dataset.mode);
    });
  }
  // ARIA radio group: arrow keys move and select, one tab stop.
  document.querySelector('.modes').addEventListener('keydown', (e) => {
    const dir = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
    if (!dir || agent.running) return;
    const flip = htmlEl.dir === 'rtl' && (e.key === 'ArrowRight' || e.key === 'ArrowLeft') ? -1 : 1;
    const btns = [...document.querySelectorAll('.modes [data-mode]')].filter((b) => !b.disabled);
    const i = btns.indexOf(document.activeElement);
    if (i < 0) return;
    e.preventDefault();
    const next = btns[(i + dir * flip + btns.length) % btns.length];
    next.focus();
    next.click();
  });

  const visibleTabs = () => [...document.querySelectorAll('[role=tab][data-surface]')].filter((t) => !t.hidden);
  function setSurface(name) {
    if (agent.running) return;
    if (name === 'camera' && !camera) return;
    if (surface === 'camera' && name !== 'camera') camera?.stop();
    if (name !== 'photo') closeReplay(); // a replay draws on the screenshot surface
    if (name !== 'phone') lessonRunner?.stop(); // a lesson points at the practice phone
    surface = name;
    for (const t of document.querySelectorAll('[role=tab][data-surface]')) {
      const on = t.dataset.surface === name;
      t.setAttribute('aria-selected', String(on));
      t.tabIndex = on ? 0 : -1;
    }
    $('surface-phone').hidden = name !== 'phone';
    $('surface-photo').hidden = name !== 'photo';
    $('surface-camera').hidden = name !== 'camera';
    document.body.dataset.surface = name;
    agent.setSurface(name === 'phone' ? phone : name === 'camera' ? camera : photo);
    agent.overlay = name === 'phone' ? phoneOverlay : name === 'camera' ? cameraOverlay : photoOverlay;
    for (const b of document.querySelectorAll('.modes [data-mode]')) b.disabled = name !== 'phone' && b.dataset.mode !== 'guide';
    if (name !== 'phone') paintModes('guide');
    else setMode(settings.mode);
    renderChips();
    refreshCameraUi();
    if (name === 'phone') requestAnimationFrame(fitPhone);
  }
  for (const t of document.querySelectorAll('[role=tab][data-surface]')) {
    t.addEventListener('click', async () => {
      if (t.dataset.surface === 'camera') await ensureCamera();
      setSurface(t.dataset.surface);
    });
  }
  // ARIA tabs: arrow keys, Home and End move and select, one tab stop.
  document.querySelector('.surface-tabs').addEventListener('keydown', (e) => {
    const tabs = visibleTabs();
    const i = tabs.indexOf(document.activeElement);
    if (i < 0) return;
    const flip = htmlEl.dir === 'rtl' ? -1 : 1;
    let next = null;
    if (e.key === 'ArrowRight') next = tabs[(i + flip + tabs.length) % tabs.length];
    else if (e.key === 'ArrowLeft') next = tabs[(i - flip + tabs.length) % tabs.length];
    else if (e.key === 'Home') next = tabs[0];
    else if (e.key === 'End') next = tabs[tabs.length - 1];
    if (!next) return;
    e.preventDefault();
    next.focus();
    next.click();
  });

  // ---------- live camera (P2-9) ----------
  const camSupported = !!navigator.mediaDevices?.getUserMedia;
  $('tab-camera').hidden = !camSupported;
  async function ensureCamera() {
    if (camera || !camSupported) return;
    const { createCameraSurface } = await import('./camera.js');
    cameraOverlay = new Overlay($('overlay-camera'));
    cameraOverlay.localize = localizeLabel;
    camera = createCameraSurface({
      video: $('cam'),
      still: $('cam-still'),
      policy: perms,
      onChange: refreshCameraUi,
      onIdle: () => say(L('camera.idle'), { spoken: false }),
    });
    if (window.updraft) window.updraft.camera = camera;
    applyMagnifier();
  }
  function refreshCameraUi() {
    const allowed = perms().device.liveCamera === true;
    const live = !!camera && camera.live;
    $('cam-start').disabled = !allowed || live;
    $('cam-start').hidden = live;
    $('cam-stop').hidden = !live;
    $('cam-live').hidden = !(live && camera.frozen);
    $('cam-on').hidden = !live;
    $('camera-frame').hidden = !live;
    $('camera-intro').hidden = live;
    const hint = $('camera-hint');
    hint.hidden = allowed || live;
    hint.textContent = allowed ? '' : L('camera.off');
  }
  $('cam-start').addEventListener('click', async () => {
    if (perms().device.liveCamera !== true) { refreshCameraUi(); return; }
    await ensureCamera();
    try {
      await camera.start();
      const fit = () => { if ($('cam').videoWidth) $('camera-frame').style.aspectRatio = `${$('cam').videoWidth} / ${$('cam').videoHeight}`; };
      fit();
      $('cam').addEventListener('loadedmetadata', fit, { once: true });
    } catch (e) {
      say(L(e?.message === 'camera-off' ? 'camera.off' : 'camera.denied'), { spoken: false });
    }
    refreshCameraUi();
  });
  $('cam-stop').addEventListener('click', () => { camera?.stop(); refreshCameraUi(); });
  $('cam-live').addEventListener('click', () => { cameraOverlay.clear(); camera?.unfreeze(); refreshCameraUi(); });
  // Hidden page: the camera goes off at once.
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') { camera?.stop(); refreshCameraUi(); } });
  window.addEventListener('pagehide', () => camera?.stop());

  // ---------- screenshots ----------
  const MAX_SIDE = 1280;
  function renderPhotoSelect() {
    const sel = $('photo-app');
    const p = perms();
    const opt = (value, text, disabled = false) => Object.assign(document.createElement('option'), { value, textContent: text, disabled });
    const enabled = Object.entries(p.real).filter(([, r]) => r.enabled);
    sel.replaceChildren(opt('', L('ui.photo.choosePlaceholder')), ...enabled.map(([k, r]) => opt(k, r.name)), opt('other', L('ui.photo.other'), !p.allowUnlisted));
    if (!canGuide(p, photo.appKey)) photo.appKey = '';
    sel.value = photo.appKey;
  }
  $('photo-app').addEventListener('change', (e) => { photo.appKey = e.target.value; });
  $('photo-add-app').addEventListener('click', () => openApps());

  async function loadPhoto(file) {
    if (!file || !/^image\//.test(file.type || 'image/')) return;
    if (file.size > MAX_IMAGE_BYTES) { say(L('ui.photo.tooBig'), { spoken: false }); return; }
    const url = URL.createObjectURL(file);
    try {
      const img = await new Promise((res, rej) => {
        const i = new Image();
        i.onload = () => res(i);
        i.onerror = () => rej(new Error(L('ui.photo.notImage')));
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
    $('photo-file-text').dataset.i18n = 'ui.photo.chooseIos';
    $('photo-file-text').textContent = L('ui.photo.chooseIos');
    $('photo-hint').dataset.i18n = 'ui.photo.iosHint';
    $('photo-hint').textContent = L('ui.photo.iosHint');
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
        say(L('ui.photo.noClipboard'), { spoken: false });
      } catch {
        say(L('ui.photo.pasteDenied'), { spoken: false });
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

  // ---------- translate the answer on this device (P2-10) ----------
  let translateState = null;
  async function offerTranslate(blocks) {
    const btn = $('answer-translate');
    btn.hidden = true;
    translateState = null;
    if (!('Translator' in globalThis && 'LanguageDetector' in globalThis)) return;
    const od = await import('./ondevice.js');
    const text = blocks.map((b) => b.text ?? (b.items || []).map((it) => it.map((r) => r.text).join('')).join(' ')).join('\n');
    const det = await od.needsTranslation(text, locale());
    if (!det) return;
    const target = locale().split('-')[0];
    const avail = await od.pairAvailability(det.lang, target);
    if (avail !== 'available' && avail !== 'downloadable') return;
    translateState = { od, blocks, source: det.lang, target };
    btn.textContent = L(avail === 'downloadable' ? 'translate.download' : 'translate.button');
    btn.hidden = false;
  }
  $('answer-translate').addEventListener('click', async () => {
    const st = translateState;
    if (!st) return;
    const btn = $('answer-translate');
    btn.disabled = true;
    btn.textContent = L('translate.working');
    try {
      const out = await st.od.translateBlocks(st.blocks, st.source, st.target);
      renderBlocks($('answer-body'), out);
    } catch { /* leave the original */ }
    btn.hidden = true;
    btn.disabled = false;
  });

  // ---------- settings ----------
  const sel = $('s-provider');
  function fillProviders() {
    sel.replaceChildren();
    for (const [id] of Object.entries(PROVIDERS)) {
      if (!providerListed(id)) continue;
      const o = document.createElement('option');
      o.value = id;
      o.textContent = providerLabel(id);
      sel.appendChild(o);
    }
  }
  fillProviders();
  function fillLangSelects() {
    const ui = $('s-ui-lang');
    const optionFor = (value, text) => Object.assign(document.createElement('option'), { value, textContent: text });
    ui.replaceChildren(optionFor('', L('settings.auto')));
    for (const tag of SUPPORTED) {
      const name = langName(tag);
      // Catalogs ship as machine drafts: until a native speaker has reviewed one (REVIEWED), it is marked (beta).
      ui.append(optionFor(tag, tag !== 'en' && !REVIEWED.has(tag) ? L('settings.beta', { name }) : name));
    }
    ui.value = settings.uiLocale;
    const sp = $('s-speech-lang');
    sp.replaceChildren(optionFor('', L('settings.speechAuto')));
    for (const tag of SPEECH_LANGS) sp.append(optionFor(tag, `${langName(tag)} (${tag})`));
    sp.value = settings.speechLang;
  }
  let shownProvider = settings.provider;
  function fillSettings() {
    const p = sel.value;
    shownProvider = p;
    const info = PROVIDERS[p];
    $('s-model').value = settings.models[p] || info.defaultModel;
    $('s-model').disabled = p === 'demo' || p === 'nano';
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
      a.setAttribute('dir', 'ltr');
      hint.append(tNode('settings.getKey', { host: a }));
    } else if (p === 'ollama') hint.textContent = L('settings.ollama');
    $('s-base-row').hidden = !info.local || !!info.builtin; // I14: hosted providers have a fixed address
    $('s-base').value = settings.baseUrls[p] || info.base || '';
    $('s-provider-hint').textContent = p === 'openrouter' ? L('settings.openrouter') : '';
    $('s-egress').textContent = egress(p, info.local ? $('s-base').value : '', { camera: perms().device.liveCamera === true });
    refreshNanoBox();
  }
  function refreshRemember() {
    const box = $('s-remember');
    box.checked = settings.rememberKeys && !risk.risky;
    box.disabled = risk.risky;
    $('s-remember-row').classList.toggle('disabled', risk.risky);
    // The placeholder must say what really happens to a key typed here.
    $('s-key').placeholder = L(box.checked ? 'settings.keyPlaceholderSaved' : 'settings.keyPlaceholderSession');
    $('s-remember-hint').textContent = risk.risky ? L('settings.rememberRisky') : L(box.checked ? 'settings.rememberOn' : 'settings.rememberOff');
  }
  // Another tab turned "remember" off or forgot the keys: this tab must not write them back (I13).
  window.addEventListener('storage', (e) => {
    if (e.storageArea !== localStorage || (e.key !== null && e.key !== STORAGE_KEY)) return;
    adoptRemember(settings, e.key === null ? null : e.newValue);
    if ($('settings').open) refreshRemember();
  });
  $('s-remember').addEventListener('change', async () => {
    if (risk.risky) { $('s-remember').checked = false; return; }
    settings.rememberKeys = $('s-remember').checked;
    readProviderFields(shownProvider);
    refreshRemember();
    await storeKeys(); // turning it off removes keys from disk at once; turning it on seals them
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
  async function readSettings() {
    readProviderFields(shownProvider);
    settings.provider = sel.value;
    settings.speakReplies = $('s-speak').checked;
    settings.pace = $('s-pace').value;
    settings.speechLang = SPEECH_LANGS.includes($('s-speech-lang').value) ? $('s-speech-lang').value : '';
    settings.speechRate = Math.min(2, Math.max(0.5, Number($('s-rate').value) || 1));
    settings.theme = ['auto', 'dark', 'light', 'contrast'].includes($('s-theme').value) ? $('s-theme').value : 'auto';
    settings.micMode = $('s-mic-mode').value === 'hold' ? 'hold' : 'toggle';
    settings.magnifier = $('s-magnifier').checked;
    if ($('s-notify')) settings.notifyDone = $('s-notify').checked;
    const newLocale = SUPPORTED.includes($('s-ui-lang').value) ? $('s-ui-lang').value : '';
    const changedLocale = newLocale !== settings.uiLocale;
    settings.uiLocale = newLocale;
    applyPace();
    applyTheme();
    applyMagnifier();
    saveSettings();
    voice.lang = speechTag(settings.speechLang, locale(), navigator.language);
    await storeKeys();
    if (changedLocale) await setLocale(pickLocale(settings.uiLocale, navigator.languages));
    await loadGrammars(grammarLangs());
  }
  sel.addEventListener('change', () => { readProviderFields(shownProvider); fillSettings(); });
  $('s-base').addEventListener('input', () => {
    const v = $('s-base').value.trim();
    const bad = PROVIDERS[sel.value].local && v && !isLocalUrl(v);
    $('s-provider-hint').textContent = bad ? L('settings.baseBad') : '';
    $('s-egress').textContent = egress(sel.value, bad ? '' : v, { camera: perms().device.liveCamera === true });
  });
  $('settings-btn').addEventListener('click', () => {
    if (agent.running) return;
    sel.value = settings.provider;
    fillLangSelects();
    $('s-speak').checked = settings.speakReplies;
    $('s-pace').value = settings.pace;
    $('s-rate').value = String(settings.speechRate);
    $('s-theme').value = settings.theme;
    $('s-mic-mode').value = settings.micMode;
    $('s-magnifier').checked = settings.magnifier;
    if ($('s-notify')) { $('s-notify').checked = settings.notifyDone && Notification.permission === 'granted'; $('s-notify-hint').textContent = L('settings.notify.hint'); }
    if ($('s-passkey')) { $('s-passkey').checked = !!settings.passkey; $('s-passkey-hint').textContent = L('settings.passkey.hint'); }
    renderDiagnostics();
    $('s-voice-hint').textContent = '';
    fillSettings();
    $('settings').showModal();
  });
  $('settings').addEventListener('close', () => { readSettings(); });
  $('s-forget').addEventListener('click', async () => {
    forgetKeys(settings);
    saveSettings();
    $('s-key').value = '';
    refreshRemember();
    say(L('ui.keys.removed'), { spoken: false });
    try { await (await getVault()).destroy(); } catch { /* no vault */ }
  });
  $('s-reset').addEventListener('click', () => { phone.reset(); phoneOverlay.clear(); say(L('ui.reset.done'), { spoken: false }); });
  $('s-apps').addEventListener('click', () => { $('settings').close(); openApps({ invoker: $('apps-btn') }); });
  $('s-test-voice').addEventListener('click', async () => {
    const tag = speechTag($('s-speech-lang').value, $('s-ui-lang').value || locale());
    const r = await speak(L('voice.testPhrase'), tag, Number($('s-rate').value) || 1);
    $('s-voice-hint').textContent = r.reason === 'no-voice' ? L('voice.noVoice', { lang: langName(tag) }) : '';
  });
  // The footer: the version and the digest of the files this page is running (a user can compare it with the release).
  let buildDigest = 'dev';
  async function showBuild() {
    let build = 'dev';
    try {
      const c = navigator.serviceWorker?.controller;
      if (c) {
        build = await new Promise((resolve) => {
          const ch = new MessageChannel();
          ch.port1.onmessage = (ev) => resolve(typeof ev.data === 'string' && /^[0-9a-f]{12}$/.test(ev.data) ? ev.data : 'dev');
          c.postMessage({ type: 'DIGEST' }, [ch.port2]);
          setTimeout(() => resolve('dev'), 800);
        });
      }
    } catch { /* dev */ }
    buildDigest = build;
    $('s-version').textContent = L('settings.build', { version: VERSION, build });
  }
  showBuild();

  // ---------- magnifier (P2-11) ----------
  function applyMagnifier() {
    phoneOverlay.setMagnifier(settings.magnifier ? { mode: 'ring' } : null);
    photoOverlay.setMagnifier(settings.magnifier ? { mode: 'lens', source: () => $('photo') } : null);
    cameraOverlay?.setMagnifier(settings.magnifier ? { mode: 'lens', source: () => ($('cam-still').hidden ? $('cam') : $('cam-still')) } : null);
  }
  applyMagnifier();

  // ---------- apps & permissions ----------
  let pendingDemo = false;
  let pendingLessons = false;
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
    if (!p.device.liveCamera && camera?.live) camera.stop(); // revoking the permission turns the camera off at once
    refreshCameraUi();
    refreshCaptureUi();
    panel.render();
  }
  function setPerms(next, info = {}) {
    settings.permissions = next;
    saveSettings();
    if (info.audit) {
      audit.record({ kind: 'perm', app: info.audit.app || '', outcome: info.audit.on ? 'granted' : 'revoked', desc: info.audit.desc || '', ...(info.audit.loc ? { loc: info.audit.loc } : {}) });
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
    screenCapture: () => hasCapture,
    setPerms,
    scanIds: () => phone.listApps(),
    isRunning: () => agent.running,
    stop: stopAll,
    revokeAll: () => {
      stopAll();
      camera?.stop();
      setPerms(revokeAll(perms()), {});
      audit.record({ kind: 'perm', outcome: 'revoked', desc: 'Revoke all', loc: { key: 'apps.log.revokeAll', params: {} } });
      $('blocked').hidden = true;
    },
    audit,
    onClose: () => {
      if (!settings.permsOnboarded) { settings.permsOnboarded = true; saveSettings(); }
      if (pendingDemo) {
        pendingDemo = false;
        if (appEnabled(perms(), 'directory')) { setMode('drive'); run(L('chips.search'), { intent: { kind: 'search', q: 'Jev' } }); }
      }
      if (pendingLessons) { pendingLessons = false; openLessons(); }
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
    $('install-steps').replaceChildren(...steps.map((k) => Object.assign(document.createElement('li'), { textContent: L(k) })));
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

  // =================== P3 (v1.5.0) ===================

  // ---------- a small question sheet (used before removing the oldest saved guide) ----------
  function askQuestion({ title, text, yes }) {
    const dlg = $('question');
    $('question-title').textContent = title;
    $('question-text').textContent = text;
    $('question-yes').textContent = yes;
    dlg.returnValue = '';
    return new Promise((resolve) => {
      dlg.onclose = () => { dlg.onclose = null; resolve(dlg.returnValue === 'yes'); };
      dlg.showModal();
    });
  }
  const openSheet = (id) => { const d = $(id); if (!d.open) d.showModal(); };
  const closeSheet = (id) => { const d = $(id); if (d.open) d.close(); };

  // ---------- performance log and diagnostics (P3-9): local only, never sent ----------
  let perfWrites = Promise.resolve();
  function recordPerf(res, mode) {
    const st = agent.stats || {};
    const entry = {
      provider: settings.provider, model: settings.models[settings.provider] || PROVIDERS[settings.provider]?.defaultModel, mode, surface,
      turns: res?.turns, commands: res?.commands, firstTokenMs: [...(st.firstTokenMs || [])], totalMs: st.totalMs, instant: res?.instant === true, ok: res?.ok === true,
    };
    perfWrites = perfWrites.then(async () => { try { (await import('./perflog.js')).createPerfLog().record(entry); } catch { /* best effort */ } });
  }
  async function renderDiagnostics() {
    await perfWrites;
    const ul = $('s-diag-list');
    ul.replaceChildren();
    $('s-diag-status').textContent = '';
    $('s-diag-copy').hidden = !navigator.clipboard?.writeText;
    let rows = [];
    try { rows = (await import('./perflog.js')).createPerfLog().summary(); } catch { rows = []; }
    if (!rows.length) { ul.append(Object.assign(document.createElement('li'), { textContent: L('settings.diag.none') })); return; }
    const ms = (v) => (v == null ? L('settings.diag.na') : L('settings.diag.ms', { ms: v }));
    for (const r of rows) {
      ul.append(Object.assign(document.createElement('li'), { textContent: L('settings.diag.row', { provider: providerLabel(r.provider), runs: L('settings.diag.runs', { count: r.runs }), median: ms(r.medianMs), worst: ms(r.worstMs) }) }));
    }
  }
  $('s-diag-copy').addEventListener('click', async () => {
    try {
      const log = (await import('./perflog.js')).createPerfLog();
      await navigator.clipboard.writeText(log.diagnostics({ version: VERSION, build: buildDigest, locale: locale(), userAgent: navigator.userAgent, displayMode: isStandalone() ? 'standalone' : 'browser' }));
      $('s-diag-status').textContent = L('settings.diag.copied');
    } catch { /* clipboard refused */ }
  });
  $('s-diag-clear').addEventListener('click', async () => {
    try { (await import('./perflog.js')).createPerfLog().clear(); } catch { /* nothing to clear */ }
    await renderDiagnostics();
    $('s-diag-status').textContent = L('settings.diag.cleared');
  });

  // ---------- finished in the background (P3-7): a badge, and a fixed-wording notification if the person asked for it ----------
  let notifierP = null;
  const notifier = () => (notifierP ||= import('./notify.js').then((m) => m.createNotifier({ getRegistration: () => navigator.serviceWorker?.getRegistration(), enabled: () => settings.notifyDone, t: L })));
  function tell(what, ok) {
    if (!document.hidden) return;
    notifier().then((n) => (what === 'waiting' ? n.waiting() : n.runEnded(ok === true))).catch(() => {});
  }
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && notifierP) notifier().then((n) => n.clear()).catch(() => {}); });
  const notifyOk = !!window.Notification && 'serviceWorker' in navigator && typeof ServiceWorkerRegistration === 'function' && 'showNotification' in ServiceWorkerRegistration.prototype;
  if (!notifyOk) $('s-notify-box').remove(); // absent, not disabled
  else $('s-notify-box').hidden = false;
  $('s-notify')?.addEventListener('change', async () => {
    const box = $('s-notify');
    $('s-notify-hint').textContent = L('settings.notify.hint');
    if (!box.checked) return;
    let perm = Notification.permission;
    if (perm === 'default') { try { perm = await Notification.requestPermission(); } catch { perm = 'denied'; } }
    if (perm !== 'granted') { box.checked = false; $('s-notify-hint').textContent = L('settings.notify.denied'); }
  });

  // ---------- passkey lock switch (P3-8): present only where the browser reports the PRF extension ----------
  passkeySupported().then((ok) => {
    if (ok) $('s-passkey-box').hidden = false; else $('s-passkey-box').remove();
  }).catch(() => $('s-passkey-box').remove());
  $('s-passkey')?.addEventListener('change', async () => {
    const box = $('s-passkey');
    const on = box.checked;
    $('s-passkey-hint').textContent = L('settings.passkey.hint');
    try {
      const pk = await import('./passkey.js');
      if (on) {
        readProviderFields(shownProvider);
        const made = await pk.registerPasskey();
        settings.passkey = made.passkey;
        passkeySealer = pk.createSealer(await pk.deriveKey(made.prf));
        await storeKeys(); // existing remembered keys are sealed with the passkey from now on
      } else {
        const sealer = await ensureSealer(); // turning it off needs an unlock first
        if (!sealer) { box.checked = true; say(L('passkey.cancelled'), { spoken: false }); return; }
        settings.passkey = null;
        passkeySealer = null;
        await storeKeys(); // sealed again with the IndexedDB key
      }
      saveSettings();
    } catch {
      box.checked = !on;
      $('s-passkey-hint').textContent = L('settings.passkey.failed');
    }
  });

  // ---------- Chrome's built-in model (P3-3): listed only when the browser has it ----------
  async function detectNano() {
    if (!builtinPresent()) { document.body.dataset.nano = 'absent'; return; }
    nano.status = await nanoAvailability();
    PROVIDERS.nano.images = (await nanoAvailability({ image: true })) !== 'unavailable';
    if (nano.status === 'unavailable' && settings.provider === 'nano') { settings.provider = 'demo'; saveSettings(); }
    fillProviders();
    sel.value = settings.provider;
    document.body.dataset.nano = nano.status;
  }
  function refreshNanoBox() {
    const on = sel.value === 'nano';
    $('s-nano-box').hidden = !on;
    if (!on) return;
    const s = nano.status;
    $('s-nano-status').textContent = L(s === 'available' ? 'settings.nano.ready' : 'settings.nano.download');
    $('s-nano-start').hidden = s !== 'downloadable' && s !== 'downloading';
    if (s === 'checking') $('s-nano-status').textContent = '';
  }
  $('s-nano-start').addEventListener('click', async () => {
    const btn = $('s-nano-start');
    btn.disabled = true;
    try {
      const n = await import('./nano.js');
      await n.startNanoDownload({ onProgress: (f) => { $('s-nano-status').textContent = L('settings.nano.progress', { percent: Math.round(f * 100) }); } });
      nano.status = await nanoAvailability();
      refreshNanoBox();
    } catch { $('s-nano-status').textContent = L('settings.nano.failed'); }
    btn.disabled = false;
  });
  detectNano().catch(() => { document.body.dataset.nano = 'absent'; });

  // ---------- desktop screen capture (P3-2) ----------
  const captureOn = () => perms().device.screenCapture === true;
  const captureAvailable = () => { try { return captureSupported({ mediaDevices: navigator.mediaDevices, platformName: platform() }); } catch { return false; } };
  const hasCapture = captureAvailable();
  if (!hasCapture) { $('photo-capture')?.remove(); $('capture-hint')?.remove(); } // absent, not disabled
  function refreshCaptureUi() {
    if (!hasCapture) return;
    $('photo-capture').hidden = false;
    $('photo-capture').disabled = !captureOn();
    const hint = $('capture-hint');
    hint.hidden = captureOn();
    hint.textContent = captureOn() ? '' : L('capture.off');
  }
  $('photo-capture')?.addEventListener('click', async () => {
    if (!captureOn()) { refreshCaptureUi(); return; } // permission off: getDisplayMedia is never called
    try {
      const { captureFrame } = await import('./capture.js');
      const blob = await captureFrame();
      await loadPhoto(new File([blob], 'capture', { type: 'image/jpeg' })); // still needs the app declaration before a task runs
    } catch (e) {
      if (e?.message !== 'cancelled') say(L('capture.failed'), { spoken: false });
    }
  });

  // ---------- saved guides (P3-1) ----------
  let guideStorePromise = null;
  const guideStore = () => (guideStorePromise ||= import('./idb.js').then((i) => createGuideStore({ kv: i.openKv('updraft', 'guides') })));
  // No IndexedDB (some private modes): no saved guides, and nothing in the page mentions them.
  const hasGuides = !!window.indexedDB;
  if (!hasGuides) { $('s-guides')?.remove(); saveGuideBtn.remove(); }
  let replay = null;
  function showReplayStep() {
    if (!replay) return;
    $('replay-step').textContent = L('guides.replay.step', { n: replay.index, total: replay.count });
    $('replay-prev').disabled = replay.index <= 0;
    $('replay-next').disabled = replay.index >= replay.count;
  }
  function closeReplay() {
    if (!replay) return;
    replay = null;
    $('replay').hidden = true;
    photoOverlay.clear();
  }
  async function startReplay(guide) {
    if (agent.running) return;
    closeSheet('guides');
    lessonRunner?.stop();
    setSurface('photo');
    await loadPhoto(new File([guide.image], 'guide', { type: guide.image.type }));
    if (!photo.dataUrl) return;
    photoOverlay.clear();
    $('answer').hidden = true;
    replay = createReplay({
      commands: guide.commands,
      bounds: { width: photo.width, height: photo.height },
      gate,
      perms,
      hooks: {
        say: (text) => say(text, { spoken: false }),
        answer: (md) => showAnswer(md, { spoken: false }),
        show: (cmd) => { const at = photoOverlay.draw(cmd); if (at) photoOverlay.moveTo(at.x, at.y, cmd.args.label || '', paceOf(settings.pace).fly); },
        clear: () => photoOverlay.clear(),
        reset: () => { $('answer').hidden = true; $('bubble').hidden = true; },
      },
    });
    $('replay-note').hidden = !guide.imported; // an imported guide says so, and never starts by itself
    $('replay').hidden = false;
    if (!replay.count) say(L('guides.replay.empty'), { spoken: false });
    showReplayStep();
  }
  $('replay-next').addEventListener('click', () => { replay?.next(); showReplayStep(); });
  $('replay-prev').addEventListener('click', () => { replay?.prev(); showReplayStep(); });
  $('replay-close').addEventListener('click', closeReplay);

  async function renderGuides() {
    const list = $('guides-list');
    const store = await guideStore().catch(() => null);
    const guides = store ? await store.list() : [];
    list.replaceChildren();
    $('guides-empty').hidden = guides.length > 0;
    const btn = (key, onclick) => Object.assign(document.createElement('button'), { type: 'button', className: 'pill-btn', textContent: L(key), onclick });
    for (const guide of guides) {
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: guide.title });
      title.setAttribute('dir', 'auto');
      li.append(title, btn('guides.replay', () => startReplay(guide)));
      li.append(btn('guides.export', async () => {
        try {
          const url = URL.createObjectURL(new Blob([await exportGuide(guide)], { type: 'application/json' }));
          const a = Object.assign(document.createElement('a'), { href: url, download: `${guide.title.replace(/[^\p{L}\p{N}]+/gu, '-').slice(0, 40) || 'guide'}.updraft-guide.json` });
          document.body.append(a);
          a.click();
          a.remove();
          setTimeout(() => URL.revokeObjectURL(url), 2000);
        } catch { $('guides-status').textContent = L('guides.saveFailed'); }
      }));
      li.append(btn('guides.delete', async () => { await store.delete(guide.id); renderGuides(); }));
      if (guide.imported) li.append(Object.assign(document.createElement('small'), { className: 'warn', textContent: L('guides.imported') }));
      list.append(li);
    }
  }
  async function openGuides() {
    $('guides-status').textContent = '';
    await renderGuides();
    openSheet('guides');
  }
  $('guides-close').addEventListener('click', () => closeSheet('guides'));
  $('guides-import').addEventListener('change', async (e) => {
    const file = e.target.files[0];
    e.target.value = '';
    if (!file) return;
    const status = $('guides-status');
    try {
      const store = await guideStore();
      if (file.size > GUIDE_LIMITS.importBytes) { status.textContent = L('guides.importBig'); return; }
      const guide = await importGuide(await file.text(), { size: file.size });
      const r = await store.save(guide, { confirmRemove: confirmRemoveOldest });
      status.textContent = r.ok ? L('guides.importDone') : L('guides.saveFailed');
    } catch (err) {
      status.textContent = L(err?.code === 'size' ? 'guides.importBig' : err?.code === 'image' ? 'guides.importImage' : 'guides.importBad');
    }
    renderGuides();
  });
  const confirmRemoveOldest = (oldest) => askQuestion({ title: L('guides.full.title'), text: L('guides.full.text', { title: oldest.title }), yes: L('guides.full.yes') });
  let lastRunGuide = null;
  saveGuideBtn.addEventListener('click', async () => {
    const run = lastRunGuide;
    if (!run) return;
    try {
      const store = await guideStore();
      const img = await reencodeImage(run.dataUrl);
      const rec = {
        id: newGuideId(), v: 1, title: run.task.slice(0, GUIDE_LIMITS.title), app: run.app, createdAt: Date.now(), locale: locale(),
        image: img.blob, commands: linesFromRun(run.executed, img.scale), imported: false,
      };
      const r = await store.save(rec, { confirmRemove: confirmRemoveOldest });
      say(L(r.ok ? 'guides.saved' : 'guides.saveFailed'), { spoken: false });
      if (r.ok) saveGuideBtn.hidden = true;
    } catch { say(L('guides.saveFailed'), { spoken: false }); }
  });

  // ---------- teach-mode lessons (P3-4): the person taps, Updraft points ----------
  let lessonRunner = null;
  const LESSON_KEY = { 'send-message': 'send', 'dark-mode': 'dark', 'write-note': 'note', 'add-to-cart': 'cart', 'find-contact': 'find' };
  function pointAtKey(key, arg) {
    phoneOverlay.clear();
    const el = phone.elements().find((e) => e.key === key && (arg === undefined || e.arg === arg));
    if (!el) return;
    const at = phoneOverlay.draw({ verb: 'box', args: { element: el, label: '', keep: true } });
    if (at) phoneOverlay.moveTo(el.x + el.w / 2, el.y + el.h / 2, '', paceOf(settings.pace).fly);
  }
  function hideLesson() {
    $('lesson').hidden = true;
    phoneOverlay.clear();
    phone.onChange = () => {};
  }
  async function startLesson(id) {
    if (agent.running) return;
    const { lessonById, createLessonRunner } = await import('./lessons.js');
    const lesson = lessonById(id);
    if (!lesson) return;
    closeSheet('lessons');
    closeReplay();
    lessonRunner?.stop();
    setSurface('phone');
    phone.reset();
    phoneOverlay.clear();
    $('lesson-title').textContent = L(`lesson.${LESSON_KEY[id]}.title`);
    lessonRunner = createLessonRunner({
      lesson,
      getState: () => phone.state,
      say: (key, { n, total }) => {
        $('lesson-text').textContent = L(key);
        $('lesson-step').textContent = L('lessons.step', { n, total });
        $('lesson-next').hidden = !lesson.steps[n - 1].ack;
      },
      point: pointAtKey,
      onComplete: (lid) => {
        if (!settings.lessonsDone.includes(lid)) { settings.lessonsDone.push(lid); saveSettings(); }
        hideLesson();
        lessonRunner = null;
        say(L('lessons.complete'), { spoken: false });
      },
      onStop: () => { hideLesson(); lessonRunner = null; },
    });
    $('lesson').hidden = false;
    phone.onChange = (_p, last) => lessonRunner?.change(last);
    lessonRunner.start();
  }
  $('lesson-next').addEventListener('click', () => lessonRunner?.ack());
  $('lesson-stop').addEventListener('click', () => lessonRunner?.stop());
  async function openLessons() {
    const { LESSONS } = await import('./lessons.js');
    const list = $('lessons-list');
    list.replaceChildren();
    for (const l of LESSONS) {
      const done = settings.lessonsDone.includes(l.id);
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: `${done ? '✓ ' : ''}${L(`lesson.${LESSON_KEY[l.id]}.title`)}` });
      li.append(title, Object.assign(document.createElement('button'), { type: 'button', className: 'pill-btn', textContent: L(done ? 'lessons.again' : 'lessons.start'), onclick: () => startLesson(l.id) }));
      list.append(li);
    }
    openSheet('lessons');
  }
  $('lessons-close').addEventListener('click', () => closeSheet('lessons'));

  // ---------- routines (P3-5): a saved task. Running one is exactly typing it ----------
  let askFromPerson = false; // the ask box holds what the person typed or dictated (never model output)
  const routineApi = () => import('./routines.js');
  function refreshRoutineBtn() {
    if (!ask.value.trim()) askFromPerson = false;
    $('save-routine').hidden = !(askFromPerson && ask.value.trim());
  }
  ask.addEventListener('input', (e) => { askFromPerson = e.isTrusted; refreshRoutineBtn(); });
  $('save-routine').addEventListener('click', async () => {
    const task = ask.value.trim();
    if (!askFromPerson || !task) return;
    const { addRoutine } = await routineApi();
    const r = addRoutine(settings.routines, { name: task, task, mode: surface === 'phone' ? settings.mode : 'guide' });
    if (r.error === 'full') { say(L('routines.full'), { spoken: false }); return; }
    if (r.error) return;
    settings.routines = r.list;
    saveSettings();
    say(L('routines.saved'), { spoken: false });
  });
  async function renderRoutines() {
    const list = $('routines-list');
    list.replaceChildren();
    $('routines-empty').hidden = settings.routines.length > 0;
    const { renameRoutine, removeRoutine, runRoutine, MAX_NAME } = await routineApi();
    const btn = (key, onclick) => Object.assign(document.createElement('button'), { type: 'button', className: 'pill-btn', textContent: L(key), onclick });
    for (const r of settings.routines) {
      const li = document.createElement('li');
      const title = Object.assign(document.createElement('span'), { className: 'item-title', textContent: r.name });
      title.setAttribute('dir', 'auto');
      const small = Object.assign(document.createElement('small'), { textContent: `${L(`ui.mode.${r.mode}`)} · ${r.task}` });
      small.setAttribute('dir', 'auto');
      li.append(title, btn('routines.run', () => {
        closeSheet('routines');
        if (r.mode !== 'guide' && surface !== 'phone') setSurface('phone');
        runRoutine(r, run); // the same planner, permissions, gate, confirmations and consent as a typed task
      }));
      li.append(btn('routines.rename', () => {
        const input = Object.assign(document.createElement('input'), { type: 'text', value: r.name, maxLength: MAX_NAME });
        input.setAttribute('aria-label', L('routines.name'));
        const ok = btn('routines.ok', () => { settings.routines = renameRoutine(settings.routines, r.id, input.value); saveSettings(); renderRoutines(); });
        li.replaceChildren(input, ok);
        input.focus();
      }));
      li.append(btn('routines.delete', () => { settings.routines = removeRoutine(settings.routines, r.id); saveSettings(); renderRoutines(); }));
      li.append(small);
      list.append(li);
    }
  }
  async function openRoutines() { await renderRoutines(); openSheet('routines'); }
  $('routines-close').addEventListener('click', () => closeSheet('routines'));
  $('s-guides')?.addEventListener('click', () => { $('settings').close(); openGuides(); });
  $('s-routines').addEventListener('click', () => { $('settings').close(); openRoutines(); });
  $('s-lessons').addEventListener('click', () => { $('settings').close(); openLessons(); });


  // ---------- language changes: everything dynamic is built again ----------
  function relabel() {
    setStatus(statusState === 'working' && !agent.running ? 'idle' : statusState);
    setMicOn(mic.classList.contains('on'));
    $('go').setAttribute('aria-label', L(agent.running ? 'ui.stop' : 'ui.run'));
    if (!speechSupported()) mic.title = L('ui.mic.unsupported');
    renderChips();
    renderPhotoSelect();
    fillProviders();
    sel.value = settings.provider;
    refreshInstall();
    refreshCameraUi();
    phone.render();
    panel.render();
    showBuild();
    if (stepsEl.children.length) $('steps-count').textContent = L('ui.steps.count', { count: stepsEl.children.length });
    if ($('settings').open) { fillLangSelects(); fillSettings(); renderDiagnostics(); }
    refreshCaptureUi();
    if ($('guides').open) renderGuides();
    if ($('routines').open) renderRoutines();
    if ($('lessons').open) openLessons();
    if (lastAnswer && !$('answer').hidden) offerTranslate(lastAnswer.blocks);
  }
  onLocale(relabel);

  // ---------- start ----------
  setMode(settings.mode === 'guide' || settings.mode === 'dry-run' ? settings.mode : 'drive');
  setSurface(new URLSearchParams(location.search).get('surface') === 'photo' ? 'photo' : 'phone');
  refreshInstall();
  setStatus('idle');
  refreshPermsUI();
  phone.render(); // the catalog is in: draw the phone in the app language

  if (!settings.onboarded) {
    const w = $('welcome');
    w.returnValue = ''; // S2: no stale value from an earlier opening
    w.onclose = () => {
      w.onclose = null;
      settings.onboarded = true;
      saveSettings();
      pendingDemo = w.returnValue === 'demo';
      pendingLessons = w.returnValue === 'lessons';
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
  if (settings.notices.includes('keys-remembered') && !risk.risky) say(L('ui.keys.remembered'), { spoken: false });
  if (settings.notices.includes('vault-unavailable')) say(L('ui.keys.vaultUnavailable'), { spoken: false });
  if (settings.notices.includes('remote-server-removed')) {
    $('notice-title').textContent = L('notice.removedTitle');
    $('notice-text').textContent = L('notice.removedText');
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
      showBuild();
      return receiveShared();
    }).catch(() => {});
  }

  // For tests and debugging in the console. Not the settings object: it holds API keys.
  // `lib`: pure functions the tests call in the page, so they work on a bundled build where the module files are gone.
  window.updraft = { agent, phone, run, stopAll, setMode, setSurface, VERSION, permissions: () => structuredClone(perms()), lib: { gate, parseLine, renderSafe, ALLOWED_TAGS } };
  document.body.dataset.ready = '1';
}
