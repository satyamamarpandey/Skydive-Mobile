// The strings of the optional account feature (docs/ACCOUNTS-SPEC.md 1, 3, 7, 12; phases AC0a/AC0b strings).
//
// WEB. The English text and 13 machine drafts are staged in shared/fixtures/accounts/web-strings.json. A key moves into
// js/locale-en.js and locales/*.json when a js/ file uses it: tests/unit/i18n.test.mjs ("no English key is unused") fails any
// English key that no js/ file uses, and the screens that use the rest (onboarding choice, wall, Google, linking, the
// existing-account notice) are phases W3b and W4. So the strings land in steps, each key in English and in all 13 languages at
// once, and always with the staged text:
//
//   UPDRAFT_APPLY_ACCOUNT_STRINGS=1 node --test tests/unit/accounts-strings.test.mjs
//   node scripts/native/export-shared.mjs
//
// The apply step adds exactly the staged keys that js/ uses and are not yet in the catalogs.
// This test proves that applying them yields catalogs that satisfy every other i18n rule (parity, placeholders, validateCatalog).
// NATIVE. The English strings are in shared/data/native-locales/en.json under `n.account.*` (hand-kept, no unused-key rule).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, writeFile, readdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { validateCatalog, SUPPORTED } from '../../js/i18n.js';
import en from '../../js/locale-en.js';

