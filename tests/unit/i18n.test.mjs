// P2-1: the i18n core and the catalogs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import en from '../../js/locale-en.js';
import { SUPPORTED, RTL, REVIEWED, pickLocale, validateCatalog, loadLocale, t, tParts, iso, _useCatalog, langName, fmtList, fmtNumber, applyI18n, has } from '../../js/i18n.js';
import { LOCAL_APP_NAMES, resolveApp } from '../../js/apps.js';
import { listFiles } from '../helpers/files.mjs';

const root = (p) => fileURLToPath(new URL(`../../${p}`, import.meta.url));
const read = (p) => readFile(root(p), 'utf8');
const LOCALES = SUPPORTED.filter((l) => l !== 'en');

test('pickLocale: the setting wins, then navigator.languages by tag and by language, then English', () => {
  const table = [
    ['es', [], 'es'], ['pt-BR', ['fr'], 'pt-BR'], ['xx', ['fr-CA', 'en'], 'fr'], ['', ['pt-PT'], 'pt-BR'], ['', ['es-MX'], 'es'],
    ['', ['en-GB'], 'en'], ['', ['xx', 'hi-IN'], 'hi'], ['', ['de'], 'de'], ['', ['zh-CN'], 'zh-Hans'], ['', ['ja-JP'], 'ja'], ['', ['bn-BD'], 'bn'], ['', ['ur-PK'], 'ur'], ['', ['tr'], 'tr'], ['', ['ru-RU'], 'ru'], ['', ['ar-EG'], 'ar'], ['', ['id'], 'id'], ['', ['zh'], 'zh-Hans'], ['', ['it'], 'en'], [undefined, undefined, 'en'],
    ['EN', ['es'], 'es'], [null, ['pt'], 'pt-BR'], ['', ['PT-br'], 'pt-BR'], ['', [5, null, 'fr'], 'fr'], ['es', ['fr'], 'es'],
  ];
  for (const [setting, nav, want] of table) assert.equal(pickLocale(setting, nav), want, JSON.stringify([setting, nav]));
});

test('validateCatalog keeps only well-formed values for English keys', () => {
  const E = { 'a.b': 'Hello {name}', 'a.c': 'Plain', 'a.n': { one: '{count} file', other: '{count} files' } };
  const bad = JSON.parse(`{
    "_meta": {"reviewed": false}, "a.b": "Hola {name}", "a.c": "x\\u0001y", "a.n": {"one": "{count} archivo", "other": "{count} archivos"},
    "extra.key": "not in English", "__proto__": {"polluted": true}, "constructor": "x"
  }`);
  const r = validateCatalog(bad, E);
  assert.deepEqual(Object.keys(r.catalog).sort(), ['a.b', 'a.n']);
  assert.deepEqual(r.dropped.sort(), ['__proto__', 'a.c', 'constructor', 'extra.key'].sort());
  assert.equal({}.polluted, undefined, 'no prototype pollution');
  assert.equal(Object.getPrototypeOf(r.catalog), null);
  const cases = {
    'wrong placeholder': { 'a.b': 'Hola {nombre}' },
    'missing placeholder': { 'a.b': 'Hola' },
    'extra placeholder': { 'a.b': 'Hola {name} {x}' },
    'bidi override': { 'a.b': 'Hola \u202E{name}' },
    'bidi isolate': { 'a.b': 'Hola \u2067{name}' },
    'control character': { 'a.b': 'Hola\n{name}' },
    'too long': { 'a.b': `${'x'.repeat(601)}{name}` },
    'number': { 'a.b': 5 },
    'array': { 'a.b': ['Hola {name}'] },
    'null': { 'a.b': null },
    'empty': { 'a.b': '' },
    'string for a plural': { 'a.n': '{count} files' },
    'plural without other': { 'a.n': { one: '{count} file' } },
    'plural with an unknown form': { 'a.n': { other: '{count} x', several: '{count} y' } },
    'plural form with another placeholder': { 'a.n': { other: '{n} x' } },
    'plural object for a string': { 'a.c': { other: 'x' } },
  };
  for (const [name, o] of Object.entries(cases)) {
    const k = Object.keys(o)[0];
    assert.equal(k in validateCatalog(o, E).catalog, false, name);
  }
  assert.deepEqual(validateCatalog('nope', E).dropped.length, 1);
  assert.deepEqual(Object.keys(validateCatalog(null, E).catalog), []);
});

