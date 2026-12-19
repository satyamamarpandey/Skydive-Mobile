// Encrypted vault for remembered API keys (P2-12). AES-GCM with a NON-extractable key that lives in
// IndexedDB as a CryptoKey object: the page can use the key but never read its bytes, so copying the
// storage files does not yield the API key. It does not protect against a script running in this page.

const AAD = new TextEncoder().encode('updraft.keys.v1');

export const b64 = (buf) => {
  let s = '';
  const u = new Uint8Array(buf);
  for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000));
  return btoa(s);
};
export const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

/** kv: { get, put, delete } (js/idb.js, or a Map wrapper in tests). */
export function createVault({ kv, subtle = globalThis.crypto?.subtle, random = (n) => globalThis.crypto.getRandomValues(new Uint8Array(n)) } = {}) {
  async function ensureKey() {
    let key = await kv.get('wrap');
    if (!key) {
      key = await subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
      await kv.put('wrap', key);
    }
    return key;
  }
  return {
    ensureKey,
    /** { v: 1, iv, ct } for the keys object. */
    async seal(keysObject) {
      const key = await ensureKey();
      const iv = random(12);
      const ct = await subtle.encrypt({ name: 'AES-GCM', iv, additionalData: AAD }, key, new TextEncoder().encode(JSON.stringify(keysObject)));
      return { v: 1, iv: b64(iv), ct: b64(ct) };
    },
    /** The keys object, or null on any failure (no key, tampering, wrong shape). Never throws. */
    async open(sealed) {
      try {
        if (!sealed || sealed.v !== 1 || typeof sealed.iv !== 'string' || typeof sealed.ct !== 'string') return null;
        const key = await kv.get('wrap');
        if (!key) return null;
        const iv = unb64(sealed.iv);
        if (iv.length !== 12) return null;
        const plain = await subtle.decrypt({ name: 'AES-GCM', iv, additionalData: AAD }, key, unb64(sealed.ct));
        const obj = JSON.parse(new TextDecoder().decode(plain));
        if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return null;
        const out = {};
        for (const [k, v] of Object.entries(obj)) if (typeof v === 'string' && Object.hasOwn(obj, k)) out[k] = v;
        return out;
      } catch {
        return null;
      }
    },
    async destroy() {
      try { await kv.delete('wrap'); } catch { /* nothing to delete */ }
    },
  };
}
