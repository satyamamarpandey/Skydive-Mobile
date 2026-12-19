# Changelog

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
