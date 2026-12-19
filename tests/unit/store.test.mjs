import { test } from 'node:test';
import assert from 'node:assert/strict';
import { load, save, DEFAULTS, SCHEMA } from '../../js/store.js';
import { memoryStorage } from './helpers.mjs';
import { defaultPermissions, setApp, reconcile } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';

test('v1 blob is migrated: key kept, consent and permissions reset, v1 removed', () => {
  const st = memoryStorage({
    'updraft.settings.v1': JSON.stringify({ provider: 'openai', keys: { openai: 'sk-test' }, models: { openai: 'm' }, mode: 'guide', onboarded: true, pace: 'fast', consented: { openai: true } }),
  });
  const s = load(st);
  assert.equal(s.schema, SCHEMA);
  assert.equal(s.keys.openai, 'sk-test');
  assert.equal(s.provider, 'openai');
  assert.equal(s.mode, 'guide');
  assert.equal(s.onboarded, true);
  assert.deepEqual(s.consented, {});
  assert.deepEqual(s.permissions, defaultPermissions());
  assert.equal(s.permsOnboarded, false);
  assert.ok(st.m.has('updraft.settings.v2'));
  assert.ok(!st.m.has('updraft.settings.v1'), 'the old copy of the key must be gone');
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keys.openai, 'sk-test');
});

test('corrupt JSON gives defaults; a newer schema is left untouched', () => {
  const bad = memoryStorage({ 'updraft.settings.v2': '{nope' });
  assert.deepEqual(load(bad), DEFAULTS);
  const newer = JSON.stringify({ schema: 99, provider: 'openai', keys: { openai: 'k' } });
  const st = memoryStorage({ 'updraft.settings.v2': newer });
  const s = load(st);
  assert.deepEqual(s, DEFAULTS);
  save({ ...s, provider: 'demo' }, st); // must not clobber the newer version's data
  assert.equal(st.m.get('updraft.settings.v2'), newer);
});

test('round trip keeps permissions and normalises hostile stored values', () => {
  const st = memoryStorage();
  const s = load(st);
  s.permissions = setApp(reconcile(s.permissions, PRACTICE_IDS), 'notes', true);
  s.consented.openai = 'api.openai.com';
  save(s, st);
  const again = load(st);
  assert.equal(again.permissions.practice.notes.enabled, true);
  assert.equal(again.consented.openai, 'api.openai.com');
  st.setItem('updraft.settings.v2', JSON.stringify({ schema: 2, consented: { openai: true }, permissions: { practice: { notes: { enabled: 'true' } } }, keys: 5 }));
  const h = load(st);
  assert.deepEqual(h.consented, {}, 'a boolean consent from an old build does not count');
  assert.equal(h.permissions.practice.notes?.enabled ?? false, false);
  assert.deepEqual(h.keys, {});
});

test('a corrupt or unknown provider / models / baseUrls is sanitised on load', () => {
  const st = memoryStorage({
    'updraft.settings.v2': JSON.stringify({ schema: 2, provider: 'evil-llm', models: { openai: 5, nope: 'x', custom: 'm' }, baseUrls: { custom: { a: 1 } }, keys: { openai: 'k' } }),
  });
  const s = load(st);
  assert.equal(s.provider, 'demo');
  assert.deepEqual(s.models, { custom: 'm' });
  assert.deepEqual(s.baseUrls, {});
  assert.equal(s.keys.openai, 'k');
  for (const bad of [null, 7, ['x'], { x: 1 }]) {
    assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 2, provider: bad }) })).provider, 'demo');
  }
  assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 2, provider: 'constructor' }) })).provider, 'demo');
  assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 2, provider: 'openai' }) })).provider, 'openai');
});
