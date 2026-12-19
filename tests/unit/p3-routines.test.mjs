// P3-5: routines (I15). A routine stores a task and a mode, nothing else; running one is typing it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MAX_ROUTINES, MAX_NAME, MAX_TASK, sanitizeRoutines, cleanRoutine, addRoutine, renameRoutine, removeRoutine, runRoutine, cleanText } from '../../js/routines.js';
import { load, save, SCHEMA, migrate5to6 } from '../../js/store.js';
import { Agent } from '../../js/agent.js';
import { defaultPermissions, reconcile, setApp, setCap } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';
import { FakeSurface, memoryStorage } from './helpers.mjs';

test('the sanitiser: a hostile blob, the 21st entry dropped, an over-long task cut, hidden characters removed', () => {
  assert.deepEqual(sanitizeRoutines(null), []);
  assert.deepEqual(sanitizeRoutines('x'), []);
  assert.deepEqual(sanitizeRoutines({ 0: { name: 'a', task: 'b' } }), []);
  const many = Array.from({ length: 30 }, (_, i) => ({ id: `r${String(i).padStart(6, '0')}`, name: `n${i}`, task: `t${i}`, mode: 'drive' }));
  const out = sanitizeRoutines(many);
  assert.equal(out.length, MAX_ROUTINES);
  assert.equal(out[19].name, 'n19');
  const [r] = sanitizeRoutines([{ id: 'ok1234567', name: `${'N'.repeat(80)}\u202Eevil`, task: `${'t'.repeat(500)}`, mode: 'drive' }]);
  assert.equal(r.name.length, MAX_NAME);
  assert.equal(r.task.length, MAX_TASK);
  assert.equal(cleanText('a\u200Bb\u202Ec\u0000d\ne\u2066f', 50), 'a b c d e f');
  assert.equal(cleanText('نمی\u200Cروم', 50), 'نمی\u200Cروم', 'a joiner inside a word is spelling and stays');
  const dirty = sanitizeRoutines([
    null, 5, 'x', [], { name: '', task: 'x' }, { name: 'x', task: '   ' }, { name: 'a', task: 'b', mode: 'root' },
    { id: '<script>', name: 'a', task: 'b', mode: 'guide', permissions: { send: true }, confirmed: true, key: 'sk-123', __proto__: { x: 1 } },
    { id: 'dup123456', name: 'one', task: 'one' }, { id: 'dup123456', name: 'two', task: 'two' },
  ]);
  assert.deepEqual(dirty.map((x) => x.mode), ['drive', 'guide', 'drive', 'drive']);
  assert.deepEqual(Object.keys(dirty[1]).sort(), ['id', 'mode', 'name', 'task'], 'nothing but four fields survives');
  assert.equal(new Set(dirty.map((x) => x.id)).size, dirty.length, 'ids are unique');
  assert.match(dirty[1].id, /^[a-z0-9]{6,16}$/, 'a bad id is replaced');
  assert.equal({}.x, undefined);
  assert.equal(cleanRoutine(null), null);
});

test('add, rename, remove: at most 20, and a name is never empty', () => {
  let list = [];
  for (let i = 0; i < MAX_ROUTINES; i++) {
    const r = addRoutine(list, { task: `task ${i}`, mode: 'dry-run' });
    assert.ok(r.routine);
    list = r.list;
  }
  assert.equal(list.length, 20);
  assert.equal(addRoutine(list, { task: 'one more', mode: 'drive' }).error, 'full');
  assert.equal(addRoutine([], { task: '   ' }).error, 'empty');
  assert.equal(list[0].name, 'task 0', 'the name defaults to the task');
  const renamed = renameRoutine(list, list[0].id, 'Morning');
  assert.equal(renamed[0].name, 'Morning');
  assert.equal(renameRoutine(list, list[0].id, '  \u200B ')[0].name, 'task 0', 'an empty new name is ignored');
  assert.equal(removeRoutine(list, list[0].id).length, 19);
});

