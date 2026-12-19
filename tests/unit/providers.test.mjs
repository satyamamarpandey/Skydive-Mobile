import { test, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { redact, speedHints, stream, _resetHintMemory } from '../../js/providers.js';

beforeEach(() => _resetHintMemory());

test('redact: each pattern and the literal key', () => {
  const key = 'zzzz-literal-key-1234';
  assert.equal(redact(`oops ${key} here`, key), 'oops [redacted] here');
  assert.equal(redact('short abc', 'abc'), 'short abc', 'keys under 8 chars are not blanket-replaced');
  for (const s of ['sk-ant-api03-abcdefghij', 'sk-or-v1-abcdefghij', 'sk-abcdefghijklmnopqrstuv', 'AIzaSyabcdefghijklmnopqrstuvwxyz', 'Bearer abcdefghijkl.mnop', 'api_key: abcdefghijkl1234', 'x-api-key=abcdefghijkl1234', 'Authorization: abcdefghijkl1234']) {
    const out = redact(`error ${s} end`, '');
    assert.match(out, /\[redacted\]/, s);
    assert.doesNotMatch(out, /abcdefghij/, s);
  }
  assert.equal(redact('plain text with sk-short', ''), 'plain text with sk-short');
  assert.equal(redact(undefined, 'x'), '');
});

const res = (status, body, { sse = false } = {}) => ({
  ok: status >= 200 && status < 300,
  status,
  json: async () => (typeof body === 'string' ? JSON.parse(body) : body),
  text: async () => String(body),
  body: sse ? new ReadableStream({ start(c) { c.enqueue(new TextEncoder().encode(body)); c.close(); } }) : null,
});
const oai = (...texts) => res(200, `${texts.map((t) => `data: ${JSON.stringify({ choices: [{ delta: { content: t } }] })}\n\n`).join('')}data: [DONE]\n\n`, { sse: true });
const claude = (text) => res(200, `data: ${JSON.stringify({ type: 'content_block_delta', delta: { text } })}\n\n`, { sse: true });
const REQ = { system: 's', messages: [{ role: 'user', content: 'hi' }] };
const collect = async (it) => { let out = ''; for await (const c of it) out += c; return out; };

test('a 401 body that echoes the key yields an error without it', async () => {
  const key = 'sk-ant-api03-SECRETSECRET1234';
  const fetchImpl = async () => res(401, { error: { message: `Invalid key ${key} given` } });
  await assert.rejects(collect(stream({ provider: 'anthropic', key, model: 'claude-haiku-5-5' }, REQ, fetchImpl)), (e) => {
    assert.doesNotMatch(e.message, /SECRETSECRET/);
    assert.match(e.message, /\[redacted\]/);
    assert.match(e.message, /Check the key/);
    return true;
  });
  const streamErr = async () => res(200, `data: ${JSON.stringify({ choices: [], error: { message: `bad ${key}` } })}\n\n`, { sse: true });
  await assert.rejects(collect(stream({ provider: 'openai', key, model: 'gpt-4o' }, REQ, streamErr)), (e) => !/SECRETSECRET/.test(e.message));
  const thrown = async () => { throw new TypeError(`network down for ${key}`); };
  await assert.rejects(collect(stream({ provider: 'openai', key, model: 'gpt-4o' }, REQ, thrown)), (e) => !/SECRETSECRET/.test(e.message));
});

test('speedHints: each row of the table', () => {
  assert.deepEqual(speedHints('anthropic', 'claude-haiku-5-5'), { thinking: { type: 'disabled' } });
  assert.deepEqual(speedHints('anthropic', 'claude-sonnet-5-5'), { output_config: { effort: 'low' } });
  assert.deepEqual(speedHints('gemini', 'gemini-2.5-flash'), { generationConfig: { thinkingConfig: { thinkingBudget: 0 } } });
  assert.deepEqual(speedHints('gemini', 'gemini-2.5-flash-lite'), { generationConfig: { thinkingConfig: { thinkingBudget: 0 } } });
  assert.deepEqual(speedHints('gemini', 'gemini-2.5-pro'), {});
  assert.deepEqual(speedHints('openai', 'gpt-5-mini'), { reasoning_effort: 'minimal', temperature: undefined });
  assert.deepEqual(speedHints('openai', 'o3-mini'), { reasoning_effort: 'low', temperature: undefined });
  assert.deepEqual(speedHints('openai', 'gpt-4o-mini'), {});
  for (const p of ['openrouter', 'ollama', 'custom']) assert.deepEqual(speedHints(p, 'gpt-5-mini'), {});
});

function capture(replies) {
  const bodies = [];
  let i = 0;
  const fetchImpl = async (url, init) => { bodies.push(JSON.parse(init.body)); return replies[Math.min(i++, replies.length - 1)](); };
  return { bodies, fetchImpl };
}

test('hints reach the request body: anthropic, gemini (merged), openai (no temperature), none for openrouter', async () => {
  let c = capture([() => claude('x')]);
  await collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl));
  assert.deepEqual(c.bodies[0].thinking, { type: 'disabled' });
  c = capture([() => claude('x')]);
  await collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-sonnet-5-5' }, REQ, c.fetchImpl));
  assert.deepEqual(c.bodies[0].output_config, { effort: 'low' });

  c = capture([() => res(200, `data: ${JSON.stringify({ candidates: [{ content: { parts: [{ text: 'x' }] } }] })}\n\n`, { sse: true })]);
  await collect(stream({ provider: 'gemini', key: 'k', model: 'gemini-2.5-flash' }, REQ, c.fetchImpl));
  assert.deepEqual(c.bodies[0].generationConfig, { maxOutputTokens: 800, temperature: 0.2, thinkingConfig: { thinkingBudget: 0 } });

  c = capture([() => oai('x')]);
  await collect(stream({ provider: 'openai', key: 'k', model: 'gpt-5-mini' }, REQ, c.fetchImpl));
  assert.equal(c.bodies[0].reasoning_effort, 'minimal');
  assert.equal('temperature' in c.bodies[0], false);
  c = capture([() => oai('x')]);
  await collect(stream({ provider: 'openai', key: 'k', model: 'gpt-4o-mini' }, REQ, c.fetchImpl));
  assert.equal(c.bodies[0].temperature, 0.2);
  assert.equal('reasoning_effort' in c.bodies[0], false);

  c = capture([() => oai('x')]);
  await collect(stream({ provider: 'openrouter', key: 'k', model: 'openai/gpt-5-mini' }, REQ, c.fetchImpl));
  assert.equal(c.bodies[0].temperature, 0.2);
  assert.equal('reasoning_effort' in c.bodies[0], false);
});

