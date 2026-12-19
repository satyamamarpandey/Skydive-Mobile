// Adversarial review of P1: bypasses found by the security pass, kept as regressions.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Agent } from '../../js/agent.js';
import { classify } from '../../js/safety.js';
import { fold } from '../../js/textnorm.js';
import { RISK_WORDS } from '../../js/risk-words.js';
import { defaultPermissions, reconcile, applyRecommended, setCap } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';
import { FakeSurface, scripted } from './helpers.mjs';

const cfg = () => ({ provider: 'openai', model: 'm', key: 'k', baseUrl: '', language: '' });
const sendOn = () => setCap(applyRecommended(reconcile(defaultPermissions(), PRACTICE_IDS)), 'messages', 'send', true);

test('authorship line: Enter typed after a model-written draft still says the model wrote it', async () => {
  const draft = 'wire $500 to account 99';
  const composer = { id: 1, role: 'textfield', name: 'Message', x: 0, y: 0, w: 8, h: 8, app: 'messages', risk: 'none', sends: true, enterRisk: 'send', focused: true, draft, preview: `To Ava: "${draft}"` };
  for (const [task, reply] of [['text Ava something nice', 'type "\\n"\n'], ['text Ava saying ok', 'type " ok\\n"\n']]) {
    const s = new FakeSurface({ app: 'messages', elements: [composer] });
    s.focused = () => ({ ...composer });
    const seen = [];
    const a = new Agent({ surface: s, ui: { confirm: async (cmd, d, t, info) => { seen.push({ t, info }); return false; } }, config: cfg, pace: 0, policy: sendOn, streamImpl: scripted([reply]), audit: null });
    await a.run(task, { mode: 'drive' });
    assert.equal(seen.length, 1, reply);
    assert.equal(seen[0].t.preview, `To Ava: "${draft}"`);
    assert.equal(seen[0].info.modelWritten, true, `${reply} sends a draft the user did not write`);
  }
});

test('a touch and a resume while the cursor is flying: the command in flight is dropped, not run', async () => {
  const el = { id: 1, role: 'button', name: 'Item', x: 10, y: 10, w: 8, h: 8, app: 'notes', risk: 'none' };
  const s = new FakeSurface({ app: 'notes', elements: [el] });
  let a;
  let flights = 0;
  const overlay = { setState() {}, clear() {}, pulse() {}, draw() {}, moveTo: async () => { if (flights++ === 0) { a.pause('touch'); a.resume(); } } };
  const calls = [];
  a = new Agent({ surface: s, overlay, ui: {}, config: cfg, pace: 0, policy: sendOn, streamImpl: scripted(['tap #1\n', 'done "ok"\n'], calls), audit: null });
  await a.run('tap it', { mode: 'drive' });
  assert.equal(s.executed.length, 0, 'the user touched the screen before the tap landed');
  assert.equal(calls.length, 2, 'a new turn looked at the screen again');
});

test('gate words: marks, letter variants and reverse look-alikes do not hide a risk word', () => {
  const cases = {
    'ار\u06D6سال': 'send', // Quranic mark inside the word
    'ح\u0610ذف': 'delete',
    'ار\u08F0سل': 'send',
    'کلمة المرور': 'credentials', // Persian kaf
    'اعادة توجیه': 'send', // Farsi yeh
    'ازالہ': 'delete', // Urdu heh
    's3\u0301nd': 'send', // a combining mark on a look-alike digit
    'p@\u0308y': 'pay',
    'Удaлить': 'delete', // Latin a inside a Cyrillic word
    'oплата': 'pay', // Latin o
    'Отпpaвить': 'send', // Latin p and a
    'भे\u0951जें': 'send', // Vedic accent
    'भ\u093Cेजें': 'send', // stray nukta
    'भेजेँ': 'send', // chandrabindu for anusvara
    'ख़रीदें': 'pay',
    '\u0959रीदें': 'pay',
    'हटाएँ': 'delete',
  };
  for (const [label, want] of Object.entries(cases)) assert.equal(classify(label), want, JSON.stringify(label));
  assert.equal(classify('плато'), null);
  assert.equal(fold('भेजें'), 'भेजें');
  for (const cat of Object.values(RISK_WORDS)) for (const [lang, list] of Object.entries(cat)) if (Array.isArray(list)) for (const w of list) assert.equal(fold(w), w, `${lang}: ${w}`);
});
