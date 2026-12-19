// Model adapters: thin streaming HTTP clients, no vendor SDKs (as in
// Freefall's src/freefall/providers). Each `stream()` is an async generator
// of text chunks. Keys stay on this device and go only to the provider
// chosen in Settings.

import { t } from './i18n.js';

export const PROVIDERS = {
  demo: { label: 'Demo (offline, no key)', needsKey: false, defaultModel: 'scripted', images: true },
  openai: { label: 'OpenAI', needsKey: true, defaultModel: 'gpt-4o-mini', base: 'https://api.openai.com/v1', images: true, keyUrl: 'https://platform.openai.com/api-keys' },
  anthropic: { label: 'Anthropic', needsKey: true, defaultModel: 'claude-haiku-5-5', base: 'https://api.anthropic.com/v1', images: true, keyUrl: 'https://console.anthropic.com/settings/keys' },
  gemini: { label: 'Google Gemini', needsKey: true, defaultModel: 'gemini-2.5-flash', base: 'https://generativelanguage.googleapis.com/v1beta', images: true, keyUrl: 'https://aistudio.google.com/apikey' },
  openrouter: { label: 'OpenRouter', needsKey: true, defaultModel: 'anthropic/claude-haiku-5.5', base: 'https://openrouter.ai/api/v1', images: true, keyUrl: 'https://openrouter.ai/keys' },
  ollama: { label: 'Ollama (local)', local: true, needsKey: false, defaultModel: 'qwen2.5vl', base: 'http://localhost:11434/v1', images: true },
  nano: { label: 'On this device (Chrome built-in AI)', needsKey: false, local: true, builtin: true, defaultModel: 'gemini-nano', images: false },
  custom: { label: 'Local OpenAI-compatible server (this device)', local: true, needsKey: false, defaultModel: '', base: 'http://localhost:1234/v1', images: true },
};

/** The provider's name for people: hosted providers are proper nouns, the three descriptive ones are translated. */
export function providerLabel(id) {
  const p = PROVIDERS[id];
  if (!p) return String(id);
  return id === 'demo' || id === 'ollama' || id === 'custom' || id === 'nano' ? t(`providers.${id}`) : p.label;
}

/** P3-3: Chrome's built-in model is offered only where the browser has it (`'LanguageModel' in self`). */
export const builtinPresent = (g = globalThis) => 'LanguageModel' in g;

/** 'available' | 'downloadable' | 'downloading' | 'unavailable' (anything else, or any failure, is 'unavailable'). Never starts a download. */
export async function nanoAvailability({ LanguageModel = globalThis.LanguageModel, image = false } = {}) {
  try {
    if (!LanguageModel || typeof LanguageModel.availability !== 'function') return 'unavailable';
    const a = await LanguageModel.availability(image ? { expectedInputs: [{ type: 'text' }, { type: 'image' }] } : undefined);
    return ['available', 'downloadable', 'downloading'].includes(a) ? a : 'unavailable';
  } catch { return 'unavailable'; }
}

/** Where each provider sends what, for the disclosure before the first request. */
export function egress(provider, baseUrl, { camera = false } = {}) {
  const p = PROVIDERS[provider];
  if (!p || provider === 'demo') return t('egress.demo');
  if (p.builtin) return t('egress.nano');
  const host = safeHost(baseUrl || p.base);
  return t(camera ? 'egress.camera' : 'egress.remote', { host });
}

export function safeHost(url) {
  try { return new URL(url).host; } catch { return String(url); }
}

/** The host a provider request would go to (what consent is bound to). */
export function providerHost(provider, baseUrl) {
  const p = PROVIDERS[provider];
  return safeHost(baseUrl || p?.base || '');
}

const LOOPBACK = new Set(['localhost', '127.0.0.1']);

/** True when the URL is plain http to localhost or 127.0.0.1 (a server on this device). */
export function isLocalUrl(base) {
  let u;
  try { u = new URL(base); } catch { return false; }
  return u.protocol === 'http:' && LOOPBACK.has(u.hostname) && !u.username && !u.password;
}

/**
 * I14: a request can only go to the fixed address of a hosted provider, or to a server on this device.
 * Throws otherwise.
 */
export function assertBaseUrl(provider, base) {
  const p = PROVIDERS[provider];
  if (!p) throw new Error(`Unknown provider ${provider}`);
  if (p.local) {
    if (!isLocalUrl(base)) throw new Error('Only a server on this device is allowed (http://localhost or http://127.0.0.1).');
    return;
  }
  if (!p.base || String(base).replace(/\/+$/, '') !== p.base) throw new Error("This provider's address cannot be changed.");
}

