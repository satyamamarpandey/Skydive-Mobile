# Verify the iOS guide on a Mac

Status after phases I0 to I4: **not compiled locally; verified only by the macOS workflow** (`.github/workflows/ios.yml`) for everything
except `GuideCore`. `GuideCore` (the Swift package in `Packages/GuideCore`) was also compiled and its tests run on Linux with
Swift 6.1.2 (see "What was checked on Linux"). Nothing in `App/`, `Broadcast/`, `Share/`, `Widgets/` or `Shared/` has been compiled by anyone yet;
the I2 to I4 Swift files in them were only syntax-checked with `swiftc -parse` on Linux. The logic they call is in `GuideCore` and is tested.

This page is the owner's list for the first time the project meets a Mac, an iPhone and an Apple Developer account. Work top to bottom and stop at the first
failure; the first failure is almost always a typo in a file this build environment could not compile.

## 0. What you need

- A Mac with the current Xcode (16 or newer; the package uses `swift-tools-version:6.0` and iOS 18 as the deployment target).
- [XcodeGen](https://github.com/yonaskolb/XcodeGen) 2.45.4 (`brew install xcodegen`, or the pinned zip the workflow uses).
- An Apple Developer Program membership and your Team ID (for a device build; the simulator needs neither).
- An iPhone on iOS 18 or newer (and one on the previous version), for section 4.

## 1. Check the files before Xcode (no Mac needed, runs anywhere with Node 20+)

```sh
node scripts/native/ios-validate.mjs            # five checks: paths, target graph, identity, privacy manifest, workflow
node scripts/native/ios-sync-resources.mjs --check
```

## 2. The package tests

```sh
cd ios/Packages/GuideCore
swift test
```

Expected: all tests pass (216 on Linux: 105 from I0/I1, 111 from I2 to I4). The golden replay reads `shared/golden/*.jsonl` from the checkout, so run it inside the repository.
If a golden test fails on the Mac but passed on Linux, the cause is a platform difference in Foundation or in the Unicode version of
`precomposedStringWithCompatibilityMapping` (NFKC). Do not edit `shared/golden/DIVERGENCES.md` for `commands` or `textnorm`; fix the port.
Known platform-dependent spot: `languageRule` for a language that is not one of the 14 app languages takes its English name from
`Locale.localizedString(forLanguageCode:)`; the test compares only the sentence shape for those.

## 3. Generate the project and build every target on the simulator

```sh
cd ios
xcodegen generate
open Updraft.xcodeproj
```

Then in Xcode, scheme **Updraft**, an iPhone simulator, Product > Test (or from the shell):

```sh
xcodebuild test -project Updraft.xcodeproj -scheme Updraft \
  -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```

Expected: the app, `UpdraftBroadcast`, `UpdraftShare` and `UpdraftWidgets` build; `UpdraftTests` (2 smoke tests and 6 platform tests in `PlatformTests.swift`) pass. The Keychain test skips itself on an unsigned build (errSecMissingEntitlement).
Things most likely to need a fix on the first compile (nobody has compiled them): `App/Intents/AskUpdraftIntent.swift` (App Intents API shapes),
`Widgets/UpdraftWidgetsBundle.swift` (ActivityKit and WidgetKit initialisers), `Broadcast/SampleHandler.swift` (ReplayKit signatures), the
`SWIFT_VERSION: "5.0"` choice in `project.yml`, and `ASSETCATALOG_COMPILER_APPICON_NAME` (the icon set has no image yet).
First-compile suspects added by I2 to I4, most likely first:

1. `App/Platform/SpeechRecognizerController.swift` (Speech and AVAudioEngine; the tap and result closures are made in `nonisolated` functions on purpose: if the build complains about isolation, keep that shape) and `SpeechSynthesizerOutput.swift` (`@preconcurrency` delegate on a `@MainActor` class).
2. `App/Platform/AudioSessionController.swift` (`.allowBluetoothHFP` needs the iOS 18 SDK) and `SessionCoordinator.swift` (main-actor closures passed to `DarwinObserver`).
3. `Broadcast/SampleHandler.swift` (`VTCreateCGImageFromCVPixelBuffer`, the `switch` over `OSType` constants) and `Shared/JPEGEncoder.swift`.
4. `App/Views/*.swift` (SwiftUI: a `switch` inside `ForEach` in `AnnotatedImage`, `PhotosPicker(matching: .screenshots)`, `RPSystemBroadcastPickerView`).
5. `App/Platform/KeychainSecretStore.swift`, `URLSessionTransport.swift`, `ImageLoading.swift`, `Shared/FileManagerFileSystem.swift`, `Shared/DarwinNotifier.swift`.

Every SwiftUI `Text` is `Text(verbatim:)` and every control title is a `String` value, never a literal: `AppSourceRulesTests` (in GuideCore, runs on Linux too) fails if a literal title, `AttributedString` or `Link` appears in `App/`.

## 4. Owner steps that need your Apple account or a device

| # | Step | Where |
|---|---|---|
| 1 | Put your Team ID in `DEVELOPMENT_TEAM` (or choose it in Xcode) and decide the bundle identifier: change `UPDRAFT_BUNDLE_ID` in `project.yml` (default `dev.updraft.ios`). The App Group `group.<id>.guide` and the Keychain group `<TeamPrefix>.<id>.shared` follow from it | `project.yml` |
| 2 | In the Developer portal register the App Group and enable it on the four App IDs (app, `.broadcast`, `.share`, `.widgets`); enable Keychain Sharing on the app and the share extension | developer.apple.com |
| 3 | Add the 1024 x 1024 app icon to `App/Assets.xcassets/AppIcon.appiconset` | Xcode |
| 4 | Run on a device. Check: microphone and speech prompts show the purpose strings from `Config/App.Info.plist`; the broadcast picker lists "Updraft Broadcast"; the share sheet shows "Explain with Updraft" for an image; the Live Activity appears (I5) | iPhone |
| 5 | **(device)** Measure the broadcast extension's memory ceiling (reported to be about 50 MB) with Xcode's memory gauge once I3 lands; the design assumes it | iPhone, Instruments |
| 6 | **(device)** Confirm background audio keeps the app alive during a broadcast with the screen on another app (I4) | iPhone |
| 7 | Review `Shared/PrivacyInfo.xcprivacy` against the code that exists when you submit. It declares UserDefaults (CA92.1) and file timestamps (C617.1) because settings and the three-frame store will use them; remove a reason that is not used. `NSPrivacyCollectedDataTypes` is empty because nothing is sent to the developer; confirm that this matches the answers you give in App Store Connect | `Shared/PrivacyInfo.xcprivacy` |
| 8 | Decide the App Store answers in `docs/NATIVE-APPS-SPEC.md` 8.6 before I9 | spec |
| 10 | **(device)** I3: with a broadcast running over another app, check `frames/` in the App Group never holds more than 3 files and is empty after the broadcast ends or the app asks it to stop; check the extension's memory in Xcode's gauge (the design assumes about 50 MB; one frame costs under 3 MB). Check the red status-bar indicator is shown and that landscape apps give a usable picture (the extension does **not** rotate frames yet: ReplayKit's orientation attachment is not read, so a landscape app may reach the model on its side) | iPhone, Instruments |
| 11 | **(device)** I4: start a session, switch to Settings, say "what now". Check the app stays alive (audio background mode), the first sentence is spoken within a second or two of the picture, a phone call or Siri pauses and then resumes the session, and "next" while the guide is talking cuts it off. Check the broadcast picker lists "Updraft Broadcast" and that Stop in the app really ends the broadcast (the app posts a Darwin notice, the extension calls `finishBroadcastWithError`) | iPhone |
| 12 | **(device)** On-device speech: for each of the 14 languages, `SFSpeechRecognizer.supportsOnDeviceRecognition` decides between on-device, the disclosure, and typing. Check one language of each kind. Check a recognised phrase while the guide speaks is not taken as an order unless it is real speech (`BargeInPolicy`) | iPhone |
| 13 | **(device)** A frame file written while the phone is locked is protected `completeUnlessOpen`; reading it after the screen turns off may fail. The session then sees no new picture, which is acceptable (nothing is visible on a locked phone); confirm it does not crash | iPhone |
| 14 | **(review)** The 13 non-English translations of the 18 "browser" strings (`Shell/NativeStringsOverrides.swift`) were written without a native reviewer; the `ios.*` keys are English in every language until reviewed (the app falls back to English for them). The 3 x 3 "where" phrases (`ios.where.*`) are spoken in English in every language for the same reason | native speakers |
| 15 | `ollama` and `custom` providers point at `http://localhost`. Check that App Transport Security lets a plain-http loopback address through on a device; if not, the Info.plist needs `NSAppTransportSecurity > NSAllowsLocalNetworking` (not added: App Review may ask why) | iPhone |
| 16 | `Shared/PrivacyInfo.xcprivacy` still declares file timestamps (C617.1); the frame store does not read timestamps (it counts frames by sequence number), so that reason can probably be removed. System boot time APIs (`systemUptime`) are deliberately not used: `SystemSessionClock` uses wall-clock time | `Shared/PrivacyInfo.xcprivacy` |
| 17 | Optional, once: pin the XcodeGen download by re-computing `XCODEGEN_SHA256` from a release you trust (`shasum -a 256 xcodegen.zip`). The value in `ios.yml` was computed over an HTTPS download from github.com when the file was written | `.github/workflows/ios.yml` |

## 5. What was checked on Linux (Swift 6.1.2, x86_64, Ubuntu 24.04)

The toolchain was `swift-6.1.2-RELEASE-ubuntu24.04.tar.gz` from download.swift.org, SHA-256
`d749d5fe2d6709ee988e96b16f02bca7b53304d09925e31063fd5ec56019de9f`, whose detached signature verified against the "Swift 6.x Release Signing Key"
(fingerprint `52BB 7E3D E28A 71BE 22EC 05FF EF80 A866 B47A 981F`). `swift test` in `Packages/GuideCore` ran there. That proves the package compiles and passes
on Linux's Foundation; it does not prove anything about iOS frameworks, SwiftUI, App Intents, ActivityKit, WidgetKit or ReplayKit.
