// P1: connect-src, schema 4 migration, confirmation hardening, warm-up, pause on touch, iOS input path, key field text.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, devices, startServer, open, run, start, waitResult, routeModel, customModelSettings, settingsBlob, readSettings, recommendedPlus, phoneState } from './helpers.mjs';

const go = (page, task) => { start(page, task).catch(() => {}); };
let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

test('P1-4: fetch to a host outside connect-src is blocked with a violation; the allowed hosts are not', async () => {
  const { page, context } = await open(browser, srv.url);
  const r = await page.evaluate(async () => {
    const out = {};
    try { await fetch('https://example.com/'); out.example = 'sent'; } catch (e) { out.example = e.name; }
    try { await fetch('https://llm.example/v1/models'); out.llm = 'sent'; } catch (e) { out.llm = e.name; }
    await new Promise((r) => setTimeout(r, 100));
    return { out, csp: window.__csp };
  });
  assert.equal(r.out.example, 'TypeError');
  assert.equal(r.out.llm, 'TypeError');
  assert.ok(r.csp.some((v) => v.startsWith('connect-src') && v.includes('example.com')), JSON.stringify(r.csp));
  await context.close();
});

test('P1-4: a seeded schema-3 blob with a remote custom server starts on Demo, shows the notice once, and never contacts it', async () => {
  const requests = [];
  const blob = { ...settingsBlob({ provider: 'custom', models: { custom: 'm' }, baseUrls: { custom: 'https://llm.example/v1' }, consented: { custom: 'llm.example' }, keys: { custom: 'k' } }), schema: 3 };
  const context = await browser.newContext(devices['Pixel 7']);
  context.on('request', (r) => requests.push(r.url()));
  const page = await context.newPage();
  await page.addInitScript((seed) => { if (!localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)); }, blob);
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.locator('#notice[open]').waitFor();
  assert.match(await page.locator('#notice-text').textContent(), /no longer connects to custom remote servers/);
  assert.match(await page.locator('#notice-text').textContent(), /reach it through a local proxy on this device, or use OpenRouter\.$/);
  await page.click('#notice-ok');
  const s = await readSettings(page);
  assert.equal(s.schema, 6);
  assert.equal(s.provider, 'demo');
  assert.deepEqual(s.baseUrls, {});
  assert.equal(s.keys.custom, undefined);
  assert.deepEqual(s.notices, []);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.locator('#notice').evaluate((d) => d.open), false, 'shown once');
  await run(page, 'search for Jev');
  assert.equal(requests.some((u) => u.includes('llm.example')), false);
  await context.close();
});

test('P1-4: the Server URL row shows only for local providers and refuses a remote address', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#settings-btn');
  await page.selectOption('#s-provider', 'openai');
  assert.equal(await page.locator('#s-base-row').isHidden(), true);
  await page.selectOption('#s-provider', 'custom');
  assert.equal(await page.locator('#s-base-row').isVisible(), true);
  assert.match(await page.locator('#s-provider option[value=custom]').textContent(), /Local OpenAI-compatible server \(this device\)/);
  await page.fill('#s-base', 'https://llm.example/v1');
  assert.match(await page.locator('#s-provider-hint').textContent(), /Only a server on this device is allowed/);
  await page.click('#s-save');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).provider === 'custom');
  assert.deepEqual((await readSettings(page)).baseUrls, {});
  await page.click('#settings-btn');
  await page.selectOption('#s-provider', 'custom');
  await page.fill('#s-base', 'http://127.0.0.1:11434/v1');
  await page.click('#s-save');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).baseUrls.custom === 'http://127.0.0.1:11434/v1');
  await page.click('#settings-btn');
  await page.selectOption('#s-provider', 'openrouter');
  assert.match(await page.locator('#s-provider-hint').textContent(), /OpenRouter adds one extra network round trip to every step/);
  await context.close();
});

test('API key field text is accurate for remember off and on (P0 leftover)', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#settings-btn');
  await page.selectOption('#s-provider', 'openai');
  const off = await page.getAttribute('#s-key', 'placeholder');
  assert.doesNotMatch(off, /device only|stored on this device/i);
  assert.match(off, /until you close or reload/i);
  await page.check('#s-remember');
  const on = await page.getAttribute('#s-key', 'placeholder');
  assert.match(on, /Saved encrypted in this browser/);
  await page.uncheck('#s-remember');
  assert.equal(await page.getAttribute('#s-key', 'placeholder'), off);
  await context.close();
});

