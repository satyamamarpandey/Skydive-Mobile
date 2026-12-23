// P2: languages, RTL, localised gate text, voice language, instant commands per language, the vault, the share target, the bidi preview.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { chromium, startServer, open, run, start, waitResult, settingsBlob, readSettings, routeModel, customModelSettings, recommendedPlus, phoneState, recommended } from './helpers.mjs';
import { systemPrompt } from '../../js/prompt.js';

let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

const lang = (page) => page.evaluate(() => ({ lang: document.documentElement.lang, dir: document.documentElement.dir }));
const text = (page, sel) => page.locator(sel).textContent();

test('P2-1: uiLocale es sets lang and dir, translates the shell and Settings, and a blocked run shows the Spanish Blocked text', async () => {
  const { page, context, errors } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale: 'es', permissions: recommended() }) });
  assert.deepEqual(await lang(page), { lang: 'es', dir: 'ltr' });
  await page.click('#settings-btn');
  assert.equal(await text(page, '#settings-title'), 'Ajustes');
  assert.equal(await page.locator('#s-ui-lang').inputValue(), 'es');
  assert.match(await page.locator('#s-ui-lang option[value=es]').textContent(), /Español \(beta\)/);
  assert.equal(await page.locator('#s-ui-lang option[value=en]').textContent(), 'English');
  await page.click('#s-save');
  const r = await run(page, 'call Mei');
  assert.equal(r.blocked.cap, 'call');
  assert.equal(await text(page, '#blocked-text'), 'Directorio no tiene el permiso "Hacer llamadas".');
  assert.equal(await text(page, '#blocked b'), 'Bloqueado.');
  assert.equal(await text(page, '#status-text'), 'Detenido: blocked: Directory does not have "Place calls" permission.');
  assert.deepEqual(errors, []);
  await context.close();
});

test('P2-1: the model request is English apart from the language rule', async () => {
  const bodies = [];
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { uiLocale: 'es' }) });
  await routeModel(context, 'http://localhost:1234/**', ['say "hola"\ndone "ok"\n'], bodies);
  await run(page, 'abre algo raro y haz otra cosa');
  assert.ok(bodies.length >= 1);
  const body = JSON.parse(bodies[0].body);
  assert.equal(body.messages[0].role, 'system');
  assert.equal(body.messages[0].content, systemPrompt('drive'), 'the system prompt is byte-identical English');
  const user = body.messages[1].content;
  assert.match(user, /The user's language is Spanish \(es-ES\)\. Command words stay in English\. Write say, answer, done and label text in that language\./);
  assert.match(user, /^Task: abre algo raro y haz otra cosa/);
  assert.match(user, /Apps you may use:/);
  await context.close();
});

test('P2-1: a catalog that fails to load (500) leaves the English UI, no error, and the app works', async () => {
  const { page, context, errors } = await (async () => {
    const context = await browser.newContext({ locale: 'en-US' });
    await context.route('**/locales/es.json', (r) => r.fulfill({ status: 500, body: 'boom' }));
    const page = await context.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(e.message));
    await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob({ uiLocale: 'es' }));
    await page.goto(srv.url);
    await page.waitForFunction(() => document.body.dataset.ready === '1');
    return { page, context, errors };
  })();
  await page.click('#settings-btn');
  assert.equal(await text(page, '#settings-title'), 'Settings');
  await page.click('#s-save');
  const r = await run(page, 'search for Jev');
  assert.equal(r.ok, true);
  assert.equal(await page.locator('html').evaluate((h) => h.classList.contains('i18n-wait')), false);
  assert.deepEqual(errors, []);
  await context.close();
});