test('settings schema 6: routines load clean, round trip, and a v5 blob migrates with no routines (typical, empty, hostile, idempotent)', () => {
  assert.equal(SCHEMA, 6);
  const typical = migrate5to6({ schema: 5, provider: 'demo', theme: 'dark' });
  assert.deepEqual([typical.schema, typical.routines, typical.lessonsDone, typical.notifyDone, typical.passkey], [6, [], [], false, null]);
  assert.equal(typical.theme, 'dark');
  assert.deepEqual(migrate5to6({}), { schema: 6, routines: [], lessonsDone: [], notifyDone: false, passkey: null });
  assert.equal(migrate5to6(null), null);
  assert.equal(migrate5to6('x'), 'x');
  const hostile = migrate5to6({ schema: 5, routines: 'all', passkey: { credId: 'x' }, notifyDone: 'yes' });
  assert.deepEqual([hostile.routines, hostile.passkey, hostile.notifyDone], [[], null, false], 'a v5 blob cannot carry v6 fields in');
  assert.deepEqual(migrate5to6(migrate5to6({ schema: 5, a: 1 })), migrate5to6({ schema: 5, a: 1 }));
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 6, routines: [{ id: 'r12345678', name: 'Look', task: 'search for Jev', mode: 'guide', send: true }, 7, { name: 'x' }], lessonsDone: ['send-message', '../x', 5, 'send-message'], notifyDone: true, passkey: { credId: 'abc-_', salt: 'AAAA' } }) });
  const s = load(st);
  assert.deepEqual(s.routines, [{ id: 'r12345678', name: 'Look', task: 'search for Jev', mode: 'guide' }]);
  assert.deepEqual(s.lessonsDone, ['send-message']);
  assert.equal(s.notifyDone, true);
  assert.deepEqual(s.passkey, { credId: 'abc-_', salt: 'AAAA' });
  save(s, st);
  assert.deepEqual(load(st).routines, s.routines);
  for (const bad of [{ credId: 'a b', salt: 'AAAA' }, { credId: 'x', salt: 'not base64!' }, { credId: 5, salt: 'AAAA' }, 'x', [], { credId: 'x'.repeat(2000), salt: 'AAAA' }]) {
    assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 6, passkey: bad }) })).passkey, null);
  }
});

// ---- running: the same planner, permissions, gate and confirmations as a typed task ----
const base = () => reconcile(defaultPermissions(), PRACTICE_IDS);
const sendBtn = { id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 40, h: 20, app: 'messages', risk: 'send', preview: 'To Ava: "hi"' };
const cfg = () => ({ provider: 'openai', model: 'm', key: 'k', baseUrl: '', language: '' });
const agentWith = (perms, confirmAnswers) => {
  const surface = new FakeSurface({ app: 'messages', elements: [sendBtn] });
  const confirms = [];
  const ui = { step() {}, confirm: async (...a) => { confirms.push(a); return confirmAnswers.shift() ?? false; } };
  const a = new Agent({ surface, ui, config: cfg, pace: 0, policy: () => perms, streamImpl: alternating(), audit: { record() {} } });
  return { a, surface, confirms };
};
// every run: a tap on Send first, then "done"
const alternating = () => { let n = 0; return async function* () { yield n++ % 2 === 0 ? 'tap #1\n' : 'done "ok"\n'; }; };
const routine = { id: 'r12345678', name: 'Tell Ava', task: 'send Ava hi', mode: 'drive' };

test('a routine whose task needs send with send off is Blocked, exactly like a typed task', async () => {
  const perms = setApp(setApp(base(), 'messages', true), 'directory', true);
  const typed = agentWith(perms, []);
  const t = await typed.a.run(routine.task, { mode: 'drive' });
  const viaRoutine = agentWith(perms, []);
  const r = await runRoutine(routine, (task, opts) => viaRoutine.a.run(task, opts));
  assert.equal(t.ok, false);
  assert.deepEqual({ ok: r.ok, blocked: r.blocked, summary: r.summary }, { ok: t.ok, blocked: t.blocked, summary: t.summary });
  assert.equal(r.blocked.code, 'perm:send');
  assert.equal(viaRoutine.surface.executed.length, 0);
});

test('with send on, a routine asks for a confirmation on every run (no answer is kept between runs)', async () => {
  const perms = setCap(setApp(base(), 'messages', true), 'messages', 'send', true);
  const confirmAnswers = [true, true];
  const { a, surface, confirms } = agentWith(perms, confirmAnswers);
  await runRoutine(routine, (task, opts) => a.run(task, opts));
  await runRoutine(routine, (task, opts) => a.run(task, opts));
  assert.equal(confirms.length, 2, 'ui.confirm is called on each run');
  assert.equal(surface.executed.length, 2);
  // a "no" is a no
  const no = agentWith(perms, [false]);
  const r = await runRoutine(routine, (task, opts) => no.a.run(task, opts));
  assert.equal(r.ok, false);
  assert.equal(no.surface.executed.length, 0);
});

test('runRoutine passes the task and the mode and nothing else; a broken routine does not run', async () => {
  const calls = [];
  const run = (...args) => { calls.push(args); return 'ran'; };
  assert.equal(await runRoutine({ ...routine, confirmed: true, permissions: { pay: true }, key: 'sk-1' }, run), 'ran');
  assert.deepEqual(calls, [['send Ava hi', { mode: 'drive' }]]);
  assert.equal(await runRoutine({ name: 'x', task: '' }, run), undefined);
  assert.equal(calls.length, 1);
});
