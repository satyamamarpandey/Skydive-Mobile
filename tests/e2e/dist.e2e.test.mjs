// P2-13 / P2-14: the release build. Copy mode is always tested; bundle mode needs esbuild (fetched with npx) and skips cleanly
// without it, except in CI where a skip is a failure.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { mkdtemp, readFile, writeFile, rm, readdir, cp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, startServer, open, run, settingsBlob, recommended } from './helpers.mjs';
import { build } from '../../scripts/build.mjs';
import { checkUrl } from '../../scripts/check-headers.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));
const BUDGETS = JSON.parse(await readFile(new URL('../perf/budgets.json', import.meta.url), 'utf8'));
let tmp;
let browser;
before(async () => { tmp = await mkdtemp(join(tmpdir(), 'updraft-dist-')); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await rm(tmp, { recursive: true, force: true }); });

const serveDir = (dir) => startServer({ root: dir });

test('copy mode: ready, zero CSP violations, a demo task, a permission block, offline reload', async () => {
  const dist = join(tmp, 'copy');
  await build({ root: ROOT, out: dist });
  const s = await serveDir(dist);
  try {
    const { page, context, errors } = await open(browser, s.url, { settings: settingsBlob({ permissions: recommended() }) });
    assert.deepEqual(await page.evaluate(() => window.__csp), [], 'zero CSP violations with the import map');
    assert.equal(await page.evaluate(() => !!document.querySelector('script[type=importmap]')), true);
    const r = await run(page, 'search for Jev');
    assert.equal(r.ok, true);
    assert.equal(await page.locator('#dir-result').textContent(), 'Results for Jev');
    const blocked = await run(page, 'call Mei');
    assert.equal(blocked.blocked.cap, 'call');
    // Offline reload from the service worker's cache (its manifest was regenerated for the built index.html).
    await page.evaluate(() => navigator.serviceWorker.ready);
    await page.reload();
    await page.waitForFunction(() => !!navigator.serviceWorker.controller);
    await context.setOffline(true);
    await page.reload();
    await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 5000 });
    assert.equal((await run(page, 'search for Jev')).ok, true);
    assert.deepEqual(await page.evaluate(() => window.__csp), []);
    assert.deepEqual(errors.filter((e) => !/Failed to load resource|net::ERR/.test(e)), []);
    await context.close();
    // The headers the dist server sends are the generated _headers, and they pass the header check.
    assert.deepEqual(await checkUrl(s.url), []);
    const res = await fetch(s.url);
    assert.match(res.headers.get('content-security-policy'), /script-src 'self' 'sha256-[A-Za-z0-9+/=]+'/);
  } finally {
    await s.close();
  }
});

test('P2-13: one changed script after the build (service worker not installed yet): the page does not become ready and the console reports an integrity error', async () => {
  const dist = join(tmp, 'tampered');
  await build({ root: ROOT, out: dist });
  const victim = join(dist, 'js/agent.js');
  await writeFile(victim, `${await readFile(victim, 'utf8')}\n// tampered after the build\n`);
  const s = await serveDir(dist);
  try {
    const context = await browser.newContext();
    const page = await context.newPage();
    const messages = [];
    page.on('console', (m) => messages.push(m.text()));
    page.on('pageerror', (e) => messages.push(e.message));
    page.on('requestfailed', (r) => messages.push(`requestfailed ${r.url()} ${r.failure()?.errorText}`));
    await page.goto(s.url);
    await page.waitForTimeout(2500);
    assert.equal(await page.evaluate(() => document.body.dataset.ready || null), null, 'the app did not start');
    const joined = messages.join('\n');
    assert.match(joined, /integrity|digest/i, `an integrity error is reported (if this fails the installed Chromium ignored import-map integrity): ${joined.slice(0, 400)}`);
    assert.equal(await page.evaluate(() => navigator.serviceWorker.controller === null), true);
    await context.close();
  } finally {
    await s.close();
  }
});

