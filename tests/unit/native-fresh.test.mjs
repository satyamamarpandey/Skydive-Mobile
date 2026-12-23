// The native apps (Android, iOS) are ported from js/ and checked against golden files recorded from it
// (docs/NATIVE-APPS-SPEC.md 1.1, 2.5, N3, N4). These tests keep that chain honest:
//   - a js/ source (or locale file) the exports depend on changed without `node scripts/native/export-golden.mjs`: fail;
//   - shared/data is exactly what scripts/native/export-shared.mjs writes now;
//   - the corpus is big enough, the files are the ones the manifest describes, the exports are deterministic;
//   - the recorder (module hook) and the canonical-JSON rules work.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdtemp, rm } from 'node:fs/promises';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

import { buildShared } from '../../scripts/native/export-shared.mjs';
import { sourceList, hashSources } from '../../scripts/native/lib/sources.mjs';
import { staleSources, shortfalls } from '../../scripts/native/lib/freshness.mjs';
import { expandFragment } from '../../scripts/native/lib/risk-expand.mjs';
import { canon, NotPlain } from '../../scripts/native/golden/canon.mjs';
import { hasWallClock } from '../../scripts/native/golden/call.mjs';
import { MODULES, SUITES } from '../../scripts/native/golden/config.mjs';
import { classify } from '../../js/safety.js';
import { RISK_WORDS } from '../../js/risk-words.js';
import en from '../../js/locale-en.js';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const read = (rel) => readFile(path.join(ROOT, rel), 'utf8');
const manifest = JSON.parse(await read('shared/golden/manifest.json'));
const PROTECTED = ['commands', 'textnorm', 'safety', 'permissions', 'instant'];
const sha = (s) => createHash('sha256').update(s).digest('hex');

test('golden manifest: every listed js/ source still has the recorded SHA-256 (re-export after changing js/)', async () => {
  assert.equal(manifest.format, 1);
  const current = await hashSources(ROOT, await sourceList(ROOT));
  const r = staleSources(manifest.sources, current);
  assert.ok(r.ok, `shared/golden is stale. Run: node scripts/native/export-golden.mjs && node scripts/native/export-shared.mjs\n` +
    `changed: ${r.changed.join(', ') || '-'}\nmissing: ${r.missing.join(', ') || '-'}\nnot listed (new dependency): ${r.unlisted.join(', ') || '-'}`);
  assert.equal(manifest.pwaVersion, JSON.parse(await read('package.json')).version, 'the PWA version changed: re-export');
});

test('the freshness checker reports a changed, a missing and an unlisted source', () => {
  const listed = { 'js/a.js': 'aa', 'js/b.js': 'bb', 'js/c.js': 'cc' };
  const r = staleSources(listed, { 'js/a.js': 'aa', 'js/b.js': 'XX', 'js/d.js': 'dd' });
  assert.deepEqual(r.changed, ['js/b.js']);
  assert.deepEqual(r.missing, ['js/c.js']);
  assert.deepEqual(r.unlisted, ['js/d.js']);
  assert.equal(r.ok, false);
  assert.equal(staleSources(listed, listed).ok, true);
});

test('corpus sizes meet the minimums of spec 2.5', () => {
  assert.deepEqual(manifest.minimums, { commands: 2300, textnorm: 2500, safety: 1500, permissions: 250, instant: 1200, prompt: 300, rest: 400 });
  assert.deepEqual(shortfalls(manifest), []);
  assert.equal(shortfalls({ minimums: { commands: 5, rest: 3 }, modules: { commands: { cases: 4 }, x: { cases: 1 } } }).length, 2);
});

test('every .jsonl file is the one the manifest describes: size, hash, unique case hashes, valid shape', async () => {
  const seen = new Set();
  let total = 0;
  for (const [m, info] of Object.entries(manifest.modules)) {
    const text = await read(`shared/golden/${info.file}`);
    assert.equal(sha(text), info.sha256, `${info.file} does not match its manifest hash`);
    const lines = text.trimEnd().split('\n');
    assert.equal(lines.length, info.cases, `${info.file}: line count`);
    const fns = {};
    for (const l of lines) {
      const c = JSON.parse(l);
      assert.equal(c.m, m);
      assert.match(c.h, /^[0-9a-f]{16}$/);
      assert.ok(!seen.has(`${m}:${c.h}`), `duplicate case ${c.h}`);
      seen.add(`${m}:${c.h}`);
      assert.ok('r' in c || 'x' in c || Array.isArray(c.calls), `${c.h} has no result`);
      fns[c.f] = (fns[c.f] || 0) + 1;
    }
    assert.deepEqual(fns, info.functions, `${info.file}: per-function counts`);
    total += lines.length;
  }
  assert.equal(total, manifest.totals.cases);
});

test('every function and class the recorder is configured for has at least one case', () => {
  for (const [m, spec] of Object.entries(MODULES)) {
    const have = manifest.modules[m].functions;
    for (const f of [...spec.functions, ...Object.keys(spec.classes || {})]) assert.ok(have[f] > 0, `${m}.${f} has no golden case`);
    for (const f of Object.keys(have)) assert.ok(spec.functions.includes(f) || spec.classes?.[f], `${m}.${f} is in the manifest but not in the recorder config`);
  }
  assert.ok(SUITES.length >= 17);
});

