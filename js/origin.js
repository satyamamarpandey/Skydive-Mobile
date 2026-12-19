// Is this address a safe place to keep an API key? Pure: pass the location in.
// Other pages on a shared origin (user.github.io) can read this app's localStorage,
// and a page over plain http can be rewritten on the way.

const LOOPBACK = ['localhost', '127.0.0.1', '[::1]'];
const SHARED_SUFFIXES = ['.github.io', '.gitlab.io', '.bitbucket.io', '.codeberg.page', '.neocities.org', '.glitch.me', '.repl.co', '.web.app', '.firebaseapp.com'];

/** -> {insecure, shared, subpath, risky}. Loopback is never flagged. */
export function originRisk({ protocol = '', hostname = '', appRootPath = '/' } = {}) {
  const host = String(hostname).toLowerCase().replace(/\.$/, ''); // "u.github.io." is the same host
  if (LOOPBACK.includes(host)) return { insecure: false, shared: false, subpath: false, risky: false };
  const insecure = protocol !== 'https:';
  const shared = SHARED_SUFFIXES.some((s) => host.endsWith(s));
  const subpath = appRootPath !== '/';
  return { insecure, shared, subpath, risky: insecure || shared || subpath };
}

/** The banner text, or '' when the origin is fine. */
export function originMessage(risk, { hostname = '', appRootPath = '/' } = {}) {
  if (!risk.risky) return '';
  if (risk.insecure) return 'This page is not using a secure connection. Do not enter an API key here.';
  return `This address is shared with other sites (${hostname}${risk.subpath ? appRootPath : ''}). Other pages here could read what Updraft stores, so API keys are kept for this visit only. For everyday use, open Updraft on its own address.`;
}
