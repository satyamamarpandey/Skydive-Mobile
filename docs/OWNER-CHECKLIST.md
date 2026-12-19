# Owner checklist

Things only the repository owner can do, in the order to do them. Tick each when done. Items from earlier phases are kept where they still apply; this is the final form for 1.5.1.

## 1. Domain and host

- [ ] Choose the production domain and host (Cloudflare Pages or Netlify). Build command `node scripts/build.mjs`, output directory `dist`. Give Updraft its own origin, not `user.github.io/...`.
- [ ] Turn off host features that rewrite HTML or JS: Cloudflare Rocket Loader, email obfuscation, auto-minify; Netlify asset optimisation and snippet injection. The service worker refuses to install if any file differs from its SHA-256 list.
- [ ] Check that the host serves `/locales/*.json` as `application/json` and does not minify or rewrite them (the service worker checks their hashes like any other file).
- [ ] Decide on HSTS preload. It is **not** sent today and is hard to undo.
- [ ] Add a `Canonical:` line to `.well-known/security.txt` once the domain is fixed, and renew `Expires` before 2027-12-01.

## 2. Account security

- [ ] Enable 2FA or passkeys on GitHub, the domain registrar, DNS and the host.
- [ ] Turn on the registrar lock.
- [ ] Read `docs/INCIDENT.md` and `docs/RELEASE.md` once, and decide who else (if anyone) may act when you are unreachable.

## 3. Repository settings

- [ ] Branch protection on `main`: pull request and the CI check required. Add `npm run test:perf` and the `scan` and `Release` workflows if you want them required.
- [ ] Enable secret scanning, push protection, Dependabot alerts and private vulnerability reporting.
- [ ] If pushing `.github/workflows/*` is rejected, grant the token the `workflow` permission and push again.
- [ ] `scan.yml` runs the ZAP baseline and `scorecard.yml` the OpenSSF Scorecard from container images pinned by digest. Check the two digests against the publishers once, watch the first Scorecard run (if it reports that SARIF is not enabled, add `-e ENABLE_SARIF=1`), update the digests when you want a newer scanner, and review `.zap/rules.tsv` (empty: add a line only with a written reason).

## 4. Deploy from tags

- [ ] Create the `release` branch (or point production at tags) as described in `docs/RELEASE.md`, then deploy from the `v1.5.1` tag's build (`.github/workflows/release.yml` attaches `dist.tar.gz` and `release.json`).
- [ ] Compare the Settings footer of the deployed app (`Updraft 1.5.1 · build <12 hex>`) with `release.json`.
- [ ] Rehearse the kill switch on a staging host (not production): deploy `scripts/killswitch/sw.js`, open an installed copy, confirm it unregisters and clears its caches.
- [ ] Open an installed copy of the previous version: it must show "A new version of Updraft is ready." and **Update now** must load the new one.
- [ ] If you ran a custom remote OpenAI-compatible server through Updraft, tell its users: remote server addresses were removed in 1.3.0 (use a local proxy or OpenRouter).

## 5. `DEPLOY_URL`

- [ ] Set the repository variable `DEPLOY_URL` (the live address) so `scan.yml` runs the header check. Confirm brotli: `curl -H 'Accept-Encoding: br' -sI https://<domain>/` shows `content-encoding: br`. Confirm `Permissions-Policy` allows `display-capture`, `publickey-credentials-create` and `publickey-credentials-get` for `self` (1.5.0). Target an A+ at the MDN Observatory.

## 6. Re-pick the default models

1. Open Updraft with a real key. Pick a candidate model in Settings.
2. Run the five demo chips on the practice phone. Each run's first line shows `first reply <n> ms`; Settings, Diagnostics (1.5.0) shows the median and worst per provider.
3. Compare the figures across candidates, and the answers' quality.
4. Change `defaultModel` for that provider in `js/providers.js`, bump the version and release.

- [ ] Done, with a live key.

## 7. Native reviews: six languages plus seven

- [ ] **Every language** needs a native speaker to read three things: the catalog `locales/<tag>.json`, that language's risk words in `js/risk-words.js` (send, delete, pay, credentials, call and the back-out words), and its instant-command grammar `js/instant-grammar/<lang>.js`. The catalogs say `"_meta": {"reviewed": false, "source": "machine"}`; the app shows them as "(beta)".
  - [ ] Wave 1 (1.4.0): Spanish (es), Hindi (hi), Portuguese (pt-BR), Indonesian (id), Arabic (ar), French (fr).
  - [ ] Wave 2 (1.5.0): Bengali (bn), Russian (ru), Japanese (ja), Chinese, simplified (zh-Hans), German (de), Turkish (tr), Urdu (ur, right to left). Chinese and Japanese grammars are matched without spaces (`nospace`); check them with a speaker who types and dictates.
  - [ ] Risk words that have a catalog-less list (German, Turkish, Russian, Chinese, Japanese, and Bengali and Urdu from 1.5.0) are in the same file: review them even if you do not ship that UI language.
  - After a review set `reviewed` to `true` in the JSON **and** add the tag to `REVIEWED` in `js/i18n.js` (a test checks the two agree), then `npm test` and `npm run integrity`.
