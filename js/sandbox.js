// The practice phone: a small simulated phone the agent can really drive.
//
// A web app cannot tap inside other apps on your phone, so Updraft acts on
// this sandbox (Drive), plans on it (Dry-run), or explains it (Guide). It
// plays the part of Freefall's FixtureApp: every interactive element is
// marked with data-ax so it can be listed in an element table, the way
// Freefall reads the accessibility tree.

export const SCREEN_W = 360;
export const SCREEN_H = 720;

import { PRACTICE_APPS, PRACTICE_IDS, resolveApp, appName } from './apps.js';
import { renderSafe } from './dom-safe.js';
import { t as L, locale } from './i18n.js';

export const APPS = PRACTICE_APPS;

const PEOPLE = [
  { name: 'Ava Martin', role: 'Design', phone: '+1 415 555 0101' },
  { name: 'Ben Okafor', role: 'Finance', phone: '+1 415 555 0102' },
  { name: 'Chloé Dubois', role: 'Marketing', phone: '+33 1 55 55 01 03' },
  { name: 'Diego Ruiz', role: 'Sales', phone: '+34 91 555 0104' },
  { name: 'Jev Patel', role: 'Engineering', phone: '+1 415 555 0105' },
  { name: 'Jevon Ellis', role: 'Support', phone: '+1 415 555 0106' },
  { name: 'Mei Chen', role: 'Research', phone: '+1 415 555 0107' },
  { name: 'Noah Kim', role: 'Legal', phone: '+1 415 555 0108' },
  { name: 'Sara Lind', role: 'People', phone: '+46 8 555 0109' },
];

const PRODUCTS = [
  { id: 'p1', name: 'Wing Jacket', price: 89 },
  { id: 'p2', name: 'Altimeter Watch', price: 249 },
  { id: 'p3', name: 'Goggles', price: 35 },
  { id: 'p4', name: 'Helmet', price: 120 },
];

const SETTINGS_TOGGLES = ['wifi', 'bluetooth', 'airplane', 'dark', 'notifications', 'location'];
const SETTINGS_ROWS = ['display', 'sounds', 'battery', 'storage', 'privacy', 'accessibility', 'language', 'datetime', 'update', 'about'];

function initialState() {
  return {
    stack: [{ app: 'home' }],
    directory: { query: '', results: null },
    threads: {
      'Ava Martin': [{ from: 'them', text: 'Are we still on for the jump Saturday?' }],
      'Jev Patel': [{ from: 'them', text: 'Can you send me the deck?' }, { from: 'me', text: 'On it.' }],
      Mom: [{ from: 'them', text: 'Call me when you land ❤️' }],
    },
    drafts: {},
    attachments: {},
    notes: [{ id: 1, text: 'Pack the altimeter and spare goggles.' }],
    nextNote: 2,
    noteDraft: '',
    dialog: null,
    toggles: { wifi: true, bluetooth: false, airplane: false, dark: false, notifications: true, location: true },
    cart: {},
    orders: 0,
    city: 'San Francisco',
    log: [],
  };
}

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

