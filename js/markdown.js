// A small, safe Markdown subset for the answer card. `parseMarkdown` is pure
// and returns blocks of h3 | p | ol | ul with inline runs of text | b | code.
// `renderBlocks` builds DOM with createElement/textContent only, so model
// output can never produce a link, image, script or any attribute other than dir="auto".

function inlines(s) {
  const out = [];
  const rx = /\*\*(.+?)\*\*|`(.+?)`/g;
  let last = 0;
  let m;
  while ((m = rx.exec(s))) {
    if (m.index > last) out.push({ type: 'text', text: s.slice(last, m.index) });
    if (m[1] != null) out.push({ type: 'b', text: m[1] });
    else out.push({ type: 'code', text: m[2] });
    last = m.index + m[0].length;
  }
  if (last < s.length) out.push({ type: 'text', text: s.slice(last) });
  return out;
}

const plain = (runs) => runs.map((r) => r.text).join('');

export function parseMarkdown(md) {
  const blocks = [];
  let list = null;
  const close = () => { list = null; };
  for (const line of String(md ?? '').split('\n')) {
    let m;
    if ((m = /^#{1,3}\s+(.*)$/.exec(line))) {
      close();
      const runs = inlines(m[1]);
      blocks.push({ type: 'h3', runs, text: plain(runs) });
    } else if ((m = /^\s*\d+[.)]\s+(.*)$/.exec(line))) {
      if (!list || list.type !== 'ol') { list = { type: 'ol', items: [] }; blocks.push(list); }
      list.items.push(inlines(m[1]));
    } else if ((m = /^\s*[-*•]\s+(.*)$/.exec(line))) {
      if (!list || list.type !== 'ul') { list = { type: 'ul', items: [] }; blocks.push(list); }
      list.items.push(inlines(m[1]));
    } else if (!line.trim()) {
      close();
    } else {
      close();
      const runs = inlines(line);
      blocks.push({ type: 'p', runs, text: plain(runs) });
    }
  }
  return blocks;
}

function fill(el, runs, doc) {
  for (const r of runs) {
    if (r.type === 'text') el.appendChild(doc.createTextNode(r.text));
    else {
      const e = doc.createElement(r.type === 'b' ? 'b' : 'code');
      e.textContent = r.text;
      el.appendChild(e);
    }
  }
}

export function renderBlocks(root, blocks, doc = globalThis.document) {
  const nodes = [];
  for (const b of blocks) {
    const el = doc.createElement(b.type);
    if (b.type === 'ol' || b.type === 'ul') {
      for (const it of b.items) {
        const li = doc.createElement('li');
        li.setAttribute('dir', 'auto');
        fill(li, it, doc);
        el.appendChild(li);
      }
    } else {
      el.setAttribute('dir', 'auto'); // the only attribute the renderer writes (I5)
      fill(el, b.runs, doc);
    }
    nodes.push(el);
  }
  root.replaceChildren(...nodes);
}
