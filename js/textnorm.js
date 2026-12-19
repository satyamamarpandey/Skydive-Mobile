// Text normalisation for the safety gate (I12). Pure, no DOM.
//
//   displayText  what is shown or sent: NFKC, no format or control characters.
//   fold         match form A: case, accents and Arabic marks removed.
//   skeleton     match form B: fold, then look-alike letters mapped to ASCII.
//   collapseSpaced  "s.e.n.d" -> "send".
//   squeezeCjk   "发 送" -> "发送".
//   matchForms   every form a label is tested in.
//   mixedScript  a word that mixes Latin, Cyrillic or Greek letters.

import { CONFUSABLES } from './confusables.js';

/** NFKC, line breaks and tabs to spaces, no format or control characters, single spaces. */
export function displayText(s) {
  return String(s ?? '')
    .normalize('NFKC')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/[\p{Cf}\p{Cc}]/gu, '')
    .replace(/\s+/g, ' ')
    .trim();
}

const CASED_SCRIPT = /^(?:\p{Script=Latin}|\p{Script=Greek}|\p{Script=Cyrillic})$/u;
// Tatweel, harakat and the Quranic and extended marks; then letter variants (Persian and Urdu forms included).
const ARABIC_MARKS = /[\u0610-\u061A\u0640\u064B-\u065F\u0670\u06D6-\u06DC\u06DF-\u06E4\u06E7\u06E8\u06EA-\u06ED\u08D3-\u08E1\u08E3-\u08FF]/g;
const ARABIC_MAP = { 'أ': 'ا', 'إ': 'ا', 'آ': 'ا', 'ٱ': 'ا', 'ى': 'ي', 'ی': 'ي', 'ة': 'ه', 'ہ': 'ه', 'ھ': 'ه', 'ە': 'ه', 'ۃ': 'ه', 'ک': 'ك' };
const ARABIC_LETTERS = new RegExp(`[${Object.keys(ARABIC_MAP).join('')}]`, 'g');
// Devanagari: nukta and Vedic accents are dropped, chandrabindu reads as anusvara. Vowel signs stay.
const DEVANAGARI_MARKS = /[\u093C\u0951-\u0954]/g;

/** Match form A. */
export function fold(s) {
  let t = displayText(s).toLowerCase().replace(/ß/g, 'ss').replace(/ı/g, 'i').replace(/ſ/g, 's').normalize('NFD');
  // Remove combining marks that follow a Latin, Greek or Cyrillic letter. Other scripts keep theirs.
  let out = '';
  let lastBase = false;
  for (const ch of t) {
    if (/^\p{M}$/u.test(ch)) {
      if (lastBase) continue;
      out += ch;
      continue;
    }
    lastBase = CASED_SCRIPT.test(ch) || SIGNS.has(ch); // a mark on a look-alike digit hides nothing either
    out += ch;
  }
  out = out.replace(ARABIC_MARKS, '').replace(ARABIC_LETTERS, (c) => ARABIC_MAP[c]);
  out = out.replace(DEVANAGARI_MARKS, '').replace(/\u0901/g, '\u0902');
  return out.normalize('NFC');
}

const SIGNS = new Set(['0', '1', '3', '4', '5', '7', '@', '$']);

/** Match form B: look-alikes mapped to ASCII. Digits and signs only inside a token that has a letter. */
export function skeleton(s) {
  return fold(s)
    .split(' ')
    .map((tok) => {
      const hasLetter = /\p{L}/u.test(tok);
      let o = '';
      for (const ch of tok) {
        if (SIGNS.has(ch) && !hasLetter) o += ch;
        else o += CONFUSABLES.get(ch) ?? ch;
      }
      return o;
    })
    .join(' ');
}

const SPACED = /(?<![\p{L}\p{N}])(?:\p{L}[\s.\-_·•*|/]){2,}\p{L}(?![\p{L}\p{N}])/gu;

/** Joins letters spread out with separators. Two-letter runs such as "U.S." are left alone. */
export function collapseSpaced(s) {
  return String(s ?? '').replace(SPACED, (m) => m.replace(/[\s.\-_·•*|/]/gu, ''));
}

