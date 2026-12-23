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
  assert.deepEqual(JSON.parse(st.m.get('updraft.settings.v2')).keys, {}, 'schema 5: a plaintext key is never written');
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

import { migrate2to3 } from '../../js/store.js';

const raw = (st) => JSON.parse(st.m.get('updraft.settings.v2'));

test('schema 3: with the switch off no key reaches disk; with it on the key round-trips', () => {
  const st = memoryStorage();
  const s = load(st);
  assert.equal(SCHEMA, 6);
  assert.equal(s.rememberKeys, false);
  s.keys.openai = 'sk-secret-key-value';
  save(s, st);
  assert.deepEqual(raw(st).keys, {});
  assert.equal(s.keys.openai, 'sk-secret-key-value', 'the in-memory copy is untouched');
  s.rememberKeys = true;
  save(s, st);
  assert.deepEqual(raw(st).keys, {}, 'P2: even with the switch on, plaintext never reaches disk (the vault seals it)');
  assert.equal(load(st).keys.openai, undefined);
});

test('a risky origin never writes keys, and load() drops rememberKeys but keeps keys in memory', () => {
  const st = memoryStorage();
  const s = load(st);
  s.keys.openai = 'sk-secret-key-value';
  s.rememberKeys = true;
  save(s, st, { risky: true });
  assert.deepEqual(raw(st).keys, {});
  st.setItem('updraft.settings.v2', JSON.stringify({ schema: 3, rememberKeys: true, keys: { openai: 'sk-secret-key-value' } }));
  const l = load(st, { risky: true });
  assert.equal(l.rememberKeys, false);
  assert.equal(l.keys.openai, 'sk-secret-key-value');
  save(l, st, { risky: true });
  assert.deepEqual(raw(st).keys, {});
});

test('migrate2to3: keys present means remember on and a notice; none means off', () => {
  const a = migrate2to3({ schema: 2, keys: { openai: 'k' } });
  assert.equal(a.schema, 3);
  assert.equal(a.rememberKeys, true);
  assert.deepEqual(a.notices, ['keys-remembered']);
  const b = migrate2to3({ schema: 2, keys: {} });
  assert.equal(b.rememberKeys, false);
  assert.deepEqual(b.notices, []);
  assert.equal(migrate2to3({ schema: 2 }).rememberKeys, false);
  for (const hostile of [{ schema: 2, keys: 5 }, { schema: 2, keys: [1], notices: 'x' }, { schema: 2, keys: { a: 1 } }, null, 7]) {
    assert.doesNotThrow(() => migrate2to3(hostile));
  }
  assert.equal(migrate2to3({ schema: 2, keys: { a: 1 } }).rememberKeys, false, 'non-string keys do not count');
});

test('migrate2to3 is idempotent', () => {
  for (const blob of [{ schema: 2, keys: { openai: 'k' } }, { schema: 2 }, {}]) {
    const once = migrate2to3(blob);
    assert.deepEqual(migrate2to3(once), once);
  }
});

test('a schema-2 blob loads, keeps its key, and is told once; unknown notices are dropped', () => {
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 2, provider: 'openai', keys: { openai: 'sk-old' } }) });
  const s = load(st);
  assert.equal(s.schema, 6);
  assert.equal(s.keys.openai, 'sk-old');
  assert.equal(s.rememberKeys, true);
  assert.deepEqual(s.notices, ['keys-remembered']);
  const t = load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 3, notices: ['keys-remembered', 'nope', 5, 'keys-remembered'] }) }));
  assert.deepEqual(t.notices, ['keys-remembered']);
  assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 3, rememberKeys: 'yes' }) })).rememberKeys, false);
});

test('schema 99 is left alone; forgetKeys also turns remember off', async () => {
  const newer = JSON.stringify({ schema: 99, keys: { openai: 'k' } });
  const st = memoryStorage({ 'updraft.settings.v2': newer });
  const s = load(st);
  save({ ...s, rememberKeys: true }, st);
  assert.equal(st.m.get('updraft.settings.v2'), newer);
  const { forgetKeys } = await import('../../js/store.js');
  const f = forgetKeys({ keys: { a: 'b' }, consented: { a: 'h' }, rememberKeys: true });
  assert.equal(f.rememberKeys, false);
  assert.deepEqual(f.keys, {});
});

test('adoptRemember: another tab turning "remember" off (or clearing storage) stops this tab writing keys back (I13)', async () => {
  const { adoptRemember, save: saveS, SCHEMA: S } = await import('../../js/store.js');
  const mem = () => ({ schema: S, rememberKeys: true, keys: { custom: 'sk-test-key-abcdef123456' } });
  const disk = new Map();
  const storage = { getItem: (k) => disk.get(k) ?? null, setItem: (k, v) => disk.set(k, v), removeItem: (k) => disk.delete(k) };

  const a = adoptRemember(mem(), JSON.stringify({ schema: S, rememberKeys: false, keys: {} }));
  assert.equal(a.rememberKeys, false);
  saveS(a, storage);
  assert.deepEqual(JSON.parse(disk.get('updraft.settings.v2')).keys, {});

  assert.equal(adoptRemember(mem(), null).rememberKeys, false, 'storage cleared');
  assert.equal(adoptRemember(mem(), 'not json').rememberKeys, false, 'corrupt');
  assert.equal(adoptRemember(mem(), JSON.stringify({ schema: S, rememberKeys: true, keys: {} })).rememberKeys, true, 'still on elsewhere');
  const off = { schema: S, rememberKeys: false, keys: {} };
  assert.equal(adoptRemember(off, JSON.stringify({ schema: S, rememberKeys: true, keys: { custom: 'x' } })).rememberKeys, false, 'never turns it on');
  assert.deepEqual(off.keys, {}, 'never takes keys from the other tab');
});

