// Chrome's built-in model (Gemini Nano, the Prompt API) as a provider (P3-3). It runs on this device: no network,
// no key, no consent sheet. Its output is untrusted like any model's: the same parser and the same gate.
// No static imports: the page hands in what it needs, so the release bundle keeps this module in its own on-demand chunk.

export const NANO_LABEL = 'On this device (Chrome built-in AI)';

const lm = () => globalThis.LanguageModel;

/** Starts the model download (only ever called from a click). onProgress gets a fraction from 0 to 1. */
export async function startNanoDownload({ LanguageModel = lm(), onProgress = () => {} } = {}) {
  const session = await LanguageModel.create({
    monitor(m) { m.addEventListener('downloadprogress', (e) => onProgress(Math.max(0, Math.min(1, Number(e.loaded) || 0)))); },
  });
  try { session.destroy?.(); } catch { /* nothing to free */ }
}

function dataUrlToBlob(url) {
  const m = /^data:([^;]+);base64,(.*)$/.exec(url || '');
  if (!m) return null;
  const bin = atob(m[2]);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Blob([bytes], { type: m[1] });
}

/** One reply as text chunks. Handles delta and cumulative chunk styles; the session is destroyed in every case. */
export async function* nanoStream(cfg, req, { LanguageModel = lm(), availability, notReady = "Chrome's built-in model is not ready yet. Open Settings to download it." } = {}) {
  if (!LanguageModel) throw new Error('Chrome built-in AI is not available in this browser.');
  const image = !!req.image;
  // A run never starts a download (that is a click in Settings): anything but "available" stops here.
  if ((await availability({ LanguageModel, image })) !== 'available') throw new Error(notReady);
  const messages = req.messages.map((m, i) => {
    if (i === req.messages.length - 1 && image && m.role === 'user') {
      return { role: 'user', content: [{ type: 'text', value: m.content }, { type: 'image', value: dataUrlToBlob(req.image.dataUrl) }] };
    }
    return { role: m.role === 'assistant' ? 'assistant' : 'user', content: m.content };
  });
  const options = { initialPrompts: [{ role: 'system', content: req.system }] };
  if (image) options.expectedInputs = [{ type: 'text' }, { type: 'image' }];
  if (req.signal) options.signal = req.signal;
  const session = await LanguageModel.create(options);
  try {
    const stream = session.promptStreaming(messages, req.signal ? { signal: req.signal } : undefined);
    let seen = '';
    for await (const chunk of stream) {
      const c = String(chunk ?? '');
      if (!c) continue;
      const tail = seen && c.startsWith(seen) ? c.slice(seen.length) : c; // a cumulative chunk: only what is new
      seen += tail;
      if (tail) yield tail;
    }
  } finally {
    try { session.destroy?.(); } catch { /* already gone */ }
  }
}
