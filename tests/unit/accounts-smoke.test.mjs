// Phase W0's script (scripts/accounts-smoke.mjs, docs/ACCOUNTS-SPEC.md 9.3, 6.4). It is for the owner and the real project; the
// tests only read what it WOULD send and judge canned answers. Nothing here sends a request: the request function handed to
// main() throws if it is ever called, and the script is never started as a process.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createIdentityFake, FAKE_API_KEY, jsonInit } from '../helpers/identity-fake.mjs';
import { HOST, plan, authUriBody, judgeAuthUri, judgeReferrer, main } from '../../scripts/accounts-smoke.mjs';

const REDIRECT = 'https://app.updraft-fake.test/';
const never = () => { throw new Error('a request was sent'); };
const lines = () => { const out = []; return { out, push: (s) => out.push(s) }; };
const config = (over = {}) => ({ ok: true, configured: true, config: { projectId: 'updraft-fake-1', web: { apiKey: FAKE_API_KEY, redirectUri: REDIRECT, google: true, ...over } } });

test('the plan: three requests to the one host, the body of the app, the key only in the query, never an identifier', () => {
  const reqs = plan({ apiKey: FAKE_API_KEY, redirectUri: REDIRECT, sessionId: 'S'.repeat(43) });
  assert.equal(reqs.length, 3);
  for (const r of reqs) {
    assert.equal(r.host, HOST);
    assert.match(r.path, /^\/v1\/accounts:createAuthUri\?key=[A-Za-z0-9_-]+$/);
    assert.deepEqual(Object.keys(r.body).sort(), ['authFlowType', 'continueUri', 'customParameter', 'providerId', 'sessionId']);
    assert.equal('identifier' in r.body, false);
    assert.equal(r.body.continueUri, REDIRECT);
  }
  assert.deepEqual(reqs.map((r) => r.referer), ['https://app.updraft-fake.test/', 'https://not-the-app.invalid/', null]);
  // the body is what the app's client sends: the same field list as js/account-api.js createAuthUri
  assert.deepEqual(authUriBody({ redirectUri: REDIRECT, sessionId: 'x' }), { providerId: 'google.com', continueUri: REDIRECT, sessionId: 'x', authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } });
});

test('the verdict on createAuthUri: the three outcomes of 9.3, read from the fake in each of its modes', async () => {
  for (const [mode, want] of [['code', 'ok'], ['handler', 'handler'], ['idtoken', 'implicit']]) {
    const fake = createIdentityFake({ platform: 'web', webRedirectUri: REDIRECT, authUriMode: mode });
    const sessionId = 'S'.repeat(43);
    const res = await fake.fetch(`https://${HOST}/v1/accounts:createAuthUri?key=${FAKE_API_KEY}`, jsonInit(authUriBody({ redirectUri: REDIRECT, sessionId }), { headers: { referer: REDIRECT } }));
    const j = judgeAuthUri((await res.json()).authUri, { redirectUri: REDIRECT });
    assert.equal(j.verdict, want, mode);
    assert.equal(j.facts.host, 'accounts.google.com');
    assert.equal(JSON.stringify(j).includes(sessionId), false, 'no session id in the verdict');
    assert.equal(j.facts.state, 'present');
    assert.equal(JSON.stringify(j).includes('fakestate'), false, 'no state value in the verdict');
  }
  assert.equal(judgeAuthUri('not a url', { redirectUri: REDIRECT }).verdict, 'unreadable');
  assert.equal(judgeAuthUri('https://evil.example/o/oauth2/auth?redirect_uri=' + encodeURIComponent(REDIRECT) + '&response_type=code', { redirectUri: REDIRECT }).verdict, 'other');
});

test('the verdict on the key restriction', () => {
  const r = (a, b, c) => judgeReferrer([{ status: a }, { status: b }, { status: c }]).verdict;
  assert.equal(r(200, 403, 403), 'restricted');
  assert.equal(r(200, 200, 200), 'unrestricted');
  assert.equal(r(403, 403, 403), 'origin-only-refused', 'Google refused the origin-only referrer: keep API restrictions only (6.4)');
  assert.equal(r(400, 403, 403), 'error');
  assert.equal(r(0, 0, 0), 'unknown');
});

