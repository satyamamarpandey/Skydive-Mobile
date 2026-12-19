// Canonical JSON for the golden files (docs/NATIVE-APPS-SPEC.md 2.5).
//
//   undefined      {"$u":1}
//   NaN, +-Infinity, -0   {"$n":"NaN"|"Infinity"|"-Infinity"|"-0"}
//   Set            a sorted array          Map   a sorted array of [key, value] pairs
//   plain object   keys sorted
//   anything else (function, Date, RegExp, Promise, DOM object, class instance)  throws NotPlain: the call is skipped.

import { createHash } from 'node:crypto';

export class NotPlain extends Error {
  constructor(what) {
    super(`not plain data: ${what}`);
    this.what = what;
  }
}

const isPlainObject = (v) => {
  if (v === null || typeof v !== 'object') return false;
  const p = Object.getPrototypeOf(v);
  return p === Object.prototype || p === null;
};

const sortKey = (c) => JSON.stringify(c);

export function canon(v, depth = 0) {
  if (depth > 60) throw new NotPlain('too deep');
  switch (typeof v) {
    case 'string': case 'boolean': return v;
    case 'undefined': return { $u: 1 };
    case 'number':
      if (Number.isNaN(v)) return { $n: 'NaN' };
      if (v === Infinity) return { $n: 'Infinity' };
      if (v === -Infinity) return { $n: '-Infinity' };
      if (Object.is(v, -0)) return { $n: '-0' };
      return v;
    case 'bigint': case 'function': case 'symbol': throw new NotPlain(typeof v);
    default:
  }
  if (v === null) return null;
  if (Array.isArray(v)) {
    const out = new Array(v.length);
    for (let i = 0; i < v.length; i++) out[i] = canon(v[i], depth + 1); // holes read as undefined
    return out;
  }
  if (v instanceof Set) return [...v].map((x) => canon(x, depth + 1)).sort((a, b) => (sortKey(a) < sortKey(b) ? -1 : sortKey(a) > sortKey(b) ? 1 : 0));
  if (v instanceof Map) {
    return [...v].map(([k, x]) => [canon(k, depth + 1), canon(x, depth + 1)]).sort((a, b) => (sortKey(a[0]) < sortKey(b[0]) ? -1 : sortKey(a[0]) > sortKey(b[0]) ? 1 : 0));
  }
  if (isPlainObject(v)) {
    if (Object.getOwnPropertySymbols(v).length) throw new NotPlain('symbol key');
    const out = {};
    for (const k of Object.keys(v).sort()) {
      const d = Object.getOwnPropertyDescriptor(v, k);
      if (!d || 'get' in d || 'set' in d) throw new NotPlain('accessor');
      Object.defineProperty(out, k, { value: canon(v[k], depth + 1), enumerable: true, writable: true, configurable: true });
    }
    return out;
  }
  throw new NotPlain(v?.constructor?.name || 'object');
}

export const canonString = (v) => JSON.stringify(canon(v));

export const sha256 = (s) => createHash('sha256').update(s).digest('hex');

/** Case hash: module, function, canonical arguments, pinned time. 16 hex characters. */
export function caseHash(m, f, a, extra = '') {
  return sha256(`${m}\u0000${f}\u0000${JSON.stringify(a)}\u0000${extra}`).slice(0, 16);
}

/** Seeded PRNG (mulberry32) for the synthesised corpora. */
export function prng(seed) {
  let s = seed >>> 0;
  const next = () => {
    s = (s + 0x6D2B79F5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  next.int = (n) => Math.floor(next() * n);
  next.pick = (arr) => arr[Math.floor(next() * arr.length)];
  return next;
}
