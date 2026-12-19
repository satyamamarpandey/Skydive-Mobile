import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RISK_WORDS, BACK_WORDS, NO_SPACE } from '../../js/risk-words.js';
import { fold } from '../../js/textnorm.js';
import { classify } from '../../js/safety.js';

const LANGS = ['en', 'es', 'pt', 'fr', 'de', 'id', 'tr', 'hi', 'ar', 'ru', 'zh', 'ja', 'bn', 'ur'];
const CATS = ['send', 'delete', 'pay', 'credentials', 'call'];

test('every language has all five categories; English holds regex sources', () => {
  for (const c of CATS) {
    assert.deepEqual(Object.keys(RISK_WORDS[c]).sort(), [...LANGS].sort(), c);
    assert.equal(typeof RISK_WORDS[c].en, 'string');
    for (const l of LANGS.filter((x) => x !== 'en')) assert.ok(Array.isArray(RISK_WORDS[c][l]) && RISK_WORDS[c][l].length > 0, `${c}.${l}`);
  }
  assert.deepEqual([...NO_SPACE].sort(), ['ja', 'zh']);
});

test('every entry is its own fold, non-empty and at most 40 characters', () => {
  for (const c of CATS) {
    for (const [l, v] of Object.entries(RISK_WORDS[c])) {
      if (l === 'en') continue;
      for (const w of v) {
        assert.equal(fold(w), w, `${c}.${l}: ${w}`);
        assert.ok(w.length > 0 && w.length <= 40, `${c}.${l}: ${w}`);
      }
    }
  }
  for (const [l, v] of Object.entries(BACK_WORDS)) for (const w of v) assert.equal(fold(w), w, `back.${l}: ${w}`);
});

test('no back word classifies as risky', () => {
  for (const [l, v] of Object.entries(BACK_WORDS)) for (const w of v) assert.equal(classify(w), null, `${l}: ${w}`);
  assert.deepEqual(Object.keys(BACK_WORDS).sort(), LANGS.filter((x) => x !== 'en').sort());
});
