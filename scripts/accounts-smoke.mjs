#!/usr/bin/env node
// Phase W0 (owner, ten minutes): does the real project answer the way the web Google sign-in of docs/ACCOUNTS-SPEC.md 9.3 needs?
//
//   node scripts/accounts-smoke.mjs --yes
//
// It reads config/accounts.json (through the validator, scripts/accounts-config.mjs) and sends three requests, all to
// identitytoolkit.googleapis.com with the WEB API key and nothing else:
//   1. accounts:createAuthUri with continueUri = web.redirectUri, as the app sends it, with the origin-only Referer a browser
//      sends under `referrerPolicy: 'strict-origin'`;
//   2. the same request with a Referer of another origin (expected: refused, when the key has an HTTP-referrer restriction);
//   3. the same request with no Referer (expected: refused, same reason).
// It prints which host, path, redirect_uri and response_type Google would be sent to, and one verdict.
//
//   Expected: redirect_uri equals web.redirectUri and response_type is "code"   -> the redirect flow of 9.3 works as written.
//   Otherwise (the project's own handler URL, or an ID token response)          -> STOP. The fallback is Appendix A and needs the
//                                                                                   architect's sign-off.
//
// Safety: it asks for --yes before it sends anything, creates no account and signs nobody in, follows no redirect, and prints no
// key, no session id, no state and no token (the values are not in the output, only facts about them). Without --yes, or with a
// configuration that has no web block, it sends nothing. It is not part of the test suite's runs: the unit tests only import its
// pure functions and call main() with a request function that must never be called.

