# Changelog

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
