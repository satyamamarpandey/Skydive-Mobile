import { test } from 'node:test';
import assert from 'node:assert/strict';
import { originRisk, originMessage } from '../../js/origin.js';

const L = (protocol, hostname, appRootPath = '/') => ({ protocol, hostname, appRootPath });
const cases = [
  ['https own domain', L('https:', 'updraft.example.com'), false],
  ['pages.dev', L('https:', 'x.pages.dev'), false],
  ['netlify.app', L('https:', 'x.netlify.app'), false],
  ['vercel.app', L('https:', 'x.vercel.app'), false],
  ['github.io project page', L('https:', 'u.github.io', '/repo/'), true],
  ['github.io user root', L('https:', 'u.github.io', '/'), true],
  ['http LAN address', L('http:', '192.168.1.5'), true],
  ['http localhost', L('http:', 'localhost'), false],
  ['http 127.0.0.1', L('http:', '127.0.0.1'), false],
  ['http [::1]', L('http:', '[::1]'), false],
  ['file:', L('file:', ''), true],
  ['https sub-path', L('https:', 'example.com', '/apps/updraft/'), true],
  ['web.app', L('https:', 'proj.web.app'), true],
  ['http on a plain domain', L('http:', 'example.com'), true],
];

for (const [name, loc, risky] of cases) {
  test(`originRisk: ${name}`, () => assert.equal(originRisk(loc).risky, risky));
}

test('originRisk: flags are specific', () => {
  assert.deepEqual(originRisk(L('http:', 'demo.github.io')), { insecure: true, shared: true, subpath: false, risky: true });
  assert.deepEqual(originRisk(L('https:', 'example.com', '/a/')), { insecure: false, shared: false, subpath: true, risky: true });
  assert.equal(originRisk(L('file:', '')).insecure, true);
  assert.equal(originRisk(L('http:', 'localhost', '/sub/')).risky, false, 'loopback is never flagged');
});

test('originMessage copy', () => {
  assert.equal(originMessage(originRisk(L('http:', '192.168.1.5')), {}), 'This page is not using a secure connection. Do not enter an API key here.');
  const shared = originMessage(originRisk(L('https:', 'u.github.io', '/repo/')), { hostname: 'u.github.io', appRootPath: '/repo/' });
  assert.match(shared, /shared with other sites \(u\.github\.io\/repo\/\)/);
  assert.match(shared, /kept for this visit only/);
  assert.equal(originMessage(originRisk(L('https:', 'ok.example.com')), {}), '');
});

test('originRisk: a trailing dot on the host name does not hide a shared or loopback host', () => {
  assert.equal(originRisk(L('https:', 'u.github.io.')).shared, true);
  assert.equal(originRisk(L('https:', 'U.GitHub.io.')).risky, true);
  assert.equal(originRisk(L('http:', 'localhost.')).risky, false);
});
