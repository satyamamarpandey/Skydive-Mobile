# Owner checklist

Things only the repository owner can do. Tick each when done. Sections are added per phase.

## P0 (v1.2.0)

- [ ] Choose the production domain and host (Cloudflare Pages or Netlify). Build command `node scripts/build.mjs`, output directory `dist`. Give Updraft its own origin, not `user.github.io/...`.
- [ ] Turn off host features that rewrite HTML or JS: Cloudflare Rocket Loader, email obfuscation, auto-minify; Netlify asset optimisation and snippet injection.
- [ ] Enable 2FA or passkeys on GitHub, the domain registrar, DNS and the host.
- [ ] Turn on the registrar lock.
- [ ] Branch protection on `main`: pull request and the CI check required.
- [ ] Enable secret scanning, push protection, Dependabot alerts and private vulnerability reporting.
- [ ] Decide on HSTS preload. It is **not** sent today and is hard to undo.
- [ ] Add a `Canonical:` line to `.well-known/security.txt` once the domain is fixed, and renew `Expires` before 2027-12-01.
- [ ] If pushing `.github/workflows/*` is rejected, grant the token the `workflow` permission and push again.
- [ ] Re-pick the default models with a live key (procedure below).

### Procedure: re-pick default models

1. Open Updraft with a real key. Pick a candidate model in Settings.
2. Run the five demo chips on the practice phone. Each run's first line shows `first reply <n> ms`.
3. Compare the figures across candidates, and the answers' quality.
4. Change `defaultModel` for that provider in `js/providers.js`, bump the version and release.

## P1 (v1.3.0)

- [ ] Ask a native speaker for each language in `js/risk-words.js` (es, pt, fr, de, id, tr, hi, ar, ru, zh, ja) to review the send, delete, pay, credentials, call and back-out words. A wrong entry is fixed by editing that data file; run `npm test` afterwards.
- [ ] Read `docs/INCIDENT.md` and `docs/RELEASE.md` once, and decide who else (if anyone) may act when you are unreachable.
- [ ] Rehearse the kill switch on a staging host (not production): deploy `scripts/killswitch/sw.js`, open an installed copy, confirm it unregisters and clears its caches.
- [ ] If you use Netlify or Cloudflare Pages, check that the host does not change file bytes (minify, rewrite): the service worker refuses to install if any file differs from its SHA-256 list.
- [ ] If you ran a custom remote OpenAI-compatible server through Updraft, tell its users: remote server addresses are removed in 1.3.0 (use a local proxy or OpenRouter).
- [ ] Add `npm run test:perf` as a required check next to the CI check in branch protection.

## P2 (v1.4.0)

- [ ] **Native review of every language** (es, hi, pt-BR, id, ar, fr): the catalog `locales/<tag>.json`, that language's risk words in `js/risk-words.js` and its instant-command grammar in `js/instant-grammar/<lang>.js`. The catalogs say `"_meta": {"reviewed": false, "source": "machine"}`; the app shows them as "(beta)". After a review set `reviewed` to `true` in the JSON **and** add the tag to `REVIEWED` in `js/i18n.js` (a test checks the two agree), then `npm test` and `npm run integrity`.
- [ ] Fill `docs/EVAL-LANGUAGES.md` with a real key in Dry-run (10 tasks x 6 languages). Pass rule: the same plan as English, text in the user's language.
- [ ] Try voice on real devices: Chrome on Android (recognition language list), Safari on iPhone (standalone: the mic may be hidden and the keyboard dictation hint shown), and one desktop. Voices vary: a language with no installed voice is read as text only.
- [ ] Try the Live camera on a real phone, once with the switch off (Start disabled) and once on. Check the red pill and that the camera light goes out when you leave the tab.
- [ ] Set the repository variable `DEPLOY_URL` (the live address) so `scan.yml` runs the header check. Confirm brotli: `curl -H 'Accept-Encoding: br' -sI https://<domain>/` shows `content-encoding: br`. Target an A+ at the MDN Observatory.
- [ ] `scan.yml` runs the ZAP baseline from its official container image and `scorecard.yml` the OpenSSF Scorecard container, so neither adds an action to pin. Both images are pinned by digest (`image:tag@sha256:...`; a test refuses a `docker run` without one). Check the two digests against the publishers once, watch the first Scorecard run (the image now comes from `ghcr.io/ossf/scorecard`; if it reports that SARIF is not enabled, add `-e ENABLE_SARIF=1`), update the digests when you want a newer scanner (`docker pull`, then copy the new `sha256`), and review `.zap/rules.tsv` (empty: add a line only with a written reason).
- [ ] Add the `scan` and `Release` workflows to branch protection if you want them required, and create the `release` branch (or point production at tags) as described in `docs/RELEASE.md`.
- [ ] Check that the host serves `/locales/*.json` as `application/json` and does not minify or rewrite them (the service worker checks their hashes like any other file).
