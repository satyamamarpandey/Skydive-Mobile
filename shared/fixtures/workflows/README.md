# Workflow fixtures (docs/NATIVE-APPS-SPEC.md 4.11)

The workflow file is shared by the Android app (`android/core/.../workflow/`) and the iPhone controller (`ios/Packages/ControllerKit/.../Workflow/`).
The two codecs must produce **byte-identical canonical JSON** for the same workflow and must refuse the same files. These fixtures are the cases both
sides test against; the Android test is `android/core/src/test/kotlin/dev/updraft/core/workflow/WorkflowFixturesTest.kt`.

The iOS test is **not written yet** (phase A13 did not touch `ios/`). To add it, read each file below with `JSONParser` and compare with
`WorkflowCodec.validate`, `WorkflowCodec.encode`, `WorkflowCodec.decodeImport`, `WorkflowCodec.checkValues` and `Placeholders.substitute`. A case that
differs is a bug in one of the two codecs; fix the code, not the case, unless the spec is what is wrong.

| File | Case | What a codec must do |
|---|---|---|
| `lines.json` | `line`, and `canonical` or `refused` | Put `line` in step 1 of a workflow with the single input `name` (platform `ios`, app `notes`). `validate` writes the line as `canonical`, or refuses the workflow. The canonical form is a fixed point. |
| `workflows.json` | `workflow` (members as the app holds them), `canonical` or `refused` | `validate`, then `encode`, gives exactly the text `canonical` (members in the spec order, no spaces); `decodeStored(canonical)` gives the same workflow and `encode` the same text. |
| `imports.json` | `input` (the file text), `newId`, `nowMs`, `canonical` or `refused`; `padTo`: append spaces to `input` until it is that many UTF-8 bytes | `decodeImport(input, newId, nowMs)` is marked imported, has the new id, and encodes to `canonical`; or it is refused. |
| `values.json` | `values`, `result` or `refused` | For a workflow with the one input `name` (its step is `type "{{name}}"`): `checkValues` returns `result` (trimmed), or refuses. |
| `substitute.json` | `template`, `values`, `expected` | `Placeholders.substitute(template, values) == expected`. |

All the files are written with `\uXXXX` escapes for every non-ASCII character, so that no editor or tool can change them.

## The shared format

```
{ id, v: 1, name <= 40, createdAt, imported: bool, platform: "android" | "ios",
  inputs: [{ key: [a-z][a-z0-9_]{0,19}, label <= 40 }]            (at most 5)
  steps:  [{ app, line }] }                                         (at most 40, line <= 300)
```

* `createdAt` is an integer, milliseconds since 1970 (0 to 10^13 - 1). An import with no usable `createdAt` takes the time of the import.
* `id` is `[a-z0-9-]{1,40}`. An **import gets a new id** and `imported: true`; the id and the `imported` member of the file are not read.
* Members are written in the order above, compact, with `JSON.stringify`'s escapes (`\" \\ \b \f \n \r \t`, other C0 controls as `\u00xx`, everything else raw).
  **Unknown members are refused** (also inside an input and a step); the last of two equal keys wins; a lone surrogate escape becomes U+FFFD.
* A file is at most 100,000 bytes. Names, labels, apps and lines hold no control, format, separator, private-use or unassigned character; names are trimmed
  with Foundation's `whitespacesAndNewlines`, input values with `whitespaces`.
* `app` is a package name on Android, a declared app's id on iPhone, or `home`. A workflow of the other platform can be imported, read and edited, and
  runs only if every app it names is on this phone.

## The cross-platform subset of a step

One line, in canonical form, from this list and nothing else (the same on both platforms; Android's native grammar could do more and does not, in a
workflow, so that every file Android writes is a file the iPhone can read):

```
tap "Name"   double "Name"   long "Name"   focus "Name"     a visible name, matched on the live screen when the step runs
type "text"                                                   {{key}} may appear only here, inside the quotes
open "App"   press KEY   scroll up|down [PIXELS]             KEY: enter back home backspace tab escape space up down left right recents notifications quicksettings
wait MS      waitfor "text" MS      expect "text"            MS: wait <= 10000, waitfor <= 30000 (default 3000)
```

No `#N` (element numbers belong to one reading of one screen), no coordinates, no `drag`, no `say`, `note`, `done`, `look`, no drawing verbs, no
`{{key}}` outside the quoted text of `type`. A line that is not in this list is refused when the workflow is saved or imported, not when it runs.
`recents`, `notifications` and `quicksettings` are in the format; a phone without the capability refuses the step when it runs.

## Known places where the codecs can differ (check these first)

* Unicode versions: "unassigned" and "format" depend on the Unicode tables of the Swift runtime and of the JDK. The fixtures use only code points whose
  category has not changed for years (U+0007, U+200B, U+202E, U+2028, U+E000).
* Numbers: both accept plain decimal numbers (`5`, `1.7e12`, `1700000000000.0`); the fixtures use no hexadecimal, `inf` or `nan`, which Swift's `Double(String)`
  also reads and the Android codec does not.
