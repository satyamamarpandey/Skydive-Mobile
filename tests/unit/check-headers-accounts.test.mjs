// scripts/check-headers.mjs and the accounts variant of the policy (docs/ACCOUNTS-SPEC.md 6.3): accepted only when told or when the
// served build says it has accounts, and only exactly.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkHeaders, checkUrl } from '../../scripts/check-headers.mjs';
import { securityHeaders, cspFor } from '../../scripts/headers.mjs';
import { build } from '../../scripts/build.mjs';
import { createServer } from '../../scripts/serve.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));
const SCRIPT = join(ROOT, 'scripts/check-headers.mjs');
const WEB = { configured: true, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', apiKey: `AIza${'FakeKey'.repeat(5)}`, redirectUri: 'https://app.updraft-fake.net/', google: true };
const headersWith = (csp) => new Headers({ ...securityHeaders(), 'Content-Security-Policy': csp });
const differs = (list) => list.some((p) => p.startsWith('Content-Security-Policy'));

async function served(options, fn) {
  const server = createServer(options);
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try { return await fn(`http://127.0.0.1:${server.address().port}/`); } finally { server.close(); }
}
const cli = (...args) => promisify(execFile)(process.execPath, [SCRIPT, ...args]).then(() => 0, (e) => e.code);

test('the accounts policy passes only when expected, and nothing looser ever does', () => {
  const acc = cspFor({ accounts: true });
  assert.deepEqual(checkHeaders(headersWith(acc), { accounts: true }), []);
  assert.ok(differs(checkHeaders(headersWith(acc))), 'not asked for: differs');
  assert.ok(differs(checkHeaders(headersWith(cspFor()), { accounts: true })), 'exactly the variant that was asked for');
  for (const loose of [
    acc.replace('https://securetoken.googleapis.com', 'https://securetoken.googleapis.com https://evil.example'),
    acc.replace('https://identitytoolkit.googleapis.com', 'https://*.googleapis.com'),
    acc.replace("style-src 'self'", "style-src 'self' 'sha256-AAAA='"),
    acc.replace("connect-src 'self'", "connect-src 'self' 'sha256-AAAA='"),
    `${acc}; frame-src *`,
    `${acc}, ${acc}`,
  ]) for (const accounts of [true, false]) assert.ok(differs(checkHeaders(headersWith(loose), { accounts })), loose);
});

test('a release build says which policy it has; a site without accounts cannot send the accounts one', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'updraft-check-headers-'));
  try {
    const on = join(dir, 'on');
    const off = join(dir, 'off');
    await build({ root: ROOT, out: on, accounts: WEB });
    await build({ root: ROOT, out: off, accounts: null });
    await served({ root: on }, async (url) => {
      assert.deepEqual(await checkUrl(url), []);
      assert.equal(await cli(url), 0);
      assert.equal(await cli(url, '--accounts'), 0);
      assert.equal(await cli(url, '--no-accounts'), 1);
    });
    await served({ root: off }, async (url) => {
      assert.deepEqual(await checkUrl(url), []);
      assert.equal(await cli(url, '--accounts'), 1);
      // the headers of an accounts build in front of a build without accounts
      const lying = async (u, init) => {
        const res = await fetch(u, init);
        const h = new Headers(res.headers);
        h.set('content-security-policy', res.headers.get('content-security-policy').replace('http://127.0.0.1:*', 'http://127.0.0.1:* https://identitytoolkit.googleapis.com https://securetoken.googleapis.com'));
        return new Response(init.method === 'HEAD' ? null : await res.text(), { status: res.status, headers: h });
      };
      assert.ok(differs(await checkUrl(url, lying)));
    });
    // the development server with accounts has no import map: it must be told
    await served({ accounts: WEB }, async (url) => {
      assert.deepEqual(await checkUrl(url, fetch, { accounts: true }), []);
      assert.ok(differs(await checkUrl(url)));
    });
    assert.equal(await cli('http://127.0.0.1:1/', '--loose'), 2);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});
