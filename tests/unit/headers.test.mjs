import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { cspFor, SECURITY_HEADERS, renderHeadersFile, PERMISSIONS_POLICY } from '../../scripts/headers.mjs';
import { createServer } from '../../scripts/serve.mjs';

const read = (p) => readFile(fileURLToPath(new URL(`../../${p}`, import.meta.url)), 'utf8');
const REQUIRED = ['Content-Security-Policy', 'Strict-Transport-Security', 'X-Content-Type-Options', 'X-Frame-Options', 'Referrer-Policy', 'Cross-Origin-Opener-Policy', 'Cross-Origin-Resource-Policy', 'Permissions-Policy', 'Cache-Control'];

test('_headers on disk equals renderHeadersFile() (run: node scripts/headers.mjs --write)', async () => {
  assert.equal(await read('_headers'), renderHeadersFile());
});

test('the <meta> CSP in index.html equals cspFor({meta:true}); the header form adds frame-ancestors', async () => {
  const html = await read('index.html');
  assert.ok(html.includes(`<meta http-equiv="Content-Security-Policy" content="${cspFor({ meta: true })}">`));
  assert.doesNotMatch(cspFor({ meta: true }), /frame-ancestors/);
  assert.match(cspFor({ meta: false }), /; frame-ancestors 'none'$/);
});

test('every header is in _headers and in a dev-server response; HSTS has no preload', async () => {
  const file = await read('_headers');
  const server = createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/`);
    for (const h of REQUIRED) {
      assert.ok(file.includes(`  ${h}: ${SECURITY_HEADERS[h]}`), `${h} in _headers`);
      assert.equal(res.headers.get(h), SECURITY_HEADERS[h], `${h} from the server`);
    }
  } finally {
    server.close();
  }
  assert.match(SECURITY_HEADERS['Strict-Transport-Security'], /^max-age=63072000; includeSubDomains$/);
  assert.doesNotMatch(file, /preload/i);
  assert.equal(SECURITY_HEADERS['Cache-Control'], 'no-cache');
});

test('Permissions-Policy: camera and microphone for self, geolocation off', () => {
  for (const frag of ['camera=(self)', 'microphone=(self)', 'geolocation=()', 'clipboard-read=(self)', 'fullscreen=(self)', 'display-capture=(self)', 'publickey-credentials-create=(self)', 'publickey-credentials-get=(self)', 'usb=()']) {
    assert.ok(PERMISSIONS_POLICY.split(', ').includes(frag), frag);
  }
});

test('no COEP header (it would break cross-origin model requests)', () => {
  assert.equal(Object.keys(SECURITY_HEADERS).some((k) => /embedder/i.test(k)), false);
});

test('Permissions-Policy names no feature Chrome does not recognise (it logs a console warning for each)', () => {
  assert.doesNotMatch(PERMISSIONS_POLICY, /\bbluetooth=/);
});
