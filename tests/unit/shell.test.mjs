import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { listFiles, staticGraph } from '../helpers/files.mjs';
import { fileURLToPath } from 'node:url';

const root = (p) => fileURLToPath(new URL(`../../${p}`, import.meta.url));
const read = (p) => readFile(root(p), 'utf8');

import { cspFor } from '../../scripts/headers.mjs';

const CSP = cspFor({ meta: true });

test('index.html carries the exact CSP as the second head element, and no inline script or style', async () => {
  const html = await read('index.html');
  assert.ok(html.includes(`<meta http-equiv="Content-Security-Policy" content="${CSP}">`));
  const head = html.slice(html.indexOf('<head>') + 6);
  const els = [...head.matchAll(/<(meta|link|title|script)\b[^>]*>/g)].map((m) => m[0]);
  assert.match(els[0], /charset/);
  assert.match(els[1], /Content-Security-Policy/);
  assert.match(html, /<meta name="referrer" content="no-referrer">/);
  for (const m of html.matchAll(/<script\b[^>]*>/g)) assert.match(m[0], /\bsrc=/, 'inline script');
  assert.doesNotMatch(html, /\son[a-z]+\s*=/i, 'inline event handler');
  assert.doesNotMatch(html, /\sstyle\s*=/i, 'inline style attribute');
  assert.doesNotMatch(html, /javascript:/i);
});

test('no inline style in any template string in js/', async () => {
  for (const f of await listFiles(root('js'))) {
    const src = await read(`js/${f}`);
    assert.doesNotMatch(src, /style\s*=\s*\\?["']/, `${f} writes a style attribute`);
    assert.doesNotMatch(src, /setAttribute\(\s*['"]style['"]/, `${f} sets a style attribute`);
    assert.doesNotMatch(src, /\beval\(|new Function\(/, `${f} uses eval`);
  }
});

test('innerHTML appears only in js/dom-safe.js (Trusted Types)', async () => {
  for (const f of await listFiles(root('js'))) {
    const src = await read(`js/${f}`);
    if (f === 'dom-safe.js') continue;
    assert.doesNotMatch(src, /\.innerHTML\b|insertAdjacentHTML|outerHTML/, `${f} uses innerHTML`);
  }
});

test('one version everywhere, and the service worker caches every file', async () => {
  const pkg = JSON.parse(await read('package.json'));
  const sw = await read('sw.js');
  const app = await read('js/app.js');
  const swv = /const VERSION = '([^']+)'/.exec(sw)[1];
  const appv = /export const VERSION = '([^']+)'/.exec(app)[1];
  assert.match(pkg.version, /^\d+\.\d+\.\d+$/);
  const changelog = await read('CHANGELOG.md');
  assert.equal(/^## (\d+\.\d+\.\d+)/m.exec(changelog)[1], pkg.version, 'CHANGELOG.md top entry must match the version');
  assert.equal(swv, pkg.version);
  assert.equal(appv, pkg.version);
  const shell = Object.keys(JSON.parse(/const SHELL = (\{.*\});/.exec(sw)[1]));
  for (const f of await listFiles(root('js'))) assert.ok(shell.includes(`js/${f}`), `sw.js SHELL misses js/${f}`);
  assert.ok(shell.includes('css/app.css'));
  assert.ok(shell.includes('index.html'));
  assert.ok(!shell.includes('sw.js'));
  for (const f of shell) await read(f); // every listed file exists
});

test('index.html preloads every statically imported module except app.js, alphabetically, before the module script', async () => {
  const html = await read('index.html');
  const hrefs = [...html.matchAll(/<link rel="modulepreload" href="js\/([^"]+)">/g)].map((m) => m[1]);
  const expected = staticGraph(root('js'));
  assert.deepEqual(hrefs, expected);
  assert.ok(html.lastIndexOf('rel="modulepreload"') < html.indexOf('<script type="module"'));
});

test('manifest: valid fields, icons and screenshots exist with the declared sizes', async () => {
  const m = JSON.parse(await read('manifest.webmanifest'));
  for (const k of ['name', 'short_name', 'start_url', 'scope', 'display', 'icons', 'id']) assert.ok(m[k], k);
  assert.equal(m.display, 'standalone');
  for (const i of [...m.icons, ...m.screenshots]) {
    const buf = await readFile(root(i.src));
    if (i.type === 'image/png' && i.sizes !== 'any') {
      const [w, h] = i.sizes.split('x').map(Number);
      assert.equal(buf.readUInt32BE(16), w, `${i.src} width`);
      assert.equal(buf.readUInt32BE(20), h, `${i.src} height`);
    }
  }
  assert.ok(m.icons.some((i) => i.purpose === 'maskable'));
});

test('P1 residual (c): the share target accepts only what plausibly comes from the OS share sheet', async () => {
  const sw = await read('sw.js');
  const src = /function fromShareSheet\(req\) \{[\s\S]*?\n\}\n/.exec(sw)[0];
  const make = (headers) => new Function('location', `${src}; return fromShareSheet;`)({ origin: 'https://updraft.example' })({ headers: new Headers(headers) });
  const own = 'https://updraft.example';
  const cases = [
    [{ 'sec-fetch-site': 'none' }, true],
    [{ 'sec-fetch-site': 'same-origin' }, true],
    [{ 'sec-fetch-site': 'same-origin', origin: 'null' }, true],
    [{ 'sec-fetch-site': 'cross-site', origin: 'https://evil.example' }, false],
    [{ 'sec-fetch-site': 'same-site', origin: 'https://other.updraft.example' }, false],
    [{ 'sec-fetch-site': 'cross-site' }, false],
    [{ 'sec-fetch-site': 'none', origin: 'https://evil.example' }, true],
    [{}, true],
    [{ origin: own }, true],
    [{ origin: 'https://evil.example' }, false],
    [{ origin: 'null' }, false],
  ];
  for (const [h, want] of cases) assert.equal(make(h), want, JSON.stringify(h));
  assert.match(sw, /if \(!fromShareSheet\(req\)\) return Response\.redirect\('\.\/', 303\);\n\s+const form = await req\.formData\(\)/, 'the check runs before the body is read');
});
