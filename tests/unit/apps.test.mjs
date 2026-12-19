import { test } from 'node:test';
import assert from 'node:assert/strict';
import { resolveApp, APP_CAPS, DEFAULT_ON, HIGH_RISK, PRACTICE_IDS, REAL_CATALOG, slug, CAPS } from '../../js/apps.js';

test('resolveApp: loose names, home, and unknown', () => {
  assert.equal(resolveApp('messages'), 'messages');
  assert.equal(resolveApp('Messages app'), 'messages');
  assert.equal(resolveApp('sms'), 'messages');
  assert.equal(resolveApp('contacts'), 'directory');
  assert.equal(resolveApp('store'), 'shop');
  assert.equal(resolveApp('home screen'), 'home');
  assert.equal(resolveApp('dir'), 'directory');
  assert.equal(resolveApp('zzz'), null);
  assert.equal(resolveApp(''), null);
  assert.equal(resolveApp(undefined), null);
});

test('capabilities: defaults are subsets of what each app offers; no high-risk default', () => {
  for (const id of PRACTICE_IDS) {
    assert.ok(DEFAULT_ON[id].every((c) => APP_CAPS[id].includes(c)), id);
    assert.ok(APP_CAPS[id].every((c) => CAPS[c]), id);
    assert.ok(DEFAULT_ON[id].every((c) => !HIGH_RISK.has(c)), `${id} defaults a high-risk capability`);
  }
  for (const c of ['send', 'call', 'delete', 'pay', 'camera', 'microphone']) assert.ok(HIGH_RISK.has(c), c);
  for (const c of ['read', 'act', 'settings']) assert.ok(!HIGH_RISK.has(c), c);
});

test('real catalog: sensitive entries and valid slugs', () => {
  const names = REAL_CATALOG.map((c) => c.name);
  for (const n of ['WhatsApp', 'Gmail', 'My bank', 'PayPal', 'Password manager', 'Health']) assert.ok(names.includes(n), n);
  assert.ok(REAL_CATALOG.find((c) => c.name === 'My bank').sensitive);
  assert.ok(!REAL_CATALOG.find((c) => c.name === 'WhatsApp').sensitive);
  for (const c of REAL_CATALOG) assert.match(c.id, /^[a-z0-9][a-z0-9-]{0,39}$/);
  assert.equal(new Set(REAL_CATALOG.map((c) => c.id)).size, REAL_CATALOG.length);
  assert.equal(slug('  Évernote!! '), 'evernote');
  assert.equal(slug('日本語'), 'app');
});
