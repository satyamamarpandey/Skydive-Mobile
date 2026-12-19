# GuideCore

The platform-free part of the Updraft iOS guide (docs/NATIVE-APPS-SPEC.md 2.2, 8, phases I0 to I9). Imports `Foundation` only.

| File | What |
|---|---|
| `JSON.swift`, `JSText.swift` | order-keeping JSON, Unicode class tables from `unicode-sets.json`, UTF-16 cuts, JS-style trim |
| `TextNorm.swift` | `displayText`, `showBidi` |
| `Commands.swift` | the line grammar: `parseLine`, `LineParser`, `cleanLine`, `quote`, `takeQuoted`, `normalizeKey`, `targetPoint` |
| `Prompt.swift` | Guide and Act prompts, `formatElements`, `turnMessage`, `languageRule`, `omitElementTable` |
| `I18n.swift` | `validateCatalog`, `pickLocale`, `isRtl`, `Localizer.t`, plural rules for the 14 app languages |
| `Providers.swift` | provider table and address rules, `redact`, speed hints, request encoders (OpenAI-compatible, Anthropic, Gemini), SSE parser, stream decoders |
| `Voice.swift`, `Sentences.swift` | `chunkText`, `speechTag`, UAX #29 sentence rules |
| `Driver.swift` | `Eyes`, `Hands`, `Driver`, `NullHands`, `GateToken`, `GatedAction` (no public initialiser) |
| `LocationPhrase.swift` | "the Personal Hotspot row, near the top" from a point on a 3 x 3 grid |
| `Shell/` (I2) | the app shell's logic: `Seams` (KeyValueStore, SecretStore, SessionClock and their fakes), `NativeStrings` + `NativeStringsOverrides` (native "no browser" texts for the 14 languages and the `ios.*` keys; `Localizer.native`), `Settings`, `KeyVault`, `Consent` (per host), `ModelClient` (request, SSE, retry, demo model), `Answer` (reply to words and marks, no Markdown), `ViewModels` (onboarding, provider and key, consent prompt, language, explain a screenshot), `SavedAnswers` |
| `Broadcast/` (I3) | `LumaHash` (32 x 32 hash, change policy, `ScalePlan`, `ExtensionBudget`, `FrameSampler`), `FrameStore` (3 frames, `state.json`, epoch, `FileSystem` + in-memory fake, Darwin notice names), `BroadcastLogic` (`BroadcastSampler`: what the extension decides; `BroadcastEyes`) |
| `Broadcast/FrameOrientation.swift` (I9) | ReplayKit's `RPVideoSampleOrientationKey` (EXIF 1 to 8): output size and the affine maps (y down and Core Graphics y up) that turn a portrait buffer upright while it is scaled |
| `Session/` (I4) | `FrameGate` (pacing, 60-frame and 10-minute caps), `VoiceRules` (spoken intents, barge-in, speech-input policy), `GuideSession` (the state machine; fake clock, frames, model and voice in the tests) |
| `Surfaces/` (I5 to I8) | `Activity` (Live Activity state, limits, encoding, `ActivityLifecycle`), `Control` (`ControlDispatcher`, `SessionFlagStore`, Control Center logic), `Intents` (pending action, `IntentGate`, `IntentRouter`, `ScreenshotIntentRunner`), `Share` (group-only key reader, `ShareFlow`), `Pip` (policy, plan, redraw gate for the optional pointer window) |

`Sources/GuideCore/Resources/` is generated: `node scripts/native/ios-sync-resources.mjs` (never edit by hand; `--check` fails when stale).
Tests replay `shared/golden/*.jsonl` from the checkout; `ported.json` lists the golden functions this package claims.

```sh
swift test      # inside ios/Packages/GuideCore, in a full checkout
```