test('P2-13: the untouched build loads every script with its import-map hash (a loaded script equals its listed hash)', async () => {
  const dist = join(tmp, 'check');
  const r = await build({ root: ROOT, out: dist });
  const s = await serveDir(dist);
  try {
    const { page, context } = await open(browser, s.url);
    const map = await page.evaluate(() => JSON.parse(document.querySelector('script[type=importmap]').textContent).integrity);
    const js = (await readdir(join(dist, 'js'), { recursive: true })).filter((f) => f.endsWith('.js'));
    assert.deepEqual(Object.keys(map).sort(), js.map((f) => `./js/${f}`).sort());
    assert.ok(r.release.digest.length === 64);
    await context.close();
  } finally {
    await s.close();
  }
});

const runBuild = (out) => new Promise((resolveP) => {
  const p = spawn(process.execPath, [join(ROOT, 'scripts/build.mjs'), out, '--bundle'], { cwd: ROOT, stdio: ['ignore', 'pipe', 'pipe'] });
  let stderr = '';
  p.stderr.on('data', (d) => { stderr += d; });
  p.on('close', (code) => resolveP({ code, stderr }));
});

test('bundle mode: builds, loads fast with at most 8 same-origin requests, and the whole e2e suite passes against it', async (t) => {
  const dist = join(tmp, 'bundle');
  const b = await runBuild(dist);
  if (b.code === 3) {
    const msg = 'esbuild could not be fetched: bundled dist was NOT tested';
    if (process.env.CI === 'true') assert.fail(`${msg} (${b.stderr.trim()})`);
    t.skip(msg);
    return;
  }
  assert.equal(b.code, 0, b.stderr);
  const rel = JSON.parse(await readFile(join(dist, 'release.json'), 'utf8'));
  assert.equal(rel.bundle, true);
  const files = await readdir(join(dist, 'js'));
  assert.ok(files.includes('app.js') && files.some((f) => /^c-.+\.js$/.test(f)));
  assert.equal(files.includes('agent.js'), false, 'the modules are bundled');

  // Cold load: request count and the data-ready budget.
  const s = await serveDir(dist);
  try {
    const context = await browser.newContext({ viewport: { width: 412, height: 915 } });
    const page = await context.newPage();
    const requests = [];
    page.on('request', (r) => { if (r.url().startsWith(s.url)) requests.push(r.url()); });
    await page.addInitScript((seed) => { window.__csp = []; document.addEventListener('securitypolicyviolation', (e) => window.__csp.push(e.violatedDirective)); localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)); }, settingsBlob());
    const t0 = Date.now();
    await page.goto(s.url);
    await page.waitForFunction(() => document.body.dataset.ready === '1');
    const ms = Date.now() - t0;
    await page.waitForTimeout(300);
    console.log(`# bundle cold: ${requests.length} requests, ready in ${ms} ms`);
    assert.ok(requests.length <= BUDGETS.bundle.coldRequests, `${requests.length} requests > ${BUDGETS.bundle.coldRequests}: ${requests.map((u) => u.slice(s.url.length)).join(', ')}`);
    assert.ok(ms <= BUDGETS.bundle.coldReadyMs, `${ms} ms > ${BUDGETS.bundle.coldReadyMs}`);
    assert.deepEqual(await page.evaluate(() => window.__csp), []);
    assert.equal(await page.evaluate(() => typeof window.updraft.run), 'function', 'window.updraft survives bundling');
    assert.equal(await page.evaluate(() => typeof window.updraft.lib.gate), 'function');
    await context.close();
  } finally {
    await s.close();
  }

  // The whole e2e suite, against the bundle.
  const all = (await readdir(join(ROOT, 'tests/e2e'))).filter((f) => f.endsWith('.e2e.test.mjs') && f !== 'dist.e2e.test.mjs').map((f) => join('tests/e2e', f));
  const env = { ...process.env, UPDRAFT_ROOT: resolve(dist) };
  delete env.NODE_TEST_CONTEXT; // a nested `node --test` must be a runner of its own, not a child of this one
  const res = spawnSync(process.execPath, ['--test', '--test-concurrency=1', ...all], { cwd: ROOT, env, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, timeout: 1_500_000 });
  const tail = `${res.stdout}`.split('\n').filter((l) => /^(not ok|# (tests|pass|fail|skipped))/.test(l)).join('\n');
  console.log('# bundle e2e:', tail.split('\n').slice(-6).join(' | '));
  assert.equal(res.status, 0, `the e2e suite failed against the bundle:\n${tail}\n${`${res.stderr}`.slice(-500)}`);
});
