# Signing the release APKs

The owner's release keystore is never in this repository and is read from the environment only (`docs/NATIVE-APPS-SPEC.md` 12.1 A16). `app/build.gradle.kts`
reads exactly these variables:

| Variable | Meaning |
|---|---|
| `UPDRAFT_KEYSTORE` | Path of the keystore file (`.jks` or `.p12`) |
| `UPDRAFT_KEYSTORE_PASSWORD` | Password of the keystore |
| `UPDRAFT_KEY_ALIAS` | Alias of the signing key |
| `UPDRAFT_KEY_PASSWORD` | Password of that key |

Three outcomes, and nothing else:

1. `UPDRAFT_KEYSTORE` set: the release build is signed with that key. If any of the other three is missing the build **fails** (it never falls back
   silently to another key).
2. `UPDRAFT_KEYSTORE` not set and `UPDRAFT_DEBUG_SIGN_RELEASE=1`: signed with the debug key so a minified build can be tried on a phone. Never distribute it.
3. Neither: the release APK is **unsigned** (`app-<flavor>-release-unsigned.apk`). It builds, it does not install.

## Build a signed release

```
export UPDRAFT_KEYSTORE=/secure/place/updraft-release.jks
export UPDRAFT_KEYSTORE_PASSWORD=...      # from your password manager, not from shell history
export UPDRAFT_KEY_ALIAS=updraft
export UPDRAFT_KEY_PASSWORD=...
cd android && ./gradlew assembleFullRelease assemblePlayRelease
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --verbose app/build/outputs/apk/full/release/app-full-release.apk
```

Make the key once with `keytool -genkeypair -v -keystore updraft-release.jks -alias updraft -keyalg RSA -keysize 4096 -validity 10000`. Keep two
offline copies. Losing the key means no update can ever be installed over the old app. For Play, enrol in Play App Signing; this key is then the
upload key.

## Rules

* Never put a keystore, a password or a `keystore.properties` file in the repository. `ReleaseConfigTest` fails if a keystore file or a literal
  credential appears in the tree or in the build files.
* The `full` and `play` APKs share an application id and so must not be installed on the same phone together; sign them with the same key.
* Record the SHA-256 of each released APK next to the version in the release notes (`sha256sum`), and publish it so a person can compare.
* The owner steps (creating the key, Play App Signing, the Play Console declaration) are listed in `docs/OWNER-CHECKLIST.md`.
