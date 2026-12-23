// The AuthLatch (docs/ACCOUNTS-SPEC.md 5): counter, grace, release once, listeners, no imports.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createAuthLatch, GRACE_MS } from '../../js/account-latch.js';

const fakeTimers = () => {
  let now = 0; const q = [];
  return { st: (fn, ms) => { const t = { fn, at: now + ms }; q.push(t); return t; }, ct: (t) => { const i = q.indexOf(t); if (i >= 0) q.splice(i, 1); }, tick: (ms) => { now += ms; for (const t of [...q]) if (t.at <= now) { q.splice(q.indexOf(t), 1); t.fn(); } } };
};

test('held while any handle is held; two screens need two releases', () => {
  const l = createAuthLatch();
  assert.equal(l.held(), false);
  const a = l.acquire('signin'); const b = l.acquire('credential');
  assert.deepEqual(l.reasons(), ['signin', 'credential']);
  a.release();
  assert.equal(l.held(), true);
  b.release();
  assert.equal(l.held(), false);
});

test('release is idempotent: a second release cannot drop another handle', () => {
  const l = createAuthLatch();
  const a = l.acquire('a'); const b = l.acquire('b');
  a.release(); a.release(); a.release();
  assert.equal(l.held(), true);
  b.release();
  assert.equal(l.held(), false);
});

test('a credential request keeps the latch for a grace period after it returns (2 s)', () => {
  const T = fakeTimers();
  const l = createAuthLatch({ setTimeout: T.st, clearTimeout: T.ct });
  const h = l.acquire('google');
  h.release({ graceMs: GRACE_MS });
  assert.equal(GRACE_MS, 2000);
  assert.equal(l.held(), true);
  T.tick(1999);
  assert.equal(l.held(), true);
  T.tick(1);
  assert.equal(l.held(), false);
});

test('listeners hear changes only, and a throwing listener cannot break the latch', () => {
  const l = createAuthLatch();
  const seen = [];
  l.onChange(() => { throw new Error('boom'); });
  const off = l.onChange((v) => seen.push(v));
  const a = l.acquire('a'); const b = l.acquire('b');
  b.release(); a.release();
  assert.deepEqual(seen, [true, false]);
  off();
  l.acquire('c').release();
  assert.deepEqual(seen, [true, false]);
});

test('reset drops everything', () => {
  const T = fakeTimers();
  const l = createAuthLatch({ setTimeout: T.st, clearTimeout: T.ct });
  l.acquire('a'); const g = l.acquire('g'); g.release({ graceMs: 5000 });
  l.reset();
  assert.equal(l.held(), false);
});

test('the latch file imports nothing (it must work without any other account code)', async () => {
  const src = await readFile(new URL('../../js/account-latch.js', import.meta.url), 'utf8');
  assert.doesNotMatch(src, /^\s*import\b/m);
  assert.doesNotMatch(src, /\bimport\s*\(/);
});
