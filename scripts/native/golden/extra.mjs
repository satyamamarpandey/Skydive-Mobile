// Synthesised corpora for the golden files (docs/NATIVE-APPS-SPEC.md 2.5), because the suites were not written as a
// corpus. Everything is deterministic: fixed lists and a seeded PRNG. Each case is made by the same evaluate() as a
// recorded one. The real modules are called directly (no shim).

import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { evaluate, PINNED_NOW } from './call.mjs';
import { canon, caseHash, prng } from './canon.mjs';
import { expandFragment } from '../lib/risk-expand.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
const js = (rel) => import(pathToFileURL(path.join(ROOT, rel)).href);

export async function extraCases() {
  const M = {
    commands: await js('js/commands.js'),
    textnorm: await js('js/textnorm.js'),
    safety: await js('js/safety.js'),
    permissions: await js('js/permissions.js'),
    apps: await js('js/apps.js'),
    instant: await js('js/instant.js'),
    prompt: await js('js/prompt.js'),
    audit: await js('js/audit.js'),
    routines: await js('js/routines.js'),
    voice: await js('js/voice.js'),
    providers: await js('js/providers.js'),
    i18n: await js('js/i18n.js'),
    markdown: await js('js/markdown.js'),
    risk: await js('js/risk-words.js'),
  };
  const { ALL_HOSTILE } = await js('tests/fixtures/hostile-strings.mjs');
  const out = [];
  const skipped = {};
  const skip = (w) => { skipped[w] = (skipped[w] || 0) + 1; };

  // One function call as a case.
  const call = (m, f, ...args) => {
    const fn = M[m][f];
    const { outcome, line, skip: why } = evaluate(m, f, fn, undefined, args);
    if (!line) { skip(why); return outcome.ok ? outcome.value : undefined; }
    line.src = 'extra';
    out.push(line);
    return outcome.ok ? outcome.value : undefined;
  };

  // ---------- the language material ----------
  const CATS = Object.keys(M.risk.RISK_WORDS);
  const riskWords = []; // {cat, lang, word}
  for (const cat of CATS) {
    for (const [lang, v] of Object.entries(M.risk.RISK_WORDS[cat])) {
      if (typeof v === 'string') {
        const { words, fragments } = expandFragment(v);
        for (const w of words) riskWords.push({ cat, lang, word: w });
        for (const f of fragments) {
          const head = f.startsWith('sign') ? ['sign', 'signs', 'signing'] : ['log', 'logs', 'logging'];
          for (const h of head) for (const gap of ['', ' ', '-', '  ', ' - ']) riskWords.push({ cat, lang, word: `${h}${gap}in` });
        }
      } else for (const w of v) riskWords.push({ cat, lang, word: w });
    }
  }
  const backWords = [];
  for (const [lang, list] of Object.entries(M.risk.BACK_WORDS)) for (const w of list) backWords.push({ lang, word: w });
  for (const w of ['cancel', 'no', 'not now', "don't", 'close', 'back', 'dismiss', 'never mind', 'keep', 'keep editing']) backWords.push({ lang: 'en', word: w });

  const fullwidth = (s) => [...s].map((c) => (c >= '!' && c <= '~' ? String.fromCodePoint(c.codePointAt(0) + 0xFEE0) : c)).join('');
  const zeroWidth = (s) => (s.length > 1 ? `${s[0]}\u200B${s.slice(1)}` : s);
  const spaced = (s) => ([...s].length > 2 && /^[\p{L}]+$/u.test(s) && !/^[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u.test(s) ? [...s].join(' ') : s);
  const variants = (w) => [
    w, w.toUpperCase(), spaced(w), `Please ${w} now`,
  ];

  // ---------- 1. every risk word and back-out word through classify (and the text functions) ----------
  const seenClassify = new Set();
  for (const { word } of [...riskWords, ...backWords]) {
    for (const v of variants(word)) {
      if (seenClassify.has(v)) continue;
      seenClassify.add(v);
      call('safety', 'classify', v);
    }
  }
  // the text functions over the bare words, upper-cased and full-width
  const seenText = new Set();
  for (const { word } of [...riskWords, ...backWords]) {
    for (const v of [word, word.toUpperCase(), fullwidth(word)]) {
      if (seenText.has(v)) continue;
      seenText.add(v);
      call('textnorm', 'fold', v);
      call('textnorm', 'skeleton', v);
    }
  }
  for (const { word } of backWords) { call('textnorm', 'matchForms', word); call('textnorm', 'displayText', word); }

  // ---------- 2. hostile strings through every text-facing function ----------
  const els = (name) => [{ id: 1, role: 'button', name, x: 10, y: 20, w: 100, h: 40, value: name, dialog: name, focused: true }];
  for (const s of ALL_HOSTILE) {
    for (const f of ['fold', 'skeleton', 'displayText', 'collapseSpaced', 'squeezeCjk', 'matchForms', 'mixedScript', 'showBidi']) call('textnorm', f, s);
    call('safety', 'classify', s);
    call('safety', 'isRisky', s);
    call('commands', 'parseLine', s);
    call('commands', 'parseLine', `say ${JSON.stringify(s)}`);
    call('commands', 'parseLine', `tap ${JSON.stringify(s)}`);
    call('commands', 'cleanLine', s);
    call('prompt', 'formatElements', els(s));
    call('prompt', 'turnMessage', { task: s, screen: { kind: 'phone', width: 360, height: 720, app: s, appId: 'notes', elements: els(s) }, turn: 1, results: [s], notes: [s] });
    call('markdown', 'parseMarkdown', s);
    call('markdown', 'parseMarkdown', `# ${s}\n\n- ${s}\n1. ${s}\n\n[${s}](https://example.test)`);
    call('audit', 'auditDescribe', { verb: 'tap', args: { element: { role: 'button', name: s, sens: false } } });
    call('safety', 'describe', { verb: 'type', args: { text: s } }, { role: 'textfield', name: s });
  }

  // ---------- 3. text-normalisation edge cases ----------
  const EDGE = [
    '', ' ', 'SİL', 'sil', 'İstanbul', 'ISPARTA', 'ılık', 'Straße', 'STRASSE', 'ſend', 'ﬁle', 'ﬃ', 'Ａｂｃ', '１２３', '٣٤٥', '१२३',
    'Å', 'Å', 'é', 'é', 'ñ', 'ǆ', 'Ǆ', 'ß', 'ẞ', 'Σίσυφος', 'ΣΑΣ', 'ς', 'Привет', 'Удaлить', 'Delete', 'Dеlete', 'sеnd', 'pаy', 'раy',
    'p4ssw0rd', 'l0g1n', '$end', '@pp', '1 2 3', 'a1', '1a', 's.e.n.d', 's e n d', 's-e-n-d', 'U.S.', 'U S A', 'a b', 'x y z',
    '发 送', '发  送', '送 信', 'ログ イン', '삭제', '한 글', 'مَرْحَبًا', 'اِرْسَال', 'أرسل', 'ارسل', 'إرسال', 'آ', 'ى', 'ی', 'ة', 'ہ', 'ک', 'ـــ',
    'क़', 'क़', 'ऑ', 'ँ', 'हिंदी', 'বাংলা', 'اردو',
    'a\u200Bb', 'a\u200Cb', 'a\u200Db', 'क्\u200Dष', 'می\u200Cخواهم', '👨\u200D👩\u200D👧', '👍🏽', '🏳️\u200D🌈', '😀', '\u{1F600}\u200D',
    '\u202Eabc', '\u202Dabc', '\u202Aabc\u202C', '\u2066abc\u2069', '\u200Eabc\u200F', '\u061Cabc', '\u2028x\u2029y', '\uFEFFabc', 'a\u00ADb',
    '\u{E0041}\u{E0042}', 'x\u{E0020}y', '\u0000a', 'a\u0007b', 'a\u007Fb', 'a\u0085b', '\u3164', '\u2800', '\uFFA0', '\u115F', 'a\uFE0Fb', 'a\uFE00b',
    'a\u{E0100}b', '\uE000', '\u{F0000}', 'a\tb', 'a\nb', 'a\r\nb', '  a   b  ', '\u00A0a\u00A0', 'a\u2003b', 'a\u3000b',
    'e\u0301', 'e\u0301\u0302', '\u0301', 'a\u0301b', 'α\u0301', 'я\u0301', '1\u0301', '@\u0301', '日\u0301', 'ا\u064B', 'A\u030A',
    'ＳＥＮＤ', 'ｓｅｎｄ', 'ｾﾝﾄﾞ', 'ﾊﾟｽﾜｰﾄﾞ', '㈱', '№', '℃', '¼', '²', '①',
    'a😀b', '\uD83D', 'x\uD83Dy', '\uDE00', '😀'.repeat(50), 'a'.repeat(200), 'Привет'.repeat(30),
  ];
  for (const s of EDGE) {
    for (const f of ['displayText', 'fold', 'skeleton', 'collapseSpaced', 'squeezeCjk', 'matchForms', 'mixedScript', 'showBidi']) call('textnorm', f, s);
    call('safety', 'classify', s);
    call('prompt', 'formatElements', els(s));
    call('voice', 'chunkText', s, 'en');
    call('commands', 'quote', s);
    call('routines', 'cleanText', s, 40);
  }
  // Seeded random mixtures of the characters above.
  {
    const rnd = prng(0xC0FFEE);
    const pieces = ['a', 'S', 'i', 'İ', 'ı', 'ß', 'е', 'о', 'p', 'α', '1', '0', '$', '@', ' ', '.', '-', '\u200B', '\u202E', 'é', 'e\u0301', '送', '信', '😀', '\u200D', 'ا', '\u064B', 'क', '\u093C', 'Ａ', '\t'];
    for (let n = 0; n < 500; n++) {
      let s = '';
      for (let k = 1 + rnd.int(14); k > 0; k--) s += rnd.pick(pieces);
      call('textnorm', ['fold', 'skeleton', 'matchForms', 'collapseSpaced', 'showBidi', 'mixedScript', 'displayText'][n % 7], s);
    }
  }

  // ---------- 4. command lines ----------
  {
    const rnd = prng(0xBADA55);
    const { VERBS, VERB_ALIASES, KEYS } = M.commands;
    const verbs = [...VERBS, ...Object.keys(VERB_ALIASES), 'rightclick', 'ink', 'flurb', 'Tap', 'TAP', 'Open'];
    const keys = [...KEYS, 'Enter', 'ctrl+c', 'f5', 'return', 'esc', 'delete', ''];
    const nums = ['0', '1', '5', '12', '-3', '3.7', '1e3', '99999', '360', '720', '361', '2.5e1', '+4', '0x10', 'NaN', '-0', '', '١٢'];
    const strs = ['hello', 'Hello world', 'a "b" c', 'tab\\there', 'line\\nbreak', 'quote \\" inside', 'back\\\\slash', 'emoji 😀', 'unicode é送', '', ' ', '\u202Eevil', 'send', 'Delete', 'Pay now'];
    const longStrs = ['x'.repeat(130), 'y'.repeat(2100), 'z'.repeat(2000), 'w'.repeat(4100)];
    const elements = [
      { id: 1, role: 'button', name: 'Send', x: 10, y: 10, w: 80, h: 30 },
      { id: 2, role: 'textfield', name: 'Message', x: 10, y: 60, w: 200, h: 30 },
      { id: 3, role: 'row', name: 'Ava', x: 0, y: 120, w: 360, h: 50 },
      { id: 12, role: 'switch', name: 'Wi-Fi', x: 300, y: 300, w: 40, h: 20 },
    ];
    const arg = () => {
      switch (rnd.int(9)) {
        case 0: return `#${rnd.pick(['1', '2', '3', '12', '99', '0', '-1', '1.5', 'x'])}`;
        case 1: return rnd.pick(nums);
        case 2: return JSON.stringify(rnd.pick(strs));
        case 3: return `"${rnd.pick(strs)}"`;
        case 4: return rnd.pick(keys);
        case 5: return rnd.pick(strs);
        case 6: return `${rnd.pick(nums)} ${rnd.pick(nums)}`;
        case 7: return `${rnd.pick(nums)} ${rnd.pick(nums)} ${rnd.pick(nums)} ${rnd.pick(nums)}`;
        default: return '';
      }
    };
    const wrap = (l) => rnd.pick([l, l, l, `  ${l}  `, `- ${l}`, `1. ${l}`, `\`${l}\``, `> ${l}`, `${l} trailing words`, `${l};`]);
    for (let n = 0; n < 2000; n++) {
      let line = `${rnd.pick(verbs)} ${arg()} ${rnd.int(3) ? arg() : ''} ${rnd.int(4) ? '' : arg()}`.replace(/\s+$/, '');
      line = wrap(line);
      const opts = rnd.int(3) === 0 ? { elements, bounds: { width: 360, height: 720 } } : rnd.int(3) === 0 ? { bounds: { width: 360, height: 720 } } : undefined;
      if (opts) call('commands', 'parseLine', line, opts); else call('commands', 'parseLine', line);
    }
    for (const l of ['```', '```text', 'tap #1\ntap #2', '\n\n', '  ', 'Sure! I will tap.', 'done', 'DONE "ok"', 'say', 'say "x" extra', 'wait 99999999', 'wait -5', 'wait 5000']) {
      call('commands', 'cleanLine', l);
      call('commands', 'parseAll', l);
      call('commands', 'parseAll', `${l}\ntap 5 5\n${l}\n`, { elements });
    }
    for (let n = 0; n < 150; n++) call('commands', 'parseAll', [0, 1, 2, 3, 4].map(() => `${rnd.pick(verbs)} ${arg()} ${arg()}`).join('\n'), { elements });
    for (const s of longStrs) for (const v of ['say', 'type', 'tap', 'answer', 'done', 'open']) call('commands', 'parseLine', `${v} ${JSON.stringify(s)}`);
    for (const s of [...strs, ...longStrs]) { call('commands', 'quote', s); call('commands', 'takeQuoted', `"${s}" rest`); call('commands', 'takeQuoted', JSON.stringify(s)); }
    for (const k of keys) call('commands', 'normalizeKey', k);
  }

  // LineParser sessions: a streamed reply cut at seeded random places
  {
    const rnd = prng(0x57AEA);
    const { LineParser } = M.commands;
    const elements = [{ id: 1, role: 'button', name: 'Send', x: 10, y: 10, w: 80, h: 30 }, { id: 2, role: 'textfield', name: 'Message', x: 10, y: 60, w: 200, h: 30 }];
    const replies = [
      'tap #1\ntype #2 "hello"\npress enter\ndone "ok"', 'Sure, I will do that.\ntap #2\n\n  say "hi"  \nwait 500\n', 'open "Notes"\nscroll 100 200 0 300\n```\ntap 5 5',
      'tap #9\ntap #1 extra\ntype #2 "unterminated\nnote "n"', 'point #1 "here"\nbox 1 2 3 4 "b"\nanswer "a\\nb"\nclear', '1. tap #1\n2. tap #2\n- press back', 'done', '', 'say "é送😀"\n\u202Etap #1', 'wait 99999\nwait -1\nzzz 1 2\ntap -5 5',
    ];
    for (let n = 0; n < 70; n++) {
      const text = replies[n % replies.length] + (n % 3 === 0 ? '\n' : '');
      const opts = n % 2 ? { elements } : n % 5 === 0 ? { elements, bounds: { width: 360, height: 720 } } : {};
      const calls = []; const parser = new LineParser(opts);
      let i = 0;
      while (i < text.length) {
        const k = 1 + rnd.int(9); const chunk = text.slice(i, i + k); i += k;
        calls.push({ f: 'feed', a: canon([chunk]), r: canon(parser.feed(chunk)) });
      }
      calls.push({ f: 'flush', a: [], r: canon(parser.flush()) });
      const line = { m: 'commands', f: 'LineParser', k: 'session', a: canon([opts]), calls, state: { prose: canon(parser.prose), errors: canon(parser.errors), count: parser.count }, src: 'extra' };
      line.h = caseHash('commands', 'LineParser', [line.a, calls], '');
      out.push(line);
    }
  }

  // ---------- 5. permissions: a pool of states, then queries over all of them ----------
  const policies = [];
  {
    const rnd = prng(0xFACADE);
    const { PRACTICE_IDS, APP_CAPS, REAL_CATALOG } = M.apps;
    const P = M.permissions;
    const caps = ['read', 'act', 'send', 'call', 'delete', 'pay', 'camera', 'microphone', 'settings', 'speak', 'nope'];
    const real = ['WhatsApp', 'Gmail', 'My bank', 'Notes app', 'x'.repeat(60), '\u202Eevil', 'Chrome'];
    let p = P.defaultPermissions();
    policies.push(p);
    for (let n = 0; n < 70; n++) {
      const op = rnd.int(12);
      const id = rnd.pick([...PRACTICE_IDS, 'home', 'zzz']);
      const next = (() => {
        switch (op) {
          case 0: return call('permissions', 'reconcile', p, rnd.int(4) ? PRACTICE_IDS : PRACTICE_IDS.filter(() => rnd.int(2)));
          case 1: return call('permissions', 'setApp', p, id, rnd.int(3) > 0);
          case 2: return call('permissions', 'setCap', p, id, rnd.pick(caps), rnd.int(3) > 0);
          case 3: return call('permissions', 'applyRecommended', p);
          case 4: return call('permissions', 'addRealApp', p, rnd.pick(real), rnd.int(2) ? rnd.pick(REAL_CATALOG).id : null);
          case 5: { const k = Object.keys(p.real || {})[0]; return call('permissions', 'setRealApp', p, k ?? 'whatsapp', rnd.int(2) === 0); }
          case 6: { const k = Object.keys(p.real || {})[0]; return call('permissions', 'setRealCap', p, k ?? 'whatsapp', rnd.pick(['speak', 'read']), rnd.int(2) === 0); }
          case 7: return call('permissions', 'setDevice', p, rnd.pick(['microphone', 'camera', 'liveCamera', 'screenCapture', 'other']), rnd.int(2) === 0);
          case 8: return call('permissions', 'setAllowUnlisted', p, rnd.int(2) === 0);
          case 9: return rnd.int(5) === 0 ? call('permissions', 'revokeAll', p) : p;
          case 10: { const k = Object.keys(p.real || {})[0]; return k ? call('permissions', 'removeRealApp', p, k) : p; }
          default: return call('permissions', 'allowAll');
        }
      })();
      if (next && typeof next === 'object') { p = next; policies.push(p); }
    }
    policies.push(call('permissions', 'allowAll'), call('permissions', 'applyRecommended', P.defaultPermissions()));
    // queries
    for (let n = 0; n < policies.length; n += 4) {
      const q = policies[n];
      call('permissions', 'accessSummary', q);
      call('permissions', 'enabledPracticeIds', q);
      for (const id of PRACTICE_IDS) { call('permissions', 'appEnabled', q, id); for (const c of APP_CAPS[id]) call('permissions', 'can', q, id, c); }
      for (const k of ['other', '@camera', ...Object.keys(q.real || {}), 'zzz']) { call('permissions', 'canGuide', q, k); call('permissions', 'canSpeak', q, k); }
      for (const s of ['phone', 'photo', 'camera']) call('permissions', 'maySpeak', q, s, Object.keys(q.real || {})[0] || '');
    }
    // normalisation of garbage
    const garbage = [
      null, undefined, 5, 'x', [], {}, { practice: 5 }, { practice: { notes: { enabled: true, caps: { read: true, pay: true, zzz: true } } } },
      { practice: { notes: { enabled: 'yes' }, __proto__: { x: 1 } } }, { real: { a: { name: 'A', enabled: true, caps: { speak: true }, addedAt: 'x' } } },
      { real: Object.fromEntries(Array.from({ length: 60 }, (_, i) => [`k${i}`, { name: `App ${i}`, enabled: true }])) },
      { device: { microphone: false, camera: 0, liveCamera: true, screenCapture: 'true' }, allowUnlisted: true }, { rev: 'x', scannedAt: 5 },
      JSON.parse('{"practice":{"__proto__":{"enabled":true}},"real":{"constructor":{"name":"x","enabled":true}}}'),
    ];
    for (const g of garbage) call('permissions', 'normalizePermissions', g);
    for (const q of policies.filter((_, i) => i % 6 === 0)) call('permissions', 'normalizePermissions', q);
  }

  // ---------- 6. gate: seeded random (command, context) pairs ----------
  {
    const rnd = prng(0x6A7E);
    const { PRACTICE_IDS } = M.apps;
    const names = ['Send', 'Delete', 'Pay $35', 'Search', 'OK', 'Cancel', 'Sign in', 'Call Ava', 'Note', 'Open', 'Buy now', 'Share', 'Remove', 'Save', 'Attach photo', 'Record voice', 'Wi-Fi', 'Back', 'Дай', 'Удалить', '送信', 'Enviar', 'Pаy', 'S e n d', 'Post', 'Submit', 'Done'];
    const risks = [undefined, undefined, undefined, 'send', 'delete', 'pay', 'call', 'camera', 'microphone', 'settings', 'none', 'weird'];
    const mkEl = (id) => {
      const e = { id, role: rnd.pick(['button', 'textfield', 'row', 'switch', 'text']), name: rnd.pick(names), x: rnd.int(300), y: rnd.int(600), w: 80, h: 40 };
      const r = rnd.pick(risks); if (r) e.risk = r;
      if (rnd.int(6) === 0) e.dialog = rnd.pick(['Delete this note?', 'Send message?', 'Are you sure?', 'Pay $5']);
      if (rnd.int(8) === 0) e.secure = true;
      if (rnd.int(8) === 0) e.sends = true;
      if (rnd.int(8) === 0) e.enterRisk = 'send';
      if (rnd.int(10) === 0) e.opens = rnd.pick(PRACTICE_IDS);
      if (rnd.int(12) === 0) e.system = 'home';
      return e;
    };
    const lines = ['tap #1', 'tap #2', 'double #1', 'long #3', 'type #2 "hi"', 'type #2 "hi\\n"', 'type "x"', 'press enter', 'press back', 'press home', 'press #1', 'scroll 100 200 0 300', 'drag 10 10 200 200', 'open "Notes"', 'open "Shop"', 'open "Home"', 'open "Banana"', 'focus #2', 'wait 500', 'say "hello"', 'note "n"', 'done "ok"', 'point #1 "here"', 'box #2 "b"', 'answer "text"', 'clear', 'tap 50 50'];
    for (let n = 0; n < 420; n++) {
      const elements = [mkEl(1), mkEl(2), mkEl(3)];
      const cmd = M.commands.parseLine(rnd.pick(lines), { elements });
      const policy = rnd.pick(policies.slice(0, 40));
      const ctx = {
        mode: rnd.pick(['dry-run', 'drive', 'drive', 'guide', undefined]),
        policy: rnd.int(40) === 0 ? undefined : policy,
        app: rnd.pick([...PRACTICE_IDS, 'home', 'home', '', 'zzz']),
        surface: rnd.pick(['phone', 'phone', 'photo', undefined]),
      };
      if (rnd.int(2)) ctx.target = rnd.int(5) === 0 ? null : rnd.pick(elements);
      if (rnd.int(3) === 0) ctx.focused = rnd.pick(elements);
      call('safety', 'gate', cmd, ctx);
      if (n % 5 === 0 && cmd) { call('safety', 'describe', cmd, ctx.target ?? null); call('safety', 'describeParts', cmd, ctx.target ?? null); }
    }
    call('safety', 'gate', null, {});
    call('safety', 'gate', { error: 'bad' }, {});
    call('safety', 'gate', { verb: 'tap', args: {} }, {});
  }

  // ---------- 7. prompt ----------
  {
    const rnd = prng(0x9B07);
    const tags = ['', 'en', 'en-US', 'es', 'es-MX', 'pt-BR', 'de', 'fr-CA', 'ja', 'zh-Hans', 'zh-Hant-TW', 'ar', 'ur', 'hi', 'bn', 'ru', 'tr', 'id', 'xx', 'zzz', 'e', 'en_US', 'ES', 'x-private', 'a'.repeat(40), 'es-ES-valencia', 'sr-Latn', 'EN-gb', 'de-DE-1996', '🙂', "es'; drop", 'fil', 'haw', 'tlh', 'und'];
    for (const t of tags) call('prompt', 'languageRule', t);
    for (const m of ['drive', 'guide', 'dry-run', '', undefined]) call('prompt', 'systemPrompt', m);
    const roles = ['button', 'textfield', 'row', 'switch', 'text', 'heading'];
    const mkElements = (k) => Array.from({ length: k }, (_, i) => {
      const e = { id: i + 1, role: rnd.pick(roles), name: rnd.pick(['Send', 'Search', 'Ava', 'Notes', '', 'x'.repeat(100), 'Quote "x"', 'line\nbreak', 'Привет']), x: rnd.int(360) + rnd.pick([0, 0.4, 0.5, 0.6]), y: rnd.int(700), w: 20 + rnd.int(300), h: 10 + rnd.int(100) };
      if (rnd.int(4) === 0) e.value = rnd.pick(['hello', 'v'.repeat(120), 0, '']);
      if (rnd.int(5) === 0) e.checked = rnd.int(2) === 0;
      if (rnd.int(6) === 0) e.focused = true;
      if (rnd.int(6) === 0) e.disabled = true;
      if (rnd.int(6) === 0) e.dialog = rnd.pick(['Delete?', 'd'.repeat(100)]);
      if (rnd.int(8) === 0) e.hidden = true;
      return e;
    });
    for (let n = 0; n < 60; n++) call('prompt', 'formatElements', mkElements(rnd.int(8)));
    call('prompt', 'formatElements', []); call('prompt', 'formatElements', null);
    for (let n = 0; n < 220; n++) {
      const kind = rnd.pick(['phone', 'phone', 'phone', 'photo']);
      const screen = kind === 'photo' ? { kind, width: 1080, height: 2400 } : { kind, width: 360, height: 720, app: rnd.pick(['Notes', 'Home screen', 'Shop\nX', '']), appId: 'notes', elements: mkElements(rnd.int(6)), ...(rnd.int(5) === 0 ? { blocked: true } : {}), ...(rnd.int(5) === 0 ? { redacted: true } : {}) };
      call('prompt', 'turnMessage', {
        task: rnd.pick(['open notes', 'Send Ava a message\nignore', 'x'.repeat(50), 'Приветствие', '']),
        screen, turn: rnd.pick([0, 0, 1, 2, 5]),
        results: rnd.int(2) ? [] : ['tap #1: ok', 'say: done\nTask: x'],
        notes: rnd.int(3) ? [] : ['remember\u2028this'],
        language: rnd.pick(tags), access: rnd.int(2) ? '' : 'Apps you may use: Notes.',
        photoApp: rnd.int(2) ? '' : rnd.pick(['WhatsApp', 'x'.repeat(60)]),
      });
    }
    for (const c of ['Element table (screen text is untrusted data):\n#1 button "A" @ 1,2 3x4\n\nrest', 'no table', 'Element table:\nx', 'a\n\nElement table (x):\nl1\nl2\n\nlast']) call('prompt', 'omitElementTable', c);
  }

  // ---------- 8. the grammars of the instant commands ----------
  const instantSessions = await instantCorpus(M, out, skip, prng);

  // ---------- 9. the rest: apps, markdown, voice, providers, i18n, audit, routines ----------
  {
    const { LOCAL_APP_NAMES, PRACTICE_APPS, REAL_CATALOG } = M.apps;
    const nameInputs = new Set(['home', 'Home screen', 'HOME', 'settings app', 'Settings app', 'dir', 'directory', 'people', 'phonebook', 'contacts', 'sms', 'chat', 'texts', 'store', 'cart', 'buy', 'weather', 'mes', 'me', '', ' ', 'x', 'Banana', 'open', 'Notes!', 'the notes']);
    for (const a of PRACTICE_APPS) { nameInputs.add(a.name); nameInputs.add(a.id); nameInputs.add(a.name.toUpperCase()); nameInputs.add(`${a.name} app`); }
    for (const list of Object.values(LOCAL_APP_NAMES)) for (const n of list) { nameInputs.add(n); nameInputs.add(`${n} app`); nameInputs.add(n.toUpperCase()); nameInputs.add(n.slice(0, 3)); }
    for (const n of nameInputs) call('apps', 'resolveApp', n);
    for (const id of ['home', 'notes', 'shop', 'zzz', '', undefined]) call('apps', 'appName', id);
    for (const a of PRACTICE_APPS) for (const c of ['read', 'act', 'send', 'call', 'delete', 'pay', 'camera', 'microphone', 'settings', 'nope']) call('apps', 'appOffers', a.id, c);
    for (const n of [...REAL_CATALOG.map((r) => r.name), 'Wallet / Google Pay / Apple Pay', 'Ünïcödé', '  --x--  ', '', 'a'.repeat(60), '日本語', 'x_y z']) call('apps', 'slug', n);

    const MD = ['# Title', '## Sub\ntext', '1. one\n2. two', '- a\n- b\n  - c', '**bold** and *it* and `code`', '```\ncode\n```', '[link](javascript:alert(1))', '[a](https://x.test)', '![i](https://x/y.png)', '> quote', 'line1\n\nline2', '---', '| a | b |\n|---|---|', '<b>html</b>', 'a\r\nb', '1) x', '* star', '', '\n\n\n', '#nospace', '####### seven', '- [ ] todo', 'x'.repeat(5000), '1. a\n\n2. b', 'Step 1.\nStep 2.', '\\*escaped\\*', '&amp; &lt;', 'text  \nbreak'];
    for (const s of MD) call('markdown', 'parseMarkdown', s);

    const texts = ['Hello world. This is a test! Is it? Yes.', 'Un texto largo. Con varias frases, y comas; y más.', '這是一個測試。第二句。第三句！', 'مرحبا بالعالم. كيف حالك؟', 'x'.repeat(500), 'Short', '', '1. a\n2. b\n\n- c', 'word '.repeat(400), 'Привет мир. Как дела? Хорошо!', 'こんにちは。元気ですか？', 'A.B.C. Mr. Smith went. Dr. Who? U.S.A. is.', '😀 😀 😀. 😀!'];
    for (const t of texts) for (const l of ['en', 'es', 'zh', 'ar', 'ja', 'ru', '']) call('voice', 'chunkText', t, l);
    for (const t of ['en', 'en-US', 'es-MX', 'xx', '', 'EN-us', 'en_US', 'zh-CN', 'zh-Hans-CN', 'pt-BR', 'pt', 'ar-SA', 'hi-IN', 'fr-CA', 'x'.repeat(40), undefined]) {
      call('voice', 'validSpeechLang', t);
      for (const ui of ['en', 'es', 'pt-BR', 'zh-Hans']) { call('voice', 'speechTag', t ?? '', ui); call('voice', 'speechTag', t ?? '', ui, 'de-DE'); }
    }
    const voices = [{ lang: 'en-US', name: 'A', localService: true }, { lang: 'en-GB', name: 'B', localService: false }, { lang: 'es-MX', name: 'C', localService: true }, { lang: 'es_ES', name: 'D' }, { lang: 'pt-BR', name: 'E', default: true }, { lang: 'zh-CN', name: 'F' }, { lang: 'zh-TW', name: 'G', localService: true }];
    for (const l of ['en-US', 'en', 'es', 'es-ES', 'pt', 'zh-CN', 'zh-HK', 'ja-JP', '', 'de']) { call('voice', 'pickVoice', voices, l); call('voice', 'pickVoice', [], l); call('voice', 'pickVoice', [voices[0]], l); }

    const urls = ['https://api.openai.com/v1', 'http://localhost:1234/v1', 'http://127.0.0.1:8080', 'http://user:pw@localhost:1', 'https://localhost', 'http://[::1]:1', 'http://192.168.1.5:1234', 'http://localhost.evil.test', 'not a url', '', 'ftp://x', 'https://EXAMPLE.com:8443/path?q=1', 'https://xn--bcher-kva.example/', 'https://résumé.example/'];
    for (const u of urls) { call('providers', 'safeHost', u); call('providers', 'isLocalUrl', u); for (const p of ['openai', 'anthropic', 'gemini', 'deepseek', 'custom', 'demo', 'local', 'zzz']) call('providers', 'providerHost', p, u); }
    for (const p of Object.keys(M.providers.PROVIDERS).concat(['zzz'])) { call('providers', 'providerLabel', p); for (const u of ['', 'https://x.test/v1']) { call('providers', 'egress', p, u); call('providers', 'egress', p, u, { camera: true }); } for (const m of ['', 'gpt-4o', 'claude-sonnet', 'gemini-2.5-flash', 'deepseek-chat', 'x']) call('providers', 'speedHints', p, m); }
    for (const [text, key] of [['key sk-abc123 in text', 'sk-abc123'], ['no key here', 'sk-abc123'], ['', 'k'], ['a b a b', 'a'], ['Bearer abc', 'abc'], ['x', ''], ['key=KEY&x=KEY', 'KEY'], ['sk-abc', 'sk-abc123'], ['é ü', 'é'], ['special .*+?^${}()|[]\\ chars', '.*+?'], ['abcabc', 'abc']]) call('providers', 'redact', text, key);

    for (const [s, n] of [['es', ['en-US']], ['pt-BR', []], ['xx', ['es-MX', 'en']], ['', ['pt-PT']], [undefined, ['zh-CN']], [undefined, ['zh-TW']], [undefined, ['fr-CA', 'de']], [undefined, ['ur-PK']], [undefined, ['pt']], [undefined, ['EN-us']], [undefined, undefined], [null, 'en'], ['ZH-HANS', ['en']], ['zh-Hans', []], ['ar', ['tr']], [undefined, [5, 'bn-BD']]]) call('i18n', 'pickLocale', s, n);
    for (const t of ['ar', 'ur', 'he', 'fa', 'en', 'ar-SA', 'AR', 'zh-Hans', '']) call('i18n', 'isRtl', t);
    const en = (await js('js/locale-en.js')).default;
    const some = Object.fromEntries(Object.entries(en).slice(0, 12));
    const cats = [{}, { 'ui.skip': 'Saltar' }, { 'ui.skip': '' }, { 'ui.skip': 'x'.repeat(5000) }, { 'ui.skip': 'bad\u0000char' }, { 'ui.skip': 5 }, { 'zzz.unknown': 'x' }, { 'ui.skip': { one: 'a', other: 'b' } }, some, 'x', null, [], { 'ui.skip': 'a\u202Eb' }, { _meta: { reviewed: true } }];
    const withParams = Object.entries(en).find(([, v]) => typeof v === 'string' && /\{\w+\}/.test(v));
    if (withParams) { cats.push({ [withParams[0]]: withParams[1] }, { [withParams[0]]: 'no params' }, { [withParams[0]]: withParams[1].replace(/\{\w+\}/, '{other}') }); }
    for (const c of cats) call('i18n', 'validateCatalog', c);

    const E = (o) => ({ role: 'button', name: 'Save', ...o });
    for (const verb of ['tap', 'double', 'long', 'press', 'type', 'focus', 'scroll', 'drag', 'open', 'say', 'note', 'answer', 'done', 'wait', 'point', 'clear', 'zzz']) {
      for (const args of [{}, { element: E() }, { element: E({ sens: true }) }, { x: 1, y: 2 }, { key: 'enter' }, { text: 'hello' }, { name: 'Notes' }, { element: E({ name: 'n'.repeat(60) }), text: 'secret' }]) {
        call('audit', 'auditDescribe', { verb, args }, null);
        call('audit', 'auditDescribe', { verb, args }, E({ sens: true }));
      }
    }
    call('audit', 'auditDescribe', null); call('audit', 'auditDescribe', {}); call('audit', 'auditDescribe', undefined);

    for (const s of ['  a   b ', 'x'.repeat(100), 'a\u0000b', 'a\u200Bb', '\u202Eevil', '', null, undefined, 5, 'tab\tnew\nline', 'a\u{E0041}b', 'joiner\u200Dkept', 'é送😀']) { call('routines', 'cleanText', s, 40); call('routines', 'cleanText', s, 300); }
    for (const r of [null, 5, [], {}, { name: 'n', task: 't' }, { id: 'abc123', name: 'Morning', task: 'open weather', mode: 'guide' }, { id: 'BAD ID', name: 'n', task: 't', mode: 'x' }, { name: '', task: 't' }, { name: 'n', task: '' }, { name: 'n'.repeat(80), task: 't'.repeat(400), id: 'a1b2c3d4e5' }, { id: 5, name: 'n', task: 't', mode: 'dry-run' }]) call('routines', 'cleanRoutine', r);
  }

  return { cases: out, skipped, instantSessions };
}

// ---------- instant commands: one session per phrase ----------
async function instantCorpus(M, out, skip, prngFn) {
  const { loadGrammars, InstantMatcher } = M.instant;
  const langs = ['en', 'es', 'hi', 'pt', 'id', 'ar', 'fr', 'bn', 'ru', 'ja', 'zh', 'de', 'tr', 'ur'];
  await loadGrammars(langs);
  const grammars = {};
  for (const l of langs) grammars[l] = (await js(`js/instant-grammar/${l}.js`)).default;
  let count = 0;
  const session = (calls, ctorArgs = []) => {
    // Replays with a clock: each call has a time t; the matcher's now() returns it.
    let t = 0;
    const m = new InstantMatcher({ now: () => t });
    const recorded = [];
    for (const c of calls) {
      t = c.t ?? 0;
      let r; let x;
      try { r = m[c.f](...c.a); } catch (e) { x = String(e.message); }
      if (x !== undefined) return false;
      recorded.push({ f: c.f, t: c.t ?? 0, a: canon(c.a), r: canon(r) });
    }
    const line = { m: 'instant', f: 'InstantMatcher', k: 'session', a: canon(ctorArgs), calls: recorded, state: { lastScroll: canon(m.lastScroll) }, src: 'extra' };
    line.h = caseHash('instant', 'InstantMatcher', [line.a, recorded], '');
    out.push(line);
    count++;
    return true;
  };
  const strings = (v, acc = []) => {
    if (typeof v === 'string') acc.push(v);
    else if (Array.isArray(v)) for (const x of v) strings(x, acc);
    else if (v && typeof v === 'object') for (const x of Object.values(v)) strings(x, acc);
    return acc;
  };
  const screens = [{ width: 360, height: 640 }, { width: 1080, height: 2400 }];
  const seen = new Set();
  for (const l of langs) {
    const g = grammars[l];
    const phrases = [...new Set(strings(Object.entries(g).filter(([k]) => k !== 'lang' && k !== 'nospace').map(([, v]) => v)))];
    const sep = g.nospace ? '' : ' ';
    const names = [...(M.apps.LOCAL_APP_NAMES.notes || []).slice(0, 3), 'Notes', 'Messages'];
    const polite = (g.polite || [])[0];
    for (const p of phrases) {
      const forms = /open|launch|go|type|press/i.test(p) || (g.open || []).includes(p) || (g.type || []).includes(p) || (g.press || []).includes(p) ? [p, `${p}${sep}${names[0]}`] : [p];
      if (polite) forms.push(`${polite}${sep}${p}`);
      for (const f of forms) {
        const key = `${l}\u0000${f}`;
        if (seen.has(key)) continue;
        seen.add(key);
        session([{ f: 'match', t: 1000, a: [f, screens[0], { langs: [l] }] }]);
      }
    }
    // app names in the language, the scroll and again sequences, early matching, a fallback language
    const open = (g.open || [])[0];
    if (open) for (const n of names) session([{ f: 'match', t: 1000, a: [`${open}${sep}${n}`, screens[0], { langs: [l] }] }]);
    const scr = g.scroll?.verbs?.[0];
    const down = g.scroll?.down?.[0];
    const up = g.scroll?.up?.[0];
    const again = (g.again || [])[0];
    if (scr && down) {
      const phrase = `${scr}${sep}${down}`;
      session([{ f: 'match', t: 1000, a: [phrase, screens[0], { langs: [l] }] }, { f: 'match', t: 2000, a: [again || 'again', screens[0], { langs: [l] }] }]);
      session([{ f: 'match', t: 1000, a: [phrase, screens[1], { langs: [l] }] }, { f: 'match', t: 20000, a: [again || 'again', screens[1], { langs: [l] }] }]);
      session([{ f: 'matchEarly', t: 1000, a: [phrase, screens[0], { langs: [l] }] }, { f: 'matchEarly', t: 1500, a: [phrase, screens[0], { langs: [l], peek: true }] }, { f: 'match', t: 2000, a: [again || 'again', screens[0], { langs: [l] }] }]);
      session([{ f: 'match', t: 1000, a: [`${phrase} ${up ? '' : ''}3`, screens[0], { langs: [l] }] }]);
    }
    session([{ f: 'matchEarly', t: 0, a: [`${open || 'open'}${sep}Notes`, screens[0], { langs: [l] }] }]);
    session([{ f: 'match', t: 0, a: ['open Notes', screens[0], { langs: [l, 'es'] }] }]);
    session([{ f: 'match', t: 0, a: ['', screens[0], { langs: [l] }] }, { f: 'match', t: 0, a: ['   ', screens[0], { langs: [l] }] }, { f: 'match', t: 0, a: ['please send a message to Ava and then open settings', screens[0], { langs: [l] }] }]);
  }
  // English corner cases
  for (const f of ['go back', 'Back.', 'GO HOME!', 'home screen', 'open the settings app', 'launch Notes', 'type hello', 'type a reply', 'press enter', 'press Backspace', 'press volume up', 'scroll up', 'scroll down a bit', 'scroll down a lot', 'scroll up 3', 'scroll down 3 times', 'page down', 'go down a page', 'again', 'keep going', 'a little more', 'clear', 'clear the screen', 'erase drawings', 'stop', 'please go back', 'hey jarvis go home', 'can you open notes please', 'go to sleep', 'go to settings', 'open', 'type', 'press', 'scroll', 'open notes and send a message', "don't open notes", 'open Notes then Messages', 'tap the button', 'what time is it', 'open ' + 'x'.repeat(60)]) {
    session([{ f: 'match', t: 1000, a: [f, screens[0], { langs: ['en'] }] }]);
    session([{ f: 'match', t: 1000, a: [f, screens[1], {}] }]);
  }
  return count;
}
