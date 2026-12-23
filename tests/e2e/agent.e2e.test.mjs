import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, start, waitResult, lastResult, phoneState, readSettings, routeModel, customModelSettings, settingsBlob, recommended, addRealApp } from './helpers.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const ask = async (page, text) => {
  await page.fill('#ask', text);
  await page.press('#ask', 'Enter');
};

test('demo tasks: notes, toggles, weather, call (refused without the capability) and chips', async () => {
  const { page, context } = await open(browser, srv.url);
  let r = await run(page, 'turn on dark mode');
  assert.equal(r.ok, true);
  assert.equal((await phoneState(page)).toggles.dark, true);
  assert.equal(await page.locator('#phone.dark').count(), 1);
  r = await run(page, 'note pack the chalk');
  assert.equal(r.ok, true);
  assert.ok((await phoneState(page)).notes.some((n) => n.text === 'pack the chalk'));
  r = await run(page, 'weather in Paris');
  assert.equal(r.ok, true);
  assert.match(await page.locator('#phone .ph-weather').textContent(), /Paris/);
  r = await run(page, 'call Mei');
  assert.equal(r.blocked.cap, 'call');
  assert.equal((await phoneState(page)).calls, 0);
  await context.close();
});

test('Guide mode never changes the phone, even when the model tries to act', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => window.updraft.setMode('guide'));
  const before = await phoneState(page);
  let r = await run(page, 'how do I turn on Bluetooth?');
  assert.equal(r.ok, true);
  assert.deepEqual(await phoneState(page), before);
  assert.equal(await page.locator('#answer').isVisible(), true);
  // a model that ignores the mode: every acting command is refused in code
  await page.evaluate(() => {
    window.updraft.agent.config = () => ({ provider: 'custom', model: 'm', key: '', baseUrl: 'https://llm.test/v1', language: '' });
    window.updraft.agent.streamImpl = async function* () { yield 'open "Notes"\ntap #1\ntype "x"\npress home\n'; };
  });
  r = await run(page, 'open notes');
  assert.equal(r.ok, false);
  assert.deepEqual(await phoneState(page), before);
  assert.match(await page.locator('#steps').textContent(), /Guide mode shows and never acts/);
  await context.close();
});

test('Dry-run plans steps and never changes the phone', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => window.updraft.setMode('dry-run'));
  const before = await phoneState(page);
  const r = await run(page, 'turn on dark mode');
  assert.match(r.summary, /dry run/);
  assert.deepEqual(await phoneState(page), before);
  assert.ok((await page.locator('#steps .step.planned').count()) >= 1);
  await context.close();
});

test('an instant command ("scroll down") runs with no model and scrolls the list', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#phone [data-arg="settings"]');
  assert.equal(await page.evaluate(() => document.querySelector('#phone .ph-scroll').scrollTop), 0);
  const r = await run(page, 'scroll down');
  assert.equal(r.instant, true);
  assert.equal(r.ok, true);
  assert.ok((await page.evaluate(() => document.querySelector('#phone .ph-scroll').scrollTop)) > 0);
  await context.close();
});

test('screenshot: upload, declare the app, Guide draws shapes and an answer card', async () => {
  const perms = addRealApp(recommended(), 'WhatsApp', 'whatsapp');
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: perms }) });
  await page.click('#tab-photo');
  await page.setInputFiles('#photo-file', 'icons/icon-512.png');
  await page.locator('#photo-frame').waitFor({ state: 'visible' });
  assert.equal(await page.inputValue('#photo-app'), 'whatsapp', 'exactly one real app is on, so it is preselected');
  const r = await run(page, 'Where is the search button?');
  assert.equal(r.ok, true);
  const kinds = await page.locator('#overlay-photo .drawn').evaluateAll((els) => els.map((e) => e.getAttribute('class')));
  assert.ok(kinds.some((k) => /box/.test(k)) && kinds.some((k) => /arrow/.test(k)) && kinds.some((k) => /step/.test(k)), kinds.join('|'));
  assert.match(await page.locator('#answer-body h3').textContent(), /Demo guide/);
  // a new image needs a new declaration when two apps are on
  const more = await open(browser, srv.url, { settings: settingsBlob({ permissions: addRealApp(perms, 'Gmail', 'gmail') }) });
  await more.page.click('#tab-photo');
  await more.page.setInputFiles('#photo-file', 'icons/icon-512.png');
  await more.page.locator('#photo-frame').waitFor({ state: 'visible' });
  assert.equal(await more.page.inputValue('#photo-app'), '');
  await more.context.close();
  await context.close();
});

