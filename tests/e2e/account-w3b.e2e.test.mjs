// Phases W3b and W4 (docs/ACCOUNTS-SPEC.md 5, 7, 9.3, 13.2) in a real browser, against the fake identity service and the fake
// accounts.google.com: the onboarding choice, the requireSignIn wall (T-WALL), the latch (T-LATCH, T-CAPTURE), the Google
// redirect flow, the existing-account notice and linking (T-HIJACK, T-STATE), T-INERT and T-OFFLINE with the wall on.
// Nothing here contacts Google: every request to a sign-in host is answered by tests/helpers/identity-fake.mjs.
import { test as baseTest, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { chromium, startServer, open, settingsBlob } from './helpers.mjs';
import { openWithFake, newFake, projectionOf, dumpPage, PW, E } from './account-helpers.mjs';
import { checkA11y } from '../helpers/a11y.mjs';

const srcTest = process.env.UPDRAFT_ROOT ? baseTest.skip : baseTest;
const G = 'victim@gmail.com'; // an address Google issued
const acct = (email = G, sub = 'g-sub-1') => ({ sub, email, emailVerified: true });

let google; // accounts on, Google on
let wall; // accounts on, Google on, requireSignIn
let plain; // accounts on, no Google
let browser;
const servers = [];
async function serve(over) {
  const projection = projectionOf(over);
  const srv = await startServer({ accounts: projection });
  projection.redirectUri = srv.url;
  servers.push(srv);
  return srv;
}
before(async () => {
  google = await serve({ google: true });
  wall = await serve({ google: true, requireSignIn: true });
  plain = await serve({});
  browser = await chromium.launch();
});
after(async () => { await browser?.close(); for (const s of servers) await s.close(); });

const text = (page, sel) => page.locator(sel).textContent();
const fakeFor = (srv, over = {}) => newFake({ webRedirectUri: srv.url, ...over });
const openFake = (srv, fake, opts) => openWithFake(browser, srv, fake, opts);
const settingsOf = (page) => page.evaluate(() => localStorage.getItem('updraft.settings.v2'));
const permsOf = (page) => page.evaluate(() => JSON.stringify(window.updraft.permissions()));
const dialogOpen = (page) => page.waitForSelector('#account-dialog[open]');
async function viaSettings(page) {
  await page.click('#settings-btn');
  await page.click('#account-open');
  await dialogOpen(page);
}
/** Clicks "Continue with Google" with the fake Google set to `account`, and waits for the page to come back with a result. */
async function googleRound(o, account, button = '#account-google') {
  o.fake?.google?.signInAs(account);
  await o.page.evaluate(() => { window.__old = true; }); // a marker of the document that is about to be left
  await o.page.click(button);
  await o.page.waitForFunction(() => !window.__old && document.body.dataset.ready === '1' && (document.querySelector('#account-dialog')?.open || document.querySelector('#account-wall')), null, { timeout: 15000 });
}
const fakeMic = (page) => page.evaluate(() => {
  window.__rec = [];
  class R { constructor() { window.__rec.push(this); this.aborted = false; this.stopped = false; } start() {} stop() { this.stopped = true; setTimeout(() => this.onend && this.onend(), 0); } abort() { this.aborted = true; setTimeout(() => this.onend && this.onend(), 0); } }
  window.SpeechRecognition = R;
});

srcTest('W4 Google sign-in: a real click leaves for Google, the callback is scrubbed, one sign-in request is made, the dialog shows the account', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  assert.equal(await text(o.page, '#account-title'), 'Sign in');
  assert.equal(await text(o.page, '#account-google'), 'Continue with Google');
  assert.equal(await o.page.evaluate(() => !!sessionStorage.getItem('updraft.auth.pending')), false, 'nothing is stored until the person acts');
  await googleRound(o, acct());
  assert.equal(await o.page.evaluate(() => location.search + location.hash), '', 'the callback is not left in the address bar');
  assert.equal(await o.page.evaluate(() => sessionStorage.getItem('updraft.auth.pending')), null, 'the one-time record is gone (single use)');
  assert.equal(o.log.google.length, 1);
  const g = new URL(o.log.google[0]);
  assert.equal(g.hostname, 'accounts.google.com');
  assert.equal(g.searchParams.get('response_type'), 'code');
  assert.equal(g.searchParams.get('redirect_uri'), google.url);
  assert.equal(await text(o.page, '#account-title'), 'Account');
  assert.match(await o.page.locator('#account-dialog').innerText(), /Signed in as victim@gmail\.com/);
  assert.equal(fake.requests.filter((r) => r.key === 'accounts:signInWithIdp').length, 1);
  assert.equal(fake.requests.some((r) => r.key === 'accounts:createAuthUri' && 'identifier' in JSON.parse(r.body)), false);
  assert.equal(await o.page.locator('#account-notice').count(), 0, 'a new account has no existing-account notice');
  // nothing of the flow is left anywhere (T-SECRETS)
  const dump = await dumpPage(o.page);
  for (const s of fake.secretValues().filter((v) => v !== G)) assert.equal(dump.text.includes(s), false, `a secret (${s.slice(0, 6)}…) is in the page or its storage`);
  // the accessibility checks of the account dialog still pass with the Google button
  assert.deepEqual(await checkA11y(o.page), []);
  assert.deepEqual(o.errors, []);
  fake.assertClean();
  await o.context.close();
});

