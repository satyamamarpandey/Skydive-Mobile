import { test } from 'node:test';
import assert from 'node:assert/strict';
import { demoPlan, demoStream } from '../../js/demo.js';
import { parseAll, GUIDE_VERBS } from '../../js/commands.js';
import { stream, readSSE, egress, PROVIDERS } from '../../js/providers.js';

const home = {
  kind: 'phone', width: 360, height: 720, app: 'Home screen', appId: 'home',
  elements: ['Directory', 'Messages', 'Notes', 'Settings', 'Shop', 'Weather'].map((n, i) => ({ id: i + 1, role: 'app', key: `home.app.${n.toLowerCase()}`, name: n, x: 10, y: 10 + i * 80, w: 60, h: 60 })),
};
const directory = {
  kind: 'phone', width: 360, height: 720, app: 'Directory', appId: 'directory',
  elements: [
    { id: 1, role: 'heading', key: 'directory.heading', name: 'Directory', x: 0, y: 0, w: 10, h: 10 },
    { id: 2, role: 'textfield', key: 'directory.search.field', name: 'Search people', x: 0, y: 40, w: 200, h: 40 },
    { id: 3, role: 'button', key: 'directory.search.button', name: 'Search', x: 260, y: 40, w: 80, h: 40 },
    { id: 4, role: 'text', key: 'directory.result', name: 'Everyone', x: 0, y: 90, w: 200, h: 20 },
  ],
};
const parse = (text, screen) => parseAll(text, { elements: screen.elements, bounds: screen });

test('demo: opens the right app first, then acts with element ids', () => {
  const t0 = parse(demoPlan({ task: 'search for Jev', screen: home }), home);
  assert.deepEqual(t0.map((c) => c.raw), ['tap #1']);
  const t1 = parse(demoPlan({ task: 'search for Jev', screen: directory, turn: 1 }), directory);
  assert.deepEqual(t1.map((c) => c.verb), ['type', 'tap']);
  assert.equal(t1[0].args.text, 'Jev');
  const done = { ...directory, elements: [...directory.elements.slice(0, 3), { id: 4, role: 'text', key: 'directory.result', name: 'Results for Jev', x: 0, y: 90, w: 200, h: 20 }] };
  const t2 = parse(demoPlan({ task: 'search for Jev', screen: done, turn: 2 }), done);
  assert.equal(t2.at(-1).verb, 'done');
});

test('demo: every reply parses cleanly, in every mode, for every scripted task', () => {
  const tasks = ['search for Jev', 'text Ava saying hi', 'call Mei', 'note buy chalk', 'turn on dark mode', 'turn off wifi', 'weather in Paris', 'add goggles to my cart and pay', 'scroll down', 'how do I turn on Bluetooth?', 'how do I send a message', 'where do I find people', 'make me a sandwich'];
  for (const mode of ['drive', 'dry-run', 'guide']) {
    for (const task of tasks) {
      for (const screen of [home, directory]) {
        const cmds = parse(demoPlan({ task, screen, mode }), screen);
        assert.ok(cmds.length > 0, `${mode} ${task}`);
        for (const c of cmds) assert.ok(!c.error, `${mode} ${task}: ${c.raw} -> ${c.error}`);
        if (mode === 'guide') for (const c of cmds) assert.ok(GUIDE_VERBS.has(c.verb), `guide wrote ${c.raw}`);
      }
    }
  }
});

test('demo: screenshot guide stays inside the image', () => {
  const photo = { kind: 'photo', width: 800, height: 1600 };
  const cmds = parse(demoPlan({ task: 'where is search?', screen: photo, mode: 'guide' }), photo);
  assert.ok(cmds.length >= 5);
  assert.ok(cmds.every((c) => !c.error && GUIDE_VERBS.has(c.verb)));
});

test('demo stream yields the text in chunks and honours abort', async () => {
  let out = '';
  for await (const c of demoStream('hello world', { delayMs: 0 })) out += c;
  assert.equal(out, 'hello world');
  const ac = new AbortController();
  ac.abort();
  await assert.rejects(async () => { for await (const _ of demoStream('x', { delayMs: 0, signal: ac.signal })); }, /Abort/);
});

function sseBody(events, split = 5) {
  const text = events.map((e) => `data: ${e}\n\n`).join('');
  const bytes = new TextEncoder().encode(text);
  return new ReadableStream({
    start(c) {
      for (let i = 0; i < bytes.length; i += split) c.enqueue(bytes.slice(i, i + split));
      c.close();
    },
  });
}
function fakeFetch(events, { status = 200, capture = {} } = {}) {
  return async (url, init) => {
    capture.url = url;
    capture.init = init;
    capture.body = JSON.parse(init.body);
    if (status !== 200) return new Response(JSON.stringify({ error: { message: 'bad key' } }), { status });
    return new Response(sseBody(events), { status: 200, headers: { 'content-type': 'text/event-stream' } });
  };
}
async function collect(gen) {
  let s = '';
  for await (const c of gen) s += c;
  return s;
}
const req = { system: 'SYS', messages: [{ role: 'user', content: 'go' }], image: { dataUrl: 'data:image/jpeg;base64,QUJD' } };

test('readSSE reassembles events split across reads', async () => {
  const out = [];
  for await (const d of readSSE(sseBody(['{"a":1}', '[DONE]'], 3))) out.push(d);
  assert.deepEqual(out, ['{"a":1}', '[DONE]']);
});

