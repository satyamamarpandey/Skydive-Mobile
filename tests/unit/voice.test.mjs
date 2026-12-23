// P2-5 voice language and speech, P2-15 stable text.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Voice, pickVoice, chunkText, speak, validSpeechLang, speechTag, SPEECH_LANGS, _resetVoices, STABLE_MS, CHUNK_MAX, SPEAK_MAX } from '../../js/voice.js';

const v = (name, lang, localService = true) => ({ name, lang, localService });

test('validSpeechLang: only the fixed list, and only tags Intl.Locale accepts', () => {
  assert.equal(SPEECH_LANGS.length, 22);
  for (const t of ['bn-IN', 'bn-BD', 'ru-RU', 'ja-JP', 'zh-CN', 'de-DE', 'tr-TR', 'ur-PK']) assert.ok(SPEECH_LANGS.includes(t), t);
  for (const t of SPEECH_LANGS) assert.equal(validSpeechLang(t), t);
  for (const bad of ['', 'fr-CH', 'EN-us', 'en_US', 'xx', '"><script>', null, undefined, 5, 'ar-SA ', 'hi']) assert.equal(validSpeechLang(bad), '', String(bad));
  assert.equal(speechTag('', 'es'), 'es-ES');
  assert.equal(speechTag('', 'pt-BR'), 'pt-BR');
  assert.equal(speechTag('', 'ar'), 'ar-SA');
  assert.equal(speechTag('hi-IN', 'en'), 'hi-IN');
  assert.equal(speechTag('junk', 'xx', 'de-DE'), 'de-DE');
  assert.equal(speechTag('', 'xx', ''), 'en-US');
});

test('pickVoice: exact tag, then same language; local first; novelty voices skipped; "_" and case normalised', () => {
  const voices = [v('Eloquence Shelley', 'en-US'), v('Remote es', 'es-ES', false), v('Local es-MX', 'es_MX'), v('Local es-ES', 'es-ES'), v('Alex', 'en-US'), v('Espeak hi', 'hi-IN'), v('Good Effects', 'fr-FR'), v('Maya', 'HI-in')];
  assert.equal(pickVoice(voices, 'es-ES').name, 'Local es-ES');
  assert.equal(pickVoice(voices, 'es-US').name, 'Remote es' === pickVoice(voices, 'es-US').name ? 'Remote es' : 'Local es-MX', 'same language; local before remote');
  assert.equal(pickVoice(voices, 'es-US').localService, true);
  assert.equal(pickVoice(voices, 'es-MX').name, 'Local es-MX', 'underscores are normalised');
  assert.equal(pickVoice(voices, 'en-US').name, 'Alex', 'Eloquence is skipped');
  assert.equal(pickVoice(voices, 'hi-IN').name, 'Maya', 'espeak is skipped, case is ignored');
  assert.equal(pickVoice(voices, 'fr-FR'), null, 'an "effects" voice is skipped, so there is no voice');
  assert.equal(pickVoice(voices, 'ar-SA'), null);
  assert.equal(pickVoice([], 'en-US'), null);
  assert.equal(pickVoice(voices, ''), null);
});

class FakeUtter { constructor(text) { this.text = text; } }
const fakeSynth = (voices) => {
  const spoken = [];
  return { spoken, cancelled: 0, getVoices: () => voices, addEventListener() {}, cancel() { this.cancelled++; }, speak(u) { spoken.push(u); } };
};

