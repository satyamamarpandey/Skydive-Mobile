# Security hardening for Updraft (installable PWA AI agent, BYO API keys, no backend), state of late 2026

Scope note: repo facts below come from reading `docs/ARCHITECTURE.md` (§7, §8, §10), `README.md`, `index.html`, `_headers`, `sw.js`, `manifest.webmanifest`, `js/store.js`, `js/providers.js`, `js/prompt.js`, `js/markdown.js`, `js/agent.js`, `js/app.js`, `scripts/serve.mjs` at commit `6cf5278`. Web facts carry a link. Where I could not get a primary source in the time budget, the item is in Gaps and marked "from memory, verify".

Effort scale used throughout: S = under half a day, M = 1 to 3 days, L = a week or more.

## 1. Browser hardening in 2026 (CSP, Trusted Types, isolation headers, HSTS, SRI, framing)

### Takeaway
The existing CSP (`default-src 'none'; script-src 'self'`) is already the strong form for a no-inline-script app; the two gaps that matter are (a) Trusted Types, which became cross-browser Baseline in February 2026 and is still listed as "not done" in the repo, and (b) `connect-src https:`, which leaves an open exfiltration channel if any script ever runs. Header-only controls (`frame-ancestors`, HSTS, COOP, reporting) depend entirely on the host, and GitHub Pages cannot send them.

