// Voice in (Web Speech recognition) and spoken replies (speech synthesis on the device).
// Both are optional: typing always works. P2-5: a language per request, a language check before
// listening, voice selection by tag, sentence-by-sentence speech, and "stable text" for early commands.

export const SPEECH_LANGS = ['en-US', 'en-GB', 'en-IN', 'es-ES', 'es-MX', 'es-US', 'hi-IN', 'pt-BR', 'pt-PT', 'id-ID', 'ar-SA', 'ar-EG', 'fr-FR', 'fr-CA',
  'bn-IN', 'bn-BD', 'ru-RU', 'ja-JP', 'zh-CN', 'de-DE', 'tr-TR', 'ur-PK'];
const DEFAULT_TAG = { en: 'en-US', es: 'es-ES', hi: 'hi-IN', 'pt-BR': 'pt-BR', id: 'id-ID', ar: 'ar-SA', fr: 'fr-FR', bn: 'bn-IN', ru: 'ru-RU', ja: 'ja-JP', 'zh-Hans': 'zh-CN', de: 'de-DE', tr: 'tr-TR', ur: 'ur-PK' };
export const STABLE_MS = 350;
export const IOS_FAIL_MS = 500;
export const CHUNK_MAX = 220;
export const SPEAK_MAX = 1200;

/** A speech tag from the fixed list, or ''. */
export function validSpeechLang(tag) {
  if (typeof tag !== 'string' || !SPEECH_LANGS.includes(tag)) return '';
  try { new Intl.Locale(tag); } catch { return ''; }
  return tag;
}

/** The recognition language: the setting, else the app language's default tag, else the browser's. */
export function speechTag(speechLang, uiLocale, navLang = '') {
  return validSpeechLang(speechLang) || DEFAULT_TAG[uiLocale] || (typeof navLang === 'string' && navLang) || 'en-US';
}

export function speechSupported(w = globalThis.window) {
  return !!w && !!(w.SpeechRecognition || w.webkitSpeechRecognition);
}

export class Voice {
  constructor({
    lang = '', allowed = () => true, onPartial = () => {}, onFinal = () => {}, onState = () => {}, onError = () => {},
    onStable = () => {}, onUnavailable = () => {}, onStartFailure = () => {}, env = {},
  } = {}) {
    this.lang = lang;
    this.allowed = allowed; // the device microphone permission
    this.onPartial = onPartial;
    this.onFinal = onFinal;
    this.onState = onState;
    this.onError = onError;
    this.onStable = onStable;
    this.onUnavailable = onUnavailable;
    this.onStartFailure = onStartFailure;
    this.env = env; // { Recognition, setTimeout, clearTimeout, now } for tests
    this.rec = null;
    this.recId = 0; // R10: every recognition has an id; a result of an older one is dropped before anything reads it
    this.text = '';
    this.conf = undefined; // the lowest confidence of the final results of this recognition, when the engine gives one (5.2 rule 4)
    this._stable = null;
    this._starting = false;
    this._abortStart = false;
  }

  _R() {
    if (this.env.Recognition) return this.env.Recognition;
    const w = globalThis.window;
    return w && (w.SpeechRecognition || w.webkitSpeechRecognition);
  }

  get supported() {
    return !!this._R();
  }

  _timer(fn, ms) { return (this.env.setTimeout || setTimeout)(fn, ms); }
  _untimer(t) { (this.env.clearTimeout || clearTimeout)(t); }
  _now() { return (this.env.now || Date.now)(); }

