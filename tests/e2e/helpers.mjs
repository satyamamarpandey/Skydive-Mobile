// Shared e2e plumbing: Playwright (preinstalled globally), the dev server on a
// free port, and a seeded profile. State is seeded through localStorage before
// load: no URL parameter can grant anything (D7).
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { createServer } from '../../scripts/serve.mjs';
import { defaultPermissions, reconcile, applyRecommended, setApp, setCap, addRealApp } from '../../js/permissions.js';
import { PRACTICE_IDS } from '../../js/apps.js';

const require = createRequire(import.meta.url);
let pw;
try { pw = require('playwright'); } catch { pw = require('/opt/node-tools/node_modules/playwright'); }
export const { chromium, devices } = pw;

export async function startServer(opts = {}) {
  const root = opts.root || process.env.UPDRAFT_ROOT;
  const server = createServer(root ? { ...opts, root: resolve(root) } : opts);
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const { port } = server.address();
  return { server, port, url: `http://127.0.0.1:${port}/`, close: () => new Promise((r) => { server.closeAllConnections?.(); server.close(r); }) };
}

export const scanned = () => reconcile(defaultPermissions(), PRACTICE_IDS);
export const recommended = () => applyRecommended(scanned());
/** Recommended permissions plus extra high-risk capabilities: caps({messages: ['send']}). */
export function recommendedPlus(extra = {}) {
  let p = recommended();
  for (const [id, caps] of Object.entries(extra)) for (const c of caps) p = setCap(p, id, c, true);
  return p;
}
export function only(...ids) {
  let p = scanned();
  for (const id of ids) p = setApp(p, id, true);
  return p;
}
export { addRealApp, setCap, setApp, defaultPermissions };

/** A settings blob: onboarded and permission-onboarded, fast pace, demo model. */
export function settingsBlob(over = {}) {
  return {
    schema: 6, provider: 'demo', models: {}, keys: {}, baseUrls: {}, mode: 'drive', speakReplies: false, uiLocale: '', speechLang: '', theme: 'auto', micMode: 'toggle', speechRate: 1, magnifier: false, keysEnc: null, routines: [], lessonsDone: [], notifyDone: false, passkey: null, consented: {}, rememberKeys: false, notices: [],
    voiceNoticeSeen: true, onboarded: true, permsOnboarded: true, pace: 'fast', permissions: recommended(), ...over,
  };
}

/**
 * Opens the app in a fresh context. opts.device: a Playwright device name
 * (default Pixel 7); opts.settings: seeded blob, or null for a fresh profile.
 */
export async function open(browser, url, { device = 'Pixel 7', settings = settingsBlob(), viewport, path = '', context: ctxOpts = {} } = {}) {
  const context = await browser.newContext({ ...(device ? devices[device] : {}), ...(viewport ? { viewport } : {}), ...ctxOpts });
  const page = await context.newPage();
  const errors = [];
  page.on('console', (m) => { if (m.type() === 'error') errors.push(`console: ${m.text()}`); });
  page.on('pageerror', (e) => errors.push(`pageerror: ${e.message}`));
  await page.addInitScript((seed) => {
    window.__csp = [];
    document.addEventListener('securitypolicyviolation', (e) => window.__csp.push(`${e.violatedDirective} ${e.blockedURI}`));
    if (seed && !localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed));
  }, settings);
  await page.goto(url + path);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  return { context, page, errors };
}

export const lastResult = (page) => page.evaluate(() => JSON.parse(document.body.dataset.lastResult || 'null'));
export const waitResult = async (page, timeout = 30000) => {
  await page.waitForFunction(() => !!document.body.dataset.lastResult, null, { timeout });
  return lastResult(page);
};

/** Runs a task through the app and waits for it to finish. */
export async function run(page, task) {
  await page.evaluate((t) => { delete document.body.dataset.lastResult; return window.updraft.run(t); }, task);
  return waitResult(page);
}

/** Starts a task without waiting for it (it will be waiting on a confirmation, for example). */
export function start(page, task) {
  return page.evaluate((t) => { delete document.body.dataset.lastResult; return window.updraft.run(t); }, task);
}

export const phoneState = (page) =>
  page.evaluate(() => {
    const s = window.updraft.phone.state;
    return JSON.parse(JSON.stringify({ stack: s.stack, toggles: s.toggles, notes: s.notes, threads: s.threads, orders: s.orders, cart: s.cart, calls: s.calls || 0 }));
  });

export const readSettings = (page) => page.evaluate(() => JSON.parse(localStorage.getItem('updraft.settings.v2')));

/** Routes an OpenAI-compatible endpoint: replies with the given text as an SSE stream. */
export async function routeModel(context, urlGlob, replies, bodies = []) {
  let i = 0;
  await context.route(urlGlob, async (route) => {
    const req = route.request();
    const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': 'POST, OPTIONS' };
    if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    bodies.push({ url: req.url(), body: req.postData() || '', headers: req.headers() });
    const text = replies[Math.min(i++, replies.length - 1)];
    const chunks = [];
    for (let k = 0; k < text.length; k += 11) chunks.push(`data: ${JSON.stringify({ choices: [{ delta: { content: text.slice(k, k + 11) } }] })}\n\n`);
    chunks.push('data: [DONE]\n\n');
    return route.fulfill({ status: 200, headers: { ...cors, 'content-type': 'text/event-stream' }, body: chunks.join('') });
  });
  return bodies;
}

/** The routed model server: a "server on this device", the only kind of custom address that is allowed (I14). */
export const LOCAL_MODEL = 'http://localhost:1234/**';

/** A settings blob that uses the OpenAI-compatible provider at http://localhost:1234 (the first argument is ignored; kept for the old call sites). */
export function customModelSettings(_host, over = {}) {
  return settingsBlob({ provider: 'custom', models: { custom: 'test-model' }, baseUrls: { custom: 'http://localhost:1234/v1' }, consented: { custom: 'localhost:1234' }, ...over });
}
