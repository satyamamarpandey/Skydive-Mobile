// Connection warm-up (P1-8): when the user focuses the ask box or touches the
// mic, open the connection to the hosted provider so the real request skips
// the DNS, TCP and TLS round trips. The request carries no key and no custom
// header, so it is a plain no-cors GET that triggers no preflight.

import { PROVIDERS, safeHost } from './providers.js';

export function createWarmup({ fetchImpl = globalThis.fetch?.bind(globalThis), now = () => Date.now(), minGapMs = 60000 } = {}) {
  const last = new Map(); // host -> time of the last warm-up
  return function warm({ provider, base, consentedHost, saveData = false } = {}) {
    const p = PROVIDERS[provider];
    if (!p || provider === 'demo' || p.local || !p.base) return false;
    const url = (base || p.base).replace(/\/+$/, '');
    if (url !== p.base) return false;
    const host = safeHost(url);
    if (consentedHost !== host || saveData) return false;
    const t = now();
    if (last.has(host) && t - last.get(host) < minGapMs) return false;
    last.set(host, t);
    try {
      Promise.resolve(fetchImpl(`${url}/models`, { method: 'GET', mode: 'no-cors', credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer' })).catch(() => {});
    } catch { /* a warm-up never fails the page */ }
    return true;
  };
}
