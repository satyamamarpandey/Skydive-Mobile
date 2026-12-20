# Verify the iOS guide on a Mac

Status after phases I0 to I9: **not compiled locally; verified only by the macOS workflow** (`.github/workflows/ios.yml`) for everything
except `GuideCore`. `GuideCore` (the Swift package in `Packages/GuideCore`) was also compiled and its tests run on Linux with
Swift 6.1.2 (see "What was checked on Linux"). Nothing in `App/`, `Broadcast/`, `Share/`, `Widgets/` or `Shared/` has been compiled by anyone yet;
the I2 to I9 Swift files in them were only syntax-checked with `swiftc -parse` on Linux. The logic they call is in `GuideCore` and is tested.

This page is the owner's list for the first time the project meets a Mac, an iPhone and an Apple Developer account. Work top to bottom and stop at the first
failure; the first failure is almost always a typo in a file this build environment could not compile.

## 0. What you need

- A Mac with the current Xcode (16 or newer; the package uses `swift-tools-version:6.0` and iOS 18 as the deployment target).
- [XcodeGen](https://github.com/yonaskolb/XcodeGen) 2.45.4 (`brew install xcodegen`, or the pinned zip the workflow uses).
- An Apple Developer Program membership and your Team ID (for a device build; the simulator needs neither).
- An iPhone on iOS 18 or newer (and one on the previous version), for section 4.

## 1. Check the files before Xcode (no Mac needed, runs anywhere with Node 20+)

```sh
node scripts/native/ios-validate.mjs            # six checks: paths, target graph, identity, privacy manifest, workflow, submission pack
node scripts/native/ios-sync-resources.mjs --check
```

## 2. The package tests

```sh
cd ios/Packages/GuideCore
swift test
```

Expected: all tests pass (281 on Linux: 105 from I0/I1, 111 from I2 to I4, 65 from I5 to I9: 8 orientation, 18 Live Activity and buttons, 11 intents, 8 share, 7 pointer window, 13 source and submission-pack rules). The golden replay reads `shared/golden/*.jsonl` from the checkout, so run it inside the repository.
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

Expected: the app, `UpdraftBroadcast`, `UpdraftShare` and `UpdraftWidgets` build; `UpdraftTests` (2 smoke tests and 9 platform tests in `PlatformTests.swift`, among them the landscape rotation check on a real `CGContext`) pass. The Keychain test skips itself on an unsigned build (errSecMissingEntitlement).
Things most likely to need a fix on the first compile (nobody has compiled them): `App/Intents/AskUpdraftIntent.swift` (App Intents API shapes),
`Widgets/UpdraftWidgetsBundle.swift` (ActivityKit and WidgetKit initialisers), `Broadcast/SampleHandler.swift` (ReplayKit signatures), the
`SWIFT_VERSION: "5.0"` choice in `project.yml`, and `ASSETCATALOG_COMPILER_APPICON_NAME` (the icon set has no image yet).
First-compile suspects added by I2 to I4, most likely first:

1. `App/Platform/SpeechRecognizerController.swift` (Speech and AVAudioEngine; the tap and result closures are made in `nonisolated` functions on purpose: if the build complains about isolation, keep that shape) and `SpeechSynthesizerOutput.swift` (`@preconcurrency` delegate on a `@MainActor` class).
2. `App/Platform/AudioSessionController.swift` (`.allowBluetoothHFP` needs the iOS 18 SDK) and `SessionCoordinator.swift` (main-actor closures passed to `DarwinObserver`).
3. `Broadcast/SampleHandler.swift` (`VTCreateCGImageFromCVPixelBuffer`, the `switch` over `OSType` constants) and `Shared/JPEGEncoder.swift`.
4. `App/Views/*.swift` (SwiftUI: a `switch` inside `ForEach` in `AnnotatedImage`, `PhotosPicker(matching: .screenshots)`, `RPSystemBroadcastPickerView`).
5. `App/Platform/KeychainSecretStore.swift`, `URLSessionTransport.swift`, `ImageLoading.swift`, `Shared/FileManagerFileSystem.swift`, `Shared/DarwinNotifier.swift`.

First-compile suspects added by I5 to I9, most likely first:

1. `Widgets/UpdraftWidgetsBundle.swift` and `Shared/GuideIntents.swift` (ActivityKit and WidgetKit initialisers, `ControlWidgetToggle` and `SetValueIntent`, `LiveActivityIntent` compiled into two targets, `ControlHub` being `@MainActor` and called with `await`).
2. `App/Intents/AskUpdraftIntent.swift` (the file keeps its old name: it now holds Ask, Start guide, Explain screenshot and the shortcuts provider; `IntentFile`, `@Parameter(supportedContentTypes:)`, `ReturnsValue<String>`, `CustomLocalizedStringResourceConvertible` for the error).
3. `Share/ShareViewController.swift` (the extension compiles `KeychainSecretStore`, `UserDefaultsStore`, `URLSessionTransport`, `ImageLoading`, `AnnotatedImage` and `JPEGEncoder` from other folders, listed in `project.yml`; `let _ = model.revision` inside `body`).
4. `App/Platform/PipPointerController.swift` (AVKit sample-buffer Picture in Picture: `AVSampleBufferDisplayLayer.sampleBufferRenderer` needs the iOS 17 SDK, the delegate methods are `nonisolated` on a `@MainActor` class).
5. `App/Platform/LiveActivityController.swift` (`Activity.request(attributes:content:pushType:)`, `ActivityContent`).
6. `Broadcast/SampleHandler.swift` (`CMGetAttachment` with `RPVideoSampleOrientationKey as CFString`) and `Shared/JPEGEncoder.swift` (the new `encode(_:plan:quality:)`).
7. `App/AppEnvironment.swift` (`static let shared` on a `@MainActor` `ObservableObject`, used as `@StateObject` in `UpdraftApp`).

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
| 7 | Review `Shared/PrivacyInfo.xcprivacy` against the code when you submit. Since I9 it declares only UserDefaults with reason 1C8F.1 (everything goes through the App Group's suite); file timestamps were removed because nothing uses them (a test searches the sources for each API). `NSPrivacyCollectedDataTypes` is empty because nothing is sent to the developer; decision U1 in `submission/PRIVACY-LABELS.md` says what to answer in App Store Connect | `Shared/PrivacyInfo.xcprivacy` |
| 8 | Decide the App Store answers in `docs/NATIVE-APPS-SPEC.md` 8.6: the drafts are in `submission/` (review notes, privacy labels, consent copy, TestFlight checklist, listing) | `ios/submission` |
| 10 | **(device)** I3: with a broadcast running over another app, check `frames/` in the App Group never holds more than 3 files and is empty after the broadcast ends or the app asks it to stop; check the extension's memory in Xcode's gauge (the design assumes about 50 MB; one frame costs under 3 MB). Check the red status-bar indicator is shown and that landscape apps give an upright picture (I9 closed this gap: the extension reads `RPVideoSampleOrientationKey` and turns the frame while scaling it; the rotation maths is `OrientationPlan` in GuideCore and is tested; device row G6) | iPhone, Instruments |
| 11 | **(device)** I4: start a session, switch to Settings, say "what now". Check the app stays alive (audio background mode), the first sentence is spoken within a second or two of the picture, a phone call or Siri pauses and then resumes the session, and "next" while the guide is talking cuts it off. Check the broadcast picker lists "Updraft Broadcast" and that Stop in the app really ends the broadcast (the app posts a Darwin notice, the extension calls `finishBroadcastWithError`) | iPhone |
| 12 | **(device)** On-device speech: for each of the 14 languages, `SFSpeechRecognizer.supportsOnDeviceRecognition` decides between on-device, the disclosure, and typing. Check one language of each kind. Check a recognised phrase while the guide speaks is not taken as an order unless it is real speech (`BargeInPolicy`) | iPhone |
| 13 | **(device)** A frame file written while the phone is locked is protected `completeUnlessOpen`; reading it after the screen turns off may fail. The session then sees no new picture, which is acceptable (nothing is visible on a locked phone); confirm it does not crash | iPhone |
| 14 | **(review)** The 13 non-English translations of the 18 "browser" strings (`Shell/NativeStringsOverrides.swift`) were written without a native reviewer; the `ios.*` keys are English in every language until reviewed (the app falls back to English for them). The 3 x 3 "where" phrases (`ios.where.*`) are spoken in English in every language for the same reason | native speakers |
| 15 | `ollama` and `custom` providers point at `http://localhost`. I9 added `NSAppTransportSecurity > NSAllowsLocalNetworking` to `Config/App.Info.plist` (and nothing broader; check 6 and a test enforce that) because the spec offers these providers. Check on a device with a server on the same iPhone that a request reaches it (row G19). If App Review objects, the review notes say how to drop the key and the two providers | iPhone |
| 16 | Done in I9: the file-timestamp reason is removed (no code reads file times); system boot time APIs (`systemUptime`) are deliberately not used: `SystemSessionClock` uses wall-clock time | `Shared/PrivacyInfo.xcprivacy` |
| 17 | Optional, once: pin the XcodeGen download by re-computing `XCODEGEN_SHA256` from a release you trust (`shasum -a 256 xcodegen.zip`). The value in `ios.yml` was computed over an HTTPS download from github.com when the file was written | `.github/workflows/ios.yml` |
| 18 | **(device)** I5: Live Activity on the Lock Screen and in the Dynamic Island (compact, expanded, minimal); Next, Repeat, Stop work from both; the activity goes stale about 150 s after the app is killed and shows "Open Updraft to continue"; opening the app ends a leftover activity. `LiveActivityIntent`s run in the app's process: confirm the app is started in the background for a button press and that Stop then ends the broadcast (rows G9, G10, G12) | iPhone |
| 19 | **(device)** I5: the Control Center control "Updraft Guide": on opens the app on the guide tab, off stops. The toggle intent has `openAppWhenRun`, so turning it off also brings the app forward: decide if you accept that, or split it into two controls (rows G12, G13) | iPhone |
| 20 | **(device)** I6: the four Shortcuts actions appear; the Action Button recipe (`submission/ACTION-BUTTON-RECIPE.md`) works end to end. "Explain screenshot" with a missing consent throws a message and queues the consent sheet; it does **not** open the app by itself (the spec says "opens the app at the consent sheet"; a dynamic open from an intent that returns a value needs `requestToContinueInForeground`, which I could not check without Xcode). Try it, and switch if it works (rows G11, G14, G15) | iPhone |
| 21 | **(device)** I7: the share sheet shows "Explain with Updraft" for an image; the extension reads the key through the shared Keychain group, finds the app's settings in the App Group's defaults, and stays under the extension memory limit with a large photo (rows G16, G17). The extension can allow a host itself (same consent sheet as the app); if you prefer it never to, remove `allowAndAsk` from `ShareView` | iPhone |
| 22 | **(device)** I8: Picture in Picture from a sample-buffer layer: the window starts only from the button, stays over another app, closes at the end. Off by default; App Review may refuse it (spec 8.6) (row G18) | iPhone |
| 23 | **(review)** The `ios.activity.*`, `ios.intent.*`, `ios.control.*`, `ios.share.*`, `ios.settings.pip*` strings and the Shortcuts phrases are English only; `NSMicrophoneUsageDescription` and `NSSpeechRecognitionUsageDescription` are English only (no `InfoPlist.strings`) | native speakers |
| 24 | **(owner)** The submission pack in `submission/`: the Apple account steps, icon, screenshots, review video, privacy policy and support URLs, the U1 privacy-label decision, age rating and export answer are yours; `submission/TESTFLIGHT-CHECKLIST.md` ends with the gathered list | owner |
| 25 | **(device, security review)** The broadcast extension's 2 s heartbeat (`SampleHandler.heartbeat`, a `DispatchSourceTimer`): leave the screen completely still for a minute during a session, then say "next": a picture must still be sent. If the session instead ends with "the broadcast ended", the timer is not firing in the extension and `FrameStore.aliveWindowMs` (10 s) is cutting a live broadcast off: fix the timer, do not widen the window blindly. Then kill the extension (Xcode: stop the `UpdraftBroadcast` process) during a session and say "next": nothing may be sent, the session ends, and `frames/` and `state.json` are gone from the App Group container | iPhone |
| 26 | **(Mac, security review)** Not compiled locally: `URLResourceValues.isExcludedFromBackup` in `Shared/FileManagerFileSystem.swift`, the `SecItemUpdate` attribute dictionary in `App/Platform/KeychainSecretStore.swift` (it now also sets `kSecAttrAccessible`; if the Keychain answers `errSecParam` on update, delete and re-add instead), the timer in `Broadcast/SampleHandler.swift`, `purgeDeadFrames()` in `App/UpdraftApp.swift` | Mac, iPhone |
| 27 | **(device, security review)** Local server consent: choose `custom`, start a session: the sheet names `localhost:1234` and says another app receives the pictures; change the port in Settings: it asks again. A pasted address such as `http://localhost\@203.0.113.7/v1` is refused in Settings | iPhone |

## 5. What was checked on Linux (Swift 6.1.2, x86_64, Ubuntu 24.04)

The toolchain was `swift-6.1.2-RELEASE-ubuntu24.04.tar.gz` from download.swift.org, SHA-256
`d749d5fe2d6709ee988e96b16f02bca7b53304d09925e31063fd5ec56019de9f`, whose detached signature verified against the "Swift 6.x Release Signing Key"
(fingerprint `52BB 7E3D E28A 71BE 22EC 05FF EF80 A866 B47A 981F`). `swift test` in `Packages/GuideCore` ran there (281 tests after phase I9, 308 after the security review). That proves the package compiles and passes
on Linux's Foundation; it does not prove anything about iOS frameworks, SwiftUI, App Intents, ActivityKit, WidgetKit or ReplayKit.

## GateKit and the controller's app-side code (phases I10 and I11)

Not compiled locally except the package (`swift test` in `ios/Packages/GateKit` passes on Linux). Owner and workflow items:

1. The workflow's first compile of `ios/Controller/VisionOcrReader.swift` and `FrameLuma.swift` (compiled into `UpdraftTests` only; likeliest slips: `request.results` optionality, `supportedRecognitionLanguages()`), and `AppTests/ControllerTests.swift` on the simulator.
2. Device: which recognition languages Vision offers (Hindi, Bengali, Urdu), the pointer's size in frame pixels, whether `ScreenKindDetector` recognises your Home Screen and App Switcher, the self-test time on the phone. Record them in `docs/IPHONE-GO-NO-GO-REPORT.md`.
3. The non-English phrases of `shared/data/sensitive-screens-ios.json` need a native reviewer.
4. The Vision file moves into the `Updraft` target in phase I14, never into an extension.
5. A Shortcut or Siri goal now fills the goal field and shows a start sheet; check on the device that nothing starts and the microphone stays off until Start is tapped.

## BridgeKit and the Bluetooth client (phase I12): written but not finished

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go** (`docs/NATIVE-APPS-SPEC.md` 9.7; results in `docs/IPHONE-GO-NO-GO-REPORT.md`). The package and the app-side layer are complete as code and as far as Linux can test them; nothing has run against a real board or through CoreBluetooth. If 9.7 items 2 or 4 fail, the controller is not shipped and none of this is.

`swift test` in `ios/Packages/BridgeKit` passes on Linux (113 tests: crypto, the shared vectors, codec, commands, session, pairing, the link and reconnect against a fake peripheral, the safety fuzz). Nothing in `BridgeKit` is linked by a shipped target; `UpdraftTests` links it, and compiles `Controller/Bridge/` (the CoreBluetooth central, the Keychain store, the controller object and the board screen). `scripts/native/ios-validate.mjs` check 6 keeps it that way: no shipped target links BridgeKit, imports CoreBluetooth, or declares a Bluetooth purpose string or background mode.

Owner and workflow items:

1. The workflow's first compile of `Controller/Bridge/*.swift` and `AppTests/BridgeControllerTests.swift` (likeliest slips: the `CBATTErrorDomain` error cast in `CoreBluetoothBridgeTransport`, `MainActor.assumeIsolated` closures in `BridgeController`, `LabeledContent` with a `String` title in `BoardInfoView`). `BridgeStatusText.swift` was type-checked on Linux against the real package.
2. `BridgeKitTests` cannot check `CryptoKitHMACSHA256` (no CryptoKit on Linux); `BridgeControllerTests.testCryptoKitHMACMatchesThePureImplementation` does, on the simulator.
3. **Phase I14 changes, not done now (they would alter the submitted guide app):** `UIBackgroundModes` gains `bluetooth-central`; `NSBluetoothAlwaysUsageDescription` is added (and quoted in `submission/CONSENT-COPY.md`); `App.entitlements` lists a private Keychain group *before* the shared one (`$(AppIdentifierPrefix)$(UPDRAFT_BUNDLE_ID)`, then `...shared`), which check 3 must then accept for the app only. `KeychainBoardSecretStore` asks the Keychain which group an item lands in by default and refuses to store the pairing secret if that is the shared group, so a wrong order fails closed instead of exposing the secret to the share extension.
4. Device (all need the board, `docs/DEVICE-TEST-CHECKLIST.md` controller section when it exists): pairing end to end with the LED code (including a zero digit and a wrong code); the iOS pairing sheet appearing on the first encrypted access; the negotiated write size is at least 180 (`maximumWriteValueLength(for: .withResponse)`); state restoration after the app is killed while connected (the restored link is deliberately cancelled and remade); the 400 ms heartbeat holding through a screen lock with voice active (9.7 item 5); reconnect time after walking out of range; `WhenUnlockedThisDeviceOnly` means a background relaunch while the phone is locked cannot read the secret until the first unlock (the link reports `needsPairing` then: check what the user sees); one bond serving both HID and commands (9.7 item 3).
5. Protocol questions found while writing the client are in `ios/Packages/BridgeKit/README.md` ("Questions for the protocol text").

## ControllerKit and the pasteboard writer (phase I13): written but not finished

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go** (`docs/NATIVE-APPS-SPEC.md` 9.7; results in `docs/IPHONE-GO-NO-GO-REPORT.md`). The Hands are complete as code and as far as a simulated pointer, board and broadcast can test them; nothing has moved a real pointer. If 9.7 items 2 or 4 fail, the controller is not shipped and none of this is.

`swift test` in `ios/Packages/ControllerKit` passes on Linux (acceptance: a simulated pointer with acceleration, noise, dropped frames and OCR jitter reaches 99% or more of 1,000 targets within 4 corrections, also with harsher noise and a map 12% off, and 40 of 40 with the real `PointerTracker` on rendered frames). Nothing in `ControllerKit` is linked by a shipped target; `UpdraftTests` links it and compiles `Controller/Hands/UIPasteboardWriter.swift`. `scripts/native/ios-validate.mjs` check 6 keeps it that way.

Owner and workflow items:

1. The workflow's first compile of `Controller/Hands/UIPasteboardWriter.swift` and `AppTests/ControllerHandsTests.swift` (likeliest slips: the `UIPasteboard.OptionsKey` literals in `setItems(_:options:)`, the generic `onMain` helper). Not compiled locally.
2. Device (all need the board and a calibration): the calibration run on two screen sizes and both orientations (acceleration, the clamp at the edges, asymmetry between directions: the runner measures positive counts from the top-left corner only); `scrollPxPerNotch` and the sign of the wheel; whether Cmd-H, Cmd-Tab, Cmd-Space, Cmd-[ and the consumer Home do what the table says on the owner's iPhone (`HidProfile.homeKey`); the Spotlight layout the top-hit check assumes (field above the results, "Top Hit" header); whether the pointer disc covers the text it points at and changes the OCR of it (the click sequence would then abort); how long the AssistiveTouch pointer stays drawn when idle.
3. 9.7 item 1 (typing) decides `HidProfile.shiftVerified`, item 6 (pasteboard) decides `HidProfile.pasteboardVerified`. Both default to off, which leaves rung 1 (unshifted keys) and rung 4 (the person types) only.
4. Phase I14 wires it: a `FrameProvider` over the broadcast and OCR, `BridgeLinkPort` over `BridgeController`'s link, `ConfirmationState`, `PasteClearance.grant` after the user confirms a text, and the `HandsObserver` into `FrontAppBelief`.
5. Questions found while writing the Hands are in `ios/Packages/ControllerKit/README.md` ("Questions for the spec and the owner": Fn is not sendable, no `recents` verb, the token's clock).

## Fast path, workflows and the timing log (phase I15): written but not finished

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go.** The logic is in `ControllerKit` and is tested on Linux (`swift test` in `ios/Packages/ControllerKit`: 312 tests, 78 of them new: 66 in I15 and 12 in I16). The device code is compiled only into `UpdraftController`: `ControllerApp/Intents/ControllerIntents.swift`, `ControllerPrefill.swift`, `Views/WorkflowsView.swift`, `Workflows/FileWorkflowFiles.swift`, `Controller/Hands/ShortcutsLauncher.swift`, and the changes to `DriveCoordinator.swift` and `ControllerRootView.swift`. They were only syntax-checked with `swiftc -parse`.

1. First-compile suspects, most likely first: `ControllerIntents.swift` (`AppEnum` dictionary literal with string-literal `DisplayRepresentation`, `EntityQuery` returning `WorkflowEntity`, the `AppShortcutsProvider` result builder), `WorkflowsView.swift` (`DisclosureGroup` with a binding, `onChange(of:)` with the two-argument closure), `FileWorkflowFiles.swift` (`FileProtectionType` in `createDirectory` attributes), `ShortcutsLauncher.swift` (the continuation around `UIApplication.open`).
2. Two `AppShortcutsProvider`s must never be in one target: the guide's is in `App/Intents`, which the controller target excludes; `ControllerShortcuts` is the controller's only one.
3. Device: the fast path via a Shortcut (does `shortcuts://run-shortcut` open from the background; how long it takes against Spotlight); the Prepare actions with the phone locked; the 30% screen change that "believes" a Shortcut-opened app; workflow step times at 5 frames a second; the timing screen. Rows C18 to C22 of the device checklist.

## The controller's submission pack and test documents (phase I16)

`ios/submission/CONTROLLER-SETUP-GUIDE.md`, `CONTROLLER-REVIEW.md`, `CONTROLLER-INVARIANTS.md`; `docs/DEVICE-TEST-CHECKLIST.md` (controller section C1 to C24, board section B1 to B14); `docs/PENTEST-SCOPE.md` (addendum). Owner items: send the pre-submission question (9.7 item 9), record the answer; attach a loaner board and a demo video if the controller is submitted; fill the privacy answers for the controller as its own app; do the device pass. The guide app's pack is unchanged and does not depend on any of this.

