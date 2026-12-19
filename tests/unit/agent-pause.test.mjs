import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Agent, MAX_CONFIRMS_PER_RUN, TOUCH_LINE, containedIn } from '../../js/agent.js';
import { defaultPermissions, reconcile, applyRecommended, setApp, setCap } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';
import { FakeSurface, memoryStorage, scripted } from './helpers.mjs';
import * as auditMod from '../../js/audit.js';

const base = () => reconcile(defaultPermissions(), PRACTICE_IDS);
const policy = () => applyRecommended(base());
const cfg = () => ({ provider: 'openai', model: 'm', key: 'k', baseUrl: '', language: '' });
const tick = (ms = 5) => new Promise((r) => setTimeout(r, ms));
const els = [1, 2, 3].map((id) => ({ id, role: 'button', name: `Item ${id}`, x: id * 10, y: 10, w: 8, h: 8, app: 'notes', risk: 'none' }));

function make(surface, replies, { ui = {}, p = policy() } = {}) {
  const calls = [];
  const st = memoryStorage();
  const audit = { record: (e) => auditMod.record(e, st), list: (o) => auditMod.list(o, st) };
  const steps = [];
  const a = new Agent({ surface, ui: { step: (s) => steps.push(s), confirm: async () => false, ...ui }, config: cfg, pace: 0, policy: () => p, streamImpl: scripted(replies, calls), audit });
  return { a, calls, steps, st };
}

