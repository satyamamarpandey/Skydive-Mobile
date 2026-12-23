// The real-time voice layer, reference implementation (docs/REALTIME-VOICE-SPEC.md 11): js/stream.js against shared/fixtures/voice/*.json.
//   - the fixtures on disk are exactly what scripts/native/stream-fixtures.mjs writes (and that script fails if a salient event differs
//     from the expectation written by hand in scripts/native/lib/stream-cases);
//   - replaying the JSON files (what the Kotlin and Swift harnesses do) reproduces every `out` list exactly;
//   - the four properties of 11.3: equivalence (R6), prefix safety (R2, R3), own words (R11), once (V4, R10);
//   - the stream grammars are exported and agree with the stop and cancel words of the Android SpokenControl.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { buildFixtures } from '../../scripts/native/stream-fixtures.mjs';
import { loadAll, readWorld, runCase } from '../../scripts/native/lib/stream-harness.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const FIX = path.join(ROOT, 'shared/fixtures/voice');
const LANGS = ['ar', 'bn', 'de', 'en', 'es', 'fr', 'hi', 'id', 'ja', 'pt', 'ru', 'tr', 'ur', 'zh'];
// Pinned: a silent loss of cases fails. Raised by hand when cases are added (docs/REALTIME-VOICE-SPEC.md 12.1, S0b).
const PINNED = { core: 59, ar: 18, bn: 17, de: 19, en: 19, es: 17, fr: 17, hi: 17, id: 17, ja: 18, pt: 17, ru: 17, tr: 18, ur: 17, zh: 18 };

const lib = await loadAll();
const world = await readWorld();
const files = {};
for (const f of [...LANGS, 'core']) files[f] = JSON.parse(await readFile(path.join(FIX, `${f}.json`), 'utf8'));
const allCases = Object.values(files).flatMap((f) => f.cases);

test('fixtures: the files on disk are what the generator writes now, and every hand-written expectation holds', async () => {
  const { files: built, problems } = await buildFixtures();
  assert.deepEqual(problems, []);
  for (const [rel, text] of built) assert.equal(await readFile(path.join(FIX, rel), 'utf8'), text, `shared/fixtures/voice/${rel} is stale: run node scripts/native/stream-fixtures.mjs --write`);
  assert.deepEqual([...built.keys()].sort(), [...LANGS, 'core'].map((f) => `${f}.json`).sort());
});

test('fixtures: the case counts are pinned (at least 12 per language and 36 in core), ids are unique, every file is pure ASCII', async () => {
  for (const [f, n] of Object.entries(PINNED)) assert.equal(files[f].cases.length, n, `${f}: case count`);
  for (const l of LANGS) assert.ok(files[l].cases.length >= 12, l);
  assert.ok(files.core.cases.length >= 36);
  assert.ok(allCases.length >= 168 + 36);
  assert.equal(new Set(allCases.map((c) => c.id)).size, allCases.length);
  for (const f of await readdir(FIX)) if (f.endsWith('.json')) assert.ok(/^[\x00-\x7f]*$/.test(await readFile(path.join(FIX, f), 'utf8')), `${f} holds a non-ASCII character`);
  for (const c of allCases) {
    assert.equal(c.config.speculate, false, `${c.id}: speculation is not built`);
    assert.ok(Object.keys(c.config).sort().join() === 'earlyOpen,speculate,stableMs,stream', `${c.id}: every case names its whole config`);
  }
});

test('fixtures: every language has cases for earlyOpen on and off, and its lists are marked as not reviewed', async () => {
  for (const l of LANGS) {
    const cs = files[l].cases;
    assert.ok(cs.some((c) => c.config.earlyOpen === true && c.out.some((e) => e.e === 'commit' && e.phase === 'partial' && e.kind === 'open')), `${l}: an open before the final with earlyOpen on`);
    assert.ok(cs.some((c) => c.config.earlyOpen === false && c.out.some((e) => e.e === 'commit' && e.kind === 'open' && e.phase === 'final')), `${l}: an open at the final with earlyOpen off`);
    const src = await readFile(path.join(ROOT, `js/stream-grammar/${l}.js`), 'utf8');
    assert.match(src, /NOT reviewed by a native speaker/);
  }
  for (const c of allCases) if (c.config.earlyOpen === false) assert.ok(!c.out.some((e) => e.e === 'commit' && e.kind === 'open' && e.phase === 'partial'), `${c.id}: no open before the final with earlyOpen off`);
});