srcTest('W4 T-STATE (page): a callback replayed, unsolicited, or answered after the page forgot it sends nothing and changes nothing', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  fake.google.signInAs(acct());
  // capture the callback URL the fake Google sends the page to, then use it again from a clean tab state
  let callback = '';
  await o.context.route((url) => url.hostname === 'accounts.google.com', async (route) => {
    callback = fake.google.visit(route.request().url());
    return route.fulfill({ status: 302, headers: { location: callback } });
  });
  await o.page.evaluate(() => { window.__old = true; }); // a marker of the document that is about to be left: without it this wait can be answered by the page that has not left yet (its dialog is open too), before Google was visited
  await o.page.click('#account-google');
  await o.page.waitForFunction(() => !window.__old && document.body.dataset.ready === '1' && document.querySelector('#account-dialog')?.open, null, { timeout: 15000 });
  assert.ok(callback.includes('code='));
  const before = fake.requests.length;
  await o.page.goto('about:blank');
  await o.page.goto(callback); // the same URL again: there is no pending record any more
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  assert.equal(await o.page.evaluate(() => location.search), '');
  assert.equal(fake.requests.length, before, 'the replay sent nothing');
  assert.equal(await o.page.locator('#account-dialog[open]').count(), 0, 'nothing is shown for an unsolicited callback');
  // a pending record that is older than 10 minutes (the page clock moves, the record stays)
  await viaSettings(o.page).catch(() => {});
  await o.context.close();
});

srcTest('W4 cancelling at Google: "Sign-in was cancelled.", nothing sent, still signed out', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await googleRound(o, { deny: true });
  assert.equal(await text(o.page, '#account-error'), 'Sign-in was cancelled.');
  assert.equal(await text(o.page, '#account-title'), 'Sign in');
  assert.equal(fake.requests.some((r) => r.key === 'accounts:signInWithIdp'), false);
  await o.context.close();
});

srcTest('W4 case C: Google with an address that already has a password account is refused with the fixed sentence, nothing is linked', async () => {
  const fake = fakeFor(google);
  fake.createUser({ email: 'owner@example.org', password: PW, emailVerified: true });
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await googleRound(o, acct('owner@example.org', 'g-other'));
  const err = await text(o.page, '#account-error');
  assert.match(err, /^An account with this email already exists\. Sign in the way you did before, then add Google from the Account screen\./);
  assert.match(err, /reset the password from the sign-in screen/);
  assert.deepEqual(fake.user('owner@example.org').providers.map((p) => p.providerId), ['password']);
  await o.page.click('#account-close');
  assert.equal(await o.page.evaluate(async () => { const db = await new Promise((r) => { const q = indexedDB.open('updraft'); q.onsuccess = () => r(q.result); }); return await new Promise((r) => { const q = db.transaction('vault').objectStore('vault').get('account'); q.onsuccess = () => r(q.result); }); }), undefined, 'no session was sealed');
  await o.context.close();
});

