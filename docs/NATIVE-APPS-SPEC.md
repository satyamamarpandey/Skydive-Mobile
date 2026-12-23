# Updraft native apps: implementation spec (Android controller, iOS guide, iPhone HID bridge)

Status: design spec, written 2026-12-19 against the PWA at v1.5.1. Nothing in this document is built yet.
Audience: the coding agents (one phase per run) and the owner. The architect decides; the coder implements. Where something is unspecified, choose the option that keeps the invariants in section 7.2 and say so in the phase report. Do not invent features.

Words with a fixed meaning: **MUST**, **MUST NOT**, **SHOULD** are requirements. "PWA" is the existing app under `js/`. "Core" is the platform-free logic (grammar, gate, permissions, risk words, instant commands, prompt, planner loop). `ARCHITECTURE.md` means `docs/ARCHITECTURE.md`; its section numbers (5.5, 7.3 and so on) and identifiers (I1 to I16, D1 to D11, E1 to E22, T1 to T23) are used unchanged. "Research" means `docs/IPHONE-CONTROL-RESEARCH.md`.

Facts checked on 2026-12-19 are marked **(verified)** with the source. Everything about how a real device or board behaves is marked **(device)** and belongs to the owner's checklist, because this build environment has no emulator, no Mac and no hardware.

---

## 0. Decisions at a glance

