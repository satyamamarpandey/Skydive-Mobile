# Updraft for Android

The native phone controller: an accessibility service that reads the screen of the apps you permit and, when you ask by voice or touch, taps, types and scrolls in them. Spec: `docs/NATIVE-APPS-SPEC.md`. Toolchain, versions and supply chain: `TOOLCHAIN.md`. Store texts and signing: `release/`.

## Two APKs

| Flavor | What it does | Where it goes |
|---|---|---|
| `full` | Everything, including model-planned Drive: a model you choose may plan a run, step by step, through the same gates, the confirmation pill and the kill switch | Outside Google Play (your own site or a release page) |
| `play` | Deterministic control only: instant commands in 14 languages, number labels ("show numbers", "click 3"), pointer, saved workflows, screenshots and recording, all of which act on the person's own words in the default mode "Do what I say"; Guide and Dry-run, where a model explains and draws but cannot cause an action (a model never acts in this flavor) | Google Play, with the prominent disclosure and the declaration (`release/PROMINENT-DISCLOSURE.md`) |

The only code difference is `ModelDriveSession` (`app/src/full`). Both share one application id, so install one at a time, signed with the same key.

## Build

Needs JDK 21 and the Android SDK (`ANDROID_HOME`, platform `android-37.2`, build tools 37.0.0). From `android/`:

```
./gradlew --offline :core:test :app:testFullDebugUnitTest :app:testPlayDebugUnitTest verifyDeps build   # all checks
./gradlew assembleFullRelease assemblePlayRelease                                                       # both release APKs
```

`--offline` works after one online build; drop it the first time. Outputs, minified by R8:

* `app/build/outputs/apk/full/release/app-full-release-unsigned.apk` (or `app-full-release.apk` when signed)
* `app/build/outputs/apk/play/release/app-play-release-unsigned.apk` (or `app-play-release.apk` when signed)

Debug builds for a phone: `./gradlew assembleFullDebug assemblePlayDebug` (debug-signed, not minified).

### Signing

The release keystore is read from the environment only: `UPDRAFT_KEYSTORE`, `UPDRAFT_KEYSTORE_PASSWORD`, `UPDRAFT_KEY_ALIAS`, `UPDRAFT_KEY_PASSWORD`. Without them the release APKs are unsigned (they do not install). `UPDRAFT_DEBUG_SIGN_RELEASE=1` signs them with the debug key for a trial. Details: `release/SIGNING.md`.

### Check what you built

```
sha256sum app/build/outputs/apk/*/release/*.apk                      # the SHA-256 of each APK: record it next to the version and publish it
$ANDROID_HOME/build-tools/37.0.0/apkanalyzer dex packages app/build/outputs/apk/play/release/*.apk | grep -c ModelDriveSession   # 0 in play
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs <signed apk>
```

## What is checked where

* Unit tests (`:core` on the JVM, `:app` with Robolectric) include the golden parity replay of the web app's rules, the injection suite (85 recorded screens in 14 languages, a scripted hostile model, both flavors), the self-test, and scans for logging, exported components, permissions and dependencies.
* `release/INVARIANT-TESTS.md` maps each invariant A1 to A15 to tests. `docs/DEVICE-TEST-CHECKLIST.md` lists everything that needs a phone; none of it has been run on one.
* On a phone, the app replays a 300-case subset of the golden tests on first launch, after an app update and after an OS update. If one fails, nothing acts and Diagnostics names the failed functions.

## Privacy in one paragraph

No analytics, no crash reporting, no logging in release builds. An account is optional and exists only in a build configured for it (`config/accounts.json`); such a build keeps the email address and sign-in details of people who create one in Google Firebase Authentication. A build without the configuration has no account and the developer receives nothing. Screen text, speech and screenshots go only to the provider you choose, with your own key, during a task you start. Keys are sealed in the Android Keystore and excluded from backups. `release/DATA-SAFETY.md` has the Play answers.