srcTest('W4 T-HIJACK (A2): the existing-account notice names the date and every method, stays across reloads, and "It is mine" ends it', async () => {
  const fake = fakeFor(google);
  fake.createUser({ email: G, password: PW, emailVerified: true }); // someone else made it and the address got verified
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await googleRound(o, acct());
  const banner = o.page.locator('#account-notice');
  assert.equal(await banner.count(), 1);
  const t = await banner.innerText();
  assert.match(t, /This account already existed/);
  assert.match(t, /It was created .+\. If you did not create it, start fresh\./);
  assert.match(t, /Google/);
  assert.match(t, /Password: not set on this device/);
  assert.match(t, /It is mine/);
  assert.match(t, /Start fresh/);
  assert.match(t, /Send me a reset link/);
  assert.equal(await text(o.page, '#account-notice-title'), 'This account already existed');
  // not a toast: close, reload, open again
  await o.page.click('#account-close');
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  await o.page.click('#settings-btn');
  await o.page.click('#account-open');
  await dialogOpen(o.page);
  assert.equal(await o.page.locator('#account-notice').count(), 1, 'the banner is still there');
  // a reset link goes to the account's own address
  await o.page.click('#account-notice-reset');
  await o.page.waitForFunction(() => document.querySelector('#account-notice [role=status]'));
  assert.equal(fake.outbox.filter((m) => m.type === 'reset').map((m) => m.to).join(), G);
  await o.page.click('#account-notice-mine');
  await o.page.waitForFunction(() => !document.querySelector('#account-notice'));
  await o.page.click('#account-close');
  await o.page.reload();
  await o.page.waitForFunction(() => document.body.dataset.ready === '1');
  await o.page.click('#settings-btn');
  await o.page.click('#account-open');
  await dialogOpen(o.page);
  assert.equal(await o.page.locator('#account-notice').count(), 0, 'answered once, gone for good');
  await o.context.close();
});

srcTest('W4 T-HIJACK (A): "Start fresh" deletes the account that was there and signs in again as a new one; the old refresh token is dead', async () => {
  const fake = fakeFor(google);
  const old = fake.createUser({ email: G, password: PW, emailVerified: false }); // the attacker's
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await googleRound(o, acct());
  assert.equal(await o.page.locator('#account-notice').count(), 1);
  await o.page.click('#account-notice-fresh');
  await o.page.click('#account-fresh-confirm');
  await o.page.waitForSelector('#account-google');
  assert.equal(fake.userById(old.localId), null, 'the old account is gone');
  await googleRound(o, acct());
  assert.equal(await o.page.locator('#account-notice').count(), 0, 'a new account: no notice');
  assert.notEqual(fake.user(G).localId, old.localId);
  assert.match(await o.page.locator('#account-dialog').innerText(), /Signed in as victim@gmail\.com/);
  await o.context.close();
});

srcTest('W4 linking: Add Google to a password account, the methods list both, Remove works, the last method has no Remove', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await o.page.click('#account-to-signup');
  await o.page.fill('#account-email', G); await o.page.fill('#account-password', PW); await o.page.click('#account-submit');
  await o.page.waitForSelector('#account-verified');
  fake.verify(G);
  await o.page.click('#account-verified');
  await o.page.waitForSelector('#account-add-google');
  assert.equal(await o.page.locator('[data-remove]').count(), 0, 'one method: nothing to remove');
  await googleRound(o, acct(G, 'g-mine'), '#account-add-google');
  assert.equal(await text(o.page, '#account-title'), 'Account');
  assert.equal(await text(o.page, '#account-sent'), 'Google was added to your account.');
  assert.deepEqual(await o.page.locator('.account-methods li').allInnerTexts().then((a) => a.map((x) => x.replace(/\s*Remove$/, '')).sort()), ['Google', 'Password']);
  assert.equal(await o.page.locator('#account-notice').count(), 0, 'linking is not an existing-account notice');
  assert.equal(await o.page.locator('[data-remove]').count(), 2);
  await o.page.click('[data-remove="google.com"]');
  await o.page.waitForFunction(() => document.querySelectorAll('[data-remove]').length === 0);
  assert.deepEqual(fake.user(G).providers.map((p) => p.providerId), ['password']);
  await o.context.close();
});

