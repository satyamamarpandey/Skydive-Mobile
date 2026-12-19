// P3 security review (after 5ba481f) in the browser: lazy loading of the guides/routines/lessons sheets, a replay that
// never draws over another picture, a capture grant that arrives after the permission went off, and "Forget keys" as the
// way out of a lost passkey. Each of these failed before its change.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, settingsBlob, recommended, addRealApp, readSettings } from './helpers.mjs';
import { setDevice } from '../../js/permissions.js';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const DESKTOP = { device: null, viewport: { width: 1280, height: 800 } };
const withApp = (over = {}) => settingsBlob({ permissions: addRealApp(recommended(), 'WhatsApp', 'whatsapp'), pace: 'instant', ...over });
const text = async (page, sel) => ((await page.locator(sel).textContent()) || '').trim();

test('lazy loading: the guides, routines and lessons sheets are not part of startup; the first use loads them, and they work', async () => {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  const js = [];
  page.on('request', (r) => { if (r.url().startsWith(srv.url) && /\.js(\?|$)/.test(r.url())) js.push(r.url().slice(srv.url.length)); });
  await page.addInitScript((seed) => { localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)); }, withApp({ routines: [{ id: 'r12345678', name: 'Scroll', task: 'scroll down', mode: 'drive' }] }));
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.waitForTimeout(300);
  const atStart = [...js];
  for (const f of ['js/extras.js', 'js/guides.js', 'js/lessons.js']) assert.equal(atStart.includes(f), false, `${f} is not fetched at startup`);
  assert.equal(await page.locator('#lesson').isHidden() && await page.locator('#replay').isHidden(), true);
  // first use: the Lessons chip
  await page.locator('#chips .chip', { hasText: 'Lessons' }).click();
  await page.locator('#lessons').waitFor({ state: 'visible' });
  assert.ok(js.length > atStart.length, 'the sheets were loaded on first use');
  assert.equal(await page.locator('#lessons-list li').count(), 5);
  await page.click('#lessons-close');
  // the other two come from the same load
  const loaded = js.length;
  await page.locator('#chips .chip', { hasText: 'Routines' }).click();
  await page.locator('#routines').waitFor({ state: 'visible' });
  assert.equal(await text(page, '#routines-list li .item-title'), 'Scroll');
  await page.click('#routines-close');
  await page.click('#settings-btn');
  await page.click('#s-guides');
  await page.locator('#guides').waitFor({ state: 'visible' });
  assert.equal(await page.locator('#guides-empty').isVisible(), true);
  const later = js.slice(loaded);
  for (const f of ['js/extras.js', 'js/guides.js', 'js/lessons.js']) assert.equal(later.includes(f), false, `${f} is loaded once`);
  await context.close();
});

test('P3-1: a replay ends when another picture is loaded: saved pointers are never drawn over a different screenshot', async () => {
  const { page, context } = await open(browser, srv.url, { settings: withApp(), ...DESKTOP });
  await page.click('#tab-photo');
  await page.setInputFiles('#photo-file', 'icons/icon-512.png');
  await page.locator('#photo-frame').waitFor({ state: 'visible' });
  await run(page, 'Where is the search button?');
  await page.click('#answer-save');
  await page.waitForFunction(() => /Guide saved/.test(document.getElementById('bubble').textContent));
  await page.click('#settings-btn');
  await page.click('#s-guides');
  await page.locator('#guides-list li button', { hasText: 'Replay' }).click();
  await page.locator('#replay').waitFor({ state: 'visible' });
  await page.click('#replay-next');
  assert.ok((await page.locator('#overlay-photo .drawn').count()) > 0, 'the replay drew a step');
  // the person now loads a different screenshot
  await page.evaluate(() => { document.getElementById('photo').dataset.old = '1'; });
  const before = await page.getAttribute('#photo', 'src');
  await page.setInputFiles('#photo-file', 'icons/icon-192.png');
  await page.waitForFunction((b) => document.getElementById('photo').getAttribute('src') !== b, before);
  assert.equal(await page.locator('#replay').isHidden(), true, 'the replay bar is gone');
  assert.equal(await page.locator('#overlay-photo .drawn').count(), 0, 'no saved pointer is left on the new picture');
  await context.close();
});