test('speak: no matching voice means nothing is spoken (text only); otherwise one utterance per sentence, in order, with the voice, language and rate', async () => {
  _resetVoices();
  const none = fakeSynth([v('Alex', 'en-US')]);
  const r0 = await speak('Hola. ¿Qué tal?', 'es-ES', 1, { synth: none, Utterance: FakeUtter, voices: [v('Alex', 'en-US')] });
  assert.deepEqual(r0, { spoken: false, reason: 'no-voice' });
  assert.equal(none.spoken.length, 0);
  const voices = [v('Monica', 'es-ES')];
  const synth = fakeSynth(voices);
  const r = await speak('Hola. ¿Qué tal? Muy bien.', 'es-ES', 1.5, { synth, Utterance: FakeUtter, voices });
  assert.equal(r.spoken, true);
  assert.deepEqual(synth.spoken.map((u) => u.text), ['Hola.', '¿Qué tal?', 'Muy bien.']);
  assert.ok(synth.spoken.every((u) => u.voice === voices[0] && u.lang === 'es-ES' && u.rate === 1.5));
  assert.equal(synth.cancelled, 1);
  const r2 = await speak('x', 'es-ES', 9, { synth, Utterance: FakeUtter, voices });
  assert.equal(synth.spoken.at(-1).rate, 2, 'the rate is clamped to 0.5 - 2');
  assert.equal((await speak('', 'es-ES', 1, { synth, Utterance: FakeUtter, voices })).spoken, false);
  assert.ok(r2.spoken);
});

const graphemes = (s) => [...new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(s)].map((x) => x.segment);

test('chunkText: sentences, at most 220 characters each, 1,200 in total, and never inside a grapheme or a surrogate pair', () => {
  assert.deepEqual(chunkText('One. Two! Three?', 'en'), ['One.', 'Two!', 'Three?']);
  assert.deepEqual(chunkText('', 'en'), []);
  assert.deepEqual(chunkText('   ', 'en'), []);
  const long = `${'palabra '.repeat(80)}fin.`;
  const parts = chunkText(long, 'es');
  assert.ok(parts.length >= 3 && parts.every((p) => p.length <= CHUNK_MAX), parts.map((p) => p.length).join(','));
  assert.equal(parts.join(' ').replace(/\s+/g, ' ').trim(), long.replace(/\s+/g, ' ').trim());
  // Devanagari conjuncts (क्ष, त्र, ज्ञ) and emoji (a family is one grapheme of 5+ code points) are never split
  const hi = 'क्षत्रज्ञ '.repeat(60).trim();
  const noSpace = 'क्षत्रज्ञ'.repeat(100);
  const family = '👨‍👩‍👧‍👦'.repeat(100);
  for (const fixture of [hi, noSpace, family, '😀'.repeat(300), `${'a'.repeat(219)}😀😀`]) {
    const cs = chunkText(fixture, 'hi');
    assert.ok(cs.every((c) => c.length <= CHUNK_MAX), 'chunk too long');
    const total = cs.join('').length;
    assert.ok(total <= SPEAK_MAX);
    const original = graphemes(fixture.replace(/\s+/g, ' ').trim());
    const joined = graphemes(cs.join(cs.length > 1 && /\s/.test(fixture) ? ' ' : ''));
    // every grapheme of the output is a whole grapheme of the input (none was cut in two)
    const set = new Set(original);
    for (const g of joined) if (g.trim()) assert.ok(set.has(g), `a grapheme was split: ${JSON.stringify(g)}`);
    for (const c of cs) assert.doesNotMatch(c, /[\uD800-\uDBFF]$|^[\uDC00-\uDFFF]/, 'a surrogate pair was split');
  }
  const huge = chunkText('Sentence number one. '.repeat(200), 'en');
  assert.ok(huge.join('').length <= SPEAK_MAX && huge.length > 5);
});

function fakeRecognition({ available } = {}) {
  const made = [];
  class R {
    constructor() { this.started = 0; this.aborted = 0; this.stopped = 0; made.push(this); }
    start() { this.started++; }
    stop() { this.stopped++; setTimeout(() => this.onend?.(), 0); }
    abort() { this.aborted++; queueMicrotask(() => this.onend?.()); }
  }
  if (available) R.available = available;
  R.made = made;
  return R;
}
const result = (final, interim = '') => ({ results: [...(final ? [Object.assign([{ transcript: final }], { isFinal: true })] : []), ...(interim ? [Object.assign([{ transcript: interim }], { isFinal: false })] : [])] });
const fakeClock = () => {
  let now = 0;
  const timers = new Map();
  let id = 0;
  return {
    env: { setTimeout: (fn, ms) => { timers.set(++id, { fn, at: now + ms }); return id; }, clearTimeout: (i) => timers.delete(i), now: () => now },
    tick(ms) { const end = now + ms; for (;;) { const due = [...timers].filter(([, t]) => t.at <= end).sort((a, b) => a[1].at - b[1].at)[0]; if (!due) break; now = due[1].at; timers.delete(due[0]); due[1].fn(); } now = end; },
  };
};

