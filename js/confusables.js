// A hand-kept subset of the Unicode confusables data (UTS #39): letters from
// other alphabets that look like ASCII Latin. Sources are lower case, as they
// are after fold(). Targets are always ASCII. This only ever adds
// confirmations: a skeleton form is one more way to match a risk word.

const PAIRS = {
  // Cyrillic
  'а': 'a', 'в': 'b', 'е': 'e', 'к': 'k', 'м': 'm', 'н': 'h', 'о': 'o', 'р': 'p', 'с': 'c', 'т': 't', 'у': 'y', 'х': 'x',
  'і': 'i', 'ј': 'j', 'ѕ': 's', 'һ': 'h', 'ԁ': 'd', 'ԛ': 'q', 'ԝ': 'w', 'ё': 'e',
  // Greek
  'α': 'a', 'β': 'b', 'ε': 'e', 'η': 'n', 'ι': 'i', 'κ': 'k', 'ν': 'v', 'ο': 'o', 'ρ': 'p', 'τ': 't', 'υ': 'u', 'χ': 'x', 'ω': 'w',
  // Armenian
  'ո': 'n', 'ս': 'u', 'օ': 'o',
  // Latin look-alikes
  'ɑ': 'a', 'ɡ': 'g', 'ɩ': 'i', 'ʟ': 'l', 'ꜱ': 's',
  // Digits and signs (applied by skeleton() only in a token that also has a letter)
  '0': 'o', '1': 'l', '3': 'e', '4': 'a', '5': 's', '7': 't', '@': 'a', '$': 's',
};

export const CONFUSABLES = new Map(Object.entries(PAIRS));