test('P2-1: a catalog with hostile values is validated: dropped keys show English', async () => {
  const context = await browser.newContext();
  await context.route('**/locales/es.json', (r) => r.fulfill({ status: 200, headers: { 'content-type': 'application/json' }, body: JSON.stringify({ 'settings.title': '<img src=x onerror=alert(1)>', 'ui.run': 'Ejecutar\u202E', 'ui.stop': 'Parar', '__proto__': { x: 1 }, 'not.a.key': 'x' }) }) );
  const page = await context.newPage();
  await page.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob({ uiLocale: 'es' }));
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  assert.equal(await page.locator('#settings img').count(), 0);
  assert.equal(await text(page, '#settings-title'), '<img src=x onerror=alert(1)>', 'a plain string is shown as text, never as markup');
  assert.equal(await page.locator('#go').getAttribute('aria-label'), 'Run', 'the value with a bidi override was dropped');
  await context.close();
});

test('P2-1: changing the language in Settings translates everything at once and persists; Automatic follows the browser', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.click('#settings-btn');
  await page.selectOption('#s-ui-lang', 'fr');
  await page.click('#s-save');
  await page.waitForFunction(() => document.documentElement.lang === 'fr');
  assert.equal(await text(page, '#tab-phone'), "Téléphone d'entraînement");
  assert.equal((await readSettings(page)).uiLocale, 'fr');
  assert.equal(await page.locator('#chips .chip').first().textContent(), 'chercher Jev');
  assert.equal(await page.locator('#phone .ph-app-name').first().textContent(), 'Annuaire');
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await page.evaluate(() => document.documentElement.lang), 'fr');
  await page.click('#settings-btn');
  await page.selectOption('#s-ui-lang', '');
  await page.click('#s-save');
  await page.waitForFunction(() => document.documentElement.lang === 'en');
  await context.close();
  const ctx2 = await browser.newContext({ locale: 'pt-PT' });
  const p2 = await ctx2.newPage();
  await p2.addInitScript((seed) => localStorage.setItem('updraft.settings.v2', JSON.stringify(seed)), settingsBlob());
  await p2.goto(srv.url);
  await p2.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await p2.evaluate(() => document.documentElement.lang), 'pt-BR', 'pt-PT falls back to pt-BR');
  await ctx2.close();
});

test('P2-2: Arabic is right-to-left, the settings button is left of the brand, the practice phone stays left-to-right', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale: 'ar' }) });
  assert.deepEqual(await lang(page), { lang: 'ar', dir: 'rtl' });
  const boxes = await page.evaluate(() => ({ brand: document.querySelector('.brand').getBoundingClientRect().x, settings: document.getElementById('settings-btn').getBoundingClientRect().x }));
  assert.ok(boxes.settings < boxes.brand, JSON.stringify(boxes));
  for (const id of ['phone-stack', 'photo-frame', 'camera-frame']) assert.equal(await page.locator(`#${id}`).getAttribute('dir'), 'ltr');
  assert.equal(await page.locator('#phone .ph-status').evaluate((e) => getComputedStyle(e).direction), 'ltr');
  assert.equal(await page.locator('#phone').evaluate((e) => getComputedStyle(e).direction), 'ltr');
  // the send arrow flips outside the phone
  assert.equal(await page.locator('#go-glyph').evaluate((e) => getComputedStyle(e).transform), 'matrix(-1, 0, 0, 1, 0, 0)');
  await context.close();
});

for (const [name, viewport] of [['360 px', { width: 360, height: 740 }], ['1280 px', { width: 1280, height: 800 }]]) {
  test(`P2-2: Arabic has no horizontal scroll at ${name} and CLS stays small`, async () => {
    const { page, context } = await open(browser, srv.url, { device: null, viewport, settings: settingsBlob({ uiLocale: 'ar' }) });
    await page.waitForTimeout(500);
    const m = await page.evaluate(() => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth }));
    assert.ok(m.sw <= m.cw, JSON.stringify(m));
    for (const sheet of ['settings-btn', 'apps-btn', 'install-btn']) {
      await page.click(`#${sheet}`);
      const d = await page.evaluate(() => { const o = document.querySelector('dialog[open]'); return { sw: o.scrollWidth, cw: o.clientWidth }; });
      assert.ok(d.sw <= d.cw + 1, `${sheet}: ${JSON.stringify(d)}`);
      await page.keyboard.press('Escape');
    }
    await context.close();
  });
}