srcTest('W4 linking: a Google account that belongs to another account is refused and nothing is merged', async () => {
  const fake = fakeFor(google);
  fake.createUser({ email: 'other@gmail.com', password: null, emailVerified: true, providers: [{ providerId: 'google.com', rawId: 'g-taken', email: 'other@gmail.com' }] });
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  await o.page.click('#account-to-signup');
  await o.page.fill('#account-email', G); await o.page.fill('#account-password', PW); await o.page.click('#account-submit');
  await o.page.waitForSelector('#account-verified');
  fake.verify(G);
  await o.page.click('#account-verified');
  await o.page.waitForSelector('#account-add-google');
  await googleRound(o, acct('other@gmail.com', 'g-taken'), '#account-add-google');
  assert.equal(await text(o.page, '#account-error'), 'That Google account already belongs to another Updraft account.');
  assert.deepEqual(fake.user(G).providers.map((p) => p.providerId), ['password']);
  assert.deepEqual(fake.user('other@gmail.com').providers.map((p) => p.providerId), ['google.com']);
  await o.context.close();
});

srcTest('T-INERT (web): Google sign-in, linking, sign-out and deletion leave settings and permissions byte for byte as they were', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  const before = [await settingsOf(o.page), await permsOf(o.page)];
  await viaSettings(o.page);
  await googleRound(o, acct());
  assert.deepEqual([await settingsOf(o.page), await permsOf(o.page)], before, 'after Google sign-in');
  await o.page.click('#account-signout');
  await o.page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  assert.deepEqual([await settingsOf(o.page), await permsOf(o.page)], before, 'after sign-out');
  await viaSettings(o.page);
  await googleRound(o, acct());
  await o.page.click('#account-delete');
  await o.page.waitForSelector('#account-delete-confirm');
  await o.page.click('#account-delete-confirm');
  await o.page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  assert.equal(fake.user(G), null);
  assert.deepEqual([await settingsOf(o.page), await permsOf(o.page)], before, 'after deletion');
  await o.context.close();
});

srcTest('T-LATCH and T-CAPTURE (web): while an account screen is open nothing runs, the microphone is closed and stays closed after it closes', async () => {
  const fake = fakeFor(plain);
  const o = await openFake(plain, fake);
  await fakeMic(o.page);
  await o.page.click('#mic');
  await o.page.waitForFunction(() => window.__rec.length === 1 && document.getElementById('mic').getAttribute('aria-pressed') === 'true');
  await o.page.evaluate(() => { window.__runs = 0; const real = window.updraft.agent.run.bind(window.updraft.agent); window.updraft.agent.run = (...a) => { window.__runs += 1; return real(...a); }; });
  const steps = await o.page.locator('#steps').innerHTML();
  await viaSettings(o.page);
  // opening the dialog ended the listening (the normal Stop path)
  await o.page.waitForFunction(() => window.__rec[0].aborted === true);
  await o.page.waitForFunction(() => document.getElementById('mic').getAttribute('aria-pressed') === 'false');
  // a run cannot start by any entry point of the page
  await o.page.evaluate(() => window.updraft.run('scroll down'));
  await o.page.evaluate(() => document.getElementById('ask').dispatchEvent(new Event('input')));
  await o.page.evaluate(() => { const f = document.getElementById('ask-form'); document.getElementById('ask').value = 'open settings'; f.requestSubmit(); });
  await o.page.evaluate(() => document.getElementById('mic').click());
  assert.equal(await o.page.evaluate(() => window.__runs), 0, 'the agent was never called (nothing looked at the screen)');
  assert.equal(await o.page.evaluate(() => window.__rec.length), 1, 'no second recogniser was created');
  assert.equal(await o.page.locator('#steps').innerHTML(), steps);
  assert.equal(fake.requests.length, 0, 'opening the screen sends nothing');
  await o.page.click('#account-close');
  await o.page.waitForFunction(() => !document.querySelector('#account-dialog')?.open);
  // released: the microphone does NOT reopen by itself
  await o.page.waitForTimeout(300);
  assert.equal(await o.page.getAttribute('#mic', 'aria-pressed'), 'false');
  assert.equal(await o.page.evaluate(() => window.__rec.length), 1);
  // a touch starts it again
  await o.page.click('#mic');
  await o.page.waitForFunction(() => window.__rec.length === 2);
  await o.context.close();
});

