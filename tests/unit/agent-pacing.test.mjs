import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Agent } from '../../js/agent.js';
import { defaultPermissions, reconcile, setApp } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';
import { FakeSurface } from './helpers.mjs';

const policy = () => ['directory', 'messages', 'shop'].reduce((q, id) => setApp(q, id, true), reconcile(defaultPermissions(), PRACTICE_IDS));
const els = [1, 2, 3].map((id) => ({ id, role: 'app', name: `A${id}`, x: id * 10, y: 10, w: 20, h: 20, app: 'home', risk: 'none', opens: ['directory', 'messages', 'shop'][id - 1] }));
const cfg = () => ({ provider: 'openai', model: 'm', key: 'k', baseUrl: '', language: '' });
const oneChunk = (text) => async function* () { yield text; };

function setup({ pace, fly, reply, mode = 'guide' }) {
  const moves = [];
  const sleeps = [];
  const overlay = {
    moveTo: async (x, y, label, ms) => { moves.push(ms); },
    setState() {}, setLabel() {}, draw: () => ({ x: 5, y: 5 }), pulse() {}, clear() {}, setSize() {},
  };
  const a = new Agent({ surface: new FakeSurface({ app: 'home', elements: els }), overlay, ui: {}, config: cfg, pace, fly, policy, streamImpl: oneChunk(reply), audit: { record() {} } });
  a._sleep = async (ms) => { sleeps.push(ms); };
  return { a, moves, sleeps, mode };
}

test('three commands in one chunk pause once, not three times', async () => {
  const { a, sleeps } = setup({ pace: 220, fly: 180, reply: 'box #1\ncircle #2\npoint #3\n' });
  await a.run('show me', { mode: 'guide' });
  assert.deepEqual(sleeps, [220]);
});

test('the fly time is passed to every companion move', async () => {
  const { a, moves } = setup({ pace: 220, fly: 123, reply: 'box #1\npoint #2\n' });
  await a.run('show me', { mode: 'guide' });
  assert.ok(moves.length >= 2);
  assert.ok(moves.every((ms) => ms === 123), JSON.stringify(moves));
});

test('instant pace: no pause and fly 0', async () => {
  const { a, moves, sleeps } = setup({ pace: 0, fly: 0, reply: 'box #1\npoint #2\n' });
  await a.run('show me', { mode: 'guide' });
  assert.ok(sleeps.every((s) => !s));
  assert.ok(moves.every((ms) => ms === 0));
});

test('a command alone in its chunk still pauses', async () => {
  const { a, sleeps } = setup({ pace: 50, fly: 10, reply: 'box #1\n' });
  await a.run('show me', { mode: 'guide' });
  assert.deepEqual(sleeps, [50]);
});

test('Overlay.moveTo with 0 ms resolves without a timer', async () => {
  // A minimal DOM stand-in: only what Overlay.moveTo touches.
  const { Overlay } = await import('../../js/overlay.js');
  const proto = Overlay.prototype;
  const style = {};
  const self = { w: 360, h: 720, companion: { style, classList: { toggle() {} } }, setLabel() {} };
  let timers = 0;
  const real = globalThis.setTimeout;
  globalThis.setTimeout = (...args) => { timers++; return real(...args); };
  try {
    await proto.moveTo.call(self, 180, 360, '', 0);
  } finally { globalThis.setTimeout = real; }
  assert.equal(timers, 0);
  assert.equal(style.transitionDuration, '0ms');
});
