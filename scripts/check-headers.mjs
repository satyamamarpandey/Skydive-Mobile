// Checks the security headers of a running site (P2-16): `node scripts/check-headers.mjs https://example.org/`.
// Also used by the tests against the local server. Exit code 1 when anything is missing or different.
// A build with accounts (docs/ACCOUNTS-SPEC.md 6.3) has its own exact policy. Which one is expected: `--accounts` or
// `--no-accounts` when told; otherwise read from the build served at that address (the import map of a release build
// names js/account-ui.js only when it was built with accounts). Without either, the policy without accounts.
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { SECURITY_HEADERS, cspFor } from './headers.mjs';

const stripScriptHashes = (csp) => csp.replace(/script-src [^;]*/g, (d) => d.replace(/ 'sha256-[A-Za-z0-9+/=]+'/g, ''));
const norm = (s) => String(s).split(';').map((d) => d.trim()).filter(Boolean).sort().join('; ');

/**
 * Problems found in a Headers-like object (get(name)). Empty array = every header of P0-1 is present and exact.
 * accounts: expect the policy of a build with accounts, and only that one.
 */
export function checkHeaders(headers, { accounts = false } = {}) {
  const problems = [];
  for (const [name, plain] of Object.entries(SECURITY_HEADERS)) {
    const want = accounts && name === 'Content-Security-Policy' ? cspFor({ accounts: true }) : plain;
    const got = headers.get(name);
    if (got == null) { problems.push(`${name}: missing`); continue; }
    if (name === 'Content-Security-Policy') {
      // A release build adds the hash of its import map to script-src; nothing else may differ.
      if (norm(stripScriptHashes(got)) !== norm(want)) problems.push(`${name}: differs from the expected policy`);
      if (!/script-src 'self'( 'sha256-[A-Za-z0-9+/=]+')* *(;|$)/.test(got)) problems.push(`${name}: script-src allows more than 'self' and hashes`);
    } else if (name === 'Cache-Control') {
      if (!/no-cache|no-store|max-age=0|must-revalidate/i.test(got)) problems.push(`${name}: ${got} (the shell must revalidate)`);
    } else if (norm(got) !== norm(want)) problems.push(`${name}: expected "${want}", got "${got}"`);
  }
  return problems;
}

/** True when the import map of the page at `url` lists the account screens: a release build made with accounts. */
export async function detectAccounts(url, fetchImpl = globalThis.fetch) {
  try {
    const res = await fetchImpl(url, { method: 'GET', redirect: 'manual' });
    if (res.status !== 200) return false;
    const m = /<script type="importmap">([^<]*)<\/script>/.exec(await res.text());
    return !!m && Object.hasOwn(JSON.parse(m[1]).integrity, './js/account-ui.js');
  } catch { return false; } // unreadable: expect the stricter policy
}

export async function checkUrl(url, fetchImpl = globalThis.fetch, { accounts } = {}) {
  const res = await fetchImpl(url, { method: 'HEAD', redirect: 'manual' });
  if (res.status >= 400) return [`HTTP ${res.status}`];
  return checkHeaders(res.headers, { accounts: accounts ?? await detectAccounts(url, fetchImpl) });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2);
  const flags = args.filter((a) => a.startsWith('--'));
  const [url, ...rest] = args.filter((a) => !a.startsWith('--'));
  if (!url || rest.length || flags.length > 1 || flags.some((f) => f !== '--accounts' && f !== '--no-accounts')) { console.error('usage: node scripts/check-headers.mjs <url> [--accounts | --no-accounts]'); process.exit(2); }
  const problems = await checkUrl(url, globalThis.fetch, { accounts: flags.length ? flags[0] === '--accounts' : undefined });
  if (problems.length) {
    console.error(`${url}\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(`${url}: all ${Object.keys(SECURITY_HEADERS).length} security headers present and exact`);
}
