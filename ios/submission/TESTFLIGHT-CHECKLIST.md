# TestFlight checklist (iOS guide app)

Nothing in this repository has been compiled by anyone yet; the first compile is the macOS workflow (`.github/workflows/ios.yml`), the first run on a device is yours.
Work top to bottom; stop at the first failure. Items marked **(owner)** need your Apple account, your Mac or your phone.

## A. Before you touch Xcode (no Mac needed)

- [ ] `node scripts/native/ios-validate.mjs` prints six `ok` lines (paths, graph, identity, privacy, workflow, submission pack).
- [ ] `node scripts/native/ios-sync-resources.mjs --check` is clean; `npm test` is green.
- [ ] The `ios` workflow on GitHub is green on the commit you will archive (swift test, `xcodegen generate`, `xcodebuild test` on a simulator).

## B. Apple Developer account **(owner)**

- [ ] Enrol in the Apple Developer Program; note the **Team ID**.
- [ ] Decide the bundle identifier and set `UPDRAFT_BUNDLE_ID` in `ios/project.yml` (default `dev.updraft.ios`) and `DEVELOPMENT_TEAM`.
- [ ] Developer portal > Identifiers: register the four App IDs (`<id>`, `<id>.broadcast`, `<id>.share`, `<id>.widgets`), the App Group `group.<id>.guide`, and enable **App Groups** on all four and **Keychain Sharing** on `<id>` and `<id>.share` (not on broadcast or widgets: a check enforces it).
- [ ] Enable **Push Notifications**? No: the Live Activity uses no push. Leave it off.
- [ ] App Store Connect > My Apps > **+** New App: name, primary language, bundle id, SKU.

## C. First build on a Mac **(owner)**

- [ ] Follow `ios/VERIFY-ON-MAC.md` sections 1 to 4 (XcodeGen, simulator build, tests). Expect first-compile slips in the files it lists; fix and re-run.
- [ ] Add the 1024 x 1024 icon (no alpha) to `App/Assets.xcassets/AppIcon.appiconset`.
- [ ] Device run: the section "iOS guide app" of `docs/DEVICE-TEST-CHECKLIST.md`, rows G1 to G20. Do not upload before G1 to G12 pass: they are the broadcast, the memory ceiling and the consent behaviour.

## D. Archive and upload **(owner)**

- [ ] Raise `CURRENT_PROJECT_VERSION` for every upload (`MARKETING_VERSION` only for a new release).
- [ ] Xcode: scheme **Updraft**, destination *Any iOS Device (arm64)*, Product > Archive. Distribute App > App Store Connect > Upload. Automatic signing with your team is fine; the four targets share the team.
- [ ] Wait for processing mail; answer the **Export Compliance** question as in `PRIVACY-LABELS.md` (the key is already `false` in the plist, so it should not ask).

## E. TestFlight

- [ ] Internal group first (up to 100 people on your team): install, run section G of the device checklist on at least one iPhone with the newest iOS and one with the previous one.
- [ ] *Test Information* (external testing): Beta App Description from `LISTING.md`; **Beta App Review notes** = the text in `REVIEW-NOTES.md`; contact details; demo account: none needed.
- [ ] What to Test (paste): "Try the demo with no key. Start a guide session, start the broadcast, switch to Settings, say 'what now'. Check the Lock Screen. Share a screenshot to 'Explain with Updraft'. Tell us anything that was spoken or shown in the wrong language, any time the red recording indicator stayed on after Stop, and any crash."
- [ ] External group: submit for Beta App Review (expect questions about the broadcast; answer with `REVIEW-NOTES.md`).
- [ ] Privacy policy URL and support URL are live **(owner)**.

## F. Release review **(owner)**

- [ ] Fill App Privacy as in `PRIVACY-LABELS.md` (decision U1), age rating, category, pricing (free), availability.
- [ ] Screenshots and listing from `LISTING.md`; attach the review video recorded on a real iPhone.
- [ ] Submit with **manual release**. Keep the controller (spec section 9) out of this build: it is a separate later submission.

## Owner items gathered

1. Apple Developer membership, Team ID, bundle id, App Group, Keychain Sharing, four App IDs.
2. A Mac with Xcode 16+, XcodeGen 2.45.4, an iPhone on iOS 18+ and one on the previous iOS.
3. The app icon; screenshots; the review video.
4. Privacy policy URL, support URL, contact details for review.
5. Decisions: U1 (privacy label, `PRIVACY-LABELS.md`), age rating, whether to ship the pointer window (Picture in Picture; off by default), whether to keep the two local-server providers (`NSAllowsLocalNetworking`).
6. Native reviewers for the 13 non-English translations of the 18 native strings and for the `ios.*` strings and the three-by-three "where" phrases (`VERIFY-ON-MAC.md` item 14); Shortcuts phrases in other languages.
7. Re-pick the default model ids (existing owner checklist step 6).
8. The device measurements (extension memory ceiling, background audio keeping the app alive, Live Activity staleness, Picture in Picture over another app).
