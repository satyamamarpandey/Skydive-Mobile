// The account dialog and its entry in Settings (docs/ACCOUNTS-SPEC.md 3, 5, 7, 9; phases W3a, W3b, W4): sign-in, sign-up,
// pending, reset, account, change password, delete, the onboarding choice, the requireSignIn wall, Google (redirect flow),
// linking and the existing-account notice. Loaded only by js/account-boot.js and only when js/account-config.js holds a
// configuration and sign-in is offered here (9.2). Without that, none of this exists in the page.
//
// Built with createElement and textContent only: no innerHTML anywhere in this file (T16), server text is never shown (every
// failure is a code mapped to a catalogue string), passwords live in password fields that are replaced when the view changes
// and are never read into anything but the one call that sends them (AC6).
//
// The dialog holds the AuthLatch while it is open (section 5). Nothing here reads or writes settings, permissions, the gate
// or a run (AC1); the only thing taken from the app is whether a run is active, read from the page's own `running` class.

import { createAuthApi } from './account-api.js';
import { authLatch, GRACE_MS } from './account-latch.js';
import { createAccountStore } from './account-store.js';
import { createAttemptLimiter } from './account-rules.js';
import { createVault } from './vault.js';
import { openKv } from './idb.js';
import { originRisk } from './origin.js';
import * as audit from './audit.js';
import { t as L, tParts, iso, onLocale, locale } from './i18n.js';

const VAULT_AAD = 'updraft.account.v1';
const VAULT_KEY = 'wrap.account';

/** 9.2, as a pure function so it can be tested: every condition, or the Account entry is absent and nothing is requested. */
export function signInOffered({ account, origin, appRootPath, secure, topLevel, risky, vaultOk }) {
  if (!account || !account.web) return false;
  if (!secure || !topLevel || risky || !vaultOk) return false;
  return `${origin}${appRootPath}` === account.web.redirectUri;
}

// ---------- tiny DOM helpers (createElement and textContent only) ----------
function h(tag, props = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'text') el.textContent = v;
    else if (k === 'class') el.className = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (v === true) el.setAttribute(k, '');
    else el.setAttribute(k, String(v));
  }
  for (const kid of kids.flat()) if (kid !== null && kid !== undefined && kid !== false) el.append(kid);
  return el;
}

/** A sentence with parameters; a parameter marked bidi (email, date) goes in <bdi> so it keeps its direction. */
function sentence(key, params = {}, tag = 'p', cls = 'hint') {
  const marked = {};
  for (const [k, v] of Object.entries(params)) marked[k] = typeof v === 'string' && /[@.]/.test(v) ? iso(v) : v;
  const el = h(tag, { class: cls });
  for (const part of tParts(key, marked)) el.append(typeof part === 'string' ? part : h('bdi', { text: part.name }));
  return el;
}

const FAILURES = {
  emailShape: 'account.err.emailShape',
  derived: 'account.err.derived',
  common: 'account.err.common',
  credentials: 'account.err.credentials',
  exists: 'account.err.exists',
  network: 'account.err.network',
  offline: 'account.delete.offline',
  mfa: 'account.err.mfa',
  quota: 'account.err.quota',
  dayLimit: 'account.pending.limit',
  noPassword: 'account.noPasswordNote',
  cancelled: 'account.err.cancelled',
  needConfirmation: 'account.err.needConfirmation',
  linkedElsewhere: 'account.err.linkedElsewhere',
  google: 'account.err.google',
  lastMethod: 'account.err.lastMethod',
};

const METHODS = [['password', 'account.method.password'], ['google.com', 'account.method.google'], ['apple.com', 'account.method.apple']];

/** The wall of 7.1 shows when the owner asked for sign-in and this install has no verified signed-in account. Local state only. */
export function wallActive({ requireSignIn, status }) { return requireSignIn === true && status !== 'SignedIn'; }

/** sessionStorage['updraft.auth.pending'] as the store's one-time record holder (9.3 step 2); null when the tab has no sessionStorage. */
function sessionPending(win) {
  try {
    const st = win.sessionStorage;
    st.getItem('updraft.auth.pending');
    return { set: (v) => st.setItem('updraft.auth.pending', v), remove: () => { try { st.removeItem('updraft.auth.pending'); } catch { /* nothing stored */ } } };
  } catch { return null; }
}

