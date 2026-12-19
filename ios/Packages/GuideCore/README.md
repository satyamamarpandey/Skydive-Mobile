# GuideCore

The platform-free part of the Updraft iOS guide (docs/NATIVE-APPS-SPEC.md 2.2, 8, phases I0 and I1). Imports `Foundation` only.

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

`Sources/GuideCore/Resources/` is generated: `node scripts/native/ios-sync-resources.mjs` (never edit by hand; `--check` fails when stale).
Tests replay `shared/golden/*.jsonl` from the checkout; `ported.json` lists the golden functions this package claims.

```sh
swift test      # inside ios/Packages/GuideCore, in a full checkout
```