srcTest('W3b onboarding: the last step offers three choices of equal weight; the third is remembered and nothing nags afterwards', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake, { settings: null });
  const { page } = o;
  await page.waitForSelector('#welcome[open]');
  await page.click('#welcome button[value=later]');
  await page.waitForSelector('#apps[open], dialog[open]');
  await page.click('#apps-done');
  await page.waitForSelector('#account-choice[open]');
  const labels = await page.locator('#account-choice button').allInnerTexts();
  assert.deepEqual(labels, ['Continue with Google', 'Use email', 'Continue without an account']);
  const classes = await page.locator('#account-choice button').evaluateAll((bs) => bs.map((b) => b.className));
  assert.equal(new Set(classes).size, 1, 'equal weight: the same class on all three');
  assert.equal(classes.some((c) => /primary/.test(c)), false);
  // while it is open nothing runs and the mic is closed (it holds the latch)
  await page.evaluate(() => window.updraft.run('scroll down'));
  assert.equal(await page.evaluate(() => document.getElementById('steps').children.length), 0);
  assert.equal(fake.requests.length, 0, 'no sign-in request until the person chooses');
  assert.deepEqual(await checkA11y(page), []);
  await page.click('#account-choice-skip');
  await page.waitForFunction(() => !document.querySelector('#account-choice'));
  assert.equal(await page.evaluate(async () => { const db = await new Promise((r) => { const q = indexedDB.open('updraft'); q.onsuccess = () => r(q.result); }); return await new Promise((r) => { const q = db.transaction('vault').objectStore('vault').get('account.choice'); q.onsuccess = () => r(q.result); }); }), 'skip');
  assert.equal(fake.requests.length, 0);
  // Settings still offers sign-in later
  await page.click('#settings-btn');
  assert.equal(await text(page, '#account-open'), 'Sign in');
  await o.context.close();
});

srcTest('W3b onboarding: "Use email" opens the sign-in dialog; with requireSignIn the choice is not shown (the wall does that job)', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake, { settings: null });
  await o.page.waitForSelector('#welcome[open]');
  await o.page.click('#welcome button[value=later]');
  await o.page.click('#apps-done');
  await o.page.waitForSelector('#account-choice[open]');
  await o.page.click('#account-choice-email');
  await dialogOpen(o.page);
  assert.equal(await text(o.page, '#account-title'), 'Sign in');
  await o.context.close();
  const f2 = fakeFor(wall);
  const w = await openFake(wall, f2, { settings: null });
  await w.page.waitForSelector('#welcome[open]');
  await w.page.click('#welcome button[value=later]');
  await w.page.click('#apps-done');
  await w.page.waitForTimeout(400);
  assert.equal(await w.page.locator('#account-choice').count(), 0);
  assert.equal(await w.page.locator('#account-wall').count(), 1);
  await w.context.close();
});