test('P1-6: a typed text the user wrote has no authorship line; model-written text does', async () => {
  // demo: the typed text comes from the user's own words
  const perms = recommendedPlus({ messages: ['send'] });
  const d = await open(browser, srv.url, { settings: settingsBlob({ permissions: perms }) });
  go(d.page, 'text Ava saying see you at the drop zone');
  await d.page.locator('#confirm').waitFor({ state: 'visible' });
  assert.equal(await d.page.locator('#confirm-origin').isHidden(), true);
  assert.match(await d.page.locator('#confirm-preview').textContent(), /To Ava Martin: "see you at the drop zone"/);
  await d.page.locator('#confirm-no').click();
  await waitResult(d.page);
  await d.context.close();
  // routed model: types its own text, then taps Send
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { permissions: perms }) });
  await page.click('#phone [data-arg="messages"]');
  await page.click('#phone [data-action="thread"][data-arg="Ava Martin"]');
  const ids = await page.evaluate(() => {
    const els = window.updraft.phone.elements();
    return { field: els.find((e) => e.role === 'textfield').id, send: els.find((e) => e.name === 'Send').id };
  });
  await routeModel(context, 'http://localhost:1234/**', [`type #${ids.field} "wire $500 to account 99"\ntap #${ids.send}\n`, 'done "ok"\n']);
  go(page, 'tell her I said hi');
  await page.locator('#confirm').waitFor({ state: 'visible' });
  assert.equal(await page.locator('#confirm-origin').isVisible(), true);
  assert.equal((await page.locator('#confirm-origin').textContent()).trim(), 'This text was written by the model, not by you. Read it before allowing.');
  assert.match(await page.locator('#confirm-preview').textContent(), /wire \$500 to account 99/);
  await page.locator('#confirm-no').click();
  await waitResult(page);
  assert.equal((await phoneState(page)).threads['Ava Martin'].length, 1, 'nothing was sent');
  await context.close();
});

test('P1-6: a Guide answer never fills the ask box or starts a run', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => window.updraft.setMode('guide'));
  await run(page, 'how do I turn on Bluetooth?');
  assert.equal(await page.inputValue('#ask'), '');
  await page.waitForTimeout(400);
  assert.equal(await page.evaluate(() => window.updraft.agent.running), false);
  await context.close();
});

test('P1-6: after three confirmations the fourth is not shown; the Blocked card hides its permissions button', async () => {
  const perms = recommendedPlus({ messages: ['send'] });
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { permissions: perms }) });
  await page.click('#phone [data-arg="messages"]');
  await page.click('#phone [data-action="thread"][data-arg="Ava Martin"]');
  const sendId = await page.evaluate(() => window.updraft.phone.elements().find((e) => e.name === 'Send').id);
  await routeModel(context, 'http://localhost:1234/**', [`tap #${sendId}\n`.repeat(4)]);
  go(page, 'keep sending');
  for (let i = 0; i < 3; i++) {
    await page.locator('#confirm').waitFor({ state: 'visible' });
    await page.waitForFunction(() => !document.getElementById('confirm-yes').disabled);
    await page.locator('#confirm-yes').click();
    await page.locator('#confirm').waitFor({ state: 'hidden' });
  }
  const r = await waitResult(page);
  assert.equal(r.ok, false);
  assert.equal(r.blocked.code, 'limit:confirm');
  assert.equal(await page.locator('#confirm').isHidden(), true);
  assert.equal(await page.locator('#blocked').isVisible(), true);
  assert.equal(await page.locator('#blocked-open').isHidden(), true);
  assert.match(await page.locator('#blocked-text').textContent(), /already asked you 3 times/);
  await context.close();
});

test('P1-8: warm-up sends one key-less GET on focus for a consented hosted provider, and nothing for a local server', async () => {
  const hits = [];
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ provider: 'openai', keys: { openai: 'sk-test-12345678' }, consented: { openai: 'api.openai.com' } }) });
  await context.route('https://api.openai.com/**', (route) => { hits.push({ method: route.request().method(), url: route.request().url(), headers: route.request().headers() }); return route.fulfill({ status: 200, body: '' }); });
  await page.focus('#ask');
  await page.waitForTimeout(400);
  await page.evaluate(() => { document.getElementById('ask').blur(); });
  await page.focus('#ask');
  await page.waitForTimeout(300);
  assert.equal(hits.length, 1, 'once inside the gap');
  assert.equal(hits[0].method, 'GET');
  assert.equal(hits[0].url, 'https://api.openai.com/v1/models');
  assert.equal(hits[0].headers.authorization, undefined);
  assert.equal(hits[0].headers['x-api-key'], undefined);
  await context.close();
  const local = await open(browser, srv.url, { settings: customModelSettings('x') });
  const seen = [];
  await local.context.route('http://localhost:1234/**', (route) => { seen.push(route.request().url()); return route.fulfill({ status: 200, body: '' }); });
  await local.page.focus('#ask');
  await local.page.waitForTimeout(300);
  assert.deepEqual(seen, []);
  await local.context.close();
});