import https from 'node:https';
import { randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { loadAccountsConfig } from './accounts-config.mjs';

export const HOST = 'identitytoolkit.googleapis.com'; // the only host this script talks to
export const PATH = '/v1/accounts:createAuthUri';
const TIMEOUT_MS = 15000;
const MAX_BYTES = 64 * 1024;

/** The exact body the app sends (js/account-api.js createAuthUri): no `identifier`, ever (3.9). */
export function authUriBody({ redirectUri, sessionId }) {
  return { providerId: 'google.com', continueUri: redirectUri, sessionId, authFlowType: 'CODE_FLOW', customParameter: { prompt: 'select_account' } };
}

/** The three requests, as data, so a test (and the owner, with --plan) can read them without anything being sent. */
export function plan({ apiKey, redirectUri, sessionId }) {
  const origin = new URL(redirectUri).origin;
  const base = { host: HOST, path: `${PATH}?key=${encodeURIComponent(apiKey)}`, body: authUriBody({ redirectUri, sessionId }) };
  return [
    { name: 'the app (origin-only referrer)', ...base, referer: `${origin}/` },
    { name: 'another origin', ...base, referer: 'https://not-the-app.invalid/' },
    { name: 'no referrer', ...base, referer: null },
  ];
}

/** Judges the authUri of the first request. Facts only; no value that is a secret is returned. */
export function judgeAuthUri(authUri, { redirectUri }) {
  const problems = [];
  let u;
  try { u = new URL(String(authUri)); } catch { return { verdict: 'unreadable', facts: {}, problems: ['authUri is not a URL'] }; }
  const p = u.searchParams;
  const facts = { host: u.hostname, path: u.pathname, redirect_uri: p.get('redirect_uri'), response_type: p.get('response_type'), scope: p.get('scope'), state: p.has('state') ? 'present' : 'absent', client_id: p.has('client_id') ? 'present' : 'absent' };
  if (u.protocol !== 'https:' || u.hostname !== 'accounts.google.com' || !u.pathname.startsWith('/o/oauth2/')) problems.push('the page is not Google\'s authorization endpoint');
  const handler = /\/__\/auth\/handler$/.test(String(facts.redirect_uri ?? ''));
  if (handler) problems.push('Identity Toolkit insists on its own handler URL (https://<project>.firebaseapp.com/__/auth/handler)');
  else if (facts.redirect_uri !== redirectUri) problems.push('redirect_uri is not web.redirectUri');
  if (facts.response_type !== 'code') problems.push(`response_type is "${facts.response_type}", not "code"`);
  if (facts.state === 'absent') problems.push('no state parameter (the app still works: the service checks it, but the client cannot)');
  const stop = problems.some((x) => !x.startsWith('no state'));
  return { verdict: stop ? (handler ? 'handler' : facts.response_type !== 'code' ? 'implicit' : 'other') : 'ok', facts, problems };
}

/** What a response says about the key's HTTP-referrer restriction. */
export function judgeReferrer(results) {
  const [app, other, none] = results;
  const refused = (r) => r && r.status === 403;
  if (!app || app.status === 0) return { verdict: 'unknown', note: 'the first request did not get an answer' };
  if (refused(app)) return { verdict: 'origin-only-refused', note: 'the key refused the origin-only referrer a browser sends under strict-origin: the web key must keep API restrictions only (6.4)' };
  if (app.status !== 200) return { verdict: 'error', note: `the first request was answered with status ${app.status}` };
  if (refused(other) && refused(none)) return { verdict: 'restricted', note: 'the HTTP-referrer restriction works and accepts the origin-only referrer (6.4: verified)' };
  return { verdict: 'unrestricted', note: 'the key accepts any referrer: add the HTTP-referrer restriction of 12.6 (the app works either way)' };
}

function send(req) {
  return new Promise((resolve) => {
    const body = JSON.stringify(req.body);
    const headers = { 'content-type': 'application/json', 'content-length': Buffer.byteLength(body) };
    if (req.referer) headers.referer = req.referer;
    const r = https.request({ host: req.host, path: req.path, method: 'POST', headers, timeout: TIMEOUT_MS }, (res) => {
      const chunks = [];
      let total = 0;
      res.on('data', (c) => { total += c.length; if (total <= MAX_BYTES) chunks.push(c); else res.destroy(); });
      res.on('end', () => {
        let json = null;
        try { json = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { /* not JSON */ }
        resolve({ status: res.statusCode, json, location: res.headers.location ?? null });
      });
      res.on('error', () => resolve({ status: 0, json: null }));
    });
    r.on('timeout', () => { r.destroy(); resolve({ status: 0, json: null }); });
    r.on('error', () => resolve({ status: 0, json: null }));
    r.end(body);
  });
}

export async function main(argv, { request = send, loader = loadAccountsConfig, out = (s) => process.stdout.write(`${s}\n`), err = (s) => process.stderr.write(`${s}\n`), random = randomBytes } = {}) {
  const args = argv.slice(2);
  const known = new Set(['--yes', '--plan']);
  const stray = args.find((a) => !known.has(a));
  if (stray) { err('usage: node scripts/accounts-smoke.mjs [--plan] --yes'); return 2; }
  const loaded = await loader();
  if (!loaded.ok) { err('config/accounts.json is not valid. Run: node scripts/accounts-config.mjs --check'); return 1; }
  const web = loaded.config?.web;
  if (!loaded.configured || !web) { err('config/accounts.json has no "web" block: nothing to check.'); return 1; }
  if (web.google !== true) { err('"web.google" is false: the web build offers no Google sign-in, so there is nothing to check.'); return 1; }
  const sessionId = random(32).toString('base64url');
  const reqs = plan({ apiKey: web.apiKey, redirectUri: web.redirectUri, sessionId });
  if (args.includes('--plan') || !args.includes('--yes')) {
    out(`This would send ${reqs.length} POST requests to https://${HOST}${PATH} with the web API key of config/accounts.json:`);
    for (const r of reqs) out(`  - ${r.name}: Referer ${r.referer ?? '(none)'}`);
    out('Nothing else is contacted, no account is created, nobody is signed in. Run again with --yes to send them.');
    return args.includes('--plan') ? 0 : 2;
  }
  const results = [];
  for (const r of reqs) results.push(await request(r));
  const first = results[0];
  let code = 0;
  out('1. createAuthUri as the app sends it');
  if (first.status === 200 && first.json && typeof first.json.authUri === 'string') {
    const j = judgeAuthUri(first.json.authUri, { redirectUri: web.redirectUri });
    for (const [k, v] of Object.entries(j.facts)) out(`   ${k}: ${v}`);
    out(`   verdict: ${j.verdict}`);
    for (const p of j.problems) out(`   - ${p}`);
    if (j.verdict === 'ok') out('   The redirect flow of ACCOUNTS-SPEC 9.3 works as written. Phase W4 can go live.');
    else { out('   STOP: use Appendix A of ACCOUNTS-SPEC (needs the architect\'s sign-off), not this flow.'); code = 1; }
    if (first.json.sessionId !== sessionId) { out('   - the answer carries another sessionId than the one sent: the flow cannot be bound to this app instance'); code = 1; }
  } else {
    out(`   no authUri (status ${first.status}${first.json?.error?.status ? `, ${String(first.json.error.status).slice(0, 40)}` : ''}). Check that the Google provider is enabled and that web.redirectUri is an authorized redirect URI of the web client (12.5).`);
    code = 1;
  }
  const ref = judgeReferrer(results);
  out('2. the key\'s HTTP-referrer restriction');
  out(`   status with the app's referrer: ${results[0].status}; another origin: ${results[1].status}; none: ${results[2].status}`);
  out(`   verdict: ${ref.verdict}. ${ref.note}`);
  if (ref.verdict === 'origin-only-refused' || ref.verdict === 'error') code = 1;
  return code;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv).then((c) => { process.exitCode = c; }, () => { process.stderr.write('the check failed unexpectedly\n'); process.exitCode = 1; });
}