test('P3-5: opening the Routines sheet does not put focus on a Run button: a held Enter cannot start a routine', async () => {
  const routines = [{ id: 'r12345678', name: 'Scroll', task: 'scroll down', mode: 'drive' }];
  const { page, context } = await open(browser, srv.url, { settings: withApp({ routines }), ...DESKTOP });
  await page.locator('#chips .chip', { hasText: 'Routines' }).focus();
  await page.keyboard.down('Enter');
  await page.locator('#routines').waitFor({ state: 'visible' });
  assert.equal(await page.evaluate(() => document.activeElement?.id), 'routines-close');
  for (let i = 0; i < 3; i++) await page.keyboard.down('Enter'); // the key is still held: auto-repeat
  await page.keyboard.up('Enter');
  await page.waitForTimeout(300);
  assert.equal(await page.locator('#steps li').count(), 0, 'no routine started');
  assert.equal(await page.evaluate(() => document.body.dataset.lastResult), undefined);
  await context.close();
});

const slowCapture = () => {
  window.__gdm = 0;
  window.__tracks = [];
  Object.defineProperty(navigator.mediaDevices, 'getDisplayMedia', {
    configurable: true,
    value: async () => {
      window.__gdm++;
      await new Promise((r) => setTimeout(r, 700)); // the browser's picker is open
      const cv = document.createElement('canvas');
      cv.width = 640;
      cv.height = 360;
      const g = cv.getContext('2d');
      const timer = setInterval(() => { g.fillStyle = '#2563eb'; g.fillRect(0, 0, 640, 360); }, 30);
      const stream = cv.captureStream(30);
      for (const t of stream.getTracks()) { const stop = t.stop.bind(t); t.stop = () => { clearInterval(timer); stop(); }; window.__tracks.push(t); }
      return stream;
    },
  });
};

test('P3-2: the capture permission turned off while the picker is open: the late grant takes no picture and the stream is stopped', async () => {
  const settings = settingsBlob({ permissions: setDevice(recommended(), 'screenCapture', true), pace: 'instant' });
  const { page, context } = await open(browser, srv.url, { settings, ...DESKTOP });
  await page.addInitScript(slowCapture);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#tab-photo');
  await page.click('#photo-capture');
  await page.click('#photo-capture'); // a second press while the picker is open starts nothing
  await page.click('#apps-btn');
  await page.click('[data-fid=device-screenCapture]');
  assert.equal(await page.getAttribute('[data-fid=device-screenCapture]', 'aria-checked'), 'false');
  await page.click('#apps-done');
  await page.waitForFunction(() => window.__tracks.length > 0 && window.__tracks.every((t) => t.readyState === 'ended'), null, { timeout: 3000 });
  await page.waitForTimeout(400);
  assert.equal(await page.evaluate(() => window.__gdm), 1, 'one picker, not two');
  assert.equal(await page.locator('#photo-frame').isHidden(), true, 'no picture was taken');
  assert.equal((await readSettings(page)).permissions.device.screenCapture, false);
  await context.close();
});