test('OpenAI-compatible: bearer key, image as image_url, streamed deltas', async () => {
  const cap = {};
  const events = [JSON.stringify({ choices: [{ delta: { content: 'tap ' } }] }), JSON.stringify({ choices: [{ delta: { content: '#1\n' } }] }), '[DONE]'];
  const text = await collect(stream({ provider: 'openai', key: 'sk-x' }, req, fakeFetch(events, { capture: cap })));
  assert.equal(text, 'tap #1\n');
  assert.equal(cap.url, 'https://api.openai.com/v1/chat/completions');
  assert.equal(cap.init.headers.authorization, 'Bearer sk-x');
  assert.equal(cap.body.messages[0].role, 'system');
  assert.equal(cap.body.messages[1].content[1].image_url.url, req.image.dataUrl);
  assert.equal(cap.body.model, PROVIDERS.openai.defaultModel);
});

test('Ollama: no key needed, custom base URL', async () => {
  const cap = {};
  await collect(stream({ provider: 'ollama', baseUrl: 'http://127.0.0.1:11434/v1/' }, { ...req, image: null }, fakeFetch(['[DONE]'], { capture: cap })));
  assert.equal(cap.url, 'http://127.0.0.1:11434/v1/chat/completions');
  assert.equal(cap.init.headers.authorization, undefined);
});

test('Anthropic: browser header, base64 image block, text deltas', async () => {
  const cap = {};
  const events = [JSON.stringify({ type: 'message_start' }), JSON.stringify({ type: 'content_block_delta', delta: { type: 'text_delta', text: 'say "hi"\n' } })];
  const text = await collect(stream({ provider: 'anthropic', key: 'k', model: 'm' }, req, fakeFetch(events, { capture: cap })));
  assert.equal(text, 'say "hi"\n');
  assert.equal(cap.init.headers['anthropic-dangerous-direct-browser-access'], 'true');
  assert.equal(cap.init.headers['x-api-key'], 'k');
  assert.equal(cap.body.system, 'SYS');
  assert.equal(cap.body.messages[0].content[0].source.data, 'QUJD');
});

test('Gemini: key header, inline image, model role names', async () => {
  const cap = {};
  const events = [JSON.stringify({ candidates: [{ content: { parts: [{ text: 'done "x"\n' }] } }] })];
  const text = await collect(stream({ provider: 'gemini', key: 'g' }, { ...req, messages: [{ role: 'user', content: 'a' }, { role: 'assistant', content: 'b' }, { role: 'user', content: 'c' }] }, fakeFetch(events, { capture: cap })));
  assert.equal(text, 'done "x"\n');
  assert.match(cap.url, /models\/gemini-2\.5-flash:streamGenerateContent\?alt=sse$/);
  assert.equal(cap.init.headers['x-goog-api-key'], 'g');
  assert.equal(cap.body.contents[1].role, 'model');
  assert.equal(cap.body.contents[2].parts[0].inline_data.data, 'QUJD');
});

test('errors are plain: a missing key, a refused key', async () => {
  await assert.rejects(collect(stream({ provider: 'openai' }, req, fakeFetch([]))), /needs an API key/);
  await assert.rejects(collect(stream({ provider: 'openai', key: 'bad' }, req, fakeFetch([], { status: 401 }))), /401: bad key\. Check the key/);
  await assert.rejects(collect(stream({ provider: 'nope' }, req, fakeFetch([]))), /Unknown provider/);
});

test('egress names the one host that gets data', () => {
  assert.match(egress('demo'), /Nothing leaves this device/);
  assert.match(egress('anthropic'), /api\.anthropic\.com/);
  assert.match(egress('ollama', 'http://192.168.1.5:11434/v1'), /192\.168\.1\.5:11434/);
});

test('providers: only the fixed hosted address, or http to this device, before any request (I14)', async () => {
  let called = 0;
  const f = async () => { called++; return new Response('', { status: 200 }); };
  const bad = ['http://example.com/v1', 'https://x.test/v1', 'ftp://x.test/v1', 'not a url', 'http://192.168.1.5:11434/v1', 'javascript:alert(1)', 'http://[::1]:1/v1', 'http://localhost.evil.test/', 'https://localhost:1234/v1'];
  for (const baseUrl of bad) {
    await assert.rejects(collect(stream({ provider: 'custom', key: 'k', baseUrl }, req, f)), /Only a server on this device is allowed/, baseUrl);
  }
  for (const baseUrl of ['https://evil.test/v1', 'http://localhost:1234/v1', 'https://api.openai.com/v1/../x']) {
    await assert.rejects(collect(stream({ provider: 'openai', key: 'sk-test-12345678', baseUrl }, req, f)), /cannot be changed/, baseUrl);
  }
  assert.equal(called, 0);
  for (const baseUrl of ['http://localhost:11434/v1', 'http://127.0.0.1:1234/v1']) {
    await collect(stream({ provider: 'custom', baseUrl }, { ...req, image: null }, fakeFetch(['[DONE]']))).catch((e) => assert.fail(`${baseUrl}: ${e.message}`));
  }
  await collect(stream({ provider: 'openai', key: 'sk-test-12345678', baseUrl: 'https://api.openai.com/v1/' }, { ...req, image: null }, fakeFetch(['[DONE]']))).catch((e) => assert.fail(e.message));
});