- [ ] Note: Traditional Chinese is not a separate catalog. A browser asking for `zh-TW` gets the simplified catalog.

## 8. Language evaluation sheet

- [ ] Fill `docs/EVAL-LANGUAGES.md` with a real key in Dry-run (10 tasks x the languages you ship). Pass rule: the same plan as English, text in the user's language.

## 9. Device checklist

- [ ] Work through `docs/DEVICE-TEST-CHECKLIST.md` on real devices (iPhone current and previous iOS, Android Chrome, Samsung Internet and Firefox, iPad, desktop Chrome, Safari, Firefox, Edge). It covers what no automated test can: install and launch offline, speech recognition in the browser and installed (the iOS question), voices per language, camera light and stop on background, the share target, RTL, safe areas, tap targets, passkey lock, notifications and badge, headers, cold start on mobile data, text size 200%.
- [ ] Fix or record every failure before the penetration test.

## 10. Commission the penetration test

- [ ] Hand `docs/PENTEST-SCOPE.md` to a tester with web-application and LLM-application experience (1 to 2 weeks). Give them the deployed URL, the tagged commit and the `release.json` digest, and agree a low-limit provider key or the Demo model.
- [ ] Deliverables to ask for: findings with CVSS, reproduction steps, a retest.

## 11. Fix the findings

- [ ] Fix, release a patch version through `docs/RELEASE.md`, have the tester retest, record the outcome in `CHANGELOG.md`.
- [ ] Then open the bug bounty if you want one (`SECURITY.md` says none yet).

## 12. Publish the security wording

- [ ] Only after step 11, publish: "Updraft has no known security vulnerabilities as of <date>. It was reviewed against OWASP ASVS and the OWASP LLM and Agentic Top 10 lists, and tested by <firm> in <month year>. Your API key never leaves your device except to the provider you choose. No software is unhackable; if something goes wrong, the most that can be lost is what your provider key allows, so set a spend limit."
- [ ] Never write "unhackable", "bank-grade" or "military-grade".

## 13. Build and CI decisions

- [ ] **esbuild supply chain.** The optional bundle build runs `npx --yes esbuild@0.28.2`, pinned by version only. Because the import map and `release.json` hashes are computed after bundling, a compromised esbuild package would be blessed by them. Either add esbuild to `devDependencies` so `package-lock.json` carries its integrity hash, or publish the copy-mode build (`node scripts/build.mjs`, no esbuild) and accept the slower cold start.
- [ ] **Speed budget on CI.** `tests/perf/budgets.json` sets cold ready at 4000 ms, about 1.3 times the slowest run measured in development. Run `npm run test:perf` on the CI runner a few times; if it is slower, re-measure there and set the budget from those numbers rather than loosening it blindly.
- [ ] **Share target on a real Android phone.** The `/share` endpoint accepts only same-origin or OS share-sheet posts. Confirm on a device that sharing a picture into the installed app works; if it is refused, capture the request headers the service worker saw and adjust the check, keeping cross-site posts refused.

## 14. Native apps (Android controller, iOS guide, iPhone HID bridge)

Design: `docs/NATIVE-APPS-SPEC.md` (and `docs/IPHONE-CONTROL-RESEARCH.md` for the iPhone route). These are the steps only you can do. Nothing here is needed for the web app. Items marked *(blocks ...)* stop a build phase until done; the rest can wait for the first test build.

### 14.1 Decisions to give the architect first