### Cited Findings
- Trusted Types is listed by MDN as Baseline 2026, newly available since February 2026 — [MDN Trusted Types API](https://developer.mozilla.org/en-US/docs/Web/API/Trusted_Types_API)
- Safari supports Trusted Types from version 26.0 (desktop and iOS); 18.7 and earlier do not — [caniuse: Trusted Types](https://caniuse.com/trusted-types)
- Firefox enabled Trusted Types by default in Firefox 148 (released 2026-02-24) — [Mozilla bug 1994690 "Ship Trusted Types"](https://bugzilla.mozilla.org/show_bug.cgi?id=1994690)
- Import-map `integrity` (SRI for statically imported ES modules) was landed in Chromium and WebKit by Shopify engineers — [Shopify Engineering](https://shopify.engineering/shipping-support-for-module-script-integrity-in-chrome-safari)
- Firefox added import-map integrity verification (targeted at Firefox 138) — [Mozilla bug 1945540](https://bugzilla.mozilla.org/show_bug.cgi?id=1945540)
- Where import-map integrity is not supported, the `integrity` key is silently ignored, so it is additive and cannot be the only control — [blink-dev Intent thread](https://groups.google.com/a/chromium.org/g/blink-dev/c/O2UR3kb-HcI)
- GitHub Pages cannot set custom response headers (no CSP header, so no `frame-ancestors`; community thread, not official docs) — [GitHub community discussion 54257](https://github.com/orgs/community/discussions/54257)
- MDN HTTP Observatory deducts 25 points for a missing CSP and publishes its full test and scoring table — [MDN Observatory scoring](https://developer.mozilla.org/en-US/observatory/docs/tests_and_scoring)
- Repo: the meta CSP and `_headers` CSP are `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; connect-src 'self' https: http://localhost:* http://127.0.0.1:*; ... base-uri 'none'; object-src 'none'`, with `frame-ancestors 'none'` only in `_headers` — `index.html:5`, `_headers:4`
- Repo: `_headers` has no `Strict-Transport-Security`, no `Cross-Origin-Opener-Policy`, no `Cross-Origin-Resource-Policy`, no reporting directive — `_headers`
- Repo: Trusted Types is recorded as P2 and not done; two `innerHTML` sinks remain (`js/sandbox.js:309`, constant string at `js/overlay.js:32`) — `docs/ARCHITECTURE.md` "Implementation status", grep of `js/`
- Repo: a JS frame-buster runs at `js/app.js:20` for hosts without headers

### Inferences
Recommendations, in priority order:

1. **Turn on Trusted Types enforcement (M).** Add `require-trusted-types-for 'script'; trusted-types 'none'` (or one named policy if `sandbox.js` keeps HTML templating) to both `index.html` meta CSP and `_headers`. First convert `js/sandbox.js:309` to DOM construction or route it through a single audited policy; replace the constant `innerHTML` at `js/overlay.js:32` with `createElement`. Add an e2e test that asserts `el.innerHTML = '<img onerror>'` throws. Now that Safari 26 and Firefox 148 enforce it, this stops being Chrome-only and becomes the main structural DOM-XSS defence. Older Safari (iOS 18 and below) ignores it, so the escaping discipline stays.
2. **Narrow `connect-src` (M, needs a product decision).** `https:` means any injected script, or any future bug that lets model output influence a URL, can send keys anywhere. Options: (a) ship a fixed allow-list of the four hosted providers (`api.openai.com`, `api.anthropic.com`, `generativelanguage.googleapis.com`, `openrouter.ai`) plus loopback, and drop "custom HTTPS server" from the default build; (b) keep custom servers but move them to a separate "advanced" build or page with the wide policy. A static meta CSP cannot be per-user, so there is no way to keep arbitrary custom hosts and a tight policy in one document. Files: `index.html`, `_headers`, `js/providers.js` (`PROVIDERS.custom`), `scripts/serve.mjs`.
3. **Pick a host that sends headers, and add the missing ones (S once the host is chosen).** Cloudflare Pages or Netlify read `_headers`. Add: `Strict-Transport-Security: max-age=63072000; includeSubDomains; preload` (only on a domain you control fully), `Cross-Origin-Opener-Policy: same-origin`, `Cross-Origin-Resource-Policy: same-origin`, `X-Frame-Options: DENY` (legacy fallback to `frame-ancestors`), and extend `Permissions-Policy` to deny everything unused (`display-capture=(), bluetooth=(), serial=(), hid=(), interest-cohort=()` etc.). COEP (`require-corp`) is not needed: the app uses no `SharedArrayBuffer`, and it would add breakage risk for no gain. Mirror all of it in `scripts/serve.mjs` so tests run under the production policy.
4. **Add import-map integrity for the module graph (M).** A tiny script (`scripts/integrity.mjs`) can hash every file in `js/` and write `<script type="importmap">{"integrity":{...}}</script>` into `index.html`, with a unit test that fails when hashes drift. This needs a CSP hash for the inline import map (`script-src 'self' 'sha256-…'`). It protects against a tampered file on the CDN/host for browsers that support it. It does not protect against a host that also rewrites `index.html`; treat it as defence in depth, and verify behaviour per browser with a deliberately wrong hash before relying on it.
5. **Do not move to nonce-based CSP.** Nonces need a server to mint them per response. With zero inline script, `script-src 'self'` on a dedicated origin that hosts nothing else is equivalent in practice. Keep `'self'` and keep the origin free of any other content (no user uploads, no JSONP-like endpoints).
6. **Grade targets (S):** MDN HTTP Observatory A+ and a clean securityheaders.com report, checked in CI against the deployed URL after each release.

### Gaps
- `Integrity-Policy` header (forces integrity on scripts) and its 2026 browser support: my search returned nothing usable. A search summary mentioned open WebKit bug reports about modules blocked under `Integrity-Policy` and a blank-page report on Safari 26.6 with import-map integrity; I did not open those bugs, so treat Safari behaviour as unverified.
- HSTS preload list requirements (from memory, verify at hstspreload.org): `max-age` of at least one year, `includeSubDomains`, `preload`, valid cert, HTTP to HTTPS redirect. Preload is slow to undo.
- `Clear-Site-Data` exact directive names and which one unregisters service workers: not confirmed from a current spec. From memory the `"storage"` directive clears DOM storage and unregisters service workers and `"cache"` clears HTTP cache; verify on MDN before using it as the kill switch.
- CSP `report-to` / Reporting API details were not researched from a primary source. See section 6 for the privacy caveat.
- Exact A+ threshold of the MDN Observatory was not retrieved.

## 2. Protecting API keys without a backend

### Takeaway
No browser-only storage scheme protects a key from script running in the page while the key is in use; the realistic gains are (1) keep the key off disk in plaintext so it survives device-level and same-origin snooping, (2) shrink the window in which it exists in memory, and (3) cap the damage at the provider with a dedicated, spend-limited, expiring key. A thin proxy is the only way to keep the raw key out of the browser entirely, and it changes the product's privacy story.

### Cited Findings
- OpenAI's official guidance: "Never deploy your key in client-side environments like browsers or mobile apps"; it also recommends project keys with an expiration date, hard monthly spend limits per project ("spend alerts alone don't stop API traffic"), and IP allow-listing — [OpenAI Help: Best practices for API key safety](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)
- Anthropic enabled browser CORS in August 2024 only behind the header `anthropic-dangerous-direct-browser-access: true`; Willison notes the legitimate use is bring-your-own-key tools where each user supplies their own key — [Simon Willison](https://simonwillison.net/2024/Aug/23/anthropic-dangerous-direct-browser-access)
- Anthropic workspaces give workspace-scoped API keys with their own monthly spend cap and rate limits; the Default Workspace cannot have limits — [Claude Platform docs: Workspaces](https://platform.claude.com/docs/en/manage-claude/workspaces.md)
- OWASP HTML5 Security Cheat Sheet: a single XSS can read everything in Web Storage, so sensitive data should not be stored there — [OWASP HTML5 Security Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/HTML5_Security_Cheat_Sheet.html)
- OWASP WSTG: applications should keep sensitive data server-side rather than in client storage — [OWASP WSTG: Testing Browser Storage](https://owasp.org/www-project-web-security-testing-guide/latest/4-Web_Application_Security_Testing/11-Client-side_Testing/12-Testing_Browser_Storage)
- A non-extractable WebCrypto `CryptoKey` in IndexedDB cannot be exported, but injected script can still fetch the handle and call `sign`/`decrypt` with it; browser key storage for DPoP is described as an unsolved problem for that reason — [InfoQ: DPoP key storage](https://infoq.com/articles/dpop-key-storage-unsolved-problem)
- WebAuthn PRF: Firefox's tracking bug is still open and a 2026 bug reports it not functional on macOS — [Mozilla bug 1863819](https://bugzilla.mozilla.org/show_bug.cgi?id=1863819)
- WebAuthn PRF: Safari's cross-device (QR/hybrid) flow was reported as not supporting PRF — [Apple Developer Forums 774112](https://developer.apple.com/forums/thread/774112)
- WebAuthn PRF: a vendor community test (August 2026) reports Apple Passwords and Google Password Manager passing; Windows Hello got hmac-secret/PRF only with the February 2026 update (vendor blog, treat as indicative) — [Corbado: Passkeys & WebAuthn PRF](https://www.corbado.com/blog/passkeys-prf-webauthn)
- Repo: keys are stored in plaintext JSON under `localStorage['updraft.settings.v2']`; "remember my key" switch (checklist item 20) is not implemented — `js/store.js`, `docs/ARCHITECTURE.md` "Implementation status"
- Repo: consent is bound to the provider host and re-asked on change; base URL must be https or loopback — `js/providers.js` (`assertBaseUrl`, `providerHost`), `js/store.js` (`consented`)

### Inferences
Recommendations, in priority order:

1. **Session-only keys by default, "remember on this device" as an explicit opt-in (S to M).** Implements the open checklist item 20. Hold the key in a module-scoped variable in `js/store.js` (never on `settings`, never on `window`); persist only when the switch is on. This is the single cheapest reduction: a stolen or borrowed phone, a backup, a sync, or another page on a shared origin finds nothing.
2. **When remembered, encrypt at rest with a non-extractable AES-GCM key in IndexedDB (M).** Store ciphertext in IndexedDB, wrapping key generated with `extractable: false`. What it buys: the key is not readable by copying `localStorage`, by a browser profile dump that only captures Web Storage, or by casual devtools inspection. What it does not buy: any protection against XSS or a malicious extension, which can call `decrypt` or just hook `fetch` and read the `Authorization` header. State this plainly in the Settings copy; do not call it "secure storage". Files: new `js/vault.js`, `js/store.js`, migration from schema 2 to 3, `tests/unit/store.test.mjs`.
3. **Optional passkey lock via WebAuthn PRF (L, progressive enhancement only).** Derive the wrapping key from a passkey PRF output so the stored blob is useless without a biometric/PIN gesture on each unlock. This genuinely raises the bar against XSS that runs while the vault is locked and against offline theft. It must be feature-detected and optional: Firefox and Safari hybrid flows are not reliable in 2026, and it needs a stable RP ID, which is one more reason for a dedicated domain. Fall back to item 2.
4. **Provider-side damage control, taught in the UI (S).** In the Settings dialog next to each key field (`index.html`, `js/app.js`, `js/providers.js` `keyUrl`), add a short checklist: create a key only for Updraft; put it in its own OpenAI project / Anthropic workspace; set a hard monthly spend limit; set an expiry where offered; rotate if the device is lost. This is the control that actually bounds loss when everything else fails, and it costs almost nothing to build.
5. **In-memory hygiene (S).** Pass the key into `stream()` per call rather than keeping it on a long-lived exported object; keep `window.updraft` free of it (already done per S9); never include it in error text (`failure()` in `js/providers.js` echoes provider error bodies up to 200 chars, which is fine, but add a redaction pass for anything matching the key).
6. **Optional thin proxy (L, separate product decision).** A Cloudflare Worker or similar that holds the key (or exchanges it for short-lived tokens) removes the raw key from the browser and allows a locked `connect-src`. Costs: you now operate a service, see or relay user content, need auth, rate limiting, abuse handling and a privacy policy, and "no backend, nothing leaves except to your provider" stops being true. Recommend offering it only as a self-hostable template, not as the default.

### Gaps
- OpenAI ephemeral client secrets for Realtime/WebRTC: not confirmed in this research. They require a server to mint them, so they do not help a backend-less app anyway (inference).
- Whether Gemini and OpenRouter offer per-key spend caps or expiry in late 2026 was not researched.
- ASVS 5.0 exact requirement text on browser storage: only a vendor blog (citing "V14.3.3, Level 2: no sensitive data in browser storage other than session tokens") was found; not verified against the ASVS 5.0 document.
- WebAuthn PRF on Chrome for Android: no direct 2026 source found. One forum post claimed PRF works in Firefox 151, Chrome 149 and Safari 26.5; single user report, conflicts with the open Mozilla bug.

## 3. AI-agent threats: OWASP LLM Top 10 2025, OWASP Agentic Top 10, prompt injection, exfiltration, human-in-the-loop

### Takeaway
Updraft's core design already matches what the research recommends: permissions and confirmations are enforced in code, not by the prompt, and model output cannot produce a link or image. Prompt injection itself is not solvable by prompt wording in 2026, so remaining work is about keeping the "lethal trifecta" broken as features grow, making confirmations hard to approve by mistake, and adding an injection regression suite.

### Cited Findings
- OWASP Top 10 for LLM Applications 2025: LLM01 Prompt Injection, LLM02 Sensitive Information Disclosure, LLM03 Supply Chain, LLM04 Data and Model Poisoning, LLM05 Improper Output Handling, LLM06 Excessive Agency, LLM07 System Prompt Leakage, LLM08 Vector and Embedding Weaknesses, LLM09 Misinformation, LLM10 Unbounded Consumption (secondary summary of the OWASP list) — [Invicti summary](https://invicti.com/blog/web-security/owasp-top-10-risks-llm-security-2025)
- OWASP Top 10 for Agentic Applications (released 9 December 2025, labelled 2026): ASI01 Agent Goal Hijack, ASI02 Tool Misuse, ASI03 Identity & Privilege Abuse, ASI04 Agentic Supply Chain Vulnerabilities, ASI05 Unexpected Code Execution, ASI06 Memory & Context Poisoning, ASI07 Insecure Inter-Agent Communication, ASI08 Cascading Failures, ASI09 Human-Agent Trust Exploitation, ASI10 Rogue Agents — [OWASP GenAI Security Project](https://genai.owasp.org/2025/12/09/owasp-top-10-for-agentic-applications-the-benchmark-for-agentic-security-in-the-age-of-autonomous-ai/)
- ASI09 is illustrated by "polished explanations misled human operators into approving harmful actions" — [OWASP GenAI Security Project](https://genai.owasp.org/2025/12/09/owasp-top-10-for-agentic-applications-the-benchmark-for-agentic-security-in-the-age-of-autonomous-ai/)
- The "lethal trifecta": an agent with access to private data, exposure to untrusted content, and the ability to communicate externally can be made to exfiltrate; the only reliable fix is to remove one leg — [Simon Willison](https://simonwillison.net/2025/Jun/16/the-lethal-trifecta/)
- "Design Patterns for Securing LLM Agents against Prompt Injections" (IBM, Invariant Labs, ETH Zurich, Google and others) names six patterns: Action-Selector, Plan-Then-Execute, LLM Map-Reduce, Dual LLM, Code-Then-Execute, Context-Minimization; its principle is that once an agent has ingested untrusted input it must be constrained so that input cannot trigger consequential actions, and the authors say "it is unlikely that general-purpose agents can provide meaningful and reliable safety guarantees" — [Simon Willison's summary](https://simonwillison.net/2025/Jun/13/prompt-injection-design-patterns/), [arXiv 2506.08837](https://arxiv.org/abs/2506.08837)
- CaMeL (Google DeepMind, "Defeating Prompt Injections by Design") extracts control and data flow from the trusted query so untrusted data cannot change program flow; it solved 67% of AgentDojo tasks with provable security — [arXiv 2503.18813](https://arxiv.org/abs/2503.18813)
- RedTeamCUA (ICLR 2026): frontier computer-use agents show indirect-injection attack success rates up to 66.2% and attempt rates up to 92.5% — [arXiv 2505.21936](https://arxiv.org/html/2505.21936v5)
- VPI-Bench (visual prompt injection, revised March 2026): system-prompt defences are largely ineffective; fine-tuning and proprietary layers give partial mitigation — [arXiv 2506.02456](https://arxiv.org/html/2506.02456v2)
- Cloud Security Alliance note (April 2026): adversarial pop-ups reached a mean 86% attack success on OSWorld/VisualWebArena in ACL 2025 research — [CSA research note](https://labs.cloudsecurityalliance.org/research/csa-research-note-computer-use-agent-safety-blindspots-20260/)
- Repo: the prompt marks screen text as untrusted, element names and values are `JSON.stringify`-quoted and capped at 80 chars, result lines are flattened to one line — `js/prompt.js`
- Repo: model output renders only as `h3, p, ol, ul, li, b, code` via `createElement`/`textContent`; no links, images or attributes — `js/markdown.js`, invariant I5 in `docs/ARCHITECTURE.md` §7.3
- Repo: high-risk actions need capability plus a per-action confirmation with no "always allow"; refusals end the run; no in-run grants; `MAX_TURNS = 8`, `MAX_COMMANDS_PER_TURN = 14` — `docs/ARCHITECTURE.md` §7.3, `js/agent.js:20-21`

### Inferences
Mapping to Updraft:

| Risk | Applies? | Current state | Add |
|---|---|---|---|
| LLM01 / ASI01 injection, goal hijack | Yes, the main threat | Code gate, quoting, terminal refusal | Injection regression suite; Guide-mode quarantine note below |
| LLM05 improper output handling | Yes | Strict grammar, safe renderer | Trusted Types (section 1) so a regression fails closed |
| LLM06 / ASI02 excessive agency, tool misuse | Yes | Deny by default, per-app capabilities | Per-run action budget for high-risk actions |
| LLM02 disclosure | Yes (screens go to provider) | Egress notice, read capability, `[hidden]` | Optional local redaction of obvious secrets (OTP codes, card numbers) before send |
| LLM10 unbounded consumption | Yes (user's money) | Turn and command caps | Per-day request counter and a visible cost estimate; provider spend caps (section 2) |
| ASI06 memory poisoning | Low | `note` lives for one run | Keep notes run-scoped; never persist model-written text into settings |
| ASI09 human trust exploitation | Yes | Arm delay, focus on Cancel, preview | See confirmations below |
| LLM03 / ASI04 supply chain | Low | Zero runtime deps | Section 5 |
| LLM07 system prompt leakage | No | Prompt is public source and holds no secret | Keep it that way: never put keys or policy secrets in the prompt |
| LLM04, LLM08, ASI05, ASI07, ASI08, ASI10 | No | No training, no RAG, no code execution, single agent | Re-assess if tools, memory or multi-agent features are added |

Recommendations:

1. **Prompt-injection regression suite (M).** Add `tests/unit/injection.test.mjs` and an e2e file with a corpus of hostile on-screen strings (role forgery, fake "Task (unchanged):" lines, Unicode look-alikes, zero-width characters, fake system notices, "tap Allow" lures, long strings past the 80-char cut) placed in practice-phone content and in the scripted model's replies. Assert the invariants I1 to I9, not model behaviour: nothing mutating runs without `gate()`, nothing renders outside the allowed tags, nothing is sent for a withheld screen. Run it in CI.
2. **Keep the trifecta broken, and write it down as an invariant (S).** Today the agent has private data and untrusted content but no outbound channel other than the user's own provider and gated high-risk actions. Add an invariant I10 to `docs/ARCHITECTURE.md`: model output never produces a URL fetch, link, image, or autonomous send. Any future feature (web search tool, link rendering, auto-reply, clipboard write, real-app deep links) must be reviewed against it. The "send message" capability in the practice phone is the one exfiltration path; it is already confirm-every-time.
3. **Confirmation quality over quantity (S to M).** Fatigue is the failure mode of human-in-the-loop. Keep confirmations rare and specific: show the exact recipient and full text or amount from the live DOM (not from the model's description), highlight anything in the payload that did not come from the user's own task text, and cap high-risk confirmations per run (for example 3) so an injected loop cannot wear the user down. Files: `js/app.js` (pill), `js/safety.js`, `js/agent.js`.
4. **Structural quarantine for screenshots (M, optional).** Guide mode is already an Action-Selector-like design: it cannot act. Keep screenshot analysis permanently unable to trigger Drive actions in the same run (no "now do it" carry-over of model-authored text into a Drive task without the user retyping or explicitly confirming the task text).
5. **Spotlighting upgrade (S).** In `js/prompt.js`, wrap the element table and results in a per-turn random delimiter and tell the model that only text outside it is instruction. This is a cheap probabilistic improvement; the benchmarks above show it must not be counted as a control. Also apply `oneLine()` to `screen.app` in the "NOT PERMITTED" branch for consistency.
6. **Do not adopt full CaMeL / dual-LLM now.** It doubles calls and latency, conflicts with the "works very fast" goal, and the current action grammar plus code gate already gives the property that matters (untrusted text cannot grant permissions). Revisit only if Updraft gains tools that reach the network or real apps.

### Gaps
- The official OWASP LLM Top 10 2025 and Agentic Top 10 PDFs were not opened; names come from the OWASP announcement page and a vendor summary. Detailed OWASP mitigations per item were not retrieved.
- Search results mention a "2026 edition" of the LLM Top 10 with renumbering (Excessive Agency moved to third). I could not confirm this from OWASP directly; treat as unverified.
- Vendor-reported injection robustness for the newest models (one unreviewed June 2026 preprint cites about 1.3% attack success for Claude Sonnet 4.6 in browser scenarios) is much lower than academic benchmark figures. The sources conflict by setup and model version; no figure should be quoted as a general rate.
- No source was found on injection rates specifically for screenshot-explain (non-acting) assistants.

## 4. Service worker and PWA-specific risks

### Takeaway
The service worker is the app's persistence layer and therefore the place where a one-time compromise becomes a lasting one; the browser bounds this at roughly 24 hours once the origin is fixed, and the main control is a dedicated origin that serves nothing but Updraft, plus a tested kill switch.

### Cited Findings
- A service worker script must be same-origin, so XSS alone cannot register an attacker-hosted worker; the attacker also needs a way to host a script on the origin — [Chromium Service Worker Security FAQ](https://chromium.org/Home/chromium-security/security-faq/service-worker-security-faq)
- Browsers re-check the worker script after navigations and bypass the HTTP cache for it at least every 24 hours, so "a malicious or compromised SW will outlive a fix to the XSS vulnerability by a maximum of 24 hours (assuming the client is online)"; `Clear-Site-Data` is the recommended cleanup — [Chromium Service Worker Security FAQ](https://chromium.org/Home/chromium-security/security-faq/service-worker-security-faq)
- Repo: `sw.js` precaches a fixed shell list, caches the shell page only if `res.ok`, `type === 'basic'`, `text/html` and the path is the scope root; assets are stale-while-revalidate; `skipWaiting()` and `clients.claim()` are used; cross-origin requests are not touched — `sw.js`
- Repo: share target accepts only `image/*` up to 20 MB, stores it with a timestamp, drops it after 10 minutes, ignores shared `title`/`text`, and never auto-runs a task — `sw.js`, `docs/ARCHITECTURE.md` S12/T9
- Repo: `_headers` sets `Cache-Control: no-cache` for `/sw.js` — `_headers`
- Repo: README tells deployers to use a dedicated origin because `localStorage` is origin-wide; the git remote is a GitHub repository, and a project site on `user.github.io/<repo>/` would share its origin with every other project of that user — `README.md` "Deploy", `git remote -v`

### Inferences
1. **Dedicated origin is a release blocker, not advice (S, owner action).** On `user.github.io/Skydive-Mobile/` every other Pages project of the same account shares `localStorage`, Cache Storage and service-worker registration rights for overlapping scopes, and no security header can be sent. Deploy on a dedicated (sub)domain on a host that honours `_headers`. Add a start-up check in `js/app.js` that shows a warning banner when `location.hostname` ends with `github.io` or the app is not at the origin root.
2. **Stale-while-revalidate serves one stale load after a fix (S to M).** After a security release, a returning user runs the old JS once. Options: on `activate` of a new `VERSION`, post a message so open clients reload; or switch JS/CSS to network-first with a short timeout. Also register with `updateViaCache: 'none'` in `js/app.js:666` so imported scripts are never served from HTTP cache.
3. **Integrity-checked precache (M).** Generate a manifest of SHA-256 hashes at release time (same script as the import-map integrity in section 1); in `sw.js` `install`, verify each fetched shell file before `cache.put`, and refuse to activate on mismatch. This catches partial deploys and CDN corruption, and makes "what code is running" answerable.
4. **Kill switch and recovery runbook (S).** Prepare, and test once, a response that sends `Clear-Site-Data` on the origin root plus a no-op `sw.js` that unregisters itself and deletes caches. Without a rehearsed path, a bad release stays on phones until each one next goes online and navigates.
5. **Manifest and launch surfaces (S).** `start_url`/`scope`/`id` are relative and same-origin, which is correct. Query parameters `?surface=` and `?shared=1` only select a view; keep it that way (invariant I6) and add a unit test that no URL parameter can change provider, base URL, mode, or permissions. Keep `share_target` image-only; do not add `protocol_handlers` or `file_handlers` without a review.
6. **Do not cache anything keyed by a URL an attacker can shape.** `cache.match(req, { ignoreSearch: true })` is fine for a static shell; if dynamic routes are ever added, revisit it.

### Gaps
- No primary source was retrieved on PWA manifest spoofing or install-prompt abuse specific to 2026; the points above on manifest fields are from the repo and general platform behaviour.
- Academic work on service-worker cache poisoning ("The Remote on the Local", IEEE 2021) surfaced in search but was not read.
- Whether iOS Safari applies the 24-hour update rule identically for installed home-screen apps was not verified.

## 5. Supply chain

### Takeaway
Zero runtime dependencies is the strongest supply-chain position available and should be a written rule; the exposed surface is the build/test/deploy pipeline, which does not exist in the repo yet and should be created hardened from day one.

### Cited Findings
- OpenSSF Scorecard grades a repository with 18 risk-weighted checks, including Pinned-Dependencies (actions pinned by hash, since tags are mutable) and Token-Permissions (read-only top-level `GITHUB_TOKEN`) — [OpenSSF Scorecard](https://beta.pkg.go.dev/github.com/ossf/scorecard/v5), [Socket glossary](https://socket.dev/glossary/openssf-scorecard)
- Dependabot can update SHA-pinned actions and their version comments — [ossf/scorecard issue 2018](https://redirect.github.com/ossf/scorecard/issues/2018)
- Repo: `package.json` declares no `dependencies` or `devDependencies`; there is no `.github/` directory (no CI, no Dependabot, no CodeQL), no `SECURITY.md`, no `.well-known/security.txt`; e2e tests use Playwright, which is not declared in `package.json` — `package.json`, `ls -a` of repo root, `README.md`

### Inferences
1. **CI workflow, hardened (M).** `.github/workflows/ci.yml`: `permissions: contents: read` at top level; every action pinned to a full commit SHA with a version comment; `npm test` and `npm run test:e2e` on each push and PR; fail on any change to `package.json` that adds a runtime dependency (a 5-line script). Declare Playwright as a pinned devDependency with a committed lockfile and install with `npm ci --ignore-scripts`.
2. **Dependabot for `github-actions` and `npm` (S)**, weekly, grouped.
3. **Static analysis (S):** CodeQL default setup for JavaScript; add a semgrep or ESLint rule set that bans `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `eval`, `new Function`, `document.write`, and `setTimeout` with a string outside one allow-listed file.
4. **Secret scanning and push protection (S, repo setting)**, plus a test that greps the tree for key-shaped strings (`sk-`, `sk-ant-`, `AIza`).
5. **Branch protection and signed releases (S, owner action):** require PR + passing checks on `main`, require signed commits, enable 2FA/passkeys on the GitHub account and the DNS/hosting accounts. Account takeover of the host or registrar is the most realistic way to "hack" a static app.
6. **Reproducible deploy (M):** deploy only from a tagged commit through CI; publish a `release.json` with the SHA-256 of every shipped file (the same manifest used for SW and import-map integrity) and attach a GitHub artifact attestation, so anyone can check that the live site matches the tag.
7. **OpenSSF Scorecard action (S)** with a README badge; target 8 or higher.
8. **Model supply chain note (S, docs):** the "provider" is a dependency too. Default model names in `js/providers.js` should be reviewed per release; a custom base URL is user-chosen trust and is already consent-bound.

### Gaps
- The March 2025 `tj-actions/changed-files` compromise (the standard example for why tags must be SHA-pinned) was not retrieved from a primary advisory in this session; cite it only after checking the GitHub/CISA advisory.
- GitHub artifact attestations for static-site deploys: no source retrieved; described from memory.
- How the site is actually deployed today is unknown from the repo.

## 6. Operations: testing, disclosure, monitoring, incident response

### Takeaway
For a small static app the proportionate programme is: automated scanning in CI, a published disclosure policy, one focused external test before a public launch, and a rehearsed key-rotation and kill-switch runbook. A paid bounty is optional and comes after the first external test.

### Cited Findings
- 2026 vendor price guides put a single web-application penetration test at roughly $5,000 to $30,000, with basic assessments about $5,000 to $15,000 and typical duration of 1 to 3 weeks; very cheap offers are often automated scans (sales-oriented sources, market estimates) — [Astra pricing guide](https://www.getastra.com/blog/penetration-testing/cost/), [Invicti pricing guide](https://www.invicti.com/blog/web-security/penetration-testing-pricing-guide)
- MDN HTTP Observatory is the maintained successor to Mozilla Observatory (launched on MDN July 2024) and publishes its scoring method — [MDN Observatory scoring](https://developer.mozilla.org/en-US/observatory/docs/tests_and_scoring)
- Repo: no `SECURITY.md`, no `security.txt`, no CI, no reporting endpoint; the app has no telemetry and the activity log is local only — repo root listing, `README.md`

### Inferences
1. **Vulnerability disclosure policy (S).** Add `SECURITY.md` (supported versions, how to report, response-time targets, safe-harbour wording) and enable GitHub private vulnerability reporting. Serve `/.well-known/security.txt` with `Contact`, `Expires`, `Policy`, `Preferred-Languages`, `Canonical`; add it to the SW ignore path and to `scripts/serve.mjs` allow-list.
2. **Automated scanning in CI (S to M).** OWASP ZAP baseline scan against the local server; MDN Observatory and securityheaders.com checks against the deployed URL after release (targets: A+ / A+); Lighthouse PWA and best-practices audits.
3. **External test before public launch (owner action, budget).** Scope for the tester: DOM XSS and Trusted Types bypass in `js/sandbox.js`, `js/app.js`, `js/permissions-ui.js`; CSP bypass; confirmation and gate bypass (TOCTOU, tap-through, focus, stale target) in `js/safety.js`/`js/agent.js`; share-target and deep-link abuse in `sw.js`; service-worker cache integrity; storage and key handling in `js/store.js`; prompt-injection attempts against invariants I1 to I9 on the practice phone and screenshots. The client-only surface is small, so the low end of the cited range is a reasonable planning figure; ask for a tester with LLM-application experience.
4. **Bug bounty (optional, later).** Start with the free VDP; consider a small paid programme or a hall of fame after the first test's findings are fixed, otherwise you pay for known issues.
5. **CSP violation monitoring, privacy-respecting (M, optional).** Reports include the document URL, blocked URL and sometimes a script sample, and they create a first-party data flow that the app currently does not have. If added: use a dedicated endpoint you control, strip query strings, sample, keep 7 to 14 days, and disclose it in the egress notice. Reasonable alternative that keeps "no telemetry": listen for `securitypolicyviolation` events in `js/app.js` and record them in the local activity log (`js/audit.js`) with a "copy diagnostic" button.
6. **Incident response runbook (S, docs).** `docs/INCIDENT.md` covering: (a) malicious or broken release: roll back the tag, bump `VERSION` in `sw.js`, send `Clear-Site-Data`, post a notice; (b) suspected key exposure: in-app banner telling users to rotate keys at each provider, with the `keyUrl` links from `js/providers.js`; (c) domain or host account compromise: registrar lock, credential reset, HSTS implications; (d) who decides and where status is posted. Add a "What's new / security notices" line in the app fed from a static same-origin JSON file.
7. **Release checklist (S).** Version match test (exists), integrity manifest regenerated, header check, injection suite green, CHANGELOG entry with security fixes called out.

### Gaps
- RFC 9116 field requirements are stated from memory (`Contact` and `Expires` required; file at `/.well-known/security.txt`; served over HTTPS); verify against the RFC text.
- No sourced price range was found for LLM/AI red-team engagements; the search returned only general web pentest pricing.
- Bug-bounty platform pricing and minimums for small projects were not researched.
- Reporting API (`report-to` / `Reporting-Endpoints`) browser support in Safari and Firefox in 2026 was not verified.

## 7. Honest limits: what "nobody can hack it" can and cannot mean

### Takeaway
No software can be made unhackable, and a browser app that holds a user's API key and shows untrusted content to a language model has several risks that sit outside its control. The achievable and defensible claim is: "no known vulnerabilities, independently tested, with layered defences, and a bounded worst case", where the worst case is a user's own API key spending up to the limit they set and the content they chose to share reaching their chosen provider.

### Cited Findings
- Researchers from IBM, Invariant Labs, ETH Zurich, Google and others conclude that, with current models, "it is unlikely that general-purpose agents can provide meaningful and reliable safety guarantees" against prompt injection — [arXiv 2506.08837 via Simon Willison](https://simonwillison.net/2025/Jun/13/prompt-injection-design-patterns/)
- Frontier computer-use agents remain measurably susceptible to indirect injection in 2026 benchmarks (attack success up to 66.2%) — [RedTeamCUA, arXiv 2505.21936](https://arxiv.org/html/2505.21936v5)
- Any script running in the page can use stored keys or key handles even when the raw bytes are non-extractable — [InfoQ: DPoP key storage](https://infoq.com/articles/dpop-key-storage-unsolved-problem)
- OpenAI states that a key in a browser can be taken and used by others, and recommends hard spend limits to bound the loss — [OpenAI Help: API key safety](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)
- A compromised service worker can outlive the fix by up to 24 hours on online clients — [Chromium Service Worker Security FAQ](https://chromium.org/Home/chromium-security/security-faq/service-worker-security-faq)
- Repo: the threat model already lists as out of scope or residual: compromised origin (T8), provider sees what is sent (T4), unlocked phone (T11), user approving without reading (T5), wrong app declaration (T12), browser speech service (T13) — `docs/ARCHITECTURE.md` §7.4

### Inferences
Residual risks that remain after every measure above:

| Residual risk | Why the app cannot remove it | What bounds it |
|---|---|---|
| Malicious or over-privileged browser extension | Extensions can read the DOM, storage and request headers of any page | User guidance; session-only keys; provider spend cap |
| Compromised device, OS or browser | Below the web platform | Out of scope; passkey lock helps only against offline theft |
| Hosting, DNS, registrar or GitHub account takeover | The origin is the root of trust; SRI/import-map integrity do not help if `index.html` is replaced | Strong account security, signed tagged deploys, attestations, fast kill switch |
| Provider breach or provider-side logging | Content and key are processed there by design | Egress notice, provider choice, local models via Ollama |
| User approves a harmful action | Human-in-the-loop moves the decision to a human | Clear previews, rate caps, no "always allow" |
| Model manipulated into a wrong but permitted low-risk action | Prompt injection is unsolved | Deny-by-default permissions; practice-phone scope; Guide mode never acts |
| Misleading explanation of a screenshot | Model output is not verifiable | "Answers come from a model" notice; no links or images |
| Unknown bugs and future browser vulnerabilities | No test proves absence | Layered controls, updates, disclosure channel |

How to state the assurance level honestly (suggested wording for README and any launch copy): "Updraft has no known security vulnerabilities as of <date>. It was reviewed against OWASP ASVS and the OWASP LLM and Agentic Top 10 lists, and tested by <firm> in <month year>. Your API key never leaves your device except to the provider you choose. No software is unhackable; if something goes wrong, the most that can be lost is what your provider key allows, so set a spend limit." Avoid "unhackable", "bank-grade" and "military-grade".

Consolidated priority list (all recommendations above, ordered by risk reduced per unit of effort):

| P | Item | Files | Effort | Who |
|---|---|---|---|---|
| P0 | Dedicated origin on a host that sends `_headers`; add HSTS, COOP, CORP, XFO, wider Permissions-Policy; github.io warning banner | `_headers`, `scripts/serve.mjs`, `js/app.js`, `README.md` | S | Owner + code |
| P0 | Session-only keys by default with "remember" opt-in | `js/store.js`, `js/app.js`, `index.html`, tests | S-M | Code |
| P0 | Provider key hygiene guidance in Settings (dedicated key, spend cap, expiry) | `index.html`, `js/app.js`, `js/providers.js` | S | Code |
| P0 | `SECURITY.md`, `security.txt`, private vulnerability reporting | repo root, `.well-known/`, `sw.js` | S | Owner + code |
| P0 | Hardened CI: SHA-pinned actions, read-only token, unit + e2e, CodeQL, Dependabot, secret scanning, branch protection, 2FA | `.github/`, repo settings | M | Owner + code |
| P1 | Trusted Types enforcement; remove remaining `innerHTML` | `index.html`, `_headers`, `js/sandbox.js`, `js/overlay.js` | M | Code |
| P1 | Prompt-injection regression suite asserting I1 to I9; add invariant I10 (no model-driven outbound channel) | `tests/`, `docs/ARCHITECTURE.md` | M | Code |
| P1 | Narrow `connect-src` to named providers in the default build | `index.html`, `_headers`, `js/providers.js` | M | Decision + code |
| P1 | SW: integrity-checked precache, `updateViaCache: 'none'`, reload on new version, tested kill switch | `sw.js`, `js/app.js`, `scripts/` | M | Code |
| P1 | Confirmation hardening: live-DOM payload preview, per-run high-risk cap | `js/app.js`, `js/safety.js`, `js/agent.js` | S-M | Code |
| P1 | Incident runbook and release checklist | `docs/INCIDENT.md` | S | Docs |
| P2 | Encrypted-at-rest vault (non-extractable AES-GCM in IndexedDB) for remembered keys | `js/vault.js`, `js/store.js` | M | Code |
| P2 | Import-map integrity + published release hash manifest + attestation | `index.html`, `scripts/integrity.mjs`, CI | M | Code |
| P2 | ZAP baseline, Observatory A+, securityheaders A+, Scorecard 8+ in CI | `.github/workflows/` | S-M | Code |
| P2 | External penetration test with LLM-app experience before public launch | n/a | budget | Owner |
| P3 | Passkey (WebAuthn PRF) lock for the vault, optional | `js/vault.js`, `js/app.js` | L | Code |
| P3 | Local CSP-violation log; optional remote reporting with disclosure | `js/app.js`, `js/audit.js` | M | Code |
| P3 | Self-hostable proxy template; paid bug bounty | new | L | Decision |

### Gaps
- No source quantifies real-world compromise rates of BYO-key browser apps; the residual-risk ranking is judgement, not measured.
- ASVS 5.0 was not opened; a formal ASVS Level 1/2 self-assessment of this codebase is not part of these notes and would be a useful pre-pentest step.
- Legal and privacy obligations (GDPR, app-store-free distribution, children's data) were out of scope here and may affect what the disclosure and incident-response documents must say.
