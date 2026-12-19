# Features and competitor landscape for a web-based (PWA) voice-and-screen agent, late 2026

Research date: 2026-12-19. Scope: what competitors ship, what a mobile browser can do, which features are worth adding to Updraft (`/home/user/Skydive-Mobile`, v1.1.0), and the hard limits of a PWA.

Status labels used below: **Shipped** (stable, on by default), **OT** (origin trial), **Dev trial** (behind a flag), **Unsupported**.

## 1. What do competitors offer as of late 2026, and which features matter most to users?

### Takeaway
Every major competitor that acts on a real device is a native app or an OS feature; none is a web app, and OpenAI Skydive (launched 2026-12-14) is macOS-only with no phone version. The features the vendors lead with are speed, interruptible live voice, camera and screen sharing, visible step-by-step progress, confirmation before sends/deletes/payments, and background completion with a notification. Updraft already has the confirmation and permission model, and lacks the live camera, live voice and background parts.

### Cited Findings

**OpenAI Skydive**
- Launched December 14, 2026 as a feature of the desktop ChatGPT app; users control the computer by speaking. — [TechCrunch](https://techcrunch.com/2026/12/14/openais-skydive-offers-high-speed-voice-controlled-computer-use/)
- Available on macOS through the ChatGPT desktop app; Windows is "soon"; mobile is not mentioned. — [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)
- Speed is the headline claim: OpenAI says 17x faster than its existing offering on the Default tier and 26x on the Fastest tier, about 300 clicks per minute in fastest mode; benchmark tasks averaged two minutes versus 11 minutes for the earlier ChatGPT computer-use feature (all figures are OpenAI's own). — [TechCrunch](https://techcrunch.com/2026/12/14/openais-skydive-offers-high-speed-voice-controlled-computer-use/); [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)
- Pricing: Pro only. 5 hours of Skydive per week on the $100/month plan, 25 hours per week on the $500/month plan. Initially outside the EEA, UK and Switzerland for Pro; Business Premium globally. — [TechCrunch](https://techcrunch.com/2026/12/14/openais-skydive-offers-high-speed-voice-controlled-computer-use/); [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)
- Controls: typed or spoken input, switchable; output as text, drawings and on-screen overlays; the user can watch, redirect or take over; moving the mouse takes control; stop button or Escape twice; it pauses "for a few seconds" and asks before actions such as sending a message or deleting files. The article describes no per-app permissions. — [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)
- Safety: a two-stage real-time system, with an activation probe that flags possible misbehaviour and a second reasoning system that reviews flagged cases. — [TechCrunch](https://techcrunch.com/2026/12/14/openais-skydive-offers-high-speed-voice-controlled-computer-use/)
- Privacy: OpenAI says no images, video or audio are retained; a transcript or action record may be kept if safety checks flag it. — [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)
- Accessibility is a promoted use case: the launch highlighted a user editing video by voice. — [TechCrunch](https://techcrunch.com/2026/12/14/openais-skydive-offers-high-speed-voice-controlled-computer-use/)
- OpenAI's earlier Operator browser agent was folded into ChatGPT agent. — [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent)

**Freefall (open source, the project Updraft is ported from)**
- Self-described as "The #1 open-source alternative to OpenAI Skydive. Talk, it clicks." MIT licensed; about 31.3k stars and 5.4k forks on the page at research time. — [GitHub](https://github.com/walidboulanouar/freefall)
- Platforms: macOS 14+ on Apple silicon is the main target; Windows (unsigned MSI) and Linux (AppImage) are in preview at v0.3.0. No mobile target. — [GitHub](https://github.com/walidboulanouar/freefall)
- Architecture: screen stream plus voice into a planner model that writes one command per line; a fast decision model for yes/no judgments; a safety gate before the executor; a local "brain" server; an MCP server so other agents (Claude Code, Codex, Cursor) use the same gate. — [GitHub](https://github.com/walidboulanouar/freefall)
- Modes: Dry-run, Background (acts inside the target app without moving the pointer), Drive, Guide. A Live mode (preview) keeps a realtime model listening and watching. — [GitHub](https://github.com/walidboulanouar/freefall)
- Other: instant commands that skip the model (about 23 ms p50 in an offline simulation), local speech recognition, spoken replies, no telemetry, password fields never read, MCP HTTP server bound to localhost with a bearer token. — [GitHub](https://github.com/walidboulanouar/freefall)
- Roadmap: signed downloads, more MCP tools and remote brains, more providers, published latency benchmarks. — [GitHub](https://github.com/walidboulanouar/freefall)

**Google: Gemini Live, Astra-derived camera/screen sharing, screen automation**
- Gemini Live was upgraded on December 14, 2026: it runs several requests in parallel while the user keeps talking, can be interrupted mid-task, raises information proactively, and continues working after the user hangs up or locks the phone, then sends a notification. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/)
- Camera and screen: point the camera at items and have them sorted into a Google Sheet; share the screen to compare flights or gifts and have the options written to a Google Doc. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/)
- Control surface: an activity manager at the top of the screen shows step-by-step progress; Gemini asks permission before sending emails, editing shared documents or updating calendar invites; transcripts are kept if History is on. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/)
- Availability: rolling out globally on Android and iOS, free in the Gemini app, 70+ languages and dialects; voice response speed improved by more than 30 percent; daily Live users doubled in six months. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/)
- Screen automation (Gemini acting inside third-party Android apps) is a separate beta: English only, select apps, and Google warns that on-screen instructions may trick the agent. — [Google support](https://support.google.com/gemini/answer/16940971?hl=en)
- Screen automation began on the Galaxy S26 with a limit of 200 requests per day for members (reported March 2026). — [9to5Google](https://9to5google.com/2026/03/13/gemini-screen-automation-limits/)
- Google's live screen sharing shares the whole screen only, and stops when Live is put on hold or the screen is locked. — [Android Central](https://www.androidcentral.com/apps-software/ai/how-use-gemini-live-camera-screen-sharing)

**Apple: Siri AI in iOS 27**
- Apple's September 2026 newsroom post says Siri AI can answer questions or take actions related to the content on the user's screen. — [Apple Newsroom](https://www.apple.com/uk/newsroom/2026/09/siri-ai-a-profoundly-more-capable-and-personal-assistant-is-here/)
- Mechanism: iOS 27 apps embed invisible annotations about on-screen content, so Siri gets app metadata instead of doing OCR on a screenshot; quality depends on third-party adoption, and in testing it worked better from Spotlight than from the Siri app. — [MacStories](https://www.macstories.net/stories/ios-and-ipados-27-review/6/)
- A preview in the iOS 27.3 beta lets any app bring its content and actions into Siri AI through App Intents. — [Macworld](https://macworld.com/article/3276244/with-ios-27-3-the-siri-ai-floodgates-are-about-to-open.html)
- Safari 27.3 was released December 14, 2026. — [Apple Safari 27.3 release notes](https://developer.apple.com/documentation/safari-release-notes/safari-27-release-notes.md)

**Microsoft Copilot Vision**
- Copilot Vision works in the Copilot mobile app on iOS and Android and answers questions about what the camera or screen shows; mobile vision and screen share are being enabled gradually. — [Microsoft Support](https://support.microsoft.com/topic/using-copilot-vision-with-microsoft-copilot-3c67686f-fa97-40f6-8a3e-0e45265d425f)
- On Android, Copilot can share the whole screen only, not a single app (reported September 2025). — [Windows Latest](https://www.windowslatest.com/2025/09/25/microsoft-copilot-for-android-takes-on-gemini-live-with-share-screen-feature-now-rolling-out)

**Perplexity Assistant**
- Launched on Android in January 2025 as an assistant that works with other apps. — [TechCrunch](https://techcrunch.com/2025/01/23/perplexity-launches-an-assistant-for-android)
- Perplexity has not explained how its multi-app actions work technically. — [Android Authority](https://androidauthority.com/perplexity-assistant-android-3519824)

### Inferences
- The competitive set splits three ways: (a) OS vendors with privileged hooks (Gemini screen automation, Siri AI annotations), (b) desktop agents with accessibility or input-injection permissions (Skydive, Freefall), (c) "look and talk" assistants that only see a shared camera or screen (Copilot Vision, Gemini Live sharing). A PWA can only compete in group (c), and on mobile only through the camera and user-supplied images, because mobile browsers have no screen capture (see section 2).
- Features users are being trained to expect, ranked by how often vendors lead with them: (1) low latency, (2) natural interruptible voice, (3) live camera or screen input, (4) visible progress with the ability to take over, (5) confirmation before irreversible actions, (6) background completion plus notification, (7) many languages (Gemini: 70+), (8) accessibility.
- Updraft's real differentiators against all of these: no install, no account, free, bring-your-own key, an offline demo model, a per-app permission model enforced in code (none of the sources describe per-app, per-capability switches for Skydive), a local activity log, and no telemetry. A safe practice phone is also unique: it is a teaching tool, which none of the competitors offer.
- Google's own warning about on-screen prompt injection in screen automation supports keeping Updraft's rule that screenshots are untrusted data and Guide mode never acts.
- Price is an opening: Skydive costs at least $100 per month with weekly hour caps, and is absent on phones and in the EEA/UK/Switzerland.

### Gaps
- Rabbit (R1 / rabbitOS): no reliable late-2026 source found; one search returned nothing on it. Its current status is unknown.
- Third-party Android accessibility-service agents: no source collected in this pass. Google Play's policy on AccessibilityService use by agents was not checked.
- Perplexity Assistant after January 2025 (iOS version, 2026 changes) was not found.
- Whether Copilot Vision screen share works on iOS, and whether mobile Vision is free or Pro-only, is contradictory across Microsoft pages (a 2025 release note says free in the US; a Copilot Labs page says Pro only). The newer state was not confirmed.
- ChatGPT mobile voice with camera/screen share and ChatGPT agent on mobile in late 2026: not researched beyond the note that Operator was merged into ChatGPT agent.
- Whether App Intents for third-party apps reached general availability in iOS 27.3 final (the source describes the beta).
- No user survey or usage data was found on which features users value most; the ranking above is inferred from vendor emphasis.

## 2. Which web platform capabilities are available on mobile in late 2026, and on which browsers?

### Takeaway
Mobile browsers still give a web app no screen capture and no on-device Gemini Nano, so "see my real screen" and "built-in offline LLM" are desktop-only. What does work on phones is camera and microphone capture, speech recognition and synthesis (partial), WebGPU, and on Chrome for Android the Translator and Language Detector APIs; Web Share Target works on Android but not on iOS.

### Cited Findings

**Screen capture**
- `getDisplayMedia()` is not supported in Chrome for Android (caniuse, through version 150) or Firefox for Android (through 152). — [caniuse](https://caniuse.com/mdn-api_mediadevices_getdisplaymedia)
- The web-features explorer marks Chrome Android as unsupported for screen capture. — [web-features explorer](https://web-platform-dx.github.io/web-features-explorer/features/screen-capture/)
- Chromium's own intent for CapturedSurfaceResolution states Android and Android WebView do not support the getDisplayMedia API. — [blink-dev](https://groups.google.com/a/chromium.org/g/blink-dev/c/jdCVfxAUFLc)
- Mobile browsers historically exposed the method but always rejected with NotAllowedError; Firefox hid it on Android so feature detection works. — [Mozilla bug 1624181](https://bugzilla.mozilla.org/show_bug.cgi?id=1624181)

**Chrome built-in AI (Gemini Nano)**
- Prompt API: stable for web pages from Chrome 148 and for extensions from Chrome 138; sampling parameters are in an origin trial. — [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis)
- Prompt API platforms: Windows 10/11, macOS 13+, Linux, and ChromeOS on Chromebook Plus. Not supported on "Chrome for Android, iOS, and ChromeOS on non-Chromebook Plus devices" (page last updated October 21, 2026). — [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api)
- Prompt API hardware: at least 22 GB free disk; GPU with strictly more than 4 GB VRAM, or CPU with 16 GB RAM and 4 cores. — [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api)
- Prompt API modalities: image and audio input (audio requires a GPU), text output only; languages en, ja, es, de, fr. — [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api)
- Prompt API is available to top-level windows and same-origin iframes by default, and not in Web Workers. — [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api)
- Translator API: stable on desktop from Chrome 138 and on **Chrome for Android from Chrome 161** (including Custom Tabs; not WebView). — [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis)
- Language Detector API: stable on desktop from Chrome 138 and on **Chrome for Android from Chrome 157**. — [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis)
- Summarizer API: stable from Chrome 138; Writer, Rewriter and Proofreader are in developer trial (the page is internally inconsistent on Proofreader, also calling it an origin trial). — [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis)
- None of these APIs is documented for iOS. — [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis)

**Speech**
- Speech recognition: caniuse lists Chrome for Android and Safari on iOS (14.5 onward) as partial support. — [caniuse](https://caniuse.com/speech-recognition); the web-features explorer instead marks it "limited availability" and unsupported on Chrome Android and Safari iOS — [web-features explorer](https://web-platform-dx.github.io/web-features-explorer/features/speech-recognition). The sources conflict.
- `SpeechRecognition.processLocally` forces on-device recognition; the default is false. — [MDN](https://developer.mozilla.org/docs/Web/API/SpeechRecognition/processLocally)
- Chrome's on-device Web Speech shipped first on Windows, Mac and Linux, with ChromeOS to follow; Android was not in the initial scope. — [blink-dev Intent to Ship](https://groups.google.com/a/chromium.org/g/blink-dev/c/VNOok2dbmHM)
- Safari 27 fixed `speechSynthesis.cancel()` removing utterances queued by later `speak()` calls. — [WebKit blog](https://webkit.org/blog/17967/news-from-wwdc26-webkit-in-saf)

**WebGPU and in-browser models**
- WebGPU shipped on Android in Chrome 121 for devices on Android 12+ with Qualcomm or ARM GPUs, and in Safari 26 (which covers iOS). — [web.dev](https://web.dev/blog/webgpu-supported-major-browsers)
- Transformers.js and ONNX Runtime already use WebGPU for in-browser inference. — [web.dev](https://web.dev/blog/webgpu-supported-major-browsers)
- Safari 27 added the WGSL `clip_distances` built-in and WebGPU fixes, WebAssembly JSPI, and the Service Worker static routing API. — [WebKit blog](https://webkit.org/blog/17967/news-from-wwdc26-webkit-in-saf)

**Install, share, badges, sync**
- Web Share Target: supported in Chrome and Chrome for Android; **not supported in Safari on iOS** (through 27.1 on the manifest `share_target` table). — [caniuse share_target](https://caniuse.com/mdn-manifests_webapp_share_target); [caniuse share targets](https://caniuse.com/wf-app-share-targets)
- Badging API: listed as supported in Safari from 17.0 and in Chrome. — [caniuse](https://caniuse.com/wf-badging)
- Barcode Detection: Chromium-only; not supported in Safari on iOS. — [caniuse](https://caniuse.com/mdn-api_barcodedetector); [web-features explorer](https://web-platform-dx.github.io/web-features-explorer/only-in/browsers/chromium)
- iOS: all browsers use WebKit, so PWA limits apply to every iOS browser; iOS Safari has no Background Sync; web push arrived in iOS 16.4 for installed web apps. — [MagicBell guide](https://www.magicbell.com/blog/pwa-ios-limitations-safari-support-complete-guide) (vendor blog, medium reliability)
- A developer reports that on iOS 26 adding a web app to the home screen takes at least five taps. — [Apple Developer Forums](https://developer.apple.com/forums/thread/801602) (user report, not an Apple statement)
- Safari 27 ships a Safari MCP server that lets AI agents control the browser, enabled in Safari > Settings > Developer. — [9to5Mac](https://9to5mac.com/2026/09/17/webkit-blog-breaks-down-whats-new-with-safari-27-for-developers-including-mcp-support/)

**Summary table (from the findings above; "?" means not verified in this pass)**

| Capability | Android Chrome | iOS Safari / home-screen app | Desktop Chrome | Status |
|---|---|---|---|---|
| Camera/mic (`getUserMedia`) | yes | yes | yes | ? not re-verified, long shipped |
| Screen capture (`getDisplayMedia`) | **no** | **no** (?) | yes | Shipped desktop only |
| Speech recognition | partial | partial | yes | Shipped, partial |
| On-device speech (`processLocally`) | ? (not in initial scope) | ? | yes | Shipped desktop |
| Speech synthesis | yes (?) | yes | yes | Shipped |
| Prompt API (Gemini Nano, multimodal) | **no** | **no** | yes, Chrome 148+ | Shipped desktop only |
| Translator API | yes, Chrome 161+ | no | yes, 138+ | Shipped |
| Language Detector API | yes, Chrome 157+ | no | yes, 138+ | Shipped |
| Summarizer API | ? | no | yes, 138+ | Shipped |
| Writer / Rewriter / Proofreader | ? | no | flag | Dev trial |
| WebGPU | yes, Chrome 121+, Android 12+ | yes, Safari 26+ | yes | Shipped |
| Web Share Target | yes | **no** | yes | Shipped Chromium only |
| Badging | yes (installed) | yes (?) Safari 17+ | yes | Shipped |
| Barcode Detection | yes | no | partial | Chromium only |
| Background Sync | ? | no | ? | Chromium only |
| Web push | yes | yes, installed only (16.4+) | yes | Shipped |

### Inferences
- Updraft's existing `share_target` in `manifest.webmanifest` (handled in `sw.js`) does nothing on iPhone. iOS users need the paste, pick-a-photo and camera paths to be first-class, and the UI should say so on iOS.
- The only way to get real screen pixels on a phone is the user taking a screenshot and handing it over. On desktop, `getDisplayMedia` can supply a live tab, window or screen, so "live Guide mode" is a desktop-only feature.
- Gemini Nano through the Prompt API is a free, private, multimodal model for desktop Chrome users (image input, text output). It fits Updraft's provider abstraction as a sixth provider but will never run on the phones the app targets, and needs 22 GB of disk.
- Translator and Language Detector on Chrome for Android make offline, free on-screen-text translation feasible on Android once the model has OCR text or the cloud model has transcribed the screenshot; iOS needs the cloud model to translate instead.
- Since on-device speech recognition is not confirmed on mobile, voice input on Android Chrome and iOS Safari probably sends audio to Google or Apple servers. The app should disclose that, and treat voice as optional (it already does).
- WebGPU on both mobile platforms makes a small on-device model (WebLLM or Transformers.js) technically possible, but it conflicts with three Updraft constraints: no dependencies, a CSP of `script-src 'self'` with no `wasm-unsafe-eval`, and a fast first load (models are hundreds of MB to GBs).

### Gaps
- Not verified in this pass, with no source collected: Screen Wake Lock, Vibration, Contact Picker, Web NFC, File Handling, Periodic Background Sync, OPFS, WebNN, and Samsung Internet support for anything. General knowledge suggests Wake Lock and OPFS are available on both mobile platforms, Vibration/Contact Picker/Web NFC are Android-Chromium only, and File Handling is desktop-Chromium only, but these need checking against MDN or caniuse before the report states them as fact.
- iOS `getDisplayMedia`: no direct source collected; the "no" in the table is unverified.
- Whether `processLocally` works on Chrome for Android in late 2026: sources were unclear.
- Whether the Summarizer API works on Chrome for Android: the docs page gives no platform breakdown.
- Status of home-screen web apps and push in the EU on iOS 27: one vendor blog claims push does not work in EU PWAs; this was not confirmed against an Apple source and may be outdated.
- No reliable mobile token-per-second benchmarks for WebLLM/Transformers.js: only unverified personal-blog figures were found.
- The WebKit page fetched was the WWDC26 beta post; the final Safari 27.0 feature list (83 features according to a third party) was not read.

## 3. Which features are worth adding, with effort and implementation notes for this codebase?

### Takeaway
The highest-value, lowest-risk additions are a live camera "point and ask" mode, multi-language UI plus on-screen translation, live screen capture on desktop, saved how-to guides with replay and sharing, and accessibility work. A browser extension, MCP integration, wake word and bundled on-device LLM are feasible but costly or in tension with the app's security model, and should be deferred.

### Cited Findings
- Updraft today: vanilla JS PWA, no build step, no dependencies; two surfaces (practice phone, user screenshot); Guide mode on screenshots never taps. — `/home/user/Skydive-Mobile/README.md`
- Permissions are deny-by-default and enforced in code (`js/safety.js`, navigation guard in `js/sandbox.js`); high-risk capabilities ask every time; local activity log of 300 entries. — `/home/user/Skydive-Mobile/README.md`
- The agent talks to a surface through `snapshot()`, `currentApp()`, `resolve()`, `execute()`, `elementAt()`, `focused()`, `image()`. — `/home/user/Skydive-Mobile/docs/ARCHITECTURE.md` section 2.1
- Voice input uses `SpeechRecognition`/`webkitSpeechRecognition` with `continuous` and `interimResults`, hold to talk; language is a free-text setting. — `/home/user/Skydive-Mobile/js/voice.js`, `/home/user/Skydive-Mobile/index.html`
- Photo input today is a file input with `capture="environment"`, paste, and a Web Share Target that stores one image in a cache and reopens the app. — `/home/user/Skydive-Mobile/index.html`, `/home/user/Skydive-Mobile/sw.js`, `/home/user/Skydive-Mobile/js/app.js`
- CSP is `default-src 'none'; script-src 'self'; ... connect-src 'self' https: http://localhost:* http://127.0.0.1:*; worker-src 'self'`; Permissions-Policy allows microphone and camera for self only. — `/home/user/Skydive-Mobile/_headers`
- Manifest has `lang: "en"`, two shortcuts, a `share_target`, and `launch_handler`. — `/home/user/Skydive-Mobile/manifest.webmanifest`
- Competitor evidence used for prioritisation: Gemini Live camera/screen sharing, activity manager, 70+ languages, background completion; Skydive overlays, takeover and accessibility emphasis; Freefall Dry-run mode and MCP server. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/); [ITPro](https://www.itpro.com/artificial-intelligence/agentic-ai/everything-you-need-to-know-about-skydive-openais-new-computer-agent); [GitHub Freefall](https://github.com/walidboulanouar/freefall)
- Platform evidence used for feasibility: no mobile `getDisplayMedia`; Prompt API desktop only; Translator/Language Detector on Chrome for Android; Web Share Target absent on iOS. — [caniuse](https://caniuse.com/mdn-api_mediadevices_getdisplaymedia); [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api); [Chrome built-in APIs](https://developer.chrome.com/docs/ai/built-in-apis); [caniuse share_target](https://caniuse.com/mdn-manifests_webapp_share_target)

### Inferences

Everything in this subsection is a recommendation derived from the findings above, not a sourced fact. Effort is for one developer familiar with the codebase: S = up to 1 day, M = 2 to 4 days, L = 1 to 2 weeks, XL = more than 2 weeks. "Works on" reflects section 2.

**Tier 1: do next (high value, fits the architecture)**

| # | Feature | Works on | Effort | Notes for this codebase |
|---|---|---|---|---|
| 1 | **Live camera "point and ask"** (Astra-like). Hold the phone at a thing or at another screen, ask by voice, get a spoken answer with the pointer drawn on the frame | Android, iOS, desktop | M | New `CameraSurface` implementing the 2.1 Surface contract with `kind: 'photo'` semantics (read-only, `execute` never acts). `getUserMedia({video:{facingMode:'environment'}})`, draw a frame to a canvas only when the user asks (not a continuous upload), downscale to about 1024 px, reuse the existing photo pipeline and `overlay.js`. Gate behind the existing "Use the camera" capability, which already asks every time. Add a visible "camera on" indicator and stop tracks on `visibilitychange`. CSP needs no change (`img-src blob:` exists; add `media-src 'self' blob:` for the `<video>` element). This is the single best substitute for the missing mobile screen capture: a user can point one device at another |
| 2 | **Multi-language UI and voice** | all | M | No i18n layer exists; strings are inline in `index.html` and JS. Add a `js/i18n.js` with a flat key table per locale and a `t()` helper, `lang`/`dir` set on `<html>` (RTL for Arabic, Hebrew, Urdu), locale JSON files precached in `sw.js`. Replace the free-text language field with a select of BCP-47 tags and populate TTS voices from `speechSynthesis.getVoices()`. Tell the model the reply language in `js/prompt.js`. Instant commands in `js/instant.js` and `js/commands.js` are English keyword matches and need per-locale synonyms. Gemini Live's 70+ languages sets the bar; 8 to 10 well-tested locales is a realistic start |
| 3 | **Translate what is on the screen** | cloud model: all. On-device: Chrome Android 161+, desktop Chrome | S (cloud) + S (on-device) | Cloud path is a prompt preset in Guide mode ("translate every label, keep positions") rendered by `overlay.js` as labels on the image. On-device path feature-detects `Translator` and `LanguageDetector` and translates model output or practice-phone text without a network call. Always feature-detect; never required |
| 4 | **Live screen capture on desktop** ("watch my screen and guide me") | desktop Chrome/Edge/Safari/Firefox only | M | `getDisplayMedia()` behind feature detection and a user gesture; hide the button on mobile where it rejects. Grab a frame on demand into the existing photo surface, so the "never taps" guarantee is unchanged. Treat captured pixels as untrusted input exactly like screenshots (prompt-injection rule stays). Add `display-capture=(self)` to Permissions-Policy. Stop the track when the task ends |
| 5 | **Saved guides: history, replay, share a how-to** | all | M | Record each Guide or Drive run as a list of steps (instruction text plus pointer/overlay coordinates, no private content, same redaction rule as `audit.js`). Store in IndexedDB (images are too large for `localStorage`). Replay steps on the practice phone or over the screenshot. Share via `navigator.share` with a generated image or text, or export a self-contained JSON/HTML file. A public link would need a server, which the app does not have: keep it file-based, or encode small text-only guides in the URL fragment so nothing reaches a server. Never include the screenshot in a share without an explicit choice |
| 6 | **Accessibility pass** | all | M | Skydive markets accessibility; for Updraft it is also the most defensible use. Items: ARIA live region for agent steps and the confirmation pill, full keyboard and switch access (every control reachable, visible focus, no hold-only gestures: hold-to-talk needs a tap-to-toggle alternative), `prefers-reduced-motion` for the flying companion, high-contrast theme, a magnifier lens over the screenshot at the pointer, "describe this screen" preset for low-vision users with TTS, adjustable speech rate. Add axe checks to the Playwright e2e suite |
| 7 | **Dry-run / preview mode** | all | S | Freefall has it and Updraft does not list it. Run the planner, show the planned steps in the transcript and overlay, execute nothing. Implement as a flag checked in `js/agent.js` before `surface.execute`; the gate in `js/safety.js` still evaluates so the user sees what would be blocked |
| 8 | **iOS input path polish** | iOS | S | Because Share Target is absent on iOS, make paste and "pick from Photos" the primary buttons there, add an in-app tip to screenshot and switch back, and show iOS-specific install steps. Detect standalone mode to hide the install sheet |
| 9 | **Progress strip with takeover** | all | S | Gemini's activity manager and Skydive's takeover are the expected control surface. Show numbered steps, a persistent Stop, and pause when the user touches the practice phone during a run. Most state already exists in `js/agent.js` |

**Tier 2: valuable, more work or narrower reach**

| # | Feature | Works on | Effort | Notes |
|---|---|---|---|---|
| 10 | **Built-in Gemini Nano provider** (free, private, offline, image input) | desktop Chrome 148+ with qualifying hardware only | M | New provider in `js/providers.js` using `LanguageModel.availability()` and `create({expectedInputs:[{type:'image'}]})`. No key, no network after download. Not available in workers, top-level only, which matches the app. Warn about the 22 GB requirement and download. Small model: restrict it to Guide explanations and a constrained command grammar, and keep `safety.js` as the authority |
| 11 | **Routines / macros** | all | M | Named, saved tasks ("check weather then message Sam") that replay through the normal planner and gate; no stored permission bypass, each run re-checks policy and re-asks for high-risk steps. Expose as manifest `shortcuts` only for built-in ones (shortcuts are static) and as chips in the UI |
| 12 | **Teach mode: guided tutorials** | all | M | Scripted lessons on the practice phone ("send your first message", "turn on Wi-Fi") where the agent points and the user taps, with completion tracking. Uses Guide mode plus `elementAt()` hit testing. Strong fit for older or first-time smartphone users and needs no model (works with the demo model offline) |
| 13 | **Streaming and realtime voice** | all (cloud key needed) | L | Sentence-by-sentence TTS from streamed model output and barge-in (stop speaking when the user talks) are achievable with current APIs and give most of the perceived speed. True realtime speech-to-speech needs a provider realtime API over WebSocket/WebRTC with the user's key in the browser; `connect-src` would need `wss:`. Do streaming first |
| 14 | **Notifications and badge for finished tasks** | Android, desktop; iOS installed apps | S (local) / L (push) | Local `Notification` plus `navigator.setAppBadge` when a run finishes while the tab is hidden: small. Real web push needs a push server and VAPID keys, which contradicts the no-backend design; skip. A PWA cannot keep working after the screen locks the way Gemini Live does |
| 15 | **Wake Lock during a run** | to verify | S | Keep the screen on while the agent works or the camera is live; release on finish. Support needs verification (see Gaps) |
| 16 | **Encrypted key storage and remember-key switch** | all | M | Already listed as P2 item 20 in ARCHITECTURE.md. Relevant here because camera and live capture raise the value of the data passing through the page |

**Tier 3: feasible but defer (cost, risk, or conflict with stated constraints)**

| # | Feature | Verdict | Why |
|---|---|---|---|
| 17 | **Bundled on-device LLM (WebLLM / Transformers.js)** | Defer; optional download at most. XL | Needs WebGPU (present on Android 12+ and iOS 26+), a third-party runtime (breaks "no dependencies"), `'wasm-unsafe-eval'` in CSP, hundreds of MB to several GB of model in Cache/OPFS, and it will be slow and memory-limited on mid-range phones. Small vision models are weak at pointing accurately. If done, vendor the runtime, pin hashes, load it in a dedicated worker, make it opt-in |
| 18 | **Companion browser extension that acts on real web pages** | Separate product. XL | Technically the only "no APK" way to act on something real: a Manifest V3 extension with a content script can read the DOM and click. Limits: desktop Chromium/Firefox and Safari; on phones only Firefox for Android, Safari on iOS (shipped inside a native app, so App Store) and a few others support extensions, and Chrome for Android does not. Security cost is high: host permissions over every site, direct exposure to prompt injection from page content (Google warns of exactly this for its own screen automation), store review. If built: per-site allow-list reusing the per-app permission model, `activeTab` only, DOM-derived element table through the same Surface contract and the same `safety.js` gate, confirmation on every submit/pay/delete, never on banking or password fields |
| 19 | **MCP / tool integrations** | Defer. L | Freefall exposes an MCP server on localhost; a web page cannot host a server. Updraft could be an MCP client to remote HTTP servers the user adds, but each server is a new data exfiltration path and needs CORS. If added: off by default, per-server permission entry in the Apps panel, tool output treated as untrusted, `connect-src` already allows `https:` |
| 20 | **Hands-free wake word** | Do not build as always-on. M for a limited version | Browsers have no background microphone; it only works while the page is open, visible and unlocked. Using `SpeechRecognition` continuously streams audio to the browser vendor on mobile (on-device recognition is unconfirmed there), which is a privacy problem. An acceptable variant: an explicit "hands-free session" toggle, with a clear listening indicator and auto-off after a timeout, that listens for "Updraft" while the app is in the foreground |
| 21 | **Barcode/QR, Contact Picker, NFC** | Skip or tiny extras | Chromium-Android only; marginal to the core job. A QR scan in camera mode can be done by the cloud model |

**Suggested order**: 8, 7, 9 (small polish) then 1 (camera), 2 and 3 (languages), 6 (accessibility), 5 (guides), 4 (desktop capture), then 10 and 12.

**Speed notes tied to these features** (the user asked for it to work "very fast"): keep the instant-command path for all new locales; downscale camera and capture frames before upload; stream model output and speak the first sentence early; precache locale files in the service worker; lazy-load camera, capture and i18n modules with dynamic `import()` so first paint is unchanged.

**Security notes that apply to every new input**: camera frames, captured screens and shared guides are untrusted data, same as screenshots; no new surface gets an `execute` that acts on anything real; every new capability gets an entry in `js/apps.js` and goes through `js/safety.js`; Permissions-Policy and CSP are widened only by the specific directive needed (`display-capture`, `media-src blob:`).

### Gaps
- No user research on Updraft's actual users exists in the repo, so priority reflects competitor emphasis and platform feasibility, not measured demand.
- Effort estimates were not validated by prototyping.
- Pointing accuracy of each provider's vision model on camera frames (as opposed to clean screenshots) was not tested.
- Realtime speech API details per provider (browser-usable endpoints, ephemeral keys, pricing) in late 2026 were not researched.
- Extension store policies for agentic extensions in late 2026 were not checked.

## 4. What can a PWA never do on iOS/Android compared with native, and what are the alternative paths?

### Takeaway
A web app cannot see or control other apps on a phone, cannot capture the screen, cannot listen or work in the background, and cannot enumerate installed apps; these are sandbox boundaries, not missing features that will arrive soon. The only routes around them are native (an Android accessibility service, or OS-vendor integrations such as App Intents), which the user has ruled out for now.

### Cited Findings
- A web page cannot list installed apps or tap, type or read inside another app; Updraft's "scan" is of its practice phone and real apps are declared by the user. — `/home/user/Skydive-Mobile/README.md`
- Mobile browsers do not implement screen capture: `getDisplayMedia` is unsupported in Chrome for Android and Firefox for Android. — [caniuse](https://caniuse.com/mdn-api_mediadevices_getdisplaymedia); [blink-dev](https://groups.google.com/a/chromium.org/g/blink-dev/c/jdCVfxAUFLc)
- Chrome's built-in Gemini Nano APIs are not available on Chrome for Android or on iOS. — [Prompt API docs](https://developer.chrome.com/docs/ai/prompt-api)
- iOS has no Web Share Target, so an iOS web app cannot appear in the system share sheet. — [caniuse share_target](https://caniuse.com/mdn-manifests_webapp_share_target)
- iOS Safari has no Background Sync, and all iOS browsers share WebKit's limits. — [MagicBell guide](https://www.magicbell.com/blog/pwa-ios-limitations-safari-support-complete-guide) (vendor blog)
- The native competitors rely on capabilities with no web equivalent: Gemini continues tasks after the phone is locked and notifies on completion; Gemini screen automation acts inside Android apps (beta, select apps, English); Siri AI reads app-provided on-screen annotations and App Intents. — [Google blog](https://blog.google/innovation-and-ai/products/gemini-app/new-gemini-live-agent/); [Google support](https://support.google.com/gemini/answer/16940971?hl=en); [MacStories](https://www.macstories.net/stories/ios-and-ipados-27-review/6/)
- On iOS there is no API for a third-party app to invoke another app's intents directly; Siri/Shortcuts is the orchestrator. — [Apple WWDC26 session 8011](https://developer.apple.com/videos/play/wwdc2026/8011/) (as summarised by search; not read in full)
- Even Google's and Microsoft's native assistants share only the whole screen, and Google's stops when the screen locks. — [Android Central](https://www.androidcentral.com/apps-software/ai/how-use-gemini-live-camera-screen-sharing); [Windows Latest](https://www.windowslatest.com/2025/09/25/microsoft-copilot-for-android-takes-on-gemini-live-with-share-screen-feature-now-rolling-out)

### Inferences
- Permanent limits for Updraft as a PWA, on both platforms: no control of other apps; no reading of other apps' content; no list of installed apps; no live screen capture on phones; no always-on microphone or wake word; no work after the tab is backgrounded or the phone locked; no access to SMS, call log, notifications of other apps, or system settings. The README already states the first three plainly, and that honesty should carry into any marketing.
- iOS is the tighter platform: additionally no share-sheet entry, no Background Sync, no built-in AI APIs, install only through Add to Home Screen.
- Future options, flagged only because the user does not want an APK today:
  - **Trusted Web Activity (Android)**: wraps the same PWA for Play Store listing. It is still Chrome rendering the web app, so it adds distribution, not capabilities. It is an APK/AAB.
  - **Capacitor or similar wrapper**: same web code plus native plugins (MediaProjection screen capture on Android, ReplayKit broadcast on iOS, native speech). Screen viewing becomes possible; control of other apps still does not on iOS. Requires store builds.
  - **Android AccessibilityService**: the only way to tap and type in other Android apps, and what "phone agent" apps use. Requires a native APK, an explicit system permission, and (for Play distribution) compliance with Google's accessibility-API policy. No iOS equivalent exists for third parties.
  - **iOS**: the realistic path is exposing actions through App Intents/Shortcuts from a native app so Siri AI can orchestrate; a third-party app cannot drive other apps.
  - **Browser extension** (section 3, item 18): the one non-APK path to acting on something real, limited to web pages and mostly to desktop.
- If any native path is taken later, Updraft's Surface contract (section 2.1 of ARCHITECTURE.md) and code-enforced permission gate are the parts that carry over: a native bridge would be one more Surface, and the per-app permission UI the user asked for would then govern real apps instead of declared ones.

### Gaps
- Google Play's current policy text on AccessibilityService use by AI agents was not retrieved.
- Whether Apple permits any third-party screen-understanding beyond ReplayKit broadcast extensions in iOS 27 was not researched.
- TWA and Capacitor capability claims above come from general knowledge, not from sources collected in this pass; they should be verified before being presented as fact.
- The WWDC26 session statement on App Intents was taken from a search summary, not the session itself.
