// T-RULES and T-RATE (docs/ACCOUNTS-SPEC.md 3.10, 3.12, 13.2).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { checkEmail, checkPassword, effectiveMinLength, createAttemptLimiter, LIMITER_KEY, MAX_PASSWORD } from '../../js/account-rules.js';
import { COMMON_PASSWORDS } from '../../js/account-common.js';
import { memStorage } from '../helpers/account-env.mjs';

test('the web copy of the common-password list is the shared list, byte for byte', async () => {
  const shared = JSON.parse(await readFile(new URL('../../shared/data/common-passwords.json', import.meta.url), 'utf8'));
  assert.deepEqual([...COMMON_PASSWORDS], shared.passwords);
  assert.equal(COMMON_PASSWORDS.length, 200);
});

test('email shape: one @, at most 254 bytes, no control characters or spaces, a dotted domain', () => {
  for (const ok of ['a@b.co', 'first.last+tag@sub.example.org', 'x@y.zz']) assert.equal(checkEmail(ok).ok, true, ok);
  const long = `${'a'.repeat(64)}@${'b'.repeat(63)}.${'c'.repeat(63)}.${'d'.repeat(61)}`;
  assert.equal(new TextEncoder().encode(long).length, 254);
  assert.equal(checkEmail(long).ok, true);
  assert.equal(checkEmail(`${long}x`).ok, false, '255 bytes');
  for (const bad of ['', 'plain', 'a@b', '@b.co', 'a@', 'a@@b.co', 'a@b@c.co', 'a b@c.co', 'a@b .co', 'a\u0000@b.co', 'a@b.co\n', 'a@b..co', 'a@.co', 'a@b.', 'a\u2028@b.co', null, 5, undefined]) {
    assert.deepEqual(checkEmail(bad), { ok: false, reason: 'emailShape' }, JSON.stringify(bad));
  }
  assert.equal(checkEmail('é@b.co').ok, true, 'non-ASCII is not a shape error; the service decides');
});

test('password rules: 12 to 128 characters, not derived from the address, not common; the bytes typed are the bytes sent', () => {
  const E = 'Someone@Example.org';
  assert.deepEqual(checkPassword('a'.repeat(11), { email: E }), { ok: false, reason: 'short', min: 12 });
  assert.equal(checkPassword('q7w8e9r0t1y2', { email: E }).ok, true);
  assert.equal(checkPassword('x'.repeat(MAX_PASSWORD), { email: E }).ok, true);
  assert.deepEqual(checkPassword('x'.repeat(MAX_PASSWORD + 1), { email: E }), { ok: false, reason: 'long', max: 128 });
  assert.equal(checkPassword('😀'.repeat(12)).ok, true, 'characters, not UTF-16 units');
  assert.equal(checkPassword('😀'.repeat(11)).ok, false);
  assert.equal(checkPassword('  spaces around  ').ok, true, 'no trimming');
  assert.equal(checkPassword(12345678901234).ok, false);
  // derived
  assert.equal(checkPassword('someone@example.org').reason, undefined, 'without an email nothing to derive from');
  assert.deepEqual(checkPassword('SOMEONE@EXAMPLE.ORG', { email: E }), { ok: false, reason: 'derived' });
  assert.deepEqual(checkPassword('Updraft', { email: E }).reason, 'short');
  assert.deepEqual(checkPassword('someone-long-local', { email: 'someone-long-local@example.org' }), { ok: false, reason: 'derived' }, 'the local part');
  // common (compared case-folded)
  const common = COMMON_PASSWORDS.find((p) => [...p].length >= 12);
  assert.deepEqual(checkPassword(common, { email: E }), { ok: false, reason: 'common' });
  assert.deepEqual(checkPassword(common.toUpperCase(), { email: E }), { ok: false, reason: 'common' });
  for (const p of COMMON_PASSWORDS) assert.equal(checkPassword(p).ok, false, p);
});

test('the service policy can raise the floor and never lower it; a policy above 128 is capped so it can be met', () => {
  assert.equal(effectiveMinLength(0), 12);
  assert.equal(effectiveMinLength(6), 12);
  assert.equal(effectiveMinLength(16), 16);
  assert.equal(effectiveMinLength(4096), 128);
  assert.equal(effectiveMinLength(undefined), 12);
  assert.equal(effectiveMinLength('20'), 12);
  assert.deepEqual(checkPassword('q7w8e9r0t1y2g7', { policyMin: 16 }), { ok: false, reason: 'short', min: 16 });
  assert.equal(checkPassword('q7w8e9r0t1y2g7h8', { policyMin: 16 }).ok, true);
});

