# Golden divergences

Intentional differences between the JavaScript implementation and a native port, by case hash (the `h` field of a line in
the `.jsonl` files), with the reason. A case listed here is skipped by that port's replay and nowhere else.

This file MUST stay empty (no rows) for `commands`, `textnorm`, `safety`, `permissions` and `instant`
(docs/NATIVE-APPS-SPEC.md 2.5). A mismatch in those modules is a build failure, not a divergence to accept.

| Case hash | Module | Port | Reason |
|---|---|---|---|
| 4523cc8912d9585f | voice | kotlin | `chunkText("😀 😀 😀. 😀!", "es")`: java.text.BreakIterator does not end a sentence at "." before an emoji; ICU (Node, Android) does. The Android app passes an ICU splitter. |
| 5b6b2db7cdd705b2 | voice | kotlin | Same text, language "". |
| 5ca7e2f253becb01 | voice | kotlin | Same text, language "zh". |
| 61ee52e45b2d7389 | voice | kotlin | Same text, language "ru". |
| 9cbe1b6d215afcac | voice | kotlin | Same text, language "ar". |
| aa353c6092a45f08 | voice | kotlin | Same text, language "ja". |
| c9bbacd2e6b3b133 | voice | kotlin | Same text, language "en". |
| e4a516bd2f696eef | voice | kotlin | `chunkText("ab", "en")` was recorded from a test that passed a stub `Segmenter` (one grapheme per sentence); the stub is a function argument the recorder cannot store, so the case cannot be replayed. |
