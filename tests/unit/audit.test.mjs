import { test } from 'node:test';
import assert from 'node:assert/strict';
import { record, list, clear, auditDescribe, MAX_ENTRIES } from '../../js/audit.js';
import { parseLine } from '../../js/commands.js';
import { memoryStorage } from './helpers.mjs';

test('the ring keeps the newest 300 entries, newest first', () => {
  const st = memoryStorage();
  for (let i = 0; i < 320; i++) record({ app: i % 2 ? 'notes' : 'shop', desc: `n${i}` }, st);
  const all = list({ limit: 1000 }, st);
  assert.equal(all.length, MAX_ENTRIES);
  assert.equal(all[0].desc, 'n319');
  assert.equal(all.at(-1).desc, 'n20');
  assert.ok(list({ app: 'notes', limit: 5 }, st).every((e) => e.app === 'notes'));
  assert.equal(list({ app: 'notes', limit: 5 }, st).length, 5);
  clear(st);
  assert.deepEqual(list({}, st), []);
});

test('auditDescribe never stores typed text or private content', () => {
  const els = [{ id: 5, role: 'textfield', name: 'Message', sens: true }, { id: 6, role: 'button', name: 'Send' }];
  const typed = auditDescribe(parseLine('type #5 "secret text"', { elements: els }));
  assert.match(typed, /11 characters/);
  assert.doesNotMatch(typed, /secret/);
  assert.match(typed, /\[content\]/);
  assert.equal(auditDescribe(parseLine('tap #6', { elements: els })), 'Tap button "Send"');
  assert.equal(auditDescribe(parseLine('tap 3 4'), { role: 'row', name: 'Ava: private', sens: true }), 'Tap row "[content]"');
  assert.equal(auditDescribe(parseLine('say "my password is hunter2"')), 'Say');
  assert.doesNotMatch(auditDescribe(parseLine('answer "hunter2"')), /hunter2/);
});

test('record swallows storage errors', () => {
  const boom = { getItem() { throw new Error('x'); }, setItem() { throw new Error('quota'); } };
  assert.doesNotThrow(() => record({ desc: 'x' }, boom));
  assert.deepEqual(list({}, boom), []);
  assert.doesNotThrow(() => record({ desc: 'x' }, undefined));
});
