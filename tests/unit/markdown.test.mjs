import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseMarkdown } from '../../js/markdown.js';

test('markup in model output stays literal text', () => {
  const blocks = parseMarkdown('<img src=x onerror=alert(1)> **b**');
  assert.equal(blocks.length, 1);
  assert.equal(blocks[0].type, 'p');
  assert.match(blocks[0].text, /<img src=x onerror=alert\(1\)>/);
  assert.equal(blocks[0].runs.filter((r) => r.type === 'b').length, 1);
});

test('only h3, p, ol, ul blocks and text, b, code runs can come out', () => {
  const md = '# Title\nintro `code` and **bold**\n\n1. one\n2. two\n- a\n- b\n[link](javascript:alert(1))\n![img](x)';
  const blocks = parseMarkdown(md);
  for (const b of blocks) {
    assert.ok(['h3', 'p', 'ol', 'ul'].includes(b.type), b.type);
    const runs = b.items ? b.items.flat() : b.runs;
    for (const r of runs) assert.ok(['text', 'b', 'code'].includes(r.type), r.type);
  }
  assert.deepEqual(blocks.map((b) => b.type), ['h3', 'p', 'ol', 'ul', 'p', 'p']);
  assert.equal(blocks[2].items.length, 2);
});