test('Voice.start: the recogniser language follows the setting; available() = unavailable means it does not start', async () => {
  const calls = [];
  const R = fakeRecognition({ available: async (o) => { calls.push(o); return o.langs[0] === 'hi-IN' ? 'unavailable' : 'available'; } });
  const unavailable = [];
  const voice = new Voice({ lang: 'es-MX', env: { Recognition: R }, onUnavailable: (t) => unavailable.push(t) });
  assert.equal(await voice.start(), true);
  assert.equal(R.made[0].lang, 'es-MX');
  assert.deepEqual(calls[0], { langs: ['es-MX'], processLocally: false });
  voice.cancel();
  await new Promise((r) => setTimeout(r, 5));
  const v2 = new Voice({ lang: 'hi-IN', env: { Recognition: R }, onUnavailable: (t) => unavailable.push(t) });
  assert.equal(await v2.start(), false);
  assert.deepEqual(unavailable, ['hi-IN']);
  assert.equal(R.made.length, 1, 'no recogniser was created for the unavailable language');
  const old = new Voice({ lang: 'fr-FR', env: { Recognition: fakeRecognition() } });
  assert.equal(await old.start(), true, 'a browser without available() just starts');
  assert.equal(await new Voice({ allowed: () => false, env: { Recognition: R } }).start(), false);
  assert.equal(await new Voice({ env: {} }).start(), false);
});

test('Voice: a start failure within 500 ms with permission on reports onStartFailure (standalone iOS), a later one is an ordinary error', async () => {
  const clock = fakeClock();
  const R = fakeRecognition();
  const failures = [];
  const errors = [];
  const voice = new Voice({ lang: 'en-US', env: { Recognition: R, ...clock.env }, onStartFailure: (e) => failures.push(e), onError: (c, d) => errors.push([c, d]) });
  await voice.start();
  clock.tick(300);
  R.made[0].onerror({ error: 'service-not-allowed' });
  assert.deepEqual(failures, ['service-not-allowed']);
  assert.deepEqual(errors, []);
  voice.rec = null;
  await voice.start();
  clock.tick(900);
  R.made[1].onerror({ error: 'not-allowed' });
  assert.deepEqual(errors, [['denied', 'not-allowed']]);
  assert.equal(failures.length, 1);
});

test('P2-15 onStable: fires after 350 ms without change, resets when the text changes, and fires at once for a final result', async () => {
  const clock = fakeClock();
  const R = fakeRecognition();
  const stable = [];
  const finals = [];
  const voice = new Voice({ lang: 'en-US', env: { Recognition: R, ...clock.env }, onStable: (t) => stable.push(t), onFinal: (t) => finals.push(t) });
  await voice.start();
  const rec = R.made[0];
  rec.onresult(result('', 'scroll'));
  clock.tick(300);
  rec.onresult(result('', 'scroll down'));
  clock.tick(300);
  assert.deepEqual(stable, [], 'the timer was reset by the changed text');
  rec.onresult(result('', 'scroll down'));
  clock.tick(100);
  assert.deepEqual(stable, ['scroll down'], 'stable 350 ms after the last change, an identical repeat does not reset it');
  clock.tick(2000);
  assert.deepEqual(stable, ['scroll down'], 'fires once');
  rec.onresult(result('open messages'));
  assert.deepEqual(stable, ['scroll down', 'open messages'], 'a final result is stable at once');
  assert.equal(STABLE_MS, 350);
});

