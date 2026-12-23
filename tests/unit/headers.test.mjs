import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { cspFor, SECURITY_HEADERS, renderHeadersFile, PERMISSIONS_POLICY, ACCOUNT_CONNECT_HOSTS, withMetaCsp, securityHeaders } from '../../scripts/headers.mjs';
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

test('accounts variant of the CSP (docs/ACCOUNTS-SPEC.md 6.3): the two sign-in hosts are appended to connect-src and nothing else differs; the default is untouched', () => {
  assert.deepEqual([...ACCOUNT_CONNECT_HOSTS], ['https://identitytoolkit.googleapis.com', 'https://securetoken.googleapis.com']);
  for (const meta of [true, false]) {
    const base = cspFor({ meta });
    const acc = cspFor({ meta, accounts: true });
    assert.equal(cspFor({ meta, accounts: false }), base);
    assert.notEqual(acc, base);
    const dir = (csp) => Object.fromEntries(csp.split('; ').map((d) => [d.split(' ')[0], d]));
    const a = dir(base); const b = dir(acc);
    assert.deepEqual(Object.keys(a), Object.keys(b));
    for (const k of Object.keys(a)) if (k !== 'connect-src') assert.equal(b[k], a[k], k);
    assert.equal(b['connect-src'], `${a['connect-src']} ${ACCOUNT_CONNECT_HOSTS.join(' ')}`);
    assert.doesNotMatch(acc, /script-src[^;]*googleapis/, 'never a script source');
    assert.doesNotMatch(acc, /\*\.googleapis|accounts\.google\.com|appleid/, 'no wildcard and no sign-in page host');
  }
  assert.equal(cspFor(), cspFor({ accounts: false }));
  assert.equal(renderHeadersFile(), renderHeadersFile({ accounts: false }));
  assert.equal(SECURITY_HEADERS['Content-Security-Policy'], cspFor({ meta: false }));
  assert.match(renderHeadersFile({ accounts: true }), /connect-src [^;]* https:\/\/identitytoolkit\.googleapis\.com https:\/\/securetoken\.googleapis\.com;/);
  assert.equal(securityHeaders({ accounts: true })['Content-Security-Policy'], cspFor({ meta: false, accounts: true }));
  assert.equal(securityHeaders({ accounts: true })['Referrer-Policy'], 'no-referrer', 'the page policy stays no-referrer; only the account fetches set strict-origin');
});

test('withMetaCsp replaces the <meta> policy and refuses a page without one', async () => {
  const html = await read('index.html');
  const out = withMetaCsp(html, cspFor({ meta: true, accounts: true }));
  assert.ok(out.includes(`content="${cspFor({ meta: true, accounts: true })}"`));
  assert.equal(withMetaCsp(out, cspFor({ meta: true })), html);
  assert.throws(() => withMetaCsp('<html></html>', 'x'), /no <meta>/);
  assert.equal(withMetaCsp('<meta http-equiv="Content-Security-Policy" content="a">', 'b$&c'), '<meta http-equiv="Content-Security-Policy" content="b$&c">', 'no replacement-pattern surprises');
});