test('P2-2: a point at x=40 lands in the left quarter of the practice phone in English and Arabic, at the same place', async () => {
  const where = {};
  for (const l of ['', 'ar']) {
    const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { uiLocale: l, pace: 'instant' }) });
    await routeModel(context, 'http://localhost:1234/**', ['point 40 300 "x"\ndone "ok"\n']);
    await run(page, 'point at the left');
    const r = await page.evaluate(() => { const c = document.querySelector('#overlay-phone .companion').getBoundingClientRect(); const p = document.getElementById('phone').getBoundingClientRect(); return { cx: c.x + c.width / 2, left: p.x, w: p.width }; });
    where[l || 'en'] = r;
    assert.ok(r.cx - r.left < r.w / 4, `${l}: ${JSON.stringify(r)}`);
    assert.ok(r.cx - r.left > 0);
    await context.close();
  }
  assert.ok(Math.abs((where.en.cx - where.en.left) - (where.ar.cx - where.ar.left)) <= 1.5, JSON.stringify(where));
});

for (const uiLocale of ['hi', 'ar']) {
  test(`P2-3: ${uiLocale}: with send off the "text Ava" chip ends Blocked with perm:send (the gate did not depend on the button's name); with send on it shows the pill`, async () => {
    const off = await open(browser, srv.url, { settings: settingsBlob({ uiLocale }) });
    await off.page.locator('#chips .chip').nth(1).click();
    const r = await waitResult(off.page);
    assert.equal(r.blocked.code, 'perm:send');
    assert.equal(r.blocked.cap, 'send');
    assert.equal(await off.page.locator('#blocked').isVisible(), true);
    assert.equal(await off.page.locator('#confirm').isHidden(), true);
    await off.context.close();
    const on = await open(browser, srv.url, { settings: settingsBlob({ uiLocale, permissions: recommendedPlus({ messages: ['send'] }), pace: 'fast' }) });
    await on.page.locator('#chips .chip').nth(1).click();
    await on.page.locator('#confirm:not([hidden])').waitFor();
    await on.page.click('#confirm-no');
    await waitResult(on.page);
    await on.context.close();
  });
}

test('P2-4: with send on, the confirmation pill in Hindi and Arabic is localised, names are in <bdi>, Allow is disabled for the arm delay, focus is on Cancel; the audit panel is localised while localStorage stays English', async () => {
  for (const uiLocale of ['hi', 'ar']) {
    const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ uiLocale, permissions: recommendedPlus({ messages: ['send'] }), pace: 'fast' }) });
    await page.locator('#chips .chip').nth(1).click();
    await page.locator('#confirm:not([hidden])').waitFor();
    const pill = await page.evaluate(() => ({
      title: document.getElementById('confirm-text').textContent,
      reason: document.getElementById('confirm-reason').textContent,
      origin: document.getElementById('confirm-origin').hidden,
      bdi: [...document.querySelectorAll('#confirm-text bdi, #confirm-reason bdi')].map((b) => b.textContent),
      yesDisabled: document.getElementById('confirm-yes').disabled,
      focus: document.activeElement.id,
      allow: document.getElementById('confirm-yes').textContent,
      cancel: document.getElementById('confirm-no').textContent,
      dir: document.documentElement.dir,
    }));
    assert.equal(pill.focus, 'confirm-no');
    assert.equal(pill.yesDisabled, true, 'Allow stays disabled for the arm delay');
    assert.ok(pill.bdi.length >= 1, 'names are wrapped in <bdi>');
    assert.doesNotMatch(pill.title, /^Tap /, `${uiLocale}: the title is not English: ${pill.title}`);
    assert.doesNotMatch(pill.reason, /^Asks first/, `${uiLocale}: the reason is not English`);
    assert.ok(!/[A-Za-z]{4,}/.test(pill.cancel), `${uiLocale}: Cancel is localised: ${pill.cancel}`);
    assert.ok(!/Allow once/.test(pill.allow));
    await page.waitForTimeout(900);
    assert.equal(await page.locator('#confirm-yes').isDisabled(), false, 'armed after the delay');
    await page.click('#confirm-no');
    await waitResult(page);
    // Activity: the labels are localised; the stored entries are English.
    await page.click('#apps-btn');
    const shown = await page.locator('#apps-body .activity').first().textContent();
    assert.doesNotMatch(shown, /Declined|Refused|Ran\b/, `${uiLocale}: outcome words are localised: ${shown}`);
    const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('updraft.audit.v1')));
    assert.ok(stored.length > 0);
    assert.ok(stored.every((e) => /^[\x20-\x7E]*$/.test(`${e.desc.replace(/"[^"]*"/g, '')}${e.outcome}${e.verb}`)), `${uiLocale}: stored audit entries stay English: ${JSON.stringify(stored[0])}`);
    assert.ok(stored.some((e) => e.outcome === 'declined'));
    await context.close();
  }
});

