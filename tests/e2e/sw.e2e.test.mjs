// P1-5: service-worker integrity, update flow, kill switch (I11).
import { test as baseTest, before, after } from 'node:test';

// These build and serve alternative releases from the source tree. In a dist run (UPDRAFT_ROOT) the same ground is covered by dist.e2e.
const test = process.env.UPDRAFT_ROOT ? baseTest.skip : baseTest;
import assert from 'node:assert/strict';
import { mkdtemp, readFile, writeFile, rm, mkdir, copyFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { shipFiles } from '../../scripts/shiplist.mjs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium, startServer, open, run, settingsBlob } from './helpers.mjs';
import { build } from '../../scripts/build.mjs';
import { writeSwManifest, buildManifest } from '../../scripts/integrity.mjs';

const ROOT = fileURLToPath(new URL('../..', import.meta.url));
// A verbatim copy of the source tree: the release the dev server serves, so an alternative release differs only where a test changes it.
const copySource = async (out) => { for (const f of shipFiles(ROOT)) { await mkdir(dirname(join(out, f)), { recursive: true }); await copyFile(join(ROOT, f), join(out, f)); } };
const overrides = {};
let srv;
let browser;
let tmp;
before(async () => { tmp = await mkdtemp(join(tmpdir(), 'updraft-sw-e2e-')); srv = await startServer({ overrides }); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); await rm(tmp, { recursive: true, force: true }); });
const reset = () => { for (const k of Object.keys(overrides)) delete overrides[k]; };

const shellCaches = (page) => page.evaluate(async () => (await caches.keys()).filter((k) => k.startsWith('updraft-shell-')));

async function installed(settings) {
  const o = await open(browser, srv.url, settings ? { settings } : {});
  await o.page.evaluate(() => navigator.serviceWorker.ready);
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1' && !!navigator.serviceWorker.controller);
  return o;
}

test('install, go offline, reload: the app is ready and a demo run works offline', async () => {
  reset();
  const { page, context } = await installed(settingsBlob());
  await context.setOffline(true);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1', null, { timeout: 3000 });
  const r = await run(page, 'search for Jev');
  assert.equal(r.ok, true);
  assert.equal(await page.locator('#dir-result').textContent(), 'Results for Jev');
  await context.close();
});

test('tamper: a modified file fails the install, nothing is cached, and the page still works from the network', async () => {
  reset();
  const src = await readFile(join(ROOT, 'js/markdown.js'), 'utf8');
  const bad = join(tmp, 'markdown.js');
  await writeFile(bad, `${src}\n// tampered\n`);
  overrides['/js/markdown.js'] = bad;
  const { page, context } = await open(browser, srv.url);
  const ready = await Promise.race([page.evaluate(() => navigator.serviceWorker.ready.then(() => 'ready')), new Promise((r) => setTimeout(() => r('timeout'), 5000))]);
  assert.equal(ready, 'timeout', 'the worker never becomes ready');
  assert.deepEqual(await shellCaches(page), []);
  assert.equal(await page.evaluate(() => !!navigator.serviceWorker.controller), false);
  assert.equal(await page.locator('#phone .ph-app').count(), 6, 'the page works from the network');
  reset();
  await context.close();
});

