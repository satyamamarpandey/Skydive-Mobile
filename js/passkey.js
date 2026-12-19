// Optional passkey lock for the vault (P3-8). A WebAuthn credential with the PRF extension gives a secret that
// only the authenticator can reproduce (after user verification). HKDF-SHA-256 turns it into a non-extractable
// AES-GCM key that seals the remembered API keys instead of the IndexedDB key (sealed blob version 2).
// Losing the passkey means entering the API key again. Nothing here is ever sent anywhere.

import { b64, unb64 } from './vault.js';

const AAD2 = new TextEncoder().encode('updraft.keys.v2');
const INFO = new TextEncoder().encode('updraft.passkey.hkdf.v1');
const urlB64 = (buf) => b64(buf).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const unUrlB64 = (s) => unb64(String(s).replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(String(s).length / 4) * 4, '='));

/** The AES-GCM key for a PRF output: HKDF-SHA-256, non-extractable. */
export async function deriveKey(prf, { subtle = globalThis.crypto?.subtle } = {}) {
  const bytes = prf instanceof ArrayBuffer ? new Uint8Array(prf) : prf;
  if (!(bytes instanceof Uint8Array) || bytes.length < 16) throw new Error('passkey: no usable secret');
  const base = await subtle.importKey('raw', bytes, 'HKDF', false, ['deriveKey']);
  return subtle.deriveKey({ name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(32), info: INFO }, base, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
}

/** A vault-shaped object ({ seal, open, destroy }) over a derived key; sealed blobs are version 2. */
export function createSealer(key, { subtle = globalThis.crypto?.subtle, random = (n) => globalThis.crypto.getRandomValues(new Uint8Array(n)) } = {}) {
  return {
    async seal(keysObject) {
      const iv = random(12);
      const ct = await subtle.encrypt({ name: 'AES-GCM', iv, additionalData: AAD2 }, key, new TextEncoder().encode(JSON.stringify(keysObject)));
      return { v: 2, iv: b64(iv), ct: b64(ct) };
    },
    /** The keys object, or null on any failure. Never throws. */
    async open(sealed) {
      try {
        if (!sealed || sealed.v !== 2 || typeof sealed.iv !== 'string' || typeof sealed.ct !== 'string') return null;
        const iv = unb64(sealed.iv);
        if (iv.length !== 12) return null;
        const plain = await subtle.decrypt({ name: 'AES-GCM', iv, additionalData: AAD2 }, key, unb64(sealed.ct));
        const obj = JSON.parse(new TextDecoder().decode(plain));
        if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return null;
        const out = {};
        for (const [k, v] of Object.entries(obj)) if (typeof v === 'string' && Object.hasOwn(obj, k)) out[k] = v;
        return out;
      } catch { return null; }
    },
    async destroy() { /* the credential stays with the authenticator */ },
  };
}

const rand = (n) => globalThis.crypto.getRandomValues(new Uint8Array(n));

/**
 * Creates the credential and reads the PRF secret once. Returns { passkey: { credId, salt }, prf } or throws
 * Error('cancelled') (the person dismissed or failed the prompt) or Error('no-prf').
 * `exclude`: credential ids (base64url) stored earlier. They go to the authenticator as excludeCredentials, so
 * enabling the lock again does not pile up credentials: if the authenticator still holds one of them, that
 * credential is reused (a fresh salt, one assertion) instead of a new one being made.
 */
export async function registerPasskey({ credentials = globalThis.navigator?.credentials, rpId = globalThis.location?.hostname, random = rand, exclude = [] } = {}) {
  const salt = random(32);
  const ids = [...new Set((Array.isArray(exclude) ? exclude : [exclude]).filter((x) => typeof x === 'string' && x))];
  const excludeCredentials = [];
  for (const id of ids) { try { excludeCredentials.push({ type: 'public-key', id: unUrlB64(id) }); } catch { /* not an id */ } }
  let cred;
  try {
    cred = await credentials.create({
      publicKey: {
        rp: { id: rpId, name: 'Updraft' },
        user: { id: random(16), name: 'updraft', displayName: 'Updraft' },
        challenge: random(32),
        pubKeyCredParams: [{ type: 'public-key', alg: -7 }, { type: 'public-key', alg: -257 }],
        excludeCredentials,
        authenticatorSelection: { residentKey: 'preferred', userVerification: 'required' },
        hints: ['client-device'],
        extensions: { prf: {} },
        timeout: 60000,
      },
    });
  } catch (e) {
    // The authenticator already holds an excluded credential: use it again rather than making another.
    if (e?.name === 'InvalidStateError' && excludeCredentials.length) {
      const passkey = { credId: ids[0], salt: b64(salt) };
      return { passkey, prf: await assertPrf({ credentials, passkey, rpId, random }) };
    }
    throw new Error('cancelled');
  }
  if (!cred) throw new Error('cancelled');
  const ext = cred.getClientExtensionResults?.() || {};
  if (!ext.prf || (ext.prf.enabled !== true && !ext.prf.results)) throw new Error('no-prf');
  const passkey = { credId: urlB64(cred.rawId), salt: b64(salt) };
  const prf = await assertPrf({ credentials, passkey, rpId, random });
  return { passkey, prf };
}

/** One user-verified assertion; returns the PRF secret (Uint8Array). Throws Error('cancelled') on any failure. */
export async function assertPrf({ credentials = globalThis.navigator?.credentials, passkey, rpId = globalThis.location?.hostname, random = rand } = {}) {
  if (!passkey || typeof passkey.credId !== 'string' || typeof passkey.salt !== 'string') throw new Error('cancelled');
  let got;
  try {
    got = await credentials.get({
      publicKey: {
        rpId,
        challenge: random(32),
        allowCredentials: [{ type: 'public-key', id: unUrlB64(passkey.credId) }],
        userVerification: 'required',
        extensions: { prf: { eval: { first: unb64(passkey.salt) } } },
        timeout: 60000,
      },
    });
  } catch { throw new Error('cancelled'); }
  const first = got?.getClientExtensionResults?.()?.prf?.results?.first;
  if (!first) throw new Error('cancelled');
  return new Uint8Array(first instanceof ArrayBuffer ? first : first.buffer ? first.buffer.slice(first.byteOffset, first.byteOffset + first.byteLength) : first);
}
