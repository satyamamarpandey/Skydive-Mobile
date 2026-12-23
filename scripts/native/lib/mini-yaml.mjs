// A small YAML reader for the two files the iOS checks read (ios/project.yml and .github/workflows/ios.yml). It is NOT a
// general YAML parser: it understands block mappings, block sequences (of scalars and of mappings), inline flow lists of
// scalars (`[a, b]`), literal block scalars (`|`), quoted and plain scalars, and `#` comments. Anything else throws, so a
// construct it does not know cannot be silently misread.

function stripComment(s) {
  let q = null;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (q) { if (c === q) q = null; continue; }
    if (c === '"' || c === "'") { if (i === 0 || /[\s:\[,-]/.test(s[i - 1])) q = c; continue; }
    if (c === '#' && (i === 0 || /\s/.test(s[i - 1]))) return s.slice(0, i);
  }
  return s;
}

function scalar(raw) {
  const s = raw.trim();
  if (s === '') return '';
  if (s.startsWith('[') && s.endsWith(']')) {
    const inner = s.slice(1, -1).trim();
    return inner === '' ? [] : inner.split(',').map((x) => scalar(x));
  }
  if (s.startsWith('{')) throw new Error(`flow mapping not supported: ${s}`);
  if ((s.startsWith('"') && s.endsWith('"') && s.length >= 2) || (s.startsWith("'") && s.endsWith("'") && s.length >= 2)) return s.slice(1, -1);
  if (s === 'true') return true;
  if (s === 'false') return false;
  if (s === 'null' || s === '~') return null;
  return s;
}

