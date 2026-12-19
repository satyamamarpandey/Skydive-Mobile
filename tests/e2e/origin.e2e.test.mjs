import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, readSettings, settingsBlob } from './helpers.mjs';

let srv;
let browser;
before(async () => {
  srv = await startServer();
  browser = await chromium.launch({ args: ['--host-resolver-rules=MAP demo.github.io 127.0.0.1, MAP plain.example 127.0.0.1'] });
});
after(async () => { await browser?.close(); await srv?.close(); });

const OPEN_PLAIN = 'This page is not using a secure connection. Do not enter an API key here.';

test('plain http on a shared host: banner, remember switch disabled, keys removed from disk', async () => {
  const seed = settingsBlob({ provider: 'openai', rememberKeys: true, keys: { openai: 'sk-seeded-key-0123456789' } });
  const { page, context, errors } = await open(browser, `http://demo.github.io:${srv.port}/`, { settings: seed });
  assert.equal(await page.locator('#origin-warning').isVisible(), true);
  assert.equal(await page.locator('#origin-text').textContent(), OPEN_PLAIN);
  assert.equal(await page.getAttribute('#origin-warning', 'role'), 'alert');
  assert.equal(await page.locator('#origin-hide').isHidden(), true, 'an insecure page cannot hide the banner');
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-remember').isDisabled(), true);
  assert.equal(await page.locator('#s-remember').isChecked(), false);
  await page.click('#s-save');
  const disk = await page.evaluate(() => localStorage.getItem('updraft.settings.v2'));
  assert.doesNotMatch(disk, /sk-seeded/);
  assert.deepEqual((await readSettings(page)).keys, {});
  assert.equal((await readSettings(page)).rememberKeys, false);
  // Chrome logs that COOP is ignored on an untrustworthy origin; that is expected here.
  assert.deepEqual(errors.filter((e) => !/Cross-Origin-Opener-Policy/.test(e)), []);
  await context.close();
});

test('typing a key on a risky origin never writes it, even after Done', async () => {
  const { page, context } = await open(browser, `http://plain.example:${srv.port}/`);
  await page.click('#settings-btn');
  await page.selectOption('#s-provider', 'openai');
  await page.fill('#s-key', 'sk-typed-key-0123456789');
  await page.click('#s-save');
  assert.doesNotMatch(await page.evaluate(() => localStorage.getItem('updraft.settings.v2')), /sk-typed/);
  await context.close();
});

test('loopback address: no banner, remember switch usable', async () => {
  const { page, context } = await open(browser, srv.url);
  assert.equal(await page.locator('#origin-warning').isHidden(), true);
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-remember').isDisabled(), false);
  await context.close();
});