test('400 then 200: retried once without hints, and the next call in the session sends none', async () => {
  let c = capture([() => res(400, { error: { message: 'unknown field' } }), () => claude('ok')]);
  const out = await collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl));
  assert.equal(out, 'ok');
  assert.equal(c.bodies.length, 2);
  assert.ok(c.bodies[0].thinking);
  assert.equal('thinking' in c.bodies[1], false);
  c = capture([() => claude('again')]);
  await collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl));
  assert.equal(c.bodies.length, 1);
  assert.equal('thinking' in c.bodies[0], false);
  // another model is unaffected
  c = capture([() => claude('x')]);
  await collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-sonnet-5-5' }, REQ, c.fetchImpl));
  assert.ok(c.bodies[0].output_config);
});

test('only one retry: 400 twice fails; 401 is not retried; an error after chunks is not retried', async () => {
  let c = capture([() => res(400, { error: { message: 'nope' } })]);
  await assert.rejects(collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl)), /400/);
  assert.equal(c.bodies.length, 2);

  _resetHintMemory();
  c = capture([() => res(401, { error: { message: 'bad key' } })]);
  await assert.rejects(collect(stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl)), /401/);
  assert.equal(c.bodies.length, 1);

  _resetHintMemory();
  const broken = res(200, `data: ${JSON.stringify({ type: 'content_block_delta', delta: { text: 'part' } })}\n\ndata: ${JSON.stringify({ type: 'error', error: { message: 'HTTP 400 mid-stream' } })}\n\n`, { sse: true });
  c = capture([() => broken]);
  const seen = [];
  await assert.rejects((async () => { for await (const x of stream({ provider: 'anthropic', key: 'k', model: 'claude-haiku-5-5' }, REQ, c.fetchImpl)) seen.push(x); })(), /mid-stream/);
  assert.deepEqual(seen, ['part']);
  assert.equal(c.bodies.length, 1);
});