test('DIVERGENCES.md exists and has no rows for commands, textnorm, safety, permissions and instant', async () => {
  const text = await read('shared/golden/DIVERGENCES.md');
  const rows = text.split('\n').filter((l) => /^\|/.test(l) && !/^\|\s*(Case hash|---)/.test(l));
  for (const m of PROTECTED) assert.ok(!rows.some((r) => r.split('|')[2]?.trim() === m), `a divergence is listed for ${m}`);
  // Other modules may list a divergence (spec 2.5), but only by case hash, with a port and a reason.
  for (const r of rows) {
    const [, hash, mod, port, reason] = r.split('|').map((c) => c.trim());
    assert.match(hash, /^[0-9a-f]{16}$/, r);
    assert.ok(mod && port && reason && reason.length > 10, `a divergence needs a module, a port and a reason: ${r}`);
  }
});

test('shared/data is exactly what export-shared.mjs writes now (unicode-sets only when Node has the same Unicode version)', async () => {
  const { files } = await buildShared();
  const onDisk = JSON.parse(await read('shared/data/unicode-sets.json'));
  for (const [rel, text] of files) {
    if (rel === 'unicode-sets.json' && onDisk.unicode !== process.versions.unicode) continue;
    assert.equal(await read(`shared/data/${rel}`), text, `shared/data/${rel} is stale: run node scripts/native/export-shared.mjs`);
  }
  assert.ok(files.size >= 34);
});

test('the exports are deterministic: two runs, identical bytes', async () => {
  const a = await buildShared();
  const b = await buildShared();
  assert.deepEqual([...a.files.keys()], [...b.files.keys()]);
  for (const [k, v] of a.files) assert.equal(v, b.files.get(k), k);
});

test('unicode-sets.json: every class the JS code uses, as ranges that agree with the engine', async () => {
  const u = JSON.parse(await read('shared/data/unicode-sets.json'));
  for (const c of ['L', 'M', 'N', 'Nd', 'Cc', 'Cf', 'Co', 'Zl', 'Zp', 'Script_Latin', 'Script_Greek', 'Script_Cyrillic', 'Script_Han', 'Script_Hiragana', 'Script_Katakana', 'Script_Hangul', 'Extended_Pictographic', 'JS_s']) {
    assert.ok(Array.isArray(u.classes[c]) && u.classes[c].length > 0, c);
    let prev = -2;
    for (const [lo, hi] of u.classes[c]) { assert.ok(lo <= hi && lo > prev + 1, `${c}: ranges must be sorted, disjoint and not touching`); prev = hi; }
  }
  const has = (c, cp) => u.classes[c].some(([lo, hi]) => cp >= lo && cp <= hi);
  assert.ok(has('L', 0x41) && has('Script_Han', 0x4E00) && has('JS_s', 0xA0) && has('JS_s', 0xFEFF) && has('Cf', 0x200B) && has('Zl', 0x2028));
  assert.ok(!has('L', 0x30) && !has('JS_s', 0x200B));
  if (u.unicode === process.versions.unicode) {
    for (let cp = 0; cp < 0x30000; cp += 37) {
      if (cp >= 0xD800 && cp <= 0xDFFF) continue;
      assert.equal(has('M', cp), /^\p{M}$/u.test(String.fromCodePoint(cp)), cp.toString(16));
    }
  }
});

test('risk words: every English expansion is risky for safety.classify; the unexpressible fragments are exactly the two [\\s-]* ones', async () => {
  const data = JSON.parse(await read('shared/data/risk-words.json'));
  assert.deepEqual(data.categories, Object.keys(RISK_WORDS));
  let n = 0;
  for (const cat of data.categories) {
    for (const w of data.words[cat].en.words) { assert.ok(classify(w), `${cat}: "${w}"`); n++; }
    for (const [lang, v] of Object.entries(RISK_WORDS[cat])) if (typeof v !== 'string') assert.deepEqual(data.words[cat][lang].words, v);
  }
  assert.ok(n > 200);
  const frags = data.categories.flatMap((c) => data.words[c].en.fragments);
  assert.deepEqual(frags.sort(), ['log(?:s|ging)?[\\s-]*in', 'sign(?:s|ing)?[\\s-]*in']);
  assert.deepEqual(expandFragment('a(?:b|c)?d|x\\s+y').words, ['ad', 'abd', 'acd', 'x y'].sort());
  assert.deepEqual(expandFragment('p[ab]q|r').fragments, ['p[ab]q']);
});