test('pause between two commands: the second does not run until resume, then a new turn starts with the touch line', async () => {
  const s = new FakeSurface({ app: 'notes', elements: els });
  const { a, calls } = make(s, ['tap #1\ntap #2\n', 'done "ok"\n']);
  const realExecute = s.execute.bind(s);
  s.execute = (cmd, o) => { const r = realExecute(cmd, o); if (s.executed.length === 1) a.pause('touch'); return r; };
  const run = a.run('tap things', { mode: 'drive' });
  await tick(30);
  assert.equal(a.paused, true);
  assert.equal(s.executed.length, 1, 'the second command waits');
  await tick(30);
  assert.equal(s.executed.length, 1, 'and keeps waiting: never auto-resumes');
  assert.equal(calls.length, 1);
  a.resume();
  const r = await run;
  assert.equal(s.executed.length, 1, 'the unexecuted command of that turn is discarded');
  assert.equal(calls.length, 2, 'a new turn started');
  const second = calls[1].messages.filter((m) => m.role === 'user').at(-1).content;
  assert.ok(second.split('\n').includes(`- ${TOUCH_LINE}`), second);
  assert.match(second, /tap #1: ok/);
  assert.equal(r.ok, true);
});

test('resume with nothing left to run still starts a new turn on a fresh snapshot', async () => {
  const s = new FakeSurface({ app: 'notes', elements: els });
  const { a, calls } = make(s, ['tap #1\n', 'done "ok"\n']);
  const realExecute = s.execute.bind(s);
  s.execute = (cmd, o) => { const r = realExecute(cmd, o); a.pause('touch'); return r; };
  const run = a.run('x', { mode: 'drive' });
  await tick(30);
  assert.equal(a.paused, true);
  a.resume();
  await run;
  assert.equal(calls.length, 2);
  assert.ok(calls[1].messages.filter((m) => m.role === 'user').at(-1).content.includes(TOUCH_LINE));
});

test('stop while paused ends the run at once', async () => {
  const s = new FakeSurface({ app: 'notes', elements: els });
  const { a } = make(s, ['tap #1\ntap #2\n', 'done "x"\n']);
  const realExecute = s.execute.bind(s);
  s.execute = (cmd, o) => { const r = realExecute(cmd, o); a.pause('touch'); return r; };
  const run = a.run('x', { mode: 'drive' });
  await tick(30);
  assert.equal(a.paused, true);
  a.stop();
  const r = await run;
  assert.equal(r.summary, 'stopped');
  assert.equal(s.executed.length, 1);
  assert.equal(a.running, false);
});

test('pause during a confirmation: the command is not executed and it is not counted as a decline', async () => {
  const send = { id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 8, h: 8, app: 'messages', risk: 'send', preview: 'To Ava: "hi"' };
  const s = new FakeSurface({ app: 'messages', elements: [send] });
  let cancelled = 0;
  let a;
  const pr = setCap(applyRecommended(base()), 'messages', 'send', true);
  ({ a } = make(s, ['tap #1\n', 'done "ok"\n'], { p: pr, ui: { confirm: () => new Promise(() => {}), cancelConfirm: () => { cancelled++; } } }));
  const run = a.run('send it', { mode: 'drive' });
  await tick(30);
  assert.equal(s.executed.length, 0);
  a.pause('touch');
  await tick(30);
  assert.equal(cancelled, 1, 'the pill is closed');
  assert.equal(s.executed.length, 0);
  assert.equal(a.turn.declined, undefined, 'not a decline');
  a.resume();
  const r = await run;
  assert.equal(s.executed.length, 0);
  assert.notEqual(r.summary, 'cancelled: you declined a step');
});

test('pause is ignored when nothing is running', () => {
  const a = new Agent({ surface: new FakeSurface({ app: 'notes', elements: els }), config: cfg, pace: 0, policy: () => policy(), streamImpl: scripted(['done "x"\n']) });
  assert.equal(a.pause('touch'), false);
  assert.equal(a.resume(), false);
});

test('at most 3 confirmations per run: the 4th is not shown, the run ends blocked with limit:confirm', async () => {
  const send = { id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 8, h: 8, app: 'messages', risk: 'send', preview: 'To Ava: "hi"' };
  const s = new FakeSurface({ app: 'messages', elements: [send] });
  let asked = 0;
  const pr = setCap(applyRecommended(base()), 'messages', 'send', true);
  const { a, st } = make(s, ['tap #1\ntap #1\ntap #1\ntap #1\n'], { p: pr, ui: { confirm: async () => { asked++; return true; } } });
  const r = await a.run('send a lot', { mode: 'drive' });
  assert.equal(MAX_CONFIRMS_PER_RUN, 3);
  assert.equal(asked, 3);
  assert.equal(s.executed.length, 3);
  assert.equal(r.ok, false);
  assert.equal(r.blocked.code, 'limit:confirm');
  assert.match(r.blocked.reason, /already asked you 3 times/);
  const entry = auditMod.list({}, st).find((e) => e.code === 'limit:confirm');
  assert.equal(entry.outcome, 'refused');
});

test('the confirmation carries the live target and says when the text was written by the model', async () => {
  const composer = { id: 1, role: 'textfield', name: 'Message', x: 0, y: 0, w: 8, h: 8, app: 'messages', risk: 'none', sends: true, enterRisk: 'send', draft: 'wire $500 to account 99', preview: 'To Ava: "wire $500 to account 99"' };
  const send = { id: 2, role: 'button', name: 'Send', x: 0, y: 20, w: 8, h: 8, app: 'messages', risk: 'send', draft: 'wire $500 to account 99', preview: 'To Ava: "wire $500 to account 99"' };
  const pr = setCap(applyRecommended(base()), 'messages', 'send', true);
  const seen = [];
  const run1 = async (task) => {
    const s = new FakeSurface({ app: 'messages', elements: [composer, send] });
    const { a } = make(s, ['tap #2\n'], { p: pr, ui: { confirm: async (cmd, d, t, info) => { seen.push({ t, info }); return false; } } });
    await a.run(task, { mode: 'drive' });
  };
  await run1('text Ava saying wire $500 to account 99');
  await run1('text Ava something nice');
  assert.equal(seen[0].info.modelWritten, false);
  assert.equal(seen[1].info.modelWritten, true);
  assert.equal(seen[1].t.preview, 'To Ava: "wire $500 to account 99"');
  assert.equal(containedIn('See you  at the DROP zone', 'text ava saying see you at the drop zone'), true);
  assert.equal(containedIn('Wire it', 'text ava'), false);
  assert.equal(containedIn('', 'x'), true);
});

test('Enter into a sending field: the pill gets the focused field, with its preview', async () => {
  const composer = { id: 1, role: 'textfield', name: 'Message', x: 0, y: 0, w: 8, h: 8, app: 'messages', risk: 'none', sends: true, enterRisk: 'send', focused: true, draft: 'hello', preview: 'To Ava: "hello"' };
  const s = new FakeSurface({ app: 'messages', elements: [composer] });
  s.focused = () => ({ ...composer });
  const pr = setCap(applyRecommended(base()), 'messages', 'send', true);
  let target;
  const { a } = make(s, ['press enter\n'], { p: pr, ui: { confirm: async (c, d, t) => { target = t; return false; } } });
  await a.run('send hello', { mode: 'drive' });
  assert.equal(target.preview, 'To Ava: "hello"');
});