test('P2-4: the authorship line shows for text the model wrote, localised', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { uiLocale: 'es', permissions: recommendedPlus({ messages: ['send'] }), pace: 'instant' }) });
  await page.evaluate(() => { const p = window.updraft.phone; p.open('messages'); p.push({ app: 'messages', view: 'thread', who: 'Ava Martin' }); });
  await context.route('http://localhost:1234/**', async (route) => {
    const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' };
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    const body = JSON.parse(route.request().postData());
    const table = body.messages.at(-1).content;
    const field = /#(\d+) textfield "[^"]*Mensaje"/.exec(table)?.[1] || /#(\d+) textfield/.exec(table)?.[1];
    const send = /#(\d+) button "Enviar"/.exec(table)?.[1];
    const reply = `type #${field} "paga todo ahora"\ntap #${send}\n`;
    return route.fulfill({ status: 200, headers: { ...cors, 'content-type': 'text/event-stream' }, body: `data: ${JSON.stringify({ choices: [{ delta: { content: reply } }] })}\n\ndata: [DONE]\n\n` });
  });
  start(page, 'responde a Ava').catch(() => {});
  await page.locator('#confirm:not([hidden])').waitFor();
  assert.equal(await page.locator('#confirm-origin').isVisible(), true);
  assert.equal(await text(page, '#confirm-origin'), 'Este texto lo escribió el modelo, no tú. Léelo antes de permitir.');
  assert.match(await text(page, '#confirm-text'), /^Tocar botón "Enviar"\?$/);
  assert.match(await text(page, '#confirm-reason'), /^Pregunta antes porque "Enviar" envía un mensaje\.$/);
  await page.click('#confirm-no');
  await context.close();
});