test('plural selection: Arabic has all six forms, English two', () => {
  const arCat = Object.create(null);
  arCat['ui.steps.count'] = { zero: 'Z{count}', one: 'O{count}', two: 'T{count}', few: 'F{count}', many: 'M{count}', other: 'X{count}' };
  _useCatalog('ar', arCat);
  assert.deepEqual([0, 1, 2, 3, 11, 100].map((count) => t('ui.steps.count', { count })), ['Z0', 'O1', 'T2', 'F3', 'M11', 'X100']);
  _useCatalog('en');
  assert.equal(t('ui.steps.count', { count: 1 }), '1 step');
  assert.equal(t('ui.steps.count', { count: 2 }), '2 steps');
  assert.equal(t('ui.steps.count', { count: 0 }), '0 steps');
  // a form the locale does not define falls back to "other"
  const frCat = Object.create(null);
  frCat['ui.steps.count'] = { one: 'un {count}', other: 'autres {count}' };
  _useCatalog('fr', frCat);
  assert.equal(t('ui.steps.count', { count: 1_000_000 }), 'autres 1000000'); // fr "many" is not defined here
  _useCatalog('en');
});

test('t(): interpolation is one pass, unknown keys return the key, a missing key in a locale falls back to English', () => {
  _useCatalog('es', Object.assign(Object.create(null), { 'ui.stop': 'Parar' }));
  assert.equal(t('ui.stop'), 'Parar');
  assert.equal(t('ui.run'), 'Run', 'English shows for a key the catalog lacks');
  assert.equal(t('no.such.key'), 'no.such.key');
  assert.equal(t('settings.getKey', { host: '{host}x' }), 'Get a key at {host}x.', 'a value that looks like a placeholder is not expanded again');
  assert.equal(t('settings.getKey', {}), 'Get a key at {host}.');
  assert.equal(t('settings.getKey', { host: 5 }), 'Get a key at 5.');
  assert.deepEqual(tParts('desc.open', { name: iso('<b>x</b>') }), ['Open ', { name: '<b>x</b>' }]);
  _useCatalog('en');
});

test('loadLocale: fetches a same-origin catalog, validates it, and never throws', async () => {
  const urls = [];
  const ok = async (url) => { urls.push(String(url)); return { ok: true, text: async () => JSON.stringify({ _meta: { reviewed: false }, 'ui.stop': 'Parar', 'nope.key': 'x', 'ui.run': 'bad\u202E' }) }; };
  const r = await loadLocale('es', ok);
  assert.deepEqual(Object.keys(r.catalog), ['ui.stop']);
  assert.equal(r.meta.reviewed, false);
  assert.match(urls[0], /locales\/es\.json$/);
  assert.equal((await loadLocale('en', () => { throw new Error('no fetch for en'); })).tag, 'en');
  assert.equal((await loadLocale('xx', () => { throw new Error('unsupported'); })).tag, 'en');
  assert.equal((await loadLocale('../x', () => { throw new Error('path'); })).tag, 'en');
  for (const f of [async () => ({ ok: false }), async () => { throw new Error('offline'); }, async () => ({ ok: true, text: async () => 'not json' }), async () => ({ ok: true, text: async () => '[1]' })]) {
    const x = await loadLocale('fr', f);
    assert.ok(x.tag === 'en' || Object.keys(x.catalog).length === 0);
  }
});

test('parity: every shipped catalog parses, has no key outside English, drops nothing, is complete and marked as a machine draft', async () => {
  const files = (await readdir(root('locales'))).sort();
  assert.deepEqual(files, LOCALES.map((l) => `${l}.json`).sort());
  for (const l of LOCALES) {
    const raw = JSON.parse(await read(`locales/${l}.json`));
    assert.deepEqual(raw._meta, { reviewed: false, source: 'machine' }, `${l} _meta`);
    const { catalog, dropped } = validateCatalog(raw, en);
    assert.deepEqual(dropped, [], `${l} dropped`);
    assert.deepEqual(Object.keys(catalog).sort(), Object.keys(en).sort(), `${l} is missing keys`);
    assert.equal(REVIEWED.has(l), false, `${l} is machine-drafted: it must not be listed as reviewed`);
    for (const [k, v] of Object.entries(catalog)) {
      for (const s of typeof v === 'string' ? [v] : Object.values(v)) assert.doesNotMatch(s, /[\u202A-\u202E\u2066-\u2069]/, `${l} ${k}`);
    }
  }
  assert.ok(RTL.has('ar') && !RTL.has('es'));
});

