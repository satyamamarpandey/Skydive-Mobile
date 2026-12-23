#!/usr/bin/env node
// Exports the data of the PWA to shared/data (docs/NATIVE-APPS-SPEC.md N3, 1.1, 2.3).
//
//   node scripts/native/export-shared.mjs            write shared/data
//   node scripts/native/export-shared.mjs --check    compare with what is committed; exit 1 on any difference
//
// Nothing here is hand-ported: risk words, back-out words, confusables, instant grammars, catalogs, prompts, the
// practice-app registry and the Unicode range tables all come from js/ and locales/. The output is deterministic
// (sorted keys, fixed formatting, no times). Hand-kept files in shared/data (sensitive-packages.json,
// sensitive-screens-ios.json, native-locales/) are never touched.

import { readFile, writeFile, mkdir, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { expandFragment } from './lib/risk-expand.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const OUT = path.join(ROOT, 'shared/data');
const js = (rel) => import(pathToFileURL(path.join(ROOT, rel)).href);

// ---------- formatting ----------
// Objects and arrays are written one entry per line down to `depth`; deeper levels are compact.
function fmt(v, depth, indent = '') {
  if (depth <= 0 || v === null || typeof v !== 'object') return JSON.stringify(v);
  const inner = `${indent}  `;
  if (Array.isArray(v)) {
    if (!v.length) return '[]';
    return `[\n${v.map((x) => inner + fmt(x, depth - 1, inner)).join(',\n')}\n${indent}]`;
  }
  const keys = Object.keys(v);
  if (!keys.length) return '{}';
  return `{\n${keys.map((k) => `${inner}${JSON.stringify(k)}: ${fmt(v[k], depth - 1, inner)}`).join(',\n')}\n${indent}}`;
}
const file = (v, depth = 2) => `${fmt(v, depth)}\n`;

function sortedObject(o) {
  return Object.fromEntries(Object.keys(o).sort().map((k) => [k, o[k]]));
}

// ---------- unicode-sets.json ----------
// Every class the JS code uses, as sorted [first, last] code point ranges, computed by testing every code point.
const CLASSES = {
  L: /^\p{L}$/u,
  M: /^\p{M}$/u,
  N: /^\p{N}$/u,
  Nd: /^\p{Nd}$/u,
  Cc: /^\p{Cc}$/u,
  Cf: /^\p{Cf}$/u,
  Co: /^\p{Co}$/u,
  Zl: /^\p{Zl}$/u,
  Zp: /^\p{Zp}$/u,
  Script_Latin: /^\p{Script=Latin}$/u,
  Script_Greek: /^\p{Script=Greek}$/u,
  Script_Cyrillic: /^\p{Script=Cyrillic}$/u,
  Script_Han: /^\p{Script=Han}$/u,
  Script_Hiragana: /^\p{Script=Hiragana}$/u,
  Script_Katakana: /^\p{Script=Katakana}$/u,
  Script_Hangul: /^\p{Script=Hangul}$/u,
  Extended_Pictographic: /^\p{Extended_Pictographic}$/u,
  // JavaScript's \s (white space and line terminators): the ports must not use the platform's own \s.
  JS_s: /^\s$/u,
};

function unicodeSets() {
  const classes = {};
  for (const [name, rx] of Object.entries(CLASSES)) {
    const ranges = [];
    let start = -1;
    for (let cp = 0; cp <= 0x10FFFF + 1; cp++) {
      const hit = cp <= 0x10FFFF && !(cp >= 0xD800 && cp <= 0xDFFF) && rx.test(String.fromCodePoint(cp));
      if (hit && start < 0) start = cp;
      if (!hit && start >= 0) { ranges.push([start, cp - 1]); start = -1; }
    }
    classes[name] = ranges;
  }
  return {
    note: 'Code point ranges (inclusive) computed by Node for every class the JS code uses. The Kotlin and Swift ports implement these classes as a binary search over the ranges; they never use the platform property tables (docs/NATIVE-APPS-SPEC.md 2.3 rule 1).',
    unicode: process.versions.unicode,
    classes,
  };
}

// ---------- the exports ----------
export async function buildShared() {
  const files = new Map();
  const report = { unexpressedFragments: [] };

  // risk words
  const { RISK_WORDS, BACK_WORDS, NO_SPACE } = await js('js/risk-words.js');
  const categories = Object.keys(RISK_WORDS); // the order is the match order of safety.js
  const words = {};
  for (const cat of categories) {
    words[cat] = {};
    for (const [lang, v] of Object.entries(RISK_WORDS[cat])) {
      if (typeof v === 'string') {
        const { words: w, fragments } = expandFragment(v);
        words[cat][lang] = { words: w, fragments };
        for (const f of fragments) report.unexpressedFragments.push({ category: cat, lang, fragment: f });
      } else {
        words[cat][lang] = { words: [...v], fragments: [] };
      }
    }
  }
  files.set('risk-words.json', file({
    note: 'Every word is stored folded (textnorm fold). A space in a word matches a run of white space. English words were expanded from the regex fragments of js/risk-words.js; "fragments" holds the alternatives that could not be expanded (JS regex source, matched case-insensitively on a folded form, bounded by non-letters).',
    categories,
    noSpace: [...NO_SPACE].sort(),
    words,
  }, 4));
  files.set('back-words.json', file({
    note: 'Names of a control that only backs out: exact match on the folded name. The English rule lives in safety.js as code and is described in englishPattern for reference.',
    englishPattern: '^(cancel|no|not now|don[\'’]?t\\b.*|keep\\b.*|close|back|dismiss|never mind)$ (case-insensitive); leading words: cancel|not now|never mind|don\'t|dismiss|close|keep|back|no',
    words: BACK_WORDS,
  }, 2));

  // confusables
  const { CONFUSABLES } = await js('js/confusables.js');
  files.set('confusables.json', file({
    note: 'Letters that look like ASCII Latin (js/confusables.js). Sources are lower case; targets are ASCII. Digits and signs are applied by skeleton() only inside a token that also has a letter.',
    pairs: [...CONFUSABLES].map(([k, v]) => [k, v]),
  }, 2));

  files.set('unicode-sets.json', file(unicodeSets(), 2));

  // instant grammars
  const { SUPPORTED } = await js('js/i18n.js');
  const grammarFiles = (await readdir(path.join(ROOT, 'js/instant-grammar'))).filter((f) => f.endsWith('.js')).sort();
  for (const f of grammarFiles) {
    const g = (await js(`js/instant-grammar/${f}`)).default;
    const round = JSON.parse(JSON.stringify(g));
    if (JSON.stringify(round) !== JSON.stringify(g)) throw new Error(`instant-grammar/${f} is not plain JSON data`);
    files.set(`instant-grammar/${f.replace(/\.js$/, '.json')}`, file(g, 2));
  }
  const langs = grammarFiles.map((f) => f.replace(/\.js$/, ''));
  if (langs.length !== 14) throw new Error(`expected 14 instant grammars, found ${langs.length}`);

  // stream grammars (docs/REALTIME-VOICE-SPEC.md 4.1): the word lists of the streaming layer, one per instant grammar
  const streamFiles = (await readdir(path.join(ROOT, 'js/stream-grammar'))).filter((f) => f.endsWith('.js')).sort();
  for (const f of streamFiles) {
    const g = (await js(`js/stream-grammar/${f}`)).default;
    if (JSON.stringify(JSON.parse(JSON.stringify(g))) !== JSON.stringify(g)) throw new Error(`stream-grammar/${f} is not plain JSON data`);
    files.set(`stream-grammar/${f.replace(/\.js$/, '.json')}`, file(g, 2));
  }
  if (JSON.stringify(streamFiles.map((f) => f.replace(/\.js$/, ''))) !== JSON.stringify(langs)) throw new Error(`stream grammars ${streamFiles} do not match the instant grammars ${langs}`);

  // locales: en from js/locale-en.js, the rest copied (parsed and rewritten in the same format)
  const en = (await js('js/locale-en.js')).default;
  files.set('locales/en.json', file(en, 1));
  const localeFiles = (await readdir(path.join(ROOT, 'locales'))).filter((f) => f.endsWith('.json')).sort();
  for (const f of localeFiles) {
    files.set(`locales/${f}`, file(JSON.parse(await readFile(path.join(ROOT, 'locales', f), 'utf8')), 1));
  }
  const tags = SUPPORTED.slice().sort();
  const have = ['en', ...localeFiles.map((f) => f.replace(/\.json$/, ''))].sort();
  if (JSON.stringify(tags) !== JSON.stringify(have)) throw new Error(`locales ${have} do not match i18n SUPPORTED ${tags}`);

  // prompts
  const { systemPrompt, languageRule } = await js('js/prompt.js');
  files.set('prompts.json', file({
    note: 'The two planner prompts of js/prompt.js. The per-turn message is code (prompt.turnMessage) and is checked by the golden files.',
    act: systemPrompt('drive'),
    guide: systemPrompt('guide'),
    languageRuleExamples: Object.fromEntries(['es', 'de', 'ar', 'zh-Hans', 'pt-BR'].map((t) => [t, languageRule(t)])),
  }, 2));

  // the practice-app registry (used by the parity tests only)
  const apps = await js('js/apps.js');
  files.set('practice-apps.json', file({
    note: 'The PWA registry. Used only by the parity tests (PracticeRegistry, docs/NATIVE-APPS-SPEC.md 2.4); a phone has installed apps instead.',
    practiceApps: apps.PRACTICE_APPS,
    localAppNames: apps.LOCAL_APP_NAMES,
    caps: apps.CAPS,
    appCaps: apps.APP_CAPS,
    defaultOn: apps.DEFAULT_ON,
    deviceSwitches: apps.DEVICE_SWITCHES,
    categoryKeys: apps.CATEGORY_KEYS,
    realCatalog: apps.REAL_CATALOG,
    sensitiveNote: apps.SENSITIVE_NOTE,
  }, 2));

  return { files, report };
}

// ---------- main ----------
async function main() {
  const check = process.argv.includes('--check');
  const { files, report } = await buildShared();
  let bad = 0;
  for (const [rel, text] of files) {
    const p = path.join(OUT, rel);
    if (check) {
      const cur = existsSync(p) ? await readFile(p, 'utf8') : null;
      if (cur !== text) { console.error(`stale: shared/data/${rel}`); bad++; }
    } else {
      await mkdir(path.dirname(p), { recursive: true });
      await writeFile(p, text);
    }
  }
  if (!check) {
    console.log(`export-shared: wrote ${files.size} files to shared/data`);
    for (const f of report.unexpressedFragments) console.log(`  fragment not expressible in the rule-1 subset: ${f.category}/${f.lang}: ${f.fragment}`);
  }
  if (bad) { console.error('run: node scripts/native/export-shared.mjs'); process.exit(1); }
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) await main();
