// Checks the security headers of a running site (P2-16): `node scripts/check-headers.mjs https://example.org/`.
// Also used by the tests against the local server. Exit code 1 when anything is missing or different.
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { SECURITY_HEADERS } from './headers.mjs';

const stripHashes = (csp) => csp.replace(/ 'sha256-[A-Za-z0-9+/=]+'/g, '');
const norm = (s) => String(s).split(';').map((d) => d.trim()).filter(Boolean).sort().join('; ');

/** Problems found in a Headers-like object (get(name)). Empty array = every header of P0-1 is present and exact. */
export function checkHeaders(headers) {
  const problems = [];
  for (const [name, want] of Object.entries(SECURITY_HEADERS)) {
    const got = headers.get(name);
    if (got == null) { problems.push(`${name}: missing`); continue; }
    if (name === 'Content-Security-Policy') {
      // A release build adds the hash of its import map to script-src; nothing else may differ.
      if (norm(stripHashes(got)) !== norm(want)) problems.push(`${name}: differs from the expected policy`);
      if (!/script-src 'self'( 'sha256-[A-Za-z0-9+/=]+')* *(;|$)/.test(got)) problems.push(`${name}: script-src allows more than 'self' and hashes`);
    } else if (name === 'Cache-Control') {
      if (!/no-cache|no-store|max-age=0|must-revalidate/i.test(got)) problems.push(`${name}: ${got} (the shell must revalidate)`);
    } else if (norm(got) !== norm(want)) problems.push(`${name}: expected "${want}", got "${got}"`);
  }
  return problems;
}

export async function checkUrl(url, fetchImpl = globalThis.fetch) {
  const res = await fetchImpl(url, { method: 'HEAD', redirect: 'manual' });
  if (res.status >= 400) return [`HTTP ${res.status}`];
  return checkHeaders(res.headers);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const url = process.argv[2];
  if (!url) { console.error('usage: node scripts/check-headers.mjs <url>'); process.exit(2); }
  const problems = await checkUrl(url);
  if (problems.length) {
    console.error(`${url}\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(`${url}: all ${Object.keys(SECURITY_HEADERS).length} security headers present and exact`);
}