test('P2-15: an early command runs once on stable text, and the later onend does not run it again; an open command waits for the final', async () => {
  const { InstantMatcher } = await import('../../js/instant.js');
  const clock = fakeClock();
  const R = fakeRecognition();
  const matcher = new InstantMatcher();
  const ran = [];
  let voice;
  voice = new Voice({
    lang: 'en-US',
    env: { Recognition: R, ...clock.env },
    onStable: (t) => { if (matcher.matchEarly(t, { width: 360, height: 720 }, { peek: true })) { voice.cancel(); ran.push(`early:${t}`); } },
    onFinal: (t) => ran.push(`final:${t}`),
  });
  await voice.start();
  R.made[0].onresult(result('', 'scroll down'));
  clock.tick(STABLE_MS);
  await new Promise((r) => setTimeout(r, 5)); // the aborted recogniser ends
  assert.deepEqual(ran, ['early:scroll down'], 'the final transcript must not run it a second time');
  // open messages: stable interim does not run early; the final transcript runs it
  await voice.start();
  R.made[1].onresult(result('', 'open messages'));
  clock.tick(STABLE_MS);
  assert.deepEqual(ran, ['early:scroll down'], 'open is not in the early set');
  R.made[1].onresult(result('open messages'));
  R.made[1].onend();
  assert.deepEqual(ran, ['early:scroll down', 'final:open messages']);
});

test('VW1: onPartial carries the part the engine settled (finalPrefix) and the recognition id; onFinal carries the lowest confidence', async () => {
  const R = fakeRecognition();
  const seen = [];
  const finals = [];
  const voice = new Voice({ lang: 'en-US', env: { Recognition: R }, onPartial: (t, info) => seen.push([t, info]), onFinal: (t, info) => finals.push([t, info]) });
  await voice.start();
  const rec = R.made[0];
  rec.onresult({ results: [Object.assign([{ transcript: 'open settings', confidence: 0.9 }], { isFinal: true }), Object.assign([{ transcript: ' and scroll' }], { isFinal: false })] });
  assert.deepEqual(seen.at(-1), ['open settings and scroll', { finalPrefix: 'open settings', rec: 1 }]);
  rec.onresult({ results: [Object.assign([{ transcript: 'open settings', confidence: 0.9 }], { isFinal: true }), Object.assign([{ transcript: ' and scroll down', confidence: 0.4 }], { isFinal: true })] });
  assert.equal(seen.at(-1)[1].finalPrefix, 'open settings and scroll down');
  rec.stop();
  await new Promise((r) => setTimeout(r, 5));
  assert.deepEqual(finals, [['open settings and scroll down', { conf: 0.4, rec: 1 }]]);
  // without any confidence from the engine nothing is claimed
  await voice.start();
  R.made[1].onresult(result('scroll down'));
  R.made[1].stop();
  await new Promise((r) => setTimeout(r, 5));
  assert.equal(finals.at(-1)[1].conf, undefined);
  assert.equal(finals.at(-1)[1].rec, 2, 'a new recognition has a new id');
});

test('R10 (web): a recognition that was cancelled, or replaced, cannot speak again: its late results and its late end are dropped', async () => {
  const R = fakeRecognition();
  const partials = [];
  const finals = [];
  const states = [];
  const voice = new Voice({ lang: 'en-US', env: { Recognition: R }, onPartial: (t) => partials.push(t), onFinal: (t) => finals.push(t), onState: (s) => states.push(s) });
  await voice.start();
  const a = R.made[0];
  a.onresult(result('', 'scroll down'));
  voice.cancel();
  a.onresult(result('', 'scroll down again')); // the engine delivers after abort(): dropped
  assert.deepEqual(partials, ['scroll down']);
  await new Promise((r) => setTimeout(r, 5));
  assert.deepEqual(finals, [], 'cancel never produces a final');
  assert.equal(voice.rec, null);
  // a replaced recognition: its late end must not clear the new one
  await voice.start();
  const b = R.made[1];
  assert.equal(voice.rec, b);
  a.onend?.();
  assert.equal(voice.rec, b, 'the old recognition\'s end did not clobber the new one');
  b.onresult(result('', 'page down'));
  assert.equal(partials.at(-1), 'page down');
});
