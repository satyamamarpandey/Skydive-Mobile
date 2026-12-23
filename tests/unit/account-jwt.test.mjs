// T-TOKEN (docs/ACCOUNTS-SPEC.md 4.3, 13.2): one failing case per check, plus the strict decoder.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { decodeBase64Url, parseJwt, checkFirebaseIdToken, checkGoogleIdToken, constantTimeEqual, MAX_JWT_BYTES } from '../../js/account-jwt.js';

const b64u = (o) => Buffer.from(typeof o === 'string' ? o : JSON.stringify(o)).toString('base64url');
const jwt = (claims, header = { alg: 'RS256', typ: 'JWT' }, sig = 'c2ln') => `${b64u(header)}.${b64u(claims)}.${sig}`;
const NOW = Date.UTC(2026, 11, 23, 9, 0, 0);
const SEC = NOW / 1000;
const P = 'proj-abc-123';
const good = (over = {}) => ({ iss: `https://securetoken.google.com/${P}`, aud: P, sub: 'uid-1', iat: SEC - 10, auth_time: SEC - 10, exp: SEC + 3600, ...over });
const fb = (claims, header, opts = {}) => checkFirebaseIdToken(jwt(claims, header), { projectId: P, localId: 'uid-1', now: NOW, ...opts });

test('strict base64url: only the URL alphabet, no padding, no whitespace, no impossible length', () => {
  assert.deepEqual([...decodeBase64Url('aGk')], [104, 105]);
  assert.deepEqual([...decodeBase64Url('')], []);
  for (const bad of ['aGk=', 'a+b', 'a/b', 'aG k', 'a', 'abcde', 'a\nb', 'é', null, 5]) assert.equal(decodeBase64Url(bad), null, String(bad));
});

test('parseJwt: exactly three parts, JSON objects, under 8 KiB', () => {
  assert.ok(parseJwt(jwt({ a: 1 })));
  assert.equal(parseJwt(`${jwt({ a: 1 })}.x`), null, 'four segments');
  assert.equal(parseJwt('a.b'), null, 'two segments');
  assert.equal(parseJwt(`${b64u({ alg: 'RS256' })}.${b64u([1])}.sig`), null, 'payload is an array');
  assert.equal(parseJwt(`${b64u({ alg: 'RS256' })}.${b64u('not json')}.sig`), null);
  assert.equal(parseJwt(`${b64u({ alg: 'RS256' })}.e30+.sig`), null, 'standard-alphabet character');
  assert.equal(parseJwt(`${b64u({ alg: 'RS256' })}.${b64u({})}.si+g`), null, 'bad signature alphabet');
  assert.equal(parseJwt(jwt({ pad: 'x'.repeat(MAX_JWT_BYTES) })), null, 'oversized');
  assert.equal(parseJwt(''), null);
  assert.equal(parseJwt(42), null);
});

test('Firebase ID token: the good case passes and every check has a failing case', () => {
  assert.equal(fb(good()).ok, true);
  assert.equal(fb(good()).claims.sub, 'uid-1');
  const cases = [
    ['alg none', good(), { alg: 'none' }, 'alg'],
    ['alg HS256', good(), { alg: 'HS256' }, 'alg'],
    ['wrong iss', good({ iss: 'https://securetoken.google.com/other' }), undefined, 'iss'],
    ['google iss', good({ iss: 'https://accounts.google.com' }), undefined, 'iss'],
    ['wrong aud', good({ aud: 'other' }), undefined, 'aud'],
    ['empty sub', good({ sub: '' }), undefined, 'sub'],
    ['long sub', good({ sub: 'x'.repeat(129) }), undefined, 'sub'],
    ['sub is not the localId', good({ sub: 'uid-2' }), undefined, 'sub'],
    ['expired', good({ exp: SEC - 1 }), undefined, 'exp'],
    ['exp is now', good({ exp: SEC }), undefined, 'exp'],
    ['no exp', (() => { const c = good(); delete c.exp; return c; })(), undefined, 'exp'],
    ['iat in the future', good({ iat: SEC + 301 }), undefined, 'iat'],
    ['auth_time in the future', good({ auth_time: SEC + 301 }), undefined, 'auth_time'],
    ['no auth_time', (() => { const c = good(); delete c.auth_time; return c; })(), undefined, 'auth_time'],
  ];
  for (const [name, claims, header, reason] of cases) assert.deepEqual(fb(claims, header), { ok: false, reason }, name);
  assert.equal(fb(good({ iat: SEC + 299 })).ok, true, 'a skew of under 300 s is allowed for iat');
  assert.equal(fb(good({ exp: SEC + 1 })).ok, true);
  assert.deepEqual(checkFirebaseIdToken('a.b.c.d', { projectId: P, localId: 'uid-1', now: NOW }), { ok: false, reason: 'malformed' });
  assert.deepEqual(checkFirebaseIdToken(undefined, { projectId: P, localId: 'uid-1', now: NOW }), { ok: false, reason: 'malformed' });
  assert.deepEqual(checkFirebaseIdToken(jwt(good()), { projectId: P, now: NOW }), { ok: false, reason: 'sub' }, 'no localId to compare with');
});

test('Google ID token: iss, aud, nonce (constant time), exp, email_verified, azp', () => {
  const g = (over = {}) => ({ iss: 'https://accounts.google.com', aud: 'client-1', sub: 's', nonce: 'n-1', exp: SEC + 60, iat: SEC, email_verified: true, ...over });
  const run = (claims, opts = {}, header) => checkGoogleIdToken(jwt(claims, header), { audience: 'client-1', nonce: 'n-1', now: NOW, ...opts });
  assert.equal(run(g()).ok, true);
  assert.equal(run(g({ iss: 'accounts.google.com' })).ok, true);
  assert.equal(run(g({ email_verified: false })).ok, true, 'present, even if false: Identity Toolkit decides');
  assert.equal(run(g(), { azp: 'client-1' }).ok, true);
  assert.equal(run(g({ azp: 'client-1' }), { azp: 'client-1' }).ok, true);
  assert.deepEqual(run(g({ azp: 'other' }), { azp: 'client-1' }), { ok: false, reason: 'azp' });
  assert.deepEqual(run(g({ iss: 'https://evil.example' })), { ok: false, reason: 'iss' });
  assert.deepEqual(run(g({ aud: 'client-2' })), { ok: false, reason: 'aud' });
  assert.deepEqual(run(g({ nonce: 'n-2' })), { ok: false, reason: 'nonce' });
  assert.deepEqual(run(g({ nonce: undefined })), { ok: false, reason: 'nonce' });
  assert.deepEqual(run(g(), { nonce: '' }), { ok: false, reason: 'nonce' });
  assert.deepEqual(run(g({ exp: SEC - 1 })), { ok: false, reason: 'exp' });
  assert.deepEqual(run((() => { const c = g(); delete c.email_verified; return c; })()), { ok: false, reason: 'email_verified' });
  assert.deepEqual(run(g(), {}, { alg: 'none' }), { ok: false, reason: 'alg' });
});

test('constantTimeEqual', () => {
  assert.equal(constantTimeEqual('abc', 'abc'), true);
  assert.equal(constantTimeEqual('abc', 'abd'), false);
  assert.equal(constantTimeEqual('abc', 'abcd'), false);
  assert.equal(constantTimeEqual('', ''), true);
  assert.equal(constantTimeEqual('a', 5), false);
});
