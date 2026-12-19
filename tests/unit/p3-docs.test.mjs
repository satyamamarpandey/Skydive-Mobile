// P3-11: the owner handoff documents exist and contain what the roadmap lists.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const read = (p) => readFile(fileURLToPath(new URL(`../../${p}`, import.meta.url)), 'utf8');
const has = (text, words, name) => { for (const w of words) assert.match(text, new RegExp(w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'i'), `${name} lacks "${w}"`); };

test('docs/PENTEST-SCOPE.md has the target, rules, in-scope and out-of-scope lists, deliverables, tester profile and effort', async () => {
  const t = await read('docs/PENTEST-SCOPE.md');
  has(t, ['## Target', '## Architecture in one page', '## Rules of engagement', '## In scope', '## Out of scope', '## Accounts and access', '## Deliverables', '## Tester profile', '## Expected effort'], 'PENTEST-SCOPE');
  has(t, ['release.json', 'ARCHITECTURE.md', 'DOM XSS', 'Trusted Types', 'CSP bypass', 'Gate and confirmation bypass', 'homoglyph', 'Share-target', 'Service-worker cache integrity', 'vault', 'connect-src', 'import as attack input', 'Camera, screen capture', 'hostile-strings', 'CVSS', 'Denial of service', 'Physical access', 'zero-day', 'low limit', 'Demo', '1 to 2 weeks', 'LLM'], 'PENTEST-SCOPE');
  for (const i of ['I1', 'I4', 'I12', 'I11', 'I13', 'I14', 'I15', 'I16']) assert.match(t, new RegExp(`\\b${i}\\b`), i);
});

test('docs/DEVICE-TEST-CHECKLIST.md is a table with every device and every row the roadmap names', async () => {
  const t = await read('docs/DEVICE-TEST-CHECKLIST.md');
  has(t, ['iPhone, current iOS', 'iPhone, previous iOS', 'Safari', 'Android, Chrome', 'Samsung Internet', 'Firefox', 'iPad', 'Desktop, Chrome', 'Desktop, Safari', 'Desktop, Firefox', 'Edge'], 'DEVICE-TEST-CHECKLIST');
  has(t, ['Install and launch offline', 'Update notice', 'Speech recognition, in the browser', 'Speech recognition, installed', 'iOS question', 'Keyboard dictation fallback', 'Voice per language', 'Test voice', 'Camera start, indicator, stop on background', 'Paste and Photos', 'Share target', 'RTL layout in Arabic', 'Notch and safe areas', 'Confirmation pill tap targets', 'Passkey lock', 'Notification and badge', 'Headers', 'curl -I', 'Cold-start time on mobile data', 'Text size 200%'], 'DEVICE-TEST-CHECKLIST');
  assert.ok((t.match(/^\| \d+ \|/gm) || []).length >= 20, 'a numbered row per check');
});

test('docs/OWNER-CHECKLIST.md is in the final order and SECURITY.md has the Bug bounty section', async () => {
  const t = await read('docs/OWNER-CHECKLIST.md');
  const order = ['Domain and host', 'Account security', 'Repository settings', 'Deploy from tags', 'DEPLOY_URL', 'Re-pick the default models', 'Native reviews', 'Language evaluation sheet', 'Device checklist', 'Commission the penetration test', 'Fix the findings', 'Publish the security wording'];
  let at = -1;
  for (const h of order) { const i = t.indexOf(h); assert.ok(i > at, `"${h}" is missing or out of order`); at = i; }
  assert.match(t, /unhackable/);
  assert.match(t, /bank-grade/);
  const s = await read('SECURITY.md');
  assert.match(s, /^## Bug bounty$/m);
  assert.match(s, /None yet/);
  assert.match(s, /credited/);
});
