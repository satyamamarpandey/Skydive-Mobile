// Shared by the account e2e files: a page whose two sign-in hosts (and the fake accounts.google.com) are answered by the fake
// identity service, with the page clock and the fake's clock moving together. Nothing here reaches a real host: a request to
// any host other than the app's own server and the three below is aborted.
import { open } from './helpers.mjs';
import { createIdentityFake, createClock, FAKE_API_KEY } from '../helpers/identity-fake.mjs';

export const HOSTS = ['identitytoolkit.googleapis.com', 'securetoken.googleapis.com'];
export const GOOGLE = 'accounts.google.com';
export const PW = 'correct horse battery staple 1';
export const PW2 = 'another long passphrase 2';
export const E = 'ada@example.org';
export { FAKE_API_KEY };

export const newFake = (over = {}) => createIdentityFake({ platform: 'web', clock: createClock(Date.now()), ...over });

/** The web projection of a configuration (what scripts/serve.mjs reads from config/accounts.json). */
export const projectionOf = (over = {}) => ({ configured: true, projectId: 'updraft-fake-1', requireSignIn: false, secondFactor: 'off', apiKey: FAKE_API_KEY, redirectUri: '', google: false, ...over });

/** Opens the app with the fake service behind the sign-in hosts. log.google lists every visit to the fake Google page. */
export async function openWithFake(browser, srv, fake, opts = {}) {
  const log = { requests: [], referers: [], violations: [], google: [], aborted: [] };
  const o = await open(browser, srv.url, opts);
  // The page's clock (limiter, token expiry) and the fake service's clock move together: advance(ms) moves both.
  await o.context.addInitScript(() => { window.__skew = Number(sessionStorage.getItem('__skew') || 0); const real = Date.now.bind(Date); Date.now = () => real() + window.__skew; });
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  const advance = async (ms) => { fake.advance(ms); await o.page.evaluate((d) => { window.__skew += d; sessionStorage.setItem('__skew', String(window.__skew)); }, ms); };
  const appOrigin = new URL(srv.url).origin;
  await o.context.route((url) => HOSTS.includes(url.hostname), async (route) => {
    const req = route.request();
    const cors = { 'access-control-allow-origin': appOrigin, 'access-control-allow-headers': 'content-type, x-firebase-locale', 'access-control-allow-methods': 'GET, POST, OPTIONS' };
    if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    log.requests.push(req.url());
    log.referers.push(req.headers().referer);
    const h = req.headers();
    const headers = { 'content-type': h['content-type'] };
    if (h['x-firebase-locale']) headers['x-firebase-locale'] = h['x-firebase-locale'];
    try {
      const res = await fake.fetch(req.url(), { method: req.method(), headers, body: req.postData() ?? undefined, redirect: 'error', credentials: 'omit', cache: 'no-store', referrerPolicy: 'strict-origin' });
      return route.fulfill({ status: res.status, headers: { ...cors, 'content-type': 'application/json' }, body: await res.text() });
    } catch (e) {
      if (e && e.name === 'InvariantError') { log.violations.push(...e.violations); return route.fulfill({ status: 400, headers: cors, body: '{}' }); }
      return route.abort();
    }
  });
  // The fake accounts.google.com: the page is sent here by location.assign; the answer is the redirect back to the app.
  await o.context.route((url) => url.hostname === GOOGLE, async (route) => {
    const url = route.request().url();
    log.google.push(url);
    try { return await route.fulfill({ status: 302, headers: { location: fake.google.visit(url) } }); } catch (e) { return route.fulfill({ status: 400, contentType: 'text/plain', body: String(e.message) }); }
  });
  return { ...o, log, advance };
}

/** The text of the page and everything it stored, for T-SECRETS searches. */
export const dumpPage = (page) => page.evaluate(async () => {
  const out = [document.documentElement.outerHTML, JSON.stringify({ ...localStorage }), JSON.stringify({ ...sessionStorage })];
  const db = await new Promise((r, j) => { const q = indexedDB.open('updraft'); q.onsuccess = () => r(q.result); q.onerror = j; });
  const rows = await new Promise((r) => { const q = db.transaction('vault').objectStore('vault').openCursor(); const acc = []; q.onsuccess = () => { const c = q.result; if (c) { acc.push([c.key, c.value instanceof CryptoKey ? 'CryptoKey' : c.value]); c.continue(); } else r(acc); }; });
  out.push(JSON.stringify(rows));
  return { text: out.join('\n'), keys: rows.map(([k]) => k), rows };
});
