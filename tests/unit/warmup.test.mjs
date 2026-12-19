import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createWarmup } from '../../js/warmup.js';

function setup(minGapMs) {
  const calls = [];
  let t = 1000;
  const warm = createWarmup({ fetchImpl: async (url, init) => { calls.push({ url, init }); return new Response(''); }, now: () => t, minGapMs });
  return { warm, calls, tick: (ms) => { t += ms; } };
}
const ok = { provider: 'openai', base: '', consentedHost: 'api.openai.com', saveData: false };

test('warm-up: a plain no-cors GET to /models, no key, no custom header', () => {
  const { warm, calls } = setup();
  assert.equal(warm(ok), true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, 'https://api.openai.com/v1/models');
  const { method, mode, credentials, cache, referrerPolicy, headers, body } = calls[0].init;
  assert.deepEqual({ method, mode, credentials, cache, referrerPolicy }, { method: 'GET', mode: 'no-cors', credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer' });
  assert.equal(headers, undefined);
  assert.equal(body, undefined);
});

test('warm-up: skipped for demo, local servers, no consent, a different host, Save-Data', () => {
  const { warm, calls } = setup();
  assert.equal(warm({ ...ok, provider: 'demo' }), false);
  assert.equal(warm({ ...ok, provider: 'ollama', consentedHost: 'localhost:11434' }), false);
  assert.equal(warm({ ...ok, provider: 'custom', consentedHost: 'localhost:1234' }), false);
  assert.equal(warm({ ...ok, consentedHost: undefined }), false);
  assert.equal(warm({ ...ok, consentedHost: 'api.anthropic.com' }), false);
  assert.equal(warm({ ...ok, saveData: true }), false);
  assert.equal(warm({ ...ok, base: 'https://evil.test/v1' }), false);
  assert.equal(warm({ ...ok, provider: 'nope' }), false);
  assert.equal(calls.length, 0);
});

test('warm-up: once per host inside the gap, again after it; errors are swallowed', async () => {
  const { warm, calls, tick } = setup(60000);
  assert.equal(warm(ok), true);
  tick(1000);
  assert.equal(warm(ok), false);
  assert.equal(warm({ ...ok, provider: 'anthropic', consentedHost: 'api.anthropic.com' }), true, 'another host has its own gap');
  tick(60000);
  assert.equal(warm(ok), true);
  assert.equal(calls.length, 3);
  const bad = createWarmup({ fetchImpl: () => { throw new Error('offline'); }, now: () => 1 });
  assert.doesNotThrow(() => bad(ok));
  const rejecting = createWarmup({ fetchImpl: () => Promise.reject(new Error('offline')), now: () => 1 });
  rejecting(ok);
  await new Promise((r) => setTimeout(r, 5));
});