  /** Starts listening. Resolves false when it did not start (unsupported, not allowed, language unavailable). */
  async start() {
    const R = this._R();
    if (!R || this.rec || this._starting || !this.allowed()) return false;
    const tag = this.lang || globalThis.navigator?.language || 'en-US';
    this._starting = true;
    this._abortStart = false;
    try {
      if (typeof R.available === 'function') {
        let status = 'available';
        try { status = await R.available({ langs: [tag], processLocally: false }); } catch { /* an old signature: go on */ }
        if (status === 'unavailable') {
          this.onUnavailable(tag);
          return false;
        }
      }
      if (this._abortStart) return false; // released while the check ran
      // P3-6: prefer on-device recognition, but only when that language pack is already installed. Never start a download.
      let local = false;
      if (typeof R.available === 'function') {
        try { local = (await R.available({ langs: [tag], processLocally: true })) === 'available'; } catch { local = false; }
        if (this._abortStart) return false;
      }
      const rec = new R();
      const id = ++this.recId;
      if (local) rec.processLocally = true;
      rec.interimResults = true;
      rec.continuous = true;
      rec.lang = tag;
      this.text = '';
      this.conf = undefined;
      const startedAt = this._now();
      rec.onresult = (e) => {
        if (this.recId !== id || this._dead === id) return; // a recognition that ended or was cancelled cannot speak again (R10)
        let finalText = '';
        let interim = '';
        let anyFinal = false;
        let conf;
        for (let i = 0; i < e.results.length; i++) {
          const r = e.results[i];
          if (r.isFinal) {
            finalText += r[0].transcript;
            anyFinal = true;
            const c = r[0].confidence;
            if (typeof c === 'number' && c > 0) conf = conf === undefined ? c : Math.min(conf, c);
          } else interim += r[0].transcript;
        }
        const next = `${finalText}${interim}`.trim();
        const changed = next !== this.text;
        this.text = next;
        this.conf = conf;
        // the second argument is what the streaming layer needs: the part of the text the engine has marked final (web: isFinal), the id
        this.onPartial(this.text, { finalPrefix: finalText.trim(), rec: id });
        // "Stable": the transcript has not changed for 350 ms, or the recogniser says it is final.
        if (!this.text) { if (this._stable) this._untimer(this._stable); this._stable = null; return; }
        if (anyFinal && !interim) {
          if (this._stable) this._untimer(this._stable);
          this._stable = null;
          this.onStable(this.text);
          return;
        }
        if (changed) {
          if (this._stable) this._untimer(this._stable);
          this._stable = this._timer(() => { this._stable = null; if (this.rec && this.text) this.onStable(this.text); }, STABLE_MS);
        }
      };
      rec.onerror = (e) => {
        if (e.error === 'not-allowed' || e.error === 'service-not-allowed') {
          if (this._now() - startedAt <= IOS_FAIL_MS) { this.onStartFailure(e.error); return; }
        }
        const msg = e.error === 'not-allowed' ? 'denied' : e.error;
        if (e.error !== 'aborted' && e.error !== 'no-speech') this.onError(msg, e.error);
      };
      rec.onend = () => {
        if (this.recId !== id) return;
        const t = this.text;
        const conf = this.conf;
        if (this._stable) { this._untimer(this._stable); this._stable = null; }
        this.rec = null;
        this.onState('idle');
        if (t) this.onFinal(t, { conf, rec: id });
      };
      try {
        rec.start();
      } catch (err) {
        this.onError('start', String(err?.message || err));
        return false;
      }
      this.rec = rec;
      this.onState('listening');
      return true;
    } finally {
      this._starting = false;
    }
  }

  stop() {
    this._abortStart = true;
    this.rec?.stop();
  }

  cancel() {
    this._abortStart = true;
    this._dead = this.recId; // whatever this recognition still delivers is dropped before anything reads it (R10)
    if (this._stable) { this._untimer(this._stable); this._stable = null; }
    if (!this.rec) return;
    this.text = '';
    this.rec.abort();
  }
}

// ---------- speech out ----------

const SKIP_VOICE = /eloquence|effects|espeak/i;
const norm = (tag) => String(tag || '').replace(/_/g, '-').toLowerCase();

/** The best installed voice for a tag: exact tag, then same language; local first; novelty voices skipped. */
export function pickVoice(voices, lang) {
  const want = norm(lang);
  if (!want) return null;
  const base = want.split('-')[0];
  const ok = (voices || []).filter((v) => v && !SKIP_VOICE.test(String(v.name || '')));
  const rank = (list) => list.find((v) => v.localService) || list[0] || null;
  const exact = ok.filter((v) => norm(v.lang) === want);
  if (exact.length) return rank(exact);
  const same = ok.filter((v) => norm(v.lang).split('-')[0] === base);
  return rank(same);
}

const graphemes = (s, Seg) => (Seg ? [...new Seg(undefined, { granularity: 'grapheme' }).segment(s)].map((x) => x.segment) : [...s]);

/** Splits text into sentences of at most `max` characters, never inside a grapheme (or a surrogate pair). */
export function chunkText(text, lang, { max = CHUNK_MAX, total = SPEAK_MAX, Segmenter = globalThis.Intl?.Segmenter } = {}) {
  const src = String(text ?? '').replace(/\s+/g, ' ').trim();
  if (!src) return [];
  let sentences;
  try {
    sentences = Segmenter ? [...new Segmenter(lang || undefined, { granularity: 'sentence' }).segment(src)].map((x) => x.segment.trim()).filter(Boolean) : src.split(/(?<=[.!?\u0964\u061F\u3002])\s+/u);
  } catch {
    sentences = [src];
  }
  const out = [];
  const pushLong = (s) => {
    // Split a long sentence on spaces; a "word" longer than max goes by grapheme.
    let cur = '';
    const flush = () => { if (cur) { out.push(cur); cur = ''; } };
    for (const w of s.split(' ')) {
      if (w.length > max) {
        flush();
        let piece = '';
        for (const g of graphemes(w, Segmenter)) {
          if ((piece + g).length > max) { out.push(piece); piece = ''; }
          piece += g;
        }
        cur = piece;
      } else if ((cur ? `${cur} ${w}` : w).length > max) { flush(); cur = w; } else cur = cur ? `${cur} ${w}` : w;
    }
    flush();
  };
  for (const s of sentences) {
    if (s.length <= max) out.push(s); else pushLong(s);
  }
  // Total cap: whole chunks, then a grapheme-safe cut of the last one.
  const capped = [];
  let used = 0;
  for (const c of out) {
    if (used + c.length <= total) { capped.push(c); used += c.length; continue; }
    let piece = '';
    for (const g of graphemes(c, Segmenter)) { if (used + piece.length + g.length > total) break; piece += g; }
    if (piece) capped.push(piece);
    break;
  }
  return capped;
}

