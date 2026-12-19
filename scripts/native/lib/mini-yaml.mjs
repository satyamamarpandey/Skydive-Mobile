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
