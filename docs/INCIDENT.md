# Incident runbook

**Who decides:** the repository owner. Nobody else deploys, reverts or sends an advisory. If the owner cannot be reached, nothing below is done by anyone else.

Before any scenario: write down the time, what was reported, and who reported it. Keep the notes in the private advisory (Security tab) so the record and the fix stay together.

## Bad release

A release breaks the app or weakens a protection, and no host or credential is compromised.

1. Confirm the fault on the deployed address, in a private window and in an installed copy.
2. Find the last good tag (`git tag --sort=-creatordate`).
3. Revert on `main`: `git revert <bad commit>` (or `git revert -m 1 <merge>`). Do not rewrite history.
4. Run `npm run integrity` and `npm run test:all`. Bump the version in `package.json`, `sw.js` and `js/app.js`, add a CHANGELOG entry, tag `vX.Y.Z`.
5. Build from the tag (`node scripts/build.mjs`) and deploy `dist/`.
6. Check an installed copy: it shows "A new version of Updraft is ready." and **Update now** loads the fix. The service worker verifies every file against the manifest, so a half-deployed release fails to install and the old copy keeps working.
7. Note the cause and the fix in the CHANGELOG.

## Suspected key exposure

Something may have read or sent a user's API key (a code fault, a bad dependency of the host, a report).

1. Stop shipping: do not deploy until the cause is known.
2. Tell users, on the repository page and in the app's next release notes: **revoke the key at your provider and create a new one**. "Forget keys" in Updraft only clears one browser.
3. Find the cause. Keys are session-only by default and are never in logs, errors or the activity log (I13); check those first.
4. Ship the fix as a bad release (steps above). If the fault could still be live in installed copies, deploy the kill switch (next scenario) until the fix is out.
5. Publish a GitHub security advisory (`SECURITY.md`) with the affected versions, the fix version and what users should do.

## Compromised release or host

The deployed files differ from the tagged source, or someone else controls the host account.

1. **Deploy the kill switch now**, before investigating.
   - Replace `sw.js` with `scripts/killswitch/sw.js` and add the headers from `scripts/killswitch/_headers` (merge them into the generated `_headers`; keep the security headers).
   - `cp scripts/killswitch/sw.js dist/sw.js` after `node scripts/build.mjs`, then deploy. Do not run `npm run integrity` on it.
   - Every installed copy fetches `sw.js` on its next visit (the page also asks once an hour), installs the kill worker, which deletes every cache, unregisters itself and reloads open windows. The next load is straight from the network, with no worker.
   - **Soft** variant (default in the file): `Clear-Site-Data: "cache"`. Keys and permissions stay.
   - **Hard** variant: change the header to `"cache", "storage"`. This also wipes saved keys, permissions and settings from every browser that visits. Use it only if stored data may be compromised.
2. Rotate everything: host and DNS credentials, registrar, deploy tokens, the GitHub account sessions. Turn on the registrar lock.
3. Restore from a tagged commit: check out the last tag you trust, `git verify-tag` if signed, build, compare the build with `release.json` once it exists (P2), deploy.
4. Remove the kill switch by deploying the normal build with a **new** version, so the integrity manifest and cache name change.
5. Publish an advisory.

Rehearsal: `tests/e2e/sw.e2e.test.mjs` ("kill switch") installs the app, serves the kill-switch worker, calls `registration.update()` and checks that within 5 seconds there is no registration and no cache. It passed on 2026-12-19 in Chromium (typically under 1 second). Re-run it with `npm run test:e2e` after any change to `scripts/killswitch/` or `sw.js`.

## Domain takeover

The domain or DNS no longer points where the owner intends, or a lapsed domain was re-registered by someone else.

1. Recover the domain through the registrar (support, the account email, the transfer lock). Do this first: until you control DNS, nothing else is trustworthy.
2. Once DNS is yours, deploy the kill switch (scenario above) so copies installed from the hijacked address stop running.
3. HSTS: the app sends `max-age=63072000; includeSubDomains` without `preload`, so browsers refuse plain http on the domain for two years. A lapsed certificate means the site is unreachable, not downgraded. Do not add `preload` unless you have decided to commit to it for good.
4. Rotate credentials (host, DNS, registrar), review recent issued certificates for the domain (certificate transparency logs) and revoke any you did not request.
5. Publish an advisory naming the dates the domain was not under your control. Installed copies keep their keys only in memory unless "Remember" was on; say which.
