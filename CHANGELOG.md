# Changelog

## 1.5.1

Final hardening pass after the P3 security review. No schema change.

- Gate words: everyday forms that were not classified in German, Turkish, Russian, Japanese and Chinese are now, so on an unlabelled control the send, delete, pay or call capability is required. Examples: Abschicken, Kündigen, Zur Kasse, Cevapla, Заплатить, Оформить заказ, 買う, 決済, 退会, 结算, 充值, 打电话, and their everyday siblings (reply, cancel subscription, checkout, top up, confirm purchase, transfer, call). Spaces inside CJK words ("发 送", "结 算") are ignored when matching, like the existing folding of other scripts. Ordinary labels (search, open, back, settings, home) stay unclassified. Turkish "Ara" and "Arama" stay classified as call (the same word means search; it only adds a confirmation).
- Decompression-bomb guard: the size of a PNG, JPEG, WebP or GIF is read from its header bytes (`js/imgdim.js`, no dependency) before anything is decoded. A screenshot, or a guide file's picture, over 8192 pixels on a side or 40 megapixels (or a known format whose header cannot be read) is refused with a clear message. New strings in every catalog (machine drafts).
- Settings: when a passkey lock is set, a short line under the buttons says that "Forget keys" also removes the lock.
- Passkey: turning the lock on passes `excludeCredentials` for any credential id already known, and if the authenticator still holds it, that credential is used again, so re-enabling does not pile up credentials.
- Layout: the screen tabs no longer break a word in the middle on narrow phones ("Camer / a" at 320 px), and an empty ask box shows its hint on one line instead of a clipped second line.
- Device and language screenshots for the release are in `docs/screenshots/` (iPhone SE, iPhone 15 Pro, Pixel 7 in six languages, Galaxy S9+, iPad Mini, desktop).

## 1.5.0

Later features and owner handoff (P3). Settings schema 6.

- Saved guides: a Guide run on a screenshot or the camera can be saved (picture and its show, say and answer lines) in IndexedDB, replayed offline one step at a time with Previous and Next, exported as `.updraft-guide.json` and imported. A guide is data: its lines go through the parser and the gate again, an imported file's picture is re-encoded and its lines re-parsed, and it can carry no setting, permission or routine.
- Desktop screen capture: "Capture a window" takes one frame with `getDisplayMedia`, stops every track at once and loads it as a screenshot (own switch, off by default; `display-capture=(self)`). The control is absent on phones and where the browser lacks the API.
- Chrome's built-in model (Gemini Nano) as a provider where the browser has it: nothing leaves the device, no key, no consent sheet; a download is only ever started by a click in Settings.
- Teach-mode lessons: five offline lessons (send a message, dark mode, write a note, add to cart, find a contact). You do every tap; the companion only points. Works with every permission off.
- Routines: up to 20 saved tasks (name, task, mode). Running one is exactly typing it: permissions, confirmations (including the per-task limit) and consent apply every time. Nothing but a click in the Routines sheet starts one.
- Spoken replies sentence by sentence in order, cut at once by the mic, typing, Stop, a new run or a pause, and silent while listening; on-device recognition is preferred only when the language pack is already installed.
- "Finished in the background": an app badge, and, if you switch it on, a notification with fixed wording (never your task or any answer). Clicking it only opens the app.
- Optional passkey lock for remembered keys (WebAuthn PRF, shown only where the browser reports it): the keys are sealed with a key derived from the passkey and unlocked once per visit.
- Local performance log (last 50 runs, no task text, no content, no keys) with a Diagnostics section: median and worst first reply per provider, Copy diagnostics, Clear.
- Seven more languages as machine drafts marked beta: Bengali, Russian, Japanese, Chinese (simplified), German, Turkish and Urdu (right to left), with instant-command grammars (Chinese and Japanese are matched without spaces), speech tags and risk words for Bengali and Urdu.
- Owner handoff: `docs/PENTEST-SCOPE.md`, `docs/DEVICE-TEST-CHECKLIST.md`, a final `docs/OWNER-CHECKLIST.md` and a "Bug bounty" note in `SECURITY.md`.
- The performance budget for `js/` + `css/` rises from 420 KB to 576 KB for the new features, their grammars and the longer English catalog; everything new is loaded on demand, and the cold request budgets (34 unbundled, 8 bundled) are unchanged.
- Permissions-Policy now allows `display-capture`, `publickey-credentials-create` and `publickey-credentials-get` for this origin only.

Security review of P3 (before release):