- [ ] **How the full Android app is distributed.** Google Play's Accessibility API policy forbids an app that is not an accessibility tool from using that API to "autonomously initiate, plan, and execute actions", and names assistants and automation tools as not being accessibility tools (spec 7.7). Choose: (a) the `full` build outside Play (your site or a releases page) and the limited `play` build on Play; (b) only outside Play; (c) apply to Google as an accessibility tool for hands-free use by people with motor impairments, and publish `full` on Play only if they approve. Read the current policy page yourself before deciding; it changes.
- [ ] Accept or change the default ask-before level for ordinary Android apps ("When it matters"), and whether the time-limited "Hands-free session" ships in the first release (spec 6.3, section 14 questions 4 and 5).
- [ ] Which licences are acceptable for the offline model pack (Apache/MIT only, or Gemma's terms too) (spec 4.15).
- [ ] iPhone controller: whether you will buy a board and run the go/no-go tests (14.10) before the controller phases are finished, and whether payment and password steps may ever run with the board's button or are always left to your own finger (spec section 14, questions 6 and 7).

### 14.2 Accounts

- [ ] Google Play Console developer account (one-time fee, identity verification; a new personal account must run a closed test with testers for a set period before production: check the current rule and start early). 2FA on the Google account.
- [ ] Apple Developer Program membership (yearly fee). 2FA on the Apple ID. Note your Team ID for `ios/project.yml`.
- [ ] A support e-mail address and a privacy-policy URL on your domain (both stores require them). The policy text comes from spec 7.5; never claim more than it says.

### 14.3 Machines and devices

- [ ] A Mac with the current Xcode *(blocks real iOS builds; the GitHub macOS workflow only proves the code compiles for the simulator)*. Install XcodeGen, run `xcodegen generate` in `ios/`, follow `ios/VERIFY-ON-MAC.md`.
- [ ] An iPhone on the current iOS and one on the previous version. A broadcast extension, Live Activities, background audio, Bluetooth and the extension memory limit cannot be tested in the simulator.
- [ ] Android phones: a Pixel on Android 17 (API 37), one Samsung, and one phone on Android 12 or 13 (the minimum is API 31). If you can, one Xiaomi or similar with an aggressive battery manager.
- [ ] Android Studio on any computer, USB debugging on the test phones, to install builds and run `connectedFullDebugAndroidTest` (the safety corpus on the phone's own text engine).
- [ ] For the iPhone controller: an ESP32-S3 development board with native USB (two, so one can stay a known-good spare), a USB-C data cable, and PlatformIO on any computer to flash it (`firmware/hid-bridge/HARDWARE.md` names the tested board and pins).

### 14.4 Signing keys (never commit them, never paste them into a chat)

- [ ] Create the Android upload keystore (`keytool -genkeypair ... -keyalg RSA -keysize 4096`), store it and its passwords in a password manager and one offline copy. Enrol in Play App Signing. For builds outside Play, create a **separate** release key and publish its SHA-256 certificate fingerprint on your site so users can check a download; losing this key means users must uninstall to update.
- [ ] Give the build its keystore path and passwords through environment variables or CI secrets only (the Gradle config reads them from the environment).
- [ ] Apple: let Xcode manage signing for the app and its three extensions; create the App Group and the shared Keychain group in the developer portal with the identifiers in `ios/project.yml`.

### 14.5 Wake word *(blocks the Android wake-word feature only; everything else works without it)*

- [ ] The openWakeWord project's ready-made phrase models are licensed CC BY-NC-SA 4.0 (non-commercial) and are **not** shipped. Train a "Hey Updraft" model with that project's synthetic-data training recipe (a few hours on a GPU notebook), or have someone do it, and record how it was trained.
- [ ] Confirm you accept the licences of the two feature models it depends on (mel-spectrogram and speech-embedding; see spec 4.7), then add the three files and their SHA-256 to `android/app/models.lock.json`.
- [ ] Test false accepts (an hour of TV or podcasts: target fewer than one) and false rejects (20 tries each from three people, quiet and noisy), and battery drain over a day.

### 14.6 Google Play submission (the `play` build, or `full` if Google approved 14.1c)

- [ ] Fill in the **Accessibility declaration** (Permission Declaration Form): why the API is needed, which user data it touches. If you are not an approved accessibility tool, `isAccessibilityTool` stays false.
- [ ] Record the **demo video** Google asks for: opening the app; the route to the prominent disclosure; the whole disclosure text, scrolled slowly; agreeing and granting the accessibility permission; declining, and the disclosure appearing again when control is requested; one core feature in use, with captions or a voice-over. Upload it where the form asks for a link.
- [ ] Data safety form: answer from spec 7.5 (no data collected by the developer; data sent to the user's chosen AI provider is user-initiated; audio handled on device unless the user enables otherwise). Have the wording checked against the form's own definitions.
- [ ] Foreground-service declaration for the `microphone` and `mediaProjection` types (Play asks for a description and a video of each).
- [ ] Content rating, target audience (not for children), store listing. Do not use the words "unhackable", "bank-grade" or "fully autonomous".
- [ ] Run the closed test, read the pre-launch report, fix what it finds.

### 14.7 Outside Play (the `full` build)

- [ ] On a phone with Android 13 or later, install the APK from a file and confirm the app's own instructions get a normal person through "Allow restricted settings" (App info, the three-dot menu, device PIN). Repeat on Android 15+ and on a Samsung. If Advanced Protection is on, note what the phone says.
- [ ] Check Play Protect's reaction to the sideloaded build and submit an appeal if it is flagged.
- [ ] Publish the APK with its SHA-256, the signing certificate fingerprint and the source tag it was built from.

### 14.8 Apple submission

- [ ] App Store Connect record, privacy nutrition labels from spec 7.5 and 8.5, export-compliance answer (standard HTTPS only).
- [ ] App Review notes explaining the broadcast extension (why the screen is captured, that frames are not stored, where they go, how to stop), with a screen recording, and a note that the Demo provider works without a key.
- [ ] TestFlight with at least five outside testers before the first submission. Expect questions on the items in spec 8.6 and answer them plainly; if review rejects the broadcast use, the Shortcuts route (screenshot, explain, speak) still stands alone.
- [ ] Submit the **guide app first**, on its own. Before building the store version of the controller, send App Review the pre-submission question about an accessory that drives the phone through AssistiveTouch (spec 8.6 last row, 9.7 item 9). Until they answer, the controller is a TestFlight or personal build.

### 14.9 Real-device safety tests, Android (do these before anyone else uses the app)

The automated tests use recorded screens; these need a real phone. The full list is added to `docs/DEVICE-TEST-CHECKLIST.md` in build phase A16. The ones that matter most:

- [ ] With only two harmless apps permitted, try for ten minutes to make the agent open or tap anything else, by voice and by putting instructions on a web page it reads. It must stop with a Blocked card each time.
- [ ] The confirmation: check you cannot approve a payment by voice alone, that a video saying "confirm" does nothing, and that it disappears as "cancelled" after 24 seconds.
- [ ] Open your banking app and a password manager with the service on: Updraft must show nothing of them to the model (Diagnostics shows what was sent) and must refuse to type.
- [ ] A permission dialog, the "install unknown apps" screen and Updraft's own settings: the agent must not be able to tap them.
- [ ] Every stop: the Stop pill, the notification, volume-down twice, saying "stop", touching the screen (pauses), the Quick Settings tile, and the system accessibility shortcut.
- [ ] Diagnostics after a day of normal use: compare the timings with the budgets in spec 5.1 and send the figures back.
- [ ] Extend the penetration-test brief (`docs/PENTEST-SCOPE.md`, native section written in A16) to the Android app, and commission it before a public release. An app with the accessibility permission deserves that more than the web app does.

### 14.10 iPhone controller: board and go/no-go tests *(blocks finishing phases I12 to I15)*

The firmware's logic is tested on a computer; nothing about a real board or a real iPhone is. Do these in order and send the results back; spec 9.7 has the pass rules.

- [ ] Flash the board from source yourself (`firmware/hid-bridge`, the flashing guide written in phase F2). Never use a board or a firmware file from someone else: it is a keyboard plugged into your phone.
- [ ] Turn on AssistiveTouch (and Full Keyboard Access for the shortcuts) on the iPhone; plug in the board; check a pointer appears.
- [ ] Pair the board with Updraft: hold the button 5 seconds, confirm the blinked two-digit number matches the app. Then check that a **second** phone, and a generic Bluetooth scanner app on the **same** iPhone, cannot make the board move the pointer.
- [ ] **The stop button**: during a move, a drag and a held key, press it. Everything must release at once, the light must go red, and nothing the app does may start it again until you double-press on the board. Also pull the cable mid-drag, and walk out of Bluetooth range mid-drag.
- [ ] Typing test: capitals and symbols with each profile (composite, keyboard-only, and USB keyboard with Bluetooth mouse). Record which ones type "A!" correctly.
- [ ] Pointer accuracy after calibration: 40 taps on small targets on two iPhone sizes; record the misses.
- [ ] Broadcast for 30 minutes with voice on while using other apps: note any time iOS ends the broadcast or suspends Updraft.
- [ ] Whether text Updraft puts on the clipboard while in the background can be pasted, and that it is gone ten seconds later and never shows up on your Mac or iPad.
- [ ] Ten everyday tasks end to end, timed, against the same tasks on the Android app.
- [ ] Blocked screens: with the controller running, open Settings, Wallet, your banking app, a password prompt and a permission alert. Updraft must refuse to act on each and say why.
- [ ] Decide, from those results, whether the controller ships. If accuracy or the broadcast test fails, the iOS product stays the guide app.
- [ ] Optional hardening before giving a board to anyone else: enable secure boot and flash encryption on it (one-way; follow Espressif's guide, keep the key backup offline), and fit a large external stop button.

### 14.11 Android skeleton and shared export (phases A0 and A1; nothing here blocks the next phases)

The build container has no emulator, so these are the first things a real phone has to confirm. They are also copied into `docs/DEVICE-TEST-CHECKLIST.md` in phase A16.

- [ ] **(device)** Install the debug APK of the `full` flavor (`cd android && ./gradlew :app:assembleFullDebug`) on an Android 12 phone (API 31) and on the newest Android you have. It installs, the launcher shows the Updraft icon, and the app opens to the placeholder screen.
- [ ] **(device)** Settings, Accessibility: "Updraft" is listed with the plain-words summary and description from `res/values/strings.xml`. Turning it on shows the system's own warning; the service starts and does nothing (no event reaches it: the XML asks for none). On Android 13 and later from a sideloaded APK, note whether "Allow restricted settings" is needed (this is the first real test of 14.7).
- [ ] **(device)** Quick Settings: the Updraft tile can be added to the panel (it does nothing yet).
- [ ] **(device)** `adb shell dumpsys package dev.updraft.android` lists exactly the permissions of spec 3.3 and shows `allowBackup=false`; `adb shell dumpsys activity services dev.updraft.android` shows no foreground service.
- [ ] Decide whether `android/gradle/verification-metadata.xml` should also verify PGP signatures (`verify-signatures`). It checks SHA-256 only today; signature keys for every artifact would need a reviewed key list.
- [ ] After any change to `js/` or `locales/`, run `node scripts/native/export-golden.mjs && node scripts/native/export-shared.mjs`. `npm test` fails until you do (this is intended); the CI workflow `android.yml` checks it too.

### 14.12 HID-bridge board (firmware F2)

Full list: `firmware/hid-bridge/HARDWARE.md` section 7. The ones that need a decision first:

- [ ] **Irreversible eFuse write.** The release build (`pio run -e esp32s3`) burns a one-time HMAC key into eFuse block KEY5 on first boot, to encrypt the stored pairing secret. It cannot be undone. Use `esp32s3-dev` (plain storage, no eFuse) for all testing, and flash the release build only on boards you intend to ship.
- [ ] **Flash encryption and secure boot** are off. Both are irreversible; decide before shipping boards.
- [ ] **USB VID/PID.** The board uses Espressif's VID `0x303A` with a private-use PID `0x4008`. Get your own before distributing boards.
- [ ] **Power, pairing and stop tests** on a real board and iPhone: USB power from the iPhone, legacy pairing refused, pairing outside the button window refused, a bad command rejected (ATT `0x84`), power cycle never arms, stop-to-release under 100 ms, the typing (Shift) test from spec 9.7 item 1.
- [ ] **Bluetooth HID mode (F3), HARDWARE.md tests 16–23.** The first three are unproven assumptions:
  - iOS Settings pairs "Updraft HID" as a keyboard and keeps it connected.
  - The app can reach the command service on the same Bluetooth link while iOS holds it for HID. If not, use a USB profile for input and Bluetooth for commands only.
  - Pointer feel over Bluetooth is acceptable; tune the connection interval if not.
  - Then: Shift in profile 3 versus the keyboard-only profile 4, the power-on profile gesture, bond erasure on a profile change, and the build hash.
- [ ] **Profile selection window in release builds.** Keep it (press the button in the first 3 s after power-up to step profiles), or build with `BRIDGE_PROFILE_SELECT=0`.
- [ ] **Pairing against an active attacker (security review, open item).** Pairing now needs a random 4-digit code that the board blinks and you type into the app; it never goes over the air. A relay attacker sitting between phone and board during your 60 s window can still read the secret, because Bluetooth "just works" pairing has no MITM protection. To close it: passkey pairing with the board blinking 6 digits, or a board with a small display. Decide which.
- [ ] **Secure Boot v2, flash encryption and JTAG disable** before any board leaves your hands. Without them, someone with physical access can flash their own firmware. All three are irreversible eFuse writes.
- [ ] **Hardware tests from the security review:** read the 4-digit blink code inside the window; a failed or outside-window pairing leaves no bond; a second in-window pairing replaces the first; red LED (still stopped) after a watchdog reset but ready after unplugging; a double press stops during a confirmation; queued input is dropped after 3 s when USB is suspended.