/** The sentence for a failed result. Never the server's text (there is none): a fixed code maps to a catalogue string. */
export function failureText(r, { email = false, min = 12 } = {}) {
  if (!r || r.ok) return '';
  if (r.code === 'short') return L('account.minLength', { count: r.min ?? min });
  if (r.code === 'weak') return L('account.minLength', { count: min });
  if (r.code === 'tooMany') return L('account.err.tooMany', { count: 5 });
  if (r.code === 'wait') return email ? L('account.pending.wait', { count: Math.max(1, Math.ceil((r.waitMs ?? 1000) / 1000)) }) : L('account.err.tooMany', { count: Math.max(1, Math.ceil((r.waitMs ?? 60000) / 60000)) });
  return L(FAILURES[r.code] ?? 'account.err.generic');
}

/**
 * Starts the account feature on this page. Resolves to a controller, or null when sign-in is not offered here (9.2): then
 * nothing was requested, mounted or stored.
 */
export async function startAccounts(account, { doc = document, loc = location, win = window, callback = null } = {}) {
  const appRootPath = new URL('./', doc.baseURI).pathname;
  const risk = originRisk({ protocol: loc.protocol, hostname: loc.hostname, appRootPath });
  const kv = openKv('updraft', 'vault');
  const vault = createVault({ kv, aad: VAULT_AAD, keyName: VAULT_KEY });
  let vaultOk = false;
  if (win.isSecureContext && !risk.risky) { try { await vault.ensureKey(); vaultOk = true; } catch { vaultOk = false; } }
  const offered = signInOffered({ account, origin: loc.origin, appRootPath, secure: !!win.isSecureContext, topLevel: win.top === win.self, risky: risk.risky, vaultOk });
  if (!offered) return null;
  const mount = doc.getElementById('account-mount');
  if (!mount) return null;

  const api = createAuthApi({ apiKey: account.web.apiKey, locale: () => locale() });
  const limiter = createAttemptLimiter();
  const store = createAccountStore({
    api, vault, kv, latch: authLatch, limiter, projectId: account.projectId,
    isRunActive: () => doc.body.classList.contains('running'),
    onEvent: (name) => audit.record({ kind: 'account', outcome: 'ok', desc: name }), // 4.2: the event name only, no identifier
    redirectUri: account.web.redirectUri,
    pending: account.web.google === true ? sessionPending(win) : null,
  });
  await store.init();
  const ui = mountAccountUi({ store, mount, doc, win, google: account.web.google === true && !!sessionPending(win), requireSignIn: account.requireSignIn === true, wallMount: doc.getElementById('account-wall-mount') });
  // 9.3 step 5: the record was removed by js/account-boot.js. The latch is taken at once, inside this call and before anything is
  // sent, and the answer is NOT awaited here: the page gets the controller (and with it the latch) while the sign-in request is
  // still in flight, so nothing can start in that window (AC8). The page waits for `settled()` before it decides about the wall.
  if (callback) ui.handleCallback(callback);
  return ui;
}

