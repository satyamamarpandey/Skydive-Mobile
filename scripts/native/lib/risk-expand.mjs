// Expands the English risk-word regex fragments of js/risk-words.js into finite word lists (docs/NATIVE-APPS-SPEC.md 2.3 rule 6).
//
// A fragment is a `|` list of alternatives. The syntax used in the data is tiny:
//   literals, (?:a|b) groups, ? after a character or a group, and \s+ (a run of white space).
// A space in the output means "a run of white space", exactly as for every other language (safety.js escapeRe).
// An alternative that uses anything else (for example [\s-]*, an unbounded gap) is NOT expanded: it is returned
// as a marked regex fragment and listed in the report, because it cannot be written with the subset of rule 1.

export function expandFragment(src) {
  const alts = splitTop(src);
  const words = [];
  const fragments = [];
  for (const alt of alts) {
    try {
      const list = expandAlt(alt);
      for (const w of list) words.push(w);
    } catch {
      fragments.push(alt);
    }
  }
  return { words: [...new Set(words)].sort(), fragments };
}

function splitTop(s) {
  const parts = [];
  let depth = 0;
  let cur = '';
  let cls = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '\\') { cur += c + s[++i]; continue; }
    if (cls) { cur += c; if (c === ']') cls = false; continue; }
    if (c === '[') { cls = true; cur += c; continue; }
    if (c === '(') depth++;
    if (c === ')') depth--;
    if (c === '|' && depth === 0) { parts.push(cur); cur = ''; continue; }
    cur += c;
  }
  parts.push(cur);
  return parts;
}

// Returns the list of strings a sequence matches. Throws on anything outside the small syntax.
function expandAlt(s) {
  let i = 0;
  const seq = () => {
    let acc = [''];
    while (i < s.length && s[i] !== ')' && s[i] !== '|') {
      let unit; // list of strings
      const c = s[i];
      if (c === '(') {
        if (s.slice(i, i + 3) !== '(?:') throw new Error('capture group');
        i += 3;
        unit = [];
        for (;;) {
          for (const x of seq()) unit.push(x);
          if (s[i] === '|') { i++; continue; }
          if (s[i] === ')') { i++; break; }
          throw new Error('unbalanced');
        }
      } else if (c === '\\') {
        const n = s[i + 1];
        if (n === 's' && s[i + 2] === '+') { unit = [' ']; i += 3; } else throw new Error(`escape \\${n}`);
        acc = acc.flatMap((a) => unit.map((u) => a + u));
        continue;
      } else if ('[]{}*+.^$'.includes(c)) {
        throw new Error(`metacharacter ${c}`);
      } else {
        unit = [c];
        i++;
      }
      if (s[i] === '?') { unit = ['', ...unit]; i++; }
      else if (s[i] === '*' || s[i] === '+' || s[i] === '{') throw new Error('quantifier');
      acc = acc.flatMap((a) => unit.map((u) => a + u));
    }
    return acc;
  };
  const out = [];
  for (;;) {
    for (const x of seq()) out.push(x);
    if (i >= s.length) break;
    throw new Error('unbalanced');
  }
  return out;
}