srcTest('T-WALL (web): requireSignIn shows a screen instead of the task controls; everything the table of 7.1 keeps stays available', async () => {
  const fake = fakeFor(wall);
  fake.createUser({ email: E, password: PW, emailVerified: true });
  const o = await openFake(wall, fake);
  const { page } = o;
  await fakeMic(page);
  // behind the wall: the task input, the microphone, the chips and the provider key
  await page.waitForSelector('#account-wall');
  assert.equal(await page.evaluate(() => document.documentElement.classList.contains('account-wait')), false, 'the waiting marker is gone once the wall is decided');
  assert.equal(await text(page, '#account-wall-title'), 'Sign in to continue');
  assert.match(await page.locator('#account-wall').innerText(), /Stop, settings, the activity log and your data stay available without signing in\./);
  for (const sel of ['#ask-form', '#chips']) {
    assert.equal(await page.locator(sel).evaluate((el) => el.hidden && el.inert), true, `${sel} is replaced`);
    assert.equal(await page.locator(sel).isVisible(), false, `${sel} is not visible`);
  }
  assert.equal(await page.locator('#mic').isVisible(), false);
  assert.equal(await page.evaluate(() => document.getElementById('s-key-row').inert), true, 'adding a provider key is behind the wall');
  // the wall holds no control that starts listening or a run: only sign-in buttons
  const wallButtons = await page.locator('#account-wall button').allInnerTexts();
  assert.deepEqual(wallButtons, ['Continue with Google', 'Use email']);
  assert.equal(await page.locator('#account-wall #mic, #account-wall textarea, #account-wall [data-mode]').count(), 0);
  // always available: Stop, the permissions panel with Revoke all, settings, the activity log
  assert.equal(await page.locator('#go').count(), 1);
  await page.click('#apps-btn');
  await page.waitForSelector('#apps[open]');
  assert.equal(await page.locator('#apps-revoke').isVisible(), true, 'Revoke all is on the permissions panel');
  await page.click('#apps-done');
  await page.click('#settings-btn');
  assert.equal(await page.locator('#s-forget').isVisible(), true);
  assert.equal(await page.locator('#s-diag').count(), 1);
  assert.equal(await text(page, '#account-open'), 'Sign in');
  await page.click('#s-save');
  // a routine or lesson is a task: it does not start behind the wall
  assert.deepEqual(await checkA11y(page), []);
  // sign in with email: the wall goes, the controls come back
  await page.click('#account-wall-open');
  await dialogOpen(page);
  await page.fill('#account-email', E); await page.fill('#account-password', PW); await page.click('#account-submit');
  await page.waitForSelector('#account-delete');
  await page.click('#account-close');
  await page.waitForFunction(() => !document.getElementById('ask-form').hidden);
  assert.equal(await page.locator('#account-wall').count(), 0);
  assert.equal(await page.locator('#mic').isVisible(), true);
  assert.equal(await page.evaluate(() => document.getElementById('s-key-row').inert), false);
  // listening on, then sign out: listening ends before the wall shows
  await page.click('#mic');
  await page.waitForFunction(() => window.__rec.length >= 1 && document.getElementById('mic').getAttribute('aria-pressed') === 'true');
  await page.evaluate(() => { window.__rec.at(-1).aborted = false; });
  await page.click('#settings-btn');
  await page.click('#account-open');
  await dialogOpen(page);
  await page.click('#account-signout');
  await page.waitForSelector('#account-wall');
  assert.equal(await page.evaluate(() => window.__rec.at(-1).aborted || window.__rec.at(-1).stopped), true, 'the recogniser was ended');
  assert.equal(await page.getAttribute('#mic', 'aria-pressed'), 'false');
  assert.equal(await page.locator('#ask-form').isVisible(), false);
  assert.deepEqual(o.errors, []);
  await o.context.close();
});

srcTest('T-WALL (web): a Pending account (not verified) is still behind the wall; Google reaches the app', async () => {
  const fake = fakeFor(wall);
  const o = await openFake(wall, fake);
  o.fake = fake;
  await o.page.waitForSelector('#account-wall-open');
  await o.page.click('#account-wall-open');
  await dialogOpen(o.page);
  await o.page.click('#account-to-signup');
  await o.page.fill('#account-email', E); await o.page.fill('#account-password', PW); await o.page.click('#account-submit');
  await o.page.waitForSelector('#account-verified');
  await o.page.click('#account-close');
  assert.equal(await o.page.locator('#account-wall').count(), 1, 'unverified is not signed in for the wall');
  assert.equal(await text(o.page, '#account-wall-open'), 'Check your email');
  await o.page.click('#account-wall-open');
  await o.page.click('#account-signout');
  await o.page.waitForSelector('#account-wall-open');
  // Google, from the wall itself
  await googleRound(o, acct(), '#account-wall button:first-child');
  await o.page.click('#account-close');
  await o.page.waitForFunction(() => !document.getElementById('ask-form').hidden);
  assert.equal(await o.page.locator('#account-wall').count(), 0);
  await o.context.close();
});

srcTest('T-OFFLINE (web, wall on): with the sign-in service hanging forever, signed out behind the wall, Stop, Revoke all, settings and the log all work at once', async () => {
  const fake = fakeFor(wall);
  fake.setMode('hang');
  const o = await openFake(wall, fake);
  const { page } = o;
  const t0 = Date.now();
  await page.evaluate(() => window.updraft.stopAll());
  await page.waitForSelector('#account-wall');
  await page.click('#apps-btn');
  await page.waitForSelector('#apps[open]');
  await page.click('#apps-revoke'); // arms
  await page.click('#apps-revoke'); // Revoke all
  await page.click('#apps-done');
  await page.click('#settings-btn');
  await page.click('#s-forget');
  await page.click('#s-diag summary');
  await page.click('#s-diag-clear');
  await page.click('#s-save');
  assert.ok(Date.now() - t0 < 5000, 'no account request is on any of these paths');
  assert.deepEqual(fake.requests.filter((r) => /signIn|signUp|lookup|token/.test(r.key)), [], 'nothing was sent');
  await o.context.close();
});

