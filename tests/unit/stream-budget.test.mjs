// CPU time of the reference ClauseStream on Node (docs/REALTIME-VOICE-SPEC.md 10.2) and the logical-time bounds of the same table.
//
// CPU time is a target of the spec, now measured: on the development host (Node 22) the median of one partial is about 0.15 to 0.3 ms
// and the p95 under 0.5 ms; the spec's Node targets (2 / 8 ms, 5 / 20 ms, 0.5 / 3 ms, 3 s) are asserted as they are, times 3 on CI
// (the multiplier of the other budget tests) so that a slow shared runner does not fail them. Logical time is exact: it comes from the
// clock of the trace and does not depend on the machine.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { loadAll, readWorld, buildStream, runCase } from '../../scripts/native/lib/stream-harness.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const MULT = process.env.CI ? 3 : 1;
const lib = await loadAll();
const world = await readWorld();
const stats = (a) => { const s = [...a].sort((x, y) => x - y); return { med: s[s.length >> 1], p95: s[Math.floor(s.length * 0.95)] }; };
const cfg = { stream: true, earlyOpen: true, stableMs: 350, speculate: false };

function bench(langs, texts, rounds) {
  const times = [];
  for (let r = 0; r < rounds; r++) {
    const cs = buildStream({ langs, flavor: 'full', config: cfg }, world, lib);
    cs.feed({ t: 0, k: 'listen' });
    let t = 300;
    for (const text of texts) {
      const a = process.hrtime.bigint();
      cs.feed({ t, k: 'partial', text });
      times.push(Number(process.hrtime.bigint() - a) / 1e6);
      t += 250;
    }
  }
  return stats(times);
}
const prefixes = (units) => units.map((_, i) => units.slice(0, i + 1).join(''));

test('budget: one partial, 12 tokens, 2 languages active: median 2 ms, p95 8 ms', () => {
  const w = 'scroll down then go back and open mail then scroll up a'.split(' ');
  assert.equal(w.length, 12);
  const s = bench(['es', 'en'], w.map((_, i) => w.slice(0, i + 1).join(' ')), 200);
  assert.ok(s.med <= 2 * MULT && s.p95 <= 8 * MULT, JSON.stringify(s));
});

test('budget: one partial, 300 characters, 6 clauses, a compact language: median 5 ms, p95 20 ms', () => {
  const zh = Array(30).fill('向下滚动然后向上滚动然后').join('').slice(0, 300);
  assert.equal(zh.length, 300);
  const texts = []; for (let i = 3; i <= zh.length; i += 9) texts.push(zh.slice(0, i));
  const s = bench(['zh', 'en'], texts, 30);
  assert.ok(s.med <= 5 * MULT && s.p95 <= 20 * MULT, JSON.stringify(s));
  const en = 'scroll down then go back then '.repeat(11).slice(0, 300).split(' ');
  const s2 = bench(['en'], en.map((_, i) => en.slice(0, i + 1).join(' ')), 30);
  assert.ok(s2.med <= 5 * MULT && s2.p95 <= 20 * MULT, JSON.stringify(s2));
});

test('budget: a stop word on a partial to the control event: median 0.5 ms, p95 3 ms', () => {
  const times = [];
  for (let r = 0; r < 300; r++) {
    const cs = buildStream({ langs: ['en'], flavor: 'full', config: cfg }, world, lib);
    cs.feed({ t: 0, k: 'listen' });
    cs.feed({ t: 300, k: 'partial', text: 'scroll down then go back and open mail' });
    const a = process.hrtime.bigint();
    const out = cs.feed({ t: 400, k: 'partial', text: 'scroll down then go back and open mail, stop' });
    times.push(Number(process.hrtime.bigint() - a) / 1e6);
    assert.ok(out.some((e) => e.e === 'control' && e.c === 'stop'));
  }
  const s = stats(times);
  assert.ok(s.med <= 0.5 * MULT && s.p95 <= 3 * MULT, JSON.stringify(s));
});

test('budget: the whole fixture set replays in under 3 s', async () => {
  const names = ['core', 'en', 'es', 'pt', 'id', 'fr', 'de', 'ru', 'ar', 'zh', 'ja', 'hi', 'bn', 'ur', 'tr'];
  const t0 = process.hrtime.bigint();
  let n = 0;
  for (const f of names) for (const c of JSON.parse(await readFile(path.join(ROOT, `shared/fixtures/voice/${f}.json`), 'utf8')).cases) { await runCase(c, world, lib); n++; }
  const ms = Number(process.hrtime.bigint() - t0) / 1e6;
  assert.ok(n >= 168 + 36);
  assert.ok(ms <= 3000 * MULT, `${n} cases in ${ms} ms`);
});

