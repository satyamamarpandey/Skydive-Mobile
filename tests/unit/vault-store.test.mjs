// P2-12: the vault, the schema 5 migration, persistKeys and unlockKeys.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { createVault } from '../../js/vault.js';
import { SCHEMA, load, save, migrate4to5, persistKeys, unlockKeys, forgetKeys, DEFAULTS, THEMES } from '../../js/store.js';
import { memoryStorage } from './helpers.mjs';

const subtle = webcrypto.subtle;
const memKv = () => {
  const m = new Map();
  return { m, get: async (k) => m.get(k), put: async (k, v) => { m.set(k, v); }, delete: async (k) => { m.delete(k); }, keys: async () => [...m.keys()] };
};
const vaultOf = (kv = memKv()) => ({ kv, vault: createVault({ kv, subtle, random: (n) => webcrypto.getRandomValues(new Uint8Array(n)) }) });
const KEYS = { openai: 'sk-test-secret-1234567890', anthropic: 'sk-ant-other-key-abcdef' };

test('vault: seal and open round trip; the sealed blob has no plaintext; the wrapping key is not extractable', async () => {
  const { vault, kv } = vaultOf();
  const sealed = await vault.seal(KEYS);
  assert.equal(sealed.v, 1);
  assert.match(sealed.iv, /^[A-Za-z0-9+/]{16}$/);
  assert.equal(JSON.stringify(sealed).includes('sk-test'), false);
  assert.deepEqual(await vault.open(sealed), KEYS);
  const key = kv.m.get('wrap');
  assert.equal(key.extractable, false);
  assert.deepEqual([...key.usages].sort(), ['decrypt', 'encrypt']);
  await assert.rejects(subtle.exportKey('raw', key));
  const again = await vault.seal(KEYS);
  assert.notEqual(again.iv, sealed.iv, 'a fresh IV every time');
  assert.notEqual(again.ct, sealed.ct);
  assert.equal(kv.m.get('wrap'), key, 'one wrapping key, reused');
});

test('vault: tampered ct or iv, a wrong shape, and a missing key all give null, never an exception', async () => {
  const { vault } = vaultOf();
  const sealed = await vault.seal(KEYS);
  const flip = (b64) => { const u = Buffer.from(b64, 'base64'); u[0] ^= 1; return u.toString('base64'); };
  assert.equal(await vault.open({ ...sealed, ct: flip(sealed.ct) }), null);
  assert.equal(await vault.open({ ...sealed, iv: flip(sealed.iv) }), null);
  assert.equal(await vault.open({ ...sealed, v: 2 }), null);
  for (const bad of [null, undefined, 'x', 5, [], {}, { v: 1 }, { v: 1, iv: 5, ct: 'x' }, { v: 1, iv: 'AAAA', ct: 'AAAA' }, { v: 1, iv: '!!!', ct: '###' }]) assert.equal(await vault.open(bad), null);
  const other = vaultOf();
  assert.equal(await other.vault.open(sealed), null, 'another browser profile cannot open it');
  await other.vault.seal({ a: 'b' });
  assert.equal(await other.vault.open(sealed), null, 'nor can another wrapping key');
});

test('vault: destroy removes the key, so the sealed blob can no longer be opened', async () => {
  const { vault, kv } = vaultOf();
  const sealed = await vault.seal(KEYS);
  await vault.destroy();
  assert.equal(kv.m.has('wrap'), false);
  assert.equal(await vault.open(sealed), null);
  await vault.destroy(); // idempotent
});

test('vault: only string values of an object come back', async () => {
  const { vault } = vaultOf();
  assert.deepEqual(await vault.open(await vault.seal({ a: 'x', b: 5, c: null, d: { e: 1 } })), { a: 'x' });
  assert.equal(await vault.open(await vault.seal(['x'])), null);
});

test('migrate4to5: a typical blob, an empty blob, hostile values, and idempotence', () => {
  const typical = { schema: 4, provider: 'openai', language: 'fr-FR', keys: { openai: 'k' }, rememberKeys: true, models: {}, pace: 'fast' };
  const m = migrate4to5(typical);
  assert.equal(m.schema, 5);
  assert.equal(m.speechLang, 'fr-FR');
  assert.equal('language' in m, false);
  assert.deepEqual([m.uiLocale, m.theme, m.micMode, m.speechRate, m.magnifier, m.keysEnc], ['', 'auto', 'toggle', 1, false, null]);
  assert.equal(m.keys.openai, 'k', 'plaintext keys stay in memory for the first persistKeys');
  assert.equal(m.provider, 'openai');
  assert.equal(migrate4to5({ schema: 4 }).speechLang, '');
  for (const language of ['"><script>', 'not a tag', 5, null, {}, [], '__proto__', 'x'.repeat(500)]) assert.equal(migrate4to5({ schema: 4, language }).speechLang, '', String(language).slice(0, 12));
  assert.equal(migrate4to5({ schema: 4, language: 'fr-CH' }).speechLang, 'fr-CH', 'the migration only needs Intl.Locale to parse it');
  assert.deepEqual(migrate4to5(migrate4to5(typical)), migrate4to5(typical));
  assert.equal(migrate4to5(null), null);
  assert.deepEqual(migrate4to5({ schema: 5, theme: 'dark' }), { schema: 5, theme: 'dark' });
});