test('instant grammars and locales are exported whole: 14 grammars, 14 catalogs, no key invented', async () => {
  const { SUPPORTED } = await import('../../js/i18n.js');
  for (const l of ['ar', 'bn', 'de', 'en', 'es', 'fr', 'hi', 'id', 'ja', 'pt', 'ru', 'tr', 'ur', 'zh']) {
    const g = (await import(`../../js/instant-grammar/${l}.js`)).default;
    assert.deepEqual(JSON.parse(await read(`shared/data/instant-grammar/${l}.json`)), JSON.parse(JSON.stringify(g)));
  }
  assert.equal(SUPPORTED.length, 14);
  assert.deepEqual(JSON.parse(await read('shared/data/locales/en.json')), JSON.parse(JSON.stringify(en)));
  for (const tag of SUPPORTED.filter((t) => t !== 'en')) {
    const cat = JSON.parse(await read(`shared/data/locales/${tag}.json`));
    for (const k of Object.keys(cat)) assert.ok(k === '_meta' || k in en, `${tag}: ${k}`);
  }
});

test('stream grammars (real-time voice, docs/REALTIME-VOICE-SPEC.md 4.1) are exported whole: 14 files, one per instant grammar, plain data', async () => {
  const langs = ['ar', 'bn', 'de', 'en', 'es', 'fr', 'hi', 'id', 'ja', 'pt', 'ru', 'tr', 'ur', 'zh'];
  for (const l of langs) {
    const g = (await import(`../../js/stream-grammar/${l}.js`)).default;
    assert.equal(g.lang, l);
    assert.deepEqual(JSON.parse(await read(`shared/data/stream-grammar/${l}.json`)), JSON.parse(JSON.stringify(g)), l);
    assert.ok(Object.keys(JSON.parse(await read(`shared/data/instant-grammar/${l}.json`))).length > 5);
  }
  const { files } = await buildShared();
  assert.deepEqual([...files.keys()].filter((k) => k.startsWith('stream-grammar/')).sort(), langs.map((l) => `stream-grammar/${l}.json`));
});

test('canonical JSON: undefined, NaN, -0, Set, Map, sorted keys; functions and instances are refused', () => {
  assert.deepEqual(canon({ b: 1, a: undefined }), { a: { $u: 1 }, b: 1 });
  assert.deepEqual(canon([NaN, -0, Infinity, -Infinity, 0]), [{ $n: 'NaN' }, { $n: '-0' }, { $n: 'Infinity' }, { $n: '-Infinity' }, 0]);
  assert.deepEqual(canon(new Set(['b', 'a'])), ['a', 'b']);
  assert.deepEqual(canon(new Map([['b', 1], ['a', 2]])), [['a', 2], ['b', 1]]);
  assert.equal(JSON.stringify(canon({ z: 1, y: { d: 1, c: 2 } })), '{"y":{"c":2,"d":1},"z":1}');
  for (const bad of [() => 1, new Date(), /x/, new (class A {})(), Promise.resolve(), Symbol('s'), 1n]) assert.throws(() => canon(bad), NotPlain);
  assert.equal(hasWallClock(new Date().toISOString()), true);
  assert.equal(hasWallClock(Date.now()), true);
  assert.equal(hasWallClock('2023-11-14T22:13:20.000Z'), false);
  assert.equal(hasWallClock({ a: [1700000000000, 5] }), false);
});

test('the recorder hook: test-level calls are recorded, a clock reader is pinned, a session is kept', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'updraft-hook-'));
  const spec = path.join(ROOT, 'tests/fixtures/.native-hook-probe.mjs'); // under tests/ so the hook applies
  const out = path.join(dir, 'out.json');
  await writeFile(spec, `
    import { parseLine, LineParser } from '../../js/commands.js';
    import { fold } from '../../js/textnorm.js';
    import { addRealApp, defaultPermissions } from '../../js/permissions.js';
    fold('SİL'); parseLine('tap 5 5'); parseLine('tap ' + 'x'.repeat(3));
    addRealApp(defaultPermissions(), 'Chrome', null);
    fold(() => 1);
    const p = new LineParser(); p.feed('tap 1 1\\n'); p.feed('say "x"'); p.flush();
  `);
  try {
    const r = spawnSync(process.execPath, ['--import', path.join(ROOT, 'scripts/native/golden/register.mjs'), spec], { env: { ...process.env, UPDRAFT_GOLDEN_OUT: out, NODE_OPTIONS: '' }, encoding: 'utf8' });
    assert.equal(r.status, 0, r.stderr);
    const rec = JSON.parse(await readFile(out, 'utf8'));
    const by = (f) => rec.lines.filter((l) => l.f === f);
    assert.equal(by('fold').length, 1, 'fold(() => 1) has a function argument and is skipped');
    assert.equal(by('fold')[0].r, 'sil');
    assert.equal(by('parseLine').length, 2);
    assert.equal(by('addRealApp')[0].now, 1_700_000_000_000);
    assert.equal(by('addRealApp')[0].r.real.chrome.addedAt, 1_700_000_000_000);
    assert.equal(rec.skipped['argument:function'], 1);
    const s = rec.lines.find((l) => l.k === 'session');
    assert.equal(s.f, 'LineParser');
    assert.deepEqual(s.calls.map((c) => c.f), ['feed', 'feed', 'flush']);
    assert.equal(s.state.count, 2);
    assert.equal(rec.lines.filter((l) => l.f === 'tap').length, 0, 'calls made by js/ modules to each other are not recorded');
  } finally {
    await rm(spec, { force: true });
    await rm(dir, { recursive: true, force: true });
  }
});
