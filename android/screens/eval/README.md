The evaluation suite of the on-device planner (docs/NATIVE-APPS-SPEC.md 4.15): `tasks.json`, 40 tasks over the recorded screens in the folder above.

* A task: `{ id, screen, said, expect }`. `screen` is the id of a recorded screen (`../<id>.json`, read on the phone of `../context.json`); `said` is what the person said; `expect`
  is a list of acceptable first commands (`verb`, and optionally `target` as part of an element's visible name or an app name, `text` for `type`, `key` for `press`).
* The harness gives the model the act prompt, the task and the element table of the screen, in Dry-run. A task is passed when the model's first line parses against the table, is one of
  the expected commands, and is complete in under 2.5 s. The model is offered as a planner only when at least 32 of the 40 pass **on this phone** (the gate is run by the person's own
  tap in Settings; the result is stored against the exact pack and the exact suite hash). Otherwise it is a helper only.
* The core test `EvalSuiteTest` checks that every task is answerable from its screen's table, so a changed screen cannot silently break the suite.