import { migrate3to4 } from '../../js/store.js';

test('migrate3to4: remote custom servers are removed with their consent, key and selection', () => {
  const blob = {
    schema: 3, provider: 'custom', keys: { custom: 'k1', openai: 'k2', ollama: 'k3' }, consented: { custom: 'llm.example', openai: 'api.openai.com', ollama: 'localhost:11434' },
    baseUrls: { custom: 'https://llm.example/v1', ollama: 'http://localhost:11434/v1', openai: 'https://proxy.example/v1' }, notices: [],
  };
  const m = migrate3to4(blob);
  assert.equal(m.schema, 4);
  assert.deepEqual(m.baseUrls, { ollama: 'http://localhost:11434/v1' });
  assert.equal(m.provider, 'demo');
  assert.equal(m.keys.custom, undefined);
  assert.equal(m.keys.openai, 'k2', 'a hosted key stays');
  assert.equal(m.keys.ollama, 'k3', 'a kept local server keeps its key');
  assert.deepEqual(m.consented, { ollama: 'localhost:11434' });
  assert.deepEqual(m.notices, ['remote-server-removed']);
  assert.equal(blob.schema, 3, 'the input is not mutated');
});

test('migrate3to4: a typical local blob, an empty blob and hostile values', () => {
  const local = { schema: 3, provider: 'custom', baseUrls: { custom: 'http://127.0.0.1:1234/v1' }, consented: { custom: '127.0.0.1:1234' }, keys: {}, notices: [] };
  assert.deepEqual(migrate3to4(local), { ...local, schema: 4 });
  assert.deepEqual(migrate3to4({ schema: 3 }), { schema: 4, provider: undefined, baseUrls: {}, consented: {}, keys: {}, notices: [] });
  for (const hostile of [{ schema: 3, baseUrls: 5, consented: [], keys: 'x', notices: 'y' }, { schema: 3, baseUrls: { custom: { a: 1 }, __proto__: { x: 1 }, constructor: 'http://localhost/' } }, { schema: 3, baseUrls: { custom: 'http://localhost.evil.test/', ollama: 'http://[::1]:1/', x: 'http://localhost/' } }]) {
    const m = migrate3to4(hostile);
    assert.equal(m.schema, 4);
    assert.deepEqual(m.baseUrls, {});
  }
  assert.equal(migrate3to4(null), null);
  assert.deepEqual(migrate3to4({ schema: 4, baseUrls: { custom: 'https://x/' } }).baseUrls, { custom: 'https://x/' }, 'a schema-4 blob is not touched by the migration (load() still sanitises it)');
});

test('migrate3to4 is idempotent, and load() never keeps a non-local address', () => {
  const blob = { schema: 3, provider: 'custom', baseUrls: { custom: 'https://llm.example/v1' }, keys: { custom: 'k' }, consented: { custom: 'llm.example' } };
  const once = migrate3to4(blob);
  assert.deepEqual(migrate3to4(once), once);
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 4, provider: 'custom', baseUrls: { custom: 'https://llm.example/v1', openai: 'http://localhost:1/' } }) });
  const s = load(st);
  assert.deepEqual(s.baseUrls, {});
  const t = load(memoryStorage({ 'updraft.settings.v2': JSON.stringify(blob) }));
  assert.equal(t.provider, 'demo');
  assert.deepEqual(t.notices, ['remote-server-removed']);
  assert.equal(t.consented.custom, undefined);
  assert.equal(t.keys.custom, undefined);
});

test('VW1: the streaming settings default to on, round-trip, and anything but false counts as on', () => {
  assert.equal(DEFAULTS.stream, true);
  assert.equal(DEFAULTS.earlyOpen, true);
  const st = memoryStorage({});
  const s = load(st);
  assert.equal(s.stream, true);
  assert.equal(s.earlyOpen, true);
  s.stream = false;
  s.earlyOpen = false;
  save(s, st);
  const again = load(st);
  assert.equal(again.stream, false);
  assert.equal(again.earlyOpen, false);
  for (const junk of [undefined, null, 'no', 0, {}]) {
    const blob = { schema: SCHEMA, stream: junk, earlyOpen: junk };
    const t = memoryStorage({ 'updraft.settings.v2': JSON.stringify(blob) });
    const r = load(t);
    assert.equal(r.stream, true, `stream ${String(junk)}`);
    assert.equal(r.earlyOpen, true, `earlyOpen ${String(junk)}`);
  }
});
