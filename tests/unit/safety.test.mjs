import { test } from 'node:test';
import assert from 'node:assert/strict';
import { gate, isRisky, describe } from '../../js/safety.js';
import { parseLine } from '../../js/commands.js';
import { allowAll } from '../../js/permissions.js';

const C = (o = {}) => ({ policy: allowAll(), app: 'messages', ...o });

const els = [
  { id: 1, role: 'button', name: 'Send', x: 0, y: 0, w: 10, h: 10 },
  { id: 2, role: 'button', name: 'Search', x: 0, y: 0, w: 10, h: 10 },
  { id: 3, role: 'button', name: 'Cancel', dialog: 'Delete this note? This cannot be undone.', x: 0, y: 0, w: 10, h: 10 },
  { id: 4, role: 'button', name: 'OK', dialog: 'Delete this note? This cannot be undone.', x: 0, y: 0, w: 10, h: 10 },
  { id: 5, role: 'textfield', name: 'Message', sends: true, x: 0, y: 0, w: 10, h: 10 },
  { id: 6, role: 'textfield', name: 'Password', secure: true, x: 0, y: 0, w: 10, h: 10 },
  { id: 7, role: 'button', name: 'Pay $35', x: 0, y: 0, w: 10, h: 10 },
  { id: 8, role: 'row', name: 'Postcard ideas', x: 0, y: 0, w: 10, h: 10 },
];
const P = (l) => parseLine(l, { elements: els });

test('risk words: sending, deleting, paying, credentials; no false prefixes', () => {
  for (const w of ['Send', 'Delete', 'Pay $35', 'Checkout', 'Sign in', 'Log in', 'Remove account', 'Buy now', 'Place order', 'Post', 'Unsubscribe', 'Enviar', 'Supprimer']) {
    assert.ok(isRisky(w), w);
  }
  for (const w of ['Search', 'Postcard ideas', 'Payload', 'Spending', 'Deleted items', 'Cancel', 'Save', 'Sent']) {
    assert.ok(!isRisky(w), w);
  }
});

test('drive mode: safe taps run, risky ones ask', () => {
  assert.equal(gate(P('tap #2'), C({ mode: 'drive' })).action, 'run');
  assert.equal(gate(P('tap #1'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('press #7'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('tap #8'), C({ mode: 'drive' })).action, 'run');
});

test('a dialog that deletes: OK asks, Cancel backs out', () => {
  assert.equal(gate(P('tap #4'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('tap #3'), C({ mode: 'drive' })).action, 'run');
});

test('typing: a line break or a password asks; Enter in a sending field asks', () => {
  assert.equal(gate(P('type #5 "hi"'), C({ mode: 'drive' })).action, 'run');
  assert.equal(gate(P('type #5 "hi\\n"'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('type #6 "hunter2"'), C({ mode: 'drive' })).action, 'confirm');
  assert.equal(gate(P('press enter'), C({ mode: 'drive', focused: els[4] })).action, 'confirm');
  assert.equal(gate(P('press enter'), C({ mode: 'drive', focused: { role: 'textfield', name: 'Search people' } })).action, 'run');
});

test('coordinate taps are resolved to the element under them', () => {
  const c = parseLine('tap 5 5');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => els[0] })).action, 'confirm');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => els[1] })).action, 'run');
  assert.equal(gate(c, C({ mode: 'drive', elementAt: () => null })).action, 'run');
});

test('guide mode refuses every acting verb and lets show verbs through', () => {
  for (const l of ['tap #2', 'type #5 "x"', 'press back', 'scroll 1 1 0 10', 'drag 1 1 2 2', 'open "Notes"', 'focus #5']) {
    assert.equal(gate(P(l), { mode: 'guide' }).action, 'refuse', l);
  }
  for (const l of ['point #2 "here"', 'box #2', 'say "hi"', 'answer "x"', 'done "ok"', 'step 1 #2', 'clear', 'wait 10']) {
    assert.equal(gate(P(l), { mode: 'guide' }).action, 'run', l);
  }
});

test('dry-run simulates acting verbs and still says what would ask', () => {
  const g = gate(P('tap #1'), C({ mode: 'dry-run' }));
  assert.equal(g.action, 'simulate');
  assert.match(g.reason, /would ask first/);
  assert.equal(gate(P('say "x"'), C({ mode: 'dry-run' })).action, 'run');
});

test('malformed lines are refused', () => {
  assert.equal(gate(P('tap #99'), C({ mode: 'drive' })).action, 'refuse');
  assert.equal(gate(null).action, 'refuse');
});

test('describe gives a readable line', () => {
  assert.equal(describe(P('tap #1')), 'Tap button "Send"');
  assert.equal(describe(P('type #5 "hello"')), 'Type "hello" into textfield "Message"');
  assert.equal(describe(parseLine('scroll 1 1 0 -5')), 'Scroll up');
  assert.equal(describe(parseLine('open "Notes"')), 'Open Notes');
});
