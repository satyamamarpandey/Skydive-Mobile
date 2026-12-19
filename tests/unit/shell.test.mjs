import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const root = (p) => fileURLToPath(new URL(`../../${p}`, import.meta.url));
const read = (p) => readFile(root(p), 'utf8');

const CSP =
  "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self' https: http://localhost:* http://127.0.0.1:*; manifest-src 'self'; worker-src 'self'; form-action 'self'; base-uri 'none'; object-src 'none'";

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
  for (const f of await readdir(root('js'))) {
    const src = await read(`js/${f}`);
    assert.doesNotMatch(src, /style\s*=\s*\\?["']/, `${f} writes a style attribute`);
    assert.doesNotMatch(src, /setAttribute\(\s*['"]style['"]/, `${f} sets a style attribute`);
    assert.doesNotMatch(src, /\beval\(|new Function\(/, `${f} uses eval`);
  }
});

test('innerHTML is used only by the practice phone and the overlay', async () => {
  for (const f of await readdir(root('js'))) {
    const src = await read(`js/${f}`);
    if (f === 'sandbox.js' || f === 'overlay.js') continue;
    assert.doesNotMatch(src, /\.innerHTML\b|insertAdjacentHTML|outerHTML/, `${f} uses innerHTML`);
  }
});

test('one version everywhere, and the service worker caches every file', async () => {
  const pkg = JSON.parse(await read('package.json'));
  const sw = await read('sw.js');
  const app = await read('js/app.js');
  const swv = /const VERSION = '([^']+)'/.exec(sw)[1];
  const appv = /export const VERSION = '([^']+)'/.exec(app)[1];
  assert.equal(pkg.version, '1.1.0');
  assert.equal(swv, pkg.version);
  assert.equal(appv, pkg.version);
  const shell = [...sw.slice(sw.indexOf('const SHELL'), sw.indexOf('];')).matchAll(/'\.\/([^']*)'/g)].map((m) => m[1]);
  for (const f of await readdir(root('js'))) assert.ok(shell.includes(`js/${f}`), `sw.js SHELL misses js/${f}`);
  assert.ok(shell.includes('css/app.css'));
  assert.ok(shell.includes('index.html'));
  for (const f of shell.filter((s) => s && !s.endsWith('/'))) await read(f); // every listed file exists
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
