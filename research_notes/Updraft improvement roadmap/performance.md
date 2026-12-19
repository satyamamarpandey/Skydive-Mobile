# Performance: making the Updraft PWA start and respond as fast as possible on mobile (state: 19 Dec 2026)

Method note for the report writer. "Measured locally" means: Playwright 1.63 + headless Chromium 158, Pixel 7 emulation, repo at commit `6cf5278` (v1.1.0), median of 3-5 runs, fresh browser context per cold run. Throttling through CDP: `Emulation.setCPUThrottlingRate 4`; "slow 4G" = Lighthouse's DevTools-throttling values (562.5 ms request latency, 1.44 Mbit/s down, 675 kbit/s up); "fast 4G" = Chrome DevTools preset (165 ms, 8.1 Mbit/s down). The server was a local HTTP/1.1 server without TLS, so real hosts (HTTP/2 or 3, TLS, CDN) will differ: absolute numbers are a lab baseline, the ratios between variants are the useful part. Variants (brotli, modulepreload, esbuild bundle, different service-worker navigation strategy) were produced by a throwaway server in the scratchpad that rewrites responses in flight; no repo file was changed. Scripts: `/tmp/claude-0/s/210607254708/scratchpad/{vserve,measure,run1,run2,run3,run4,run5,run6,sizes}.mjs` (session-scoped, may be cleaned up). No real provider API keys were available, so model time-to-first-token was not measured; provider figures are from documentation and from Freefall's README.

## 1. Current baseline: cold and warm load, LCP/CLS, bytes, module waterfall, time until the user can type or talk

### Takeaway
Updraft is already small (195 KB of JS, 29 KB of CSS, no web fonts, no third parties) and a warm launch from the service worker is ready in about 0.1 s even at 4x CPU slowdown; the weak spots are the cold load on a slow network (3.7 s until the ask box works, because 21 uncompressed requests arrive in a 3-level module waterfall) and a layout shift of 0.60 on any throttled network, six times the "good" limit. INP-type latency is good (worst interaction 96 ms at 4x CPU).

### Cited Findings

Bytes and structure (measured locally, `sizes.mjs`):

| Asset | Raw | gzip -9 | brotli 11 |
|---|---:|---:|---:|
| `index.html` | 11,234 | 3,431 | 2,721 |
| `css/app.css` | 28,587 | 6,654 | 5,801 |
| 18 JS modules, total | 195,381 | 63,716 | 55,304 |
| `sw.js` | 4,060 | 1,609 | 1,349 |
| Same JS bundled + minified by esbuild (throwaway build) | 119,201 | 41,003 | 36,347 |
| CSS minified by esbuild | 23,981 | 6,098 | 5,408 |
| `icons/icon-512.png` / `icon-192.png` / `maskable-512.png` | 80,818 / 18,679 / 32,898 | n/a | n/a |
| 3 manifest screenshots (not fetched on page load) | 1,133,693 | n/a | n/a |

- Largest modules: `sandbox.js` 36.1 KB, `app.js` 27.1 KB, `permissions-ui.js` 20.7 KB, `agent.js` 19.3 KB, `commands.js` 14.1 KB, `demo.js` 12.8 KB (raw). — measured locally, files under `/home/user/Skydive-Mobile/js/`
- Module discovery takes 3 network levels after the HTML: `app.js` → 13 modules it imports → 4 more (`commands.js`, `prompt.js`, `instant.js`, `demo.js`, found only after `agent.js` arrives). Longest static import chain is 5 deep (`app.js → agent.js → safety.js → permissions.js → apps.js`), but because `app.js` imports most modules directly, only 3 round-trip levels are needed. — measured locally from the import graph
- `index.html` has one render-blocking stylesheet and one `<script type="module" src="js/app.js">`; no `modulepreload`, no `preconnect`, no web fonts (system font stack in `css/app.css` line 17). — `/home/user/Skydive-Mobile/index.html`, `/home/user/Skydive-Mobile/css/app.css`
- A cold page load makes 21 requests and transfers 248,029 bytes from the repo's own server (`scripts/serve.mjs` sends no compression and `cache-control: no-cache` on everything). — measured locally

Cold load, current code (median, onboarded profile, demo provider, service worker blocked):

| Condition | TTFB | FCP = LCP | Ask box working (`data-ready`) | Total blocking time | CLS |
|---|---:|---:|---:|---:|---:|
| No throttling | 3 ms | 44 ms | 78 ms | 0 | 0 |
| 4x CPU | 3 ms | 156 ms | 249 ms | 88 ms | 0 |
| 4x CPU + fast 4G | 166 ms | 528 ms | 1,177 ms | 82 ms | **0.596** |
| 4x CPU + slow 4G | 564 ms | 1,584 ms | **3,735 ms** | 80 ms | **0.596** |

