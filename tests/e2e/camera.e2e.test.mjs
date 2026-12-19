// P2-9 live camera (I16), P2-10 on-device translation, P2-11 magnifier.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, settingsBlob, customModelSettings, routeModel, recommended } from './helpers.mjs';
import { setDevice as setDeviceP } from '../../js/permissions.js';

let srv;
let browser;
before(async () => {
  srv = await startServer();
  browser = await chromium.launch({ args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
});
after(async () => { await browser?.close(); await srv?.close(); });

const withCamera = (on = true) => setDeviceP(recommended(), 'liveCamera', on);
const spy = (page) => page.addInitScript(() => {
  window.__gum = [];
  window.__tracks = [];
  const real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
  navigator.mediaDevices.getUserMedia = async (c) => {
    window.__gum.push(JSON.parse(JSON.stringify(c)));
    const s = await real(c);
    window.__tracks.push(...s.getTracks());
    return s;
  };
});
const openSpied = async (settings, { clock = false } = {}) => {
  const context = await browser.newContext({ viewport: { width: 412, height: 915 }, permissions: ['camera'] });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await spy(page);
  await page.addInitScript((seed) => {
    window.__csp = [];
    document.addEventListener('securitypolicyviolation', (e) => window.__csp.push(`${e.violatedDirective} ${e.blockedURI}`));
    if (!localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed));
  }, settings);
  if (clock) { await page.clock.install(); await page.clock.resume(); }
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  return { page, context, errors };
};
const ended = (page) => page.evaluate(() => window.__tracks.length > 0 && window.__tracks.every((t) => t.readyState === 'ended'));

test('P2-9: with the permission off the Start button is disabled and getUserMedia is never called', async () => {
  const { page, context } = await openSpied(settingsBlob());
  assert.equal(await page.isVisible('#tab-camera'), true);
  await page.click('#tab-camera');
  await page.waitForSelector('#surface-camera:not([hidden])');
  assert.equal(await page.isDisabled('#cam-start'), true);
  assert.match(await page.textContent('#camera-hint'), /live camera is off/);
  await page.locator('#cam-start').click({ force: true, timeout: 500 }).catch(() => {});
  assert.deepEqual(await page.evaluate(() => window.__gum), []);
  assert.equal(await page.isHidden('#cam-on'), true);
  // A task typed on this surface is refused without a model call.
  await page.fill('#ask', 'what is this?');
  await page.press('#ask', 'Enter');
  await page.waitForTimeout(200);
  assert.deepEqual(await page.evaluate(() => window.__gum), []);
  await context.close();
});

test('P2-9: turn it on in Apps & permissions, start, the pill shows, ask: one request with one image part, the overlay draws on the still; hiding the page ends the track; no CSP violation', async () => {
  const bodies = [];
  const { page, context, errors } = await openSpied(customModelSettings('x', { permissions: withCamera(false), pace: 'instant' }));
  await routeModel(context, 'http://localhost:1234/**', ['say "A door."\npoint 100 100 "door"\nbox 80 80 60 60 "here"\nanswer "## Door\\n1. It is a door."\ndone "ok"\n'], bodies);
  await page.click('#apps-btn');
  await page.click('[data-fid=device-liveCamera]');
  assert.equal(await page.getAttribute('[data-fid=device-liveCamera]', 'aria-checked'), 'true');
  await page.click('#apps-done');
  await page.click('#tab-camera');
  assert.equal(await page.isDisabled('#cam-start'), false);
  await page.click('#cam-start');
  await page.waitForFunction(() => !document.getElementById('cam-on').hidden);
  assert.equal(await page.getAttribute('#cam-on', 'role'), 'status');
  assert.match(await page.textContent('#cam-on'), /Camera on/);
  const gum = await page.evaluate(() => window.__gum);
  assert.equal(gum.length, 1);
  assert.equal(gum[0].audio, false, 'never audio');
  assert.equal(gum[0].video.facingMode.ideal, 'environment');
  await page.waitForFunction(() => document.getElementById('cam').videoWidth > 0);
  assert.equal(await page.getAttribute('#camera-frame', 'dir'), 'ltr');
  // Mode is forced to Guide on this surface.
  assert.equal(await page.getAttribute('.modes [data-mode=guide]', 'aria-checked'), 'true');
  assert.equal(await page.isDisabled('.modes [data-mode=drive]'), true);
  const r = await run(page, 'what is this?');
  assert.equal(r.ok, true);
  assert.equal(bodies.length, 1, 'exactly one request');
  const body = JSON.parse(bodies[0].body);
  const parts = body.messages.at(-1).content;
  assert.equal(parts.filter((p) => p.type === 'image_url').length, 1, 'one image part');
  assert.match(parts.find((p) => p.type === 'image_url').image_url.url, /^data:image\/jpeg;base64,/);
  assert.match(body.messages[0].content, /never act/);
  assert.match(parts.find((p) => p.type === 'text').text, /a screenshot or photo the user shared/);
  // The frame was frozen and the overlay drew on the still.
  assert.equal(await page.isVisible('#cam-still'), true);
  assert.equal(await page.isVisible('#cam-live'), true);
  assert.ok(await page.locator('#overlay-camera .shape').count() >= 1);
  const dims = await page.evaluate(() => ({ w: document.getElementById('cam-still').naturalWidth, h: document.getElementById('cam-still').naturalHeight }));
  assert.ok(Math.max(dims.w, dims.h) <= 1024 && Math.max(dims.w, dims.h) > 100, JSON.stringify(dims));
  // Live again unfreezes.
  await page.click('#cam-live');
  assert.equal(await page.isHidden('#cam-still'), true);
  // Hide the page: every track ends.
  await page.evaluate(() => { Object.defineProperty(document, 'visibilityState', { value: 'hidden', configurable: true }); document.dispatchEvent(new Event('visibilitychange')); });
  await page.waitForFunction(() => window.__tracks.length > 0 && window.__tracks.every((t) => t.readyState === 'ended'));
  assert.equal(await page.isHidden('#cam-on'), true);
  assert.deepEqual(await page.evaluate(() => window.__csp), [], 'zero CSP violations (no media-src needed)');
  assert.deepEqual(errors, []);
  await context.close();
});

test('P2-9: the consent sheet names camera pictures; Stop camera, a tab change and revoking the permission all end the stream', async () => {
  const { page, context } = await openSpied(settingsBlob({ provider: 'openai', keys: { openai: 'sk-test-key-123456' }, permissions: withCamera(true), pace: 'instant' }));
  await context.route('https://api.openai.com/**', (r) => r.abort());
  await page.click('#tab-camera');
  await page.click('#cam-start');
  await page.waitForFunction(() => !document.getElementById('cam-on').hidden);
  page.evaluate(() => window.updraft.run('what is this?')).catch(() => {});
  await page.waitForFunction(() => document.getElementById('consent').open);
  assert.match(await page.textContent('#consent-text'), /and any camera picture you ask about go to api\.openai\.com/);
  await page.click('#consent button[value=no]');
  // Stop camera
  await page.click('#cam-stop');
  assert.equal(await ended(page), true);
  assert.equal(await page.isHidden('#cam-on'), true);
  // Start again; leaving the tab stops it
  await page.click('#cam-start');
  await page.waitForFunction(() => !document.getElementById('cam-on').hidden);
  await page.click('#tab-phone');
  await page.waitForFunction(() => document.getElementById('cam-on').hidden);
  assert.equal(await ended(page), true);
  // Revoking the permission while it runs turns it off at once
  await page.click('#tab-camera');
  await page.click('#cam-start');
  await page.waitForFunction(() => !document.getElementById('cam-on').hidden);
  await page.click('#apps-btn');
  await page.click('[data-fid=device-liveCamera]');
  await page.waitForFunction(() => document.getElementById('cam-on').hidden);
  assert.equal(await ended(page), true);
  assert.equal(await page.isDisabled('#cam-start'), true);
  await context.close();
});

test('P2-9: acting verbs on a camera picture are refused, and the camera stops by itself after 2 minutes without a task', async () => {
  const { page, context } = await openSpied(customModelSettings('x', { permissions: withCamera(true), pace: 'instant' }), { clock: true });
  await routeModel(context, 'http://localhost:1234/**', ['tap 5 5\nsay "tapped"\n']);
  await page.click('#tab-camera');
  await page.click('#cam-start');
  await page.waitForFunction(() => document.getElementById('cam').videoWidth > 0);
  await run(page, 'tap it');
  const steps = await page.textContent('#steps');
  assert.match(steps, /Guide mode shows and never acts/, 'the tap was refused in code');
  assert.equal(await page.locator('#steps .step.refused').count(), 1);
  // After 2 minutes without a task the camera stops by itself.
  assert.equal(await page.evaluate(() => window.updraft.camera.live), true);
  await page.clock.fastForward(125000);
  await page.waitForFunction(() => !window.updraft.camera.live);
  assert.equal(await ended(page), true);
  assert.match(await page.textContent('#bubble'), /turned off after 2 minutes/);
  await context.close();
});

test('P2-10: with a Translator and a LanguageDetector the answer gets a Translate button; a click prefixes every block, nothing is fetched; hostile output stays text', async () => {
  for (const hostile of [false, true]) {
    const context = await browser.newContext();
    const page = await context.newPage();
    await page.addInitScript((h) => {
      window.Translator = { availability: async () => 'available', create: async () => ({ translate: async (s) => (h ? '<img src=x onerror=alert(1)>' : `[es] ${s}`) }) };
      window.LanguageDetector = { create: async () => ({ detect: async () => [{ detectedLanguage: 'en', confidence: 0.9 }] }) };
    }, hostile);
    await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), customModelSettings('x', { uiLocale: 'es', pace: 'instant', mode: 'guide' }));
    await page.goto(srv.url);
    await page.waitForFunction(() => document.body.dataset.ready === '1');
    await routeModel(context, 'http://localhost:1234/**', ['answer "## Title\\n1. Open it\\n2. Tap it\\n\\nA paragraph"\ndone "ok"\n']);
    await run(page, 'how do I do it?');
    await page.waitForSelector('#answer-translate:not([hidden])');
    assert.equal(await page.textContent('#answer-translate'), 'Traducir');
    const requests = [];
    page.on('request', (r) => requests.push(r.url()));
    await page.click('#answer-translate');
    await page.waitForFunction(() => document.getElementById('answer-translate').hidden);
    if (hostile) {
      assert.equal(await page.locator('#answer-body img').count(), 0, 'rendered as text, never as markup');
      assert.match(await page.textContent('#answer-body'), /<img src=x onerror=alert\(1\)>/);
    } else {
      const blocks = await page.locator('#answer-body > *').evaluateAll((els) => els.map((e) => e.textContent));
      assert.deepEqual(blocks, ['[es] Title', '[es] Open it[es] Tap it', '[es] A paragraph']);
      assert.equal(await page.locator('#answer-body li').count(), 2);
    }
    assert.deepEqual(requests, [], 'no network request on this path');
    await context.close();
  }
  // Without the API there is no button and no error.
  const plain = await open(browser, srv.url, { settings: customModelSettings('x', { uiLocale: 'es', pace: 'instant', mode: 'guide' }) });
  await routeModel(plain.context, 'http://localhost:1234/**', ['answer "## T\\nhello"\ndone "ok"\n']);
  await run(plain.page, 'how do I do it?');
  assert.equal(await plain.page.isVisible('#answer'), true);
  assert.equal(await plain.page.isHidden('#answer-translate'), true);
  assert.deepEqual(plain.errors, []);
  await plain.context.close();
});