function limiter(start = 1_000_000_000_000) {
  let t = start;
  const storage = memStorage();
  const l = createAttemptLimiter({ now: () => t, storage });
  return { l, storage, advance: (ms) => { t += ms; }, at: () => t };
}

test('limiter: failures wait 1, 2, 4 ... up to 60 s; success and 15 quiet minutes reset', () => {
  const { l, advance } = limiter();
  assert.equal(l.passwordWaitMs(), 0);
  const waits = [];
  for (let i = 0; i < 9; i++) { l.recordPasswordFailure(); waits.push(l.passwordWaitMs()); advance(l.passwordWaitMs()); }
  assert.deepEqual(waits, [1000, 2000, 4000, 8000, 16000, 32000, 60000, 60000, 60000]);
  assert.equal(l.passwordWaitMs(), 0);
  l.recordPasswordFailure();
  assert.equal(l.passwordWaitMs(), 60000, 'still on the 60 s step');
  l.recordPasswordSuccess();
  assert.equal(l.passwordWaitMs(), 0);
  l.recordPasswordFailure(); l.recordPasswordFailure();
  assert.equal(l.passwordWaitMs(), 2000);
  advance(15 * 60 * 1000);
  assert.equal(l.passwordWaitMs(), 0);
  l.recordPasswordFailure();
  assert.equal(l.passwordWaitMs(), 1000, 'forgotten after 15 minutes: back to 1 s');
});

test('limiter: TOO_MANY_ATTEMPTS_TRY_LATER pauses password requests for 5 minutes', () => {
  const { l, advance } = limiter();
  l.recordTooMany();
  assert.equal(l.passwordWaitMs(), 300000);
  advance(299999);
  assert.equal(l.passwordWaitMs(), 1);
  advance(1);
  assert.equal(l.passwordWaitMs(), 0);
});

test('limiter: emails one per 60 s and five per rolling day, per kind', () => {
  const { l, advance } = limiter();
  assert.deepEqual(l.emailWait('verify'), { waitMs: 0, dayLimit: false });
  l.recordEmail('verify');
  assert.deepEqual(l.emailWait('verify'), { waitMs: 60000, dayLimit: false });
  assert.deepEqual(l.emailWait('reset'), { waitMs: 0, dayLimit: false }, 'kinds are separate');
  for (let i = 0; i < 4; i++) { advance(60000); assert.equal(l.emailWait('verify').waitMs, 0); l.recordEmail('verify'); }
  advance(60000);
  const w = l.emailWait('verify');
  assert.equal(w.dayLimit, true);
  assert.ok(w.waitMs > 23 * 3600 * 1000 && w.waitMs <= 24 * 3600 * 1000);
  advance(w.waitMs);
  assert.deepEqual(l.emailWait('verify'), { waitMs: 0, dayLimit: false });
});

test('limiter: persisted under its own key, holds only numbers, survives a restart, and a hostile or damaged store cannot lock anyone out', () => {
  const a = limiter();
  a.l.recordPasswordFailure(); a.l.recordEmail('reset'); a.l.recordTooMany();
  const raw = a.storage.getItem(LIMITER_KEY);
  assert.match(raw, /^[\d{}[\]":,fatlnvrifyseumcohp.\-]+$/i);
  assert.doesNotMatch(raw, /@|token|password/i);
  assert.deepEqual([...a.storage.m.keys()], [LIMITER_KEY]);
  const b = createAttemptLimiter({ now: a.at, storage: a.storage });
  assert.equal(b.passwordWaitMs(), 300000, 'a second instance on the same storage sees the pause');
  for (const junk of ['not json', '{"f":"x","last":-5,"until":1e99,"mail":{"verify":["a",1e99]}}', '[]', 'null']) {
    const s = memStorage(); s.setItem(LIMITER_KEY, junk);
    const c = createAttemptLimiter({ now: () => 1_000_000_000_000, storage: s });
    assert.ok(c.passwordWaitMs() <= 300000, junk);
    assert.ok(c.emailWait('verify').waitMs <= 60000, junk);
  }
  const throwing = { getItem() { throw new Error('blocked'); }, setItem() { throw new Error('blocked'); }, removeItem() { throw new Error('blocked'); } };
  const t = createAttemptLimiter({ now: () => 5, storage: throwing });
  t.recordPasswordFailure();
  assert.equal(t.passwordWaitMs(), 0, 'storage that throws means no limit, never an exception');
});
