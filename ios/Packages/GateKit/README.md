# GateKit

The iPhone controller's safety layer and perception logic (docs/NATIVE-APPS-SPEC.md 12.4, phases I10 and I11). Imports `Foundation` and `GuideCore` only: no Vision, UIKit or CoreBluetooth. Not linked by the guide app: only the test bundle links it (`scripts/native/ios-validate.mjs`, check 6).

| Folder | What |
|---|---|
| `Text/` | `MatchText`: `fold`, `skeleton`, `collapseSpaced`, `squeezeCjk`, `matchForms`, `mixedScript` (with GuideCore's `displayText` and `showBidi`) |
| `Risk/` | `RiskLexicon` (risk words of 14 languages, no regex), `FragmentMatchers` (the two hand-written sign-in and log-in matchers), `Phrase` |
| `Gate/` | `SafetyGate` (js/safety.js unchanged, over an `AppRegistry`), `Verdict`, `describe` |
| `Policy/` | `Permissions`, `PracticeRegistry` and `PracticePolicy` (parity with the PWA), `DeclaredRegistry` and `DeclaredPolicy` (the apps the person named) |
| `Instant/` | `InstantMatcher` and the 14 grammars |
| `Device/` | `OcrDeviceGate` and `DeviceGates.combine` (spec 9.4), `SensitiveScreens` (`shared/data/sensitive-screens-ios.json`, hand-kept), `VisualRecheck` (9.5), `CaseRunner` and `SelfTest` (the on-device check, 300 cases) |
| `Perception/` | `OcrLayout` (boxes to the element table), `PointerTracker`, `Calibration`, `FrontAppBelief`, `OcrLanguages` |

`Resources/` is generated: `node scripts/native/ios-sync-resources.mjs` (never edit by hand; `--check` fails when stale). Tests replay `shared/golden/{textnorm,safety,permissions,apps,instant}.jsonl`; `ported.json` lists every function this package claims.

```sh
swift test      # inside ios/Packages/GateKit, in a full checkout
```