// ---------------------------------------------------------------------------------------------------------------------------------
// logical time (10.2): exact, from the trace clock. Each row is built here from the rule, not read off a fixture.

const run = (inputs, config = {}, extra = {}) => runCase({ id: 'x', lang: 'en', langs: ['en'], flavor: 'full', config: { ...cfg, ...config }, in: [{ t: 0, k: 'listen' }, ...inputs], ...extra }, world, lib).then((r) => r.out);
const P = (t, text, extra = {}) => ({ t, k: 'partial', text, ...extra });
const commits = (out) => out.filter((e) => e.e === 'commit');

test('logical time: a tier A-now tail clause commits on the very result that completes it', async () => {
  for (const t of [300, 301, 733]) {
    const out = await run([P(t - 100, 'scroll'), P(t, 'scroll down')]);
    assert.equal(commits(out)[0].t, t);
  }
});

test('logical time: a tier A-hold tail clause commits 150 ms later, at most 200 ms on a tick', async () => {
  for (const t of [300, 330, 349, 520]) {
    const c = commits(await run([P(t, 'go back')]))[0];
    assert.ok(c.t - t >= 150 && c.t - t <= 200, `${c.t - t} ms`);
  }
});

test('logical time: a closed tier A-now clause commits on the second result, or after 100 ms (at most 150 on a tick)', async () => {
  // one result only: the comma comes with the last word
  for (const t of [300, 320, 349]) {
    const c = commits(await run([P(t, 'scroll down,')]))[0];
    assert.ok(c.t - t >= 100 && c.t - t <= 150, `${c.t - t} ms`);
  }
  // a second result that shows the clause closed: at that result
  const c2 = commits(await run([P(300, 'scroll down and'), P(330, 'scroll down and scroll')]))[0];
  assert.equal(c2.t, 300); // already complete (tail-open) on the first result
});

test('logical time: a closed tier A-hold clause commits 150 ms after its text first appeared, not sooner for the boundary', async () => {
  const c = commits(await run([P(300, 'go back'), P(340, 'go back then')]))[0];
  assert.equal(c.t, 450);
});

test('logical time: a closed tier B clause commits 250 ms after it first appeared (earlyOpen), at most 300 on a tick; never when off', async () => {
  const input = [P(300, 'open mail'), P(450, 'open mail then'), P(520, 'open mail then scroll')];
  const on = commits(await run(input))[0];
  assert.equal(on.phase, 'partial');
  assert.ok(on.t - 300 >= 250 && on.t - 300 <= 300, `${on.t - 300} ms`);
  for (const out of [await run([...input, { t: 600, k: 'final', text: 'open mail then scroll down' }], { earlyOpen: false })]) {
    const c = commits(out)[0];
    assert.equal(c.phase, 'final');
    assert.equal(c.t, 600);
  }
});

test('logical time: an event of a retired recognition is dropped at once and nothing else comes out of it', async () => {
  const out = await run([P(300, 'scroll down'), { t: 400, k: 'final', text: 'scroll down' }, P(450, 'go back', { rec: 1 })]);
  const stale = out.filter((e) => e.e === 'drop');
  assert.deepEqual(stale.map((e) => [e.t, e.why]), [[450, 'stale']]);
  assert.ok(!out.some((e) => e.t >= 450 && ['commit', 'tail'].includes(e.e)));
});

test('logical time: stop or cancel produces `control` on the event that carries it, with the queue empty', async () => {
  for (const [word, c] of [['stop', 'stop'], ['cancel', 'cancel']]) {
    const out = await run([P(300, 'open mail then go back'), P(437, `open mail then go back, ${word}`)], { earlyOpen: false });
    const ctl = out.find((e) => e.e === 'control');
    assert.deepEqual([ctl.t, ctl.c], [437, c]);
    assert.ok(!commits(out).length);
  }
});

test('logical time: at the final the first remaining clause is committed, or the tail started, on the same event (when nothing is running)', async () => {
  const a = await run([P(300, 'open mail'), { t: 520, k: 'final', text: 'open mail' }], { earlyOpen: false });
  assert.deepEqual(commits(a).map((e) => [e.t, e.phase]), [[520, 'final']]);
  const b = await run([P(300, 'turn on wifi'), { t: 520, k: 'final', text: 'turn on wifi' }]);
  assert.equal(b.find((e) => e.e === 'tail').t, 520);
});