- "Ask box working" is the moment `document.body.dataset.ready = '1'` is set at the end of `app.js`; the `<textarea id="ask">` is in the static HTML and can be focused at first paint, but the submit, mic and chip handlers do not exist until then. So on slow 4G there are about 2.2 s (1.58 s → 3.74 s) in which the UI is visible but dead. — measured locally; `/home/user/Skydive-Mobile/js/app.js` line 669
- Startup main-thread work at 4x CPU is two long tasks (82 ms and 111 ms). — measured locally
- LCP equals FCP in every run because the LCP candidate is a small text element (4,300 px²); the practice phone is drawn by JavaScript out of many small elements and never becomes a larger candidate. On a fresh profile the LCP element is the welcome dialog paragraph (316 ms at 4x CPU). — measured locally
- The 0.596 layout shift has two parts: 0.035 when the suggestion chips are inserted (the `#chips` row grows from 2 px to 31 px and pushes the dock up 29 px), and 0.561 one frame later when the whole stage moves as `fitPhone()` applies `transform: scale(0.744)` to the phone after it was first laid out unscaled. `fitPhone` runs from a `ResizeObserver` / `requestAnimationFrame`, i.e. after the first render. It only counts as a shift when the page has already painted before `app.js` runs, which is why it shows up on throttled networks and not on a fast one. — measured locally (`run3.mjs`, `run4.mjs`); `/home/user/Skydive-Mobile/js/app.js` lines 65-77, 395
- Core Web Vitals "good" targets are LCP ≤ 2.5 s, INP ≤ 200 ms and CLS ≤ 0.1, judged at the 75th percentile of page loads. — [web.dev, Web Vitals](https://web.dev/articles/vitals)

Warm load (second visit, service worker controlling the page):

| Condition | TTFB | FCP | Ask box working |
|---|---:|---:|---:|
| No throttling | 5 ms | 32 ms | 58 ms |
| 4x CPU | 5 ms | 84 ms | 107 ms |
| 4x CPU, server adds 150 ms per response (current `sw.js`, network-first HTML) | **154 ms** | 232 ms | 264 ms |
| Same, HTML served stale-while-revalidate (patched copy of `sw.js`) | 3 ms | 84 ms | 95 ms |

- All 20 sub-resources come from Cache Storage on a warm load (`deliveryType: "cache-storage"`), in three bursts (CSS + `app.js`, then 13 modules, then 4). — measured locally
- CDP network throttling does not slow requests made by the service worker (warm TTFB stayed 5 ms under "slow 4G"), so the server-side delay was used to show the cost of the network-first navigation. — measured locally

Interaction latency (INP proxy) at 4x CPU, Event Timing API, real taps:

| Interaction | Duration | Notes |
|---|---:|---|
| Open Apps & permissions | 96 ms | 50 ms of handler work, one 55 ms long task |
| Submit an instant command | 80 ms | 42 ms of handler work |
| Toggle an app switch | 64 ms | |
| Open Settings / submit a demo task / switch tabs | 40-48 ms | |
| Typing in the ask box | 16-32 ms per key | |

- No long task was recorded while the demo agent streamed and executed a task; the only long tasks in the session were the two at startup and one when the permissions panel opened. — measured locally (`run2.mjs`)
- INP is "good" at 200 ms or less and "poor" above 500 ms, at the 75th percentile, and is the sum of input delay, handler processing and presentation delay. — [web.dev, Interaction to Next Paint](https://web.dev/articles/inp)

### Inferences
- The app is well inside "good" for LCP and INP in the lab, and fails only CLS. LCP is flattering: it fires on a text label, not on the thing the user came for, so the honest "is it usable" number is the `ready` time (3.7 s on slow 4G cold, 0.1 s warm).
- For an installed PWA almost every launch is a warm launch, so the warm path (and the first request to the model) matters more to daily feel than the cold path. The cold path matters for first impressions and for the install funnel.
- Time until the user can talk is the same as `ready`, plus, on first use, the microphone permission prompt and the voice notice dialog.

Prioritised roadmap (gains are from the local measurements above unless marked "est."; effort S = under a day, M = 1-3 days, L = more):

| # | Change | Expected gain | Effort |
|---|---|---|---|
| 1 | Turn off or minimise model "thinking" per provider, and re-check default models (section 4) | Likely the largest single cut in time to first action on Anthropic and Gemini defaults; size unmeasured (est. hundreds of ms to seconds per turn) | S |
| 2 | Fix the layout shift: reserve the chips row height in CSS and size the phone before first paint (CSS `aspect-ratio`/container sizing, or call `fitPhone()` synchronously before the first render) | CLS 0.60 → ~0 on slow networks | S |
| 3 | Shorten action pacing: tie the 380 ms cursor flight to the Speed setting, skip the post-command pause when the next command is already parsed, add an "instant" speed | 5-command task: 2.9 s → about 1 s of pure animation at Normal (est.); measured floor today is 2.1 s even on Fast | S |
| 4 | Serve the shell HTML from the service-worker cache (stale-while-revalidate or network with a short timeout) instead of network-first | Warm launch TTFB 154 ms → 3 ms with 150 ms latency; removes a multi-second hang on bad signal | S |
| 5 | Make sure the host sends brotli (Cloudflare Pages, Netlify and similar do; the repo's own server does not) | 248 KB → 76 KB transferred (-69%); slow-4G ready 3.74 s → 3.28 s | S (config) |
| 6 | Flat list of 17 `<link rel="modulepreload">` in `index.html` | Slow-4G ready 3.28 s → 3.04 s, fast-4G 1.08 s → 0.98 s over HTTP/1.1; larger over HTTP/2-3 (est. removes two request round trips); also took CLS to 0-0.035 | S |
| 7 | Warm the provider connection when the user focuses the ask box or presses the mic | Est. saves DNS + TCP + TLS (2-3 round trips) on the first request of a session | S |
| 8 | Voice: act on stable partial transcripts for instant commands, pre-warm on mic press, try on-device recognition | Est. removes most of the wait between releasing the mic and the first action; unmeasured | M |
| 9 | Optional esbuild step at deploy time (one JS file, one CSS file, hashed names) | Requests 21 → 4, 76 KB → 47 KB, slow-4G ready 3.28 s → 1.48 s (-55%), fast-4G 1.08 s → 0.53 s (-50%) | M |
| 10 | Local, private performance log (web-vitals, self-hosted, no beacon by default) plus a Playwright performance-budget test in CI | Prevents regressions; no direct speed gain | M |
| 11 | Lazy-load `permissions-ui.js`, `demo.js`, `markdown.js`, `install.js`, `voice.js` with `import()` | About 25% less JS on the critical path (49 KB of 195 KB raw); small gain once item 6 or 9 is done | M |
| 12 | Prompt caching, element-table compaction | Negligible for latency at today's prompt size (about 900-1,000 tokens per turn); skip for now | - |

### Gaps
- No field data exists; all numbers are lab numbers on emulated hardware. Real low-end Android phones and iOS Safari (different engine, different service-worker and speech behaviour) were not measured.
- The production host is not chosen, so TLS, HTTP/2-3 multiplexing, CDN distance and real compression settings are unknown. The HTTP/1.1 six-connections-per-host limit in the local test understates the benefit of `modulepreload` and overstates the cost of 21 requests compared with an HTTP/2 host.
- Cold start of the installed app from the home screen (process launch, service-worker boot) cannot be measured with headless Chromium.

## 2. No-build-step optimisations (modulepreload, import maps, critical CSS, lazy modules, fetchpriority, fonts, images, compression, cache headers, Speculation Rules) and whether an optional esbuild step is worth it

### Takeaway
Without a build step, compression at the host plus a flat `modulepreload` list plus the CLS fix get the cold slow-4G "ready" time from 3.7 s to about 3.0 s; a small esbuild step at deploy time halves it again to about 1.5 s by collapsing 21 requests into 4. The build is worth having as an optional deploy step, with the unbundled source still runnable as-is.

### Cited Findings

Measured variants, cold load, 4x CPU (median):

| Variant | Requests | Bytes | Ready, fast 4G | Ready, slow 4G | FCP, slow 4G | CLS, slow 4G |
|---|---:|---:|---:|---:|---:|---:|
| Today (no compression) | 21 | 248,029 | 1,177 ms | 3,735 ms | 1,584 ms | 0.596 |
| + brotli | 21 | 76,427 | 1,076 ms | 3,279 ms | 1,332 ms | 0.596 |
| + brotli + 17 modulepreload links | 21 | 76,520 | 980 ms | 3,044 ms | 1,400 ms | 0.035 |
| + brotli + esbuild bundle (1 JS, 1 CSS) | 4 | 47,201 | 534 ms | 1,482 ms | 1,320 ms | 0 |

- A browser only learns a module's imports after fetching and parsing it, so unbundled modules load one level at a time; `<link rel="modulepreload">` fixes this, and the recommended, cross-browser form is a flat list naming every module, because recursive preloading of dependencies is optional for browsers. Plain `rel="preload"` is the wrong tool for module scripts (credentials-mode mismatch causes a double fetch). `modulepreload` has been available in all major browsers since September 2023. — [web.dev, Preload modules](https://web.dev/articles/modulepreload); [MDN, rel=modulepreload](https://developer.mozilla.org/docs/Web/HTML/Link_types/modulepreload)
- web.dev warns that preloading must be balanced against starving other work. — [web.dev, Preload modules](https://web.dev/articles/modulepreload)
- In the local run with preloads, the 17 modules were requested at 605-610 ms (right after the HTML) instead of at 1,491 ms and 2,415 ms, but over HTTP/1.1 they still queued six at a time and `app.js` finished last at 2,969 ms. — measured locally (`run1.mjs` waterfall dump)
- The repo's CSP is `script-src 'self'; style-src 'self'`, which blocks inline `<script>` and inline `<style>` unless a hash or nonce is added. — `/home/user/Skydive-Mobile/index.html` line 5, `/home/user/Skydive-Mobile/_headers`
- `_headers` sets `Cache-Control: no-cache` only for `/sw.js`; nothing is set for other assets, and file names carry no content hash. — `/home/user/Skydive-Mobile/_headers`
- Shared-dictionary compression (Compression Dictionary Transport, RFC 9842, September 2025) lets a new release be sent as a delta against the previous one; Chrome and Edge have shipped it since Chrome 130 (October 2024); MDN still marks it "limited availability". — [MDN, Compression Dictionary Transport](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Compression_Dictionary_Transport); [RFC 9842](https://datatracker.ietf.org/doc/html/rfc9842); [web-features explorer](https://web-platform-dx.github.io/web-features-explorer/features/compression-dictionary-transport). Safari support is disputed: [caniuse](https://caniuse.com/wf-compression-dictionary-transport) lists iOS Safari as unsupported through 26.5, while a September 2026 [blink-dev thread](https://groups.google.com/a/chromium.org/g/blink-dev/c/wwRF6ZMo9EE) says WebKit and Mozilla have implemented it.
- esbuild 0.28.2 bundled and minified all 18 modules in 10 ms into one 119 KB file (36 KB brotli) with no configuration. — measured locally

### Inferences
- **Compression** is the cheapest win and is a hosting setting, not a code change. Note the gain is mostly bytes (and mobile data), less so time: -69% bytes gave -12% slow-4G ready time, because latency per request dominates, not bandwidth.
- **modulepreload**: add 17 links (every module except `app.js`). Maintenance cost without a build: the list must be kept in sync by hand; a unit test that compares the list with the `js/` directory (the repo already has `tests/unit/shell.test.mjs` checking the service-worker list) removes the risk. On an HTTP/2 or HTTP/3 host all 17 start in parallel on one connection, so the saving should approach two full request round trips (about 1.1 s at the Lighthouse slow-4G latency, about 0.3 s on fast 4G) instead of the 0.1-0.25 s seen over HTTP/1.1. This is an estimate, not a measurement.
- **Critical CSS inlining**: FCP on slow 4G is about two request latencies (HTML, then CSS). Inlining the 5.8 KB (brotli) stylesheet would bring FCP close to one round trip, but needs a `'sha256-…'` hash in `style-src` in three places (meta tag, `_headers`, `serve.mjs`) that must change with every CSS edit. Not worth doing by hand; reasonable only as part of a build step. Since the ask box is dead until JS runs anyway, FCP is not the metric to chase.
- **Lazy modules**: `permissions-ui.js` (20.7 KB), `demo.js` (12.8 KB), `markdown.js`, `install.js`, `voice.js` and the provider adapters are not needed for first paint. Loading them with `import()` on first use (or at idle) removes about a quarter of the critical-path JS. Two cautions: `store.js` imports `PROVIDERS` statically, so the provider table would need to be split from the streaming code; and anything the safety gate needs (`safety.js`, `permissions.js`, `apps.js`) must stay static. The service worker already precaches every module, so lazy modules still work offline.
- **Import maps**: would allow hashed file names without editing import statements, but an inline import map is an inline script and is blocked by the current CSP unless hashed. Without a build step there is no sane way to maintain hashes, so import maps are only interesting together with a build.
- **Cache headers**: for today's unhashed files, `Cache-Control: no-cache` with ETags (revalidate every time, 304 when unchanged) is the correct setting and the service worker makes it cheap. If a build emits hashed names, serve those with `public, max-age=31536000, immutable` and keep `index.html`, `sw.js` and `manifest.webmanifest` on `no-cache`.
- **fetchpriority, fonts, images**: nothing useful to do on the critical path. There are no web fonts; the only image in the first view is a 1.1 KB SVG. The PNG icons (140 KB together, fetched in the background by the service worker at install) and the 1.13 MB of manifest screenshots (fetched by the browser's install UI only) could be re-encoded smaller, which helps install-time data use, not startup.
- **Speculation Rules**: not applicable. They prefetch or prerender navigations to other documents; Updraft is a single document. (No source fetched; this is from the feature's purpose.)
- **Is esbuild worth it?** Yes, as an optional deploy-time step, because it is the only change that attacks request count, and request count times latency is what dominates on mobile networks (ready time -55% on slow 4G, -50% on fast 4G in the lab). Keep the promise that the repo runs unbuilt (`npm start` on raw modules; tests against raw modules), and have CI produce `dist/` with one hashed JS, one hashed CSS, a rewritten `index.html`, CSP unchanged, and a service-worker precache list generated from the output. It adds one dev dependency and a second code path to test; the e2e suite should run against `dist/` as well. If "no build step, no dependencies" is a product promise that must hold for the deployed artefact too, items 5 and 6 of the roadmap are the fallback and the app still lands around 3 s on slow 4G cold and 0.1 s warm.
- Compression dictionaries are a "later, maybe" item: with a 47-76 KB shell the absolute saving per release is small.

### Gaps
- Not measured over HTTP/2 or HTTP/3 with TLS; the modulepreload gain there is an estimate.
- Not tested: whether inline or external import maps work under this exact CSP in Safari and Firefox as of late 2026.
- No measurement of lazy-loading modules (it needs code changes, which were out of scope).
- Which host will be used, and so whether brotli, `_headers`, HTTP/3 and Early Hints are available, is undecided.

## 3. Service worker: precache strategy, navigation preload, stale-while-revalidate vs cache-first, update flow, cache versioning, startup cost

### Takeaway
The service worker precaches the whole shell correctly, but it fetches the HTML network-first on every launch (a full round trip before anything paints, and a hang on bad signal) and re-requests all 20 assets in the background on every launch; serving the shell from cache and moving to "one versioned cache per release, cache-first, prompt to reload" would make warm launches independent of the network.

### Cited Findings
- `sw.js` precaches 27 URLs into a cache named `updraft-shell-1.1.0`, calls `skipWaiting()` at the end of install and `clients.claim()` on activate, and deletes older `updraft-shell-*` caches. — `/home/user/Skydive-Mobile/sw.js` lines 4-58
- Navigations are network-first with the cached `index.html` only as an offline fallback; there is no timeout on the network attempt. — `/home/user/Skydive-Mobile/sw.js` lines 97-110
- Other same-origin GETs are stale-while-revalidate: the cached copy is returned and a network fetch for the same file is started every time. — `/home/user/Skydive-Mobile/sw.js` lines 112-128
- With 150 ms of added server latency, warm-launch TTFB was 154 ms with the current network-first HTML and 3 ms with the HTML served stale-while-revalidate; time to ready went from 264 ms to 95 ms (4x CPU). — measured locally (`run1.mjs`, ports 8106/8107)
- Service workers can delay a navigation because the browser has to boot the worker before the fetch event runs; navigation preload starts the network request in parallel with that boot. It is meant for sites that cannot precache their HTML; sites that serve a precached app shell do not need it, because the cache answers the navigation without network latency. — [Chrome for Developers, Navigation Preload for Network-first HTML](https://developer.chrome.com/docs/workbox/navigation-preload); [web.dev, Speed up service worker with navigation preloads](https://web.dev/blog/navigation-preload)
- When navigation responses come from a cache, the gain from skipping the network is likely to outweigh the worker's start-up time; starting a worker without using it to answer the navigation adds a small amount of latency. For single-page apps the app-shell pattern (serve the cached shell for the initial navigation) is the standard approach, and stale-while-revalidate is a documented option for HTML. — [web.dev, Handling navigation requests](https://web.dev/articles/handling-navigation-requests)

### Inferences
- **Navigation**: `index.html` is a static shell with no per-user content, so it is exactly the case where the cache should answer. Two options: (a) stale-while-revalidate, as tested, which shows the previous release once after a deploy; (b) network-first with a 1-2 s timeout that falls back to cache, which keeps freshness on good networks and bounds the damage on bad ones. Option (a) is faster and simpler; pair it with an "Update available, reload" notice. Navigation preload is not needed once the shell comes from cache; it would only be worth enabling if network-first is kept.
- **Assets**: today each launch sends 20 conditional requests in the background. On a host with ETags these are 304s (small), but they still wake the radio and compete with the first model request. With one cache per release, assets can be cache-first with no revalidation at all; the only update check is the browser's built-in byte comparison of `sw.js`. This requires bumping `VERSION` in `sw.js` on every release (already the convention; a build step or a test can enforce it by hashing the file list).
- **Update flow**: `skipWaiting()` during install plus `clients.claim()` means a new worker takes over a running page immediately and deletes the old cache. Combined with stale-while-revalidate assets, a session that started on release N can lazily fetch a module from release N+1. Today that is mostly harmless because all modules are loaded at startup, but it becomes a real bug the moment modules are lazy-loaded with `import()`. Safer pattern: let the new worker wait, show "A new version is ready" in the UI, and call `skipWaiting` (then reload) when the user taps it or when no task is running; or keep auto-activation but never delete the previous cache while a client from that version is open.
- **Precache contents**: the three large icons (132 KB) are in the precache list although the running app only shows `icon.svg`; they can be dropped from the list or left to runtime caching to make first install lighter on mobile data.
- **Start-up cost**: the worker file is 4 KB with no imports, so its boot cost is small; measured warm TTFB through the worker was 3-5 ms in the lab. Keep it dependency-free (no Workbox needed at this size).

### Gaps
- Service-worker boot time on a real phone after the browser has been killed (often 50-250 ms according to general guidance) was not measured; headless Chromium keeps the worker warm.
- iOS Safari behaviour (cache eviction after weeks of non-use for non-installed sites, update timing for home-screen apps) was not researched or tested here.
- No source was fetched for current best practice on the `skipWaiting` update prompt; the recommendation above is from general PWA practice.

## 4. Perceived latency of the agent: time to first token per provider, small fast models, connection warm-up, streaming, instant commands, animation pacing, prompt size, prompt caching, voice end-of-speech, partial transcripts

### Takeaway
On the app's side, the biggest controllable delays are (1) model "thinking" that is on by default for the Anthropic and Gemini default models and is not switched off in `providers.js`, (2) fixed animation time of about 0.5-0.7 s per action, and (3) the wait for speech recognition to finalise after the mic is released; prompt size and prompt caching are not worth work now because each turn is only about 900-1,000 tokens.

### Cited Findings

What the code does today:
- Model output is streamed and parsed line by line; each command runs as soon as its line is complete, while the model is still writing (`LineParser.feed` inside the `for await` loop). First-token time and total time per run are already recorded in `agent.stats.firstTokenMs` and `stats.totalMs`. — `/home/user/Skydive-Mobile/js/agent.js` lines 104, 168-180, 229
- Default models: OpenAI `gpt-4o-mini`, Anthropic `claude-haiku-5-5`, Gemini `gemini-2.5-flash`, OpenRouter `anthropic/claude-haiku-5.5`. The Anthropic request sends no `thinking` and no `output_config.effort`; the Gemini request sends no `thinkingConfig`; the OpenAI-compatible request sends no reasoning setting. — `/home/user/Skydive-Mobile/js/providers.js` lines 8-11, 116-170
- Every mutating or drawing command waits for the cursor flight, `overlay.moveTo(..., ms = 380)`, and then for `pace` (Slow 650 ms, Normal 300 ms, Fast 90 ms). The 380 ms does not change with the Speed setting. — `/home/user/Skydive-Mobile/js/overlay.js` line 58; `/home/user/Skydive-Mobile/js/agent.js` lines 320, 409, 463; `/home/user/Skydive-Mobile/js/app.js` line 38
- Voice is hold-to-talk with `continuous = true` and `interimResults = true`; partial text is only written into the ask box, and the task starts in `onend`, after the recogniser has finished, not when the mic is released. — `/home/user/Skydive-Mobile/js/voice.js` lines 24-58; `/home/user/Skydive-Mobile/js/app.js` lines 312-352
- Screenshots are downscaled to at most 1280 px on the long side and re-encoded as JPEG quality 0.85 before being sent. — `/home/user/Skydive-Mobile/js/app.js` lines 400-431

Measured with the offline demo model (model latency about 12 ms, so the totals are almost pure app time):

| Task | Commands | Slow | Normal | Fast |
|---|---:|---:|---:|---:|
| "open settings" (instant command, no model) | 1 | 665 ms | 315 ms | 110 ms |
| "turn on wifi" (2 turns) | 2 | 1,096 ms | 745 ms | 536 ms |
| "write a note saying buy milk" (3 turns) | 5 | 4,321 ms | 2,916 ms | 2,080 ms |

- The first step appears in the UI 2-11 ms after submit; instant commands are matched locally with no network. — measured locally (`run2.mjs`)
- Prompt size: the Drive system prompt is 2,590 characters and the Guide prompt 1,447; the permissions summary is 429 characters; the element table for the six practice apps is 195-543 characters (5-15 elements); a whole first-turn user message is 762-1,224 characters. Earlier element tables are replaced by "(earlier screen omitted)" on later turns. — measured locally (`run5.mjs`, `run6.mjs`); `/home/user/Skydive-Mobile/js/prompt.js`

CORS preflight caching, probed on 19 Dec 2026 with an `OPTIONS` request carrying the headers Updraft sends (measured through this environment's proxy):

| Provider endpoint | `Access-Control-Max-Age` |
|---|---|
| `api.openai.com/v1/chat/completions` | 86400 |
| `api.anthropic.com/v1/messages` | 7200 |
| `generativelanguage.googleapis.com/…:streamGenerateContent` | 3600 |
| `openrouter.ai/api/v1/chat/completions` | header absent |

- When the header is absent the default preflight cache time is 5 seconds; Chromium caps the value at 2 hours (7,200 s) and Firefox at 24 hours. — [MDN, Access-Control-Max-Age](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Access-Control-Max-Age)

Model behaviour and provider guidance:
- Claude Haiku 5.5 runs adaptive thinking by default when the `thinking` parameter is omitted, with a default effort of `medium`; `thinking: {type: "disabled"}` is accepted at effort `high` or below; non-default sampling parameters and `budget_tokens` return a 400. Time to first visible output comes only after any up-front thinking finishes, whatever the display setting. — Anthropic's Claude API skill reference bundled with Claude Code (cached 2026-11-03), sections "Thinking & Effort" and `shared/latency-optimization.md`; live page list at [platform.claude.com, Thinking](https://platform.claude.com/docs/en/build-with-claude/thinking.md) (not fetched)
- Anthropic's latency guidance frames task time as "calls × time to first token + output tokens ÷ output speed + everything else", and notes that prompt caching on a short prompt can give a gain "too small to see". — same bundled reference, `shared/latency-optimization.md`
- Anthropic prompt caching: the minimum cacheable prefix is 512 tokens on Haiku 5.5 (4,096 on Haiku 4.5); shorter prefixes silently do not cache; default lifetime 5 minutes, optional 1 hour; cache reads cost 0.1x input; a `max_tokens: 0` request pre-warms the cache without generating output, but is rejected together with `stream: true`. The page says caching gives "improved time-to-first-token for long documents" and quotes no figures. — [Anthropic, Prompt caching](https://platform.claude.com/docs/en/build-with-claude/prompt-caching.md)
- OpenAI prompt caching is automatic for supported models; the minimum is 1,024 input tokens on GPT-5.6 and later and "varies by request settings" on earlier models; default retention is minutes (in-memory) with longer options. The guide says caching reduces "the time spent processing input before the response starts" and gives no figures. — [OpenAI, Prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching)
- Gemini implicit caching is on by default for Gemini 2.5 and newer; the minimum is 2,048 tokens for 2.5 models and 4,096 for the newer Flash models listed; the page discusses cost only, not latency, and says implicit caching has no guaranteed retention. — [Google, Gemini API caching](https://aistudio.google.com/docs/caching?hl=en). Older Google material gives 1,024 tokens for 2.5 Flash ([Google Developers Blog](https://developers.googleblog.com/en/gemini-2-5-models-now-support-implicit-caching/)), so the figure has changed over time.
- Gemini 2.5 Flash and Flash-Lite accept `thinkingBudget: 0` to turn thinking off, and Google recommends a low or zero budget when latency matters; Gemini 3-series models use `thinking_level`, where `minimal` is the lowest setting and is the default on the Flash-Lite models. Forum users have reported cases where budget 0 was not honoured on some 2.5 Flash previews. — [Google, Gemini thinking](https://ai.google.dev/gemini-api/docs/thinking); community reports: [Google AI forum](https://discuss.ai.google.dev/t/how-to-disable-thinking-using-gemini-2-5-flash-thinkingbudget-0-not-working/80149)
- OpenAI's latency guide lists seven principles: use the fastest model that meets the quality bar, generate fewer tokens (including lower reasoning effort for routine work), use fewer input tokens, make fewer requests, parallelise, make users wait less (stream, show progress), and do not use an LLM where code will do. It gives no numbers and advises measuring p50/p95 TTFT yourself. — [OpenAI, Latency optimization](https://developers.openai.com/api/docs/guides/latency-optimization)
- Freefall's README reports, for its own setup: instant commands 23 ms p50; Gemini 3.1 Flash Lite through OpenRouter had a 1.2 s median time to first token in live runs; a typed action took 1,232 ms p50 and a pixel click 1,678 ms p50 including model time (speech-to-text excluded). It also states "Partial transcripts are checked while you speak, and the agent starts as soon as the request is complete", and "The first click runs while the model is still writing the second line." — [Freefall README](https://github.com/walidboulanouar/freefall)
- A March 2026 third-party test reported first-token latency of about 600 ms for Claude Haiku 4.5 and slightly less for Gemini 2.5 Flash. This is a single blog post, not a benchmark body, and covers older models. — [DEV Community post](https://dev.to/kunal_d6a8fea2309e1571ee7/5-llm-apis-tested-for-latency-real-data-2026-3e4o)
- Artificial Analysis publishes time-to-first-token and time-to-first-answer-token per model and notes that both include network latency and, for reasoning models, that the "answer" metric includes thinking time. — [Artificial Analysis methodology](https://artificialanalysis.ai/methodology/performance-benchmarking)
- Chrome supports on-device speech recognition through the Web Speech API from Chrome 139 (`processLocally: true`, with `SpeechRecognition.available()` and `.install()` for language packs); MDN marks `processLocally` experimental; by default Chrome sends audio to a server. A May 2026 intent-to-ship adds a `quality` option ("command", "dictation", "conversation") for on-device models. — [MDN, SpeechRecognition.processLocally](https://developer.mozilla.org/docs/Web/API/SpeechRecognition/processLocally); [chrome-ai-dev-preview-discuss](https://groups.google.com/a/chromium.org/g/chrome-ai-dev-preview-discuss/c/Rlyc2uAsFCY); [blink-dev intent](https://groups.google.com/a/chromium.org/g/blink-dev/c/P8P-x7AnC6I)

### Inferences
- **Thinking defaults (highest priority, small code change).** Updraft asks for a few short command lines; that is not a task that needs deliberate reasoning on most turns. For Anthropic, send `thinking: {type: "disabled"}` (or at least `output_config: {effort: "low"}`) with Haiku 5.5; for Gemini 2.5 Flash send `generationConfig.thinkingConfig.thinkingBudget: 0`, and consider making a Flash-Lite model the default; for OpenAI-compatible reasoning models send the lowest supported reasoning effort. Each of these should be checked against a small set of tasks for quality, because turning thinking off is a capability trade. The size of the gain was not measured here (no keys), but thinking tokens are generated before the first command, so they add directly to time to first action.
- **Default model choices look dated in two places.** `gpt-4o-mini` and `gemini-2.5-flash` are older than the current generation the provider docs describe (GPT-5.6-era, Gemini 3.x Flash/Flash-Lite, Gemini 4). The fastest current small model per provider should be re-picked from a live leaderboard at release time and, better, measured in-app; this research could not get a reliable current ranking.
- **Pacing.** At Normal speed each action costs 380 ms (cursor flight) + 300 ms (pause) = 680 ms; at Fast, 470 ms. For a five-action task that is 2.1-2.9 s of animation on top of model time, and it is the same order of magnitude as the model time Freefall reports (1.2 s to first token). Suggested: scale the flight with the Speed setting (for example 120-200 ms at Normal), drop the post-action pause when the next command line has already arrived, keep a short pause only before high-risk confirmations, and offer an "Instant" speed (the constructor already accepts `pace: 0`, used by tests). The safety re-check that runs after the animation and before `execute()` must stay exactly as it is.
- **Connection warm-up.** The first request of a session pays DNS + TCP + TLS and a CORS preflight before the POST. Warm it when intent is clear: on focus of the ask box or on mic press, and only for the provider host the user has already consented to. An unauthenticated simple `GET` to the provider's base URL needs no preflight and leaves a warm connection in the pool; for Anthropic a non-streaming `max_tokens: 0` request additionally warms the preflight cache for the exact URL (it does consume a few hundred input tokens of quota per warm-up). A `<link rel="preconnect">` is the lighter alternative. The preflight result is then cached for 1-2 hours on OpenAI, Anthropic and Gemini.
- **OpenRouter pays a preflight on almost every turn**, because it sends no `Access-Control-Max-Age` and the default is 5 seconds; that is one extra round trip per model call (about 0.1-0.6 s on mobile). Nothing in the client can fix this except keeping turns close together; it is a reason to prefer direct provider endpoints when speed matters, and worth stating in Settings.
- **Prompt size and caching.** A turn is roughly 650 tokens of system prompt plus 200-300 tokens of user message (estimated at about 4 characters per token; not counted with a tokenizer). That is below the caching minimum for OpenAI (1,024) and Gemini (2,048-4,096), and only just above Anthropic's 512 on Haiku 5.5, where the saving would be too small to notice. Element-table compaction would save a few dozen tokens. Neither is worth engineering time for latency. The one place input size matters is Guide mode with a screenshot: a 1280 px JPEG is far larger than the text. Offering a smaller default (for example 1024 px or lower JPEG quality) for "fast" mode is the lever there, at some cost in pointing accuracy.
- **Fewer calls beats faster calls.** "turn on wifi" takes two model turns for two commands because the prompt tells the model to stop after anything that changes the screen. Each extra turn costs a full time-to-first-token. Widening the instant-command grammar (toggles such as "turn on wifi", "open X and scroll down") and letting the model continue through predictable screen changes would remove whole round trips; both need care with the safety gate.
- **Voice.** Three steps, in order of risk: (1) on mic press, start the connection warm-up; (2) run the instant-command matcher on interim results and act when an interim result has been stable for a short time (for example 250-400 ms) or is marked final, instead of waiting for `onend`, starting with non-mutating commands only; (3) for model tasks, start the request on a stable partial and hold any mutating command until the final transcript confirms the same text, aborting otherwise. Step 3 spends tokens on aborted requests and needs the consent text to cover it. On-device recognition (`processLocally`) removes the audio round trip and improves privacy, where the browser has the language pack; fall back to the default otherwise.
- Streaming parse is already the right design; no change needed. `readSSE` re-scans its buffer with a regex per chunk, which is fine at these sizes.

### Gaps
- No time-to-first-token was measured for any real provider (no API keys in this environment). A small in-app benchmark using the existing `stats.firstTokenMs` is the way to get real numbers per provider and model.
- No trustworthy late-2026 ranking of the fastest small models was found: the Artificial Analysis leaderboard could not be read reliably through search, and the only concrete figures (about 600 ms for Haiku 4.5 and Gemini 2.5 Flash; 1.2 s for Gemini 3.1 Flash Lite via OpenRouter) are from a blog post and from Freefall's own README, on older models and different networks.
- The latency effect of prompt caching on short prompts is not quantified by any provider page read; all three describe cost, not seconds.
- End-of-speech delay of the Web Speech API on Android Chrome and iOS Safari (time from mic release to final result) could not be measured without a microphone and a real device. iOS Safari's Web Speech behaviour was not researched.
- Whether Chrome's stable channel has `processLocally` generally available on Android in December 2026 was not confirmed (sources: a Chrome 139 announcement and an "experimental" MDN flag).
- Whether a dynamically inserted `<link rel="preconnect">` to a provider host is permitted under the app's `default-src 'none'` CSP was not tested; the `fetch`-based warm-up is covered by the existing `connect-src https:`.
- How Freefall decides that a partial transcript is "complete" is not documented in its README.

## 5. INP: main-thread work during streaming and sandbox rendering; long tasks

### Takeaway
Responsiveness is already good: at 4x CPU slowdown the slowest interaction was 96 ms (opening the permissions panel) against a 200 ms budget, and no long task occurred while the agent streamed and acted; this area needs monitoring, not rework.

### Cited Findings
- Worst interactions at 4x CPU: open Apps & permissions 96 ms (50 ms handler, one 55 ms long task), submit instant command 80 ms, toggle a switch 64 ms; everything else 16-48 ms. — measured locally (`run2.mjs`)
- Long tasks in a whole session at 4x CPU: 71-82 ms and 111-115 ms at startup, 55 ms on opening the permissions panel; none during a multi-step demo run. — measured locally
- The page has 235 DOM nodes after start-up, 28 of them inside the practice phone. — measured locally (`run4.mjs`)
- INP "good" is ≤ 200 ms at the 75th percentile; it is made of input delay, handler processing time and presentation delay. — [web.dev, Interaction to Next Paint](https://web.dev/articles/inp)
- The web-vitals attribution build exposes, for each INP entry, the overlapping Long Animation Frame entries (scripts responsible); the Long Animation Frames API is in Chrome and Edge 123+ and not in Firefox. — [web.dev, Find slow interactions in the field](https://web.dev/articles/find-slow-interactions-in-the-field)

### Inferences
- The DOM is tiny and every handler is short, so INP risk is low on current code. The three places to watch as features are added: (1) `permissions-ui.js` rebuilds its panel on open and on toggle, which will grow with the app catalogue; (2) `sandbox.js` re-renders a screen with `innerHTML` per command, fine at 28 nodes; (3) answer cards rendered from markdown in Guide mode with long model output.
- A real provider streams many small chunks; each chunk does a string append, a regex scan and possibly one command. That is far below a frame budget, so streaming should not hurt INP, but this was only observed with the demo stream (12 ms per chunk), not a real one.
- `dialog.sheet::backdrop` uses `backdrop-filter: blur(3px)` (`css/app.css` line 186), which is paint-heavy on low-end GPUs and could add presentation delay when sheets open; worth checking on a real budget phone before changing anything.
- The two start-up long tasks (about 80 and 110 ms at 4x) are module evaluation and first render; they sit before the user can interact, so they affect `ready`, not INP. Lazy-loading the permissions UI and demo module would shrink them.

### Gaps
- No measurement on a physical low-end Android device or on iOS Safari; CPU throttling in headless Chromium does not model GPU or memory pressure.
- Main-thread behaviour while a real provider streams, and while speech synthesis and recognition are active, was not measured.
- Screenshot handling (decoding a 12-megapixel photo, canvas downscale, `toDataURL`) runs on the main thread and is a likely long task in Guide mode; it was not measured.

## 6. Measurement and monitoring in production without compromising privacy

### Takeaway
Use the self-hosted web-vitals library plus the timing data the agent already records, keep the results on the device by default with a user-triggered export, and guard against regressions in CI with a lab budget test; no third-party analytics is needed or compatible with the app's CSP.

### Cited Findings
- The web-vitals library's attribution build is imported from `web-vitals/attribution`, adds an `attribution` object to each metric and costs about 1.5 KB more (brotli) than the standard build; INP attribution includes the Long Animation Frame entries. INP is measured over the whole page life and is reported only when the page is hidden or closed. — [web-vitals README (unpkg, v6)](https://unpkg.com/web-vitals@6.2.3/README.md); [web.dev, Find slow interactions in the field](https://web.dev/articles/find-slow-interactions-in-the-field)
- Core Web Vitals should be judged at the 75th percentile, split by mobile and desktop. — [web.dev, Web Vitals](https://web.dev/articles/vitals)
- The app's CSP allows scripts only from its own origin (`script-src 'self'`) and network connections to `'self'` and `https:`. The app already keeps a local activity log of the newest 300 entries in `localStorage` that is never sent anywhere. — `/home/user/Skydive-Mobile/index.html` line 5; `/home/user/Skydive-Mobile/README.md`
- The agent already records per-run `firstTokenMs` (one value per turn), `turns`, `commands` and `totalMs`. — `/home/user/Skydive-Mobile/js/agent.js` lines 104, 171, 229
- OpenAI's guidance is to track p50 and p95 latency together with time to first token and tokens per second. — [OpenAI, Latency optimization](https://developers.openai.com/api/docs/guides/latency-optimization)

### Inferences
- **What to record** (numbers only, no task text, no screen content, no key, no URL beyond provider host): LCP, CLS, INP from web-vitals; a custom "ready" mark (`performance.mark` when `data-ready` is set) and a "phone painted" mark, since LCP misses the real content; service-worker state (controlled or not, shell version); per agent run: provider host, model name, mode, time to first token per turn, time to first executed command, turns, commands, total time, whether the instant path was used; for voice: mic release to final transcript, final transcript to first command.
- **Where to keep it**: a second small ring buffer next to the existing activity log, shown in Settings as "Performance" with p50/p95 per provider and a "Copy diagnostics" button. This gives the user and a support conversation real numbers with nothing leaving the device.
- **Optional beacon**: if aggregate field data is wanted, make it opt-in, send with `navigator.sendBeacon` on `visibilitychange` to a first-party endpoint on the same origin (already allowed by `connect-src 'self'`), bucket the values, attach no identifier, and document it in the privacy text. A static host has no such endpoint, so this needs a tiny collector (for example a serverless function on the same domain); until then, local-only is the honest default.
- **Vendoring**: copy the web-vitals ES module into `js/vendor/` (the CSP forbids CDNs anyway, and it keeps the "no dependencies at runtime" promise); add it to the service-worker precache list and load it lazily after `ready` so it never competes with start-up.
- **Lab guardrails**: turn the Playwright harness used for this research into a `npm run test:perf` budget test (for example: cold slow-4G ready under a threshold, CLS < 0.1 under throttling, worst interaction < 200 ms at 4x CPU, JS bytes under a cap, request count under a cap) and run Lighthouse in CI against the deployed preview. The CLS problem found here would have been caught by such a test, and was invisible to the existing unthrottled e2e tests.
- Chrome's public CrUX dataset will only include the origin if it gets enough traffic, and it reports no agent-specific timing, so it is a complement at best.

### Gaps
- No source was fetched that describes a privacy-preserving first-party RUM pipeline end to end; the design above is assembled from the library's documented behaviour and the app's own constraints.
- Safari's support for the Event Timing and Long Animation Frames APIs in late 2026 is unclear (the pages read disagree), so INP and its attribution may be missing for iPhone users.
- Lighthouse was not run in this environment; the numbers here come from direct Performance API collection under CDP throttling, which is close to but not the same as Lighthouse's simulated throttling.