test('main: without --yes it sends nothing and says what it would send; a bad or Google-less configuration sends nothing', async () => {
  const o = lines(); const e = lines();
  assert.equal(await main(['node', 'x'], { request: never, loader: async () => config(), out: o.push, err: e.push }), 2);
  assert.match(o.out.join('\n'), /would send 3 POST requests to https:\/\/identitytoolkit\.googleapis\.com/);
  assert.equal(o.out.join('\n').includes(FAKE_API_KEY), false, 'the key is never printed');
  assert.equal(await main(['node', 'x', '--plan'], { request: never, loader: async () => config(), out: lines().push, err: e.push }), 0);
  assert.equal(await main(['node', 'x', '--yes'], { request: never, loader: async () => ({ ok: false, configured: false, config: null }), out: o.push, err: e.push }), 1);
  assert.equal(await main(['node', 'x', '--yes'], { request: never, loader: async () => ({ ok: true, configured: true, config: { web: null } }), out: o.push, err: e.push }), 1);
  assert.equal(await main(['node', 'x', '--yes'], { request: never, loader: async () => config({ google: false }), out: o.push, err: e.push }), 1);
  assert.equal(await main(['node', 'x', '--yes', '--other'], { request: never, loader: async () => config(), out: o.push, err: e.push }), 2);
});

test('main with --yes and a stand-in for the network (the fake): prints facts, a verdict, never the key, the session id or the state', async () => {
  for (const [mode, code] of [['code', 0], ['handler', 1], ['idtoken', 1]]) {
    const fake = createIdentityFake({ platform: 'web', webRedirectUri: REDIRECT, authUriMode: mode, allowedReferrer: REDIRECT });
    const seen = [];
    const request = async (r) => {
      seen.push(r.referer);
      const res = await fake.fetch(`https://${r.host}${r.path}`, jsonInit(r.body, { headers: r.referer ? { referer: r.referer } : {} }));
      return { status: res.status, json: await res.json() };
    };
    const o = lines();
    const rc = await main(['node', 'x', '--yes'], { request, loader: async () => config(), out: o.push, err: lines().push, random: () => Buffer.alloc(32, 7) });
    const text = o.out.join('\n');
    assert.equal(rc, code, mode);
    assert.equal(text.includes(FAKE_API_KEY), false);
    assert.equal(text.includes(Buffer.alloc(32, 7).toString('base64url')), false, 'no session id');
    assert.doesNotMatch(text, /fakestate|4\/0|ya29\./);
    assert.match(text, /verdict: (ok|handler|implicit)/);
    assert.match(text, /verdict: restricted/, `${mode}: the fake enforces the referrer`);
    assert.equal(seen.length, 3);
  }
});

test('the script names one host, follows no redirect, has no way to print a secret, and is not wired into any test run or build', async () => {
  const src = await readFile(fileURLToPath(new URL('../../scripts/accounts-smoke.mjs', import.meta.url)), 'utf8');
  const code = src.replace(/\/\*[\s\S]*?\*\//g, '').split('\n').filter((l) => !/^\s*\/\//.test(l)).join('\n');
  assert.deepEqual([...new Set([...code.matchAll(/[a-z0-9.-]+\.(?:googleapis|google|firebaseapp)\.com/g)].map((m) => m[0]))].sort(), ['accounts.google.com', 'identitytoolkit.googleapis.com']);
  assert.doesNotMatch(code, /followRedirects|maxRedirects|fetch\(/);
  assert.doesNotMatch(code, /(?:out|err)\(`[^`]*\$\{[^}]*(?:apiKey|sessionId|state|refreshToken|idToken|authUri)/, 'no template in a printed line reads a secret');
  const pkg = JSON.parse(await readFile(fileURLToPath(new URL('../../package.json', import.meta.url)), 'utf8'));
  assert.equal(JSON.stringify(pkg.scripts).includes('accounts-smoke'), false, 'no npm script runs it');
});