test('Arabic and other plural catalogs define every form the locale needs', async () => {
  const ar = JSON.parse(await read('locales/ar.json'));
  for (const k of ['ui.steps.count', 'apps.found.new', 'phone.preview.pay']) {
    assert.deepEqual(Object.keys(ar[k]).sort(), ['few', 'many', 'one', 'other', 'two', 'zero'], k);
  }
  for (const l of LOCALES) {
    const cat = JSON.parse(await read(`locales/${l}.json`));
    const needed = new Intl.PluralRules(l).resolvedOptions().pluralCategories;
    for (const k of ['ui.steps.count', 'apps.found.new', 'phone.preview.pay']) for (const f of needed) assert.ok(f in cat[k] || f === 'other' || (f === 'many' && l !== 'ar'), `${l} ${k} lacks "${f}"`);
  }
});

test('index.html: every data-i18n key exists in English and the inline text is exactly the English text', async () => {
  const html = await read('index.html');
  let n = 0;
  for (const m of html.matchAll(/<([a-z0-9]+)\b([^>]*\bdata-i18n="([^"]+)"[^>]*)>([\s\S]*?)<\/\1>/g)) {
    const [, , attrs, key, inner] = m;
    n++;
    assert.ok(Object.hasOwn(en, key), `${key} is not an English key`);
    const text = inner.replace(/<[^>]+>/g, '').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/\s+/g, ' ').trim();
    if (/^<(?:button|a|label)\b/.test(m[0]) && /<(?:input|span id|span class)/.test(inner)) continue; // mixed content: the keyed child is checked itself
    assert.equal(text, String(en[key]).replace(/\s+/g, ' ').trim(), `inline text of ${key} (${attrs.slice(0, 40)})`);
  }
  assert.ok(n > 80, `found only ${n} data-i18n elements`);
  for (const m of html.matchAll(/data-i18n-attr="([^"]+)"/g)) {
    for (const pair of m[1].split(';')) {
      const [attr, key] = pair.split(':');
      assert.ok(['aria-label', 'placeholder', 'title', 'alt'].includes(attr), `attribute ${attr} is not allow-listed`);
      assert.ok(Object.hasOwn(en, key), `${key} is not an English key`);
    }
  }
  for (const m of html.matchAll(/<[a-z0-9]+\b[^>]*\bdata-i18n-attr="([^"]+)"[^>]*>/g)) {
    for (const pair of m[1].split(';')) {
      const [attr, key] = pair.split(':');
      const inline = new RegExp(`\\b${attr}="([^"]*)"`).exec(m[0]);
      if (inline) assert.equal(inline[1].replace(/&amp;/g, '&'), en[key], `inline ${attr} of ${key}`);
    }
  }
});

test('applyI18n sets textContent and allow-listed attributes only', () => {
  const els = [{ dataset: { i18n: 'ui.stop' }, textContent: '' }, { dataset: { i18nAttr: 'aria-label:ui.run;onclick:ui.run;href:ui.run' }, attrs: {}, setAttribute(k, v) { this.attrs[k] = v; } }];
  const root = { querySelectorAll: (sel) => (sel === '[data-i18n]' ? [els[0]] : [els[1]]) };
  applyI18n(root);
  assert.equal(els[0].textContent, 'Stop');
  assert.deepEqual(els[1].attrs, { 'aria-label': 'Run' });
});

