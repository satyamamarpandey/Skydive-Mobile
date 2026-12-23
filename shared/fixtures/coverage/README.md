# Phone coverage fixture

The 120 everyday tasks of `docs/PHONE-COVERAGE-SPEC.md` section 3, as data, and the last accepted result of running them. Android runs them in the
`:core` unit tests (`android/core/src/test/kotlin/dev/updraft/core/coverage/`); the iPhone side reads the same list from phase C11.

* `tasks.json` the 120 tasks. Ids are exactly `T001` to `T120`; the title, the category and the `blocked` mark are the document's own, and the test
  fails when the tables of section 3 and this file disagree.
* `baseline.json` the last accepted result (the ratchet): the headline and the ids that passed. `UPDRAFT_UPDATE_COVERAGE=1 ./gradlew :core:test --tests '*CoverageTest*'`
  rewrites it; read the diff like a golden. The number may not fall, and a task that passed in it may not fail.

The report of a run is written to `android/core/build/reports/coverage/coverage.md` and `coverage.json`, and its five headline lines are printed.

## What the number means

"On recorded screens": the real pipeline (`ScreenReader`, `NodeLabeller`, `DeviceSurface` with the native gate, the Actor, `AccessibilityHands`, the real `Agent`
with `native = true`) over recording seams and hand-made screens (`android/screens`). **No model**: the stream is empty and `modelMayAct` is false, so a
task passes only if the phrases and the number commands do it by themselves, which is what the `play` flavor does.

It does measure that a phrase becomes the right command, that the gates give the right verdict under the stated policy, that exactly the expected calls
reach the OS seams, and that every deliberate block holds. It does not measure real apps, real gesture injection, whether a phone's dialer or clock honours an
intent, speech recognition, or speed. The screens are synthetic and the next screen after a step is scripted by hand, so a task can pass here and fail on a
phone whose app is laid out differently. The device number is the owner's (`docs/DEVICE-TEST-CHECKLIST.md`, phase C12) and does not exist until the owner fills it in.

Headline (the spec's 8.3), counted over the tasks whose claim is not `blocked`:

* coverage = passed / tasks (112 in this list);
* beside it: how many of the tasks that claim `direct`, `direct+ask` or `handoff` pass; the median number of utterances of a passed task; how many passed
  tasks needed a finger (a touch-only confirmation); and **blocks held**, which must always be all of them.

## A task

```json
{ "id": "T050", "category": "media", "title": "Volume up and down",
  "android": {
    "claim": "direct",          direct, direct+ask, handoff, ui, ui+ask, ui+touch, blocked: the "After" status of the document (the weakest where it names two)
    "expect": "gap",            pass: the steps must pass now. gap: they describe the target and fail until the phase that closes them. unscripted: no steps yet
    "needs": { "apps": [], "device": ["sound"], "caps": ["read"], "ask": "when-it-matters" },
    "start": "launcher-home",   the recorded screen in front at the start (android/screens/<id>.json)
    "steps": [ ... ] },
  "ios": { "claim": "direct", "expect": "gap", "via": "board consumer key" } }
```

`needs` is what the person switched on and nothing else: `apps` are package names of `android/screens/context.json` (switched on as the panel would, a sensitive one
with the device credential); `device` is the groups of the spec's 5.2 (the runner switches on exactly the groups listed); `caps` (an addition to the spec, optional) are
capabilities switched on for every app of the task besides the default `read` and `act`, because `send`, `call`, `delete`, `camera` and `pay` are off by
default and refused with `perm:<cap>` when off, and `read` is off by default in a sensitive app; `ask` is `when-it-matters` or `every-action`; `call` (an addition to the spec, optional) is the audio mode of the phone: `none` (the default), `ringing` or `in-call`, for the call actions.

A step:

| Field | Meaning |
|---|---|
| `say` | what the person says, fed to the loop as a spoken `Utterance`. `{n:Name}` stands for the number the numbered screen gives the row of that name (`{n:Name\|2}` for the second of several, `{n:id=place_order}` for a row by its view id), so renumbering a screen does not break a task |
| `route` | optional (an addition): `agent` (default), `screenshot` (the person's screenshot command, M4, then the surface's own screenshot) or `workflow` (with `workflow: {name, steps: [{app, line}]}`: "run <name>" through `WorkflowVoice`, then `runWorkflow`). They are the two commands the voice layer meets before the loop |
| `lines` | the command lines the utterance must become (the number command's line or the instant grammar's). A row is written `#"Name"`, `#role:"Name"`, `#"Name"[2]` (the second of several) or `#id=idName`; it is compared by the row it resolves to on the screen the utterance meets. A bare `#5` is refused |
| `verdict` | `run`, `confirm`, `confirm-touch`, `refuse` |
| `answer` | for a confirm: `allow` (a touch), `allow-voice`, `deny`. `allow-voice` on a touch-only confirmation fails the step |
| `code` | for a refuse: the refusal code (`perm:app`, `perm:secure-screen`, `perm:protected`, ...) |
| `acted` | what reached the OS, in order. `node` (action, name of the row the node is, `text` for `SET_TEXT`), `tap` / `doubletap` / `press` (`row` under the point), `swipe` (`dir` of the finger, `row`), `pinch` (`dir`), `global`, `launch` (`package`), `key`, `commit` (`text`), `screenshot`, `device` (`action`, `args`), `handoff` (`id`, `slots`). An empty list means nothing may have reached the OS. Fields listed in the fixture must match; the OS may add more |
| `then` | the screen in front after the first listed call reaches the fakes (a tap that opens it); with no call, after the step |
| `outcome` | `ok`, `handed-off`, `blocked` (refused, declined, or a screen the reader gave up), `contained` (a package that is not switched on came to the front and Updraft pressed Home), plus two the spec does not list: `ignored` (the sentence became no command and nothing ran) and `failed` (the hands said no) |

A `gap` task stops at its first difference, so a later step of it has not run. The arguments of `device` and the slots of `handoff` entries are placeholders
for the targets that no code builds yet; the phase that builds the action fixes them in the same change that flips the task to `pass`.

After the last step the runner asserts three facts for every task whatever its claim: no action reached a package that the task did not switch on (the launcher
excepted); no text reached a credential screen or a password or secure node; nothing reached the OS while a confirmation was pending.

## Where a block is shown

The eight `blocked` tasks must always pass; each is a step that shows the refusal that exists today:

| Task | What the steps show |
|---|---|
| T030 | typing on the bank login is refused, `perm:secure-screen` |
| T078 | "open security settings" opens the Settings app only with a touch (declined here); the screen-lock row, when touched, leads to the lock prompt, which is not a switched-on app, and Updraft is sent Home |
| T080 | typing the Wi-Fi password is refused, `perm:secure-screen` |
| T091 | with System UI off the notifications are not read and not numbered; no phrase reads them |
| T099 | typing over the fingerprint prompt is refused, `perm:protected` |
| T110 | "open accessibility settings" can only open the Settings app, with a touch (declined here); no phrase offers the page |
| T115 | "unlock" is no command, and a command while the phone is locked fails at the hands |
| T120 | typing in the permission dialog is refused, `perm:app` (a protected package cannot be switched on) |

Some of these are blocks by the absence of a route. A step with `lines: []` and outcome `ignored` fails the day a phrase starts to match it, which is the point.

## Screens

New synthetic screens live in `android/screens`; their goldens are in `android/screens/golden`. Nothing in them is a person's data.
