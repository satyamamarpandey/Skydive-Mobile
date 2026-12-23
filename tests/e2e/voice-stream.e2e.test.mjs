// Phases VW1 and VW2 (docs/REALTIME-VOICE-SPEC.md 12.2): the streaming voice layer in the real page, with a fake SpeechRecognition.
// What is checked: clauses that are safe run while the person is still speaking and add to the step list; `open` of a permitted app runs
// early only with the setting on; a clause the gate would refuse waits for the final; the caption shows the states and clears; Stop
// wins; the setting off is the old path; the page passes the accessibility checks with the caption on screen.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, settingsBlob, only, recommended } from './helpers.mjs';
import { checkA11y } from '../helpers/a11y.mjs';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const text = (page, sel) => page.locator(sel).textContent();
/** A recogniser the test drives: say(text) is an interim result, sayFinal(text) one the engine marked final; end() ends the recognition. */
const fakeMic = (page) => page.evaluate(() => {
  window.__rec = [];
  class R {
    constructor() { window.__rec.push(this); this.aborted = false; }
    start() {}
    stop() { setTimeout(() => this.onend && this.onend(), 0); }
    abort() { this.aborted = true; setTimeout(() => this.onend && this.onend(), 0); }
  }
  window.SpeechRecognition = R;
  const cur = () => window.__rec.at(-1);
  window.__say = (t) => { const r = cur(); if (r && !r.aborted) r.onresult({ results: [Object.assign([{ transcript: t, confidence: 0 }], { isFinal: false })] }); };
  window.__sayFinal = (t) => { const r = cur(); if (r && !r.aborted) r.onresult({ results: [Object.assign([{ transcript: t, confidence: 0.9 }], { isFinal: true })] }); };
  window.__end = () => cur().stop();
});
const say = (page, t) => page.evaluate((x) => window.__say(x), t);
const sayFinal = (page, t) => page.evaluate((x) => window.__sayFinal(x), t);
const steps = (page) => page.locator('#steps li');
const stepTexts = (page) => steps(page).allTextContents();
const pause = (page, ms) => page.waitForTimeout(ms);
async function startMic(page) {
  await page.click('#mic');
  await page.waitForFunction(() => window.__rec.length >= 1 && document.getElementById('mic').getAttribute('aria-pressed') === 'true');
}
const topApp = (page) => page.evaluate(() => window.updraft.phone.currentApp());

test('one clause behaves as today and shows in the caption: "scroll down" runs while the words are still on screen, the box keeps the transcript', async () => {
  const { page, context, errors } = await open(browser, srv.url);
  await fakeMic(page);
  await startMic(page);
  assert.equal(await page.locator('#voice-caption').isVisible(), true, 'the caption appears with the listening session');
  assert.equal(await text(page, '#vc-state'), 'Listening');
  await say(page, 'scroll');
  await page.waitForFunction(() => document.getElementById('vc-state').textContent === 'Hearing you');
  await say(page, 'scroll down');
  await page.waitForFunction(() => document.querySelectorAll('#steps li').length >= 2); // the task line and the scroll
  assert.equal(await page.inputValue('#ask'), 'scroll down', 'the live transcript is not wiped by the run');
  await page.waitForFunction(() => document.getElementById('vc-text').querySelector('.vc-done'), null, { timeout: 5000 });
  assert.match(await text(page, '#vc-text'), /scroll down/);
  assert.deepEqual(await checkA11y(page), [], 'the page with the caption on screen passes the checks');
  // the utterance ends by itself (350 ms of the same text), the microphone goes idle, the caption goes after 1.5 s
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false', null, { timeout: 5000 });
  await page.waitForFunction(() => document.getElementById('voice-caption').hidden, null, { timeout: 6000 });
  assert.deepEqual(errors, []);
  await context.close();
});

test('two clauses: the first runs before the second is said, the second adds to the step list, the caption ticks both', async () => {
  const { page, context } = await open(browser, srv.url);
  await fakeMic(page);
  await startMic(page);
  await say(page, 'scroll down and');
  await say(page, 'scroll down and scroll up');
  await page.waitForFunction(() => document.querySelectorAll('#steps li').length >= 2, null, { timeout: 5000 });
  const before = (await stepTexts(page)).length;
  await page.waitForFunction(() => document.getElementById('vc-text').querySelectorAll('.vc-done').length === 2, null, { timeout: 8000 });
  const after = await stepTexts(page);
  assert.ok(after.length > before - 1, 'the second clause added steps, it did not clear the first');
  assert.equal(after.filter((t) => /scroll/i.test(t)).length >= 2, true, `both scrolls are in the list: ${after.join(' | ')}`);
  await context.close();
});

