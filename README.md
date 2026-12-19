# Updraft

A voice and screen agent for your phone, as an installable web app (PWA). No APK, no app store, no build step, no dependencies. Inspired by and ported from [Freefall](https://github.com/walidboulanouar/freefall).

Open the page and install it from your browser (Android: menu, Install app; iPhone/iPad: Share, Add to Home Screen; desktop: the install icon in the address bar). The Install sheet also offers the web app manifest as a download.

## What it can and cannot do (the honest limits)

A web page cannot list the apps installed on your phone, and cannot tap, type or read inside another app. So Updraft works on two surfaces:

| Surface | What the agent can do |
|---|---|
| **Practice phone** (drawn in the page: Directory, Messages, Notes, Settings, Shop, Weather) | Read its element table; in Drive mode tap, type and scroll in it |
| **Your screenshot** (an image you pick, photograph, paste or share) | Explain it, point and draw on it (Guide mode). It never taps anything |

"Scanning your apps" therefore means scanning the practice phone. For your real apps you *declare* which ones you want help with and tell Updraft which app each screenshot is from. That is a declaration, not verification: Updraft cannot check what an image shows.

## Apps & permissions

Everything is off until you turn it on (deny by default). The **Apps** button opens the panel; **Allow recommended** turns on the six practice apps for everyday actions only.

| Capability | What it governs | Asks every time |
|---|---|---|
| Read content | The model sees the text inside the app (otherwise it is shown as `[hidden]`) | no |
| Tap, type and scroll | Use the app's buttons and fields | no |
| Change settings | Flip switches such as Wi-Fi | no |
| Send messages and replies, Place calls, Delete things, Buy and pay, Use the camera, Record voice | The matching high-risk action | **yes**, even when allowed |

Permissions are enforced in code (`js/safety.js`, with a navigation guard in `js/sandbox.js`), not by the prompt. A refused permission ends the run and shows a Blocked card; grants happen only in the panel. "Revoke all" turns everything off and stops any running task. Real apps get one switch (explain screenshots) and one capability (speak answers aloud); tapping, typing, sending and paying are listed as not available.

The local activity log (`localStorage`, newest 300 entries, never sent anywhere) never stores typed text or private content.

## Run it

```
npm start            # http://localhost:8080, bound to 127.0.0.1
npm test             # unit tests (node:test)
npm run test:e2e     # browser tests (Playwright, mobile emulation)
npm run build        # dist/ for deployment
```

The demo model needs no key. For a real model add a key in Settings (OpenAI, Anthropic, Gemini, OpenRouter, Ollama or any OpenAI-compatible server). By default the key is kept for this visit only; switch on "Remember this key on this device" in Settings to keep it in this browser. It is sent only to the host you agreed to; changing the server URL asks again.

## Deploy

Serve the app over HTTPS on **its own origin** (a dedicated domain or subdomain). `localStorage` is shared by every page on an origin, so do not host it under a shared origin such as `user.github.io/`; Updraft warns when it detects one and then keeps API keys in memory only.

```
node scripts/build.mjs     # copy mode: writes dist/ (the app plus _headers), no dependency
```

- **Netlify:** `netlify.toml` already sets the build command, `dist` and Node 22.
- **Cloudflare Pages:** build command `node scripts/build.mjs`, output directory `dist` (Pages has no config file for this).
- Both hosts read `dist/_headers`, which is generated from `scripts/headers.mjs` (the same source the dev server and the `<meta>` policy use). There is no `_redirects` file: the app has no routes.
- Turn off host features that rewrite HTML or JS (Cloudflare Rocket Loader, email obfuscation, auto-minify; Netlify asset optimisation, snippet injection). They break the CSP.
- Security contact and policy: `SECURITY.md` and `.well-known/security.txt`. Owner tasks: `docs/OWNER-CHECKLIST.md`.

## Layout

`js/apps.js` registry, capabilities and catalog · `js/permissions.js` policy model and screen filter · `js/safety.js` the gate · `js/agent.js` planner loop · `js/sandbox.js` practice phone · `js/store.js` settings (schema 3) · `js/origin.js` risky-origin check · `scripts/` headers, build and dev server · `js/audit.js` activity log · `docs/ARCHITECTURE.md` the design and security model.

MIT licensed.