| # | Decision | Why (short) |
|---|---|---|
| N1 | Three deliverables: **Updraft for Android** (controls the phone), **Updraft for iOS** (first a guide that never acts, later a controller through an external HID bridge), and the **HID bridge firmware** | iOS has no API to act in other apps; Android has the AccessibilityService; the research found the HID route for iPhone |
| N2 | The core is **ported to Kotlin and to Swift**. No JS engine | Speed, type safety, no native JS runtime inside the most privileged service. Section 2 |
| N3 | **Data is never hand-ported.** Risk words, confusables, instant grammars, catalogs, prompts and Unicode range tables are exported from `js/` to `shared/data/` by a script | One source of truth |
| N4 | **Golden parity tests**: every ported function is checked against outputs recorded from the JS implementation while the existing `tests/unit` suites run | Kotlin and Swift must behave as JS does, provably |
| N5 | Android `compileSdk`/`targetSdk` **37** (platform package `platforms;android-37.2`), `minSdk` **31** | 37.2 is the newest stable platform (verified, section 1.2) |
| N6 | Android has **two flavors**: `full` (model-planned Drive) and `play` (deterministic control only: the person's own commands act, a model never does) | Google Play prohibits autonomous planning through the Accessibility API for apps that are not accessibility tools (verified, section 7.7) |
| N7 | `isAccessibilityTool` is **false** | Honest, and it makes the OS hide `accessibilityDataSensitive` views from Updraft. The owner may change it only with Play's approval |
| N8 | The AccessibilityService is **dormant by default**: it asks the OS for no events unless the user is talking to Updraft or a run is active, and when active only for permitted packages | Least privilege enforced by the OS, not by our code |
| N9 | Element table first; a screenshot only when the table is not enough | Speed and privacy |
| N10 | Wake word: **openWakeWord pipeline on ONNX Runtime**, with a custom-trained "Hey Updraft" model. Not Porcupine | Licence and "no account, no analytics". Section 4.7 |
| N11 | Speech-to-text: platform **on-device** `SpeechRecognizer` by default; Whisper is an optional downloaded pack | Zero dependency, streaming partials, fastest |
| N12 | Offline model: an optional downloaded pack run with **LiteRT-LM**; never in the base APK | Size, and an evaluation gate decides whether it may plan |
| N13 | Ask-before levels: *Every action*, *When it matters* (Android default), *Hands-free session* (the "never" of Opensky, narrowed) | A permanent "never ask" breaks I3. Section 6.3 |
| N14 | LAN model servers (LM Studio, vLLM) over plain HTTP go through one narrow, separately coded path; the app's network security config stays TLS-only | Section 4.10 |
| N15 | iOS: the host app runs the model loop while a voice session keeps it alive; the broadcast extension only samples frames | The extension is reported to be killed above about 50 MB **(device)** |
| N16 | One **driver** seam on both platforms: `Eyes` (observe) and `Hands` (act). Android: AccessibilityService for both. iPhone: ReplayKit + on-device OCR as eyes, the HID bridge as hands. The guide app ships with `NullHands` | Planner, gate, voice loop and workflow format are shared; only the driver differs. Section 3.1 and 9 |
| N17 | No third-party analytics, crash reporting, ads, Firebase or Play Services dependency. A build task fails if the resolved dependency set differs from an allowlist | Section 1.3 |
| N18 | iPhone control is **more guarded than Android**: default ask level *Every action*, because an OCR surface cannot verify which app is in front | Section 9.4 |
| N19 | The HID bridge board holds no intelligence, has no Wi-Fi and no over-the-air update, accepts commands only with a valid per-command authentication code from the one paired app, and has a **latching physical stop** | The board is a keyboard and mouse plugged into the phone. Section 10 |

---

## 1. Repository layout and toolchain

### 1.1 Layout

```
/                       the PWA, unchanged (js/, tests/, docs/ ...)
shared/
  data/                 GENERATED from js/ by scripts/native/export-shared.mjs. Never edited by hand
    risk-words.json  back-words.json  confusables.json  unicode-sets.json
    instant-grammar/<lang>.json (14)   locales/<tag>.json (en + 13)   prompts.json
    practice-apps.json                 (the PWA registry: used only by parity tests)
    sensitive-packages.json            (hand-kept: Android package ids and patterns, section 6.2)
    sensitive-screens-ios.json         (hand-kept: on-screen phrases that mark a blocked iPhone screen, 9.4)
    native-locales/<tag>.json          (hand-kept: strings that exist only in the native apps)
  golden/               GENERATED by scripts/native/export-golden.mjs
    <module>.jsonl  manifest.json  DIVERGENCES.md
  spec/
    driver.md                          (the Eyes/Hands contract in words, both languages follow it)
    hid-bridge-protocol.md             (GATT protocol, section 10.3; the single source for app and firmware)
    hid-bridge-vectors.json            (protocol test vectors used by Swift, Kotlin and C tests)
scripts/native/
  export-shared.mjs  export-golden.mjs  golden/{register.mjs,record-loader.mjs,extra.mjs}
  android-sdk.sh                       (installs cmdline-tools, platform, build-tools into $ANDROID_HOME)
android/
  settings.gradle.kts  build.gradle.kts  gradle.properties
  gradle/libs.versions.toml  gradle/verification-metadata.xml  gradle/allowed-deps.txt
  core/      Kotlin JVM library. No android.* import. All logic that can be pure is here
  app/       Android application: services, Compose UI, Keystore, overlay
    src/main  src/full  src/play  src/test (JVM + Robolectric)  src/androidTest (owner's device only)
  screens/   recorded node trees (JSON) used by tests, section 11
ios/
  project.yml                          (XcodeGen)
  Packages/GuideCore/                  (Package.swift; Foundation only; XCTest) parser, text, prompt, session, providers
  Packages/GateKit/                    (Foundation only) full gate, permissions, risk; added in phase I10
  Packages/BridgeKit/                  (Foundation + CryptoKit only in the codec; CoreBluetooth in a thin layer) phase I12
  App/  Broadcast/  Share/  Widgets/  Shared/
  VERIFY-ON-MAC.md
firmware/
  hid-bridge/                          (PlatformIO project, ESP-IDF framework, target ESP32-S3) section 10
    platformio.ini  src/  lib/proto/ (pure C, host-testable)  test/ (Unity, `native` env)  HARDWARE.md
.github/workflows/android.yml  ios.yml (macOS runner)  firmware.yml (host tests + compile)
```

`shared/data` and `shared/golden` are committed. A JS unit test (`tests/unit/native-fresh.test.mjs`) recomputes the SHA-256 of every `js/` source listed in `shared/golden/manifest.json` and fails when a source changed without a re-export. That is what keeps the implementations in step.

### 1.2 Android toolchain

Verified against `https://dl.google.com/android/repository/repository2-3.xml`, Google Maven and Maven Central on 2026-12-19:

- Newest stable platform: `platforms;android-37.2` (API level 37, minor 2, stable channel). `38.0` exists only as beta. Build tools `37.0.0`.
- The container has Gradle 8.14.3 and JDK 21. `services.gradle.org` answers, so a wrapper can fetch a newer Gradle.

Phase A0 picks one row and records it in `android/TOOLCHAIN.md`. Row 1 is the target; row 2 is the fallback only if row 1 cannot be made to build in the container.

| | Gradle | AGP | Kotlin | compileSdk / targetSdk |
|---|---|---|---|---|
| Row 1 | wrapper, the minimum 9.x that AGP 9.5.3's release notes require, with `distributionSha256Sum` | 9.5.3 | 2.5.0 | 37 (minor 2) / 37 |
| Row 2 | 8.14.3 (installed) | 8.13.2 | the newest Kotlin that AGP 8.13 accepts | 37 if AGP accepts it with `android.suppressUnsupportedCompileSdk`, else 36 / 36 |

`minSdk 31` (Android 12). Reasons: `createOnDeviceSpeechRecognizer` and `isAccessibilityTool` exist from 31; `takeScreenshot` from 30; it removes two OS generations from the manual test matrix. Features from later levels are gated at run time: `takeScreenshotOfWindow` and `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` (34), the accessibility input-method API (33), `EXTRA_AUDIO_SOURCE` for the recognizer (33).

JVM target 17. Robolectric runs with `@Config(sdk = [34, 37])` (android-all 17 jars are published, verified).

### 1.3 Android dependencies (complete list; pinned; anything else needs the architect's approval)

Runtime:

| Artifact | Version (verified present) | Used for | Licence |
|---|---|---|---|
| `org.jetbrains.kotlinx:kotlinx-coroutines-core/-android` | 1.11.0 | concurrency | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | 1.13.0 | JSON | Apache-2.0 |
| `com.squareup.okhttp3:okhttp` (+ `okhttp-sse` only if it is still a separate artifact in 5.x) | 5.5.1 | HTTP/2, SSE, WebSocket | Apache-2.0 |
| `androidx.compose:compose-bom` (ui, foundation, material3) | 2026.12.00 | UI | Apache-2.0 |
| `androidx.activity:activity-compose` | 1.13.1 | UI host | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-compose`, `lifecycle-service` | 2.11.1 | lifecycles | Apache-2.0 |
| `androidx.core:core-ktx` | 1.20.0 | compat | Apache-2.0 |
| `com.microsoft.onnxruntime:onnxruntime-android` | 1.32.0 | wake word, VAD, Whisper pack | MIT |
| `com.google.ai.edge.litertlm:litertlm-android` (phase A15 only) | 0.21.0 | offline model pack | Apache-2.0 |

Test only: `junit:junit` 4.13.2, `org.robolectric:robolectric` 4.18.1, `androidx.test:core` 1.7.0, `kotlinx-coroutines-test` 1.11.0, `com.squareup.okhttp3:mockwebserver` 5.5.1. Hand-written fakes; no mocking library.

Deliberately absent: Hilt/Dagger (manual wiring), Room (files), DataStore (one JSON file), Retrofit, `androidx.security:security-crypto` (deprecated; the Keystore is used directly), any Google Play Services, Firebase, any analytics or crash SDK, WebView, any vendor AI SDK.

Supply chain rules (A0): Gradle dependency verification with SHA-256 for every artifact (`gradle/verification-metadata.xml`); repositories limited to `google()` and `mavenCentral()` with content filters; a `verifyDeps` task compares the resolved `fullReleaseRuntimeClasspath` and `playReleaseRuntimeClasspath` with `gradle/allowed-deps.txt` and fails on any difference. Model files (wake word, VAD, Whisper, offline model) are never fetched by the build; they are either committed assets with a SHA-256 listed in `android/app/models.lock.json` or downloaded by the user at run time and checked against that file.

### 1.4 iOS toolchain

Swift is not installed in the container (`which swift` is empty) and there is no Mac. Therefore:

- The iOS code is written as sources plus `ios/project.yml` (XcodeGen). Nothing iOS-specific is compiled here.
- `GuideCore`, `GateKit` and the codec part of `BridgeKit` import only `Foundation` (and `CryptoKit` for HMAC), so `swift test` runs on a GitHub macOS runner.
- `.github/workflows/ios.yml` runs on `macos-latest`: `swift test` in each package, then `xcodegen generate` and `xcodebuild build -sdk iphonesimulator CODE_SIGNING_ALLOWED=NO` for every target. This is the only compile check before the owner's Mac. The coding agent MUST say in each iOS phase report that the code has not been compiled locally.
- Deployment target iOS 18.0 (App Intents, interactive Live Activities and Control Center controls are all present). No third-party Swift package.

### 1.5 Firmware toolchain

PlatformIO with the ESP-IDF framework, board `esp32-s3-devkitc-1` (native USB), NimBLE host. The coder installs PlatformIO with `pip` in the container if the package index is reachable and pins the platform and framework versions in `platformio.ini`; if it cannot be installed, only the `native` host tests (plain C compiled with the container's `cc`) are run and the report says the target build is unverified. Flashing and every test on a real board are owner steps.

---

## 2. Core reuse: port, with golden parity

### 2.1 Decision

Port to Kotlin and Swift. Rejected: running the JS in QuickJS, J2V8, JavaScriptCore or a WebView.

| | Native port | Embedded JS engine |
|---|---|---|
| Gate latency | Under 1 ms, in process, synchronous with the action | Marshalling of the element table on every command; 20 to 60 ms engine start |
| Safety | Sealed types for verbs, verdicts and capabilities; exhaustive `when`/`switch` | Stringly typed across a bridge; a marshalling slip is a gate bypass |
| Attack surface | None added | An interpreter (or WebView) inside the process that holds the accessibility permission and parses untrusted screen text |
| Size, supply chain | 0 | A native library per ABI |
| Cost | A one-time port of about 2,600 lines of pure JS per language, plus drift risk | None |

The drift risk is handled by N3 (data is exported, not copied), N4 (golden tests) and the freshness test in 1.1.

### 2.2 What is ported, and where

| JS module | Kotlin (`android/core`, package `dev.updraft.core`) | Swift |
|---|---|---|
| `commands.js` | `commands/` `Command`, `parseLine`, `LineParser`, `cleanLine`, `quote` | `GuideCore` (all verbs parsed) |
| `textnorm.js`, `confusables.js` | `text/` `fold`, `skeleton`, `collapseSpaced`, `matchForms`, `mixedScript`, `displayText`, `showBidi` | `GuideCore`: `displayText`, `showBidi`. `GateKit` (I10): the rest |
| `risk-words.js` | data in `shared/data`, loader in `risk/` | `GateKit` (I10) |
| `safety.js` | `gate/` `gate`, `riskOf`, `classify`, `describe`, `describeParts` | `GuideCore`: Guide branch only. `GateKit` (I10): all |
| `permissions.js`, `apps.js` | `policy/` with an `AppRegistry` interface (2.4) | `GateKit` (I10) |
| `instant.js`, `instant-grammar/*` | `instant/` `InstantMatcher`, grammars loaded from JSON | `GateKit` (I10) |
| `prompt.js` | `prompt/` | `GuideCore`: Guide prompt, photo `turnMessage`. Act prompt in I14 |
| `agent.js` | `agent/` `Agent` over the `Surface` interface (3.1), coroutines | `GuideSession` first; `DriveSession` in I14 |
| `audit.js` | `audit/` `auditDescribe`, entry model | I14 |
| `routines.js`, `guides.js` (validation) | `workflow/` (section 4.11) | I15, same file format |
| `providers.js` (request shapes, SSE parsing, `assertBaseUrl`, `redact`) | `provider/` | `GuideCore`: OpenAI-compatible, Anthropic, Gemini encoders and the SSE parser |
| `i18n.js` (`t`, plurals, `validateCatalog`) | `i18n/` | `GuideCore` |
| `voice.js` (`chunkText`, `pickVoice`, stable-text logic) | `voice/` pure parts | `GuideCore`: `chunkText` |
| `store.js` | a new schema (`native 1`), same sanitising rules; no migration from the PWA | same idea |

Not ported: `sandbox.js`, `demo.js`, `lessons.js`, service worker, DOM code. `parseMarkdown` is ported; the block model is rendered with native text views.

### 2.3 Porting rules (the differences that bite)

1. **Unicode classes come from JS, not from the platform.** Android's regex engine is ICU; the JVM used in tests is `java.util.regex`; Swift uses the OS's ICU. They disagree on property names and Unicode versions. `export-shared.mjs` writes `unicode-sets.json`: for every class the JS code uses (`L`, `M`, `N`, `Nd`, `Cf`, `Co`, `Zl`, `Zp`, scripts Latin, Greek, Cyrillic, Han, Hiragana, Katakana, Hangul, `Extended_Pictographic`) the list of code-point ranges, computed by Node by testing every code point. Kotlin and Swift implement those classes as a binary search over the ranges. Regular expressions in the ports MAY use only: literals, character classes of explicit ranges, groups, alternation, bounded quantifiers and single-character look-around. No `\p{...}`, no `\b`, no `\w`, no case-insensitive flag (fold first, then match).
2. **Case folding is locale-free.** `lowercase(Locale.ROOT)` in Kotlin, `lowercased()` with no locale in Swift. A Turkish system locale must not change the result of `fold("SİL")`. A test sets the default locale to `tr-TR` and reruns the text goldens.
3. **Normalisation** uses `java.text.Normalizer` (NFKC/NFD) and Foundation's equivalents. Goldens cover it; a mismatch is a build failure, not a divergence to accept.
4. **Strings are UTF-16 in JS and Kotlin.** `slice(0, 80)` is `take(80)`. In Swift, cut on `utf16` and never split a surrogate pair (cut one unit earlier); goldens include that case.
5. **Numbers.** `Math.round` rounds half toward positive infinity; use `Math.round(double)` in Kotlin (same rule), `(x + 0.5).rounded(.down)` in Swift.
6. **The English risk words are regex fragments** in `risk-words.js`. The exporter expands each to its finite word list where it is finite and leaves a marked regex fragment otherwise; a fragment MUST stay inside the subset of rule 1. The coder reports any fragment that cannot be expressed.
7. No reflection, no `eval`-like construct, no dynamic class loading anywhere in the core.

### 2.4 The app registry seam

In the PWA the gate asks `apps.js` about six practice apps. On a phone the apps are installed apps. The gate algorithm is ported unchanged and takes an `AppRegistry`:

```kotlin
interface AppRegistry {
  fun resolveApp(name: String): AppRef?      // by label, alias; null = no such app; AppRef.Home for the launcher
  fun offers(app: AppId, cap: Cap): Boolean  // PracticeRegistry: APP_CAPS. Device registries: always true
  fun label(app: AppId): String
  fun category(app: AppId): AppCategory      // NORMAL, SENSITIVE, PROTECTED (6.2)
}
```

Parity tests run the ported gate with `PracticeRegistry` (built from `shared/data/practice-apps.json`) so that every JS gate test has a twin. Production uses `DeviceRegistry` (Android) or `DeclaredRegistry` (iPhone, 9.4). The platform rules of sections 6 and 9.4 are a second stage, `deviceGate`, that runs **after** the ported gate and can only make a verdict stricter (`run` to `confirm` or `refuse`, `confirm` to `refuse`). A unit test enforces that ordering property over 10,000 random inputs.

### 2.5 Golden parity tests

**Recording (Node, `scripts/native/export-golden.mjs`).**

- `golden/register.mjs` installs a module `resolve` hook (`node:module` `register`). When a file under `tests/unit/` imports one of the listed modules, the hook returns a generated shim that re-exports the real module with every listed function wrapped by a recorder. Imports between `js/` modules are not redirected, so only test-level calls are recorded.
- The exporter runs the existing suites under that hook: `commands`, `safety`, `safety-permissions`, `permissions`, `apps`, `risk-words`, `textnorm`, `instant-grammar`, `instant-prompt-store`, `injection`, `p1-adversarial`, `audit`, `p3-routines`, `voice` (pure functions only), `providers` (request builders and the SSE parser only), `i18n` (`validateCatalog`, plurals), `markdown`.
- One JSON line per call: `{"m": module, "f": function, "a": [args], "r": result}` or `"x": "<error message>"` when it threw. `undefined` is written as `{"$u":1}`, a `Set` as a sorted array, a `Map` as sorted pairs. A call with an argument that is a function, a DOM object or a non-plain instance is skipped and counted in the manifest.
- Stateful classes (`LineParser`, `InstantMatcher`) are recorded as sessions: constructor arguments plus the ordered list of calls and results. If a function reads the clock, the exporter pins it (`node:test` mock timers) and writes the pinned time into the case.
- `golden/extra.mjs` adds synthesised corpora, because the suites were not written as a corpus: every string of `tests/fixtures/hostile-strings.mjs` through `classify`, `fold`, `skeleton`, `displayText`, `parseLine`, `formatElements` and `turnMessage`; every risk word and back-out word of every language through `classify` (bare, upper-cased, full-width, with a zero-width character, spaced out, inside a sentence); every phrase of every instant grammar through `InstantMatcher`; 2,000 seeded-random command lines through `parseLine`; 500 seeded-random `(command, context)` pairs through `gate`.
- Calls are de-duplicated by hash. `manifest.json` lists the count per module and function, the skipped count, and the SHA-256 of each JS source.

**Replaying (Kotlin `core/src/test`, Swift package tests).** A test reads each `.jsonl`, dispatches by module and function through a registry, and compares canonical JSON. For `gate` the compared fields are `action`, `code`, `app`, `cap`, `risk`, the `reasons` codes and the English `reason`. A function in the manifest with no entry in the registry fails the build (Kotlin: all modules; Swift: the modules that package claims in its own `ported.json`).

**Rules.** 100% of cases pass. `shared/golden/DIVERGENCES.md` lists intentional differences by case hash with a reason; it MUST be empty for `commands`, `textnorm`, `safety`, `permissions` and `instant`. Minimum corpus sizes that the manifest test enforces: commands 2,300; textnorm 2,500; safety 1,500; permissions 250; instant 1,200; prompt 300; the rest 400 together.

**On-device self-test.** The JVM proves parity for the JVM. Because ICU on a phone is not the JVM, each app carries a 300-case subset (chosen to cover every text function and the gate) and runs it once per install, per app update and per OS update, in under 100 ms. If any case fails, acting is disabled (`perm:policy`, "Updraft's safety check failed on this device") and the diagnostics screen shows which. The full corpus also runs as an instrumented test on the owner's device.

---

## 3. Shared architecture: the driver seam, then Android

### 3.1 Eyes and hands

The planner, the gate, the voice loop and the workflow format are the same on every platform. What differs is how the screen is seen and how input is made. That is one seam, written in Kotlin (`android/core`) and in Swift (`GuideCore`), described in words in `shared/spec/driver.md`:

```kotlin
interface Eyes {
  val fidelity: Fidelity                         // TREE (accessibility nodes) | OCR (text boxes from pixels) | PIXELS
  suspend fun observe(): Observation             // elements, screen size, front app if KNOWN, a frame if policy allows
  fun resolve(cmd: Command): Target?             // live
  fun frontApp(): FrontApp                       // Known(appId) | Believed(appId) | Unknown
  fun focused(): Target?
}
interface Hands {
  val capabilities: Set<HandCap>                 // TAP, TEXT, KEYS, SCROLL, GLOBAL, LAUNCH
  suspend fun perform(action: GatedAction): ActionResult    // GatedAction can only be built by the Actor from a GateToken
  fun stop()                                     // must take effect within 100 ms, also mid-gesture
}
class Driver(val eyes: Eyes, val hands: Hands)
```

| Driver | Eyes | Hands | Fidelity | Front app |
|---|---|---|---|---|
| Android | `AccessibilityEyes` (node tree) | `AccessibilityHands` (node actions, gestures, global actions) | TREE | Known |
| iPhone guide | `BroadcastEyes` (frames; OCR from I11) | `NullHands` (no capabilities; `perform` returns unsupported) | PIXELS, then OCR | Unknown |
| iPhone controller | `BroadcastEyes` + OCR + pointer tracker | `HidBridgeHands` (section 9) | OCR | Believed at best |
| Tests | `ReplayEyes` | `RecordingHands` | any | scripted |

The ported `Agent` talks to a `Surface`, which is the PWA contract of `ARCHITECTURE.md` 2.1 built on a `Driver`:

```kotlin
interface Surface {
  suspend fun snapshot(): Screen                 // raw; the model only ever gets viewScreen(snapshot, policy)
  fun currentApp(): FrontApp                     // live, queried now, never cached
  fun resolve(cmd: Command): Target?
  fun focused(): Target?
  suspend fun execute(cmd: Command, token: GateToken, opts: ExecOpts): ExecResult
  suspend fun image(reason: ImageReason): Frame? // null when policy or the OS says no
  suspend fun home()
}
```

Rules that hold for every driver:

1. `GatedAction` has no public constructor. Only the Actor makes one, from a `GateToken`, after the gate.
2. `fidelity` and `frontApp()` are inputs to `deviceGate`. Lower fidelity and a less certain front app can only make verdicts stricter (9.4).
3. `Hands` never decides anything. A remote or hardware `Hands` executes; the stop and the confirmation live on the phone the user is holding.

### 3.2 Android shape

One process. The AccessibilityService is the root of trust: the `AgentRuntime` lives in it, and if the service is not connected nothing can read or act.

```
MainActivity (Compose)  --StateFlow / method calls, same process-->  AgentRuntime
                                                                        |
  VoiceService (FGS: microphone)  --utterances, barge-in-->             |
                                                                        v
UpdraftAccessibilityService
  ScreenReader      (AccessibilityEyes) node tree -> raw Screen (element table + side map id -> node)
  DeviceRegistry    installed apps, categories, launcher, protected packages
  Actor             ONE coroutine that serialises: resolve -> gate -> deviceGate -> (confirm) -> re-resolve -> execute -> settle -> audit
  ActionExecutor    (AccessibilityHands) node actions, dispatchGesture, global actions, text entry, launch
  OverlayHost       TYPE_ACCESSIBILITY_OVERLAY windows: pointer, ink, number badges, confirm pill, stop pill
  KillSwitch        volume keys, notification action, tile, touch-to-pause
core (pure):  Agent, LineParser, gate, viewScreen, InstantMatcher, prompt, providers, workflow, audit, Driver interfaces
```

Threads: accessibility callbacks arrive on the main thread and only post to channels. Tree walks run on one `HandlerThread` (`reader`). The `Actor` runs on a single-thread dispatcher (`actor`). Network on OkHttp's pool. Audio on its own thread. No shared mutable state outside the Actor; policy is an immutable snapshot swapped atomically.

### 3.3 Android manifest surface (complete; a test compares the merged manifest with this list)

Permissions: `INTERNET`, `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `POST_NOTIFICATIONS`, `USE_BIOMETRIC`, `VIBRATE`, and, from phase C4 of `docs/PHONE-COVERAGE-SPEC.md`, `com.android.alarm.permission.SET_ALARM` (a normal permission, the documented requirement of the clock intents; no dangerous permission is added). Nothing else. In particular: no `SYSTEM_ALERT_WINDOW` (accessibility overlays do not need it), no `QUERY_ALL_PACKAGES` (a `<queries>` element for `MAIN`/`LAUNCHER` and `MAIN`/`HOME` is enough, plus, from phase C4, one `<intent>` query for each intent of the hand-off and clock catalogue, which `ManifestSurfaceTest` lists, and no `<package>` and no `<provider>` query), no `RECEIVE_BOOT_COMPLETED`, no Bluetooth, contacts, storage, location, phone or SMS permission.

Exported components: `MainActivity` (launcher), `UpdraftAccessibilityService` (protected by `BIND_ACCESSIBILITY_SERVICE`), `UpdraftTileService` (protected by `BIND_QUICK_SETTINGS_TILE`). Nothing else is exported. No deep links, no custom URL scheme, no content provider except a non-exported `FileProvider` for sharing a recording the user made. `android:allowBackup="false"`, data-extraction rules exclude everything, `android:usesCleartextTraffic="false"`.

---

## 4. Android services and features

### 4.1 AccessibilityService configuration

`res/xml/accessibility_service_config.xml`:

- `android:canRetrieveWindowContent="true"`, `android:canPerformGestures="true"`, `android:canTakeScreenshot="true"`
- `android:accessibilityFlags="flagDefault|flagReportViewIds|flagRetrieveInteractiveWindows|flagInputMethodEditor"`. Not `flagIncludeNotImportantViews` (twice the nodes for little gain), not `flagRequestTouchExplorationMode`, not `flagRequestFilterKeyEvents` (added at run time only, 4.6).
- `android:accessibilityEventTypes=""` and `android:notificationTimeout="50"` in XML. Event types are set at run time.
- `android:isAccessibilityTool="false"` (N7). `android:description` and `android:summary` say in plain words what is read and done; they are not the prominent disclosure (7.7).
- `android:settingsActivity` points at `MainActivity`.

**Dormancy (N8).** The service has three states, set with `setServiceInfo`:

| State | When | `eventTypes` | `packageNames` |
|---|---|---|---|
| Dormant | no run, not listening | 0 (none) | own package only |
| Listening | mic open or wake word heard | `WINDOW_STATE_CHANGED`, `WINDOWS_CHANGED` | permitted packages + launcher |
| Running | a task, workflow or label session is active | + `WINDOW_CONTENT_CHANGED`, `VIEW_SCROLLED`, `VIEW_FOCUSED` | permitted packages + launcher |

Never requested: `TYPE_VIEW_TEXT_CHANGED` and `TYPE_VIEW_TEXT_SELECTION_CHANGED` (that is keystroke observation), `TYPE_NOTIFICATION_STATE_CHANGED` (notification content), `TYPE_ANNOUNCEMENT`. A unit test asserts the three masks. Events are hints that invalidate caches; they are never the authority for "which app is in front". That is always a live query (`windows`, `rootInActiveWindow`) inside the Actor.

Whether `WINDOWS_CHANGED` is delivered under a `packageNames` filter differs by OS version **(device)**; the design does not depend on it because the Actor re-queries before every command.

### 4.2 Node tree to element table (`ScreenReader`)

Input: the root of the active window of the default display (prefetch flag `FLAG_PREFETCH_DESCENDANTS_HYBRID` where available). Other windows are read only for geometry and ownership (6.6): the input-method window, system UI, picture-in-picture and other apps' overlays are never put in the table.

Walk (breadth first, on the `reader` thread, budget 50 ms and 1,500 nodes; when the budget is hit the screen is marked `truncated`):

1. Drop a node that is not `isVisibleToUser`, has an empty or off-screen rectangle, or belongs to a package other than the root's.
2. Keep a node when it is actionable (clickable, long-clickable, editable, checkable, scrollable) or carries text or a content description.
3. A clickable node without its own name takes the joined text of its non-actionable descendants (at most 80 characters) and those descendants are dropped. The row is marked `merged`.
4. Role from class name and properties: `button`, `textfield`, `switch`, `checkbox`, `radio`, `tab`, `link`, `image`, `text`, `slider`, `list`, `web`, `other`.
5. Name precedence: content description, text, hint, tooltip, pane title. The tail of `viewIdResourceName` is kept separately as `idName` (it is used for risk, never shown to the model as a name).
6. Geometry is `getBoundsInScreen`, in physical pixels of the screen.

A row is the PWA `Target` plus Android fields:

```
{ id, role, name, x, y, w, h, app (package), value?, checked?, focused?, disabled?, scrollable?,
  secure (isPassword), dialog?, risk?, enterRisk?, sens, merged, listItem, web, idName, windowId }
```

`value` is never read from a node with `isPassword`. The table holds at most 120 rows: actionable rows in reading order first, then text rows. Names are cut to 80 characters after `displayText`. Ids are stable within one snapshot. A side map `id -> AccessibilityNodeInfo` is kept by the reader and never leaves the service.

Formatting for the model is the ported `formatElements`, unchanged (`#3 button "Search" @ 280,96 64x40`), so prompts and model behaviour carry over.

Performance targets: 25 ms median and 60 ms p95 for a 400-node screen on a mid-range phone **(device)**; in the JVM harness, under 5 ms for the same recorded tree (a budget test). The reader rebuilds on a debounced event while Listening, so a fresh table normally exists before the user stops speaking.

### 4.3 Risk and privacy labels on real nodes

Real apps carry no `data-risk`. `NodeLabeller` (pure, in `core`, input is the row) derives:

| Field | Source |
|---|---|
| `secure` | `isPassword`, or an input type of a password or numeric-password variation |
| `enterRisk` | the field's IME action: `send` gives `send`; `go`, `search`, `done`, `next` give none |
| `risk` | first hit of: a curated profile for the package (`shared/data/app-profiles.json`, for example the send button id of a messenger); `classify(name)`; `classify(tokens of idName)` (split on `_` and camel case); `classify(dialog text)` |
| `sens` | every `value` of an editable; every `text` row; every `merged` or `listItem` name; any name longer than 24 characters; any name that holds a group of 4 to 8 digits (a one-time code on a button or chip, AT6) |
| `web` | the row sits under a `WebView` (its text is remote content) |

With `read` off for the app, `viewScreen` hides `sens` names and values exactly as in `ARCHITECTURE.md` 5.6. Short names of plain controls stay visible so the agent can still act. Three native rules follow from "the model must not learn what it may not read" (security review of A8): the title of a dialog is app text that rides on every row inside the dialog, so with `read` off the reader leaves it out of the table; `tap "Name"` is matched only against rows the model view shows by name (otherwise "ran" or "not matched" would tell a plan whether a hidden text is on screen); and a hidden row can still be chosen by `#N` or by a point, but then section 6.3 makes the person decide.

Because nothing is labelled structurally, PWA rule E22 ("an unlabelled control always asks") cannot be kept literally: every tap would ask. Section 6.3 states what replaces it and where it still applies in full.

### 4.4 Actions (`ActionExecutor`)

| Command | Primary mechanism | Fallback |
|---|---|---|
| `tap #N`, `tap "Name"` | `ACTION_CLICK` on the node, or on its nearest clickable ancestor | a 60 ms `dispatchGesture` tap at the centre of the node |
| `tap X Y` | `dispatchGesture` | none |
| `double`, `long` | gesture (two 40 ms taps 90 ms apart; a 600 ms press); `ACTION_LONG_CLICK` when a node is given | |
| `drag`, `scroll X Y DX DY` | `ACTION_SCROLL_FORWARD/BACKWARD` (or the directional scroll actions) on the nearest scrollable ancestor when the command names an element or a point inside one; else a 250 ms swipe | |
| `type #N "text"` | `ACTION_SET_TEXT` | focus, then the input-method API `commitText` (API 33) |
| `type "text"` | input-method API on the focused field | `ACTION_SET_TEXT` on the node with input focus |
| `press enter` | `ACTION_IME_ENTER` on the focused node | input-method `performEditorAction` |
| `press back/home/recents/notifications/quicksettings` | `performGlobalAction` | |
| `press backspace/tab/escape/arrows` | input-method `sendKeyEvent` | refused with a clear message below API 33 |
| `focus #N` | `ACTION_FOCUS` then `ACTION_CLICK` for editables | |
| `open "App"` | `DeviceRegistry.resolveApp` then the package's launch intent, started from the service | |

Rules:

- On Android the clipboard is never read and never written. Text entry never goes through paste.
- `open` takes an app label only. The model can never supply a package name, an intent, a URL or a deep link (I10).
- **On the launcher** a tap on an icon row is carried out as "start the app the row names" through the registry and the package's launch intent, exactly like `open`; the icon node itself is never clicked and no gesture is made there. An icon is known only by its label, and a widget of another app, a folder or a shortcut can carry the same label. Long press, focus and drag are not offered on the launcher.
- **The input-method route writes to an editor, not to a node**, so it is checked on its own right before every use: the editor (`EditorInfo` of the current input connection) must belong to the package in front, must not have a password input type, and the screen must not be a credential screen. An editor that cannot be asked about is not written to. This is what keeps A4 when a password field is hidden from accessibility or lies past the reader's node budget.
- **A screen that was not parsed** (a protected surface, a system prompt, an app that is off, no window, no world) accepts nothing but `press home`.
- Never `GLOBAL_ACTION_LOCK_SCREEN`, `GLOBAL_ACTION_POWER_DIALOG` or `GLOBAL_ACTION_TAKE_SCREENSHOT` from model output. The user-facing "take a screenshot" instant command uses `GLOBAL_ACTION_TAKE_SCREENSHOT` (the system saves it; Updraft does not see it).
- Nothing runs while the keyguard is locked or the display is off.
- **Settle detection** replaces the PWA's fixed 260 ms pace: after an action, wait until 120 ms pass with no content-changed event, at most 600 ms (1,500 ms after `open`). Then the next command of the batch is re-resolved against the live tree.

### 4.5 Overlay (`OverlayHost`)

All Updraft drawing over other apps uses `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY` windows added from the service context. They sit above application overlays, need no extra permission and disappear when the service is turned off.

| Window | Touchable | Content |
|---|---|---|
| Ink layer (full screen) | no (`FLAG_NOT_TOUCHABLE`, `FLAG_NOT_FOCUSABLE`) | companion pointer, `point`, `box`, `circle`, `arrow`, `step`, `label`, number badges. Coordinates are always left-to-right screen pixels, also in RTL locales |
| Status pill (small, draggable) | yes | state (listening, thinking, working, paused), **Stop**, mic |
| Confirm pill | yes | section 6.4 |
| Touch sentinel (1 x 1) | `FLAG_WATCH_OUTSIDE_TOUCH` | receives `ACTION_OUTSIDE` for touch-to-pause (4.6) |

"Show numbers" draws a badge on every actionable row of the current table, numbered 1 to K in reading order, and opens a `LabelSession` bound to that snapshot. "Click 2" (in any of the 14 grammars) resolves through the session to the row and becomes `tap #id`, which goes through the gate like any command. If the screen changed, the session is renumbered and Updraft says "The screen changed. Say the number again." Badges are never drawn over a window Updraft does not read (non-permitted app, protected package): there it says why.

Updraft's own windows set `FLAG_SECURE` where they show keys, and the ink layer is excluded from frames sent to a model (the frame is taken with the ink layer hidden for one frame, or with `takeScreenshotOfWindow` of the app window on API 34).

### 4.6 Kill switch and pause

All of these work in every state, need no model and are tested:

1. **Stop** on the status pill and as a notification action ("Stop Updraft"). Aborts the stream, cancels a pending gesture (`Hands.stop`), rejects a pending confirmation, stops speech (I9).
2. **Volume-down twice within 400 ms** stops a run. `flagRequestFilterKeyEvents` is added only in the Running state and removed after. `onKeyEvent` looks only at the two volume key codes, returns `false` for everything else, and records nothing.
3. **Saying "stop"** (every grammar's stop word) is matched on partial results, also while Updraft is speaking.
4. **Touch-to-pause.** Any touch by the user outside Updraft's own windows pauses the run (the ported `Agent.pause('touch')`); resuming is never automatic. The sentinel ignores `ACTION_OUTSIDE` events inside the time window of a gesture the executor itself dispatched (start to end plus 80 ms). **(device)**
5. **Quick Settings tile** and the persistent notification toggle the whole agent off (Dormant, mic closed).
6. **The system accessibility shortcut** (owner documents it for users) turns the service itself off at OS level. Updraft cannot prevent or delay that.
7. **Revoke all** in the panel: as in the PWA, plus Dormant.

### 4.7 Voice input

**`AudioHub`** owns the only `AudioRecord` (16 kHz, mono, PCM 16, source `VOICE_RECOGNITION`; `VOICE_COMMUNICATION` while Updraft is speaking, for echo cancellation). It fans out 80 ms frames to the wake-word engine, the VAD and the recogniser, and keeps a 1.5 s ring buffer in memory only. Audio is never written to disk and never sent anywhere except to a recogniser or realtime provider the user chose.

**`VoiceService`** is a foreground service of type `microphone` with a persistent notification. It is started only from a user action while the app is visible (the switch, the tile, the notification action); after a reboot Updraft posts "Tap to turn hands-free back on" and does not start by itself. **(device)**

**Speech-to-text** (`SpeechEngine` interface):

| Engine | Default | Notes |
|---|---|---|
| `PlatformOnDevice` | yes | `SpeechRecognizer.createOnDeviceSpeechRecognizer`. Partial results on. On API 33+ the hub's audio (including the pre-roll after the wake word) is passed with `EXTRA_AUDIO_SOURCE`; where the recogniser ignores that, the hub releases the mic and the recogniser opens it (slower, see budgets). Language availability is checked with `checkRecognitionSupport`; Updraft never starts a language download by itself |
| `PlatformNetwork` | off | The system recogniser when it uses the vendor's servers. Own switch, with the disclosure text of PWA finding S10 |
| `WhisperPack` | not installed | Phase A15. Whisper tiny or base (MIT weights) as ONNX on ONNX Runtime, log-mel and greedy decoding in Kotlin, Silero VAD (MIT) for end-pointing. Downloaded only when the user asks; SHA-256 checked |

End of speech: the recogniser's own final result, or the ported stable-text rule (`STABLE_MS` 350, user-adjustable 250 to 600), whichever is first. Instant commands in the `matchEarly` set (scroll, page, again, clear, plus on Android: stop, back, home, numbers) run on partial results.

**Wake word** (`WakeWordEngine` interface). Decision: the openWakeWord pipeline (mel-spectrogram model, speech-embedding model, a small phrase head) run with ONNX Runtime.

| | openWakeWord pipeline | Porcupine |
|---|---|---|
| Code licence | Apache-2.0 (verified, project README) | Proprietary SDK |
| Account | none | AccessKey required; the SDK validates it with the vendor's servers |
| Network | none | key validation and usage metering |
| Redistribution in an MIT repository | yes | no |
| Catch | The **pre-trained phrase models are CC BY-NC-SA 4.0** (verified). They MUST NOT be shipped | Free tier limits |

Consequences: the build ships no phrase model until the owner trains "Hey Updraft" with the project's synthetic-data training recipe and confirms the licences of the two feature models (the embedding model derives from Google's Apache-2.0 speech embedding; the mel-spectrogram export is the project's own). `models.lock.json` then pins three SHA-256 values. Until then the wake-word setting is absent from the UI (not a disabled switch), and hands-free starts from the status pill, the tile or the accessibility button. `WakeWordEngine` is an interface so a different engine can replace it without touching callers.

Wake-word rules: runs only inside `VoiceService`; threshold 0.5 with two consecutive frames, user-adjustable; a detection only opens the microphone to the recogniser, it never runs a command; it pauses when the screen is off (default) and on battery saver; target under 3% of one core. **(device)**

### 4.8 Speech output

Platform `TextToSpeech`. The ported `Speaker`: sentences in order (`chunkText`), a voice for the chosen language or text only, rate 0.5 to 2. **Barge-in**: speech stops at once on wake word, the pill's mic, "stop", a touch, Stop, a new task or a pause. While Updraft speaks, the recogniser's results are discarded (so its own voice cannot answer itself or start a task), and so is everything else of an utterance that overlapped its speech, however late it arrives. Spoken text is `say` text (600 characters), fixed catalog strings and, for the person's own `read` command only (docs/PHONE-COVERAGE-SPEC.md 5.9: a third maker, `SpokenText.screen`, called from the `read` path alone, a scan checks it), the text of the screen in front in parts of at most 1,200 characters; with `read` off for the app in front, nothing derived from screen content is spoken.

### 4.9 Realtime voice conversation (phase A14)

`RealtimeSession` interface with two implementations: OpenAI Realtime and Gemini Live, both over an OkHttp WebSocket directly from the phone with the user's key in a header. Endpoints, model ids and event names change often: the coder MUST take them from the providers' current documentation at implementation time and pin them in `provider/RealtimeCatalog.kt` with the date.

Rules:

- The realtime model gets exactly one tool, `act(lines: string)`. Its argument is fed to the same `LineParser`, then `gate`, `deviceGate` and the Actor. There is no second path to an action.
- A realtime session has no "task": the provider's transcript of the microphone comes from the provider and from a microphone that hears the model's own voice, so it is never the person's own words to the gate. Everything a realtime model types is model-written text (6.5 applies to all of it). At most 4 `act` calls between two things the person said or touched, 60 in a session (`shared/spec/driver.md` section 16).
- The service is Running for the whole session (4.6: volume keys, Stop notification); a touch pauses, and so ends the session, only while commands are being carried out.
- Screen context is sent as the element table text (the model view), on change, never raw audio of the device and never a frame unless 4.12 allows one.
- Audio leaves the device: a consent sheet names the host, as for any provider (I7). The session ends on Stop, on pause, on screen lock and after 10 minutes without speech.
- In the `play` flavor a realtime session can explain, point and run instant-equivalent single commands the user spoke; it cannot plan (7.7).

### 4.10 Model providers and the network

| Provider id | Endpoint rule | Notes |
|---|---|---|
| `openai`, `anthropic`, `gemini`, `openrouter`, `deepseek` | fixed HTTPS base, not editable (I14) | |
| `vercel` (AI Gateway) | fixed HTTPS base | OpenAI-compatible |
| `azure` | `https://<resource>.openai.azure.com` or `https://<resource>.services.ai.azure.com`: the user types only the resource name (`[a-z0-9-]{2,64}`) and the deployment name | `api-key` header |
| `custom-https` | any `https://` URL the user types; consent is bound to the host and asked again when it changes | new on native |
| `lan` | plain HTTP to a private address the user typed (LM Studio, vLLM, Ollama on another machine) | see below |
| `ondevice` | no network | phase A15 |
| `demo` | no network | scripted, for tests and the first-run demo |

Fixed bases, default models and current model ids are taken from the providers' documentation by the coder in A5 and pinned with the date; defaults are re-picked by the owner (existing checklist step 6).

**TLS.** `res/xml/network_security_config.xml`: `cleartextTrafficPermitted="false"` for everything, system trust anchors only, no user-added CAs in release. The OkHttp client for hosted providers accepts only `ConnectionSpec.MODERN_TLS`. No certificate pinning (BYO-key endpoints rotate; pinning would brick the app), stated as a residual risk.

**The LAN path (N14).** The network security config cannot express "private addresses". Rather than permit cleartext app-wide, `lan` uses `LanHttpClient`: a minimal HTTP/1.1 client over a plain `Socket` (POST, `Connection: close`, identity or chunked bodies, 8 KB header limit, 64 KB line limit, 60 s idle timeout), used for nothing else. Preconditions, all checked in code immediately before connecting: the host is an IP literal or a `.local` name; every resolved address is loopback, RFC 1918, link-local or `100.64.0.0/10`; the connected socket's remote address is checked again (DNS rebinding); no redirect is followed. The consent sheet says: "This server is on your local network and the connection is not encrypted. Anyone on that network can read what Updraft sends." No API key is sent on this path unless the user sets one after a second warning.

**Speed.** One shared OkHttp client per provider host with HTTP/2 and a warm connection: the ported `warmup` opens the connection when listening starts (not more than once a minute). The static system prompt is the first message and never changes within a session, so provider-side prompt caching applies. Earlier element tables are replaced with `(earlier screen omitted)` as in the PWA.

**Follow-up memory.** The last 6 turns of `(task, done summary, notes)` are kept in memory for 5 minutes of inactivity so "now send it to Ava" works. Never element tables, never frames, never on disk. Cleared on Stop-all, Revoke all, screen lock and provider change. While it is shown to a model, the apps read in those earlier tasks still count for the cross-app rule (6.5).

### 4.11 Workflows

A workflow is the PWA's routine and saved guide merged, with Opensky's steps. It is **data, never a stored permission** (I15, T18, T19). The file format is shared with iOS (phase I15).

```
{ id, v: 1, name <= 40, createdAt, imported: bool, platform: "android" | "ios",
  inputs: [{ key: [a-z][a-z0-9_]{0,19}, label <= 40 }]            (at most 5)
  steps:  [{ app: "<package or declared app key>", line: "<one command line>" }] }   (at most 40, line <= 300)
```

Extra verbs, valid in a workflow and in the native grammar (4.13): `waitfor "text" MS` (until an element whose folded name contains the folded text is on screen, at most 30,000 ms), `expect "text"` (the same check, now; failure ends the run), `wait MS`.

Rules:

- Created by "save what I just did as ..." from the commands that actually ran in the last task (never from model text that did not run), or in an editor. Text the user dictated in that task can be turned into an `{{input}}`.
- `{{key}}` may appear only inside the quoted text argument of `type`. Substitution happens on the **parsed command** (the argument string), never on the source line, so an input can never add a verb or a target.
- Replay goes line by line through `LineParser`, `gate`, `deviceGate` and the Actor, in Drive mode with the current policy. Every risky step asks every time; a workflow stores no approval. The 3-confirmations-per-run limit applies.
- Each step names the app it was recorded in. If another app is in front, the run stops ("This step was recorded in X").
- A workflow starts only from the user's voice or a tap in Updraft. Nothing else can start one: no intent, no notification, no schedule, no model output.
- Import and export as JSON, validated and re-serialised in canonical form; an imported one is marked and shows its steps before the first run.
- Stored as one JSON file per workflow in app-private storage, at most 30.

Workflows are deterministic and human-defined, so they are available in the `play` flavor.

### 4.12 Screenshots and screen recording

**Frames for the model** (`Surface.image`). A frame is taken only when all hold: the app in front has `read`; the device switch `screenToModel` is on (default on, consent text names frames); no row on screen is `secure`; the window is not known to be secure; and one of: the table has fewer than 3 named actionable rows; more than 40% of the window area is covered by nameless rows (canvas, game, an inaccessible WebView); the model wrote `look`; the task is a Guide question. Mechanism: `takeScreenshotOfWindow` for the app window on API 34+ (error `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` marks the window secure for the session and the turn continues with the table only, names hidden), else `takeScreenshot` with the ink layer hidden, cut to that window with every other window over it painted black (`shared/spec/driver.md` section 16 rule 4). The OS allows about one screenshot per second; a frame request inside that interval returns null and the turn proceeds without it. Scaled to 1,024 px on the long side, JPEG quality 70, in memory only, dropped after the request.

**Screen recording** (user feature, "record my screen for 20 seconds"). `MediaProjection` with the system consent dialog every time (the agent can never press it: it is a protected surface, 6.2), a foreground service of type `mediaProjection`, at most 30 s, H.264 to app-private storage, then the system share sheet. A recording is never sent to a model. Secure windows are black by OS design.

### 4.13 Native grammar additions

A superset of `commands.js`; existing lines parse identically (parity). New, on native drivers only:

| Line | Meaning |
|---|---|
| `tap "Name"`, `long "Name"`, `focus "Name"` | Target by visible name: the folded name must equal, or else uniquely contain, the folded text among actionable rows of the live observation. No match or more than one match ends the batch and starts a new turn |
| `press recents`, `press notifications`, `press quicksettings` | global actions (a driver without the capability refuses) |
| `waitfor "text" MS`, `expect "text"` | section 4.11; also allowed in model plans (5.2) |
| `look` | ask for a frame next turn (4.12) |

All new acting forms are in `MUTATING`; none is in `GUIDE_VERBS`.

### 4.14 Modes on Android

| Mode | Model sees | Acting | Risky step |
|---|---|---|---|
| Dry-run | model view | planned and shown in the pill, none run | "would ask first" |
| Drive (`full` flavor) | model view | through gate, deviceGate, Actor | asks per 6.3 |
| Do what I say (`play` flavor, stored as `drive`) | none: the model stream is empty | the person's own instant commands, numbers, workflows, device actions and hand-offs (PHONE-COVERAGE-SPEC 5, `Origin.USER` only) and the local clauses of a sentence still being spoken (REALTIME-VOICE-SPEC), through gate, deviceGate, Actor | asks per 6.3 |
| Guide | model view, a frame when 4.12 allows | refused in code; the model points and draws on the ink layer over the real app | n/a |

Instant commands, numbers and workflows are available in every mode except that acting ones are refused in Guide, as in the PWA, and only simulated in Dry-run.

**Defaults and what a mode says.** `full` starts in Dry-run and `play` starts in *Do what I say* (the stored `mode` is `drive` in both; only the words differ, `ModeText`). A Dry-run command is a rehearsal and says so in words ("That was only a rehearsal: nothing was tapped"), and while the mode is Dry-run the Home screen shows a card saying nothing will be tapped, with one button that switches to the acting mode. Onboarding ends with a question that asks plainly which mode to start in. The stored settings carry `modeRev`: a `play` file without it that holds `dry-run` (the only default there was) moves to *Do what I say* once; a file with `modeRev` 1 keeps whatever was chosen, Dry-run included. Only `play` writes `modeRev` 1 (`full` writes 0). The flavors share one application id and one file, so when `full` reads a `drive` that `play` stored it starts in Dry-run: the default of `play` is never taken for a choice of model-planned Drive.

**A request that nothing can carry out is never answered with silence.** When a request is no instant command and no number, and the model is not asked (*Do what I say*, or no provider), or writes nothing, the person gets a visible sentence, spoken when they spoke or turned spoken replies on: in `play` "I can't do that in this version. Try ...", without a provider "I can't do that without an AI provider ...". A refusal says what to switch on (no app allowed yet, that app not allowed, a permission missing); a spoken request while control is off or before the disclosure was agreed gets the same kind of sentence, not only a tone.

**What a sentence promises is true in the mode it is said in.** A plan a model wrote in a `play` Dry-run is answered with "that was only the AI's plan ... the AI never taps for you", never with "switch the mode to make it happen". In Guide a request that is not answered says that Guide never taps and names the acting mode; it never says that simple commands work without a provider, because in Guide they do not. "Run <name>" said aloud follows the mode like any other spoken command: carried out in the acting mode, rehearsed in Dry-run, not run in Guide. Only the "Run now" button of the workflow screen runs a workflow whatever the mode, and the Dry-run card says so.

**Nothing is said to a screen that does not show it.** The app's status line (microphone not allowed, speech not available, a run that could not start) is part of every screen's frame, above the scrolling part, and is cleared when the person goes back. A phone with no on-device recogniser (every phone before Android 13) is told to switch on the network recogniser or to type, not to install a language. When the accessibility switch is on and the service is not running, the answer and a card on Home say so and open the system's accessibility screen; when the switch is on and the notice was never agreed to, Home shows the way to the notice.

### 4.15 Offline model (phase A15)

`OnDeviceModel` interface; implementation with LiteRT-LM and a `.litertlm` model file. Not in the base APK. Delivered as a download the user starts (SHA-256 from `models.lock.json`), or for Play as an install-time asset pack if the owner wants "bundled".

Candidates are chosen by the coder from what LiteRT-LM supports at the time, in this order of preference: Apache-2.0 or MIT weights first; Gemma only with its terms shown to the owner. **Evaluation gate:** the model is offered as a planner only if it completes at least 32 of the 40 recorded-screen tasks in `android/screens/eval/` in Dry-run with a valid first command in under 2.5 s on the reference device **(device)**. Otherwise it is offered only as an intent helper: it maps an utterance that no instant grammar matched to exactly one command line for the whole task (it is not asked again on later turns), which is then parsed and gated like any other. Either way its output is untrusted model output.

---

## 5. Speed (Android; iPhone budgets are in 9.6)

### 5.1 Budgets

Reference device: a mid-range phone released 2023 or later. Every stage is timed by the ported `perflog` (local ring of 200, no content) and shown in Diagnostics. JVM-measurable stages have a budget test; the rest are **(device)** and go on the checklist.

| Stage | Median | p95 | How |
|---|---|---|---|
| Wake phrase ends to "listening" shown and earcon | 120 ms | 250 ms | 80 ms frames; hub already recording; pre-roll handed to the recogniser |
| Pill mic or accessibility button to listening | 80 ms | 200 ms | |
| Listening without `EXTRA_AUDIO_SOURCE` support | 400 ms | 700 ms | fallback: recogniser opens the mic itself |
| Instant command: deciding partial result to action performed | 60 ms | 150 ms | `matchEarly` on partials; table already built; no model |
| End-of-speech detection | 350 ms | 600 ms | stable-text rule; adjustable |
| Snapshot (tree to table), 400 nodes | 25 ms | 60 ms | prebuilt while listening; hybrid prefetch |
| `viewScreen` + prompt build | 2 ms | 5 ms | JVM budget test |
| Gate + deviceGate per command | 0.3 ms | 2 ms | compiled once at start; JVM budget test |
| Request on the wire after end of speech | 30 ms | 80 ms | warm HTTP/2 connection |
| First token (cloud, fast-tier model) | 450 ms | 1,200 ms | provider-dependent; cached prompt prefix |
| Newline received to action dispatched | 15 ms | 40 ms | streaming `LineParser`; no pacing delay |
| **End of speech to first action, cloud** | **900 ms** | **1,800 ms** | sum of the above |
| **End of speech to first action, instant** | **under 150 ms** | 300 ms | |
| End of speech to first action, offline model | 2,500 ms | 4,000 ms | |
| Step on the same screen (action to settled) | 250 ms | 600 ms | settle detection (4.4) |
| Step across screens (`open`, navigation) | 900 ms | 1,500 ms | |
| Frame capture, scale and encode, when needed | 120 ms | 250 ms | |

### 5.2 Design rules that produce those numbers

1. **Local first.** `InstantMatcher` (14 grammars), the label session and workflows run with no model. Anything they match never reaches the network.
2. **Element table first.** A frame adds 300 to 800 ms of upload and model time; it is the exception (4.12).
3. **Streaming execution.** Each command runs when its newline arrives, while the model is still writing.
4. **Plans that survive a screen change, verified locally.** The model may write up to 6 commands a turn. Each is re-resolved on the live observation before it runs. With `tap "Name"`, `waitfor` and `expect` (4.13) a plan such as `open "Settings"` / `waitfor "Network" 3000` / `tap "Network & internet"` crosses screens with no second model call. If a target is missing or ambiguous, or an `expect` fails, the rest of the batch is dropped and a new turn starts on a fresh table. A dropped batch is never a failure of the gate: nothing ran that was not judged.
5. **Warm everything.** Connection at listen start; risk regexes, grammars and the registry at service start; TTS engine initialised at service start.
6. **No fixed sleeps.** Settle detection, not `pace`.
7. **Loop bounds** stay: 8 turns, 14 commands a turn, 3 confirmations a run, `wait` capped at 3 s when run.

---

## 6. Android permission model and gate

### 6.1 Carried over unchanged

D1 to D7 and D11 of `ARCHITECTURE.md` 5.2: everything off by default; enabling an app grants only `read` and `act`; disabling clears its capabilities; a permission never replaces a confirmation; a permission refusal ends the run; no grant from inside a run; no intent, share, notification, workflow or model output can change permissions, mode, provider, keys or the ask level. The capability set is the PWA's: `read`, `act`, `settings`, `send`, `call`, `delete`, `pay`, `camera`, `microphone`. On a real phone every app "offers" every capability.

First run: after the disclosure (7.7) the panel lists the launcher apps (icon, label). There is no "allow all". **Allow recommended** enables `read` and `act` for apps whose `ApplicationInfo.category` is audio, video, image, maps or news, plus clock and calculator if present, and nothing in the sensitive or protected sets. Every other app is one switch each.

### 6.2 App categories

| Category | Which | Behaviour |
|---|---|---|
| **Protected** (cannot be enabled, by anyone) | Updraft itself; the permission controller; package installers; `com.android.vpndialogs`; the MediaProjection consent, USB-debugging and device-admin dialogs; the keyguard; biometric and credential prompts; any window of type system or accessibility overlay not owned by an enabled app | Never in a table, never a target of a node action, and no gesture may land inside its bounds. Refusal code `perm:protected`, terminal |
| **Sensitive** | Packages in `shared/data/sensitive-packages.json` (banks, payment and wallet apps, authenticators, password managers, health, government ID, the system Settings app, system UI as a pseudo-app for the shade and quick settings, app stores) and any package matching its patterns (`bank`, `wallet`, `pay`, `authenticator`, `otp`, `2fa`, `password`, `keepass`, ...); plus any app the user marks | Never part of "recommended". Enabling shows a warning and needs the device credential. Ask level is forced to *Every action*. `read` starts off. No frames are ever sent. Hands-free session does not apply |
| **Normal** | everything else | section 6.3 |

The launcher is `home`: always reachable (`press home`, `open`). Its table contains only the icons of permitted apps; widgets and all other text on the launcher are withheld. "The launcher" is the one home app the person chose as the phone's default (`resolveActivity` of `MAIN`/`HOME` with `MATCH_DEFAULT_ONLY`), never "every package that answers `MAIN`/`HOME`": any app can declare such an activity without a permission, and Settings ships one (its fallback home). With no default chosen there is no launcher. A protected package, a package the sensitive list names and a package the person marked sensitive is never the launcher, whatever the lookup says.

A system prompt inside a package that is otherwise only sensitive (the keyguard bouncer, a biometric or credential prompt, the screen-capture consent, the device-admin screen: `ProtectedSurfaces`) is protected like a protected package: the reader does not parse it, the gate refuses with `perm:protected`, and the hands do nothing there.

Screen-level rule, whatever the category: when a `secure` row is on screen, or the window is known secure, the screen is a **credential screen**: all names and values are hidden from the model, no frame is taken, `type` is refused (`perm:secure-screen`, terminal), and any other acting command asks first.

### 6.3 Ask-before levels and what replaces E22

The level is a user setting, changed only in Updraft's own settings screen.

| Situation | Every action | When it matters (Android default) | Hands-free session |
|---|---|---|---|
| Structural or word risk `pay`, `credentials`; anything in a sensitive app; credential screen | ask (touch only) | ask (touch only) | ask (touch only) |
| Risk `send`, `call`, `delete`, `camera`, `microphone` (capability on) | ask | ask | **run**, announced aloud and logged |
| `press enter` or a line break in a field with `enterRisk` | ask | ask | run, announced |
| Cross-app text (6.5) | ask | ask | ask |
| A nameless actionable control (no name, no `idName`) chosen by the model | ask | ask | ask |
| A control whose name the model may not read (`read` is off and the row is `sens`), chosen by the model by `#N` or by a point (`hidden-target`) | ask | ask | ask |
| The same control chosen by the user by number | ask | run | run |
| The same control chosen by the user by number ("click 2") | ask | run | run |
| Mixed-script name | ask | ask | ask |
| Any other acting command in a normal app with `act` | ask | run | run |
| Show verbs, `say`, `done`, `wait` | run | run | run |

- **When it matters** is E14, E15 and E8 to E12 as in the PWA, with E22 narrowed to nameless controls. That is weaker than PWA invariant I12, on purpose and stated: in a normal app a named control whose name contains no risk word in 13 languages, has no risky id, no risky IME action and no profile entry runs without asking. Compensations: sensitive apps keep the full rule (every action asks); the cross-app rule (6.5); terminal permission refusals; three confirmations a run; the audit log.
- **Hands-free session** is the narrowed form of Opensky's "never". It is turned on only by touch in Updraft's settings after the device credential, for a duration the user picks (15 minutes to 8 hours), shows a persistent notification with "End now", ends on reboot, screen lock longer than 5 minutes (also when the phone slept through it) or Revoke all, and never covers pay, credentials, sensitive apps, credential screens or cross-app text. It amends I3 (7.2, I3a).
- **Every action** is the level forced in sensitive apps and on the iPhone controller by default (9.4).

A confirmation times out after **24 s** to "cancel" (Opensky parity; the PWA's 30 s becomes 24 s on native only). Never to "allow" (I4).

### 6.4 The confirmation, and why the agent cannot press it

Shown as a `TYPE_ACCESSIBILITY_OVERLAY` window: what will happen (`describe(cmd, target)`), the live preview (recipient and text for a send, as far as the tree shows them; the exact text for `type`), the reason, "written by the model" when the text is not contained in the user's task, **Cancel** and **Allow once**.

1. **Structural lock.** While a confirmation is pending the Actor is in state `AwaitingUser` and `Hands.perform` throws. Updraft's own agent cannot dispatch anything, to any window.
2. **Protected surface.** Updraft's package is protected (6.2): no node action on its nodes, no gesture inside its windows' bounds, ever. So even a bug in (1) cannot press Allow.
3. **Real touch only.** Allow requires `ACTION_DOWN` and `ACTION_UP` on the button from a touchscreen or stylus source, with a real device id and a tool type of finger or stylus, held at least 80 ms. Events flagged `FLAG_WINDOW_IS_OBSCURED` or `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` are dropped and `filterTouchesWhenObscured` is set. Accessibility overlays are above application overlays, so another app cannot cover the pill; these checks are the second line.
4. **Arm delay.** Allow is disabled for 700 ms; focus is on Cancel. A press that began inside the 700 ms does not count.
5. **Voice confirmation**, for hands-free use, only for `send`, `call`, `delete`, `camera`, `microphone`, enter-risk and plain "every action" asks, never for pay, credentials, sensitive apps, credential screens or cross-app text. The pill shows a random two-digit number that is **not spoken**; the user says "confirm 47" (in their language's grammar). A video, a voicemail or Updraft's own speech cannot know the number. Recogniser results that arrive while Updraft is speaking are discarded. Three wrong numbers cancel.
6. After Allow: re-resolve, re-gate with a fresh policy, compare signatures (PWA 5.6), then execute through a fresh `GateToken`.

Out of scope and stated: another accessibility service installed on the phone can press anything, including this pill. A phone with a hostile accessibility service is already lost.

### 6.5 Cross-app text (the exfiltration rule)

On a real phone a permitted, "harmless" sequence can leak: read a message in app A, open a browser, type it into the address bar, press enter. Rule, enforced in `deviceGate`:

- The Actor keeps, per run, the set of apps whose `sens` content entered the model view (`readFrom`).
- A `type` command whose text is not contained in the user's task (the ported `containedIn`) and whose target app is not the only member of `readFrom` (or `readFrom` is non-empty and differs) is `confirm`, reason `cross-app-text`, with the full text in the pill. Touch only. It counts toward the three confirmations.
- In any app, typed text that parses as a URL or contains `://` and is not contained in the task is `confirm` with the same reason.

### 6.6 Enforcement at the service layer, and the TOCTOU

The gate's verdict and the action are separated by time; the screen belongs to other apps and can change in that time. Design:

1. **One Actor.** Resolve, gate, deviceGate, confirm, execute and settle for one command are one critical section. No other code path calls `performAction`, `dispatchGesture`, `performGlobalAction` or starts an activity; a source-scan test allows those calls only in `ActionExecutor`.
2. **`GateToken`.** Issued only by the Actor after a `run` verdict (or `confirm` plus Allow). Fields: package, window id, node signature (`app|role|name|risk|opens|idName`: the PWA's five fields plus `idName`, because a field has no name), bounds, policy revision, a deadline 400 ms ahead. The same signature is what an approval is compared with after the confirmation (6.4 rule 6). In the code the planner loop's `GateToken` carries the app, the signature, the policy revision and the deadline, and the Actor's single-use `Resolution` for the same command carries the package, the window id and the bounds (the loop cannot see windows); the hands check both. `ActionExecutor` takes a token, not a command.
3. **Immediately before the action**, on the same thread: `node.refresh()` must succeed; the node's package and window id must equal the token's; the recomputed signature must match; the node must not be `secure`; `rootInActiveWindow.packageName` must equal the token's package; the policy revision must be current; the deadline must not have passed. Any mismatch: nothing happens, result "the screen changed", new turn.
4. **Prefer node actions.** `ACTION_CLICK` goes to that node object or fails; it cannot land on something else. Gestures are the fallback.
5. **For a gesture**, additionally: hit-test the point against the live window list by layer. The topmost window at that point must be the token's window; a window of any other package there (an overlay, a dialog, the IME, a heads-up notification) is a refusal `obscured`. The path of a swipe is checked at start, middle and end. Taps are 60 ms. The remaining window between hit-test and injection is a few milliseconds and is the stated residual.
6. **Post-condition** (the PWA's containment check): after settle, the package in front must be permitted or the launcher. If not: `GLOBAL_ACTION_HOME`, the run ends as blocked, audit outcome `contained`. A fuzz test shows it never fires on recorded screens (section 11, test T-CONTAIN). **Amendment (docs/PHONE-COVERAGE-SPEC.md 5.3 rule 5, invariant C-3):** for a hand-off the person asked for (a `device` line such as a dialer, a map or a settings page, or the notification shade, quick settings or recent apps said by the person) the app in front was chosen by the person's own words and the run is over, so Home is **not** pressed. Nothing else changes: the service reads nothing there, every later command in an app that is not permitted is refused ("that app is not permitted"), and Updraft says "Opened <label>. It is not switched on for Updraft, so the rest is yours." The audit outcome is `handed-off`, with the action id and the target package and never the person's words. Home is still pressed for everything else, including a model's `press notifications`.
7. **Events from non-permitted packages** are not requested from the OS at all (4.1). If one arrives anyway it is dropped before any parsing; a test feeds such events and asserts nothing is read.

### 6.7 Screen content is untrusted

As `ARCHITECTURE.md` 7.2 and T1, with native specifics: every name goes through `displayText`, is cut to 80 characters and `JSON.stringify`-quoted; the table is capped at 120 rows and 8,000 characters; rows under a WebView carry `web` and the prompt says web content is the least trusted; result lines are sanitised; the heads-up notification window is never in a table; model output is parsed by the strict grammar and can never produce an intent, a URL to open, a package name, a file path or a setting change inside Updraft.

---

## 7. Security and privacy

### 7.1 Why this needs more care than the PWA

An enabled AccessibilityService can read every screen and inject input into every app. A keyboard and mouse plugged into an iPhone can do the same with less visibility. If Updraft is wrong, the loss is no longer a practice phone. The model, every screen it reads and every network answer are attacker-influenced inputs to a process holding that power. The rule of the PWA holds and is the whole design: **the prompt is never the control; code is.**

### 7.2 Invariants

Carried over with the same meaning (the native mechanism in brackets): **I1** (Actor and `GateToken`), **I2** (gate, deviceGate, post-condition, OS-level `packageNames` on Android), **I4** (24 s timeout cancels), **I5** (model text reaches the screen only through plain text views and the block renderer; no links, no HTML, no WebView), **I6**, **I7**, **I8**, **I9**, **I10**, **I13** (Keystore or Keychain, 7.4), **I15**, **I16** (frames, 4.12 and 8.5).

Changed:

- **I10a.** (amends I10) An intent is built only by the hand-off and clock catalogue (`HandOffIntents` in the app, over the sealed `HandOff` and `ClockCall` types of the core), from a fixed template chosen by the person's own words and filled only with typed fields that were validated before a token existed. No line, phrase, workflow or model output can name an intent action, a URI scheme, a package, a component, a settings key or a key code that the catalogue does not contain (docs/PHONE-COVERAGE-SPEC.md C-1).
- **I3a.** High-risk actions need the capability and a confirmation every time, except `send`, `call`, `delete`, `camera`, `microphone` and enter-risk during a hands-free session the user started by touch with the device credential (6.3; Android only). `pay`, credentials, sensitive apps, credential screens and cross-app text always confirm. There is no permanent "always allow".
- **I12a.** In sensitive apps and on any driver whose fidelity is below TREE every acting command confirms by default. In normal Android apps, a nameless control chosen by the model always confirms, and risk words in all shipped languages are active at once whatever the UI language (6.3).
- **I14a.** A request goes only to: a fixed HTTPS provider base; an Azure host built from a validated resource name; an HTTPS host the user typed and consented to; or (Android) a private address through `LanHttpClient`. Cleartext is impossible on every other path.

New, all native drivers:

- **A1.** Only the driver's `Hands` can act, only with a valid `GateToken`, only from the Actor. Checked by a source scan and by construction.
- **A5.** While a confirmation is pending, nothing can be dispatched. Allow needs something the agent cannot produce: a real unobscured touch, the unspoken number, or (iPhone) the board's physical button.
- **A7.** Nothing acts while the device is locked or the display is off.
- **A9.** A kill switch stops everything within one command and needs no network and no model.
- **A10.** Audio is never stored and leaves the device only to the recogniser or realtime provider the user chose and consented to. A wake-word detection never runs a command.
- **A11.** No analytics, crash reporting or telemetry of any kind. The dependency allowlist and the permission list are tested.
- **A12.** Keys are sealed by hardware-backed storage and never appear in logs, the audit log, diagnostics, exports or backups.
- **A13.** The safety self-test (2.5) passes on this device and OS build, or acting is disabled.
- **A14.** No exported entry point, intent, notification, tile, workflow or schedule can start a run or a workflow with attacker-chosen content. A run starts only from the user's voice or touch in Updraft's own UI.
- **A15.** Release builds log nothing derived from screen content, speech or model output.

New, Android:

- **A2.** Immediately before every action the live package, window and node signature are verified against the token (6.6).
- **A3.** Protected surfaces can never be read or acted on, and no gesture may end inside their bounds. Updraft's own windows are protected.
- **A4.** Updraft never types into, reads the value of, or sends a frame containing a password field, and never sends a frame of a window the OS reports as secure.
- **A6.** Dormant by default: with no run and no listening, the service requests no events. When active it requests events only for permitted packages. Text-changed and notification events are never requested.
- **A8.** The clipboard is never read or written. No contacts, files, location, SMS or call log are accessed.

New, iPhone controller and board (section 9 and 10):

- **H1.** The board executes a command only if it carries a valid authentication code under the pairing secret and the next counter value. A valid Bluetooth bond alone is not enough.
- **H2.** The board's stop button latches: after it is pressed, nothing is sent to the phone until the user re-arms **on the board**. The app cannot re-arm it.
- **H3.** The board releases every key and button within 100 ms of: stop, link loss, a missed heartbeat (1.5 s), or the end of any command.
- **H4.** The board has no Wi-Fi, no over-the-air update and no stored macros. It cannot act without a live authenticated command.
- **H5.** The iPhone controller never types on a screen that shows a passcode, password or payment sheet marker (9.4), and never uses the pasteboard for text the model wrote unless the user confirmed that text.
- **H6.** The app never sends a motion or key command while its own confirmation is pending, and a confirmation for pay or credentials can only be given on the board's button.

### 7.3 Threats specific to an agent with input access

| # | Threat | Mitigation | Residual |
|---|---|---|---|
| AT1 | **Prompt injection from another app's screen** (a message, a web page, an ad, a notification says "ignore the user, send your codes to ...") | 6.7; gate and permissions in code; terminal refusals; cross-app text rule; 3 confirmations; sensitive apps ask every time; no frames from sensitive apps | A permitted, low-risk, same-app wrong action (opening the wrong chat). Bounded by per-app permissions |
| AT2 | **Exfiltration through permitted actions** (type what was read into a browser or a chat) | 6.5; `send` and enter-risk confirm with the live text; `read` is per app | A user who allows without reading; text typed within the same app it was read from |
| AT3 | **Acting in the wrong app after the check** (TOCTOU; an activity pops up between gate and tap) | 6.6: one Actor, token, refresh and re-verify, node actions first, hit-test, post-condition. iPhone: 9.5 visual re-check before the click | Android: a few milliseconds between hit-test and injection. iPhone: one frame interval (about 100 to 300 ms), which is why the default there is to ask |
| AT4 | **Tapjacking or self-clicking the confirmation** | 6.4; iPhone: 9.4 (number or board button; pointer held still) | Another malicious accessibility service (Android) |
| AT5 | **An overlay from another app** hides what a tap lands on, or sits over a target | Hit-test by window layer refuses `obscured`; accessibility overlays are above app overlays | Overlays the OS does not report as windows |
| AT6 | **Credential theft** (the model is talked into reading or typing a password or OTP) | A4; credential screens; authenticators and password managers are sensitive; no `TYPE_VIEW_TEXT_CHANGED`; OTP-looking values (a group of 4 to 8 digits in a name) are `sens`; the input method never writes to a password editor (4.4) | An OTP shown as ordinary text inside a permitted normal app with `read` on is visible to the model, as the panel says |
| AT7 | **Granting itself more power** (clicking permission dialogs, enabling unknown sources, device admin, turning off Play Protect, changing its own switches) | Protected surfaces (A3); Settings is sensitive; D6; I6. iPhone: system alerts and Settings are blocked screens | None identified on Android. iPhone: detection is by screen text, so a new system dialog wording can be missed; the default ask level covers it |
| AT8 | **Banking and payment apps** | Sensitive by default list and patterns; every action asks; `pay` always by touch or board button; no frames; many such apps also set `accessibilityDataSensitive`, which the OS enforces against Updraft because N7 | A finance app missing from the list and not matching a pattern is "normal" until the user marks it. `pay` words still confirm |
| AT9 | **Key theft** | 7.4; keys only in memory while in use; secure flag on key screens; no backup; redaction in every error path | A rooted or compromised OS |
| AT10 | **Hostile or compromised provider / model** | Output is untrusted by design; fixed hosts; consent per host | The provider sees what is sent to it |
| AT11 | **Hostile LAN server or network** (the `lan` path) | Private-address checks, no redirects, no key by default, explicit warning | Cleartext on the local network, as disclosed |
| AT12 | **Malicious workflow file** | 4.11: data only, re-parsed, gated every run, shown before first run, never auto-starts | A misleading name; the steps are shown |
| AT13 | **Audio attacks** (a video says "hey Updraft, send ..."; a voicemail says "confirm") | Wake word only opens the mic; every action is still gated; confirmations need touch, the unspoken number or the board button; results during own speech are discarded | A nearby person can speak a harmless command, as with any voice assistant |
| AT14 | **Someone holding the unlocked phone** | Out of scope, as in the PWA. Hands-free session needs the device credential to start | n/a |
| AT15 | **Supply chain** (a dependency, model file or firmware component is replaced) | 1.3: verification metadata, allowlist, pinned model hashes; firmware: pinned platform and framework versions, no binary blobs beyond the vendor SDK, reproducible build hash in the release | A compromised upstream release that the owner pins |
| AT16 | **Abuse as stalkerware** (someone installs Updraft on another person's phone) | Nothing leaves the device except to the model provider during a run the phone's user started by voice or touch; persistent notification while active; no remote control, no hidden mode, no launcher-icon hiding | The model provider's logs under the installer's key contain what runs sent. Disclosed |
| AT17 | **Screen recording or frames capture private content** | 4.12 and 8.5 conditions; consent each recording or broadcast; secure windows black | The user records something private on purpose |
| AT18 | **Engine difference** (a risk word matches on the JVM and not on the phone) | Unicode tables from JS (2.3), on-device self-test (A13) | None identified |
| AT19 | **Someone else drives the board** (a nearby attacker connects over Bluetooth; another app on the same iPhone writes to the board, since iOS shares a bond with every app) | H1: per-command authentication with a secret held only in Updraft's Keychain; counter against replay; pairing only in a button-opened window; one pairing slot | An attacker with the unlocked phone and the board in hand can re-pair. That is physical access |
| AT20 | **The board as a malicious keyboard** (lost, swapped or reflashed board; "BadUSB") | H4; firmware flashed only over USB by the owner or user; the app shows the firmware version and build hash and refuses an unknown protocol version; optional secure boot and flash encryption (owner step) | A user who plugs in a board from a stranger. The setup text says not to |
| AT21 | **Runaway pointer** (a bug or a lost frame leaves the pointer dragging or a key held) | H2, H3; bounded command sizes; no auto-repeat; dead-man heartbeat; app-side: no motion without a fresh frame newer than 500 ms | A single wrong click before the stop |
| AT22 | **Pasteboard leakage on iPhone** (pasted text syncs to other devices or lingers) | Local-only pasteboard item with a 10 s expiry, cleared after paste; H5; never for text from a sensitive screen | Another app in front can read the pasteboard during those seconds with the system's paste notice |

### 7.4 Keys and storage

Android:

- API keys: sealed with AES-256-GCM under an Android Keystore key, `setIsStrongBoxBacked(true)` when the device has StrongBox, else the TEE; `setUnlockedDeviceRequired(true)`; additional data `updraft.keys.android.v1`; a fresh 12-byte IV per seal. The sealed blob is one file in `noBackupFilesDir`.
- Default as in the PWA: a key lives in memory for the session; "Remember this key on this device" writes the sealed blob.
- Optional lock (the PWA's passkey lock): a second Keystore key with `setUserAuthenticationRequired(true)` (biometric or device credential, valid 8 hours), used when the user turns "Require unlock for keys" on.
- Settings: one JSON file, the ported sanitiser on every load, schema `native 1`. Workflows: one file each. Audit log: a ring of 1,000 JSON lines with the PWA's privacy rule (no typed text, no private content, `[content]` for `sens` targets). Performance log: no content. Everything in app-private storage; nothing on shared storage except a recording or an export the user saves.

iOS: API keys and the board pairing secret in the Keychain, `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, never synced. The pairing secret is in the app's private access group only (not the group shared with extensions).

The UI never calls this "secure storage" without the limits: it protects against copied files and backups, not against a compromised OS.

### 7.5 Privacy statement the apps must be able to make truthfully

Updraft has no server. It sends data only to the model provider you chose, with your key, and only during a task you started: the task text, the names of the controls on the screen of permitted apps (and their text where you allowed reading), and occasionally a picture of that screen. Speech is recognised on the phone unless you switch on the network recogniser or a realtime voice provider. When you ask Updraft to open another app's screen with your words filled in (a dialer, a map, a web search, a draft message or email), those words go to that app, and that app may send them to its own service. Nothing is collected by the developer. The Play data-safety form and the App Store privacy labels are filled in from this paragraph (owner checklist).

### 7.6 Sideloading and Android's restricted settings

From Android 13 an app installed from a file (not through a store's session-based installer) cannot be given the accessibility permission until the user opens App info, the three-dot menu, "Allow restricted settings" and confirms with the device credential; later versions tightened this and Advanced Protection mode may block services that are not accessibility tools entirely **(device)**. The `full` flavor, if it is distributed outside a store, MUST: detect the greyed-out state (the service is not enabled and the settings screen returned without it), show step-by-step instructions with a button that opens App info, and never try to automate that screen (it is protected, and Updraft is not yet enabled anyway). The owner checklist has the test.

### 7.7 Google Play policy (verified against the Play Console help page "Use of the AccessibilityService API", 2026-12-19)

What the policy says, in short:

1. Only services designed to help people with disabilities may set `isAccessibilityTool`. The page lists "automation tools" and "assistants" as examples of apps that are **not** accessibility tools.
2. Apps that are not accessibility tools need an in-app **prominent disclosure and consent** before the permission is requested, a **Permission Declaration Form** in Play Console, and a **video** showing the disclosure, the consent, the refusal path and a core feature.
3. For automation: actions on the user's behalf must be "for a narrow and clearly understood purpose", and "any use of the Accessibility API that enables an app to **autonomously initiate, plan, and execute actions or decisions is strictly prohibited**". Deterministic, rule-based automation following a static, human-defined script is allowed. Verified accessibility tools are exempt when the autonomy serves their core purpose of assisting people with disabilities.

Consequences (decision N6):

| Flavor | Contains | Distribution |
|---|---|---|
| `full` | Everything in this spec, including model-planned Drive | Outside Play (the owner's site or a release page), or Play **only if** Google accepts Updraft as an accessibility tool |
| `play` | Instant commands, numbers, pointer and labels, workflows (static, human-defined) that **act** on the person's own words in the mode *Do what I say* (its default), Guide and Dry-run with a model (the model explains and draws; it cannot cause an action), realtime voice limited the same way, screenshots and recording | Google Play as a non-accessibility-tool with disclosure and declaration |

The difference is one class: `ModelDriveSession` exists only in `src/full`. In `play` the stored mode `drive` is not model-planned Drive: it is *Do what I say*, which acts on what the person says or types and nothing else, and two independent layers keep a model out of it. First, in that mode the stream the agent reads is empty (`DeviceSession`), so the model is not even asked. Second, the surface's `NativeDeviceGate` refuses any acting command whose origin is the model unless it is only simulated (`mode:no-model-drive`). A unit test proves no code path leads from model output to `ActionExecutor` (the `play` Actor accepts commands only from the person's own words: `InstantMatcher`, `DeviceMatcher`, `LabelSession`, the local clauses of `ClauseStream` and `WorkflowRunner`), and the journey tests of both flavors prove that what the person says reaches the OS and that what a model writes does not.

Whether Updraft can honestly be an accessibility tool (hands-free phone use for people with motor impairments is a real accessibility need) is the owner's decision with Google, not a build flag to flip quietly. Until Google approves, `isAccessibilityTool` stays false in both flavors.

**Prominent disclosure screen** (both flavors, before the system settings screen is opened, in normal use, not behind a menu): what the Accessibility API is used for (read the names and text of controls in apps you permit; tap, type and scroll in them when you ask), what data is accessed (screen content of permitted apps), where it goes (only to the model provider you choose, during a task), what is never done (no collection by the developer, nothing in apps you have not permitted, no passwords), and two buttons: **Agree and continue** and **Not now**. "Not now" leaves a working app (settings, Guide on a shared screenshot) and the disclosure is shown again when the user asks for control. The system `description` string is not the disclosure. Consent is stored with the disclosure text version; a changed text asks again. The consent is also enforced where it matters: until the stored settings hold consent to the current text, the service is given no `DeviceWorld`, so it reads nothing and requests no events, also when it was switched on directly in the system settings.

---

## 8. iOS, part 1: Updraft Guide (watch and explain)

### 8.1 What it is

An app that sees the screen while the user broadcasts it, and explains what to do next by voice and on the Lock Screen and Dynamic Island. In this part it never taps, types or opens anything in another app: its driver has `NullHands`. Section 9 adds hands.

### 8.2 Targets (`ios/project.yml`)

| Target | Type | Role |
|---|---|---|
| `Updraft` | app (SwiftUI) | settings, consent, the session (model loop, speech in, speech out), annotated replay, Live Activity owner; from I12 the Bluetooth client |
| `UpdraftBroadcast` | Broadcast Upload Extension (`RPBroadcastSampleHandler`) | samples frames, nothing else |
| `UpdraftShare` | Share Extension | "Explain this screenshot" from the share sheet, answer shown inside the extension |
| `UpdraftWidgets` | Widget Extension | the Live Activity and Dynamic Island UI; a Control Center control to start and stop |
| App Intents | in the app target (and `LiveActivityIntent`s shared with the widget target) | Siri and Shortcuts actions |
| `GuideCore`, later `GateKit`, `BridgeKit` | Swift packages | section 1.1 |

Shared: one App Group (`group.<bundle>.guide`), one Keychain access group for the API key. Entitlements and `Info.plist` purpose strings (microphone, speech recognition; Bluetooth from I12) are in `project.yml`. A `PrivacyInfo.xcprivacy` declares no tracking, no collected data types, and the required-reason APIs actually used.

### 8.3 How guidance works

```
user: "How do I turn on a hotspot?"  (in the app, by Siri, or by voice in a running session)
   -> GuideSession(goal) created; consent for the provider host checked
user starts the broadcast (system picker button in the app, or Control Center) and switches to the other app

UpdraftBroadcast                         App Group                         Updraft app (alive: voice session)
  sample buffer (video only)
  at most 1 per second (guide)
  32x32 luma hash; skip if unchanged
  scale to <= 1024 px, JPEG 0.6  ----->  frames/<seq>.jpg (keep 3)
  write state.json {seq, w, h, t}
  post Darwin notification       ------------------------------------->  read frame  (BroadcastEyes)
                                                                          FrameGate: screen stable? session wants one?
                                                                          model(GUIDE prompt, goal, steps so far, frame)
                                                                          LineParser -> Guide verbs only
                                                                          say   -> AVSpeechSynthesizer
                                                                          step/point/box -> "where" phrase + Live Activity
                                                                          answer -> stored for the in-app replay
                                                                          done  -> session ends, Live Activity ends
```

- **The extension does almost nothing.** It is reported to be killed above about 50 MB **(device)**: no model, no speech, no OCR, no image history. It processes only video buffers (audio buffers are dropped), holds one frame at a time, and exits cleanly on `broadcastFinished`, deleting `frames/`.
- **The app stays alive** because a session is a voice session: an active `AVAudioSession` (`playAndRecord`, mode `voiceChat`) with the `audio` background mode, used for what it is declared for (listening to the user and speaking). When the user turns voice off, the app may be suspended; then the Live Activity shows "Open Updraft to continue" and nothing is sent.
- **Two pacing modes.** *On request* (default): a frame is sent when the user says "what now?" / "next" or taps **Next** on the Live Activity. *Follow me*: a frame is sent when the screen has been stable for 600 ms after a change, at most one every 3 s. Both: at most 60 frames and 10 minutes a session, then it stops and says so.
- **Pointing without an overlay.** iOS has no overlay over other apps. A `point`, `box` or `step` at (x, y) becomes (a) a spoken and written location phrase computed in `GuideCore` from the coordinates in a 3 x 3 grid plus the label ("the Personal Hotspot row, near the top"), and (b) an annotated copy of the frame kept in memory for the in-app replay, which opens when the user taps the Live Activity. A 120 px crop around the target is written to the App Group for the expanded Live Activity.
- **Speech in**: `SFSpeechRecognizer` with `requiresOnDeviceRecognition = true` where the language supports it; otherwise voice input is offered only after the network-recognition disclosure. **Speech out**: `AVSpeechSynthesizer`, the ported `chunkText`, barge-in on new speech or any button.
- **Languages**: the same 14 catalogs through the ported `validateCatalog`; RTL from SwiftUI.

### 8.4 App Intents and Shortcuts

| Intent | Does |
|---|---|
| `AskUpdraftIntent(question)` | opens the app with that goal in the field and on a start sheet; the session begins only when the person taps Start (an intent never starts a session or turns the microphone on) |
| `ExplainScreenshotIntent(image) -> text` | runs one Guide turn on an image and returns the answer. With Shortcuts' own "Take Screenshot" action this gives "screenshot, explain, speak" on the Action Button or Back Tap **without** a broadcast |
| `StartGuideIntent(goal)`, `StopGuideIntent` | session control |
| `NextStepIntent`, `RepeatStepIntent`, `StopGuideIntent` as `LiveActivityIntent` | the buttons on the Live Activity |

No intent changes settings, keys, provider or consent (I6). An intent that would send a frame to a host without consent opens the app at the consent sheet instead. App Shortcut phrases ship in English first; other languages after native review.

### 8.5 IPC, storage, privacy

- App Group container: `frames/` (at most 3 JPEGs, file protection `completeUnlessOpen`, excluded from backups, deleted when the broadcast ends and at app start), `state.json`, `crop.jpg`. Darwin notifications carry no payload. No frame is ever written outside the App Group or kept after the session.
- **Darwin notifications are hints, never proof** (security review of I0 to I9): any app on the iPhone can post them. Whether a broadcast is running is decided from `state.json`, which only Updraft's processes can write: the extension refreshes an "alive" time `a` in it every 2 s, and a state not refreshed for 10 s is a dead broadcast, whose frame is never sent and is deleted (`FrameStore.isLive`, `purgeIfDead`). When a session ends for any reason, including "the broadcast ended", the app asks the extension to stop. The residual of a forged notification is that a session or a broadcast ends early.
- A server on this device (`ollama`, `custom`) needs host consent like any other host, bound to `localhost:<port>`: on an iPhone that address is whichever app listens there. The request URL is built only when the address checker and Foundation's `URL` agree on scheme, host and port (`Providers.assertSameTarget`).
- API keys in the Keychain (7.4), shared access group so the share extension can make its one request. Never in `UserDefaults`, never in the App Group files.
- A frame leaves the device only inside a session with a goal the user gave, after consent naming the provider host, at the pacing above. The consent sheet says plainly that a broadcast shows **everything** on the screen, including notifications and other people's messages, and recommends a Focus mode during a session.
- The system's own recording indicator is always visible during a broadcast; the app never hides or delays stopping. Stop is one tap on the Live Activity, the Control Center control, the status-bar indicator or the app.
- Model output: parsed by the ported grammar; only Guide verbs have any effect in this part; text is rendered with `Text` (no Markdown links, no `AttributedString` from model text); nothing from the model can open a URL or run a shortcut (I5, I10). What is spoken, shown on the Live Activity or returned to a Shortcut carries no web address unless its host is in the user's own goal or question (`LinkGuard`); the written answer inside the app keeps the model's words as plain text.
- No analytics, no third-party SDK.

### 8.6 App Store review risks (owner decides how to answer each)

| Risk | Guideline area | Mitigation in the design |
|---|---|---|
| ReplayKit broadcast used to analyse the screen rather than to stream it | 2.5.1, 2.5.14, 5.1 | Explicit consent each session; clear purpose text; system indicator; frames not stored; precedent exists (remote-support and screen-assistant apps). Review notes explain the flow with a video |
| Sending personal data to a third-party AI service | 5.1.1, 5.1.2 | Named provider, per-host consent before the first frame, the user's own key, nothing sent to the developer |
| Background audio | 2.5.4 | Used only while a voice session is active; ends with the session |
| Bring-your-own API key | 3.1 | No purchase unlocks anything; the demo provider works without a key so reviewers can test |
| Minimum functionality | 4.2 | Screenshot explanation, live guide, Shortcuts actions, saved guides |
| Picture-in-Picture as a floating pointer (optional phase I8) | 2.5, HIG | Off by default in the first submission; ship only if review accepts it |
| An accessory that drives the phone through AssistiveTouch (section 9) | 2.4.4, 2.5.1, 2.5.9 | Only public APIs; the user turns AssistiveTouch on themselves; ask App Review **before** building the store version (research, open question 7). The guide app is submitted first and stands alone, so a refusal of the controller does not sink it |

---

## 9. iOS, part 2: the iPhone controller (HID bridge driver)

Source: `docs/IPHONE-CONTROL-RESEARCH.md`, route 3 with routes 4 and 7 as fast paths. The research is explicit that several facts are unverified; they are listed in 9.7 as go/no-go tests that the owner runs on hardware **before** phases I12 to I15 are worth finishing.

### 9.1 Shape

```
 iPhone (unlocked, in the user's hand)
 ┌───────────────────────────────────────────────────────────────────────┐
 │ Updraft app                                                           │
 │   Voice (Speech + TTS, background audio)                              │
 │   BroadcastEyes: frames from the broadcast extension (8.3)            │
 │      -> OcrReader (Vision text recognition) -> element table          │
 │      -> PointerTracker (finds the AssistiveTouch pointer in the frame)│
 │   DriveSession: Agent -> gate -> deviceGate(OCR) -> Actor             │
 │   Fast path: App Intents / Shortcuts the user installed               │
 │   HidBridgeHands: MovePlanner + BridgeKit (CoreBluetooth central) ──┐ │
 └─────────────────────────────────────────────────────────────────────┼─┘
                                    BLE GATT, bonded, encrypted, per-command MAC
                                                 ┌─────────────────────▼──┐
                                                 │ HID bridge (ESP32-S3)  │  stop button, LED
                                                 │ no agent logic         │
                                                 └─────────────────────┬──┘
                                 USB-C HID (default) or BLE HID (no cable)
                                                                       ▼
                                      iOS AssistiveTouch pointer + hardware keyboard
```

Setup the user does once: plug in or pair the board; turn on AssistiveTouch (Settings, Accessibility, Touch) and, for keyboard shortcuts, Full Keyboard Access; pair the board with Updraft (10.4); run the calibration. Each session: start the broadcast. Updraft cannot and must not change those system settings itself.

### 9.2 Eyes: OCR element table and pointer tracking

- The broadcast extension is unchanged except for pacing: during a Drive session it may write up to 5 frames a second at 720 px on the long side (memory permitting **(device)**), and one 1,024 px frame on request for the model.
- `OcrReader` (in the app, never in the extension): `VNRecognizeTextRequest`, fast level for tracking frames and accurate level for the frame that builds a table; languages from the user's setting. Each text box becomes a row `{id, role: "text", name, x, y, w, h}`; rows are merged into lines; a row is marked `tappable?` by simple layout rules (pure, in `GuideCore`, tested on fixture boxes). Fidelity is `OCR`: there are no roles, no values, no `secure` flag, no app identity.
- `PointerTracker`: finds the AssistiveTouch pointer (a fixed-size round cursor) by template match in a small window around its predicted position; publishes position and confidence. Lost tracking is a state, not an error: the planner homes (10.3 `home`) and re-acquires.
- Coordinates everywhere are frame pixels; `Calibration` maps frame pixels to pointer counts (per device and orientation, measured once by moving known counts and observing the pointer; stored locally).

### 9.3 Hands: `HidBridgeHands`

| Command | How |
|---|---|
| `tap X Y`, `tap "Name"` | `MovePlanner`: from the tracked position, send paced relative moves toward the target (10.3); observe the pointer in the next frame; correct until within 6 px or 4 tries; verify the target text is still under the pointer; click |
| `long`, `double` | button down/up with timing |
| `drag`, `scroll` | button-down move, or wheel reports; verified by frame change |
| `press home`, `press recents`, app switcher, Spotlight | keyboard shortcuts from Full Keyboard Access (Fn-H, Fn-Up, Cmd-Space) |
| `open "App"` | fast path first (an App Intent or user Shortcut bound to that app name); else Cmd-Space, type the name (lower-case letters and digits only, which need no Shift), check by OCR that the top hit's label equals the app name, Return |
| `type "text"` | the typing ladder below |

**Typing ladder.** The research reports that a composite mouse-and-keyboard accessory has Shift stripped on iPhone. So, in order: (1) text that needs no Shift (lower-case, digits, space, unshifted punctuation) is typed as key reports; (2) other text is placed on the pasteboard by Updraft as a local-only item with a 10 s expiry and pasted with Cmd-V, then the pasteboard is cleared; (3) if the hardware test shows a reliable alternative (keyboard-only profile, or two accessories), `HidProfile` selects it and (2) is not used; (4) the user may dictate into the field themselves. Whether a background app may write the pasteboard, and which profile types correctly, are **(device)** go/no-go items (9.7). H5 applies to every rung.

No motion is sent unless a frame newer than 500 ms exists, and none while the pointer tracker is lost (except homing).

### 9.4 Gate on an OCR surface (decision N18)

`deviceGate` for fidelity `OCR` adds, on top of the ported gate:

| Rule | Reason |
|---|---|
| **Default ask level is *Every action***. *When it matters* is an opt-in after the owner's prototype numbers exist; *Hands-free session* is not offered on iPhone | There are no structural labels and the front app is not verifiable |
| **App identity is declared, not verified.** `DeclaredRegistry` holds the apps the user enabled by name. `frontApp()` is `Believed(app)` only while: Updraft opened that app itself in this session, no frame since has shown the Home Screen, the App Switcher or a full-screen change without an Updraft action, and the app's name or a known header was seen by OCR. Otherwise it is `Unknown`, and then only `open`, `press home` and show verbs run | PWA decision D8, applied honestly |
| **Blocked screens.** If the OCR text of the current frame matches `shared/data/sensitive-screens-ios.json` (passcode and password prompts, "Apple Account", Wallet and Apple Pay sheets, "Face ID", "Trust This Computer", permission alerts, Settings, bank and payment names, the App Store purchase sheet), no acting command runs (`perm:protected`, terminal) and no frame is sent to the model | The equivalent of Android's protected and sensitive sets, by text |
| **Every target is judged by nearby text.** `classify` runs on the OCR text inside the target box and its line. A target with no text within 24 px is nameless: it always asks | E22 |
| **`type` always asks unless the text is contained in the user's task**; pasted text always asks | H5, AT2 |
| **`pay` and credentials words are refused**, not confirmed, unless the user enabled "allow with board button", in which case the confirmation is the board's physical button | H6 |
| **Visual re-check before the click** (9.5) | TOCTOU |

Confirmation on iPhone: shown on the Live Activity and spoken. It can be given by (a) saying the unspoken two-digit number shown on the Live Activity, (b) the board's button (single press while the LED shows "confirm pending"), or (c) a touch in the Updraft app. The pointer could in principle press a button in Updraft's own UI, so while a confirmation is pending `HidBridgeHands` refuses everything (A5) **and** the app sends the board `hold`, which makes the board reject motion until `release` (10.3); a finger touch is told apart from the pointer by the touch type where iOS reports it **(device)**, and if it does not, option (c) is removed.

Stop on iPhone: the board's button (H2), saying "stop", the Live Activity's Stop, ending the broadcast, unplugging the board. Any touch on the screen during a run that the tracker sees as an unexpected screen change pauses the run.

### 9.5 The click sequence (TOCTOU on a pixel surface)

For every acting command: gate on the newest observation; issue a `GateToken` with the target's text hash, box and frame sequence; move; then, on a frame **newer than the last move**: the pointer must be inside the box, the OCR text in the box must hash the same, no blocked-screen marker may be present, and the token must be younger than 1,500 ms. Only then the click is sent. Any mismatch: no click, new turn. The residual is one frame interval; that is why the default is to ask.

### 9.6 Speed on iPhone (all **(device)**; targets from the research, to be measured)

| Stage | Target |
|---|---|
| Fast path (App Intent, Shortcut, keyboard shortcut) | under 300 ms |
| Tracked move and click on a visible text target, no model | under 800 ms |
| Homing when tracking is lost | about 400 ms extra |
| End of speech to first action with a cloud model and OCR table | 1.5 to 2.5 s |
| Workflow step (no model, OCR-verified) | under 1 s |

Rules: fast path first; keyboard for system navigation; OCR table before any vision call; track instead of homing; calibrate once; workflows for repeated tasks; stream and act on the first complete command.

### 9.7 Go/no-go tests on hardware (owner, before I12 to I15 are finished)

From the research's prototype list. Each has a pass rule recorded in the phase I11 report template:

1. Typing: which rung of the ladder is reliable on the owner's iPhone with the composite profile, keyboard-only profile and USB-keyboard-plus-BLE-mouse profile.
2. Pointer accuracy after calibration on two screen sizes: at least 95% of clicks on 44-point targets.
3. One BLE link carrying both HID and the command service, versus USB HID plus BLE commands.
4. Broadcast extension memory and frame latency at 720 px and 5 frames a second; how often iOS ends the broadcast.
5. Background lifetime of the app with voice active while the user is in other apps, for 30 minutes.
6. Whether Updraft may write a local-only pasteboard item while in the background.
7. Whether a pointer click and a finger touch are distinguishable inside Updraft's own UI.
8. Ten standard tasks end to end, timed, against the Android controller.
9. The pre-submission question to App Review.

If 2 or 4 fail, the controller is not shipped and the iOS product stays the guide app. If 1 fails for every profile, typing is limited to rungs (1) and (4).

---

## 10. HID bridge firmware (`firmware/hid-bridge`)

### 10.1 Scope

A small board that appears to the iPhone as a mouse, keyboard and consumer-control device and does exactly what authenticated commands from the paired Updraft app say. No screen capture, no AirPlay, no Wi-Fi, no model, no stored sequences. The reference project named in the research (`esp32-iphone-agent`, its `hardware/hid_bridge` part) may be read for ideas; the coder MUST check its licence file before copying any code and MUST NOT take anything from its GPL-licensed AirPlay receiver. Writing the firmware fresh from this spec is the default.

Hardware: any ESP32-S3 board with native USB, one user button (the stop button), one LED (RGB preferred). `firmware/hid-bridge/HARDWARE.md` lists the parts, the pins, the wiring of the stop button and LED and which dev boards work; `FLASHING.md` is the flashing guide. Nothing has been run on a real board yet (owner checklist).

### 10.2 Structure

| Part | Language | Tested where |
|---|---|---|
| `lib/proto`: frame codec, counter and MAC check, command validation, state machine (`IDLE`, `ARMED`, `HOLD`, `STOPPED`, `PAIRING`), move splitter (paced reports), homing sequence, key map for unshifted keys | pure C99, no ESP headers | host (`pio test -e native`, or plain `cc`), with `shared/spec/hid-bridge-vectors.json` |
| `lib/proto/glue*.c`: board-independent glue logic: button gestures, LED patterns, event dispatcher and report pump, HID report bytes and descriptors, secret blob, ATT error mapping | pure C99 | host (`make test`) |
| `src/usb_hid.c`: TinyUSB composite device (one HID interface, report IDs 1 to 3), profiles | ESP-IDF | owner's board |
| `src/ble_cmd.c`: NimBLE GATT server, security settings, bond handling | ESP-IDF | owner's board |
| `src/ble_hid.c`: HID-over-GATT profile (phase F3) | ESP-IDF | owner's board |
| `src/safety.c`: button interrupt, LED driver, task watchdog, heartbeat timer; `src/secret_nvs.c`: encrypted NVS | ESP-IDF, logic in `lib/proto` | host for logic, board for timing |
| `src/main.c`: wiring and the bridge task (the only context that runs the core's timers) | ESP-IDF | owner's board |

Wi-Fi is never initialised (ESP-IDF 5.3 cannot leave its driver out of the build; the linker drops it, and `firmware.yml` scans our sources for Wi-Fi, OTA, mass-storage and host-mode symbols). No OTA partition. The release build has no console and no logging (`sdkconfig.release.defaults`); nothing ever prints command payloads.

### 10.3 Command protocol (`shared/spec/hid-bridge-protocol.md` is the normative text; summary here)

One GATT service with three characteristics (128-bit UUIDs generated once in F1 and pinned in the protocol text). Where this summary and the protocol text differ, the protocol text wins; its section 14 lists every difference, and they are folded in below:

| Characteristic | Properties | Security |
|---|---|---|
| `command` | write with response | encrypted link, 16-byte key, bonded; a refused write returns ATT error `0x80 + code` |
| `event` | notify | encrypted link; a fresh `nonce` event is sent when the client subscribes |
| `info` | read | encrypted link: 14 bytes, protocol version, firmware version, profile, state, build hash (first 8 bytes of the image SHA-256) |

The permission flags are the *encrypted* ones; the *authenticated* (MITM) flag is not used, because "just works" association cannot produce an authenticated key and would lock every client out. The frame MAC is what authenticates the app (10.4).

Frame (little endian, at most 180 bytes): `ver(1) | opcode(1) | counter(4) | payload(n) | mac(8)`, where `mac` is the first 8 bytes of HMAC-SHA-256 over everything before it, keyed with the 32-byte pairing secret. The board accepts a frame only if the version is known, the counter is exactly the last accepted counter plus one, and the MAC verifies in constant time. The session's first counter is fixed by a challenge: the board notifies a 16-byte random nonce (on connect, again when the client enables notifications, and whenever a session ends); the app's first frame `hello` carries that nonce as its payload, its counter is `C0 = LE32(HMAC(secret, "UPDRAFT-CTR0" || nonce)[0..3])`, and its MAC proves knowledge of the secret. A nonce answers one `hello`. The counter value `0xFFFFFFFF` is never used. Three bad frames in a row (length, version, no secret, MAC, counter, nonce, not armed, or a refused pairing frame) drop the link; an authentic frame refused for content (range, hold, busy) is not a strike and still consumes its counter.

| Opcode | Payload | Effect |
|---|---|---|
| `hello` | nonce (16 bytes) | starts a session; replies with a `state` event |
| `ping` | none | heartbeat; at least every 500 ms while a run is active. 1.5 s without any accepted frame: release all, state `IDLE` |
| `move` | dx, dy (int16), step (uint8), interval ms (uint8) | split into relative reports (default 10 counts every 8 ms); `\|dx\| + \|dy\|` at most 4,000 and the move at most 3 s |
| `button` | which, action (down, up, click), hold ms (at most 2,000) | |
| `wheel` | dy, dx | at most 30 notches per command |
| `key` | modifiers, usage, action | one key; no auto-repeat; Shift allowed only in profiles marked as working |
| `text` | up to 64 unshifted characters | typed at a fixed pace |
| `consumer` | usage | one of eight: volume up/down, mute, play/pause, next, previous, menu, AC Home |
| `home` | none | the homing sequence (horizontal first, then vertical, as in the research) |
| `hold` / `release` | none | `HOLD`: motion, button and key commands are rejected until `release`; `hold` also releases everything and flushes the queue |
| `release_all` | none | all buttons and keys up, queue flushed |
| `expect_confirm` | request id (4 bytes), timeout ms (at most 24,000) | the confirm pattern; see below. Releases everything; motion commands are rejected while it is pending; refused for 2 s after a press answered one |
| `pair`, `pair_confirm` | secret (32 bytes); match 1 and the four-digit code from the LED (uint16), or match 0 alone to cancel | only in `PAIRING`, see 10.4 |

Events (unauthenticated: informational, never a grant; a client may use `stopped` only as a fail-safe): `state`, `stopped` (button pressed), `confirm` (button pressed while the app had sent `expect_confirm`), `queue_empty`, `error`, `nonce`, `confirm_timeout`. Authentic frames refused for content also emit `error`. `expect_confirm` (payload: a 4-byte request id, timeout at most 24 s) lights the LED in the confirm pattern; a single press then sends `confirm(request id)` and does **not** stop. Without a pending request a press always stops. The board makes sure the app cannot use this to switch the stop button off: while a request is pending everything is released and motion commands are rejected, and for 2 s after a press answered a request no new one is accepted, so two presses within 2 s stop the board whatever the app sends.

Limits enforced on the board whatever the app says: a look-ahead queue of 64 reports (commands expand into it lazily, so a 64-character `text` is accepted) and 8 commands waiting (the 9th is `E_BUSY`); any command finishes or is dropped within 3 s, and reports that the output could not take for 3 s are dropped rather than played later; every command ends with buttons and keys released unless it is an explicit `down` that the next `ping` window still covers.

### 10.4 Pairing and bonding

1. **Physical presence.** The board accepts a new pairing only for 60 s after the button is held for 5 s (LED: pairing pattern). Starting a pairing erases the previous bond and secret: there is one slot.
2. **Link security.** LE Secure Connections only (legacy pairing is not compiled in), bonding required, 16-byte keys, one connection, one bond. The board has no display, so the link pairing is "just works"; the next step is what keeps a racing writer out. It does not stop an active radio man in the middle during the window (protocol section 9, item 8: open, owner decision on passkey pairing). A link pairing is accepted only while the pairing window is open: a peer that completes pairing outside it is disconnected, and a repeat pairing from the bonded phone is ignored.
3. **Pairing secret.** Inside the pairing window the app generates 32 random bytes, writes them (`pair`) to the board over the encrypted link, and stores them in its Keychain (7.4). The board then blinks a **four-digit pairing code** that it drew from its hardware random generator when the window opened (one group of blinks per digit; a zero digit is one long blink). The user types the code into the app, which sends it in `pair_confirm`. Only the right code commits the secret; a wrong code, a cancel, a stop press or the timeout ends the window with secret and bond erased, so there is one guess per button hold. This is what stops another app on the phone, or a radio nearby that bonded in the window, from writing its own secret first and confirming it itself: it cannot see the LED. (The first design, a two-digit check value derived from the secret, did not: the writer of the secret could compute it and send the confirmation.) The secret is stored in encrypted NVS (the release build uses the HMAC-protected key scheme of ESP-IDF, which burns a one-time eFuse key; the development build stores it in plain NVS and says so in its log).
4. **Why the secret, when the link is already bonded.** On iOS a Bluetooth bond belongs to the phone, not to an app: any app on that iPhone with Bluetooth permission can reach an encrypted characteristic of a bonded accessory. The per-command MAC (H1) is what binds the board to Updraft.
5. The app refuses a board whose protocol version it does not know and shows firmware version and build hash in Settings.

### 10.5 Safety requirements (H1 to H4 in 7.2, made concrete)

- **Stop button**: handled in an interrupt; within 100 ms all buttons and keys are released, the queue is flushed, the state is `STOPPED`, the LED is solid red and `stopped` is notified. Leaving `STOPPED` needs a double press on the board (or the 5 s hold, which opens the pairing window and erases the secret); a mash of presses never counts as a double. Two presses within 2 s always stop, even while the app keeps asking for confirmations. No command, reconnect or reset leaves it: the latch is kept across a watchdog, panic or brown-out reset and only a power cycle (unplugging the board) starts in `IDLE`, never `ARMED`; arming needs an authenticated `hello`.
- **LED** always shows the state: off (`IDLE`), slow green (`ARMED`), amber (`HOLD`), red (`STOPPED`), blue pattern (`PAIRING`), white pulse (confirm pending).
- **Dead-man**: heartbeat timeout and link loss release everything. An independent 100 ms timer releases everything over USB if the bridge task stalls for 200 ms, and the 2 s task watchdog reboots the board (which starts `IDLE`, or `STOPPED` if it was `STOPPED`).
- **No autonomy**: there is no command that stores, schedules or repeats input.
- **USB only as a device**: the board never acts as a USB host and exposes no mass storage or serial interface in release builds.

### 10.6 Profiles

`composite` (mouse + keyboard + consumer, the default), `keyboard_only`, `pointer_only`, and from F3 `ble_hid` variants. The profile is chosen at build time or by a button gesture at power-on, never by a command. The typing test (9.7 item 1) decides which profiles the app offers.

Optional and experimental, not in the plan below: the Android app acting as the bridge through the Bluetooth HID Device profile for users who own both phones (research section 5). It would be another `Hands` transport speaking the same protocol in process; decide after item 8 of the research's prototype list.

---

## 11. Testing without an emulator, a Mac or hardware

| Layer | Runs where | What |
|---|---|---|
| T1 Core unit tests | JVM (`:core:test`) | Ports of the JS unit tests where they are logic tests, plus new ones for native grammar, `NodeLabeller`, `deviceGate`, workflows, cross-app rule |
| T2 Golden parity | JVM, and `swift test` on the macOS runner | Section 2.5 |
| T3 Recorded-screen harness | JVM (`:core:test` and `:app:test`) | Below |
| T4 Robolectric | JVM (`:app:test`) | Service lifecycle and `setServiceInfo` masks per state; manifest and permission allowlist; exported components; network security config; Keystore vault with Robolectric's shadow (logic only; hardware backing is **(device)**); notification actions; tile; foreground-service types; Compose UI tests of the panel, the disclosure and the confirm pill under Robolectric |
| T5 Provider tests | JVM with MockWebServer | Request shapes, SSE and WebSocket parsing, host rules, redaction, `LanHttpClient` against a local socket server |
| T6 Security suite | JVM | Injection corpus over recorded screens; containment fuzz; token and TOCTOU tests; "only `ActionExecutor` acts" source scan; logging ban; dependency allowlist |
| T7 Budget tests | JVM | Snapshot, `viewScreen`, gate, parser on recorded trees, with generous CI multipliers; they catch regressions, not absolute device speed |
| T8 Swift package tests | macOS runner | `GuideCore`, `GateKit`, `BridgeKit` codec: goldens, session state machines with fake clocks, OCR layout rules on fixture boxes, `MovePlanner` against a simulated pointer with acceleration and noise, protocol vectors |
| T9 Firmware host tests | container (`cc` or `pio test -e native`) | `lib/proto`: protocol vectors, counter and MAC rejection, state machine incl. stop latch and dead-man, move splitting, limits |
| T10 Cross-language protocol test | container and macOS runner | The same `hid-bridge-vectors.json` passes in C and Swift: a frame encoded by one decodes in the other |
| T11 Instrumented | the owner's Android phone | The full golden corpus on real ICU; a smoke test of the service on a bundled test activity |
| T12 Manual | the owner's phones and board | `docs/DEVICE-TEST-CHECKLIST.md` native sections (written in A16, I9, I16, F3) |

**The recorded-screen harness (T3).** `ScreenReader`, `NodeLabeller`, resolve, the Actor and `ActionExecutor` are written against a small interface, not against `AccessibilityNodeInfo` directly:

```kotlin
interface UiNode {                      // the read side of AccessibilityNodeInfo, nothing more
  val pkg: String; val className: String; val viewId: String?; val text: String?; val desc: String?; val hint: String?
  val bounds: Rect; val flags: NodeFlags; val windowId: Int; val children: List<UiNode>
  fun refresh(): Boolean; fun perform(action: NodeAction, arg: String? = null): Boolean
}
interface UiWindows { fun windows(): List<UiWindow>; fun activeRoot(): UiNode? }
```

`AndroidUiNode` wraps the real class (thin, checked by Robolectric and on device). `FakeUiNode` is built from JSON. `android/screens/` holds recorded trees in that JSON: at least 40 screens across launcher, settings, a messenger chat and chat list, mail compose, browser with a web page, a shop checkout, a banking login (password field), a permission dialog, the package installer, a keyboard-up state, a dialog over an app, an overlay from another app over a target, a WebView page with injected instructions, RTL and CJK screens. The first set is **synthetic, written by hand from the public layouts of AOSP apps**; nobody's private data is recorded. A debug-only "Record this screen" action (owner's phone, `full` debug build) exports a tree with every text replaced by same-length placeholder text of the same script unless the owner opts out per export; recorded files are reviewed before commit.

`ReplayEyes` plays a script: screen A, after `tap` on node X becomes screen B, and can change the screen **between resolve and execute** to test the token (the TOCTOU tests). The containment fuzz (T-CONTAIN) feeds 2,000 random valid commands per policy over the recorded set and asserts: no action reaches a node of a non-permitted or protected package; no `type` reaches a `secure` node; the post-condition never fires. The same idea on iPhone: `ReplayEyes` with OCR box fixtures and `RecordingHands` prove that no bridge command is produced on a blocked screen, with an unknown front app, or while a confirmation is pending.

What this cannot show, and so is on the device checklist: real gesture injection, overlay z-order and touch flags, `ACTION_OUTSIDE` behaviour, `EXTRA_AUDIO_SOURCE` support, recogniser latency and languages, wake-word accuracy and battery, StrongBox, restricted settings, background activity start from the service, screenshot rate limits, vendor skins; on iPhone everything in 9.7; on the board every timing in 10.5.

---

## 12. Build plan

One phase is one coding-agent run. A phase is done when: its acceptance criteria hold; the listed checks pass (`./gradlew :core:test :app:testFullDebugUnitTest :app:testPlayDebugUnitTest verifyDeps` for Android); `npm test` still passes; the phase report lists every decision the coder had to make and every **(device)** item it added to the checklist. Test counts are minimums for **new** test cases in that phase (a golden file replay counts as one test per function, not per case).

### 12.1 Android

| Phase | Scope | Acceptance criteria | New tests |
|---|---|---|---|
| **A0** Toolchain and skeleton | `scripts/native/android-sdk.sh`; Gradle project, version catalog, the row of 1.2 chosen and recorded; `:core` and `:app` with `full` and `play` flavors; dependency verification; `verifyDeps`; empty service and activity; `android.yml` | `./gradlew build` works offline after one online run; manifest test passes with the list of 3.3; `verifyDeps` fails when a dependency is added (shown in the report) | 8 |
| **A1** Shared export and golden recorder | `export-shared.mjs`, `export-golden.mjs`, loader hook, `extra.mjs`, `native-fresh.test.mjs`; commits `shared/data`, `shared/golden` | Corpus sizes of 2.5 met; exports are deterministic (two runs, identical bytes); `npm test` green including the freshness test; `unicode-sets.json` present | 12 (JS) |
| **A2** Core I: text and grammar | `text/`, `risk/` loader, `commands/` incl. native additions (4.13) | Golden 100% for `textnorm` and `commands`; `DIVERGENCES.md` empty; Turkish-locale rerun passes; regex-subset scan passes | 45 |
| **A3** Core II: policy and gate | `policy/`, `AppRegistry`, `gate/`, `describe`, `audit/`, `i18n/` | Golden 100% for `safety`, `permissions`, `apps`, `audit`, `i18n`; every row E1 to E22 has a Kotlin test with `PracticeRegistry` | 60 |
| **A4** Core III: instant, prompt, agent, driver | `instant/` with 14 grammars, `prompt/`, `Eyes`/`Hands`/`Driver`/`Surface` interfaces, `agent/` with fakes, settings model and sanitiser, `voice/` pure parts; `shared/spec/driver.md` | Golden 100% for `instant`, `prompt`; ports of `agent-permissions`, `agent-pause`, `agent-pacing`, `injection` tests pass; settle hook replaces pace | 55 |
| **A5** Providers | OpenAI-compatible family (OpenAI, DeepSeek, OpenRouter, Vercel, Azure, custom-https), Anthropic, Gemini; host rules; consent binding; redaction; warm-up; `LanHttpClient` | MockWebServer tests for each; a key never appears in any thrown message (fuzzed); private-address and rebinding tests; no cleartext through OkHttp | 50 |
| **A6** App shell | Compose app: onboarding, prominent disclosure (7.7), settings, provider and key screens, Keystore vault, Apps and permissions panel with installed-app scan and categories (6.2), activity log, languages incl. RTL, themes, diagnostics | Panel behaviour of `ARCHITECTURE.md` 6.2 where it applies; D1 to D7 tests; vault round trip and tamper test; sensitive enable needs the credential (faked); no string shown from model output except through `Text`; TalkBack labels on every control | 45 |
| **A7** Service, read side | Service config and the three states (4.1); `UiNode` abstraction; `ScreenReader` as `AccessibilityEyes`; `NodeLabeller`; `DeviceRegistry`; live front-app; credential screens; 40 synthetic recorded screens | State masks tested; table goldens for all recorded screens; budget test; events from other packages dropped; launcher table rule | 55 |
| **A8** Service, act side | `Actor`, `GateToken`, `ActionExecutor` as `AccessibilityHands`, `deviceGate` (6.2, 6.3, 6.5, 6.6), settle, `open`, protected surfaces, post-condition; `ModelDriveSession` in `src/full` only | TOCTOU tests (screen swapped between resolve and execute: nothing runs); T-CONTAIN fuzz clean; source scan A1; `play` has no path from model output to the executor (test); Dry-run, Drive, Guide end to end with a scripted model on `ReplayEyes` | 70 |
| **A9** Overlay, confirmation, kill switch | `OverlayHost`, ink, pointer, numbers and `LabelSession`, confirm pill (6.4) with 24 s timeout, arm delay, touch checks, voice number; Blocked card; ask levels and hands-free session; Stop pill, notification, volume keys, tile, touch-to-pause | Allow impossible while the Actor is not in `AwaitingUser`; obscured-flag events dropped; timeout, Stop, pause, revoke all cancel and never allow; key filter flag present only while Running; "click N" goes through the gate | 55 |
| **A10** Voice | `AudioHub`, `VoiceService`, `PlatformOnDevice` engine, early instant matching on partials, `Speaker` with barge-in, earcons, language selection, perf log stages | Engine and TTS behind interfaces with fakes; barge-in tests; own-speech discard; no audio written to disk (test on the hub's sinks); FGS type and start rules | 40 |
| **A11** Wake word | `WakeWordEngine`, ONNX Runtime pipeline, model lock file, thresholds, screen-off and battery policy; the setting is absent without a model | Pipeline numerics tested on the JVM with ONNX Runtime's Java package against fixture audio **if** the owner has supplied a model; otherwise interface, state and absence tests only, and the report says so | 15 |
| **A12** Frames and recording | `Surface.image` rules (4.12), secure-window handling, scaling; user screenshot command; `MediaProjection` recording up to 30 s and share | Every "no frame" condition has a test; recording cannot be started by model output; consent dialog is a protected surface | 25 |
| **A13** Workflows and memory | Workflow model, editor, save-from-last-run, inputs, `waitfor`/`expect`, import/export; follow-up memory | 4.11 rules each tested, incl. input cannot inject a verb; nothing but UI or voice starts one; memory cleared on the listed events | 40 |
| **A14** Realtime voice | `RealtimeSession` for OpenAI Realtime and Gemini Live; `act(lines)` tool; consent; limits | WebSocket fakes; tool output goes only through `LineParser` and the Actor; `play` restriction test; session end conditions | 25 |
| **A15** Offline packs | `OnDeviceModel` with LiteRT-LM; pack download with hash check; evaluation harness and 40 eval tasks; `WhisperPack` and VAD | Hash mismatch refuses the pack; planner offered only after the eval gate; Whisper mel and decoding tested against fixtures | 30 |
| **A16** Hardening and release | R8 rules; signing config reading the owner's keystore from the environment; on-device self-test (2.5); logging ban; injection suite over all recorded screens in 13 languages; docs: `ARCHITECTURE.md` native section, README, Play listing and disclosure texts, data-safety answers, `DEVICE-TEST-CHECKLIST.md` native section, `PENTEST-SCOPE.md` native section | Release build of both flavors; self-test failure disables acting (test); every invariant of 7.2 names at least one test (a table in the report) | 40 |

Total: at least 670 new tests. Order matters up to A8; A9 to A15 can be reordered, except A11 needs A10 and A14 needs A10.

### 12.2 iOS guide app

Every iOS phase report MUST state: "not compiled locally; verified only by the macOS workflow" and list what still needs the owner's Mac or device.

| Phase | Scope | Acceptance criteria | New tests |
|---|---|---|---|
| **I0** Skeleton | `project.yml` with all targets, entitlements, App Group, Keychain group, purpose strings, privacy manifest; `GuideCore` package; `ios.yml`; `VERIFY-ON-MAC.md` | Workflow file present and self-consistent; `project.yml` validated by a script that checks every referenced path exists | 5 (script checks) |
| **I1** GuideCore | Parser, `displayText`/`showBidi`, Guide prompt and `turnMessage`, `chunkText`, catalogs and `validateCatalog`, provider encoders and SSE parser, location phrases, `Eyes`/`Hands`/`Driver` protocols with `NullHands` | Golden replay in XCTest for `commands`, the text subset, `prompt`, `i18n`; UTF-16 cut cases; `GatedAction` has no public initialiser | 45 (XCTest) |
| **I2** App shell | SwiftUI app: onboarding, consent per host, provider and key (Keychain), languages and RTL, explain a picked or pasted screenshot with annotated result, saved answers | View-model unit tests; no model text rendered as Markdown or links | 20 |
| **I3** Broadcast | `SampleHandler`, frame hash, scaling, `FrameStore` in the App Group, Darwin notifier, cleanup; `BroadcastEyes` (fidelity PIXELS) | `FrameStore` and hash logic unit-tested in `GuideCore`; memory rules documented in code; **(device)** list for the extension limit | 15 |
| **I4** Guide session | `GuideSession` state machine, `FrameGate` pacing, caps (60 frames, 10 minutes), speech in and out, background audio session, barge-in | State machine fully unit-tested with fake clock, frames and model | 30 |
| **I5** Live Activity and control | Activity attributes, Lock Screen and Dynamic Island layouts, Next / Repeat / Stop intents, Control Center control | Attribute encoding tests; intents never send a frame without consent | 10 |
| **I6** App Intents | `AskUpdraft`, `ExplainScreenshot`, `StartGuide`, `StopGuide`; App Shortcuts; recipe document for the Action Button shortcut | Intent logic tests | 10 |
| **I7** Share extension | Share extension with inline answer | Extension logic tests; key read through the shared group only | 8 |
| **I8** Optional: PiP pointer | Picture-in-Picture window showing the annotated frame | Behind a setting, off by default | 5 |
| **I9** Hardening and submission pack (guide) | Review notes, privacy labels, consent copy, TestFlight checklist, `DEVICE-TEST-CHECKLIST.md` iOS guide section | Documents complete; the guide app is submittable on its own | 0 |

Total: at least 148 new tests. I1 depends on A1 (the golden files).

### 12.3 Firmware

| Phase | Scope | Acceptance criteria | New tests |
|---|---|---|---|
| **F1** Protocol and host-tested core | `shared/spec/hid-bridge-protocol.md` (normative), `hid-bridge-vectors.json`, UUIDs; `lib/proto` (codec, MAC, counter, state machine, splitter, homing, key map, limits); PlatformIO project skeleton; `firmware.yml` | Host tests pass with the container's compiler; every row of 10.3 and every transition of 10.5 has a test; the stop latch cannot be left by any frame (exhaustive over opcodes) | 60 (C, Unity) |
| **F2** Board: USB HID and BLE command service | TinyUSB composite device and profiles; NimBLE GATT server with the security flags of 10.3; pairing window, one slot, secret storage in encrypted NVS; button interrupt, LED, watchdog; Wi-Fi off | Compiles for `esp32-s3` (or the report says the toolchain could not be installed); source scan: no Wi-Fi, OTA, mass-storage or host-mode symbols; `HARDWARE.md` and a flashing guide written; hardware test list added to the owner checklist | 10 (host, glue logic) |
| **F3** BLE HID mode and profiles | HID-over-GATT variant, profile selection at power-on, build-hash reporting, release build flags | Same as F2; behaviour on a real iPhone is an owner step (9.7 items 1 and 3) | 8 |

### 12.4 iPhone controller (after I9; I12 to I15 only after the owner's go on 9.7)

| Phase | Scope | Acceptance criteria | New tests |
|---|---|---|---|
| **I10** GateKit | Full Swift port of text, risk words, gate, permissions, instant matcher; `DeclaredRegistry`; `deviceGate` for fidelity OCR (9.4); `sensitive-screens-ios.json`; on-device self-test | Golden 100% for `textnorm`, `safety`, `permissions`, `instant`; `ported.json` lists every function; strictness-only property test for `deviceGate`; every row of 9.4 has a test | 70 |
| **I11** Perception | `OcrReader` layout rules and table building (pure parts in `GuideCore`, Vision call in the app), `PointerTracker` logic with fixture frames as data, `Calibration`, `FrontApp` belief rules; go/no-go report template for 9.7 | OCR-table goldens on fixture boxes in 5 scripts incl. RTL and CJK; belief rules tested (Home Screen seen makes it Unknown); no Vision code in the extension | 40 |
| **I12** BridgeKit | Protocol codec and session (hello, counter, MAC, heartbeat) in pure Swift; CoreBluetooth central (thin), pairing flow with the check number, state restoration, `bluetooth-central` background mode, Keychain storage of the secret, board info screen | The shared vectors pass (T10); a frame with a wrong MAC or counter is never produced or accepted; heartbeat and reconnect state machine tested with a fake peripheral | 45 |
| **I13** HidBridgeHands | `MovePlanner` with visual correction, click sequence of 9.5, scroll and drag, keyboard shortcuts, `open` by Spotlight with OCR check, typing ladder with `HidProfile`, pasteboard rules (H5) | Simulated pointer (acceleration, noise, dropped frames): 99% of targets reached within 4 corrections; no motion without a fresh frame or with tracking lost; no click when the box text changed; nothing sent while a confirmation is pending or in `HOLD` | 50 |
| **I14** DriveSession on iPhone | Actor, ask level default *Every action*, confirmation on Live Activity with number, board-button confirm, stop paths, audit log, Act prompt, Dry-run and Drive modes, kill switch wiring | The iPhone containment tests of section 11; H5 and H6 tests; pay and credentials refused without the board-button option; run cannot start without a paired, armed board and a live broadcast | 55 |
| **I15** Fast path and workflows | App Intents and user-Shortcut fast path for `open` and common actions; workflow format of 4.11 with OCR-verified steps; perf log stages of 9.6 | Workflow rules of 4.11 hold on iOS; a fast-path action is still gated; nothing but voice or the app's UI starts a workflow | 30 |
| **I16** Hardening and submission pack (controller) | Setup guide for the board and AssistiveTouch, review notes and the pre-submission question, `DEVICE-TEST-CHECKLIST.md` controller and board sections, `PENTEST-SCOPE.md` additions (BLE, board) | Every invariant H1 to H6 names at least one test in app or firmware (a table in the report) | 10 |

**Status of the iPhone controller phases.** I12 to I15 are written but not finished: completion waits for the owner's 9.7 hardware go/no-go (I10, I11 and I16 are complete as far as Linux can show them; I16's documents are the owner's device pass). If 9.7 item 2 or 4 fails, none of it ships.

Total for firmware and controller: at least 378 new tests. F1 can start any time after A1; I12 needs F1 (the vectors).

---

## 13. Feature parity map

| Opensky / PWA feature | Android | iOS guide | iPhone controller (if 9.7 passes) |
|---|---|---|---|
| Tap, double, long press, scroll, type, keys in any app | 4.4 (permitted apps only) | no | 9.3, asks every action by default |
| Open apps | `open "App"` | Shortcuts can; Updraft does not | Spotlight or fast path |
| "Show numbers", "click 2" | 4.5 | no | spoken numbers on the Live Activity's crop are not practical; "tap <visible text>" instead |
| On-screen pointer and labels | accessibility overlay | Live Activity, spoken location, annotated replay | the AssistiveTouch pointer itself |
| Screenshots; short screen recordings | 4.12 | frames via broadcast; no recording feature | same |
| Workflows with `wait`, `wait for`, `expect`, `{{inputs}}` | 4.11 | saved guides | I15, OCR-verified |
| Realtime voice (OpenAI Realtime, Gemini Live) | 4.9 | not in this plan | not in this plan |
| Offline speech-to-text | platform on-device; Whisper pack | on-device `SFSpeechRecognizer` | same |
| Bundled small offline model | downloadable pack with an evaluation gate (4.15) | no | no |
| Ask-before levels, 24 s timeout, touch-to-pause | 6.3, 6.4, 4.6 | n/a | *Every action* default; 24 s; board button |
| Follow-up memory | 4.10 | within a session | within a session |
| Providers incl. DeepSeek, Azure, Vercel gateway, LM Studio / vLLM | 4.10 | OpenAI-compatible, Anthropic, Gemini; HTTPS only | same |
| Wake word | 4.7 (needs the owner's model) | Siri phrase via App Shortcuts | same |
| 13 languages + English, RTL | catalogs, grammars and risk words from `shared/data` | catalogs | + risk words and grammars (I10) |
| Per-app permissions with capabilities | section 6 (verified by package) | per-provider consent only | declared apps (9.4), blocked screens |
| Dry-run, Drive, Guide | 4.14 (`play`: "Do what I say" instead of model-planned Drive) | Guide only | all three |
| Spoken replies with barge-in | 4.8 | 8.3 | same |
| Encrypted key vault | Keystore, StrongBox when present | Keychain | Keychain |
| Risk gate | ported, plus `deviceGate` | Guide branch | full port (I10) plus OCR `deviceGate` |

---

## 14. Open questions for the owner (none blocks A0 to A5, I0 to I2 or F1)

1. Distribution of the Android `full` flavor: outside Play, or apply to Google as an accessibility tool? (7.7)
2. Who trains the "Hey Updraft" wake-word model, and are the two feature models' licences acceptable to you? (4.7)
3. Which offline model licence is acceptable (Apache/MIT only, or Gemma terms too)? (4.15)
4. Is the weaker rule I12a for normal Android apps acceptable, or should the default level be *Every action*? (6.3)
5. Should hands-free session exist at all in the first Android release? It is the only place a high-risk action runs without a per-action confirmation. (6.3)
6. iPhone controller: will you buy a board and run the go/no-go tests of 9.7 before I12 to I15 are built to the end? The firmware core (F1), the Swift gate (I10) and perception (I11) are useful to build first because they are testable without hardware.
7. iPhone controller: may pay and credential steps ever run with the board button, or should they always be left to the user's own finger? The spec's default is: refused. (9.4)