test('P2-10: no button when the answer is already in the interface language, or when the pair is not available', async () => {
  for (const [detected, avail] of [['es', 'available'], ['en', 'unavailable']]) {
    const context = await browser.newContext();
    const page = await context.newPage();
    await page.addInitScript(([d, a]) => {
      window.Translator = { availability: async () => a, create: async () => ({ translate: async (s) => s }) };
      window.LanguageDetector = { create: async () => ({ detect: async () => [{ detectedLanguage: d, confidence: 0.95 }] }) };
    }, [detected, avail]);
    await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), customModelSettings('x', { uiLocale: 'es', pace: 'instant', mode: 'guide' }));
    await page.goto(srv.url);
    await page.waitForFunction(() => document.body.dataset.ready === '1');
    await routeModel(context, 'http://localhost:1234/**', ['answer "## T\\nhello"\ndone "ok"\n']);
    await run(page, 'how?');
    await page.waitForTimeout(200);
    assert.equal(await page.isHidden('#answer-translate'), true, `${detected}/${avail}`);
    await context.close();
  }
  const dl = await browser.newContext();
  const page = await dl.newPage();
  await page.addInitScript(() => {
    window.Translator = { availability: async () => 'downloadable', create: async () => ({ translate: async (s) => `[es] ${s}` }) };
    window.LanguageDetector = { create: async () => ({ detect: async () => [{ detectedLanguage: 'en', confidence: 0.9 }] }) };
  });
  await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), customModelSettings('x', { uiLocale: 'es', pace: 'instant', mode: 'guide' }));
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await routeModel(dl, 'http://localhost:1234/**', ['answer "## T\\nhello"\ndone "ok"\n']);
  await run(page, 'how?');
  await page.waitForSelector('#answer-translate:not([hidden])');
  assert.equal(await page.textContent('#answer-translate'), 'Traducir (descarga un paquete de idioma)');
  await dl.close();
});

