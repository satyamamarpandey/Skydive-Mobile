# Release checklist

Do these in order. Stop at the first failure.

1. `npm run test:all` and `npm run test:perf` are green.
2. `npm run integrity` (rewrites the generated block in `sw.js`), then `git diff sw.js` shows only the manifest and digest.
3. Version bumped to the same `X.Y.Z` in `package.json`, `sw.js` (`VERSION`) and `js/app.js` (`VERSION`).
4. `CHANGELOG.md` has a top entry `## X.Y.Z`.
5. `node scripts/headers.mjs --write` leaves `_headers` unchanged.
6. Commit, tag `vX.Y.Z`, push the tag.
7. Build from the tag: `git checkout vX.Y.Z && node scripts/build.mjs`. Deploy `dist/`.
8. Check the headers on the live address: `curl -sI https://<your domain>/ | grep -i -E "content-security-policy|strict-transport|x-frame|permissions-policy"`. The policy must contain `require-trusted-types-for 'script'` and the exact `connect-src` list.
9. Open an installed copy of the previous version: it must show "A new version of Updraft is ready." and **Update now** must load the new one.
10. Open `/.well-known/security.txt` and check `Expires` is more than 30 days away.

If anything is wrong after step 7, follow the "Bad release" scenario in `docs/INCIDENT.md` (the **kill switch** is described there too).