test('replay: the JSON files, run with the harness, give exactly the `out` of every case', async () => {
  let n = 0;
  for (const c of allCases) {
    const { out, needs } = await runCase(c, world, lib);
    assert.deepEqual(out, c.out, c.id);
    assert.deepEqual(needs, c.needs, `${c.id}: needs`);
    n++;
  }
  assert.equal(n, allCases.length);
});

// ---------------------------------------------------------------------------------------------------------------------------------

const ALLOW = new Set(['scroll', 'page', 'again', 'clear', 'undo', 'back', 'home', 'numbers']);

test('prefix safety (R2, R3): cut before the end of the utterance, nothing but the allowlist has committed, nothing is a tail', async () => {
  let prefixes = 0;
  for (const c of allCases) {
    const firstFinal = c.in.findIndex((e) => e.k === 'final');
    const stop = firstFinal < 0 ? c.in.length : firstFinal;
    for (let cut = 0; cut < stop; cut++) {
      if (c.in[cut].k !== 'partial') continue;
      const sub = { ...c, in: c.in.slice(0, cut + 1) }; // the trace up to and including one partial, before any final of the case
      const { out } = await runCase(sub, world, lib, { tickTail: 0 }); // no silence after the prefix: StableText must not end it
      prefixes++;
      for (const e of out) {
        assert.ok(!['tail', 'notUnderstood'].includes(e.e), `${c.id}: a tail from a prefix`);
        if (e.e !== 'commit') continue;
        assert.equal(e.phase, 'partial', `${c.id}: a commit with phase final inside a prefix`);
        const ok = ALLOW.has(e.kind) || (e.kind === 'open' && c.config.earlyOpen === true) || (e.kind === 'click' && c.in.some((x) => x.text === e.text));
        assert.ok(ok, `${c.id}: ${e.kind} committed before the final (earlyOpen ${c.config.earlyOpen})`);
        if (e.kind === 'open') assert.ok(c.config.stream, c.id);
      }
    }
  }
  assert.ok(prefixes > 1000, `only ${prefixes} prefixes were checked`);
});

test('own words (R11): the text of every commit, tail and notUnderstood is a span of what the person said', async () => {
  for (const c of allCases) {
    const said = c.in.filter((e) => e.k === 'partial' || e.k === 'final').map((e) => e.text);
    const { out } = await runCase(c, world, lib);
    for (const e of out) {
      const text = e.e === 'commit' ? e.text : e.e === 'tail' ? e.task : e.e === 'notUnderstood' ? e.text : null;
      if (text == null) continue;
      assert.ok(said.some((s) => s.includes(text)), `${c.id}: "${text}" was not said (${e.e} at ${e.t})`);
    }
    // a commit never carries a line the person did not ask for through its text: the text is never a word list or a correction
    assert.ok(!out.some((e) => e.e === 'commit' && e.kind === 'numbers' && !/numbers/.test(e.text)), c.id);
  }
});

test('once (V4, R10): a final delivered twice, or the whole utterance replayed under the same recognition id, adds no commit or tail', async () => {
  let checked = 0;
  for (const c of allCases) {
    const base = await runCase(c, world, lib);
    const rec = []; // the recognition id each recogniser input was delivered to
    await runCase(c, world, lib, { onFeed: (ev, cs, i) => { if (i >= 0) rec[i] = cs.rec; } });
    const acts = (out) => out.filter((e) => ['commit', 'tail', 'notUnderstood'].includes(e.e)).map((e) => `${e.t}:${e.e}:${e.id ?? ''}`);
    // (a) every final twice
    const twice = [];
    c.in.forEach((e, i) => { twice.push({ ...e, ...(e.k === 'final' || e.k === 'partial' ? { rec: e.rec ?? rec[i] } : {}) }); if (e.k === 'final') twice.push({ ...e, rec: e.rec ?? rec[i] }); });
    const a = await runCase({ ...c, in: twice }, world, lib);
    assert.deepEqual(acts(a.out), acts(base.out), `${c.id}: a second final changed what ran`);
    // (b) all the results appended again, later, with the ids they had
    const last = Math.max(...c.in.map((e) => e.t));
    const again = c.in.map((e, i) => (e.k === 'partial' || e.k === 'final' ? { ...e, t: e.t + last + 3000, rec: e.rec ?? rec[i] } : null)).filter(Boolean);
    const withRec = c.in.map((e, i) => (e.k === 'partial' || e.k === 'final' ? { ...e, rec: e.rec ?? rec[i] } : e));
    const b = await runCase({ ...c, in: [...withRec, ...again] }, world, lib);
    const base2 = acts(base.out);
    // an utterance that never ended inside the trace (a tainted recognition without a final) may still take its own results again, which are dropped: only commits and tails are compared
    assert.deepEqual(acts(b.out), base2, `${c.id}: a replay changed what ran`);
    checked++;
  }
  assert.equal(checked, allCases.length);
});