let voiceCache = null;
let voicesPromise = null;

/** Voices, loaded once and again on voiceschanged. Waits briefly when the list is still empty. */
export function loadVoices(synth = globalThis.speechSynthesis, waitMs = 800) {
  if (!synth) return Promise.resolve([]);
  if (!voiceCache) {
    voiceCache = synth.getVoices?.() || [];
    synth.addEventListener?.('voiceschanged', () => { voiceCache = synth.getVoices?.() || []; });
  }
  if (voiceCache.length) return Promise.resolve(voiceCache);
  voicesPromise ||= new Promise((resolve) => {
    const t = setTimeout(() => { voicesPromise = null; resolve(voiceCache); }, waitMs);
    synth.addEventListener?.('voiceschanged', () => { clearTimeout(t); voicesPromise = null; resolve(voiceCache); }, { once: true });
  });
  return voicesPromise;
}
export function _resetVoices() { voiceCache = null; voicesPromise = null; }

/**
 * Speaks `text` sentence by sentence in `lang`. No matching voice: nothing is spoken (text only) and
 * { spoken: false, reason: 'no-voice' } is returned so the page can say so once.
 */
export async function speak(text, lang = '', rate = 1, env = {}) {
  const synth = env.synth || globalThis.speechSynthesis;
  const Utter = env.Utterance || globalThis.SpeechSynthesisUtterance;
  if (!synth || !Utter || !text) return { spoken: false, reason: 'none' };
  const voices = env.voices || (await loadVoices(synth));
  const voice = pickVoice(voices, lang);
  if (!voice) return { spoken: false, reason: 'no-voice' };
  const chunks = chunkText(text, lang, { Segmenter: env.Segmenter ?? globalThis.Intl?.Segmenter });
  if (!chunks.length) return { spoken: false, reason: 'none' };
  synth.cancel();
  const r = Math.min(2, Math.max(0.5, Number(rate) || 1));
  for (const c of chunks) {
    const u = new Utter(c);
    u.voice = voice;
    u.lang = voice.lang;
    u.rate = r;
    synth.speak(u);
  }
  return { spoken: true, chunks: chunks.length };
}

export function stopSpeaking(synth = globalThis.speechSynthesis) {
  if (synth) synth.cancel();
}

/**
 * Spoken replies sentence by sentence, in order, with barge-in (P3-6). `enqueue(text)` is called as each say or answer
 * arrives during a stream; its sentences are spoken one after another. `cancel()` empties the queue and stops the voice
 * at once. While the recogniser is listening nothing is spoken (the device must not hear itself).
 * deps: { synth, Utterance, Segmenter, voices, lang(), rate(), listening() } (all optional; defaults are the page's).
 */
export class Speaker {
  constructor({ synth, Utterance, Segmenter, voices, lang = () => '', rate = () => 1, listening = () => false } = {}) {
    this.env = { synth, Utterance, Segmenter, voices };
    this.lang = lang;
    this.rate = rate;
    this.listening = listening;
    this._epoch = 0;
    this._tail = Promise.resolve();
    this.queued = 0;
  }

  /** Queues the sentences of `text`. Resolves { spoken, chunks? , reason? } once they are handed to the voice. */
  enqueue(text) {
    const epoch = this._epoch;
    const run = this._tail.then(() => this._speak(String(text ?? ''), epoch));
    this._tail = run.catch(() => {});
    return run;
  }

  async _speak(text, epoch) {
    const synth = this.env.synth || globalThis.speechSynthesis;
    const Utter = this.env.Utterance || globalThis.SpeechSynthesisUtterance;
    if (!synth || !Utter || !text.trim()) return { spoken: false, reason: 'none' };
    if (this.listening()) return { spoken: false, reason: 'listening' };
    const lang = this.lang();
    const voices = this.env.voices || (await loadVoices(synth));
    if (epoch !== this._epoch || this.listening()) return { spoken: false, reason: 'cancelled' };
    const voice = pickVoice(voices, lang);
    if (!voice) return { spoken: false, reason: 'no-voice' };
    const chunks = chunkText(text, lang, { Segmenter: this.env.Segmenter ?? globalThis.Intl?.Segmenter });
    if (!chunks.length) return { spoken: false, reason: 'none' };
    const r = Math.min(2, Math.max(0.5, Number(this.rate()) || 1));
    for (const c of chunks) {
      const u = new Utter(c);
      u.voice = voice;
      u.lang = voice.lang;
      u.rate = r;
      this.queued++;
      const done = () => { this.queued = Math.max(0, this.queued - 1); };
      u.onend = done;
      u.onerror = done;
      synth.speak(u);
    }
    return { spoken: true, chunks: chunks.length };
  }

  /** Barge-in: the person pressed the mic, typed, pressed Stop, started a new run, or the run was paused. */
  cancel() {
    this._epoch++;
    this.queued = 0;
    const synth = this.env.synth || globalThis.speechSynthesis;
    try { synth?.cancel(); } catch { /* nothing speaking */ }
  }
}