/** The DOM part, separated from the wiring so a test can hand it a store of its own. */
export function mountAccountUi({ store, mount, doc = document, win = window, latch = authLatch, google = false, requireSignIn = false, wallMount = null }) {
  const dialog = h('dialog', { id: 'account-dialog', class: 'sheet account-sheet' }); // labelled only while it holds a screen (an empty dialog has no title to point at)
  doc.body.append(dialog);
  let latchHandle = null;
  let view = 'signin';
  let flash = ''; // one sentence shown on the next render (password changed, link sent)
  let errFlash = ''; // one failure sentence shown on the next render (a cancelled or refused Google sign-in)
  let busy = false;
  let notice = ''; // the line in Settings (signed out, account deleted)
  let reauthNext = 'delete'; // where a re-authentication leads
  const wallListeners = new Set();
  let wallOn = false;
  let settled = Promise.resolve(); // resolves when a Google callback handed to this page has been dealt with (at once when there is none)
  const leaving = new Set(); // { hold, restore } of a sign-in start that sent the page to Google from the choice or the wall

  // ---------- the Settings entry ----------
  function renderMount() {
    const s = store.state();
    const kids = [h('h3', { class: 'account-h', text: L('account.title') })];
    if (s.status !== 'SignedOut') {
      const line = sentence('account.signedInAs', { email: s.email }, 'p', 'hint');
      if (!s.emailVerified) line.append(' ', h('span', { class: 'account-unverified', text: `(${L('account.notVerified')})` }));
      kids.push(line);
    } else if (notice) {
      kids.push(h('p', { class: 'hint', role: 'status', text: notice }));
    }
    kids.push(h('div', { class: 'row' }, h('button', { type: 'button', class: 'pill-btn', id: 'account-open', text: L(s.status === 'SignedOut' ? 'account.signIn' : 'account.title'), onclick: () => { doc.getElementById('settings')?.close(); open(); } })));
    mount.replaceChildren(h('section', { class: 'account-section', 'aria-label': L('account.title') }, ...kids));
  }

  // ---------- open and close (the latch) ----------
  function open(first, say = '', err = '') {
    if (doc.body.classList.contains('running')) return; // a run is active: Stop must stay reachable, nothing opens over it
    const s = store.state();
    notice = '';
    view = first ?? (s.status === 'SignedOut' ? 'signin' : s.status === 'Pending' ? 'pending' : 'account');
    flash = say;
    errFlash = err;
    latchHandle ||= latch.acquire('account-screen');
    render();
    if (!dialog.open) dialog.showModal();
    focusTitle();
  }
  dialog.addEventListener('close', () => {
    dialog.replaceChildren(); // typed passwords leave the page with the view
    dialog.removeAttribute('aria-labelledby');
    store.forgetRecentAuth();
    latchHandle?.release();
    latchHandle = null;
    renderMount();
  });

  function focusTitle() { dialog.querySelector('h2')?.focus(); }
  function go(next, say = '') { view = next; flash = say; errFlash = ''; render(); focusTitle(); }

  // ---------- pieces ----------
  const field = (id, labelKey, props) => {
    const input = h('input', { id, dir: 'ltr', spellcheck: 'false', autocapitalize: 'off', ...props });
    return { input, row: h('label', {}, h('span', { text: L(labelKey) }), input) };
  };
  const emailField = (value = '') => field('account-email', 'account.email', { type: 'email', inputmode: 'email', autocomplete: 'username', value, required: true });
  const passwordField = (id = 'account-password', autocomplete = 'current-password') => {
    const f = field(id, 'account.password', { type: 'password', autocomplete, maxlength: '128', required: true });
    const toggle = h('button', { type: 'button', class: 'link-btn', 'aria-pressed': 'false', text: L('account.show'), onclick: () => {
      const show = f.input.type === 'password';
      f.input.type = show ? 'text' : 'password';
      toggle.setAttribute('aria-pressed', String(show));
      toggle.textContent = L(show ? 'account.hide' : 'account.show');
    } });
    return { input: f.input, row: h('div', { class: 'account-pw' }, f.row, toggle) };
  };
  const errorLine = () => { const text = errFlash; errFlash = ''; return h('p', { class: 'hint account-err', id: 'account-error', role: 'alert', text }); };
  const statusLine = (text = '') => h('p', { class: 'hint', id: 'account-status', role: 'status', text });
  const about = () => [h('p', { class: 'hint small', text: L('account.about') }), h('p', { class: 'hint small', text: L('account.phishing') })];
  const closeBtn = () => h('button', { type: 'button', class: 'pill-btn', id: 'account-close', text: L('common.close'), onclick: () => dialog.close() });
  const title = (key) => h('h2', { id: 'account-title', tabindex: '-1', text: L(key) });
  const dateText = (ms) => { try { return new Intl.DateTimeFormat(locale(), { dateStyle: 'medium' }).format(new Date(ms)); } catch { return ''; } };
  const afterReauth = (next) => ({ delete: 'delete', addpassword: 'addpassword', fresh: 'fresh' })[next] ?? 'account';

  /** Runs one account call: buttons off, "Working…" shown, the failure sentence shown under the form, a success handled. */
  async function act(buttons, err, call, onOk) {
    if (busy) return;
    busy = true;
    for (const b of buttons) b.disabled = true;
    err.textContent = '';
    const st = dialog.querySelector('#account-status');
    if (st) st.textContent = L('account.working');
    let r;
    try { r = await call(); } catch { r = { ok: false, code: 'generic' }; }
    busy = false;
    if (!dialog.open) return; // closed meanwhile: the result goes nowhere (the store drops it too)
    for (const b of buttons) b.disabled = false;
    if (st) st.textContent = '';
    if (r.ok) { await onOk(r); return; }
    if (r.code === 'reauth') { reauthNext = ({ change: 'change', delete: 'delete', addpassword: 'addpassword', fresh: 'fresh' })[view] ?? 'account'; go(['change'].includes(reauthNext) ? 'reauth-change' : 'reauth', ''); return; }
    err.textContent = failureText(r, { min: store.state().passwordMin, email: r.email === true });
    if (r.code === 'needConfirmation') err.append(' ', L('account.notice.unknown'));
  }

  /** 9.3 step 1: a real click starts the redirect. The latch stays held; the page is about to leave. */
  function googleButton(intent, next, err, others) {
    const b = h('button', { type: 'button', class: 'pill-btn', id: 'account-google', text: L('account.continueGoogle'), onclick: (ev) => {
      if (!ev.isTrusted) return;
      act([b, ...others()], err, () => store.beginGoogle({ intent, next }), (r) => {
        for (const x of [b, ...others()]) x.disabled = true; // leaving the page
        const st = dialog.querySelector('#account-status');
        if (st) st.textContent = L('account.working');
        win.location.assign(r.authUri);
      });
    } });
    return b;
  }

  // ---------- views ----------
  function viewSignin() {
    const e = emailField(); const p = passwordField('account-password', 'current-password');
    const err = errorLine();
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.signIn') });
    const toSignup = h('button', { type: 'button', class: 'pill-btn', id: 'account-to-signup', text: L('account.signUp'), onclick: () => go('signup') });
    const forgot = h('button', { type: 'button', class: 'link-btn', id: 'account-forgot', text: L('account.forgot'), onclick: () => go('reset') });
    const gBtn = google ? googleButton('signin', null, err, () => [go1, toSignup, forgot]) : null;
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      act([go1, toSignup, forgot, gBtn].filter(Boolean), err, () => store.signIn(e.input.value, p.input.value), (r) => {
        notice = '';
        if (r.verified) { go('account'); } else { go('pending'); }
      });
    } }, e.row, p.row, err, statusLine(), h('div', { class: 'row' }, go1, toSignup, gBtn), forgot);
    return [title('account.signIn'), form, ...about(), h('div', { class: 'row end' }, closeBtn())];
  }

  function viewSignup() {
    const e = emailField(); const p = passwordField('account-password', 'new-password');
    const err = errorLine();
    store.loadPasswordPolicy().then(() => { const hint = dialog.querySelector('#account-pw-hint'); if (hint) hint.textContent = `${L('account.minLength', { count: store.state().passwordMin })} ${L('account.advice')}`; }).catch(() => {});
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.signUp') });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-to-signin', text: L('account.signIn'), onclick: () => go('signin') });
    const gBtn = google ? googleButton('signin', null, err, () => [go1, back]) : null;
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      act([go1, back, gBtn].filter(Boolean), err, () => store.signUp(e.input.value, p.input.value), (r) => go('pending', r.mailSent ? L('account.pending.sent') : ''));
    } }, e.row, p.row, h('p', { class: 'hint small', id: 'account-pw-hint', text: `${L('account.minLength', { count: store.state().passwordMin })} ${L('account.advice')}` }), err, statusLine(), h('div', { class: 'row' }, go1, back, gBtn));
    return [title('account.signUp'), form, ...about(), h('div', { class: 'row end' }, closeBtn())];
  }

  function viewReset() {
    const e = emailField(); const err = errorLine();
    const sent = h('p', { class: 'hint', id: 'account-sent', role: 'status' });
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.reset.send') });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-to-signin', text: L('account.signIn'), onclick: () => go('signin') });
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      sent.textContent = '';
      act([go1, back], err, () => store.sendReset(e.input.value), () => { sent.textContent = L('account.reset.sent'); });
    } }, e.row, h('p', { class: 'hint small', text: L('account.reset.hint') }), err, sent, h('div', { class: 'row' }, go1, back));
    return [title('account.reset.title'), form, ...about(), h('div', { class: 'row end' }, closeBtn())];
  }

  function viewPending() {
    const s = store.state();
    const err = errorLine();
    const ok = h('p', { class: 'hint', id: 'account-sent', role: 'status', text: flash });
    const verified = h('button', { type: 'button', class: 'pill-btn primary', id: 'account-verified', text: L('account.pending.verified'), onclick: () => {
      ok.textContent = '';
      act(all, err, () => store.checkVerified(), (r) => { if (r.verified) go('account'); else err.textContent = L('account.pending.notYet'); });
    } });
    // "Send again" fails with a countdown sentence (one per 60 s), not the password one: it takes its own path through act()
    const resend = h('button', { type: 'button', class: 'pill-btn', id: 'account-resend', text: L('account.pending.resend'), onclick: () => {
      ok.textContent = '';
      act(all, err, () => store.resendVerification().then((r) => (r.ok ? r : { ...r, email: true })), () => { ok.textContent = L('account.pending.sent'); });
    } });
    const another = h('button', { type: 'button', class: 'pill-btn', id: 'account-another', text: L('account.pending.another'), onclick: () => go('another') });
    const out = h('button', { type: 'button', class: 'pill-btn', id: 'account-signout', text: L('account.signOut'), onclick: () => signOut() });
    const all = [verified, resend, another, out];
    return [title('account.pending.title'), sentence('account.pending.body', { email: s.email }), err, ok, statusLine(), h('div', { class: 'row' }, verified, resend), h('div', { class: 'row' }, another, out), ...about(), h('div', { class: 'row end' }, closeBtn())];
  }

  function viewAnother() {
    // "Use another address": the pending account is deleted after the password is typed again (3.1 step 5).
    const p = passwordField('account-password', 'current-password'); const err = errorLine();
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary danger', id: 'account-submit', text: L('account.pending.another') });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('pending') });
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      act([go1, back], err, async () => { const a = await store.reauthenticate(p.input.value); return a.ok ? store.deleteAccount() : a; }, () => { notice = ''; go('signup'); });
    } }, h('p', { class: 'hint', text: L('account.reauth.body') }), p.row, err, statusLine(), h('div', { class: 'row' }, go1, back));
    return [title('account.pending.another'), form, h('div', { class: 'row end' }, closeBtn())];
  }

  /** 3.4 step 4 and 3.6: stays until the person answers. Names the date and every method the account has now. */
  function existingBanner(s) {
    if (!s.existing) return null;
    const used = new Set(s.existing.used);
    const methods = h('ul', { class: 'account-methods', 'aria-label': L('account.notice.methods') });
    for (const [id, key] of METHODS) {
      if (!s.providers.includes(id)) continue;
      methods.append(h('li', { text: used.has(id) ? L(key) : L('account.method.notSet', { method: L(key) }) }));
    }
    const err = h('p', { class: 'hint account-err', role: 'alert' });
    const mine = h('button', { type: 'button', class: 'pill-btn', id: 'account-notice-mine', text: L('account.notice.mine'), onclick: () => { store.acknowledgeExisting().then(() => go('account')); } });
    const fresh = h('button', { type: 'button', class: 'pill-btn danger', id: 'account-notice-fresh', text: L('account.notice.fresh'), onclick: () => go('fresh') });
    const buttons = [mine, fresh];
    if (s.providers.includes('password')) {
      buttons.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-notice-reset', text: L('account.notice.reset'), onclick: (ev) => {
        act(buttons, err, () => store.sendReset(s.email).then((r) => (r.ok ? r : { ...r, email: true })), () => { err.textContent = ''; ev.target.after(h('span', { class: 'hint', role: 'status', text: ` ${L('account.reset.sent')}` })); });
      } }));
    }
    const when = s.createdAt ? dateText(s.createdAt) : '';
    return h('section', { class: 'account-notice', id: 'account-notice', role: 'region', 'aria-labelledby': 'account-notice-title' },
      h('h3', { id: 'account-notice-title', text: L('account.notice.title') }),
      when ? sentence('account.notice.body', { date: when }) : null,
      h('p', { class: 'hint small', text: L('account.notice.methods') }), methods, err,
      h('div', { class: 'row' }, ...buttons));
  }

  function viewAccount() {
    const s = store.state();
    const err = errorLine();
    const methods = h('ul', { class: 'account-methods', 'aria-label': L('account.methods') });
    const rm = [];
    for (const [id, key] of METHODS) {
      if (!s.providers.includes(id)) continue;
      const li = h('li', { text: L(key) });
      if (s.providers.length > 1 && id !== 'apple.com') {
        li.append(' ', h('button', { type: 'button', class: 'link-btn', 'data-remove': id, text: L('account.remove'), onclick: () => {
          act(rm, err, () => store.unlinkProvider(id), () => go('account'));
        } }));
        rm.push(li.lastElementChild);
      }
      methods.append(li);
    }
    const flashLine = h('p', { class: 'hint', id: 'account-sent', role: 'status', text: flash });
    const kids = [title('account.title')];
    const banner = existingBanner(s);
    if (banner) kids.push(banner);
    kids.push(sentence('account.signedInAs', { email: s.email }));
    if (!s.emailVerified) kids.push(h('p', { class: 'hint account-unverified', text: L('account.notVerified') }));
    kids.push(h('p', { class: 'hint small', text: L('account.methods') }), methods);
    if (!s.hasPassword) kids.push(h('p', { class: 'hint small', id: 'account-nopw', text: L('account.noPasswordNote') }));
    kids.push(flashLine, err);
    const row = [];
    if (s.hasPassword) row.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-change', text: L('account.changePassword'), onclick: () => go(store.hasRecentAuth() ? 'change' : 'reauth-change') }));
    if (google && !s.providers.includes('google.com')) { const g = googleButton('link', null, err, () => row); g.id = 'account-add-google'; g.textContent = L('account.addGoogle'); row.push(g); }
    if (!s.hasPassword && s.emailVerified) row.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-add-password', text: L('account.addPassword'), onclick: () => { reauthNext = 'addpassword'; go(store.hasRecentAuth() ? 'addpassword' : 'reauth'); } }));
    row.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-signout', text: L('account.signOut'), onclick: () => signOut() }));
    row.push(h('button', { type: 'button', class: 'pill-btn danger', id: 'account-delete', text: L('account.delete.title'), onclick: () => { reauthNext = 'delete'; go('delete'); } }));
    kids.push(h('div', { class: 'row' }, ...row), ...about(), h('div', { class: 'row end' }, closeBtn()));
    return kids;
  }

  function viewReauth() {
    const s = store.state();
    const next = reauthNext;
    const kids = [title('account.reauth.title'), h('p', { class: 'hint', text: L('account.reauth.body') })];
    const err = errorLine();
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('account') });
    const row = [];
    if (s.hasPassword) {
      const p = passwordField('account-password', 'current-password');
      const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.signIn') });
      row.push(go1);
      kids.push(h('form', { novalidate: true, onsubmit: (ev) => {
        ev.preventDefault();
        act([go1, back], err, () => store.reauthenticate(p.input.value), () => go(next));
      } }, p.row, err, statusLine(), h('div', { class: 'row' }, go1, back)));
    } else {
      kids.push(err, statusLine());
    }
    if (google && s.providers.includes('google.com')) {
      const g = googleButton('reauth', afterReauth(next), err, () => [back]);
      kids.push(h('div', { class: 'row' }, g, s.hasPassword ? null : back));
    } else if (!s.hasPassword) kids.push(h('div', { class: 'row' }, back));
    kids.push(h('div', { class: 'row end' }, closeBtn()));
    return kids;
  }

  function viewChange() {
    const p = passwordField('account-new-password', 'new-password'); const err = errorLine();
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.changePassword') });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('account') });
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      act([go1, back], err, () => store.changePassword(p.input.value), () => go('account', L('account.passwordChanged')));
    } }, p.row, h('p', { class: 'hint small', text: `${L('account.minLength', { count: store.state().passwordMin })} ${L('account.advice')}` }), err, statusLine(), h('div', { class: 'row' }, go1, back));
    return [title('account.changePassword'), form, h('div', { class: 'row end' }, closeBtn())];
  }

  function viewAddPassword() {
    if (!store.hasRecentAuth()) { reauthNext = 'addpassword'; return viewReauth(); }
    const p = passwordField('account-new-password', 'new-password'); const err = errorLine();
    const go1 = h('button', { type: 'submit', class: 'pill-btn primary', id: 'account-submit', text: L('account.addPassword') });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('account') });
    const form = h('form', { novalidate: true, onsubmit: (ev) => {
      ev.preventDefault();
      act([go1, back], err, () => store.addPassword(p.input.value), () => go('account'));
    } }, p.row, h('p', { class: 'hint small', text: `${L('account.minLength', { count: store.state().passwordMin })} ${L('account.advice')}` }), err, statusLine(), h('div', { class: 'row' }, go1, back));
    return [title('account.addPassword'), form, h('div', { class: 'row end' }, closeBtn())];
  }

  function viewDelete() {
    if (!store.hasRecentAuth()) { reauthNext = 'delete'; return viewReauth(); }
    const err = errorLine();
    const go1 = h('button', { type: 'button', class: 'pill-btn danger', id: 'account-delete-confirm', text: L('account.delete.confirm'), onclick: () => {
      act([go1, back], err, () => store.deleteAccount(), () => { notice = L('account.delete.done'); dialog.close(); });
    } });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('account') });
    return [title('account.delete.title'), h('p', { class: 'hint', text: L('account.delete.body') }), err, statusLine(), h('div', { class: 'row' }, go1, back), h('div', { class: 'row end' }, closeBtn())];
  }

  /** "Start fresh" (3.6 case A): re-authenticate, delete the account, sign in again: a new localId, every old refresh token dead. */
  function viewFresh() {
    if (!store.hasRecentAuth()) { reauthNext = 'fresh'; return viewReauth(); }
    const err = errorLine();
    const go1 = h('button', { type: 'button', class: 'pill-btn danger', id: 'account-fresh-confirm', text: L('account.notice.fresh'), onclick: () => {
      act([go1, back], err, () => store.deleteAccount(), () => {
        // the account is gone; the person signs in again at once, which makes a new one. A real click is needed to leave the page.
        notice = '';
        go('signin');
        dialog.querySelector('#account-google')?.focus();
      });
    } });
    const back = h('button', { type: 'button', class: 'pill-btn', id: 'account-back', text: L('ui.confirm.cancel'), onclick: () => go('account') });
    return [title('account.notice.fresh'), h('p', { class: 'hint', text: L('account.notice.freshHint') }), err, statusLine(), h('div', { class: 'row' }, go1, back), h('div', { class: 'row end' }, closeBtn())];
  }

  async function signOut() {
    await store.signOut();
    notice = L('account.signedOut');
    dialog.close();
  }

  function render() {
    const s = store.state();
    let parts;
    if (s.status === 'SignedOut' && !['signin', 'signup', 'reset'].includes(view)) view = 'signin';
    if (s.status === 'Pending' && !['pending', 'another'].includes(view) && !['reauth', 'reauth-change'].includes(view)) view = 'pending';
    switch (view) {
      case 'signup': parts = viewSignup(); break;
      case 'reset': parts = viewReset(); break;
      case 'pending': parts = viewPending(); break;
      case 'another': parts = viewAnother(); break;
      case 'account': parts = viewAccount(); break;
      case 'reauth': parts = viewReauth(); break;
      case 'reauth-change': reauthNext = 'change'; parts = viewReauth(); break;
      case 'change': parts = viewChange(); break;
      case 'addpassword': parts = viewAddPassword(); break;
      case 'delete': parts = viewDelete(); break;
      case 'fresh': parts = viewFresh(); break;
      default: parts = viewSignin();
    }
    dialog.replaceChildren(...parts);
    dialog.setAttribute('aria-labelledby', 'account-title');
  }

  // ---------- Google callback (9.3 step 5) ----------
  /**
   * The copy of the address and the removed record come from js/account-boot.js. The latch is held here before anything is
   * sent (AC7) and for 2 s after the result is on screen, so a late tap cannot land on it (5).
   */
  function handleCallback(cb) {
    settled = completeCallback(cb).catch(() => {}); // the latch is held before this line returns
    return settled;
  }
  async function completeCallback(cb) {
    const hold = latch.acquire('google-return');
    try {
      const r = await store.completeGoogle(cb);
      if (r.code === 'dropped') return; // unsolicited or stale: nothing was sent, nothing is shown
      if (r.ok) {
        if (r.intent === 'reauth') open(afterReauth(r.next));
        else open('account', r.intent === 'link' ? L('account.googleAdded') : '');
      } else {
        const text = failureText(r);
        open(store.state().status === 'SignedOut' ? 'signin' : store.state().status === 'Pending' ? 'pending' : 'account', '', text + (r.code === 'needConfirmation' ? ` ${L('account.notice.unknown')}` : ''));
      }
    } finally {
      hold.release({ graceMs: GRACE_MS });
    }
  }

  // ---------- the onboarding choice (7): three choices of equal weight ----------
  /** Resolves 'none' when nothing was shown, else what the person chose. Never shown when requireSignIn is on (the wall does that job). */
  async function offerChoice() {
    await settled; // a sign-in that is coming back from Google is decided first: the choice is never shown on top of it
    if (requireSignIn || doc.getElementById('account-choice')) return 'none';
    if (store.state().status !== 'SignedOut' || (await store.choice()) === 'skip') return 'none';
    return new Promise((resolve) => {
      const d = h('dialog', { id: 'account-choice', class: 'sheet account-sheet', 'aria-labelledby': 'account-choice-title' });
      const handle = latch.acquire('account-choice');
      let result = 'later';
      const err = h('p', { class: 'hint account-err', id: 'account-choice-error', role: 'alert' });
      const finish = (v) => { result = v; d.close(); };
      const btns = [];
      if (google) btns.push(googleButtonIn(d, err, () => btns));
      btns.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-choice-email', text: L('account.useEmail'), onclick: () => finish('email') }));
      btns.push(h('button', { type: 'button', class: 'pill-btn', id: 'account-choice-skip', text: L('account.skip'), onclick: () => { store.setChoice('skip'); finish('skip'); } }));
      d.append(h('h2', { id: 'account-choice-title', tabindex: '-1', text: L('account.title') }), ...about(), err, h('div', { class: 'row' }, ...btns));
      d.addEventListener('close', () => {
        if (result === 'email') open('signin'); // takes its own handle before this one is let go: the latch never flickers
        handle.release();
        d.remove();
        resolve(result);
      });
      doc.body.append(d);
      d.showModal();
      d.querySelector('h2')?.focus();
    });
  }
  /** The Google button of the choice dialog and the wall: same rules as googleButton, the page leaves on success. */
  function googleButtonIn(container, err, others) {
    const b = h('button', { type: 'button', class: 'pill-btn', id: 'account-google', text: L('account.continueGoogle'), onclick: async (ev) => {
      if (!ev.isTrusted || busy) return;
      busy = true;
      for (const x of [b, ...others()]) x.disabled = true;
      err.textContent = '';
      const hold = latch.acquire('google-start'); // the request is a sign-in surface: held from the click until the page leaves or it fails (5)
      const r = await store.beginGoogle({ intent: 'signin' });
      busy = false;
      const restore = () => { hold.release(); for (const x of [b, ...others()]) x.disabled = false; };
      if (r.ok) { leaving.add(restore); win.location.assign(r.authUri); return; } // the page leaves; if it is shown again as it was left, `pageshow` below lets go
      restore();
      err.textContent = failureText(r);
    } });
    return b;
  }

  // ---------- the wall (7.1): a screen shown instead of the task input. It is never read by a run path (AC1). ----------
  function renderWall() {
    const s = store.state();
    const on = wallActive({ requireSignIn, status: s.status });
    if (wallMount) {
      wallMount.replaceChildren();
      wallMount.hidden = !on;
      if (on) {
        const err = h('p', { class: 'hint account-err', role: 'alert' });
        const row = h('div', { class: 'row' });
        if (s.status === 'Pending') {
          row.append(h('button', { type: 'button', class: 'pill-btn primary', id: 'account-wall-open', text: L('account.pending.title'), onclick: () => open('pending') }));
        } else {
          if (google) row.append(googleButtonIn(wallMount, err, () => [...row.querySelectorAll('button')]));
          row.append(h('button', { type: 'button', class: 'pill-btn', id: 'account-wall-open', text: L('account.useEmail'), onclick: () => open('signin') }));
        }
        wallMount.append(h('section', { class: 'account-wall', id: 'account-wall', 'aria-labelledby': 'account-wall-title' },
          h('h2', { id: 'account-wall-title', text: L('account.wall.title') }),
          h('p', { class: 'hint', text: L('account.wall.body') }),
          h('p', { class: 'hint small', text: L('account.wall.note') }), err, row));
      }
    }
    if (on !== wallOn) { wallOn = on; for (const fn of [...wallListeners]) { try { fn(on); } catch { /* a listener must not break the screen */ } } }
  }

  // ---------- keeping the screens honest ----------
  store.onChange(() => {
    renderMount();
    renderWall();
    // signed out by something else (a definitive refresh failure, deletion elsewhere): never leave an account screen of a gone session
    if (dialog.open && !busy) { const s = store.state(); if (s.status === 'SignedOut' && ['account', 'pending', 'change', 'delete', 'another', 'reauth', 'reauth-change', 'addpassword', 'fresh'].includes(view)) { notice = ''; view = 'signin'; render(); } }
  });
  onLocale(() => { renderMount(); renderWall(); if (dialog.open && !busy) render(); });
  win.document.addEventListener('visibilitychange', () => {
    if (win.document.visibilityState === 'hidden') store.forgetRecentAuth();
    else store.dailyCheck().catch(() => {});
  });
  win.addEventListener('pageshow', (e) => {
    if (!e.persisted) return;
    // back from Google with no answer (the document is shown again as it was left): a start from the choice or the wall lets go of
    // the latch and its buttons work again; otherwise the latch would stay held, and every run refused, until a reload
    for (const restore of [...leaving]) { leaving.delete(restore); try { restore(); } catch { /* the button is gone */ } }
    if (dialog.open) render(); // the buttons of the dialog were left off
  });
  renderMount();
  renderWall();
  store.dailyCheck().catch(() => {});
  return {
    store, dialog, open, latch, handleCallback, offerChoice, requireSignIn, google,
    /** Resolves when a Google callback handed to this page has been dealt with; at once when there was none. Never rejects. */
    settled: () => settled,
    /** fn(true|false) now and on every change of the wall (the page hides and shows its task controls). */
    onWall(fn) { wallListeners.add(fn); try { fn(wallOn); } catch { /* ignore */ } return () => wallListeners.delete(fn); },
    wallOn: () => wallOn,
  };
}