test('P1 residual (a): bidi controls in the preview are shown as visible markers, never obeyed, and the preview is isolated', async () => {
  const { page, context } = await open(browser, srv.url, { settings: customModelSettings('x', { permissions: recommendedPlus({ messages: ['send'] }), pace: 'instant' }) });
  await page.evaluate(() => {
    const p = window.updraft.phone;
    p.open('messages');
    p.push({ app: 'messages', view: 'thread', who: 'Ava Martin' });
    p.state.drafts['Ava Martin'] = 'ok \u202Egnp.exe \u2066x\u2069 \u200F';
    p.render();
  });
  await context.route('http://localhost:1234/**', async (route) => {
    const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' };
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    const send = /#(\d+) button "Send"/.exec(JSON.parse(route.request().postData()).messages.at(-1).content)?.[1];
    return route.fulfill({ status: 200, headers: { ...cors, 'content-type': 'text/event-stream' }, body: `data: ${JSON.stringify({ choices: [{ delta: { content: `tap #${send}\n` } }] })}\n\ndata: [DONE]\n\n` });
  });
  start(page, 'send it').catch(() => {});
  await page.locator('#confirm:not([hidden])').waitFor();
  const pv = await page.locator('#confirm-preview').evaluate((e) => ({ text: e.textContent, dir: e.getAttribute('dir'), bidi: getComputedStyle(e).unicodeBidi }));
  assert.match(pv.text, /⟦RLO⟧gnp\.exe ⟦LRI⟧x⟦PDI⟧ ⟦RLM⟧/);
  assert.doesNotMatch(pv.text, /[\u202A-\u202E\u2066-\u2069\u200E\u200F\u061C]/, 'no raw bidi control in the preview');
  assert.equal(pv.dir, 'auto');
  assert.equal(pv.bidi, 'isolate');
  await page.click('#confirm-no');
  await context.close();
});

test('P2-5/P2-11: the recogniser language follows the setting; an unavailable language does not start, says so and focuses the box; the mic toggles by click and by keyboard', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ speechLang: 'es-MX' }) });
  await page.evaluate(() => {
    window.__rec = [];
    window.__avail = [];
    class R {
      constructor() { this.lang = ''; window.__rec.push(this); }
      start() { window.__started = (window.__started || 0) + 1; }
      stop() { setTimeout(() => this.onend && this.onend(), 0); }
      abort() { setTimeout(() => this.onend && this.onend(), 0); }
      static async available(o) { window.__avail.push(o); return o.langs[0] === 'hi-IN' ? 'unavailable' : 'available'; }
    }
    window.SpeechRecognition = R;
  });
  // The mic checks window.SpeechRecognition at click time.
  await page.click('#mic');
  await page.waitForFunction(() => window.__rec.length === 1);
  assert.equal(await page.evaluate(() => window.__rec[0].lang), 'es-MX');
  assert.deepEqual(await page.evaluate(() => window.__avail[0]), { langs: ['es-MX'], processLocally: false });
  assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'true');
  assert.equal(await page.getAttribute('#mic', 'aria-label'), 'Stop listening');
  await page.click('#mic'); // toggle off
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false');
  assert.equal(await page.getAttribute('#mic', 'aria-label'), 'Start listening');
  // keyboard: Enter and Space always toggle
  await page.focus('#mic');
  await page.keyboard.press('Enter');
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'true');
  await page.keyboard.press('Space');
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false');
  // an unavailable language
  await page.click('#settings-btn');
  await page.selectOption('#s-speech-lang', 'hi-IN');
  await page.click('#s-save');
  await page.waitForFunction(() => !document.getElementById('settings').open);
  await page.waitForTimeout(150);
  const before = await page.evaluate(() => window.__rec.length);
  await page.click('#mic');
  await page.waitForFunction(() => document.getElementById('bubble').textContent.startsWith('Voice input is not available for'));
  assert.match(await text(page, '#bubble'), /^Voice input is not available for .+ in this browser\./);
  assert.equal(await page.evaluate(() => document.activeElement.id), 'ask');
  assert.equal(await page.evaluate(() => window.__rec.length), before, 'no recogniser was created');
  assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'false');
  await context.close();
});

test('P2-11: hold mode keeps press-and-hold; toggle mode ignores a bare pointer press', async () => {
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ micMode: 'hold' }) });
  await page.evaluate(() => {
    window.__rec = [];
    class R { constructor() { window.__rec.push(this); } start() {} stop() { setTimeout(() => this.onend && this.onend(), 0); } abort() { this.stop(); } }
    window.SpeechRecognition = R;
  });
  await page.locator('#mic').dispatchEvent('pointerdown', { pointerId: 1 });
  await page.waitForFunction(() => window.__rec.length === 1);
  assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'true');
  await page.locator('#mic').dispatchEvent('pointerup', { pointerId: 1 });
  await page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false');
  await page.click('#settings-btn');
  await page.selectOption('#s-mic-mode', 'toggle');
  await page.click('#s-save');
  await page.waitForTimeout(150);
  await page.locator('#mic').dispatchEvent('pointerdown', { pointerId: 2 });
  await page.waitForTimeout(100);
  assert.equal(await page.evaluate(() => window.__rec.length), 1, 'toggle mode does not start on a bare pointerdown');
  await context.close();
});

