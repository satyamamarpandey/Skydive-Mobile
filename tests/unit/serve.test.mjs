import { test } from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer, resolvePath } from '../../scripts/serve.mjs';

const dir = path.basename(path.resolve(fileURLToPath(new URL('../..', import.meta.url))));

// A raw request, so encoded slashes reach the server exactly as written.
function raw(port, target) {
  return new Promise((resolve, reject) => {
    const s = net.connect(port, '127.0.0.1', () => s.write(`GET ${target} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n`));
    let data = '';
    s.on('data', (d) => { data += d; });
    s.on('end', () => {
      const head = data.split('\r\n\r\n')[0];
      resolve({ status: Number(/^HTTP\/1.1 (\d+)/.exec(head)[1]), head, body: data.slice(head.length + 4) });
    });
    s.on('error', reject);
  });
}

test('static server: traversal and non-app files are refused; app files are served with security headers', async () => {
  const server = createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const { port, address } = server.address();
  try {
    assert.equal(address, '127.0.0.1');
    for (const bad of ['/js/..%2f.git/HEAD', `/..%2f${dir}/package.json`, '/.git/HEAD', '/tests/unit/safety.test.mjs', '/package.json', '/.gitignore', '/docs/ARCHITECTURE.md', '/js/%2e%2e/package.json', '/%2e%2e/%2e%2e/etc/passwd', '/js/..%5c..%5cpackage.json', '/js/x%00.js', '/.git/HEAD', '/.github/workflows/ci.yml', '/netlify.toml', '/scripts/build.mjs', '/.well-known/other.txt']) {
      const r = await raw(port, bad);
      assert.ok(r.status === 403 || r.status === 404 || r.status === 400, `${bad} -> ${r.status}`);
      assert.doesNotMatch(r.body, /"name": "updraft"|ref: refs/);
    }
    for (const good of ['/', '/js/app.js', '/manifest.webmanifest', '/sw.js', '/icons/icon.svg', '/css/app.css']) {
      const r = await raw(port, good);
      assert.equal(r.status, 200, good);
      assert.match(r.head, /content-security-policy: .*frame-ancestors 'none'/i);
      assert.match(r.head, /x-content-type-options: nosniff/i);
      assert.match(r.head, /referrer-policy: no-referrer/i);
      assert.match(r.head, /permissions-policy: .*microphone=\(self\)/i);
    }
  } finally {
    server.close();
  }
});

test('/.well-known/security.txt is served as text/plain', async () => {
  const server = createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try {
    const r = await raw(server.address().port, '/.well-known/security.txt');
    assert.equal(r.status, 200);
    assert.match(r.head, /content-type: text\/plain/i);
    assert.match(r.body, /^Contact: /m);
  } finally {
    server.close();
  }
});

test('createServer({root, overrides}): serves another root, and overrides map a URL path to a file', async () => {
  const over = { '/sw.js': fileURLToPath(new URL('../../manifest.webmanifest', import.meta.url)) };
  const server = createServer({ overrides: over });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  try {
    const { port } = server.address();
    assert.match((await raw(port, '/sw.js')).body, /"name"/);
    delete over['/sw.js']; // mutable at runtime
    assert.match((await raw(port, '/sw.js')).body, /VERSION/);
  } finally {
    server.close();
  }
});

test('resolvePath: allow-list only', () => {
  assert.ok(resolvePath('/'));
  assert.ok(resolvePath('/js/app.js'));
  assert.equal(resolvePath('/js/../package.json'), null);
  assert.equal(resolvePath('/node_modules/x.js'), null);
  assert.equal(resolvePath('/%'), null);
});