const KEY = 'sk-test-passkey-key-123456';
test('P3-8: a lost passkey is not a permanent lockout: "Forget keys" removes the lock, and a key can be remembered again', async (t) => {
  const url = `http://localhost:${srv.port}/`;
  const { page, context } = await open(browser, url, { settings: settingsBlob({ provider: 'openai', consented: { openai: 'api.openai.com' }, pace: 'instant' }) });
  const cdp = await context.newCDPSession(page);
  let authenticatorId;
  try {
    await cdp.send('WebAuthn.enable');
    ({ authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', {
      options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true, hasPrf: true },
    }));
  } catch (e) {
    t.skip(`virtual authenticator has no PRF support: passkey lock NOT tested (${String(e.message).slice(0, 80)})`);
    await context.close();
    return;
  }
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1' && !!document.getElementById('s-passkey') && !document.getElementById('s-passkey-box').hidden);
  await page.click('#settings-btn');
  await page.fill('#s-key', KEY);
  await page.check('#s-remember');
  await page.check('#s-passkey');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc?.v === 2, null, { timeout: 10000 });
  await page.click('#s-save');
  // the passkey is lost: the authenticator is gone
  await cdp.send('WebAuthn.removeVirtualAuthenticator', { authenticatorId });
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  assert.equal(await page.isChecked('#s-passkey'), true);
  await page.click('#s-forget');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc === null);
  assert.equal((await readSettings(page)).passkey, null, 'the lock went with the keys');
  assert.equal(await page.isChecked('#s-passkey'), false);
  // a new key is remembered again, with the ordinary vault (version 1), and no passkey prompt is needed
  await page.fill('#s-key', KEY);
  await page.check('#s-remember');
  await page.click('#s-save');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc?.v === 1, null, { timeout: 10000 });
  assert.doesNotMatch(JSON.stringify(await readSettings(page)), new RegExp(KEY));
  await context.close();
});

// ---------- v1.5.1 hardening ----------
test('v1.5.1: the "Forget keys" note about the passkey lock is shown only while a lock is set, and goes with the lock', async () => {
  const lock = { credId: 'AQID-vs', salt: Buffer.alloc(32, 7).toString('base64') };
  const a = await open(browser, srv.url, { settings: settingsBlob({ passkey: null }) });
  await a.page.click('#settings-btn');
  assert.equal(await a.page.locator('#s-forget-lock').isHidden(), true, 'no lock, no note');
  await a.context.close();
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ passkey: lock }) });
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-forget-lock').isVisible(), true);
  assert.equal(((await page.locator('#s-forget-lock').textContent()) || '').trim(), 'This also removes the passkey lock.');
  await page.click('#s-forget');
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('updraft.settings.v2')).passkey === null);
  assert.equal(await page.locator('#s-forget-lock').isHidden(), true, 'the lock is gone, so is the note');
  await context.close();
});

/** A PNG that is a few dozen bytes and claims 60000 x 60000 pixels. */
const bombPng = () => { const b = Buffer.alloc(33); Buffer.from([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13]).copy(b); b.write('IHDR', 12); b.writeUInt32BE(60000, 16); b.writeUInt32BE(60000, 20); b[24] = 8; b[25] = 2; return b; };

test('v1.5.1: a screenshot whose header claims 60000 x 60000 is refused with a clear message, and nothing is shown', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#tab-photo');
  await page.setInputFiles('#photo-file', { name: 'bomb.png', mimeType: 'image/png', buffer: bombPng() });
  await page.waitForFunction(() => /too large to open safely/.test(document.getElementById('bubble').textContent));
  assert.equal(await page.locator('#photo-frame').isHidden(), true);
  // an ordinary screenshot still loads afterwards
  await page.setInputFiles('#photo-file', 'icons/icon-512.png');
  await page.locator('#photo-frame').waitFor({ state: 'visible' });
  await context.close();
});

test('v1.5.1: importing a guide whose picture claims 60000 x 60000 is refused with a clear message and saves nothing', async () => {
  const { page, context } = await open(browser, srv.url, { settings: withApp(), ...DESKTOP });
  await page.click('#settings-btn');
  await page.click('#s-guides');
  await page.locator('#guides[open]').waitFor(); // the import handler is wired when the lazily loaded sheet opens
  const file = { format: 'updraft-guide', v: 1, title: 'bomb', app: '', image: `data:image/png;base64,${bombPng().toString('base64')}`, commands: ['say "hi"'] };
  await page.setInputFiles('#guides-import', { name: 'bomb.updraft-guide.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(file)) });
  await page.waitForFunction(() => /too large to open safely/.test(document.getElementById('guides-status').textContent));
  assert.equal(await page.locator('#guides-list li').count(), 0);
  await context.close();
});