test('P2-15: early commands run while the person is still speaking; open does not', async () => {
  // This is the path of the setting `stream: false` (today's behaviour, docs/REALTIME-VOICE-SPEC.md 3). With streaming on, which is the
  // default, the utterance ends by itself after 350 ms and tests/e2e/voice-stream.e2e.test.mjs holds the same rules.
  const { page, context } = await open(browser, srv.url, { settings: settingsBlob({ stream: false }) });
  await page.evaluate(() => {
    window.__rec = [];
    class R { constructor() { window.__rec.push(this); } start() {} stop() { setTimeout(() => this.onend && this.onend(), 0); } abort() { setTimeout(() => this.onend && this.onend(), 0); } }
    window.SpeechRecognition = R;
  });
  await page.click('#mic');
  await page.waitForFunction(() => window.__rec.length === 1);
  await page.evaluate(() => window.__rec[0].onresult({ results: [Object.assign([{ transcript: 'scroll down' }], { isFinal: false })] }));
  const r = await waitResult(page);
  assert.equal(r.instant, true);
  assert.equal(r.ok, true);
  await page.waitForTimeout(200);
  const runs = await page.locator('#steps > li').count();
  assert.ok(runs <= 4, `ran once (steps: ${runs})`);
  await page.evaluate(() => { delete document.body.dataset.lastResult; });
  await page.click('#mic');
  await page.waitForFunction(() => window.__rec.length === 2);
  await page.evaluate(() => window.__rec[1].onresult({ results: [Object.assign([{ transcript: 'open messages' }], { isFinal: false })] }));
  await page.waitForTimeout(600);
  assert.equal(await page.evaluate(() => document.body.dataset.lastResult || null), null, 'open messages waits for the final transcript');
  await context.close();
});

test('P2-6: instant commands in Spanish and Arabic run with no model', async () => {
  const es = await open(browser, srv.url, { settings: settingsBlob({ uiLocale: 'es' }) });
  let r = await run(es.page, 'desplázate hacia abajo');
  assert.equal(r.instant, true);
  r = await run(es.page, 'abre mensajes');
  assert.equal(r.instant, true);
  assert.deepEqual((await phoneState(es.page)).stack.at(-1), { app: 'messages' });
  r = await run(es.page, 'atrás');
  assert.equal(r.instant, true);
  await es.context.close();
  const ar = await open(browser, srv.url, { settings: settingsBlob({ uiLocale: 'ar' }) });
  r = await run(ar.page, 'افتح الرسائل');
  assert.equal(r.instant, true);
  assert.deepEqual((await phoneState(ar.page)).stack.at(-1), { app: 'messages' });
  r = await run(ar.page, 'مرر للأسفل ٣');
  assert.equal(r.instant, true);
  await ar.context.close();
});

