# Updraft

A voice and screen agent for your phone, as an installable web app (PWA). No APK, no app store, no dependencies, and no build step needed to run it (a release build is optional). Inspired by and ported from [Freefall](https://github.com/walidboulanouar/freefall).

Open the page and install it from your browser (Android: menu, Install app; iPhone/iPad: Share, Add to Home Screen; desktop: the install icon in the address bar). The Install sheet also offers the web app manifest as a download.

## What it can and cannot do (the honest limits)

A web page cannot list the apps installed on your phone, and cannot tap, type or read inside another app. So Updraft works on two surfaces:

| Surface | What the agent can do |
|---|---|
| **Practice phone** (drawn in the page: Directory, Messages, Notes, Settings, Shop, Weather) | Read its element table; in Drive mode tap, type and scroll in it |
| **Your screenshot** (an image you pick, photograph, paste or share) | Explain it, point and draw on it (Guide mode). It never taps anything |
| **Camera** (point your camera at another screen or an object) | The same as a screenshot, from one frame you ask about. Off by default (its own switch under Apps & permissions), shows a red "Camera on" pill while it runs, records and stores nothing, and stops when you leave, hide the page or wait 2 minutes |
| **A window or screen** (desktop browsers only: "Capture a window") | The same as a screenshot, from one frame taken when you press the button. Off by default (its own switch), every track stopped at once, nothing recorded. The button is not in the page on phones or where the browser has no `getDisplayMedia` |

"Scanning your apps" therefore means scanning the practice phone. For your real apps you *declare* which ones you want help with and tell Updraft which app each screenshot is from. That is a declaration, not verification: Updraft cannot check what an image shows.

## Languages, voice and accessibility

English, Spanish, Hindi, Portuguese (Brazil), Indonesian, Arabic, French, Bengali, Russian, Japanese, Chinese (simplified), German, Turkish and Urdu, chosen in Settings (or automatically from the browser). The practice phone, the Demo model, the confirmation text, the Blocked card and the voice commands speak the language; Arabic and Urdu run right to left (the practice phone and the overlay stay left to right, so a point at x=40 is always at the left); the voice commands of Chinese and Japanese are matched without spaces. The model is still given the English system prompt plus one line naming your language. **The thirteen non-English catalogs are machine drafts marked "needs native review" (shown as beta in Settings)**; `docs/EVAL-LANGUAGES.md` has the evaluation sheet and `docs/OWNER-CHECKLIST.md` the review steps.

Voice: pick the language you speak (it is checked before listening), tap the mic to start and stop (or hold, in Settings), replies are spoken sentence by sentence, in order, with a voice installed for that language (none: text only), cut off at once when you press the mic, type, press Stop, start a task or pause, and silent while the microphone is listening; on-device recognition is used only when that language pack is already installed (Updraft never starts a download for it). Scroll, page, "again" and "clear" run while you are still speaking. Where the browser has the built-in Translator, an answer in another language gets a Translate button that runs on the device. Themes (dark, light, high contrast), a magnifier for screenshots, 44 px touch targets, a skip link and arrow-key tabs and radios are included.

## More in 1.5.0

- **Saved guides.** After a Guide task on a screenshot, a captured window or the camera, **Save guide** keeps the picture and the show, say and answer lines on this device (IndexedDB, at most 30). **Settings, Saved guides** replays one offline, one step at a time with Previous and Next (no model is called), exports it as a `.updraft-guide.json` file and imports one. An imported guide says "Imported from a file. Check it before trusting it.", is re-encoded and re-parsed on the way in, and never starts by itself: its lines go through the parser and the gate in Guide mode like any other reply.
- **Lessons.** Five short offline lessons on the practice phone (send a message, turn on dark mode, write a note, add to the cart (it stops before Pay), find a contact). You do every tap; the companion only points. No permission is needed.
- **Routines.** Up to 20 saved tasks (a name, the task, a mode). **Save as routine** (the star beside the ask box) appears only for text you typed or dictated. Running one is exactly typing it: permissions, confirmations (at most 3 per task) and consent apply every time, and a routine stores no permission or answer. Nothing but a click in the Routines sheet starts one.
- **Chrome's built-in model.** Where the browser has it, **On this device (Chrome built-in AI)** appears as a provider: nothing leaves the device, no key, no consent sheet. If Chrome still has to download it (several GB) Settings offers a Start download button; Updraft never starts that by itself.
- **Finished in the background.** When a task ends or waits for your OK while the page is hidden, the app badge is set and, if you switch it on, a notification with fixed wording appears ("Your task finished." and two others, never your task or an answer). Clicking it only opens the app.
- **Passkey lock** (only where the browser supports WebAuthn PRF): remembered keys are sealed with a key derived from your passkey and unlocked once per visit at your first task that needs one. If you lose the passkey you enter the API key again.
- **Diagnostics** (Settings): the last 50 runs' timings kept on this device only (no task text, no content, no keys), the median and worst first reply per provider, Copy diagnostics and Clear. Nothing is sent anywhere.

## Apps & permissions

Everything is off until you turn it on (deny by default). The **Apps** button opens the panel; **Allow recommended** turns on the six practice apps for everyday actions only.

| Capability | What it governs | Asks every time |
|---|---|---|
| Read content | The model sees the text inside the app (otherwise it is shown as `[hidden]`) | no |
| Tap, type and scroll | Use the app's buttons and fields | no |
| Change settings | Flip switches such as Wi-Fi | no |
| Send messages and replies, Place calls, Delete things, Buy and pay, Use the camera, Record voice | The matching high-risk action | **yes**, even when allowed |

Every control on the practice phone carries a safety label, and the risk words are checked in 12 languages at once (English, Spanish, Portuguese, French, German, Indonesian, Turkish, Hindi, Arabic, Russian, Chinese, Japanese), including look-alike letters and spaced-out text. A control with no label always asks first. The word lists are machine-drafted and want a native-speaker review.

Permissions are enforced in code (`js/safety.js`, with a navigation guard in `js/sandbox.js`), not by the prompt. A refused permission ends the run and shows a Blocked card; grants happen only in the panel. "Revoke all" turns everything off and stops any running task. Real apps get one switch (explain screenshots) and one capability (speak answers aloud); tapping, typing, sending and paying are listed as not available.

The local activity log (`localStorage`, newest 300 entries, never sent anywhere) never stores typed text or private content.

## Run it

```
npm start            # http://localhost:8080, bound to 127.0.0.1
npm test             # unit tests (node:test)
npm run test:e2e     # browser tests (Playwright, mobile emulation)
npm run test:perf    # performance budget (4x CPU, slow 4G)
npm run integrity    # rewrites the file hashes in sw.js (run after any change to a shipped file)
npm run build        # dist/ for deployment (bundled when esbuild can be fetched, else copied)
npm run test:dist    # the release build: copy mode always, bundle mode when esbuild is available
npm run check-headers -- https://your.domain/   # every security header of a live site
```

The demo model needs no key. For a real model add a key in Settings (OpenAI, Anthropic, Gemini or OpenRouter, each at its fixed address), or point Ollama or an OpenAI-compatible server at `http://localhost` or `http://127.0.0.1` on this device. Updraft does not connect to other custom servers: the page's security policy names the exact hosts it may reach, so a fault in the page cannot send your key anywhere else. To use another server, reach it through a local proxy on this device, or use OpenRouter. By default the key is kept for this visit only; switch on "Remember this key on this device" in Settings to keep it in this browser, **encrypted** (AES-GCM, with a key the page cannot read out). That protects the key if the storage files are copied; it does not protect against a harmful script or extension running in this page. It is sent only to the host you agreed to; changing the server URL asks again.

## Deploy

Serve the app over HTTPS on **its own origin** (a dedicated domain or subdomain). `localStorage` is shared by every page on an origin, so do not host it under a shared origin such as `user.github.io/`; Updraft warns when it detects one and then keeps API keys in memory only.

```
node scripts/build.mjs                 # copy mode: dist/ (the app, _headers, release.json), no dependency
node scripts/build.mjs --bundle=auto   # bundle with esbuild (fetched by npx at build time) or fall back to copy mode
```

- **Netlify:** `netlify.toml` already sets the build command, `dist` and Node 22.
- **Cloudflare Pages:** build command `node scripts/build.mjs --bundle=auto`, output directory `dist` (Pages has no config file for this).
- `dist/` carries an import map with a SHA-256 for every script (a script changed after the build does not load; the CSP allows that one inline script by its hash) and `release.json` (version, commit, every file's hash, a digest). The Settings footer shows `Updraft <version> · build <digest>` to compare with the published release. Releases are built and attached by `.github/workflows/release.yml` on a `v*` tag.
- Both hosts read `dist/_headers`, which is generated from `scripts/headers.mjs` (the same source the dev server and the `<meta>` policy use). There is no `_redirects` file: the app has no routes.
- Turn off host features that rewrite HTML or JS (Cloudflare Rocket Loader, email obfuscation, auto-minify; Netlify asset optimisation, snippet injection). They break the CSP.
- Security contact and policy: `SECURITY.md` and `.well-known/security.txt`. Owner tasks: `docs/OWNER-CHECKLIST.md`.

## Security notes

- Trusted Types are enforced in the browser (`require-trusted-types-for 'script'`); the practice phone is the only place HTML is built from a string, and it strips everything it does not emit.
- The service worker installs only files whose SHA-256 matches the list it carries, never caches anything at run time, and waits for you to press **Update now**. `docs/INCIDENT.md` has the runbooks, including the kill switch; `docs/RELEASE.md` the release checklist.
- Updraft asks at most 3 times per task, shows what will really be sent, and says when the text was written by the model. Touching the practice phone during a run pauses it.

## Native apps

Besides this web app the repository holds a native Android phone controller (`android/`, two flavors: `full` and the Play-friendly `play`; build both APKs and see what each does in `android/README.md`), iOS apps (`ios/`) and ESP32 board firmware (`firmware/`). The Android store texts, signing notes and the invariant-to-test table are in `android/release/`; the architecture is `docs/ARCHITECTURE.md` section 12; what needs a phone is the Android section of `docs/DEVICE-TEST-CHECKLIST.md`.

## Layout

`js/apps.js` registry, capabilities and catalog · `js/permissions.js` policy model and screen filter · `js/safety.js` the gate · `js/agent.js` planner loop · `js/sandbox.js` practice phone · `js/store.js` settings (schema 6) · `js/i18n.js`, `js/locale-en.js`, `locales/` languages · `js/instant-grammar/` voice commands per language · `js/camera.js`, `js/ondevice.js` camera and on-device translation · `js/vault.js`, `js/idb.js` the encrypted key vault · `js/textnorm.js`, `js/confusables.js`, `js/risk-words.js` the multilingual gate data · `js/dom-safe.js` Trusted Types helper · `js/warmup.js` connection warm-up · `js/origin.js` risky-origin check · `scripts/` headers, build and dev server · `js/audit.js` activity log · `js/guides.js`, `js/lessons.js`, `js/routines.js` saved guides, lessons and routines · `js/extras.js` their sheets, loaded on first use · `js/nano.js`, `js/capture.js`, `js/passkey.js`, `js/notify.js`, `js/perflog.js` the built-in model, window capture, the passkey lock, notifications and the local performance log · `docs/ARCHITECTURE.md` the design and security model.

## Limits and what is not verified here

The automated tests run in headless Chromium. Real iPhone and Android devices, Safari, Firefox and Samsung Internet, voice recognition and voices, the camera light, the share sheet, installation, real notifications and a hardware passkey are checked by hand with `docs/DEVICE-TEST-CHECKLIST.md`. The thirteen non-English catalogs, their risk words and their voice grammars are machine drafts until a native speaker reviews them (`docs/OWNER-CHECKLIST.md`). No independent penetration test has been done yet: `docs/PENTEST-SCOPE.md` is the brief for one. Chrome's built-in model is whatever the browser ships; screen capture is desktop only; Traditional Chinese uses the simplified catalog.

MIT licensed.