test('update: a new release installs in the background, the notice appears, nothing reloads until Update now', async () => {
  reset();
  const { page, context } = await installed();
  const [oldName] = await shellCaches(page);
  assert.match(oldName, /^updraft-shell-\d+\.\d+\.\d+-[0-9a-f]{12}$/);
  await page.evaluate(() => { window.__marker = 'still here'; });
  // a second release: one changed file and a matching manifest
  const rel = join(tmp, 'release2');
  await copySource(rel);
  await writeFile(join(rel, 'js/markdown.js'), `${await readFile(join(rel, 'js/markdown.js'), 'utf8')}\n// release 2\n`);
  writeSwManifest(rel);
  overrides['/sw.js'] = join(rel, 'sw.js');
  overrides['/js/markdown.js'] = join(rel, 'js/markdown.js');
  assert.notEqual(buildManifest(rel)['js/markdown.js'], buildManifest(ROOT)['js/markdown.js']);
  await page.evaluate(async () => { await (await navigator.serviceWorker.getRegistration()).update(); });
  await page.locator('#update-notice').waitFor({ state: 'visible', timeout: 10000 });
  assert.equal((await page.locator('#update-notice').textContent()).replace(/\s+/g, ' ').trim(), 'A new version of Updraft is ready. Update now');
  assert.equal(await page.getAttribute('#update-notice', 'role'), 'status');
  assert.equal(await page.evaluate(() => window.__marker), 'still here', 'no reload happened');
  assert.equal(await page.evaluate(async () => !!(await navigator.serviceWorker.getRegistration()).waiting), true);
  const during = await shellCaches(page);
  assert.equal(during.length, 2, 'old and new caches side by side while waiting');
  let loads = 0;
  page.on('load', () => { loads++; });
  await page.click('#update-now');
  await page.waitForFunction(async () => (await caches.keys()).filter((k) => k.startsWith('updraft-shell-')).length === 1, null, { timeout: 10000 });
  await page.waitForFunction(() => document.body.dataset.ready === '1' && window.__marker === undefined);
  assert.equal(loads, 1, 'reloaded exactly once');
  const [newName] = await shellCaches(page);
  assert.notEqual(newName, oldName);
  reset();
  await context.close();
});

test('kill switch: the rehearsal worker unregisters itself and empties every cache within 5 s', async () => {
  reset();
  const { page, context } = await installed();
  assert.equal((await shellCaches(page)).length, 1);
  overrides['/sw.js'] = join(ROOT, 'scripts/killswitch/sw.js');
  const t0 = Date.now();
  await page.evaluate(async () => { await (await navigator.serviceWorker.getRegistration()).update(); }).catch(() => {});
  let regs = -1;
  let keys = -1;
  while (Date.now() - t0 < 5000) {
    try {
      [regs, keys] = await page.evaluate(async () => [(await navigator.serviceWorker.getRegistrations()).length, (await caches.keys()).length]);
      if (regs === 0 && keys === 0) break;
    } catch { /* the window was navigated by the worker */ }
    await page.waitForTimeout(100);
  }
  const took = Date.now() - t0;
  console.log(`# kill switch rehearsal: registrations=${regs} caches=${keys} in ${took} ms`);
  assert.equal(regs, 0);
  assert.equal(keys, 0);
  assert.ok(took < 5000);
  reset();
  await context.close();
});

test('runtime writes: after three navigations and a run, the shell cache holds exactly the manifest plus the root', async () => {
  reset();
  const { page, context } = await installed(settingsBlob());
  for (let i = 0; i < 3; i++) {
    await page.reload();
    await page.waitForFunction(() => document.body.dataset.ready === '1');
  }
  await run(page, 'turn on dark mode');
  await page.goto(`${srv.url}.well-known/security.txt`);
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const paths = await page.evaluate(async () => {
    const name = (await caches.keys()).find((k) => k.startsWith('updraft-shell-'));
    const c = await caches.open(name);
    return (await c.keys()).map((r) => new URL(r.url).pathname).sort();
  });
  const expected = ['/', ...Object.keys(buildManifest(ROOT)).map((k) => `/${k}`)].sort();
  assert.deepEqual(paths, expected);
  await context.close();
});

test('a built dist/ installs: the manifest computed from the built files matches what is served', async () => {
  const out = join(tmp, 'dist-check');
  await build({ root: ROOT, out });
  const s2 = await startServer({ root: out });
  try {
    const { page, context } = await open(browser, s2.url);
    await page.evaluate(() => navigator.serviceWorker.ready);
    assert.equal((await shellCaches(page)).length, 1);
    await context.close();
  } finally {
    await s2.close();
  }
});