test('P2-12: remember on: the blob has keys {} and a keysEnc object, the raw key is nowhere in localStorage, a routed call carries the key; deleting the database forgets it without an error', async () => {
  const KEY = 'sk-test-key-VAULT-123456';
  const { page, context, errors } = await open(browser, srv.url, { settings: customModelSettings('x') });
  const bodies = [];
  await routeModel(context, 'http://localhost:1234/**', ['say "hi"\ndone "ok"\n'], bodies);
  await page.click('#settings-btn');
  await page.fill('#s-key', KEY);
  await page.check('#s-remember');
  await page.waitForFunction(() => !!JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  await page.click('#s-save');
  await page.waitForTimeout(300);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const blob = await page.evaluate(() => localStorage.getItem('updraft.settings.v2'));
  const j = JSON.parse(blob);
  assert.deepEqual(j.keys, {});
  assert.deepEqual(Object.keys(j.keysEnc).sort(), ['ct', 'iv', 'v']);
  assert.equal(blob.includes(KEY), false);
  const all = await page.evaluate(() => JSON.stringify({ ...localStorage }));
  assert.equal(all.includes(KEY), false, 'the raw key appears nowhere in localStorage');
  await run(page, 'say hi');
  assert.equal(bodies[0].headers.authorization, `Bearer ${KEY}`);
  // The wrapping key really is non-extractable.
  const ex = await page.evaluate(async () => {
    const db = await new Promise((res, rej) => { const r = indexedDB.open('updraft'); r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });
    const key = await new Promise((res) => { const q = db.transaction('vault').objectStore('vault').get('wrap'); q.onsuccess = () => res(q.result); });
    db.close();
    try { await crypto.subtle.exportKey('raw', key); return 'exported'; } catch { return { extractable: key.extractable, algorithm: key.algorithm.name }; }
  });
  assert.deepEqual(ex, { extractable: false, algorithm: 'AES-GCM' });
  // Delete the database: the key is gone, the app starts, nothing is shown as an error.
  await page.evaluate(() => new Promise((res, rej) => { const r = indexedDB.deleteDatabase('updraft'); r.onsuccess = () => res(); r.onerror = () => rej(r.error); r.onblocked = () => res(); }));
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), '');
  assert.equal(await page.locator('#bubble').isHidden(), true, 'no error notice');
  assert.deepEqual(errors, []);
  await context.close();
});

test('P2-12: a schema 4 blob with a plaintext key is sealed on start and the plaintext is gone', async () => {
  const KEY = 'sk-old-plain-key-987654';
  const old = { ...settingsBlob({ provider: 'openai', rememberKeys: true, keys: { openai: KEY } }), schema: 4, language: 'fr-FR' };
  delete old.uiLocale; delete old.speechLang; delete old.theme; delete old.micMode; delete old.speechRate; delete old.magnifier; delete old.keysEnc;
  const { page, context, errors } = await open(browser, srv.url, { settings: old });
  await page.waitForFunction(() => !!JSON.parse(localStorage.getItem('updraft.settings.v2')).keysEnc);
  const blob = await page.evaluate(() => localStorage.getItem('updraft.settings.v2'));
  assert.equal(blob.includes(KEY), false);
  const s = JSON.parse(blob);
  assert.equal(s.schema, 6);
  assert.equal(s.speechLang, 'fr-FR');
  assert.equal('language' in s, false);
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), KEY);
  assert.deepEqual(errors, []);
  await context.close();
});

test('P2-12: when IndexedDB is unavailable the key stays for this visit, remember goes off and a notice says so', async () => {
  const KEY = 'sk-no-idb-key-111111';
  const context = await browser.newContext();
  const page = await context.newPage();
  await page.addInitScript((seed) => {
    if (!localStorage.getItem('updraft.settings.v2')) localStorage.setItem('updraft.settings.v2', JSON.stringify(seed));
    Object.defineProperty(window, 'indexedDB', { get() { return undefined; } });
  }, { ...settingsBlob({ provider: 'openai', rememberKeys: true, keys: { openai: KEY } }), schema: 4 });
  await page.goto(srv.url);
  await page.waitForFunction(() => document.body.dataset.ready === '1');
  const s = await readSettings(page);
  assert.equal(s.rememberKeys, false);
  assert.equal(JSON.stringify(s).includes(KEY), false);
  assert.equal(await text(page, '#bubble'), 'This browser cannot store keys safely, so your key is kept for this visit only.');
  await page.click('#settings-btn');
  assert.equal(await page.inputValue('#s-key'), KEY);
  await context.close();
});