test('screenshots over 25 MB are refused before decoding', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#tab-photo');
  await page.setInputFiles('#photo-file', { name: 'big.png', mimeType: 'image/png', buffer: Buffer.alloc(26 * 1024 * 1024) });
  await page.waitForFunction(() => /larger than 25 MB/.test(document.getElementById('bubble').textContent));
  assert.equal(await page.locator('#photo-frame').isHidden(), true);
  await context.close();
});

test('a mocked OpenAI provider drives the agent, after the consent dialog names the host', async () => {
  const bodies = [];
  const settings = settingsBlob({ provider: 'openai', keys: { openai: 'sk-test' }, permissions: recommended() });
  const { page, context } = await open(browser, srv.url, { settings });
  await routeModel(context, 'https://api.openai.com/**', ['open "Notes"\n', 'say "opened notes for you"\ndone "ok"\n'], bodies);
  await ask(page, 'open my notes and tell me');
  await page.locator('#consent[open]').waitFor();
  assert.match(await page.locator('#consent-text').textContent(), /api\.openai\.com/);
  await page.getByRole('button', { name: 'I understand, continue' }).click();
  const r = await waitResult(page);
  assert.equal(r.ok, true);
  assert.equal(await page.evaluate(() => window.updraft.phone.currentApp()), 'notes');
  assert.equal(bodies.length, 2);
  assert.equal(bodies[0].headers.authorization, 'Bearer sk-test');
  const first = JSON.parse(bodies[0].body);
  assert.equal(first.stream, true);
  assert.match(first.messages[0].content, /enforced by the app/);
  assert.match(first.messages[1].content, /Apps you may use: .*Notes/);
  assert.match(JSON.parse(bodies[1].body).messages[1].content, /earlier screen omitted/);
  assert.match(await page.locator('#bubble').textContent(), /opened notes for you/);
  assert.equal((await readSettings(page)).consented.openai, 'api.openai.com');
  // the second task does not ask again
  await page.evaluate(() => { delete document.body.dataset.lastResult; });
  await ask(page, 'again please');
  await waitResult(page);
  assert.equal(await page.locator('#consent').evaluate((d) => d.open), false);
  await context.close();
});

test('consent is bound to the host: a new server URL asks again, and Esc sends nothing (S2)', async () => {
  const bodies = [];
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ provider: 'custom', models: { custom: 'm' }, baseUrls: { custom: 'http://localhost:1234/v1' }, consented: {} }) });
  await routeModel(context, 'http://localhost:1234/**', ['done "ok"\n'], bodies);
  await routeModel(context, 'http://127.0.0.1:1235/**', ['done "ok"\n'], bodies);
  await ask(page, 'hello');
  await page.locator('#consent[open]').waitFor();
  assert.match(await page.locator('#consent-text').textContent(), /localhost:1234/);
  await page.getByRole('button', { name: 'I understand, continue' }).click();
  await waitResult(page);
  assert.equal(bodies.length, 1);
  assert.equal((await readSettings(page)).consented.custom, 'localhost:1234');
  // point the provider at host B
  await page.click('#settings-btn');
  await page.fill('#s-base', 'http://127.0.0.1:1235/v1');
  await page.click('#s-save');
  await page.evaluate(() => { delete document.body.dataset.lastResult; });
  await ask(page, 'hello again');
  await page.locator('#consent[open]').waitFor();
  assert.match(await page.locator('#consent-text').textContent(), /127\.0\.0\.1:1235/);
  await page.keyboard.press('Escape'); // a stale "yes" from the first opening must not count
  await page.waitForFunction(() => !document.getElementById('consent').open);
  await page.waitForTimeout(300);
  assert.equal(bodies.filter((b) => b.url.includes('1235')).length, 0);
  assert.equal((await readSettings(page)).consented.custom, 'localhost:1234');
  await context.close();
});