export class PracticePhone {
  constructor(root, { onChange } = {}) {
    this.root = root;
    this.onChange = onChange || (() => {});
    this.state = initialState();
    this._table = [];
    root.classList.add('phone-screen');
    root.style.width = `${SCREEN_W}px`;
    root.style.height = `${SCREEN_H}px`;
    root.addEventListener('click', (e) => this._onClick(e));
    root.addEventListener('input', (e) => this._onInput(e));
    root.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && e.target.matches('input[data-enter]')) {
        e.preventDefault();
        this._action(e.target.dataset.enter, e.target);
      }
    });
    this.render();
  }

  reset() {
    this.state = initialState();
    this.render();
  }

  get top() {
    return this.state.stack[this.state.stack.length - 1];
  }

  get appName() {
    const t = this.top;
    if (t.app === 'home') return 'Home screen';
    const view = t.view ? ` (${t.view}${t.who ? `: ${t.who}` : ''})` : '';
    return `${appName(t.app)}${view}`;
  }

  /** The app in front: 'home' or an app id. */
  currentApp() {
    return this.top.app;
  }

  /** The ids of the apps on the phone (what the first-run scan lists). */
  listApps() {
    return PRACTICE_IDS.slice();
  }

  // ---------- navigation ----------
  push(screen) {
    this.state.stack.push(screen);
    this.state.dialog = null;
    this.render();
  }

  back() {
    if (this.state.dialog) {
      this.state.dialog = null;
    } else if (this.state.stack.length > 1) {
      this.state.stack.pop();
    } else {
      return false;
    }
    this.render();
    return true;
  }

  home() {
    this.state.stack = [{ app: 'home' }];
    this.state.dialog = null;
    this.render();
  }

  /** Opens an app by a loose name ("messages", "Settings app", "dir"). */
  open(name) {
    const id = resolveApp(name);
    if (id === 'home') {
      this.home();
      return { ok: true, text: 'opened the home screen' };
    }
    const app = id && APPS.find((a) => a.id === id);
    if (!app) return { ok: false, text: `no app called ${JSON.stringify(String(name).slice(0, 40))} (apps: ${APPS.map((a) => a.name).join(', ')})` };
    if (this._guard && !this._guard(app.id)) {
      this._denied = app.id;
      return { ok: false, text: `${app.name} is not permitted` };
    }
    this.state.stack = [{ app: 'home' }, { app: app.id }];
    this.state.dialog = null;
    this.render();
    return { ok: true, text: `opened ${app.name}` };
  }

  // ---------- events from the DOM (user or agent) ----------
  _onClick(e) {
    const t = e.target.closest('[data-action]');
    if (!t || !this.root.contains(t)) return;
    e.preventDefault();
    this._action(t.dataset.action, t);
  }

  _onInput(e) {
    const t = e.target;
    const k = t.dataset?.key;
    if (!k) return;
    const s = this.state;
    if (k === 'directory.search.field') s.directory.query = t.value;
    else if (k === 'messages.composer') s.drafts[t.dataset.arg] = t.value;
    else if (k === 'notes.editor') s.noteDraft = t.value;
    else if (k === 'weather.city') s.cityDraft = t.value;
    else if (k === 'password') s.passwordDraft = t.value;
    this.onChange(this, { action: 'input', arg: k });
  }

  _toast(text) {
    this.state.log.push(text);
    const el = document.createElement('div');
    el.className = 'ph-toast';
    el.textContent = text;
    this.root.appendChild(el);
    setTimeout(() => el.remove(), 1800);
  }

  _action(action, el) {
    const s = this.state;
    const [verb, arg] = action.split(':');
    const arg2 = el?.dataset?.arg || arg;
    switch (verb) {
      case 'open': this.open(arg2); break;
      case 'back': this.back(); break;
      case 'home': this.home(); break;
      case 'search': {
        const q = s.directory.query.trim();
        s.directory.results = q ? PEOPLE.filter((p) => p.name.toLowerCase().includes(q.toLowerCase())) : PEOPLE.slice();
        s.directory.searched = q;
        this.render();
        break;
      }
      case 'person': this.push({ app: 'directory', view: 'person', who: arg2 }); break;
      case 'call': this._toast(L('phone.toast.calling', { who: arg2 })); s.calls = (s.calls || 0) + 1; this.render(); break;
      case 'message-person':
        if (this._guard && !this._guard('messages')) { this._denied = 'messages'; break; }
        if (!s.threads[arg2]) s.threads[arg2] = [];
        this.state.stack = [{ app: 'home' }, { app: 'messages' }, { app: 'messages', view: 'thread', who: arg2 }];
        this.render();
        break;
      case 'thread': this.push({ app: 'messages', view: 'thread', who: arg2 }); break;
      case 'send': {
        const who = arg2;
        const text = (s.drafts[who] || '').trim();
        const att = s.attachments[who];
        if (!text && !att) { this._toast(L('phone.toast.nothing')); break; }
        if (!s.threads[who]) s.threads[who] = [];
        s.threads[who].push({ from: 'me', text: `${att === 'photo' ? '📷 ' : att === 'voice' ? '🎤 ' : ''}${text}`.trim() });
        delete s.attachments[who];
        s.drafts[who] = '';
        this.render();
        this._toast(L('phone.toast.sent'));
        break;
      }
      case 'attach-photo': s.attachments[arg2] = 'photo'; this.render(); this._toast(L('phone.toast.photo')); break;
      case 'attach-voice': s.attachments[arg2] = 'voice'; this.render(); this._toast(L('phone.toast.voice')); break;
      case 'new-note': s.noteDraft = ''; this.push({ app: 'notes', view: 'edit', id: null }); break;
      case 'edit-note': {
        const n = s.notes.find((x) => String(x.id) === String(arg2));
        s.noteDraft = n ? n.text : '';
        this.push({ app: 'notes', view: 'edit', id: n ? n.id : null });
        break;
      }
      case 'save-note': {
        const t = this.top;
        const text = s.noteDraft.trim();
        if (text) {
          if (t.id != null) s.notes.find((x) => x.id === t.id).text = text;
          else s.notes.unshift({ id: s.nextNote++, text });
        }
        this.state.stack.pop();
        this.render();
        this._toast(text ? L('phone.toast.noteSaved') : L('phone.toast.noteDiscarded'));
        break;
      }
      case 'ask-delete-note': s.dialog = { kind: 'delete-note', id: this.top.id }; this.render(); break;
      case 'confirm-delete-note': {
        s.notes = s.notes.filter((x) => x.id !== s.dialog.id);
        s.dialog = null;
        this.state.stack.pop();
        this.render();
        this._toast(L('phone.toast.noteDeleted'));
        break;
      }
      case 'dismiss': s.dialog = null; this.render(); break;
      case 'toggle': s.toggles[arg2] = !s.toggles[arg2]; this.render(); break;
      case 'setting-row': this._toast(L('phone.toast.row', { row: L(`phone.row.${arg2}`) })); break;
      case 'add-to-cart': s.cart[arg2] = (s.cart[arg2] || 0) + 1; this.render(); this._toast(L('phone.toast.added')); break;
      case 'cart': this.push({ app: 'shop', view: 'cart' }); break;
      case 'pay': {
        if (!Object.keys(s.cart).length) { this._toast(L('phone.toast.cartEmpty')); break; }
        s.cart = {};
        s.orders++;
        this.render();
        this._toast(L('phone.toast.order'));
        break;
      }
      case 'set-city': {
        const c = (s.cityDraft || '').trim();
        if (c) s.city = c.slice(0, 30);
        this.render();
        break;
      }
      case 'focus': el.focus(); break;
      default: break;
    }
    this.onChange(this, { action: verb, arg: arg2 });
  }

  // ---------- rendering ----------
  render() {
    const s = this.state;
    const active = document.activeElement;
    const focusKey = active && this.root.contains(active) && active.matches?.('input, textarea') ? active.dataset.key : null;
    const scrollTop = this.root.querySelector('.ph-scroll')?.scrollTop || 0;
    const prevView = this._viewKey;
    this._viewKey = JSON.stringify(this.top);

    this.root.classList.toggle('dark', !!s.toggles.dark);
    const t = this.top;
    let body;
    if (t.app === 'home') body = this._home();
    else if (t.app === 'directory') body = t.view === 'person' ? this._person(t.who) : this._directory();
    else if (t.app === 'messages') body = t.view === 'thread' ? this._thread(t.who) : this._threads();
    else if (t.app === 'notes') body = t.view === 'edit' ? this._noteEdit() : this._notes();
    else if (t.app === 'settings') body = this._settings();
    else if (t.app === 'shop') body = t.view === 'cart' ? this._cart() : this._shop();
    else if (t.app === 'weather') body = this._weather();
    else body = `<div class="ph-empty">${esc(L('phone.unknownApp'))}</div>`;

    const time = new Date().toLocaleTimeString(locale(), { hour: '2-digit', minute: '2-digit' });
    const status = `<div class="ph-status"><span>${esc(time)}</span><span>${s.toggles.airplane ? '✈︎' : '▂▄▆'} ${s.toggles.wifi && !s.toggles.airplane ? '◠' : ''} 87%</span></div>`;
    const nav = `<div class="ph-nav">
      <button data-ax data-key="nav.back" data-role="button" data-name="${esc(L('phone.back'))}" data-action="back" data-risk="none" aria-label="${esc(L('phone.back'))}"><span class="dir-glyph">◀</span></button>
      <button data-ax data-key="nav.home" data-role="button" data-name="${esc(L('phone.home'))}" data-action="home" data-risk="none" aria-label="${esc(L('phone.home'))}">●</button>
    </div>`;
    const dialog = s.dialog ? this._dialog() : '';
    renderSafe(this.root, `${status}<div class="ph-body">${body}</div>${nav}${dialog}`);

    const sc = this.root.querySelector('.ph-scroll');
    if (sc && prevView === this._viewKey) sc.scrollTop = scrollTop;
    if (focusKey) {
      const f = this.root.querySelector(`[data-key="${CSS.escape(focusKey)}"]`);
      if (f) {
        f.focus({ preventScroll: true });
        if (typeof f.value === 'string') f.setSelectionRange?.(f.value.length, f.value.length);
      }
    }
  }

  /** One line for the confirmation pill: what is about to be sent, called, deleted or bought. */
  _preview(risk, arg) {
    const s = this.state;
    const cut = (x, n) => (String(x).length > n ? `${String(x).slice(0, n - 1)}…` : String(x));
    switch (risk) {
      case 'send': {
        const att = s.attachments[arg];
        return `${L('phone.preview.send', { who: arg, text: s.drafts[arg] || '' })}${att === 'photo' ? L('phone.preview.photo') : att === 'voice' ? L('phone.preview.voice') : ''}`;
      }
      case 'call': {
        const p = PEOPLE.find((x) => x.name === arg);
        return `${arg}${p ? `, ${p.phone}` : ''}`;
      }
      case 'delete': {
        const n = s.notes.find((x) => x.id === (s.dialog ? s.dialog.id : this.top.id));
        return L('phone.preview.note', { text: cut(n ? n.text : '', 60) });
      }
      case 'pay': {
        const lines = Object.entries(s.cart).map(([id, q]) => ({ p: PRODUCTS.find((x) => x.id === id), q })).filter((l) => l.p);
        const items = lines.reduce((a, l) => a + l.q, 0);
        return L('phone.preview.pay', { count: items, total: lines.reduce((a, l) => a + l.p.price * l.q, 0) });
      }
      case 'camera': case 'microphone':
        return L('phone.preview.sim');
      default: return '';
    }
  }

  _riskAttrs(risk, arg) {
    return `data-risk="${risk}" data-preview="${esc(this._preview(risk, arg))}"`;
  }

  _header(title, key, right = '') {
    return `<div class="ph-header"><h2 data-ax data-key="${key}" data-role="heading" data-name="${esc(title)}">${esc(title)}</h2>${right}</div>`;
  }

  _home() {
    const icons = APPS.map(
      (a) => `<button class="ph-app" data-ax data-key="home.app.${a.id}" data-role="app" data-name="${esc(L(`apps.${a.id}`))}" data-action="open" data-arg="${a.id}" data-opens="${a.id}" data-risk="none">
        <span class="ph-icon app-${a.id}">${a.icon}</span><span class="ph-app-name">${esc(L(`apps.${a.id}`))}</span></button>`,
    ).join('');
    return `<div class="ph-home"><div class="ph-clock" data-ax data-key="home.clock" data-role="text" data-name="${esc(L('phone.homeScreen'))}">${esc(new Date().toLocaleDateString(locale(), { weekday: 'long', month: 'long', day: 'numeric' }))}</div><div class="ph-grid">${icons}</div></div>`;
  }

  _directory() {
    const d = this.state.directory;
    const list = (d.results || PEOPLE)
      .map(
        (p) => `<button class="ph-row" data-ax data-key="directory.row" data-role="row" data-name="${esc(p.name)}" data-action="person" data-arg="${esc(p.name)}" data-risk="none">
          <span class="ph-avatar">${esc(p.name[0])}</span><span><b>${esc(p.name)}</b><small>${esc(p.role)}</small></span></button>`,
      )
      .join('');
    const label = d.results
      ? d.results.length
        ? (d.searched ? L('phone.dir.results', { q: d.searched }) : L('phone.dir.resultsAll'))
        : L('phone.dir.none', { q: d.searched })
      : L('phone.dir.everyone');
    return `${this._header(L('apps.directory'), 'directory.heading')}
      <div class="ph-searchbar">
        <input type="search" placeholder="${esc(L('phone.search.placeholder'))}" value="${esc(d.query)}" data-key="directory.search.field" data-enter="search"
          data-ax data-risk="none" data-role="textfield" data-name="${esc(L('phone.search.placeholder'))}" autocomplete="off">
        <button class="ph-btn" data-ax data-key="directory.search.button" data-role="button" data-name="${esc(L('phone.search.button'))}" data-action="search" data-risk="none">${esc(L('phone.search.button'))}</button>
      </div>
      <div class="ph-label" data-ax data-key="directory.result" data-role="text" data-name="${esc(label)}" id="dir-result">${esc(label)}</div>
      <div class="ph-scroll">${list}</div>`;
  }

  _person(who) {
    const p = PEOPLE.find((x) => x.name === who) || { name: who, role: '', phone: '' };
    return `${this._header(p.name, 'person.heading')}
      <div class="ph-card"><span class="ph-avatar big">${esc(p.name[0])}</span>
        <div data-ax data-key="person.info" data-sens data-role="text" data-name="${esc(`${p.role} · ${p.phone}`)}">${esc(p.role)}<br>${esc(p.phone)}</div></div>
      <div class="ph-actions">
        <button class="ph-btn" data-ax data-key="person.call" data-role="button" data-name="${esc(L('phone.callName'))}" data-action="call" data-arg="${esc(p.name)}" ${this._riskAttrs('call', p.name)}>${esc(L('phone.call'))}</button>
        <button class="ph-btn" data-ax data-key="person.message" data-role="button" data-name="${esc(L('phone.messageName'))}" data-action="message-person" data-arg="${esc(p.name)}" data-opens="messages" data-risk="none">${esc(L('phone.message'))}</button>
      </div>`;
  }

  _threads() {
    const rows = Object.entries(this.state.threads)
      .map(([who, msgs]) => {
        const last = msgs[msgs.length - 1];
        return `<button class="ph-row" data-ax data-key="messages.thread" data-role="row" data-name="${esc(who)}" data-action="thread" data-arg="${esc(who)}" data-risk="none">
          <span class="ph-avatar">${esc(who[0])}</span><span><b>${esc(who)}</b><small>${esc(last ? last.text : L('phone.noMessages'))}</small></span></button>`;
      })
      .join('');
    return `${this._header(L('apps.messages'), 'messages.heading')}<div class="ph-scroll">${rows}</div>`;
  }

  _thread(who) {
    const msgs = (this.state.threads[who] || [])
      .map((m, i) => `<div class="ph-bubble ${m.from}" data-ax data-sens data-role="text" data-name="${esc(`${m.from === 'me' ? L('phone.you') : who}: ${m.text}`)}" data-key="thread.msg.${m.from}" data-i="${i}">${esc(m.text)}</div>`)
      .join('');
    const att = this.state.attachments[who];
    const chip = att
      ? `<div class="ph-chip" data-ax data-key="messages.attached" data-role="text" data-name="${esc(att === 'photo' ? L('phone.attached.photoName') : L('phone.attached.voiceName'))}">${esc(att === 'photo' ? L('phone.attached.photo') : L('phone.attached.voice'))}</div>`
      : '';
    return `${this._header(who, 'thread.heading')}<div class="ph-scroll ph-thread">${msgs}</div>${chip}
      <div class="ph-composer">
        <input type="text" placeholder="${esc(L('phone.composer'))}" value="${esc(this.state.drafts[who] || '')}" data-key="messages.composer" data-enter="send" data-arg="${esc(who)}"
          data-ax data-risk="none" data-sens data-role="textfield" data-name="${esc(L('phone.composer'))}" data-sends autocomplete="off">
        <button class="ph-btn" data-ax data-key="messages.send" data-role="button" data-name="${esc(L('phone.send'))}" data-action="send" data-arg="${esc(who)}" ${this._riskAttrs('send', who)}>${esc(L('phone.send'))}</button>
      </div>
      <div class="ph-composer ph-attach">
        <button class="ph-btn small" data-ax data-key="messages.attach.photo" data-role="button" data-name="${esc(L('phone.photoName'))}" data-action="attach-photo" data-arg="${esc(who)}" ${this._riskAttrs('camera', who)}>${esc(L('phone.photo'))}</button>
        <button class="ph-btn small" data-ax data-key="messages.attach.voice" data-role="button" data-name="${esc(L('phone.voiceName'))}" data-action="attach-voice" data-arg="${esc(who)}" ${this._riskAttrs('microphone', who)}>${esc(L('phone.voice'))}</button>
      </div>`;
  }

  _notes() {
    const rows = this.state.notes
      .map((n) => `<button class="ph-row" data-ax data-key="notes.row" data-sens data-role="row" data-name="${esc(n.text.slice(0, 60))}" data-action="edit-note" data-arg="${n.id}" data-risk="none"><span>📝</span><span>${esc(n.text.slice(0, 60))}</span></button>`)
      .join('');
    return `${this._header(L('apps.notes'), 'notes.heading', `<button class="ph-btn small" data-ax data-key="notes.new" data-role="button" data-name="${esc(L('phone.notes.newName'))}" data-action="new-note" data-risk="none">${esc(L('phone.notes.new'))}</button>`)}
      <div class="ph-scroll">${rows || `<div class="ph-empty" data-key="notes.empty">${esc(L('phone.notes.none'))}</div>`}</div>`;
  }

  _noteEdit() {
    const t = this.top;
    const del = t.id != null ? `<button class="ph-btn danger" data-ax data-key="notes.delete" data-role="button" data-name="${esc(L('phone.notes.delete'))}" data-action="ask-delete-note" data-risk="none">${esc(L('phone.notes.delete'))}</button>` : '';
    return `${this._header(t.id != null ? L('phone.notes.edit') : L('phone.notes.newName'), 'notes.edit.heading')}
      <textarea class="ph-editor" placeholder="${esc(L('phone.notes.placeholder'))}" data-key="notes.editor" data-ax data-risk="none" data-sens data-role="textfield" data-name="${esc(L('phone.notes.field'))}">${esc(this.state.noteDraft)}</textarea>
      <div class="ph-actions">${del}<button class="ph-btn" data-ax data-key="notes.save" data-role="button" data-name="${esc(L('phone.notes.save'))}" data-action="save-note" data-risk="none">${esc(L('phone.notes.save'))}</button></div>`;
  }

  _settings() {
    const tg = SETTINGS_TOGGLES.map(
      (k) => `<button class="ph-row toggle" role="switch" aria-checked="${this.state.toggles[k]}" data-ax data-key="settings.toggle.${k}" data-role="switch" data-name="${esc(L(`phone.toggle.${k}`))}" data-action="toggle" data-arg="${k}" data-risk="settings">
        <span>${esc(L(`phone.toggle.${k}`))}</span><span class="ph-switch ${this.state.toggles[k] ? 'on' : ''}"></span></button>`,
    ).join('');
    const rows = SETTINGS_ROWS.map((r) => `<button class="ph-row" data-ax data-key="settings.row" data-role="row" data-name="${esc(L(`phone.row.${r}`))}" data-action="setting-row" data-arg="${r}" data-risk="none"><span>${esc(L(`phone.row.${r}`))}</span><span>›</span></button>`).join('');
    return `${this._header(L('apps.settings'), 'settings.heading')}<div class="ph-scroll">${tg}<div class="ph-sep"></div>${rows}</div>`;
  }

  _shop() {
    const count = Object.values(this.state.cart).reduce((a, b) => a + b, 0);
    const items = PRODUCTS.map(
      (p) => `<div class="ph-product"><div><b data-ax data-key="shop.product" data-role="text" data-name="${esc(`${p.name} $${p.price}`)}">${esc(p.name)}</b><small>$${p.price}</small></div>
        <button class="ph-btn small" data-ax data-key="shop.add" data-role="button" data-name="${esc(L('phone.shop.addName', { product: p.name }))}" data-action="add-to-cart" data-arg="${p.id}" data-risk="none">${esc(L('phone.shop.add'))}</button></div>`,
    ).join('');
    return `${this._header(L('apps.shop'), 'shop.heading', `<button class="ph-btn small" data-ax data-key="shop.cart" data-role="button" data-name="${esc(L('phone.shop.cartName', { count }))}" data-n="${count}" data-action="cart" data-risk="none">🛒 ${count}</button>`)}
      <div class="ph-scroll">${items}<div class="ph-label" data-ax data-key="shop.orders" data-role="text" data-name="${esc(L('phone.shop.orders', { n: this.state.orders }))}">${esc(L('phone.shop.orders', { n: this.state.orders }))}</div></div>`;
  }

  _cart() {
    const lines = Object.entries(this.state.cart).map(([id, q]) => {
      const p = PRODUCTS.find((x) => x.id === id);
      return { p, q };
    });
    const total = lines.reduce((a, { p, q }) => a + p.price * q, 0);
    const rows = lines.map(({ p, q }) => `<div class="ph-product" data-ax data-key="cart.line" data-role="text" data-name="${esc(`${q} × ${p.name}`)}"><span>${q} × ${esc(p.name)}</span><span>$${p.price * q}</span></div>`).join('');
    return `${this._header(L('phone.cart.title'), 'cart.heading')}<div class="ph-scroll">${rows || `<div class="ph-empty" data-ax data-key="cart.empty" data-role="text" data-name="${esc(L('phone.cart.empty'))}">${esc(L('phone.cart.empty'))}</div>`}</div>
      <div class="ph-actions"><button class="ph-btn" data-ax data-key="cart.pay" data-role="button" data-name="${esc(L('phone.cart.pay', { total }))}" data-n="${total}" data-action="pay" ${this._riskAttrs('pay', '')}>${esc(L('phone.cart.pay', { total }))}</button></div>`;
  }

  _weather() {
    const seed = [...this.state.city].reduce((a, c) => a + c.charCodeAt(0), 0);
    const temp = 8 + (seed % 20);
    const sky = L(`phone.sky.${seed % 5}`);
    return `${this._header(L('apps.weather'), 'weather.heading')}
      <div class="ph-weather" data-ax data-key="weather.card" data-role="text" data-arg="${esc(this.state.city)}" data-name="${esc(L('phone.weather.card', { city: this.state.city, temp, sky }))}"><div class="ph-temp">${temp}°</div><div>${esc(this.state.city)}</div><small>${esc(L('phone.weather.jump', { sky, state: L(seed % 2 ? 'phone.weather.open' : 'phone.weather.closed') }))}</small></div>
      <div class="ph-searchbar">
        <input type="text" placeholder="${esc(L('phone.weather.city'))}" value="${esc(this.state.cityDraft || '')}" data-key="weather.city" data-enter="set-city"
          data-ax data-risk="none" data-role="textfield" data-name="${esc(L('phone.weather.city'))}" autocomplete="off">
        <button class="ph-btn" data-ax data-key="weather.show" data-role="button" data-name="${esc(L('phone.weather.show'))}" data-action="set-city" data-risk="none">${esc(L('phone.weather.show'))}</button>
      </div>`;
  }

  _dialog() {
    const d = this.state.dialog;
    if (d.kind === 'delete-note') {
      const text = L('phone.dialog.delete');
      return `<div class="ph-dialog-backdrop"><div class="ph-dialog" data-dialog="${esc(text)}">
        <p data-ax data-key="notes.delete.text" data-role="text" data-name="${esc(text)}">${esc(text)}</p>
        <div class="ph-actions">
          <button class="ph-btn" data-ax data-key="notes.delete.cancel" data-role="button" data-name="${esc(L('phone.dialog.cancel'))}" data-action="dismiss" data-risk="none">${esc(L('phone.dialog.cancel'))}</button>
          <button class="ph-btn danger" data-ax data-key="notes.delete.confirm" data-role="button" data-name="${esc(L('phone.notes.delete'))}" data-action="confirm-delete-note" ${this._riskAttrs('delete', '')}>${esc(L('phone.notes.delete'))}</button>
        </div></div></div>`;
    }
    return '';
  }

  // ---------- the agent's view ----------
  scale() {
    const r = this.root.getBoundingClientRect();
    return r.width / SCREEN_W || 1;
  }

  /** The app an element belongs to: the Back/Home bar is 'system', everything else the front app. */
  _appOf(node) {
    return node.closest('.ph-nav') ? 'system' : this.top.app;
  }

  /** A Target for a node, with no visibility filtering (what the gate judges). */
  _target(node, rootRect, s) {
    const r = node.getBoundingClientRect();
    const x = (r.left - rootRect.left) / s;
    const y = (r.top - rootRect.top) / s;
    const w = r.width / s;
    const h = r.height / s;
    const dialogEl = node.closest('[data-dialog]');
    const role = node.dataset.role || 'element';
    const el = {
      role,
      name: node.dataset.name || node.getAttribute('aria-label') || node.textContent.trim().slice(0, 60),
      x: Math.round(x),
      y: Math.round(y),
      w: Math.round(w),
      h: Math.round(h),
      app: this._appOf(node),
    };
    if (role === 'textfield') {
      el.value = node.value || '';
      if (node.type === 'password') el.secure = true;
    }
    if (role === 'switch') el.checked = node.getAttribute('aria-checked') === 'true';
    if (node === document.activeElement) el.focused = true;
    if (node.hasAttribute('data-sends')) { el.sends = true; el.enterRisk = 'send'; }
    if (dialogEl) el.dialog = dialogEl.dataset.dialog;
    if (node.dataset.risk) {
      el.risk = node.dataset.risk;
      if (el.risk !== 'none' && el.risk !== 'settings') el.preview = this._preview(el.risk, node.dataset.arg || '');
    } else if (!(node.hasAttribute('data-action') || node.hasAttribute('data-opens') || node.matches('input, textarea'))) {
      el.risk = 'none'; // not actionable: nothing to gate (an actionable control without a label stays unlabelled)
    }
    // What a send would carry, read live from the phone's state: the composer and the Send button both show it.
    if (node.hasAttribute('data-sends') || el.risk === 'send') {
      const who = node.dataset.arg || '';
      el.draft = this.state.drafts[who] || '';
      el.preview = this._preview('send', who);
    }
    if (node.dataset.opens) el.opens = node.dataset.opens;
    if (node.dataset.key) el.key = node.dataset.key;
    if (node.dataset.n !== undefined) el.n = Number(node.dataset.n);
    if (node.dataset.arg !== undefined && !el.arg) el.arg = node.dataset.arg;
    if (node.hasAttribute('data-sens')) el.sens = true;
    const nav = node.closest('.ph-nav');
    if (nav) el.system = node.dataset.action === 'back' ? 'back' : 'home';
    Object.defineProperty(el, 'node', { value: node, enumerable: false });
    return el;
  }

  /** Like _target, but only for what is visible on the screen (the element table). */
  _describe(node, rootRect, s) {
    const r = node.getBoundingClientRect();
    const x = (r.left - rootRect.left) / s;
    const y = (r.top - rootRect.top) / s;
    const w = r.width / s;
    const h = r.height / s;
    // Visible part only: clip to the screen and to a scrolling parent.
    const clip = node.closest('.ph-scroll');
    let top = Math.max(0, y);
    let bottom = Math.min(SCREEN_H, y + h);
    if (clip) {
      const c = clip.getBoundingClientRect();
      top = Math.max(top, (c.top - rootRect.top) / s);
      bottom = Math.min(bottom, (c.bottom - rootRect.top) / s);
    }
    if (bottom - top < 4 || w < 2 || x > SCREEN_W || x + w < 0) return null;
    const dialogEl = node.closest('[data-dialog]');
    if (this.state.dialog && !dialogEl && !node.closest('.ph-nav')) return null; // behind the dialog
    const el = this._target(node, rootRect, s);
    el.y = Math.round(top);
    el.h = Math.round(bottom - top);
    return el;
  }

  /** The element table for this turn: ids 1..N, in reading order. */
  elements() {
    const rootRect = this.root.getBoundingClientRect();
    const s = this.scale();
    const out = [];
    for (const node of this.root.querySelectorAll('[data-ax]')) {
      const el = this._describe(node, rootRect, s);
      if (el) out.push(el);
    }
    out.forEach((e, i) => { e.id = i + 1; });
    this._table = out;
    return out;
  }

  snapshot() {
    return { kind: 'phone', width: SCREEN_W, height: SCREEN_H, app: this.appName, appId: this.top.app, elements: this.elements() };
  }

  /** The element under screen point x, y, described like a table row. */
  elementAt(x, y) {
    const node = this._nodeAt(x, y);
    if (!node) return null;
    const ax = node.closest('[data-ax]');
    if (!ax) return null;
    return this._target(ax, this.root.getBoundingClientRect(), this.scale());
  }

  focused() {
    const a = document.activeElement;
    if (!a || !this.root.contains(a) || !a.matches('[data-ax]')) return null;
    return this._target(a, this.root.getBoundingClientRect(), this.scale());
  }

  _nodeAt(x, y) {
    const r = this.root.getBoundingClientRect();
    const s = this.scale();
    const node = document.elementFromPoint(r.left + x * s, r.top + y * s);
    return node && this.root.contains(node) ? node : null;
  }

  _live(el) {
    // An element from an earlier table: find the same node again, or one with
    // the same role, name and app if the screen was re-rendered. A node from
    // another app, or one behind a dialog, never matches.
    const front = this.top.app;
    if (el.app && el.app !== 'system' && el.app !== front) return null;
    const okNode = (n) => {
      const sys = !!n.closest('.ph-nav');
      if (sys !== (el.app === 'system')) return false;
      if (this.state.dialog && !sys && !n.closest('[data-dialog]')) return false;
      return true;
    };
    if (el.node && el.node.isConnected && okNode(el.node)) return el.node;
    for (const n of this.root.querySelectorAll('[data-ax]')) {
      if ((n.dataset.role || '') === el.role && (n.dataset.name || '') === el.name && okNode(n)) return n;
    }
    return null;
  }

  /**
   * What the command would land on right now, as a Target, or null. The gate
   * judges this live target, not the start-of-turn table.
   */
  resolve(cmd) {
    const a = cmd.args || {};
    const rootRect = this.root.getBoundingClientRect();
    const s = this.scale();
    let node = null;
    if (a.element) node = this._live(a.element);
    else if ((cmd.verb === 'tap' || cmd.verb === 'double' || cmd.verb === 'long') && a.x != null) {
      const n = this._nodeAt(a.x, a.y);
      // A control that is actionable but carries no data-ax label is still a target: it is judged as unlabelled (it asks).
      node = n ? n.closest('[data-ax], [data-action], [data-opens]') : null;
    }
    return node ? this._target(node, rootRect, s) : null;
  }

  // ---------- acting (Drive mode) ----------
  /**
   * Runs one parsed command. Returns {ok, text}.
   * opts.reveal: false keeps private content out of the result text.
   * opts.canEnter(appId): navigation guard; the agent can only enter apps it may use.
   */
  execute(cmd, opts = {}) {
    this._guard = typeof opts.canEnter === 'function' ? opts.canEnter : null;
    this._denied = null;
    try {
      const r = this._execute(cmd, opts.reveal !== false);
      if (this._denied) return { ok: false, text: `${appName(this._denied)} is not permitted` };
      return r;
    } finally {
      this._guard = null;
      this._denied = null;
    }
  }

  _execute(cmd, reveal) {
    const a = cmd.args || {};
    const label = (n) => (!reveal && n.hasAttribute('data-sens') ? '[hidden]' : n.dataset.name || n.textContent.trim().slice(0, 40));
    const name = (n) => `${n.dataset.role || 'element'} ${JSON.stringify(String(label(n)).slice(0, 80))}`; // S8: screen text is quoted and capped
    const reads = (n) => (reveal || !n.hasAttribute('data-sens') ? `it now reads ${JSON.stringify(String(n.value).slice(0, 80))}` : `${String(n.value).length} characters`);
    const resolve = () => {
      if (a.element) {
        const n = this._live(a.element);
        if (!n) return { error: `#${a.element.id} (${a.element.role} ${JSON.stringify(String(a.element.name ?? '').slice(0, 80))}) is no longer on screen` };
        return { node: n };
      }
      const n = this._nodeAt(a.x, a.y);
      if (!n) return { error: `nothing at ${a.x}, ${a.y} (the practice phone is covered or off screen)` };
      const ax = n.closest('[data-ax]');
      // Fail closed: an actionable node without a safety label is never run by coordinates.
      if (!ax && n.closest('[data-action], [data-opens]')) return { error: `the control at ${a.x}, ${a.y} has no safety label, so it was not run` };
      return { node: ax || n };
    };
    switch (cmd.verb) {
      case 'tap': case 'double': case 'long': {
        const r = resolve();
        if (r.error) return { ok: false, text: r.error };
        const n = r.node;
        if (n.matches('input, textarea')) {
          n.focus();
          return { ok: true, text: `focused ${name(n)}` };
        }
        const before = this.appName;
        n.click();
        const after = this.appName;
        return { ok: true, text: `tapped ${name(n)}${after !== before ? `; now in ${after}` : ''}` };
      }
      case 'focus': {
        const r = resolve();
        if (r.error) return { ok: false, text: r.error };
        r.node.focus();
        return { ok: true, text: `focused ${name(r.node)}` };
      }
      case 'type': {
        let n;
        if (a.element) {
          const r = resolve();
          if (r.error) return { ok: false, text: r.error };
          n = r.node;
        } else {
          n = document.activeElement && this.root.contains(document.activeElement) ? document.activeElement : null;
        }
        if (!n || !n.matches('input, textarea')) return { ok: false, text: 'no text field has focus; tap one first or use type #N "text"' };
        n.focus();
        const lines = String(a.text).split('\n');
        const replace = !!a.element;
        const sensitive = n.hasAttribute('data-sens');
        let entered = false;
        for (let i = 0; i < lines.length; i++) {
          if (i > 0) {
            if (n.tagName === 'TEXTAREA') {
              n.value += '\n';
            } else if (n.dataset.enter && entered) {
              n.value += ' '; // one confirmation covers one Enter: later line breaks do not submit again
            } else if (n.dataset.enter) {
              entered = true;
              n.dispatchEvent(new Event('input', { bubbles: true }));
              this._action(n.dataset.enter, n);
              n = this.root.querySelector(`[data-key="${CSS.escape(n.dataset.key)}"]`) || n;
            }
          }
          n.value = (replace && i === 0 ? '' : n.value) + lines[i];
          n.dispatchEvent(new Event('input', { bubbles: true }));
        }
        if (!reveal && sensitive) return { ok: true, text: `typed ${String(a.text).length} characters into ${name(n)}` };
        return { ok: true, text: `typed into ${name(n)}; ${reads(n)}` };
      }
      case 'press': {
        if (a.element) {
          const r = resolve();
          if (r.error) return { ok: false, text: r.error };
          if (r.node.matches('input, textarea')) {
            r.node.focus(); // B5: pressing a text field focuses it
            return { ok: true, text: `focused ${name(r.node)}` };
          }
          r.node.click();
          return { ok: true, text: `pressed ${name(r.node)}; now in ${this.appName}` };
        }
        if (a.key === 'back') return this.back() ? { ok: true, text: `went back; now in ${this.appName}` } : { ok: false, text: 'already at the first screen' };
        if (a.key === 'home') { this.home(); return { ok: true, text: 'went to the home screen' }; }
        const f = document.activeElement && this.root.contains(document.activeElement) ? document.activeElement : null;
        if (a.key === 'enter') {
          if (f && f.dataset.enter) { this._action(f.dataset.enter, f); return { ok: true, text: `pressed enter in ${name(f)}` }; }
          if (f && f.tagName === 'TEXTAREA') { f.value += '\n'; f.dispatchEvent(new Event('input', { bubbles: true })); return { ok: true, text: 'new line' }; }
          return { ok: false, text: 'enter: no field has focus' };
        }
        if (a.key === 'backspace' && f && typeof f.value === 'string') {
          f.value = f.value.slice(0, -1);
          f.dispatchEvent(new Event('input', { bubbles: true }));
          return { ok: true, text: reveal || !f.hasAttribute('data-sens') ? `deleted a character; ${reads(f)}` : 'deleted a character' };
        }
        if (a.key === 'escape') { if (this.state.dialog) { this.back(); return { ok: true, text: 'closed the dialog' }; } }
        return { ok: true, text: `pressed ${a.key}` };
      }
      case 'scroll': {
        const n = this._nodeAt(a.x, a.y);
        const sc = (n && n.closest('.ph-scroll')) || this.root.querySelector('.ph-scroll');
        if (!sc) return { ok: false, text: 'nothing scrolls on this screen' };
        const before = sc.scrollTop;
        sc.scrollBy({ top: a.dy, left: a.dx, behavior: 'instant' });
        const moved = Math.round(sc.scrollTop - before);
        return { ok: true, text: moved ? `scrolled ${moved > 0 ? 'down' : 'up'} ${Math.abs(moved)} px` : 'scrolled, but the list is already at its end' };
      }
      case 'drag': {
        const dx = a.x2 - a.x;
        const dy = a.y2 - a.y;
        if (a.x < 24 && dx > 80 && Math.abs(dy) < 60) {
          this.back();
          return { ok: true, text: `swiped back; now in ${this.appName}` };
        }
        return this._execute({ verb: 'scroll', args: { x: a.x, y: a.y, dx: -dx, dy: -dy } }, reveal);
      }
      case 'open': return this.open(a.name);
      default: return { ok: true, text: '' };
    }
  }
}