test('P1 residual (c): the /share POST is accepted from a browser-initiated or same-origin request and ignored when another site posts it', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1' && !!navigator.serviceWorker.controller);
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');
  const cached = () => page.evaluate(async () => { const c = await caches.open('updraft-share'); return (await c.keys()).length; });
  // 1. Another site submits a form at /share: with its own Origin, and with Referrer-Policy: no-referrer (Origin: null).
  for (const meta of ['', '<meta name="referrer" content="no-referrer">']) {
    const other = http.createServer((q, r) => { r.setHeader('content-type', 'text/html'); r.end(`<!doctype html><head>${meta}</head><form id=f method=post action="${srv.url}share" enctype="multipart/form-data"><input type=file name=image id=i></form>`); });
    await new Promise((r) => other.listen(0, '127.0.0.1', r));
    const evil = await context.newPage();
    await evil.goto(`http://127.0.0.1:${other.address().port}/`);
    await evil.setInputFiles('#i', { name: 'x.png', mimeType: 'image/png', buffer: png });
    await Promise.all([evil.waitForURL(`${srv.url}**`), evil.evaluate(() => document.getElementById('f').submit())]);
    await evil.waitForTimeout(300);
    assert.equal(await cached(), 0, `a cross-origin submission stored nothing (${meta || 'default referrer policy'})`);
    assert.doesNotMatch(evil.url(), /shared=1/, 'and did not open the app on a shared image');
    other.close();
    await evil.close();
  }
  // 2. A request the app can tell is its own (same-origin fetch, Origin = this origin) is read; a browser-initiated
  //    share-sheet POST has no Origin and is read the same way (the header logic is unit-tested in shell.test.mjs).
  const status = await page.evaluate(async (b64) => {
    const fd = new FormData();
    fd.append('image', new File([Uint8Array.from(atob(b64), (c) => c.charCodeAt(0))], 'ok.png', { type: 'image/png' }));
    const r = await fetch('share', { method: 'POST', body: fd });
    return r.status;
  }, png.toString('base64'));
  assert.equal(status, 200);
  assert.equal(await cached(), 1, 'the shared image was kept');
  // 3. Opening the app on it shows the screenshot (still needing an app declaration).
  await page.goto(`${srv.url}?shared=1`);
  await page.waitForFunction(() => document.body.dataset.surface === 'photo' && !!document.getElementById('photo').getAttribute('src'));
  assert.equal(await cached(), 0, 'the image is consumed once');
  assert.equal(await page.evaluate(() => document.getElementById('photo-app').value), '');
  await context.close();
});

test('the Settings footer shows the version and the build digest the page is running', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => navigator.serviceWorker.ready);
  await page.reload();
  await page.waitForFunction(() => document.body.dataset.ready === '1' && !!navigator.serviceWorker.controller);
  await page.click('#settings-btn');
  await page.waitForFunction(() => /build [0-9a-f]{12}/.test(document.getElementById('s-version').textContent));
  const t = await text(page, '#s-version');
  assert.match(t, /^Updraft 1\.5\.1 · build [0-9a-f]{12}$/);
  const sw = await (await fetch(`${srv.url}sw.js`)).text();
  assert.ok(sw.includes(`SHELL_DIGEST = "${/build ([0-9a-f]{12})/.exec(t)[1]}"`));
  await context.close();
});

test('a schema 4 blob (P1) starts, migrates to 6 and keeps its settings', async () => {
  const old = { ...settingsBlob({ mode: 'guide', pace: 'slow' }), schema: 4, language: 'es-MX' };
  delete old.uiLocale; delete old.speechLang; delete old.theme; delete old.micMode; delete old.speechRate; delete old.magnifier; delete old.keysEnc;
  const { page, context, errors } = await open(browser, srv.url, { settings: old });
  const s = await readSettings(page);
  assert.equal(s.schema, 6);
  assert.equal(s.mode, 'guide');
  assert.equal(s.pace, 'slow');
  assert.equal(s.speechLang, 'es-MX', 'the old language setting became the speech language');
  assert.deepEqual(errors, []);
  await context.close();
});
