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
