// P1-2: Trusted Types are enforced in Chromium, and the app runs with zero violations.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, run, start, waitResult, settingsBlob, recommendedPlus } from './helpers.mjs';
import { cspFor } from '../../scripts/headers.mjs';

const go = (page, task) => { start(page, task).catch(() => {}); };
let srv;
let browser;
before(async () => { srv = await startServer(); browser = await chromium.launch(); });
after(async () => { await browser?.close(); await srv?.close(); });

test('the response header and the meta policy both carry require-trusted-types-for and the one policy name', async () => {
  const res = await fetch(srv.url);
  const csp = res.headers.get('content-security-policy');
  assert.ok(csp.includes("require-trusted-types-for 'script'"));
  assert.ok(csp.includes('trusted-types updraft-phone'));
  // A release build adds the hash of its import map to script-src (P2-13); nothing else may differ.
  assert.equal(csp.replace(/ 'sha256-[A-Za-z0-9+/=]+'/, ''), cspFor({ meta: false }));
  const html = await res.text();
  assert.ok(html.includes("require-trusted-types-for 'script'; trusted-types updraft-phone"));
});

test('enforced: a string into innerHTML throws, a duplicate or foreign policy cannot be created', async () => {
  const { page, context } = await open(browser, srv.url);
  const r = await page.evaluate(() => {
    const out = {};
    try { document.createElement('div').innerHTML = '<img src=x onerror=1>'; out.inner = 'no throw'; } catch (e) { out.inner = e.name; }
    try { document.createElement('div').insertAdjacentHTML('beforeend', '<b>x</b>'); out.adj = 'no throw'; } catch (e) { out.adj = e.name; }
    try { document.createElement('iframe').srcdoc = '<p>x</p>'; out.srcdoc = 'no throw'; } catch (e) { out.srcdoc = e.name; }
    try { trustedTypes.createPolicy('updraft-phone', {}); out.dup = 'no throw'; } catch (e) { out.dup = e.name; }
    try { trustedTypes.createPolicy('other', {}); out.other = 'no throw'; } catch (e) { out.other = e.name; }
    try { const s = document.createElement('script'); s.src = 'data:text/javascript,1'; out.script = 'no throw'; } catch (e) { out.script = e.name; }
    return out;
  });
  assert.equal(r.inner, 'TypeError');
  assert.equal(r.adj, 'TypeError');
  assert.equal(r.srcdoc, 'TypeError');
  assert.equal(r.dup, 'TypeError');
  assert.equal(r.other, 'TypeError');
  assert.equal(r.script, 'TypeError');
  await context.close();
});

test('a full demo run, a hostile text and every panel: zero violations and zero console errors', async () => {
  const { page, context, errors } = await open(browser, srv.url, { settings: settingsBlob({ permissions: recommendedPlus({ messages: ['send'] }) }) });
  go(page, 'text Ava saying <img src=x onerror=alert(1)>');
  await page.locator('#confirm').waitFor({ state: 'visible' });
  await page.waitForFunction(() => !document.getElementById('confirm-yes').disabled);
  await page.locator('#confirm-yes').click();
  const r = await waitResult(page);
  assert.equal(r.ok, true);
  assert.equal(await page.locator('#phone img').count(), 0);
  // the thread shows the literal string as text
  assert.match(await page.locator('#phone').textContent(), /<img src=x onerror=alert\(1\)>/);
  await page.waitForFunction(() => !document.body.classList.contains('running'));
  // every panel and dialog
  for (const [btn, dlg] of [['#settings-btn', '#settings'], ['#apps-btn', '#apps'], ['#install-btn', '#install']]) {
    await page.click(btn);
    await page.locator(`${dlg}[open]`).waitFor();
    await page.keyboard.press('Escape');
    await page.waitForFunction((d) => !document.querySelector(d).open, dlg);
  }
  await page.click('#tab-photo');
  await page.click('#tab-phone');
  await run(page, 'turn on dark mode');
  assert.deepEqual(await page.evaluate(() => window.__csp), [], 'no CSP or Trusted Types violation');
  assert.deepEqual(errors, []);
  await context.close();
});

test('renderSafe strips what the phone never emits: tags, on* handlers, style, href, src', async () => {
  const { page, context } = await open(browser, srv.url);
  const out = await page.evaluate(async () => {
    const { renderSafe, ALLOWED_TAGS } = window.updraft.lib;
    const root = document.createElement('div');
    renderSafe(root, '<img src=x onerror=1><script>window.__x=1</script><iframe src="//e.test"></iframe><svg onload=1></svg><b onclick="x()" style="color:red" href="//e" data-keep="1">hi</b><a href="javascript:1">l</a><button formaction="//e" data-action="open">b</button>');
    return { html: root.innerHTML, x: window.__x ?? null, tags: [...ALLOWED_TAGS] };
  }).catch((e) => ({ err: e.message }));
  // Reading innerHTML is allowed (it is the write that is a sink).
  assert.equal(out.x, null);
  assert.ok(!/img|script|iframe|svg|<a /.test(out.html), out.html);
  assert.ok(!/onclick|style=|href=|formaction/.test(out.html), out.html);
  assert.match(out.html, /<b data-keep="1">hi<\/b>/);
  assert.match(out.html, /<button data-action="open">b<\/button>/);
  await context.close();
});

test('a note that looks like markup is shown as text', async () => {
  const { page, context } = await open(browser, srv.url);
  await page.evaluate(() => {
    const p = window.updraft.phone;
    p.state.notes = [{ id: 1, text: '<script>x</script><b onclick=x>hi</b>' }];
    p.open('notes');
  });
  assert.match(await page.locator('#phone').textContent(), /<script>x<\/script><b onclick=x>hi<\/b>/);
  assert.equal(await page.locator('#phone script').count(), 0);
  assert.equal(await page.locator('#phone [onclick]').count(), 0);
  assert.deepEqual(await page.evaluate(() => window.__csp), []);
  await context.close();
});