test('a task started right after Done uses the new server, before the sheet\'s close event (S2)', async () => {
  // The dialog's close event comes a task after Done. A key press can be handled in between (input runs ahead of it when the page
  // is busy): the task must still go to the server just saved, and so be asked about, never to the one it replaced.
  const bodies = [];
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ provider: 'custom', models: { custom: 'm' }, baseUrls: { custom: 'http://localhost:1234/v1' }, consented: { custom: 'localhost:1234' } }) });
  await routeModel(context, 'http://localhost:1234/**', ['done "ok"\n'], bodies);
  await routeModel(context, 'http://127.0.0.1:1235/**', ['done "ok"\n'], bodies);
  await page.click('#settings-btn');
  await page.fill('#s-base', 'http://127.0.0.1:1235/v1');
  const seen = await page.evaluate(() => {
    let closed = false;
    document.getElementById('settings').addEventListener('close', () => { closed = true; }, { once: true });
    document.getElementById('s-save').click(); // Done: the sheet closes, its close event is still queued
    document.getElementById('ask').value = 'hello again';
    document.getElementById('ask-form').requestSubmit(); // what Enter in the ask box does
    return { closed, consent: document.getElementById('consent').open, text: document.getElementById('consent-text').textContent };
  });
  assert.equal(seen.closed, false, 'the task must start before the close event for this test to mean anything');
  assert.equal(seen.consent, true, 'a new host asks first');
  assert.match(seen.text, /127\.0\.0\.1:1235/);
  await page.keyboard.press('Escape');
  await page.waitForFunction(() => !document.getElementById('consent').open);
  await page.waitForTimeout(300);
  assert.deepEqual(bodies.map((b) => b.url), [], 'nothing was sent to either server');
  const s = await readSettings(page);
  assert.equal(s.baseUrls.custom, 'http://127.0.0.1:1235/v1');
  assert.equal(s.consented.custom, 'localhost:1234');
  await context.close();
});

test('settings: a key typed for one provider survives switching providers (B3)', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#settings-btn');
  await page.check('#s-remember');
  await page.selectOption('#s-provider', 'openai');
  await page.fill('#s-key', 'sk-aaa');
  await page.selectOption('#s-provider', 'anthropic');
  assert.equal(await page.inputValue('#s-key'), '');
  await page.fill('#s-key', 'sk-bbb');
  await page.selectOption('#s-provider', 'openai');
  assert.equal(await page.inputValue('#s-key'), 'sk-aaa');
  await page.click('#s-save');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).provider === 'openai');
  await page.waitForFunction(() => !!JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  const s = await readSettings(page);
  assert.deepEqual(s.keys, {}, 'P2: keys are sealed in the vault, never plaintext on disk');
  assert.equal(s.provider, 'openai');
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal((await readSettings(page)).provider, 'openai');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), 'sk-aaa');
  await page.selectOption('#s-provider', 'anthropic');
  assert.equal(await page.inputValue('#s-key'), 'sk-bbb');
  await context.close();
});

test('Esc twice stops a running task; Settings is unavailable while it runs (B7)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ pace: 'slow' }) });
  const pending = start(page, 'search for Jev');
  await page.waitForFunction(() => window.updraft.agent.running);
  assert.equal(await page.locator('#settings-btn').isDisabled(), true);
  await page.waitForTimeout(400);
  await page.keyboard.press('Escape');
  await page.keyboard.press('Escape');
  await pending;
  const r = await lastResult(page);
  assert.equal(r.ok, false);
  assert.equal(r.summary, 'stopped');
  assert.equal(await page.evaluate(() => window.updraft.agent.running), false);
  assert.equal(await page.locator('#settings-btn').isDisabled(), false);
  await context.close();
});

test('a "how do I" chip runs in Guide without saving the mode (B8)', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.getByRole('button', { name: 'how do I turn on Bluetooth?' }).click();
  await waitResult(page);
  assert.equal((await readSettings(page)).mode, 'drive');
  assert.equal(await page.locator('#answer').isVisible(), true);
  assert.equal((await phoneState(page)).toggles.bluetooth, false);
  await context.close();
});

test('voice: the first use shows where the audio may go (S10)', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ voiceNoticeSeen: false }) });
  const supported = await page.evaluate(() => !!(window.SpeechRecognition || window.webkitSpeechRecognition));
  await page.locator('#mic').click();
  if (supported) {
    await page.locator('#voice-notice[open]').waitFor();
    assert.match(await page.locator('#voice-notice').textContent(), /may send the audio to its speech service/);
    await page.getByRole('button', { name: 'Not now' }).click();
    assert.equal((await readSettings(page)).voiceNoticeSeen, false);
  } else {
    assert.match(await page.locator('#bubble').textContent(), /not available/);
  }
  await context.close();
});