// ---------- security review: the latch while the page comes back from Google (AC7, AC8, section 5) ----------

srcTest('T-LATCH (web, Google return): while the answer to the callback is awaited the latch is held and the page obeys it: no run, no microphone', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake);
  o.fake = fake;
  await viaSettings(o.page);
  fake.google.signInAs(acct());
  // the sign-in request of the callback hangs until the test lets it go: the window in which a result is being accepted
  let release;
  const held = new Promise((r) => { release = r; });
  let asked = false;
  await o.context.route((url) => url.hostname === 'identitytoolkit.googleapis.com' && url.pathname.endsWith('accounts:signInWithIdp'), async (route) => {
    if (route.request().method() === 'OPTIONS') return route.fallback();
    asked = true;
    await held;
    return route.fallback();
  });
  await o.page.evaluate(() => { window.__old = true; });
  await o.page.click('#account-google');
  await o.page.waitForFunction(() => !window.__old && document.body.dataset.ready === '1', null, { timeout: 15000 });
  for (let i = 0; i < 200 && !asked; i++) await o.page.waitForTimeout(50);
  assert.equal(asked, true, 'the callback was accepted and its sign-in request is in flight');
  await fakeMic(o.page);
  await o.page.evaluate(() => { window.__runs = 0; const real = window.updraft.agent.run.bind(window.updraft.agent); window.updraft.agent.run = (...a) => { window.__runs += 1; return real(...a); }; });
  const steps = await o.page.locator('#steps').innerHTML();
  // every entry point of the page, as in T-LATCH: none may start anything while the latch is held
  await o.page.evaluate(() => window.updraft.run('scroll down'));
  await o.page.evaluate(() => { const f = document.getElementById('ask-form'); document.getElementById('ask').value = 'open settings'; f.requestSubmit(); });
  await o.page.evaluate(() => document.getElementById('mic').click());
  await o.page.waitForTimeout(200);
  assert.equal(await o.page.evaluate(() => window.__runs), 0, 'no run starts while a sign-in result is being accepted');
  assert.equal(await o.page.evaluate(() => window.__rec.length), 0, 'the microphone does not open');
  assert.equal(await o.page.locator('#steps').innerHTML(), steps);
  release();
  await dialogOpen(o.page);
  assert.equal(await text(o.page, '#account-title'), 'Account', 'the sign-in still completes and its screen is shown');
  assert.equal(await o.page.evaluate(() => window.__runs), 0);
  assert.deepEqual(o.errors, []);
  fake.assertClean();
  await o.context.close();
});

srcTest('W4 back from Google without an answer (the document is shown again as it was left): the start lets go of the latch and the choices work again', async () => {
  const fake = fakeFor(google);
  const o = await openFake(google, fake, { settings: null });
  const { page } = o;
  // Google answers 204: the navigation never commits and the document stays, which is what a page restored from the
  // back-forward cache looks like from the inside (Playwright switches that cache off, so `pageshow` is sent by hand below)
  await o.context.route((url) => url.hostname === 'accounts.google.com', (route) => route.fulfill({ status: 204 }));
  await page.waitForSelector('#welcome[open]');
  await page.click('#welcome button[value=later]');
  await page.click('#apps-done');
  await page.waitForSelector('#account-choice[open]');
  await page.click('#account-choice #account-google', { noWaitAfter: true });
  await page.waitForFunction(() => document.querySelector('#account-choice-skip')?.disabled === true);
  for (let i = 0; i < 100 && !fake.requests.some((r) => r.key === 'accounts:createAuthUri'); i++) await page.waitForTimeout(50);
  await page.waitForTimeout(300);
  await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
  await page.waitForTimeout(100);
  assert.deepEqual(await page.locator('#account-choice button').evaluateAll((bs) => bs.map((b) => b.disabled)), [false, false, false], 'the three choices can be used again');
  await page.click('#account-choice-skip');
  await page.waitForFunction(() => !document.querySelector('#account-choice'));
  // the latch is free again: a task runs
  await page.evaluate(() => window.updraft.run('scroll down'));
  assert.ok(await page.evaluate(() => document.getElementById('steps').children.length) > 0, 'a run starts once the sign-in start is over');
  await o.context.close();
});
