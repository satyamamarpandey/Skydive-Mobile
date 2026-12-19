// The Demo model: a scripted planner that needs no key and no network, like
// Freefall's `fake:demo` provider. It reads the same element table a real
// model gets and writes the same command lines, one turn at a time, so the
// whole loop (streaming parser, safety gate, modes, companion) runs offline.

import { quote } from './commands.js';

const find = (els, pred) => els.find(pred);
const byName = (els, role, name) =>
  find(els, (e) => (!role || e.role === role) && String(e.name).toLowerCase() === String(name).toLowerCase());
const byPrefix = (els, role, name) =>
  find(els, (e) => (!role || e.role === role) && String(e.name).toLowerCase().startsWith(String(name).toLowerCase()));

const TOGGLES = { 'wi-?fi|wifi|wireless': 'Wi-Fi', bluetooth: 'Bluetooth', 'airplane|flight': 'Airplane mode', 'dark': 'Dark mode', 'notification': 'Notifications', 'location|gps': 'Location services' };

function intent(task) {
  const t = task.trim();
  let m;
  if (/^(how|where|what|which|show me|teach|explain|help)\b/i.test(t)) return { kind: 'how', t };
  if ((m = /\b(?:text|message|tell|msg|send\s+(?:a\s+)?message\s+to)\s+([a-zé]+(?:\s+(?!saying\b|that\b)[a-zé]+)?)\s*(?:saying|that|:|,)\s*["“]?(.+?)["”]?$/i.exec(t)))
    return { kind: 'message', who: m[1], text: m[2] };
  if ((m = /\b(?:search|find|look\s*up|look\s+for)\s+(?:for\s+)?["“]?([^"”]+?)["”]?(?:\s+in\s+(?:the\s+)?(?:directory|contacts?|people))?$/i.exec(t)))
    return { kind: 'search', q: m[1] };
  if ((m = /\b(?:call|phone|ring)\s+([a-zé]+(?:\s+[a-zé]+)?)$/i.exec(t))) return { kind: 'call', who: m[1] };
  if ((m = /\b(?:note|write down|remember|jot)\s*(?:that|down|:)?\s*["“]?(.+?)["”]?$/i.exec(t))) return { kind: 'note', text: m[1] };
  for (const [rx, name] of Object.entries(TOGGLES)) {
    if (new RegExp(`\\b(${rx})`, 'i').test(t) && /\b(turn|switch|toggle|enable|disable|on|off)\b/i.test(t)) {
      const want = /\b(off|disable)\b/i.test(t) ? false : /\b(on|enable)\b/i.test(t) ? true : null;
      return { kind: 'toggle', name, want };
    }
  }
  if ((m = /\bweather\b(?:\s+(?:in|for)\s+(.+))?/i.exec(t))) return { kind: 'weather', city: m[1] };
  if ((m = /\b(?:buy|order|purchase|add)\s+(?:a\s+|an\s+|the\s+|some\s+)?(.+?)(?:\s+to\s+(?:my\s+)?cart)?$/i.exec(t))) return { kind: 'buy', item: m[1] };
  if (/\bscroll\b/i.test(t)) return { kind: 'scroll', up: /\bup\b/i.test(t) };
  return { kind: 'unknown', t };
}

function inApp(screen, name) {
  return String(screen.app || '').toLowerCase().startsWith(name.toLowerCase());
}

/** One turn of the demo planner. Returns the reply text (command lines). */
export function demoPlan({ task, screen, turn = 0, mode = 'drive', results = [] }) {
  if (screen.kind === 'photo') return photoGuide(task, screen);
  const els = screen.elements || [];
  const it = intent(task);
  const out = [];
  const L = (s) => out.push(s);
  const openApp = (name) => {
    if (!inApp(screen, name)) {
      const icon = byName(els, 'app', name);
      if (icon && mode !== 'guide') L(`tap #${icon.id}`);
      else if (mode !== 'guide') L(`open ${quote(name)}`);
      return false;
    }
    return true;
  };

  if (mode === 'guide') return guide(it, screen, els, task);

  if (screen.blocked) return 'press home\n';
  if (turn > 6) return 'say "I could not finish this in the demo."\ndone "stopped after 6 turns"\n';

  switch (it.kind) {
    case 'search': {
      if (!openApp('Directory')) break;
      if (/^directory \(person/i.test(screen.app)) { L('press back'); break; }
      const res = find(els, (e) => e.role === 'text' && /^(results for|no results for)/i.test(e.name));
      if (res && res.name.toLowerCase().includes(it.q.toLowerCase())) {
        L(`box #${res.id} "found"`);
        L(`done ${quote(res.name)}`);
        break;
      }
      const field = byName(els, 'textfield', 'Search people');
      const btn = byName(els, 'button', 'Search');
      if (turn === 0) L('say "Searching the directory."');
      L(`type #${field.id} ${quote(it.q)}`);
      L(`tap #${btn.id}`);
      break;
    }
    case 'call': {
      if (!openApp('Directory')) break;
      const call = byName(els, 'button', 'Call');
      if (call) { L(`tap #${call.id}`); L(`done ${quote(`calling ${it.who} (simulated)`)}`); break; }
      const row = byPrefix(els, 'row', it.who);
      if (row) { L(`tap #${row.id}`); break; }
      const field = byName(els, 'textfield', 'Search people');
      L(`type #${field.id} ${quote(it.who)}`);
      L(`tap #${byName(els, 'button', 'Search').id}`);
      break;
    }
    case 'message': {
      if (!openApp('Messages')) break;
      // With "read" off the composer is listed as a hidden textfield.
      const composer = byName(els, 'textfield', 'Message') || find(els, (e) => e.role === 'textfield' && e.hidden);
      const header = find(els, (e) => e.role === 'heading');
      if (composer && header && header.name.toLowerCase().startsWith(it.who.toLowerCase())) {
        // The thread may be unreadable, so trust what the last turn reported too.
        const mine = find(els, (e) => e.role === 'text' && e.name === `You: ${it.text}`) || results.some((r) => /: ok\b.*"Send"/.test(r));
        if (mine) { L(`done ${quote(`sent "${it.text}" to ${header.name}`)}`); break; }
        L(`type #${composer.id} ${quote(it.text)}`);
        L(`box #${byName(els, 'button', 'Send').id} "send"`);
        L(`tap #${byName(els, 'button', 'Send').id}`);
        break;
      }
      if (composer) { L('press back'); break; }
      const row = byPrefix(els, 'row', it.who);
      if (row) { L(`tap #${row.id}`); break; }
      L(`say ${quote(`There is no conversation with ${it.who}. Open them in Directory and tap Message.`)}`);
      L('done "no conversation found"');
      break;
    }
    case 'note': {
      if (!openApp('Notes')) break;
      const editor = byName(els, 'textfield', 'Note') || find(els, (e) => e.role === 'textfield' && e.hidden);
      if (editor) {
        L(`type #${editor.id} ${quote(it.text)}`);
        L(`tap #${byName(els, 'button', 'Save').id}`);
        L(`done ${quote(`saved the note "${it.text}"`)}`);
        break;
      }
      const row = find(els, (e) => e.role === 'row' && e.name.toLowerCase() === it.text.toLowerCase());
      if (row) { L(`done ${quote('the note is saved')}`); break; }
      L(`tap #${byName(els, 'button', 'New note').id}`);
      break;
    }
    case 'toggle': {
      if (!openApp('Settings')) break;
      const sw = byName(els, 'switch', it.name);
      if (!sw) { L('scroll 180 400 0 -600'); break; }
      const want = it.want == null ? !sw.checked : it.want;
      if (sw.checked === want) { L(`done ${quote(`${it.name} is ${want ? 'on' : 'off'}`)}`); break; }
      L(`tap #${sw.id}`);
      L(`done ${quote(`turned ${it.name} ${want ? 'on' : 'off'}`)}`);
      break;
    }
    case 'weather': {
      if (!openApp('Weather')) break;
      const card = find(els, (e) => e.role === 'text' && /°C/.test(e.name));
      if (it.city && card && !card.name.toLowerCase().startsWith(it.city.toLowerCase())) {
        L(`type #${byName(els, 'textfield', 'City').id} ${quote(it.city)}`);
        L(`tap #${byName(els, 'button', 'Show').id}`);
        break;
      }
      if (card) { L(`box #${card.id} "forecast"`); L(`say ${quote(card.name)}`); L(`done ${quote(card.name)}`); }
      break;
    }
    case 'buy': {
      if (!openApp('Shop')) break;
      const pay = find(els, (e) => e.role === 'button' && /^pay \$/i.test(e.name));
      if (pay) {
        if (pay.name === 'Pay $0') { L('done "the cart is empty"'); break; }
        L(`box #${pay.id} "pay"`);
        L(`tap #${pay.id}`);
        L('done "order placed (simulated)"');
        break;
      }
      const STOP = new Set(['cart', 'and', 'pay', 'the', 'my', 'some', 'for', 'then', 'checkout', 'add', 'buy', 'order']);
      const words = it.item.toLowerCase().split(/\W+/).filter((w) => w.length > 2 && !STOP.has(w));
      const cartBtn = byPrefix(els, 'button', 'Cart');
      const inCart = cartBtn ? Number(/\((\d+)\)/.exec(cartBtn.name)?.[1] || 0) : 0;
      const wantsPay = /\b(pay|buy|purchase|order|checkout)\b/i.test(task);
      if (inCart > 0) {
        if (!wantsPay) { L(`done ${quote(`added to the cart (${inCart})`)}`); break; }
        L(`tap #${cartBtn.id}`);
        break;
      }
      const add = find(els, (e) => e.role === 'button' && /^add /i.test(e.name) && words.some((w) => e.name.toLowerCase().includes(w)));
      if (!add) { L(`say ${quote(`The shop has no ${it.item}.`)}`); L('done "item not found"'); break; }
      L(`tap #${add.id}`);
      break;
    }
    case 'scroll': {
      L(`scroll 180 400 0 ${it.up ? -400 : 400}`);
      L('done "scrolled"');
      break;
    }
    default:
      L('say "I am the offline demo, so I only know a few tasks. Try: search for Jev, text Ava saying see you at 9, turn on dark mode, note buy chalk, or add goggles to my cart. Add a model key in Settings for anything else."');
      L('done "demo: task not in the script"');
  }
  return out.map((l) => `${l}\n`).join('');
}

function guide(it, screen, els, task) {
  const out = [];
  const L = (s) => out.push(s);
  const t = task.toLowerCase();
  const app = (name) => byName(els, 'app', name);
  if (/dark|wi-?fi|bluetooth|airplane|notification|setting/.test(t)) {
    const sw = Object.entries(TOGGLES).find(([rx]) => new RegExp(rx, 'i').test(t));
    if (inApp(screen, 'Settings')) {
      const target = sw ? byName(els, 'switch', sw[1]) : els.find((e) => e.role === 'switch');
      L(`say ${quote(`Tap the ${target ? target.name : 'switch'} switch.`)}`);
      if (target) L(`point #${target.id} "tap here"`);
      L(`answer ${quote(`## ${target ? target.name : 'Settings'}\n1. You are in Settings.\n2. Tap the ${target ? target.name : ''} switch to turn it on or off.`)}`);
    } else {
      const s = app('Settings');
      L('say "Open Settings first."');
      if (s) L(`point #${s.id} "Settings"`);
      L(`answer ${quote(`## How to change ${sw ? sw[1] : 'a setting'}\n1. Open **Settings** from the home screen.\n2. Find **${sw ? sw[1] : 'the setting'}** in the list.\n3. Tap its switch.`)}`);
    }
  } else if (/message|text|send/.test(t)) {
    const m = app('Messages');
    L('say "Messages has your conversations."');
    if (m) L(`step 1 #${m.id} "open"`);
    L(`answer ${quote('## Send a message\n1. Open **Messages**.\n2. Tap the person.\n3. Type in the **Message** field.\n4. Tap **Send**.')}`);
  } else if (/search|find|contact|directory|people/.test(t)) {
    const field = byName(els, 'textfield', 'Search people');
    if (field) {
      L('say "Type a name in the search field, then tap Search."');
      L(`step 1 #${field.id} "type a name"`);
      L(`step 2 #${byName(els, 'button', 'Search').id} "search"`);
    } else {
      const d = app('Directory');
      L('say "People are in the Directory app."');
      if (d) L(`point #${d.id} "Directory"`);
    }
    L(`answer ${quote('## Find a person\n1. Open **Directory**.\n2. Type a name in **Search people**.\n3. Tap **Search**.')}`);
  } else {
    const first = els.find((e) => e.role === 'app' || e.role === 'button');
    L('say "Here is what is on this screen."');
    if (first) L(`point #${first.id} ${quote(first.name)}`);
    L(`answer ${quote(`## ${screen.app}\nThe demo can explain settings, messages and the directory. Add a model key in Settings for any question.`)}`);
  }
  L('done "guide finished"');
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
    'say "This is the offline demo: it cannot read your screenshot, but here is how a real model marks it up."',
    `point ${Math.round(w / 2)} ${Math.round(h / 2)} "example"`,
    `box ${x} ${y} ${bw} ${bh} "a target"`,
    `step 1 ${Math.round(w * 0.2)} ${Math.round(h * 0.15)} "first"`,
    `arrow ${Math.round(w * 0.2)} ${Math.round(h * 0.8)} ${x} ${y + bh} "then here"`,
    `answer ${quote(`## Demo guide\nYou asked: "${task}"\n\nAdd a model key in Settings (OpenAI, Anthropic, Gemini, OpenRouter or a local Ollama), and the model will read the screenshot, point at the right spot and write the steps.`)}`,
    'done "demo guide"',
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
