Recorded node trees (JSON) for the recorded-screen harness (docs/NATIVE-APPS-SPEC.md 11, phase A7).

* `context.json` is the phone they are read on: installed launcher apps, the ones switched on, the launcher package.
* `<id>.json` is one screen: the windows (type, layer, owner, bounds, secure flag), each with its node tree. The format is described on
  `FakeUiNode` and `RecordedScreens` in `core/src/main/kotlin/dev/updraft/core/screen/Recorded.kt`.
* `golden/<id>.table.txt` is the element table the reader must produce for it: the model-facing line of each row (`formatElements`)
  and under it the other fields of the row. `UPDRAFT_UPDATE_GOLDENS=1 ./gradlew :core:test` rewrites the goldens; read the diff.

The set is synthetic, written by hand from the public layouts of AOSP apps; nobody's private data is recorded here. Texts that look
like a person's (names, an IBAN, an address) are invented. A debug-only "Record this screen" action (phase A16, the owner's phone)
will add real ones after review, with every text replaced by same-length placeholder text of the same script.

The screens added for the phone coverage test (`shared/fixtures/coverage/`, docs/PHONE-COVERAGE-SPEC.md 8.4) follow the same rules: the Phone, Contacts, Camera,
Gallery, Calendar, Files and Social apps (a call in progress, an incoming-call heads-up window that stays out of the table, a text toolbar pop-up of the same package, the
system share sheet and photo picker of packages that cannot be switched on, the shade with a reply field, quick settings, four Settings pages, the clock timer, stopwatch and
ringing alarm, a payment sheet with the fingerprint prompt over it, the recents overview, a three-screen article, a map). `context.json` lists their apps as installed and switched on.
