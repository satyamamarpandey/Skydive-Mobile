// On-device translation (P2-10): the browser's built-in Translator and LanguageDetector, when present.
// The text never leaves the device on this path. Absent API: nothing happens, no error.

export function translatorAvailable(g = globalThis) {
  return typeof g === 'object' && g !== null && 'Translator' in g && 'LanguageDetector' in g;
}

const base = (tag) => String(tag || '').toLowerCase().split('-')[0];

/** { lang, confidence } for the text, or null. */
export async function detectLanguage(text, g = globalThis) {
  try {
    const d = await g.LanguageDetector.create();
    const r = await d.detect(String(text).slice(0, 2000));
    const top = Array.isArray(r) ? r[0] : null;
    return top && typeof top.detectedLanguage === 'string' ? { lang: top.detectedLanguage, confidence: Number(top.confidence) || 0 } : null;
  } catch {
    return null;
  }
}

/** Should the Translate button show? A different language from the interface's, with confidence above 0.6. */
export async function needsTranslation(text, uiLang, g = globalThis) {
  if (!translatorAvailable(g) || !String(text).trim()) return null;
  const d = await detectLanguage(text, g);
  if (!d || d.confidence <= 0.6 || base(d.lang) === base(uiLang) || d.lang === 'und') return null;
  return d;
}

/** 'available' | 'downloadable' | other (the button stays hidden). */
export async function pairAvailability(source, target, g = globalThis) {
  try {
    return await g.Translator.availability({ sourceLanguage: source, targetLanguage: target });
  } catch {
    return 'unavailable';
  }
}

/** The blocks of parseMarkdown() with every text translated; formatting inside a block is dropped, structure is kept. */
export async function translateBlocks(blocks, source, target, g = globalThis) {
  const tr = await g.Translator.create({ sourceLanguage: source, targetLanguage: target });
  const one = async (text) => {
    const out = await tr.translate(String(text));
    return String(out ?? '');
  };
  const plain = (runs) => runs.map((r) => r.text).join('');
  const out = [];
  for (const b of blocks) {
    if (b.type === 'ol' || b.type === 'ul') {
      const items = [];
      for (const it of b.items) items.push([{ type: 'text', text: await one(plain(it)) }]);
      out.push({ type: b.type, items });
    } else {
      const text = await one(b.text ?? plain(b.runs));
      out.push({ type: b.type, runs: [{ type: 'text', text }], text });
    }
  }
  return out;
}