test('P2-10: the translate chip and the describe chip exist on the screenshot and camera surfaces, and run in Guide', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { uiLocale: 'es', permissions: withCamera(true), pace: 'instant' }) });
  const bodies = [];
  await routeModel(context, 'http://localhost:1234/**', ['say "ok"\ndone "ok"\n'], bodies);
  await page.click('#tab-photo');
  const chips = await page.locator('#chips .chip').allTextContents();
  assert.ok(chips.includes('Traducir esta pantalla') && chips.includes('Describir esta pantalla'), chips.join('|'));
  await page.click('#tab-phone');
  assert.ok((await page.locator('#chips .chip').allTextContents()).includes('Describir esta pantalla'));
  await page.locator('#chips .chip', { hasText: 'Describir esta pantalla' }).click();
  await page.waitForFunction(() => !!document.body.dataset.lastResult);
  const user = JSON.parse(bodies.at(-1).body).messages.at(-1).content;
  assert.match(user, /Describe esta pantalla: para qué sirve y cada control, de arriba abajo\./);
  assert.equal(JSON.parse(bodies.at(-1).body).messages[0].content.includes('never act'), true, 'Guide');
  await context.close();
});

test('P2-11: the magnifier draws a 140 px lens beside the pointer on screenshots, and enlarges the companion ring on the practice phone', async () => {
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');
  for (const magnifier of [false, true]) {
    const perms = recommended();
    const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { magnifier, pace: 'instant', permissions: (await import('../../js/permissions.js')).addRealApp(perms, 'WhatsApp', 'whatsapp') }) });
    await routeModel(context, 'http://localhost:1234/**', ['point 0 0 "x"\ndone "ok"\n']);
    assert.equal(await page.locator('#overlay-phone').evaluate((e) => e.classList.contains('mag-ring')), magnifier);
    await page.click('#tab-photo');
    await page.setInputFiles('#photo-file', { name: 's.png', mimeType: 'image/png', buffer: png });
    await page.waitForSelector('#photo-frame:not([hidden])');
    await page.selectOption('#photo-app', 'whatsapp');
    await page.evaluate(() => { const i = document.getElementById('photo'); i.style.width = '300px'; });
    await run(page, 'where?');
    const lens = await page.locator('#overlay-photo canvas.lens').count();
    if (magnifier) {
      assert.equal(lens, 1);
      const box = await page.locator('#overlay-photo canvas.lens').evaluate((e) => ({ hidden: e.hidden, w: e.getBoundingClientRect().width, h: e.getBoundingClientRect().height, aria: e.getAttribute('aria-hidden') }));
      assert.deepEqual(box, { hidden: false, w: 140, h: 140, aria: 'true' });
    } else assert.equal(lens, 0);
    await context.close();
  }
});
