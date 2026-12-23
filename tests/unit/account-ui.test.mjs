// The parts of the account UI and boot module that are pure (docs/ACCOUNTS-SPEC.md 9.2, 9.3 step 5, 3.2, 3.3). The screens
// themselves run in tests/e2e/account.e2e.test.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { scrubAddress } from '../../js/account-boot.js';
import { signInOffered, failureText } from '../../js/account-ui.js';
import { setLocale } from '../../js/i18n.js';

await setLocale('en');

const loc = (search = '', hash = '', href = `https://app.updraft-fake.net/${search}${hash}`) => ({ search, hash, href });
const hist = () => { const calls = []; return { calls, replaceState: (...a) => calls.push(a) }; };

test('boot scrub: every sign-in parameter, in the query or the fragment, is removed with one replaceState to the app path', () => {
  for (const [search, hash] of [
    ['?code=4%2F0abc&state=s', ''], ['?error=access_denied', ''], ['?scope=email&authuser=0&prompt=consent', ''], ['?state=x', ''],
    ['', '#id_token=a.b.c&state=x'], ['', '#access_token=ya29'], ['', '#/?code=1'], ['?surface=photo&code=1', ''], ['?code=', ''],
  ]) {
    const h = hist();
    assert.equal(scrubAddress(loc(search, hash), h, 'https://app.updraft-fake.net/index.html'), true, `${search}${hash}`);
    assert.deepEqual(h.calls, [[null, '', '/']], `${search}${hash}`);
  }
  const sub = hist();
  scrubAddress(loc('?code=1'), sub, 'https://x.example.net/app/');
  assert.deepEqual(sub.calls, [[null, '', '/app/']], 'the path of the app root, wherever it lives');
});

test('boot scrub: addresses the app itself uses are left alone, and it never throws', () => {
  for (const [search, hash] of [['', ''], ['?shared=1', ''], ['?surface=photo', ''], ['', '#account'], ['?q=code', ''], ['?codes=1', ''], ['?xstate=1', '']]) {
    const h = hist();
    assert.equal(scrubAddress(loc(search, hash), h, 'https://app.updraft-fake.net/'), false, `${search}${hash}`);
    assert.deepEqual(h.calls, []);
  }
  assert.equal(scrubAddress(null, null), false);
  assert.equal(scrubAddress(loc('?code=1'), { replaceState() { throw new Error('SecurityError'); } }, 'https://a.example.net/'), false);
});

test('9.2: sign-in is offered only when every condition holds', () => {
  const good = { account: { web: { redirectUri: 'https://app.updraft-fake.net/' } }, origin: 'https://app.updraft-fake.net', appRootPath: '/', secure: true, topLevel: true, risky: false, vaultOk: true };
  assert.equal(signInOffered(good), true);
  for (const [name, over] of [
    ['no account config', { account: null }], ['no web block', { account: {} }], ['not a secure context', { secure: false }], ['framed', { topLevel: false }],
    ['risky origin', { risky: true }], ['the vault cannot make its key', { vaultOk: false }], ['another origin', { origin: 'https://evil.updraft-fake.net' }],
    ['another path', { appRootPath: '/app/' }], ['http instead of https', { origin: 'http://app.updraft-fake.net' }],
  ]) assert.equal(signInOffered({ ...good, ...over }), false, name);
  assert.equal(signInOffered({ ...good, origin: 'https://x.github.io', appRootPath: '/updraft/', account: { web: { redirectUri: 'https://x.github.io/updraft/' } }, risky: true }), false, 'a shared origin is never offered');
});

test('failure codes map to catalogue sentences; no code shows server text, and sign-in failures all say the same thing (3.2, AC10)', () => {
  const one = 'Email or password is incorrect.';
  assert.equal(failureText({ ok: false, code: 'credentials' }), one);
  assert.equal(failureText({ ok: true }), '');
  assert.equal(failureText({ ok: false, code: 'exists' }), 'Could not create the account. If you already have one, sign in or reset your password.');
  assert.equal(failureText({ ok: false, code: 'short', min: 16 }), 'Use at least 16 characters.');
  assert.equal(failureText({ ok: false, code: 'weak' }, { min: 14 }), 'Use at least 14 characters.');
  assert.equal(failureText({ ok: false, code: 'wait', waitMs: 61000 }), 'Too many attempts. Try again in 2 min.');
  assert.equal(failureText({ ok: false, code: 'wait', waitMs: 1000 }), 'Too many attempts. Try again in 1 min.');
  assert.equal(failureText({ ok: false, code: 'wait', waitMs: 42100 }, { email: true }), 'You can send another link in 43 s.');
  assert.equal(failureText({ ok: false, code: 'tooMany' }), 'Too many attempts. Try again in 5 min.');
  assert.equal(failureText({ ok: false, code: 'dayLimit' }), 'No more links today. Try again tomorrow.');
  assert.equal(failureText({ ok: false, code: 'quota' }), 'The email limit for today has been reached. Try again tomorrow.');
  assert.equal(failureText({ ok: false, code: 'network' }), 'Could not reach the sign-in service. Check your connection and try again. Nothing on this device depends on it.');
  assert.equal(failureText({ ok: false, code: 'offline' }), 'Deleting an account needs a connection. Nothing on this device depends on it.');
  assert.equal(failureText({ ok: false, code: 'mfa' }), 'This account uses two-step sign-in, which this version does not support yet.');
  for (const code of ['busy', 'latch', 'badToken', 'mismatch', 'signedOut', 'generic', 'SOMETHING_ELSE', undefined]) assert.equal(failureText({ ok: false, code }), 'Something went wrong. Try again.', String(code));
  assert.equal(failureText({ ok: false, code: 'generic', message: 'USER_DISABLED: secret server text' }), 'Something went wrong. Try again.');
});

import { wallActive } from '../../js/account-ui.js';

test('7.1: the wall shows when the owner asked for sign-in and there is no verified signed-in account; it reads local state only', () => {
  assert.equal(wallActive({ requireSignIn: true, status: 'SignedOut' }), true);
  assert.equal(wallActive({ requireSignIn: true, status: 'Pending' }), true, 'an unverified account never counts (3.1)');
  assert.equal(wallActive({ requireSignIn: true, status: 'SignedIn' }), false);
  for (const status of ['SignedOut', 'Pending', 'SignedIn']) assert.equal(wallActive({ requireSignIn: false, status }), false, `off: ${status}`);
  assert.equal(wallActive({ status: 'SignedOut' }), false, 'the flag must be exactly true');
  assert.equal(wallActive({ requireSignIn: 'yes', status: 'SignedOut' }), false);
});