- Screen capture: the permission is read again when the browser's picker answers and while waiting for the first frame, so a grant that arrives after the switch (or "Revoke all") went off takes no picture; a video that never starts no longer keeps the stream open; a second press while the picker is open starts nothing.
- Passkey lock: "Forget keys" also removes the lock, so a lost passkey is not a permanent lockout (the sealed keys are gone with it; turning the lock off while keeping the keys still needs an unlock). A stored blob whose version does not match the lock (version 1 beside a passkey, version 2 without one) is dropped on load instead of being opened.
- Diagnostics: a value in the model field that looks like a key (any prefix) is never written to the performance log.
- Saved guides: a replay ends when another picture is loaded, so saved pointers are never drawn over a different screenshot; one unusual line in a run no longer makes the whole guide unsaveable.
- Gate words: more everyday Bengali and Urdu forms of send, delete and pay.
- Performance: the Saved guides, Routines and Lessons sheets (new `js/extras.js`, with `js/guides.js` and `js/lessons.js`) load on first use instead of at startup. Budgets lowered again: cold ready 4500 to 4000 ms, `js/` + `css/` 576 to 520 KB, cold requests 34 to 33.

## 1.4.0

Languages, RTL, camera, accessibility, encrypted vault, release integrity (P2).

- Seven languages (English, Spanish, Hindi, Portuguese (Brazil), Indonesian, Arabic, French): catalogs are checked against English, the practice phone, the Demo model and the instant commands speak them, and right-to-left layout works. Non-English catalogs are machine drafts marked "needs native review" (beta).
- Voice: a speech language per request with a check before listening, voices picked by tag, replies spoken sentence by sentence, early commands while you are still speaking.
- Live camera "point and ask" (off by default, its own permission, one frame only when you ask), on-device translation of answers where the browser has it, and a magnifier.
- Accessibility pass: keyboard order and arrow keys on tabs and modes, themes (dark, light, high contrast), mic toggle, 44 px targets, skip link.
- API keys you choose to remember are now stored encrypted (AES-GCM, non-extractable key in IndexedDB; settings schema 5).
- Release integrity: `dist/` carries an import map with a SHA-256 for every script and a `release.json`; optional esbuild bundle (`node scripts/build.mjs --bundle`).
- Fixes from the P1 review: bidi controls in the confirmation preview are shown as visible markers; a coordinate tap on a control with no safety label is refused; the share-target POST accepts only the OS share sheet.
- CI: ZAP baseline, header check, OpenSSF Scorecard.
- Fixes from the P2 security review: a camera stream that arrives after Stop, a tab change or a revoked permission is closed at once and never shown, and two quick Start presses open one stream; the confirmation preview also shows zero-width, tag, control and blank look-alike characters as markers; catalogs with such characters are refused; the ZAP and Scorecard container images are pinned by digest.

## 1.3.0

Multilingual gate and structural defences (P1).

- Gate (I12): risk words for 12 languages active at once; text folded (case, accents, Arabic marks), look-alike letters (Cyrillic, Greek, fullwidth, zero-width, spaced or dotted letters) matched too. Every control on the practice phone carries a safety label; an unlabelled control on the phone always asks.
- Trusted Types enforced (`require-trusted-types-for 'script'`); the practice phone renders through one sanitising helper.
- Exact `connect-src`: only OpenAI, Anthropic, Google Gemini, OpenRouter and servers on this device. Remote custom server addresses are removed (settings schema 4).
- Service worker verifies every shell file against a SHA-256 manifest before it installs, never writes at run time, and waits for "Update now". Kill switch rehearsed (`docs/INCIDENT.md`).
- Confirmation shows the live payload, flags text the model wrote, and allows at most 3 per task. A touch on the practice phone pauses a run.
- Prompt: result lines can no longer start with `Task`. Warm-up of the provider connection; modulepreload; performance budget test.
- iPhone: Choose from Photos, Paste screenshot, numbered steps. API key field text now says what happens to the key.

## 1.2.0

Release blockers and quick wins (P0).

- Security headers from one source (`scripts/headers.mjs`); generated `_headers`; `netlify.toml`; `scripts/build.mjs` copy mode writes `dist/`.
- Risky-origin warning (plain http, shared hosts, sub-paths): keys are kept in memory only there.
- API keys are session-only by default; "Remember this key on this device" is opt-in (settings schema 3). Errors redact keys.
- Key hygiene tips in Settings.
- Disclosure channel: `SECURITY.md` and `.well-known/security.txt`.
- CI (tests, CodeQL), Dependabot, pinned action SHAs; `docs/OWNER-CHECKLIST.md`.
- Speed hints for models (reasoning off or minimal), with a one-retry fallback; first-reply time shown.
- No layout shift: the phone is positioned absolutely; chips row has reserved height.
- App shell served from cache at once; "Updraft was updated" notice instead of silent swap.
- Pacing: no pause between commands of one batch; new "Instant" speed; reduced motion respected.

## 1.1.0

Apps and permissions, security hardening and the full test suite.