const ROOT = fileURLToPath(new URL('../../', import.meta.url));
const read = (p) => readFile(path.join(ROOT, p), 'utf8');
const LOCALES = SUPPORTED.filter((l) => l !== 'en');
const staged = JSON.parse(await read('shared/fixtures/accounts/web-strings.json'));
const placeholders = (s) => [...String(s).matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
const HEAD = '  // ---------- accounts (docs/ACCOUNTS-SPEC.md): optional sign-in; the strings exist in every build, the UI only when config/accounts.json does ----------\n';
const jsq = (v) => `'${String(v).replace(/\\/g, '\\\\').replace(/'/g, "\\'")}'`;

/**
 * Appends the staged keys that are not yet there to the English module source and to each locale file's text. Pure; idempotent;
 * `keys` (default: all) limits which staged keys are added.
 */
export function applyAccountStrings(enSource, localeTexts, keys = staged.keys) {
  const missingEn = keys.filter((k) => !enSource.includes(`${jsq(k)}:`));
  const outEn = missingEn.length === 0 ? enSource : (() => {
    const i = enSource.trimEnd().lastIndexOf('};');
    if (i < 0) throw new Error('js/locale-en.js does not end with "};"');
    const head = enSource.includes(HEAD) ? '' : HEAD;
    return enSource.slice(0, i) + head + missingEn.map((k) => `  ${jsq(k)}: ${jsq(staged.en[k])},\n`).join('') + enSource.slice(i);
  })();
  const outLoc = {};
  for (const [l, text] of Object.entries(localeTexts)) {
    const missing = keys.filter((k) => !text.includes(`${JSON.stringify(k)}:`));
    if (missing.length === 0) { outLoc[l] = text; continue; }
    const t = text.trimEnd();
    if (!t.endsWith('}')) throw new Error(`${l}.json does not end with "}"`);
    outLoc[l] = `${t.slice(0, -1).trimEnd()}${missing.map((k) => `,\n  ${JSON.stringify(k)}: ${JSON.stringify(staged.locales[l][k])}`).join('')}\n}\n`;
  }
  return { en: outEn, locales: outLoc };
}

/** The staged keys some js/ file (other than the English catalog) names as a string literal: the ones that have a screen. */
async function usedKeys() {
  const dir = path.join(ROOT, 'js');
  let src = '';
  for (const f of (await readdir(dir, { recursive: true })).filter((x) => x.endsWith('.js') && x !== 'locale-en.js')) src += `\n${await readFile(path.join(dir, f), 'utf8')}`;
  return staged.keys.filter((k) => src.includes(`'${k}'`) || src.includes(`"${k}"`) || src.includes(`\`${k}\``));
}

const enFrom = async (source) => (await import(`data:text/javascript;base64,${Buffer.from(source).toString('base64')}`)).default;

test('staged web strings: every key in English and in all 13 languages, same placeholders, nothing else', () => {
  assert.deepEqual(Object.keys(staged.en), staged.keys);
  assert.deepEqual(Object.keys(staged.locales).sort(), [...LOCALES].sort());
  assert.ok(staged.keys.length >= 70);
  for (const k of staged.keys) {
    assert.match(k, /^account\.[A-Za-z0-9.]+$/, k);
    assert.equal(Object.hasOwn(en, k) && en[k] !== staged.en[k], false, `${k}: already in locale-en.js with other text`);
    for (const l of LOCALES) {
      const v = staged.locales[l][k];
      assert.equal(typeof v, 'string', `${l} ${k}`);
      assert.ok(v.length > 0 && v.length <= 600, `${l} ${k} length`);
      assert.deepEqual(placeholders(v), placeholders(staged.en[k]), `${l} ${k} placeholders`);
      assert.doesNotMatch(v, /[\u0000-\u001f\u202A-\u202E\u2066-\u2069]/, `${l} ${k} control or bidi characters`);
      if (l !== 'ar') assert.notEqual(v, '', `${l} ${k}`);
    }
  }
  for (const l of LOCALES) assert.deepEqual(Object.keys(staged.locales[l]), staged.keys, `${l} key order`);
});

test('applying the staged strings gives catalogs that pass validateCatalog with nothing dropped and full parity (the i18n tests, minus "unused")', async () => {
  const locTexts = {};
  for (const l of LOCALES) locTexts[l] = await read(`locales/${l}.json`);
  const r = applyAccountStrings(await read('js/locale-en.js'), locTexts);
  const newEn = await enFrom(r.en);
  for (const k of staged.keys) assert.equal(newEn[k], staged.en[k], k);
  const again = applyAccountStrings(r.en, r.locales);
  assert.equal(again.en, r.en, 'idempotent (English)');
  assert.deepEqual(again.locales, r.locales, 'idempotent (locales)');
  for (const l of LOCALES) {
    const raw = JSON.parse(r.locales[l]);
    assert.deepEqual(raw._meta, { reviewed: false, source: 'machine' }, `${l} stays a machine draft`);
    const v = validateCatalog(raw, newEn);
    assert.deepEqual(v.dropped, [], `${l} dropped`);
    assert.deepEqual(Object.keys(v.catalog).sort(), Object.keys(newEn).sort(), `${l} complete`);
  }
});

test('the committed catalogs agree with the staged strings: each applied key is the staged text in English and in all 13 languages, nothing partial', async () => {
  const inEn = staged.keys.filter((k) => Object.hasOwn(en, k));
  assert.deepEqual(Object.keys(en).filter((k) => k.startsWith('account.') && !staged.keys.includes(k)), [], 'no account key outside the staged list');
  for (const k of inEn) assert.equal(en[k], staged.en[k], `${k} English`);
  for (const l of LOCALES) {
    const cat = JSON.parse(await read(`locales/${l}.json`));
    assert.deepEqual(staged.keys.filter((k) => Object.hasOwn(cat, k)), inEn, `${l} holds exactly the account keys English holds`);
    for (const k of inEn) assert.equal(cat[k], staged.locales[l][k], `${l} ${k}`);
  }
  if (process.env.UPDRAFT_APPLY_ACCOUNT_STRINGS === '1') {
    const want = await usedKeys();
    const locTexts = {};
    for (const l of LOCALES) locTexts[l] = await read(`locales/${l}.json`);
    const r = applyAccountStrings(await read('js/locale-en.js'), locTexts, want);
    await writeFile(path.join(ROOT, 'js/locale-en.js'), r.en);
    for (const l of LOCALES) await writeFile(path.join(ROOT, `locales/${l}.json`), r.locales[l]);
  }
});

test('every staged account string that a js/ file uses is in the catalogs (a screen cannot show a key as its own name)', async () => {
  const missing = (await usedKeys()).filter((k) => !Object.hasOwn(en, k));
  assert.deepEqual(missing, [], `run: UPDRAFT_APPLY_ACCOUNT_STRINGS=1 node --test tests/unit/accounts-strings.test.mjs`);
});

test('the English sentences the spec fixes are there word for word (1, 3.1, 3.2, 3.3, 3.4, 3.7, 7)', () => {
  const E = staged.en;
  assert.equal(E['account.about'], "An Updraft account only identifies you: it stores your email address with the developer's sign-in service (Google Firebase). It does not sync, back up or unlock anything. Your API keys, permissions, workflows, activity log, screen content and speech stay on this device exactly as before.");
  assert.equal(E['account.err.exists'], 'Could not create the account. If you already have one, sign in or reset your password.');
  assert.equal(E['account.err.credentials'], 'Email or password is incorrect.');
  assert.equal(E['account.reset.sent'], 'If an account exists for that address, we sent a reset link.');
  assert.equal(E['account.err.needConfirmation'], 'An account with this email already exists. Sign in the way you did before, then add Google from the Account screen.');
  assert.equal(E['account.skip'], 'Continue without an account');
  assert.equal(E['account.advice'], 'Use a long phrase or a password manager.');
  assert.equal(E['account.err.mfa'], 'This account uses two-step sign-in, which this version does not support yet.');
  assert.equal(E['account.err.linkedElsewhere'], 'That Google account already belongs to another Updraft account.');
  assert.equal(E['account.delete.offline'], 'Deleting an account needs a connection. Nothing on this device depends on it.');
  assert.equal(E['account.changePassword'], 'Change password and sign out other devices');
  assert.equal(E['account.phishing'], 'We will never ask you for your password outside this screen.');
  assert.equal(E['account.err.tooMany'], 'Too many attempts. Try again in {count} min.');
  assert.equal(E['account.notice.mine'], 'It is mine');
  assert.equal(E['account.notice.fresh'], 'Start fresh');
});

test('AC10 and AC2 in the words: no string reveals whether an address has an account, or promises more than an account does', () => {
  for (const [k, v] of Object.entries(staged.en)) {
    assert.doesNotMatch(v, /no account with|not registered|does not exist|unknown (?:email|address)|no such (?:user|account)/i, `${k}: reveals registration`);
    assert.doesNotMatch(v, /\b(?:syncs|backs up|unlocks) (?:your|more|features|premium)\b/i, `${k}: promises more than an account does (K2)`);
    assert.doesNotMatch(v, /nothing is collected|no server|no account is|we never store/i, `${k}: a claim that is false for account builds (12.9)`);
  }
  // the one sentence for every sign-in failure and for every reset request
  assert.equal(Object.keys(staged.en).filter((k) => /^account\.err\.(?:credentials)$/.test(k)).length, 1);
  assert.doesNotMatch(staged.en['account.reset.sent'], /\b(?:was|were) sent\b|does not exist|not found/i);
  // no string asks for an out-of-band code (K13) or a password on a page other than the app's own
  for (const [k, v] of Object.entries(staged.en)) assert.doesNotMatch(v, /\b(?:enter|type|paste) (?:the|your|a) (?:code|link) from (?:the|your) email/i, k);
});

// ---------- native ----------

const nativeEn = JSON.parse(await read('shared/data/native-locales/en.json'));
const nativeAccount = Object.entries(nativeEn).filter(([k]) => k.startsWith('n.account.'));
const NATIVE_PLACEHOLDERS = new Set(['name', 'what', 'minutes', 'seconds', 'count']); // the set NativeStringsTest allows, kept to its subset

test('native account strings: n.account.* English, placeholders from the set the Android test allows, no shadowing, same sentences as the web', () => {
  assert.ok(nativeAccount.length >= 80, `found ${nativeAccount.length}`);
  for (const [k, v] of nativeAccount) {
    assert.equal(typeof v, 'string', k);
    assert.ok(v.length > 0 && v.length <= 600, k);
    assert.doesNotMatch(v, /[\u0000-\u001f\u202A-\u202E\u2066-\u2069]/, k);
    for (const p of placeholders(v)) assert.ok(NATIVE_PLACEHOLDERS.has(p), `${k}: {${p}}`);
    assert.equal(Object.hasOwn(en, k), false, `${k} shadows a shared key`);
  }
  for (const k of staged.keys) {
    const n = nativeEn[`n.${k}`];
    assert.equal(typeof n, 'string', `n.${k} exists`);
    const norm = (s) => s.replace(/\{\w+\}/g, '{}');
    if (!['account.err.tooMany', 'account.err.google', 'account.wall.body'].includes(k)) assert.equal(norm(n), norm(staged.en[k]), `n.${k} says what the web string says`);
  }
  assert.equal(nativeEn['n.account.err.google'], 'Google sign-in is not available on this phone. Use email instead.');
  assert.equal(nativeEn['n.account.err.tooMany'], 'Too many attempts. Try again in {minutes} min.');
  assert.equal(nativeEn['n.account.apple.note'], 'An account made with Apple can be used on other devices only after you add a password to it.');
  assert.match(nativeEn['n.account.latch.blocked'], /Sign-in is open/);
});

test('the native file is still one flat object of strings, all in the n. namespace, no duplicate keys', async () => {
  const text = await read('shared/data/native-locales/en.json');
  const keys = [...text.matchAll(/^ "([^"]+)":/gm)].map((m) => m[1]);
  assert.equal(new Set(keys).size, keys.length, 'no duplicate key');
  assert.equal(keys.length, Object.keys(nativeEn).length);
  for (const k of keys) assert.ok(k.startsWith('n.'), k);
});

test('nothing in locales/ is left half-applied: the locale directory still holds exactly the 13 catalogs', async () => {
  assert.deepEqual((await readdir(path.join(ROOT, 'locales'))).sort(), LOCALES.map((l) => `${l}.json`).sort());
});