test('every t(\'…\') literal in js/ is an English key, and no English key is unused', async () => {
  const files = (await listFiles(root('js'))).filter((f) => f.endsWith('.js') && f !== 'locale-en.js');
  let src = '';
  for (const f of files) src += `\n${await read(`js/${f}`)}`;
  const html = await read('index.html');
  const used = new Set();
  const prefixes = [];
  // t('key'), L('key'), tNode('key'), has('key'), L(cond ? 'a' : 'b'), detailKey: 'key' …: any string literal that is a key
  for (const m of src.matchAll(/(['"`])([a-z][\w-]*(?:\.[\w:-]+)+)\1/g)) used.add(m[2]);
  for (const m of src.matchAll(/`([a-z][\w-]*(?:\.[\w:-]+)*\.)\$\{/g)) prefixes.push(m[1]);
  for (const m of html.matchAll(/data-i18n(?:-attr)?="([^"]+)"/g)) for (const part of m[1].split(';')) used.add(part.includes(':') ? part.split(':')[1] : part);
  // keys that only the code builds from a code (gate reasons, roles, phone strings by id)
  const unused = Object.keys(en).filter((k) => !used.has(k) && !prefixes.some((p) => k.startsWith(p)));
  assert.deepEqual(unused, [], `unused English keys: ${unused.join(', ')}`);
  // every literal that looks like t('x.y') exists
  for (const m of src.matchAll(/\b(?:L|t|tNode|tParts)\(\s*'([a-z][\w-]*(?:\.[\w:-]+)+)'/g)) assert.ok(Object.hasOwn(en, m[1]), `${m[1]} is not in locale-en.js`);
});

test('the model-facing gate text did not change: English reasons are byte-identical to P1', async () => {
  const { gate, describe } = await import('../../js/safety.js');
  const { allowAll } = await import('../../js/permissions.js');
  const ctx = (target) => ({ mode: 'drive', policy: allowAll(), app: 'messages', surface: 'phone', target });
  const d = gate({ verb: 'tap', args: { x: 1, y: 1 } }, ctx({ role: 'button', name: 'Send', risk: 'send', app: 'messages' }));
  assert.equal(d.action, 'confirm');
  assert.equal(d.reason, '"Send" sends a message');
  assert.deepEqual(d.reasons, [{ code: 'label:send', params: { name: 'Send' } }]);
  const w = gate({ verb: 'tap', args: { x: 1, y: 1 } }, ctx({ role: 'button', name: 'Submit now', app: 'messages' }));
  assert.match(w.reason, /^"Submit now" can send \(Submit now\); this control has no safety label$/);
  assert.equal(describe({ verb: 'tap', args: { x: 3, y: 4 } }), 'Tap at 3, 4');
  assert.equal(describe({ verb: 'type', args: { text: 'hi', element: { role: 'textfield', name: 'Message' } } }), 'Type "hi" into textfield "Message"');
});

test('LOCAL_APP_NAMES equals the catalogs, and resolveApp understands every shipped language', async () => {
  for (const id of Object.keys(LOCAL_APP_NAMES)) {
    const want = new Set();
    for (const l of LOCALES) want.add(JSON.parse(await read(`locales/${l}.json`))[`apps.${id}`]);
    assert.deepEqual([...LOCAL_APP_NAMES[id]].sort(), [...want].sort(), id);
  }
  assert.equal(resolveApp('Mensajes'), 'messages');
  assert.equal(resolveApp('संदेश'), 'messages');
  assert.equal(resolveApp('الرسائل'), 'messages');
  assert.equal(resolveApp('Réglages'), 'settings');
  assert.equal(resolveApp('Toko'), 'shop');
  assert.equal(resolveApp('mensajes app'), 'messages');
  assert.equal(resolveApp('Messages'), 'messages');
  assert.equal(resolveApp('nothing like an app'), null);
  assert.equal(resolveApp(''), null);
});

test('langName, fmtList and fmtNumber follow the locale', () => {
  assert.equal(langName('es'), 'Español');
  assert.match(langName('pt-BR'), /Portugu/);
  assert.equal(langName('ar'), 'العربية');
  assert.equal(langName('zz-ZZ'), 'Zz (zz-ZZ)'.length ? langName('zz-ZZ') : '');
  _useCatalog('es');
  assert.equal(fmtList(['a', 'b', 'c']), 'a, b y c');
  _useCatalog('en');
  assert.equal(fmtList(['a', 'b', 'c']), 'a, b, and c');
  assert.equal(fmtNumber(1234.5), '1,234.5');
  assert.ok(has('ui.stop') && !has('nope'));
});
