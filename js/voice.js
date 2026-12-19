// Voice in (Web Speech recognition, hold to talk) and spoken replies
// (speech synthesis on the device). Both are optional: typing always works.

export function speechSupported() {
  return typeof window !== 'undefined' && !!(window.SpeechRecognition || window.webkitSpeechRecognition);
}

export class Voice {
  constructor({ lang = '', allowed = () => true, onPartial = () => {}, onFinal = () => {}, onState = () => {}, onError = () => {} } = {}) {
    this.lang = lang;
    this.allowed = allowed; // the device microphone permission
    this.onPartial = onPartial;
    this.onFinal = onFinal;
    this.onState = onState;
    this.onError = onError;
    this.rec = null;
    this.text = '';
  }

  get supported() {
    return speechSupported();
  }

  start() {
    if (!this.supported || this.rec || !this.allowed()) return false;
    const R = window.SpeechRecognition || window.webkitSpeechRecognition;
    const rec = new R();
    rec.interimResults = true;
    rec.continuous = true;
    rec.lang = this.lang || navigator.language || 'en-US';
    this.text = '';
    rec.onresult = (e) => {
      let finalText = '';
      let interim = '';
      for (let i = 0; i < e.results.length; i++) {
        const r = e.results[i];
        if (r.isFinal) finalText += r[0].transcript;
        else interim += r[0].transcript;
      }
      this.text = `${finalText}${interim}`.trim();
      this.onPartial(this.text);
    };
    rec.onerror = (e) => {
      const msg = e.error === 'not-allowed' ? 'Microphone permission was refused. Allow it in your browser settings, or type instead.' : `Voice: ${e.error}`;
      if (e.error !== 'aborted' && e.error !== 'no-speech') this.onError(msg);
    };
    rec.onend = () => {
      const t = this.text;
      this.rec = null;
      this.onState('idle');
      if (t) this.onFinal(t);
    };
    try {
      rec.start();
    } catch (err) {
      this.onError(`Voice: ${err.message}`);
      return false;
    }
    this.rec = rec;
    this.onState('listening');
    return true;
  }

  stop() {
    this.rec?.stop();
  }

  cancel() {
    if (!this.rec) return;
    this.text = '';
    this.rec.abort();
  }
}

export function speak(text, lang = '') {
  if (typeof speechSynthesis === 'undefined' || !text) return;
  speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(String(text).slice(0, 400));
  if (lang) u.lang = lang;
  speechSynthesis.speak(u);
}

export function stopSpeaking() {
  if (typeof speechSynthesis !== 'undefined') speechSynthesis.cancel();
}