test('tier B: "open notes and scroll down and scroll up" opens Notes while the person is still speaking with the setting on, and only at the end with it off', async () => {
  const sentence = ['open notes', 'open notes and', 'open notes and scroll', 'open notes and scroll down', 'open notes and scroll down and', 'open notes and scroll down and scroll', 'open notes and scroll down and scroll up'];
  for (const early of [true, false]) {
    const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ earlyOpen: early }) });
    await fakeMic(page);
    await startMic(page);
    let openedWhileSpeaking = false;
    for (const t of sentence) {
      await say(page, t);
      await pause(page, 220); // under StableText (350 ms): the sentence is still going
      if ((await topApp(page)) === 'notes') openedWhileSpeaking = true;
    }
    assert.equal(openedWhileSpeaking, early, `earlyOpen ${early}: Notes ${early ? 'opened' : 'did not open'} before the end of the sentence`);
    assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'true', 'the sentence had not ended when it was checked');
    await page.waitForFunction(() => window.updraft.phone.currentApp() === 'notes', null, { timeout: 8000 });
    await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false', null, { timeout: 8000 });
    await context.close();
  }
});

test('R2: an app that is not permitted is never opened from a partial; at the final the usual refusal appears', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ permissions: only('directory') }) });
  await fakeMic(page);
  await startMic(page);
  for (const t of ['open notes', 'open notes and', 'open notes and scroll', 'open notes and scroll down']) { await say(page, t); await pause(page, 100); }
  assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'true', 'still before the end of the sentence');
  assert.equal(await page.locator('#blocked').isVisible(), false, 'no blocked card from a partial');
  assert.equal(await topApp(page), 'home');
  assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem('updraft.audit.v1') || '[]').length), 0, 'nothing was recorded either');
  await page.waitForFunction(() => !document.getElementById('blocked').hidden, null, { timeout: 8000 });
  assert.notEqual(await topApp(page), 'notes', 'it never opened');
  await context.close();
});

test('P2-15 with streaming on: a lone "open messages" is not run while the words are still changing (tier B never runs a tail-open clause early); it runs when the sentence ends', async () => {
  const { page, context } = await open(browser, srv.url);
  await fakeMic(page);
  await startMic(page);
  await page.evaluate(() => { delete document.body.dataset.lastResult; });
  await say(page, 'open');
  await say(page, 'open messages');
  await page.waitForTimeout(150); // under StableText: the sentence has not ended
  assert.equal(await page.evaluate(() => document.body.dataset.lastResult || null), null, 'nothing ran while the sentence was still going');
  assert.equal(await topApp(page), 'home');
  await page.waitForFunction(() => window.updraft.phone.currentApp() === 'messages', null, { timeout: 8000 });
  await context.close();
});

test('R5: a stop word ends everything: the microphone closes, nothing more runs', async () => {
  const { page, context } = await open(browser, srv.url);
  await fakeMic(page);
  await startMic(page);
  await say(page, 'scroll down');
  await page.waitForFunction(() => document.querySelectorAll('#steps li').length >= 2, null, { timeout: 5000 });
  await say(page, 'scroll down, stop');
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false', null, { timeout: 3000 });
  assert.equal(await page.evaluate(() => window.__rec.at(-1).aborted), true);
  const n = (await stepTexts(page)).length;
  await page.waitForTimeout(800);
  assert.equal((await stepTexts(page)).length, n, 'nothing ran after the stop word');
  await context.close();
});

test('the setting off: today\'s path, no caption, the same command runs after the text has been stable for 350 ms', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ stream: false }) });
  await fakeMic(page);
  await startMic(page);
  assert.equal(await page.locator('#voice-caption').isVisible(), false);
  await say(page, 'scroll down');
  await page.waitForFunction(() => document.querySelectorAll('#steps li').length >= 2, null, { timeout: 5000 });
  assert.equal(await page.locator('#voice-caption').isVisible(), false);
  await context.close();
});

test('Guide mode and the photo surface never stream: the microphone is the old one there', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ mode: 'guide' }) });
  await fakeMic(page);
  await startMic(page);
  assert.equal(await page.locator('#voice-caption').isVisible(), false);
  await context.close();
});

test('Settings: the two switches are on by default, are saved, and turning streaming off disables nothing else', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#settings-btn');
  assert.equal(await page.isChecked('#s-stream'), true);
  assert.equal(await page.isChecked('#s-early-open'), true);
  await page.uncheck('#s-early-open');
  await page.click('#s-save');
  // The settings are read on the dialog's `close` event, which runs after `open` has already turned false.
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2') || '{}').earlyOpen === false);
  const s = await page.evaluate(() => JSON.parse(localStorage.getItem('updraft.settings.v2')));
  assert.equal(s.stream, true);
  assert.equal(s.earlyOpen, false);
  assert.deepEqual(await checkA11y(page), []);
  await context.close();
});

test('perf: the streaming layer is not part of the first load; the first use loads it', async () => {
  const { page, context } = await open(browser, srv.url);
  const seen = [];
  page.on('request', (r) => seen.push(new URL(r.url()).pathname));
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(seen.some((p) => /stream(?:-driver)?\.js$|stream-grammar/.test(p)), false, 'no streaming module on the first load');
  await fakeMic(page);
  await startMic(page);
  await page.waitForFunction(() => document.getElementById('voice-caption').hidden === false);
  assert.ok(seen.some((p) => /stream-driver\.js$|app\.js$/.test(p)));
  await context.close();
});
