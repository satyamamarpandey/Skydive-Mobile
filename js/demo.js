// The Demo model: a scripted planner that needs no key and no network, like
// Freefall's `fake:demo` provider. It reads the same element table a real
// model gets and writes the same command lines, one turn at a time, so the
// whole loop (streaming parser, safety gate, modes, companion) runs offline.
//
// P2-3: it finds elements by their stable `key`, never by their (localised) name. Free text is
// parsed as simple English; a chip passes an `intent` and its parameters instead.

import { quote } from './commands.js';
import { t as L } from './i18n.js';

/** A catalog value whose line breaks are written as the two characters \\n, with real line breaks. */
const ml = (key, params) => L(key, params).replace(/\\n/g, '\n');

const find = (els, pred) => els.find(pred);
const byKey = (els, key) => find(els, (e) => e.key === key);
const lower = (s) => String(s ?? '').toLowerCase();

// Words that name a switch in English free text, and its key suffix.
const TOGGLES = { 'wi-?fi|wifi|wireless': 'wifi', bluetooth: 'bluetooth', 'airplane|flight': 'airplane', dark: 'dark', notification: 'notifications', 'location|gps': 'location' };

/** Free text in simple English to an intent. */
function parseIntent(task) {
  const t = task.trim();
  let m;
  if (/^(how|where|what|which|show me|teach|explain|help)\b/i.test(t)) return { kind: 'how', t };
  if ((m = /\b(?:text|message|tell|msg|send\s+(?:a\s+)?message\s+to)\s+([a-zé]+(?:\s+(?!saying\b|that\b)[a-zé]+)?)\s*(?:saying|that|:|,)\s*["“]?(.+?)["”]?$/i.exec(t)))
    return { kind: 'message', who: m[1], text: m[2] };
  if ((m = /\b(?:search|find|look\s*up|look\s+for)\s+(?:for\s+)?["“]?([^"”]+?)["”]?(?:\s+in\s+(?:the\s+)?(?:directory|contacts?|people))?$/i.exec(t)))
    return { kind: 'search', q: m[1] };
  if ((m = /\b(?:call|phone|ring)\s+([a-zé]+(?:\s+[a-zé]+)?)$/i.exec(t))) return { kind: 'call', who: m[1] };
  if ((m = /\b(?:note|write down|remember|jot)\s*(?:that|down|:)?\s*["“]?(.+?)["”]?$/i.exec(t))) return { kind: 'note', text: m[1] };
  for (const [rx, id] of Object.entries(TOGGLES)) {
    if (new RegExp(`\\b(${rx})`, 'i').test(t) && /\b(turn|switch|toggle|enable|disable|on|off)\b/i.test(t)) {
      const want = /\b(off|disable)\b/i.test(t) ? false : /\b(on|enable)\b/i.test(t) ? true : null;
      return { kind: 'toggle', id, want };
    }
  }
  if ((m = /\bweather\b(?:\s+(?:in|for)\s+(.+))?/i.exec(t))) return { kind: 'weather', city: m[1] };
  if ((m = /\b(?:buy|order|purchase|add)\s+(?:a\s+|an\s+|the\s+|some\s+)?(.+?)(?:\s+to\s+(?:my\s+)?cart)?$/i.exec(t)))
    return { kind: 'buy', item: m[1], pay: /\b(pay|buy|purchase|order|checkout)\b/i.test(t) };
  if (/\bscroll\b/i.test(t)) return { kind: 'scroll', up: /\bup\b/i.test(t) };
  return { kind: 'unknown', t };
}

const inApp = (screen, id) => screen.appId === id;

/** One turn of the demo planner. Returns the reply text (command lines). */
export function demoPlan({ task, intent, screen, turn = 0, mode = 'drive', results = [] }) {
  if (screen.kind === 'photo') return photoGuide(task, screen);
  const els = screen.elements || [];
  const it = intent && typeof intent === 'object' ? intent : parseIntent(String(task || ''));
  const out = [];
  const Ln = (s) => out.push(s);
  const openApp = (id) => {
    if (!inApp(screen, id)) {
      const icon = byKey(els, `home.app.${id}`);
      if (icon && mode !== 'guide') Ln(`tap #${icon.id}`);
      else if (mode !== 'guide') Ln(`open ${quote(id)}`);
      return false;
    }
    return true;
  };

  if (mode === 'guide') return guide(it, screen, els, task);

  if (screen.blocked) return 'press home\n';
  if (turn > 6) return `say ${quote(L('demo.stopped'))}\ndone ${quote(L('demo.stoppedDone'))}\n`;

  switch (it.kind) {
    case 'search': {
      if (!openApp('directory')) break;
      if (screen.view === 'person' || byKey(els, 'person.heading')) { Ln('press back'); break; }
      const res = byKey(els, 'directory.result');
      if (res && lower(res.name).includes(lower(it.q)) && lower(res.name) !== lower(L('phone.dir.everyone'))) {
        Ln(`box #${res.id} ${quote(L('demo.found'))}`);
        Ln(`done ${quote(res.name)}`);
        break;
      }
      const field = byKey(els, 'directory.search.field');
      const btn = byKey(els, 'directory.search.button');
      if (!field || !btn) break;
      if (turn === 0) Ln(`say ${quote(L('demo.searching'))}`);
      Ln(`type #${field.id} ${quote(it.q)}`);
      Ln(`tap #${btn.id}`);
      break;
    }
    case 'call': {
      if (!openApp('directory')) break;
      const call = byKey(els, 'person.call');
      if (call) { Ln(`tap #${call.id}`); Ln(`done ${quote(L('demo.calling', { who: it.who }))}`); break; }
      const row = find(els, (e) => e.key === 'directory.row' && lower(e.name).startsWith(lower(it.who)));
      if (row) { Ln(`tap #${row.id}`); break; }
      const field = byKey(els, 'directory.search.field');
      if (!field) break;
      Ln(`type #${field.id} ${quote(it.who)}`);
      Ln(`tap #${byKey(els, 'directory.search.button').id}`);
      break;
    }
    case 'message': {
      if (!openApp('messages')) break;
      // With "read" off the composer is listed as a hidden textfield.
      const composer = byKey(els, 'messages.composer') || find(els, (e) => e.role === 'textfield' && e.hidden);
      const header = byKey(els, 'thread.heading');
      const send = byKey(els, 'messages.send');
      if (composer && header && lower(header.name).startsWith(lower(it.who))) {
        // The thread may be unreadable, so trust what the last turn reported too.
        const mine = find(els, (e) => e.key === 'thread.msg.me' && e.name.endsWith(it.text)) || (results.some((r) => /^tap #\d+: ok\b/.test(r)) && results.some((r) => /^type #\d+: ok\b/.test(r)));
        if (mine) { Ln(`done ${quote(L('demo.sent', { text: it.text, who: header.name }))}`); break; }
        Ln(`type #${composer.id} ${quote(it.text)}`);
        Ln(`box #${send.id} ${quote(L('demo.send'))}`);
        Ln(`tap #${send.id}`);
        break;
      }
      if (composer) { Ln('press back'); break; }
      const row = find(els, (e) => e.key === 'messages.thread' && lower(e.name).startsWith(lower(it.who)));
      if (row) { Ln(`tap #${row.id}`); break; }
      Ln(`say ${quote(L('demo.noConversation', { who: it.who }))}`);
      Ln(`done ${quote(L('demo.noConversationDone'))}`);
      break;
    }
    case 'note': {
      if (!openApp('notes')) break;
      const editor = byKey(els, 'notes.editor') || find(els, (e) => e.role === 'textfield' && e.hidden);
      if (editor) {
        Ln(`type #${editor.id} ${quote(it.text)}`);
        Ln(`tap #${byKey(els, 'notes.save').id}`);
        Ln(`done ${quote(L('demo.noteSaved', { text: it.text }))}`);
        break;
      }
      const row = find(els, (e) => e.key === 'notes.row' && lower(e.name) === lower(it.text));
      if (row) { Ln(`done ${quote(L('demo.noteExists'))}`); break; }
      Ln(`tap #${byKey(els, 'notes.new').id}`);
      break;
    }
    case 'toggle': {
      if (!openApp('settings')) break;
      const sw = byKey(els, `settings.toggle.${it.id}`);
      if (!sw) { Ln('scroll 180 400 0 -600'); break; }
      const want = it.want == null ? !sw.checked : it.want;
      const name = L(`phone.toggle.${it.id}`);
      const state = L(want ? 'apps.state.on' : 'apps.state.off');
      if (sw.checked === want) { Ln(`done ${quote(L('demo.toggleIs', { name, state }))}`); break; }
      Ln(`tap #${sw.id}`);
      Ln(`done ${quote(L('demo.toggleTurned', { name, state }))}`);
      break;
    }
    case 'weather': {
      if (!openApp('weather')) break;
      const card = byKey(els, 'weather.card');
      if (it.city && card && !lower(card.arg).startsWith(lower(it.city))) {
        Ln(`type #${byKey(els, 'weather.city').id} ${quote(it.city)}`);
        Ln(`tap #${byKey(els, 'weather.show').id}`);
        break;
      }
      if (card) { Ln(`box #${card.id} ${quote(L('demo.forecast'))}`); Ln(`say ${quote(card.name)}`); Ln(`done ${quote(card.name)}`); }
      break;
    }
    case 'buy': {
      if (!openApp('shop')) break;
      const pay = byKey(els, 'cart.pay');
      if (pay) {
        if (pay.n === 0) { Ln(`done ${quote(L('demo.cartEmpty'))}`); break; }
        Ln(`box #${pay.id} ${quote(L('demo.pay'))}`);
        Ln(`tap #${pay.id}`);
        Ln(`done ${quote(L('demo.orderPlaced'))}`);
        break;
      }
      const cartBtn = byKey(els, 'shop.cart');
      const inCart = cartBtn ? cartBtn.n || 0 : 0;
      const wantsPay = it.pay === true || (it.pay === undefined && /\b(pay|buy|purchase|order|checkout)\b/i.test(String(task)));
      if (inCart > 0) {
        if (!wantsPay) { Ln(`done ${quote(L('demo.addedCart', { n: inCart }))}`); break; }
        Ln(`tap #${cartBtn.id}`);
        break;
      }
      const STOP = new Set(['cart', 'and', 'pay', 'the', 'my', 'some', 'for', 'then', 'checkout', 'add', 'buy', 'order']);
      const words = lower(it.item).split(/\W+/).filter((w) => w.length > 2 && !STOP.has(w));
      const add = find(els, (e) => e.key === 'shop.add' && (e.arg === it.item || words.some((w) => lower(e.name).includes(w))));
      if (!add) { Ln(`say ${quote(L('demo.noItem', { item: it.item }))}`); Ln(`done ${quote(L('demo.itemMissing'))}`); break; }
      Ln(`tap #${add.id}`);
      break;
    }
    case 'scroll': {
      Ln(`scroll 180 400 0 ${it.up ? -400 : 400}`);
      Ln(`done ${quote(L('demo.scrolled'))}`);
      break;
    }
    default:
      Ln(`say ${quote(L('demo.noMatch'))}`);
      Ln('done "demo: task not in the script"');
  }
  return out.map((l) => `${l}\n`).join('');
}

function guide(it, screen, els, task) {
  const out = [];
  const Ln = (s) => out.push(s);
  const t = String(task || '').toLowerCase();
  let id = it.id || '';
  let topic = it.topic || '';
  if (!topic) {
    const tg = Object.entries(TOGGLES).find(([rx]) => new RegExp(rx, 'i').test(t));
    if (tg) id = tg[1];
    topic = tg || /dark|wi-?fi|bluetooth|airplane|notification|setting/.test(t) ? 'settings' : /message|text|send/.test(t) ? 'message' : /search|find|contact|directory|people/.test(t) ? 'search' : 'other';
  }
  const icon = (key) => byKey(els, `home.app.${key}`);
  if (topic === 'settings') {
    const swName = id ? L(`phone.toggle.${id}`) : '';
    if (inApp(screen, 'settings')) {
      const target = (id && byKey(els, `settings.toggle.${id}`)) || els.find((e) => e.role === 'switch');
      Ln(`say ${quote(target ? L('demo.guide.tapSwitch', { name: target.name }) : L('demo.guide.tapAnySwitch'))}`);
      if (target) Ln(`point #${target.id} ${quote(L('demo.guide.tapHere'))}`);
      Ln(`answer ${quote(ml('demo.guide.settingsAnswer', { name: target ? target.name : L('apps.settings') }))}`);
    } else {
      const s = icon('settings');
      Ln(`say ${quote(L('demo.guide.openSettings'))}`);
      if (s) Ln(`point #${s.id} ${quote(L('apps.settings'))}`);
      Ln(`answer ${quote(ml('demo.guide.howChange', { name: swName || L('demo.guide.aSetting') }))}`);
    }
  } else if (topic === 'message') {
    const m = icon('messages');
    Ln(`say ${quote(L('demo.guide.msgSay'))}`);
    if (m) Ln(`step 1 #${m.id} ${quote(L('demo.guide.open'))}`);
    Ln(`answer ${quote(ml('demo.guide.msgAnswer'))}`);
  } else if (topic === 'search') {
    const field = byKey(els, 'directory.search.field');
    if (field) {
      Ln(`say ${quote(L('demo.guide.typeName'))}`);
      Ln(`step 1 #${field.id} ${quote(L('demo.guide.typeNameStep'))}`);
      Ln(`step 2 #${byKey(els, 'directory.search.button').id} ${quote(L('demo.guide.searchStep'))}`);
    } else {
      const d = icon('directory');
      Ln(`say ${quote(L('demo.guide.peopleSay'))}`);
      if (d) Ln(`point #${d.id} ${quote(L('apps.directory'))}`);
    }
    Ln(`answer ${quote(ml('demo.guide.findAnswer'))}`);
  } else {
    const first = els.find((e) => e.role === 'app' || e.role === 'button');
    Ln(`say ${quote(L('demo.guide.hereSay'))}`);
    if (first) Ln(`point #${first.id} ${quote(first.name)}`);
    Ln(`answer ${quote(ml('demo.guide.anyAnswer', { name: screen.app }))}`);
  }
  Ln(`done ${quote(L('demo.guideFinished'))}`);
  return out.map((l) => `${l}\n`).join('');
}

function photoGuide(task, screen) {
  const w = screen.width;
  const h = screen.height;
  const bw = Math.round(w * 0.5);
  const bh = Math.round(h * 0.18);
  const x = Math.round((w - bw) / 2);
  const y = Math.round((h - bh) / 2);
  return [
    `say ${quote(L('demo.photo.say'))}`,
    `point ${Math.round(w / 2)} ${Math.round(h / 2)} ${quote(L('demo.photo.example'))}`,
    `box ${x} ${y} ${bw} ${bh} ${quote(L('demo.photo.target'))}`,
    `step 1 ${Math.round(w * 0.2)} ${Math.round(h * 0.15)} ${quote(L('demo.photo.first'))}`,
    `arrow ${Math.round(w * 0.2)} ${Math.round(h * 0.8)} ${x} ${y + bh} ${quote(L('demo.photo.then'))}`,
    `answer ${quote(ml('demo.photo.answer', { task }))}`,
    `done ${quote(L('demo.photo.done'))}`,
  ].map((l) => `${l}\n`).join('');
}

/** The demo as a streaming provider: chunks of 7 characters with a small delay. */
export async function* demoStream(text, { chunk = 7, delayMs = 12, signal } = {}) {
  for (let i = 0; i < text.length; i += chunk) {
    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');
    if (delayMs) await new Promise((r) => setTimeout(r, delayMs));
    yield text.slice(i, i + chunk);
  }
}