test('equivalence (R6): what streaming runs is what the final-only runner runs on the final transcripts, in the same order', async () => {
  const { segmentFinal } = lib;
  let strict = 0;
  let subset = 0;
  for (const c of allCases) {
    const { out } = await runCase(c, world, lib);
    const kinds = new Set(c.needs);
    if (kinds.has('again') || kinds.has('undo')) continue; // these read the memory of the session, not only the text
    let finals = out.filter((e) => e.e === 'final' && e.text);
    // a stop ends the recognition with no final: the words said so far are the transcript
    if (!finals.length) finals = c.in.filter((e) => e.k === 'partial').slice(-1).map((e) => ({ text: e.text }));
    // the final-only runner: segment the final transcript, run the local clauses in order, then the tail
    const runner = [];
    const runnerAll = []; // the same without the effect of a retract: what the words could have started at all
    let corrected = false;
    for (const f of finals) {
      const seg = segmentFinal(f.text, { langs: c.langs, flavor: c.flavor, config: c.config, world: { screen: world.screen, apps: world.apps } });
      // a retract (or a referential correction) kills what stood before it, also at the final (7.2): part of the segmentation
      let kill = -1;
      seg.clauses.forEach((cl, i) => { if (cl.kind === 'retract' || cl.kind === 'refer' || (cl.kind === 'control' && cl.ctl === 'cancel')) kill = i; });
      if (kill >= 0) corrected = true;
      for (const [i, cl] of seg.clauses.entries()) { if (cl.role === 'tail') break; if (cl.role === 'local') { runnerAll.push(cl.line); if (i > kill) runner.push(cl.line); } }
    }
    const ran = out.filter((e) => e.e === 'commit' && !out.some((d) => d.e === 'deferred' && d.id === e.id && d.t === e.t)).map((e) => e.line); // a deferred clause did not run
    // numbers, device phrases and click N come from the fake world (the real ones are native); an amount that follows a committed scroll
    // ("scroll down" ran, then "a lot") is dropped by design (5.3), so the final-only runner would scroll further
    const exotic = kinds.has('numbers') || kinds.has('device') || kinds.has('click') || out.some((e) => e.e === 'drop' && e.why === 'orphan');
    const clean = !out.some((e) => ['revisedAfterRun', 'control', 'cancel', 'drop'].includes(e.e));
    const subsequence = (a, b) => { let i = 0; for (const l of b) if (a[i] === l) i++; return i === a.length; };
    if (clean && !corrected && !exotic) { assert.deepEqual(ran, runner, `${c.id}: streaming ran something else than the final-only runner`); strict++; }
    else if (!out.some((e) => e.e === 'revisedAfterRun') && !exotic) {
      // a stop, a cancel, a touch, a taint or a failure only ends things, and a retract that comes after a clause ran undoes nothing (7.2):
      // what ran is a part, in order, of what the words could have started
      assert.ok(subsequence(ran, runnerAll), `${c.id}: ${JSON.stringify(ran)} is not part of ${JSON.stringify(runnerAll)}`);
      subset++;
    }
  }
  assert.ok(strict > 150 && subset > 5, `${strict} strict, ${subset} subset`);
});

test('single clause: a one-clause utterance runs the one line the instant matcher gives for the whole text (today\'s path)', async () => {
  const { InstantMatcher } = await import('../../js/instant.js');
  let n = 0;
  for (const c of allCases) {
    const { out } = await runCase(c, world, lib);
    const finals = out.filter((e) => e.e === 'final' && e.text);
    const commits = out.filter((e) => e.e === 'commit');
    if (finals.length !== 1 || commits.length !== 1 || out.some((e) => ['revisedAfterRun', 'control', 'cancel', 'drop', 'tail', 'deferred'].includes(e.e))) continue;
    if (c.needs.some((k) => ['again', 'undo', 'numbers', 'device', 'click'].includes(k))) continue;
    const m = new InstantMatcher({ now: () => 0 });
    const today = m.match(finals[0].text, world.screen, { langs: c.langs });
    if (today == null) continue; // not a command today (a multi-clause utterance)
    assert.equal(commits[0].line, today.trim(), c.id);
    n++;
  }
  assert.ok(n >= 25, `${n} single-clause cases compared`);
});