export function parseYaml(text) {
  const lines = text.replace(/\r\n/g, '\n').split('\n').map((l, i) => ({ n: i + 1, raw: l }));
  let pos = 0;

  const indentOf = (l) => l.raw.length - l.raw.trimStart().length;
  const skip = () => {
    while (pos < lines.length) {
      const t = stripComment(lines[pos].raw).trim();
      if (t === '' || t === '---') pos++; else break;
    }
  };

  function splitKey(content, n) {
    // key: value (the colon must be followed by a space or end of line, and not be inside quotes)
    let q = null;
    for (let i = 0; i < content.length; i++) {
      const c = content[i];
      if (q) { if (c === q) q = null; continue; }
      if (c === '"' || c === "'") { q = c; continue; }
      if (c === ':' && (i === content.length - 1 || content[i + 1] === ' ')) return [content.slice(0, i).trim().replace(/^["']|["']$/g, ''), content.slice(i + 1)];
    }
    throw new Error(`line ${n}: expected "key: value": ${content}`);
  }

  function block(indent) {
    skip();
    if (pos >= lines.length) return null;
    const first = stripComment(lines[pos].raw);
    if (first.trim().startsWith('- ') || first.trim() === '-') return sequence(indent);
    return mapping(indent);
  }

  function sequence(indent) {
    const out = [];
    for (;;) {
      skip();
      if (pos >= lines.length) break;
      const l = lines[pos];
      const line = stripComment(l.raw);
      if (indentOf(l) !== indent || !line.trim().startsWith('-')) break;
      const rest = line.trim().slice(1).trim();
      if (rest === '') { pos++; out.push(block(indent + 2)); continue; }
      if (/^[^\s"'\[{][^:]*:(\s|$)/.test(rest) || /^["'][^"']*["']:(\s|$)/.test(rest)) {
        // a mapping starting on the dash line: re-read the rest as a mapping at indent + 2
        const dashCol = line.indexOf('-');
        lines[pos] = { n: l.n, raw: `${' '.repeat(dashCol + 2)}${rest}` };
        out.push(mapping(dashCol + 2));
      } else { out.push(scalar(rest)); pos++; }
    }
    return out;
  }

  function mapping(indent) {
    const out = {};
    for (;;) {
      skip();
      if (pos >= lines.length) break;
      const l = lines[pos];
      const line = stripComment(l.raw);
      const ind = indentOf(l);
      if (ind < indent) break;
      if (ind > indent) throw new Error(`line ${l.n}: unexpected indent`);
      if (line.trim().startsWith('- ')) break;
      const [key, rest0] = splitKey(line.trim(), l.n);
      const rest = rest0.trim();
      pos++;
      if (rest === '|' || rest === '|-' || rest === '>' || rest === '>-') {
        const body = [];
        let blockIndent = null;
        while (pos < lines.length) {
          const bl = lines[pos];
          if (bl.raw.trim() === '') { body.push(''); pos++; continue; }
          const bi = indentOf(bl);
          if (bi <= indent) break;
          blockIndent ??= bi;
          body.push(bl.raw.slice(blockIndent));
          pos++;
        }
        out[key] = body.join('\n').replace(/\n+$/, '');
      } else if (rest === '') {
        skip();
        if (pos < lines.length) {
          const next = lines[pos];
          const ni = indentOf(next);
          const isDash = stripComment(next.raw).trim().startsWith('-');
          if (ni > indent || (isDash && ni === indent)) out[key] = block(ni);
          else out[key] = null;
        } else out[key] = null;
      } else out[key] = scalar(rest);
    }
    return out;
  }

  skip();
  const result = block(indentOf(lines[pos] ?? { raw: '' }));
  skip();
  if (pos < lines.length) throw new Error(`line ${lines[pos].n}: could not parse`);
  return result;
}

// ---------------------------------------------------------------------------------------------------------------------------------
// A strict line check for what GitHub's own YAML parser refuses but a forgiving reader lets through. parseYaml above accepts
// `name: A (b): c` (it splits at the first colon); YAML 1.2 does not: a plain scalar cannot contain ": " ("mapping values are
// not allowed in this context"), which made .github/workflows/ios.yml invalid from the day it was written. This returns a list of
// messages (empty when the text is acceptable). It is deliberately conservative: it knows block mappings and sequences, comments,
// quoted scalars, flow lists and block scalars, and it reports anything it cannot place rather than guessing.
export function lintYamlStrict(text) {
  const problems = [];
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const keysAt = new Map(); // indent -> { parentLine, keys:Set } for the mapping currently open at that indent
  let blockIndent = null; // inside a | or > block scalar owned by a key at this indent
  let plainOwner = null; // indent of the key whose plain scalar may continue on the next lines
  const stack = []; // open mappings: { indent, keys }
  const indentChars = /^[ ]*/;

  const plainProblem = (v, n, what) => {
    const s = v.trim();
    if (s === '') return;
    const c = s[0];
    if (c === '"' || c === "'") {
      // quoted: it must close on this line (a multi-line quoted scalar is not used in workflows) and nothing but a comment may follow
      const close = (() => { for (let i = 1; i < s.length; i++) { if (s[i] === c) { if (c === "'" && s[i + 1] === "'") { i++; continue; } return i; } if (c === '"' && s[i] === '\\') i++; } return -1; })();
      if (close < 0) problems.push(`line ${n}: unterminated ${c} quote in ${what}`);
      else if (s.slice(close + 1).trim() !== '' && !/^\s+#/.test(s.slice(close + 1))) problems.push(`line ${n}: text after the closing quote in ${what}`);
      return;
    }
    if (c === '[' || c === '{') {
      if (c === '{') { /* flow mapping: accept if brackets balance */ }
      let depth = 0; let q = null;
      for (const ch of s) { if (q) { if (ch === q) q = null; continue; } if (ch === '"' || ch === "'") q = ch; else if (ch === '[' || ch === '{') depth++; else if (ch === ']' || ch === '}') depth--; }
      if (depth !== 0 || q) problems.push(`line ${n}: unbalanced flow collection in ${what} (a flow collection must close on the same line)`);
      return;
    }
    if (c === '|' || c === '>') return; // block scalar header, handled by the caller
    if ('@`%'.includes(c)) problems.push(`line ${n}: a plain scalar cannot start with "${c}" in ${what}; quote it`);
    else if ((c === '*' || c === '&' || c === '!') ) problems.push(`line ${n}: "${c}" starts an alias, anchor or tag in ${what}; quote it`);
    else if (c === ',' || c === ']' || c === '}' || c === '#') problems.push(`line ${n}: a plain scalar cannot start with "${c}" in ${what}`);
    else if ((c === '?' || c === ':' || c === '-') && /^[?:-](\s|$)/.test(s)) problems.push(`line ${n}: "${c} " starts a nested structure, not a value, in ${what}`);
    if (/:(\s|$)/.test(s)) problems.push(`line ${n}: a plain scalar in ${what} contains ": " (mapping values are not allowed there); quote the whole value: ${s.slice(0, 70)}`);
  };

  // Split a content line into [key, rest] using the YAML rule: the key ends at the first colon followed by a space or the end, outside quotes.
  const keySplit = (content) => {
    if (content[0] === '"' || content[0] === "'") {
      const q = content[0];
      let i = 1;
      while (i < content.length && content[i] !== q) i++;
      if (content[i + 1] === ':' && (i + 2 >= content.length || content[i + 2] === ' ')) return [content.slice(1, i), content.slice(i + 2)];
      return null;
    }
    const m = /^([^\s#'"\[\]{},&*!|>%@`][^#]*?|[^\s#][^#]*?):(\s+|$)/.exec(content);
    if (!m) return null;
    return [m[1], content.slice(m[0].length)];
  };

  for (let i = 0; i < lines.length; i++) {
    const n = i + 1;
    const raw = lines[i];
    const lead = indentChars.exec(raw)[0].length;
    if (/^[ ]*\t/.test(raw)) { problems.push(`line ${n}: a tab in the indentation`); continue; }
    if (blockIndent !== null) {
      if (raw.trim() === '' || lead > blockIndent) continue;
      blockIndent = null;
    }
    const trimmedRaw = raw.trim();
    if (trimmedRaw === '' || trimmedRaw.startsWith('#') || trimmedRaw === '---' || trimmedRaw === '...') { continue; }
    const content = stripComment(raw).trimEnd().trim();
    // continuation of a multi-line plain scalar
    if (plainOwner !== null && lead > plainOwner && !content.startsWith('- ') && content !== '-') {
      if (/:(\s|$)/.test(content)) problems.push(`line ${n}: a continuation line of a plain scalar contains ": "; quote the whole value`);
      continue;
    }
    plainOwner = null;
    let body = content; let ind = lead;
    // a sequence entry: "- value" or "- key: value" (the key then lives at lead + 2)
    while (body === '-' || body.startsWith('- ')) {
      const rest = body.slice(1).trimStart();
      ind = lead + (body.length - rest.length);
      body = rest;
      while (stack.length && stack[stack.length - 1].indent >= ind && stack[stack.length - 1].indent !== ind) stack.pop();
      if (stack.length && stack[stack.length - 1].indent === ind) stack.pop(); // a new entry opens a new mapping at this indent
      if (body === '') break;
    }
    if (body === '') continue;
    const ks = keySplit(body);
    if (!ks) {
      // a bare scalar: only valid as a sequence item (it started with "- ") or inside a flow/quoted context
      if (ind === lead) problems.push(`line ${n}: expected "key: value" or a "- " entry: ${body.slice(0, 70)}`);
      else plainProblem(body, n, 'a list item');
      if (ind !== lead) plainOwner = lead;
      continue;
    }
    const [key, rest] = ks;
    while (stack.length && stack[stack.length - 1].indent > ind) stack.pop();
    let top = stack[stack.length - 1];
    if (!top || top.indent < ind) { top = { indent: ind, keys: new Set() }; stack.push(top); }
    if (top.keys.has(key)) problems.push(`line ${n}: duplicate key "${key}"`);
    top.keys.add(key);
    const v = rest.trim();
    if (/^[|>][+-]?\d?$/.test(v)) { blockIndent = ind; continue; }
    plainProblem(v, n, `the value of "${key}"`);
    if (v !== '' && !'"\'[{|>'.includes(v[0])) plainOwner = ind;
  }
  return problems;
}