/** Parses a server-sent-events body into `data:` payloads. */
export async function* readSSE(body) {
  const reader = body.getReader();
  const dec = new TextDecoder();
  let buf = '';
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buf += dec.decode(value, { stream: true });
    let i;
    while ((i = buf.search(/\r?\n\r?\n/)) >= 0) {
      const event = buf.slice(0, i);
      buf = buf.slice(i).replace(/^\r?\n\r?\n/, '');
      const data = event
        .split(/\r?\n/)
        .filter((l) => l.startsWith('data:'))
        .map((l) => l.slice(5).replace(/^ /, ''))
        .join('\n');
      if (data) yield data;
    }
  }
  const tail = buf.split(/\r?\n/).filter((l) => l.startsWith('data:')).map((l) => l.slice(5).trim()).join('\n');
  if (tail) yield tail;
}

const SECRET_PATTERNS = [
  /sk-ant-[\w-]{8,}/g,
  /sk-or-[\w-]{8,}/g,
  /sk-[\w-]{16,}/g,
  /AIza[\w-]{20,}/g,
  /Bearer\s+[\w.~+/-]{12,}/gi,
  /(?:api[_-]?key|x-api-key|authorization)["'=:\s]+[\w.~+/-]{12,}/gi,
];

/** Removes the key (when long enough) and anything shaped like a credential from text. Keys must never reach a message (I13). */
export function redact(text, key) {
  let out = String(text ?? '');
  if (typeof key === 'string' && key.length >= 8) out = out.split(key).join('[redacted]');
  for (const re of SECRET_PATTERNS) out = out.replace(re, '[redacted]');
  return out;
}

/**
 * Extra request-body fields that make a model answer sooner, decided by model id.
 * A value of `undefined` means "omit this field". One level of nesting is merged.
 */
export function speedHints(provider, model) {
  const m = String(model || '');
  if (provider === 'anthropic') return /haiku/.test(m) ? { thinking: { type: 'disabled' } } : { output_config: { effort: 'low' } };
  if (provider === 'gemini') return /^gemini-2\.5-flash/.test(m) ? { generationConfig: { thinkingConfig: { thinkingBudget: 0 } } } : {};
  if (provider === 'openai') {
    if (/^gpt-5/.test(m)) return { reasoning_effort: 'minimal', temperature: undefined };
    if (/^o\d/.test(m)) return { reasoning_effort: 'low', temperature: undefined };
  }
  return {};
}

// provider:model pairs whose speed hints a server rejected (HTTP 400) this session.
const hintRejected = new Set();
export function _resetHintMemory() { hintRejected.clear(); }

function withHints(body, hints) {
  const out = { ...body };
  for (const [k, v] of Object.entries(hints || {})) {
    out[k] = v && typeof v === 'object' && !Array.isArray(v) && out[k] && typeof out[k] === 'object' ? { ...out[k], ...v } : v;
  }
  return out;
}

/** POSTs the body with speed hints; one retry without them when the server answers 400. */
async function post(fetchImpl, url, init, body, hintKey, hints) {
  const use = hints && Object.keys(hints).length && !hintRejected.has(hintKey) ? hints : null;
  let res = await fetchImpl(url, { ...init, body: JSON.stringify(withHints(body, use)) });
  if (use && res.status === 400) {
    hintRejected.add(hintKey);
    res = await fetchImpl(url, { ...init, body: JSON.stringify(body) });
  }
  return res;
}

async function failure(res, host, key) {
  let detail = '';
  try {
    const j = await res.json();
    detail = j?.error?.message || j?.message || JSON.stringify(j).slice(0, 200);
  } catch {
    try { detail = (await res.text()).slice(0, 200); } catch { /* ignore */ }
  }
  const hint = res.status === 401 || res.status === 403 ? ' Check the key in Settings.' : res.status === 429 ? ' Rate limited; try again shortly.' : '';
  return new Error(redact(`${host} answered ${res.status}${detail ? `: ${detail}` : ''}.${hint}`, key));
}

/**
 * Streams one reply.
 * cfg: {provider, model, key, baseUrl}
 * req: {system, messages: [{role, content}], image: {dataUrl, mime} | null, maxTokens, signal}
 * The image, when given, is attached to the last user message.
 */
export async function* stream(cfg, req, fetchImpl = globalThis.fetch) {
  try {
    yield* streamInner(cfg, req, fetchImpl);
  } catch (e) {
    if (e?.name === 'AbortError') throw e;
    throw new Error(redact(e?.message || String(e), cfg?.key));
  }
}

async function* streamInner(cfg, req, fetchImpl) {
  const p = PROVIDERS[cfg.provider];
  if (!p) throw new Error(`Unknown provider ${cfg.provider}`);
  if (p.builtin) { // no network, no key: Chrome's own model, on this device
    const { nanoStream } = await import('./nano.js');
    yield* nanoStream(cfg, req, { availability: nanoAvailability, notReady: t('errors.nanoNotReady') });
    return;
  }
  if (p.needsKey && !cfg.key) throw new Error(t('errors.needKey', { provider: providerLabel(cfg.provider) }));
  const model = cfg.model || p.defaultModel;
  const base = (cfg.baseUrl || p.base).replace(/\/+$/, '');
  assertBaseUrl(cfg.provider, base);
  const maxTokens = req.maxTokens || 800;

  if (cfg.provider === 'anthropic') {
    const messages = req.messages.map((m, i) => {
      if (i === req.messages.length - 1 && req.image && m.role === 'user') {
        const [, mime, data] = /^data:([^;]+);base64,(.*)$/.exec(req.image.dataUrl) || [];
        return { role: 'user', content: [{ type: 'image', source: { type: 'base64', media_type: mime, data } }, { type: 'text', text: m.content }] };
      }
      return m;
    });
    const res = await post(fetchImpl, `${base}/messages`, {
      method: 'POST',
      signal: req.signal,
      headers: {
        'content-type': 'application/json',
        'x-api-key': cfg.key,
        'anthropic-version': '2023-06-01',
        'anthropic-dangerous-direct-browser-access': 'true',
      },
    }, { model, max_tokens: maxTokens, system: req.system, messages, stream: true }, `anthropic:${model}`, speedHints('anthropic', model));
    if (!res.ok) throw await failure(res, safeHost(base), cfg.key);
    for await (const data of readSSE(res.body)) {
      let j;
      try { j = JSON.parse(data); } catch { continue; }
      if (j.type === 'content_block_delta' && j.delta?.text) yield j.delta.text;
      if (j.type === 'error') throw new Error(redact(j.error?.message || 'Anthropic stream error', cfg.key));
    }
    return;
  }

  if (cfg.provider === 'gemini') {
    const contents = req.messages.map((m, i) => {
      const parts = [{ text: m.content }];
      if (i === req.messages.length - 1 && req.image && m.role === 'user') {
        const [, mime, data] = /^data:([^;]+);base64,(.*)$/.exec(req.image.dataUrl) || [];
        parts.unshift({ inline_data: { mime_type: mime, data } });
      }
      return { role: m.role === 'assistant' ? 'model' : 'user', parts };
    });
    const url = `${base}/models/${encodeURIComponent(model)}:streamGenerateContent?alt=sse`;
    const res = await post(fetchImpl, url, {
      method: 'POST',
      signal: req.signal,
      headers: { 'content-type': 'application/json', 'x-goog-api-key': cfg.key },
    }, {
      systemInstruction: { parts: [{ text: req.system }] },
      contents,
      generationConfig: { maxOutputTokens: maxTokens, temperature: 0.2 },
    }, `gemini:${model}`, speedHints('gemini', model));
    if (!res.ok) throw await failure(res, safeHost(base), cfg.key);
    for await (const data of readSSE(res.body)) {
      let j;
      try { j = JSON.parse(data); } catch { continue; }
      const text = (j.candidates?.[0]?.content?.parts || []).map((x) => x.text || '').join('');
      if (text) yield text;
    }
    return;
  }

  // OpenAI, OpenRouter, Ollama, LM Studio, vLLM: Chat Completions, streamed.
  const messages = [{ role: 'system', content: req.system }].concat(
    req.messages.map((m, i) => {
      if (i === req.messages.length - 1 && req.image && m.role === 'user') {
        return { role: 'user', content: [{ type: 'text', text: m.content }, { type: 'image_url', image_url: { url: req.image.dataUrl } }] };
      }
      return m;
    }),
  );
  const headers = { 'content-type': 'application/json' };
  if (cfg.key) headers.authorization = `Bearer ${cfg.key}`;
  if (cfg.provider === 'openrouter') headers['x-title'] = 'Updraft';
  const body = { model, messages, stream: true, temperature: 0.2 };
  if (cfg.provider === 'openai') body.max_completion_tokens = maxTokens;
  else body.max_tokens = maxTokens;
  const res = await post(fetchImpl, `${base}/chat/completions`, { method: 'POST', signal: req.signal, headers }, body, `${cfg.provider}:${model}`, speedHints(cfg.provider, model));
  if (!res.ok) throw await failure(res, safeHost(base), cfg.key);
  for await (const data of readSSE(res.body)) {
    if (data === '[DONE]') break;
    let j;
    try { j = JSON.parse(data); } catch { continue; }
    if (j.error) throw new Error(redact(j.error.message || 'stream error', cfg.key));
    const t = j.choices?.[0]?.delta?.content;
    if (t) yield t;
  }
}