test('final: lowConfidence is reported below CONF_MIN, never otherwise; a stable end says so', async () => {
  const mkc = (conf) => ({ id: 'x', lang: 'en', langs: ['en'], flavor: 'full', config: { stream: true, earlyOpen: true, stableMs: 350, speculate: false },
    in: [{ t: 0, k: 'listen' }, { t: 300, k: 'partial', text: 'turn on wifi' }, { t: 550, k: 'final', text: 'turn on wifi', ...(conf == null ? {} : { conf }) }] });
  const f = async (conf) => (await runCase(mkc(conf), world, lib)).out.find((e) => e.e === 'final');
  assert.equal((await f(0.3)).lowConfidence, true);
  assert.equal((await f(0.5)).lowConfidence, undefined);
  assert.equal((await f(undefined)).lowConfidence, undefined);
  const stable = (await runCase({ ...mkc(), in: mkc().in.slice(0, 2) }, world, lib)).out.find((e) => e.e === 'final');
  assert.equal(stable.via, 'stable');
  assert.equal(stable.t, 650);
});

test('the stream grammars: 14 files, data only, exported to shared/data, stop and cancel words equal the Android SpokenControl', async () => {
  const kt = await readFile(path.join(ROOT, 'android/core/src/main/kotlin/dev/updraft/core/voice/SpokenControl.kt'), 'utf8');
  const parse = (body, name) => { const r = new RegExp(`${name} = listOf\\(([^)]*)\\)`).exec(body); return r ? [...r[1].matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((x) => x[1].replace(/\\'/g, "'")) : []; };
  for (const l of LANGS) {
    const g = (await import(`../../js/stream-grammar/${l}.js`)).default;
    assert.deepEqual(JSON.parse(await readFile(path.join(ROOT, `shared/data/stream-grammar/${l}.json`), 'utf8')), JSON.parse(JSON.stringify(g)), l);
    for (const k of ['seq', 'neg', 'retract', 'refer', 'undo', 'amountTail', 'starters']) assert.ok(Array.isArray(g[k]) && g[k].length > 0, `${l}.${k}`);
    assert.ok(['vo', 'ov'].includes(g.order));
    const m = new RegExp(`"${l}" to Words\\(([\\s\\S]*?)\\n        \\),`).exec(kt);
    assert.ok(m, `SpokenControl.kt has no words for ${l}`);
    assert.deepEqual(g.control.stop, parse(m[1], 'stop'), `${l}: stop words differ from SpokenControl.kt`);
    assert.deepEqual(g.control.cancel, parse(m[1], 'cancel'), `${l}: cancel words differ from SpokenControl.kt`);
    assert.deepEqual(g.control.fill, parse(m[1], 'fill'), `${l}: fill words differ from SpokenControl.kt`);
    assert.equal(g.control.compact === true, /compact = true/.test(m[1]), `${l}: compact`);
  }
});

test('the module is pure: no DOM, no timers, no storage, no network, no clock, no randomness', async () => {
  const src = (await readFile(path.join(ROOT, 'js/stream.js'), 'utf8')).replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '').replace(/\s\/\/ .*$/gm, '');
  for (const bad of ['Surface', 'Hands', 'ActionExecutor', 'GateToken', 'document', 'window', 'navigator', 'localStorage', 'fetch(', 'setTimeout', 'setInterval', 'Date.now', 'new Date', 'Math.random', 'performance.', 'XMLHttpRequest', 'indexedDB']) assert.ok(!src.includes(bad), `js/stream.js mentions ${bad}`);
  // it may import only the matcher, the text rules, the command quoting and its own grammars
  const imports = [...src.matchAll(/from '([^']+)'/g)].map((m) => m[1]).sort();
  assert.deepEqual(imports, ['./commands.js', './instant-grammar/en.js', './instant.js', './stream-grammar/en.js', './textnorm.js']);
});

test('rules with a test of their own: tokens, stop words, amount words, limits', async () => {
  const { tokenize, parseControl, MAX_CLAUSES, MAX_UTTERANCE_CHARS, segmentFinal } = lib;
  // marks are items of their own; Han and kana are one item per code point; spaced text is words
  assert.deepEqual(tokenize('open mail, then scroll.').map((x) => x.t), ['open', 'mail', ',', 'then', 'scroll', '.']);
  assert.deepEqual(tokenize('メールを開いて、下に').map((x) => x.t), ['メ', 'ー', 'ル', 'を', '開', 'い', 'て', '、', '下', 'に']);
  assert.deepEqual(tokenize('open  mail\n  maps').map((x) => [x.t, x.s]), [['open', 0], ['mail', 6], ['\n', 10], ['maps', 13]]);
  // stop and cancel: the whole text only, polite words dropped, 40 characters at most, a stop word wins
  const active = segmentFinal('x', { langs: ['en'] }) && lib.ClauseStream && new lib.ClauseStream({ langs: ['en'] }).active;
  assert.equal(parseControl('Stop, please!', active), 'stop');
  assert.equal(parseControl("don't", active), 'cancel');
  assert.equal(parseControl('please stop that now', active), null, 'only the listed phrases');
  assert.equal(parseControl('stop the music', active), null);
  assert.equal(parseControl('x'.repeat(41), active), null);
  // limits
  assert.equal(MAX_CLAUSES, 6);
  assert.equal(MAX_UTTERANCE_CHARS, 300);
  const seven = Array(7).fill('scroll up').join(' then ');
  assert.equal(segmentFinal(seven, { langs: ['en'] }).clauses.length, 6);
  // rule 3: an app whose name contains the connective is not cut at it (and the same sentence without such an app is)
  const apps = [{ names: ['Rock and Roll Radio'], permitted: true }];
  assert.equal(segmentFinal('open rock and roll radio', { langs: ['en'], world: { apps } }).clauses.length, 1);
  assert.equal(segmentFinal('open rock and roll radio', { langs: ['en'], world: { apps: [] } }).clauses.length, 2, 'without rule 3 the final would cut "open rock | roll radio"');
  // verb-last languages: no cut after the verb while a negation follows ("स्क्रॉल मत करो": one clause, and that clause is not a command)
  const hi = segmentFinal('नीचे स्क्रॉल मत करो', { langs: ['hi'] });
  assert.equal(hi.clauses.length, 1);
  assert.equal(hi.clauses[0].role, 'tail');
  assert.equal(segmentFinal('नीचे स्क्रॉल करो फिर वापस जाओ', { langs: ['hi'] }).clauses.map((c) => c.kind).join(), 'scroll,back');
  const ja = segmentFinal('下にスクロールしないで', { langs: ['ja'] });
  assert.equal(ja.clauses.length, 1);
  assert.equal(ja.clauses[0].role, 'tail');
  // a connective that is also a command word starts the next clause ("再来一次" is "again", not "then" + "来一次")
  const zh = segmentFinal('向下滚动再来一次', { langs: ['zh'] });
  assert.deepEqual(zh.clauses.map((c) => [c.kind, c.text]), [['scroll', '向下滚动'], ['again', '再来一次']]);
  // the longest verb phrase wins: "スクロールして" is not cut after "スクロール"
  assert.equal(segmentFinal('下にスクロールして戻る', { langs: ['ja'] }).clauses.map((c) => c.kind).join(), 'scroll,back');
  // the grammars load on demand like the instant grammars (a fresh process: nothing registered by the harness)
  const { spawnSync } = await import('node:child_process');
  const code = `import { loadGrammars } from './js/instant.js'; import { loadStreamGrammars, hasStreamGrammar, segmentFinal } from './js/stream.js';
    if (hasStreamGrammar('ja')) throw new Error('registered already');
    await loadGrammars(['ja']); await loadStreamGrammars(['ja', 'xx']);
    if (!hasStreamGrammar('ja') || hasStreamGrammar('xx')) throw new Error('load');
    const k = segmentFinal('下にスクロールして戻る', { langs: ['ja'] }).clauses.map((c) => c.kind).join();
    if (k !== 'scroll,back') throw new Error(k);`;
  const r = spawnSync(process.execPath, ['--input-type=module', '-e', code], { cwd: ROOT, encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
});