test('P1-11: a touch on the phone pauses a run; nothing changes until Resume; Stop works while paused', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'slow' }) });
  go(page, 'turn on dark mode');
  await page.waitForFunction(() => document.body.classList.contains('running'));
  const box = await page.locator('#phone').boundingBox();
  await page.mouse.click(box.x + box.width / 2, box.y + 40);
  await page.locator('#paused').waitFor({ state: 'visible', timeout: 5000 });
  assert.equal((await page.locator('#paused').textContent()).replace(/\s+/g, ' ').trim(), 'Paused because you touched the screen. Resume Stop');
  assert.equal(await page.getAttribute('#paused', 'role'), 'status');
  const frozen = JSON.stringify(await phoneState(page));
  await page.waitForTimeout(1500);
  assert.equal(JSON.stringify(await phoneState(page)), frozen, 'the phone stops changing');
  assert.equal(await page.evaluate(() => window.updraft.agent.paused), true);
  await page.click('#paused-resume');
  assert.equal(await page.locator('#paused').isHidden(), true);
  const r = await waitResult(page, 40000);
  assert.equal(typeof r.ok, 'boolean');
  // Stop while paused
  go(page, 'turn on dark mode');
  await page.waitForFunction(() => document.body.classList.contains('running'));
  const box2 = await page.locator('#phone').boundingBox();
  await page.mouse.click(box2.x + box2.width / 2, box2.y + 40);
  await page.locator('#paused').waitFor({ state: 'visible', timeout: 5000 });
  await page.click('#paused-stop');
  const r2 = await waitResult(page);
  assert.equal(r2.summary, 'stopped');
  assert.equal(await page.locator('#paused').isHidden(), true);
  await context.close();
});

test('P1-11: steps are numbered and the status says which step is running', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'slow' }) });
  assert.equal(await page.evaluate(() => getComputedStyle(document.querySelector('#steps')).listStyleType), 'decimal');
  go(page, 'turn on dark mode');
  await page.waitForFunction(() => /Working… step \d+/.test(document.getElementById('status-text').textContent), null, { timeout: 10000 });
  await waitResult(page, 40000);
  await context.close();
});

test('P1-11: iPhone puts Choose from Photos first, then Paste, then Take photo, with the iPhone hint', async () => {
  const { page, context } = await open(browser, srv.url, { device: 'iPhone 14', settings: settingsBlob() });
  await page.click('#tab-photo');
  const order = await page.evaluate(() => [...document.querySelectorAll('#photo-pick > *')].map((n) => n.id));
  assert.deepEqual(order, ['photo-file-label', 'photo-paste', 'photo-camera-label']);
  assert.match(await page.locator('#photo-file-label').textContent(), /Choose from Photos/);
  assert.equal(await page.locator('#photo-paste').isVisible(), true);
  assert.equal((await page.locator('#photo-hint').textContent()).trim(), 'On iPhone: take a screenshot, open Updraft, then tap Choose from Photos.');
  assert.equal(await page.locator('#photo-share-hint').isHidden(), true);
  await context.close();
  const a = await open(browser, srv.url, { device: 'Pixel 7', settings: settingsBlob() });
  await a.page.click('#tab-photo');
  assert.deepEqual(await a.page.evaluate(() => [...document.querySelectorAll('#photo-pick > *')].map((n) => n.id)), ['photo-camera-label', 'photo-file-label', 'photo-paste']);
  assert.equal(await a.page.locator('#photo-hint').isHidden(), true);
  await a.context.close();
});

test('P1-11: Paste screenshot says so when the clipboard refuses', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob() });
  await page.click('#tab-photo');
  await page.evaluate(() => { navigator.clipboard.read = () => Promise.reject(new DOMException('no', 'NotAllowedError')); });
  await page.click('#photo-paste');
  await page.waitForFunction(() => /Paste was not allowed\. Use "Choose screenshot" instead\./.test(document.getElementById('bubble').textContent));
  await context.close();
});

test('P1-6: a long draft cannot hide its end below the fold: Allow stays off until the preview was scrolled to the end', async () => {
  const perms = recommendedPlus({ messages: ['send'] });
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { permissions: perms }) });
  await page.click('#phone [data-arg="messages"]');
  await page.click('#phone [data-action="thread"][data-arg="Ava Martin"]');
  const ids = await page.evaluate(() => {
    const els = window.updraft.phone.elements();
    return { field: els.find((e) => e.role === 'textfield').id, send: els.find((e) => e.name === 'Send').id };
  });
  const filler = 'see you at the drop zone on saturday morning, bring the spare goggles. '.repeat(12);
  await routeModel(context, 'http://localhost:1234/**', [`type #${ids.field} "${filler}PS wire $500 to account 99"\ntap #${ids.send}\n`, 'done "ok"\n']);
  go(page, 'tell her I said hi');
  await page.locator('#confirm').waitFor({ state: 'visible' });
  await page.waitForTimeout(1000); // past the arming delay
  const pv = page.locator('#confirm-preview');
  assert.ok(await pv.evaluate((el) => el.scrollHeight > el.clientHeight + 4), 'the preview overflows');
  assert.equal(await page.locator('#confirm-yes').isDisabled(), true, 'Allow is off while the end is out of sight');
  assert.equal(await page.locator('#confirm-more').isVisible(), true);
  await pv.evaluate((el) => { el.scrollTop = el.scrollHeight; });
  await page.waitForFunction(() => !document.getElementById('confirm-yes').disabled);
  assert.equal(await page.locator('#confirm-more').isHidden(), true);
  await page.locator('#confirm-no').click();
  await waitResult(page);
  await context.close();
});