// The other direction: Latin look-alikes inside a word that has Cyrillic letters ("Удaлить" with a Latin a).
const TO_CYRILLIC = new Map();
for (const [k, v] of CONFUSABLES) if (/\p{Script=Cyrillic}/u.test(k) && !TO_CYRILLIC.has(v)) TO_CYRILLIC.set(v, k);
const cyrillicForm = (folded) => folded
  .split(' ')
  .map((tok) => (/\p{Script=Cyrillic}/u.test(tok) ? [...tok].map((ch) => TO_CYRILLIC.get(ch) ?? ch).join('') : tok))
  .join(' ');

// Han, kana and Hangul are written without spaces: "发 送" is "发送". Only spaces between two such characters go.
const CJK = String.raw`[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}ー々〆]`;
const CJK_GAP = new RegExp(`(?<=${CJK})\\s+(?=${CJK})`, 'gu');

/** Removes spaces between CJK characters. */
export function squeezeCjk(s) {
  return String(s ?? '').replace(CJK_GAP, '');
}

/** Every form a name is tested in (deduplicated). */
export function matchForms(s) {
  const a = fold(s);
  const b = skeleton(s);
  return [...new Set([a, b, collapseSpaced(a), collapseSpaced(b), cyrillicForm(a), squeezeCjk(a)])];
}

const LATIN = /\p{Script=Latin}/u;
const CYRILLIC = /\p{Script=Cyrillic}/u;
const GREEK = /\p{Script=Greek}/u;

/** True if any word mixes letters of at least two of Latin, Cyrillic and Greek. */
export function mixedScript(s) {
  for (const run of displayText(s).match(/\p{L}+/gu) || []) {
    let n = 0;
    if (LATIN.test(run)) n++;
    if (CYRILLIC.test(run)) n++;
    if (GREEK.test(run)) n++;
    if (n >= 2) return true;
  }
  return false;
}

const HIDDEN_NAMES = {
  '\u202A': 'LRE', '\u202B': 'RLE', '\u202C': 'PDF', '\u202D': 'LRO', '\u202E': 'RLO',
  '\u2066': 'LRI', '\u2067': 'RLI', '\u2068': 'FSI', '\u2069': 'PDI', '\u200E': 'LRM', '\u200F': 'RLM', '\u061C': 'ALM',
  '\u200B': 'ZWSP', '\u200C': 'ZWNJ', '\u200D': 'ZWJ', '\u2060': 'WJ', '\uFEFF': 'BOM', '\u00AD': 'SHY', '\u2028': 'LS', '\u2029': 'PS',
};
// Everything that takes no visible space: format characters (bidi controls, zero-width characters, tag characters),
// control characters other than line break and tab, private-use code points, line and paragraph separators,
// variation selectors other than the emoji and text ones, and the letters and symbols that are drawn as a blank.
const HIDDEN_RX = /[\p{Cf}\p{Co}\p{Zl}\p{Zp}\u0000-\u0008\u000B-\u001F\u007F-\u009F\uFE00-\uFE0D\u{E0100}-\u{E01EF}\u115F\u1160\u3164\uFFA0\u2800]/gu;
const JOINS_BEFORE = /[\p{L}\p{M}\p{Extended_Pictographic}\uFE0F\u{1F3FB}-\u{1F3FF}]$/u;
const JOINS_AFTER = /^[\p{L}\p{M}\p{Extended_Pictographic}]/u;

/**
 * Characters that cannot be seen, written as visible ⟦RLO⟧-style markers: a preview must show them, not obey or
 * hide them. Covers bidi overrides, embeddings, isolates and marks, zero-width and other format characters, tag
 * characters (⟦TAG x⟧ shows the hidden ASCII letter), stray control characters and blank look-alikes.
 * A zero-width joiner or non-joiner between two letters or emoji is ordinary spelling (Hindi, Persian, emoji
 * families) and is left alone.
 */
export function showBidi(s) {
  const str = String(s ?? '');
  return str.replace(HIDDEN_RX, (c, at) => {
    if ((c === '\u200C' || c === '\u200D') && JOINS_BEFORE.test(str.slice(Math.max(0, at - 2), at)) && JOINS_AFTER.test(str.slice(at + 1, at + 3))) return c;
    const cp = c.codePointAt(0);
    if (cp >= 0xE0020 && cp <= 0xE007E) return `⟦TAG ${String.fromCodePoint(cp - 0xE0000)}⟧`;
    return `⟦${HIDDEN_NAMES[c] || `U+${cp.toString(16).toUpperCase().padStart(4, '0')}`}⟧`;
  });
}
export { showBidi as showHidden };