test('sanitize on load: schema 5 fields are validated, language is gone, a newer schema is left alone', () => {
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 4, language: 'es-ES', provider: 'demo' }) });
  const s = load(st);
  assert.equal(s.schema, SCHEMA);
  assert.equal(s.speechLang, 'es-ES');
  assert.equal('language' in s, false);
  const hostile = load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 5, uiLocale: 'xx', speechLang: 'fr-CH', theme: 'neon', micMode: 'shout', speechRate: 99, magnifier: 'yes', keysEnc: { v: 1, iv: '<script>', ct: 'x' } }) }));
  assert.deepEqual([hostile.uiLocale, hostile.speechLang, hostile.theme, hostile.micMode, hostile.speechRate, hostile.magnifier, hostile.keysEnc], ['', '', 'auto', 'toggle', 2, false, null]);
  assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 5, speechRate: 'fast' }) })).speechRate, 1);
  assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 5, speechRate: 0.1 }) })).speechRate, 0.5);
  for (const t of THEMES) assert.equal(load(memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 5, theme: t }) })).theme, t);
  assert.equal(DEFAULTS.uiLocale, '');
  const newer = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 99, uiLocale: 'es' }) });
  assert.equal(load(newer).uiLocale, '');
});

test('persistKeys: seals the keys, and no plaintext ever reaches storage (the migration writes none)', async () => {
  const st = memoryStorage();
  const { vault } = vaultOf();
  const s = load(st);
  s.keys = { ...KEYS };
  s.rememberKeys = true;
  const r = await persistKeys(s, vault, { storage: st });
  assert.equal(r.ok, true);
  const raw = JSON.parse(st.m.get('updraft.settings.v2'));
  assert.deepEqual(raw.keys, {});
  assert.equal(raw.keysEnc.v, 1);
  assert.equal(st.m.get('updraft.settings.v2').includes('sk-test'), false);
  assert.equal(st.m.get('updraft.settings.v2').includes('sk-ant'), false);
  // reload: keys are empty until unlocked, then they are back
  const again = load(st);
  assert.deepEqual(again.keys, {});
  assert.equal((await unlockKeys(again, async () => vault, { storage: st })).ok, true);
  assert.deepEqual(again.keys, KEYS);
  // switch off: keysEnc and the wrapping key are removed
  again.rememberKeys = false;
  await persistKeys(again, vault, { storage: st });
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc, null);
});

test('a migrated plaintext key is sealed on first start, in the same write that removes the plaintext', async () => {
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 4, provider: 'openai', rememberKeys: true, keys: { openai: KEYS.openai } }) });
  const s = load(st);
  assert.equal(s.keys.openai, KEYS.openai, 'kept in memory');
  const { vault } = vaultOf();
  assert.equal((await unlockKeys(s, async () => vault, { storage: st })).ok, true);
  const raw = st.m.get('updraft.settings.v2');
  assert.equal(raw.includes(KEYS.openai), false);
  assert.equal(JSON.parse(raw).schema, 6);
  assert.ok(JSON.parse(raw).keysEnc);
  assert.equal(s.keys.openai, KEYS.openai);
});

test('vault unavailable: remember goes off, the key stays for this visit, and the notice is reported', async () => {
  const st = memoryStorage({ 'updraft.settings.v2': JSON.stringify({ schema: 4, provider: 'openai', rememberKeys: true, keys: { openai: KEYS.openai } }) });
  const s = load(st);
  const r = await unlockKeys(s, async () => { throw new Error('IndexedDB is blocked'); }, { storage: st });
  assert.deepEqual(r, { ok: false, reason: 'vault-unavailable' });
  assert.equal(s.rememberKeys, false);
  assert.equal(s.keys.openai, KEYS.openai, 'kept in memory');
  assert.equal(st.m.get('updraft.settings.v2').includes(KEYS.openai), false, 'and not on disk');
  const s2 = load(memoryStorage());
  s2.keys = { ...KEYS };
  s2.rememberKeys = true;
  const r2 = await persistKeys(s2, { seal: async () => { throw new Error('boom'); } }, { storage: memoryStorage() });
  assert.equal(r2.ok, false);
  assert.equal(s2.rememberKeys, false);
});

test('storage cleared (the vault key is gone): the app starts with no key and no error', async () => {
  const st = memoryStorage();
  const a = vaultOf();
  const s = load(st);
  s.keys = { ...KEYS };
  s.rememberKeys = true;
  await persistKeys(s, a.vault, { storage: st });
  const lost = vaultOf(); // IndexedDB deleted: a new, empty database
  const reloaded = load(st);
  const r = await unlockKeys(reloaded, async () => lost.vault, { storage: st });
  assert.equal(r.ok, true);
  assert.deepEqual(reloaded.keys, {});
  assert.equal(reloaded.keysEnc, null);
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc, null);
});

test('a risky origin never seals or keeps anything; forgetKeys clears the sealed blob', async () => {
  const st = memoryStorage();
  const { vault } = vaultOf();
  const s = load(st);
  s.keys = { ...KEYS };
  s.rememberKeys = true;
  await persistKeys(s, vault, { storage: st, risky: true });
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc, null);
  assert.equal((await unlockKeys(s, async () => { throw new Error('must not open the vault'); }, { storage: st, risky: true })).ok, true);
  await persistKeys(s, vault, { storage: st });
  assert.ok(s.keysEnc);
  forgetKeys(s);
  assert.deepEqual([s.keys, s.keysEnc, s.rememberKeys], [{}, null, false]);
  save(s, st);
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc, null);
});

test('save never writes plaintext keys and drops keysEnc when remember is off', () => {
  const st = memoryStorage();
  const s = load(st);
  s.keys = { ...KEYS };
  s.keysEnc = { v: 1, iv: 'AAAAAAAAAAAAAAAA', ct: 'AAAA' };
  s.rememberKeys = true;
  save(s, st);
  assert.deepEqual(JSON.parse(st.m.get('updraft.settings.v2')).keys, {});
  assert.ok(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc);
  s.rememberKeys = false;
  save(s, st);
  assert.equal(JSON.parse(st.m.get('updraft.settings.v2')).keysEnc, null);
});
