import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, readSettings, settingsBlob, routeModel, customModelSettings, run } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const KEY = 'sk-test-key-abcdef123456';

test('key with the switch off: not on disk, still sent with a provider call, gone after reload', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('m.test') });
  const bodies = [];
  await routeModel(context, 'http://localhost:1234/**', ['say "hi"\ndone "ok"\n'], bodies);
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-remember').isChecked(), false);
  assert.match(await page.locator('#s-remember-hint').textContent(), /kept until you close or reload/);
  await page.fill('#s-key', KEY);
  await page.click('#s-save');
  await page.waitForFunction(() => !document.getElementById('settings').open);
  await page.waitForTimeout(200); // the dialog's close handler reads the fields a tick after it closes
  assert.deepEqual((await readSettings(page)).keys, {});
  await run(page, 'say hi');
  assert.ok(bodies.length >= 1);
  assert.equal(bodies[0].headers.authorization, `Bearer ${KEY}`);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), '');
  await context.close();
});

test('key with the switch on: saved, survives reload; turning it off removes it at once', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('m.test') });
  await page.click('#settings-btn');
  await page.fill('#s-key', KEY);
  await page.check('#s-remember');
  assert.match(await page.locator('#s-remember-hint').textContent(), /Saved encrypted in this browser/);
  assert.match(await page.locator('#s-remember-hint').textContent(), /does not protect against a harmful script or extension/);
  await page.waitForFunction(() => !!JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  const blob = JSON.stringify(await page.evaluate(() => localStorage.getItem('updraft.settings.v2')));
  assert.deepEqual((await readSettings(page)).keys, {});
  assert.equal(blob.includes(KEY), false, 'the raw key appears nowhere in localStorage');
  await page.click('#s-save');
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), KEY, 'the vault opened the key again');
  await page.uncheck('#s-remember');
  await page.waitForFunction(() => !JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  assert.deepEqual((await readSettings(page)).keys, {});
  assert.equal((await readSettings(page)).rememberKeys, false);
  await context.close();
});

test('"Forget keys" also turns remember off', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('m.test', { rememberKeys: true, keys: { custom: KEY } }) });
  await page.click('#settings-btn');
  await page.click('#s-forget');
  const s = await readSettings(page);
  assert.deepEqual(s.keys, {});
  assert.equal(s.rememberKeys, false);
  assert.equal(await page.locator('#s-remember').isChecked(), false);
  await context.close();
});

test('a schema-2 blob with a key starts, migrates, keeps the key and shows the notice once', async () => {
  const old = { ...settingsBlob({ provider: 'openai', models: {}, keys: { openai: KEY } }), schema: 2 };
  delete old.rememberKeys;
  delete old.notices;
  const { page, context, errors } = await open(browser, srv.url, { settings: old });
  const s = await readSettings(page);
  assert.equal(s.schema, 6);
  assert.equal(s.rememberKeys, true);
  await page.waitForFunction(() => !!JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  const s2 = await readSettings(page);
  assert.deepEqual(s2.keys, {}, 'the plaintext key is gone from disk in the same write that sealed it');
  assert.equal(JSON.stringify(s2).includes(KEY), false);
  assert.deepEqual(s.notices, []);
  assert.equal(await page.locator('#bubble').textContent(), 'Your API key is saved on this device, as before. You can change that in Settings.');
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.locator('#bubble').isHidden(), true, 'the notice is shown once');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), KEY, 'the key survives the migration');
  assert.deepEqual(errors, []);
  await context.close();
});

test('key tips: five items for providers that need a key; hidden for Demo and Ollama', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ provider: 'openai' }) });
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-key-tips').isVisible(), true);
  assert.equal(await page.locator('#s-key-tips summary').textContent(), 'Keep your key safe (5 tips)');
  assert.equal(await page.locator('#s-key-tips').evaluate((d) => d.open), false);
  assert.equal(await page.locator('#s-key-tips li').count(), 5);
  const items = await page.locator('#s-key-tips li').allTextContents();
  assert.equal(items[0], 'Create a key only for Updraft. Do not reuse one from another app.');
  assert.match(items[4], /"Forget keys" here only clears this browser/);
  const link = page.locator('#s-key-hint a');
  assert.equal(await link.getAttribute('rel'), 'noopener noreferrer');
  for (const p of ['demo', 'ollama']) {
    await page.selectOption('#s-provider', p);
    assert.equal(await page.locator('#s-key-tips').isHidden(), true, p);
  }
  await page.selectOption('#s-provider', 'anthropic');
  assert.equal(await page.locator('#s-key-tips').isVisible(), true);
  await context.close();
});

test('an error that echoes the key shows it redacted', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('m.test', { keys: { custom: KEY } }) });
  await context.route('http://localhost:1234/**', async (route) => {
    const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' };
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    return route.fulfill({ status: 401, headers: { ...cors, 'content-type': 'application/json' }, body: JSON.stringify({ error: { message: `Incorrect key ${KEY}` } }) });
  });
  const r = await run(page, 'do a thing');
  assert.equal(r.ok, false);
  assert.doesNotMatch(r.summary, /abcdef123456/);
  assert.doesNotMatch(await page.locator('#steps').textContent(), /abcdef123456/);
  assert.match(r.summary, /redacted/);
  await context.close();
});

test('two tabs: turning remember off in one stops the other writing the key back to disk', async () => {
  const seed = customModelSettings('m.test', { rememberKeys: true, keys: { custom: KEY } });
  const { page: a, context } = await open(browser, srv.url, { settings: seed });
  const b = await context.newPage();
  await b.goto(srv.url);
  await b.waitForFunction(() => document.body.dataset.ready === '1');
  await a.click('#settings-btn');
  await a.uncheck('#s-remember');
  assert.deepEqual((await readSettings(a)).keys, {});
  await b.waitForTimeout(200); // the storage event reaches the other tab
  await b.click('#settings-btn');
  assert.equal(await b.locator('#s-remember').isChecked(), false);
  await b.click('#s-save');
  await b.waitForFunction(() => !document.getElementById('settings').open);
  await b.waitForTimeout(200);
  const s = await readSettings(b);
  assert.deepEqual(s.keys, {});
  assert.equal(s.rememberKeys, false);
  await context.close();
});
