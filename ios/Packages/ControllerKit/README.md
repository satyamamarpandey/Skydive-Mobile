# ControllerKit

The iPhone controller's Hands (docs/NATIVE-APPS-SPEC.md 12.4, phase I13): `HidBridgeHands` turns an allowed command into what the HID bridge board can do.

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go.** Everything here is complete as code and as far as a simulated pointer, board and broadcast can test it on Linux. Nothing has moved a real pointer. Pure Swift (Foundation, GuideCore, GateKit, BridgeKit); no UIKit, Vision or CoreBluetooth. Not linked by the guide app: only the test bundle and the separate `UpdraftController` app link it (`scripts/native/ios-validate.mjs`, check 6). The one piece of device code, the pasteboard, is `ios/Controller/Hands/UIPasteboardWriter.swift`.

## Why a package of its own

GateKit is "Foundation and GuideCore only" (the safety layer and perception: no I/O), and BridgeKit knows nothing of the screen. The Hands need the gate's `VisualRecheck`, `PointerTracker`, `Calibration`, `OcrTable` and `SensitiveScreens` **and** BridgeKit's commands and refusals. Putting them in GateKit would give the safety layer a dependency on the board; putting them in BridgeKit would give the board client a dependency on the screen. Nothing depends on ControllerKit, so it can be left out of a build without touching the others.

## What is here

| Folder | What |
|---|---|
| `HidBridgeHands.swift` | `Hands` for the iPhone: `perform(_ action: GatedAction)` is the only way to act (a test scans the sources for it). `stop()` cancels the running action, releases every board and clears the pasteboard |
| `Ports/` | The seams: `ControllerClock`, `FrameProvider` (+ `ScreenFrame`: luma and OCR table), `BridgePort` (+ `BridgeLinkPort`, BridgeKit's link behind it), `ConfirmationState`, `HandsObserver`, `AppFastPath`, `PasteboardWriting`, `PasteClearance`, `HidProfile`, `ControllerFailure`. `Sender` is the one place a command is handed to a board |
| `Motion/` | `MovePlanner` (plan in counts with `Calibration`, send, wait for a frame captured after the board finished, observe, correct; homing when lost), `PointerSensor` (GateKit's `PointerTracker`), `CalibrationRunner` (measures counts to pixels, acceleration included), `FrameDiff` |
| `Actions/` | `ClickSequence` (9.5), `Gestures` (scroll, drag), `Shortcuts`, `AppOpener` (`open` through Spotlight), `TypeAction` and `TypingLadder` |

## The rules, and where each is enforced

| Rule | Where | Tests |
|---|---|---|
| Nothing is sent while a confirmation is pending (A5, H6), the board is in HOLD, waits for its confirmation, is stopped, or has no session | `Sender.blocker`, before every command; the safety commands (`release_all`, `hold`, `release`) are exempt | `GuardTests` |
| No motion without a frame younger than 500 ms, none while the pointer is lost except the homing command | `MovePlanner.freshFrame`, `PointerSensor.motionAllowed` | `PlannerTests` |
| Frames used to judge a move were captured after the board finished it (plus 40 ms) | `MovePlanner.frameAfterLastMove`, `ClickSequence.arrive` | `PlannerTests`, `ClickTests` |
| No click when the text in the target's box changed, the pointer is not in the box, a blocked screen shows, or the token is 1,500 ms old | `ClickSequence` (every frame) and GateKit's `VisualRecheck.verify` (the last frame) | `ClickTests` |
| Every refusal (`E_HOLD`, `E_BUSY`, `E_TIMEOUT`, `E_STOPPED`, `E_RANGE`, a drop, a link loss, a missing `queue_empty`) ends the action after that command | `Sender.play` | `PlannerTests` |
| Buttons are released on every failure of a drag, and on stop | `Gestures.drag`, `HidBridgeHands.stop` | `GestureTests`, `GuardTests` |
| No typing on a blocked screen (H5); the pasteboard only for text the user cleared, local-only, expiring in 10 s, cleared after the paste, on failure and on stop | `TypeAction`, `PasteClearance`, `PasteboardItem` | `TypingTests`, `SourceRulesTests` |
| The ladder: unshifted keys, then (if verified) a keyboard-only board, then the pasteboard, then the person | `TypingLadder.route`, `HidProfile` (both verifications default to *no*) | `TypingTests` |

## The simulated pointer (acceptance)

`Tests/ControllerKitTests/Sim.swift` is a phone: a pointer with acceleration (pixels per count depend on counts per report), noise on every move, a clamp at the screen edge and the homing corner; a broadcast with 5 frames a second, jitter, a pipeline delay and dropped frames; OCR boxes that jitter per frame; a board with the protocol's refusals. Every random choice is a function of the seed. `AcceptanceTests` runs 1,000 targets with the noisy sensor (and 1,000 harsher: 7% gain noise, 25% dropped frames, a map 12% off) and 40 with the real `PointerTracker` on rendered frames.

## What a device must supply (I14 and the owner)

- `FrameProvider` over `BroadcastEyes` + `OcrReader` (a frame is `LumaFrame` + `OcrTable`), `ConfirmationState` from the session, `HandsObserver` into `FrontAppBelief`, `PasteClearance.grant` after the user confirmed a text, `AppFastPath` from the App Intents.
- `BridgeLinkPort(link:clock:onQueue:)` over `BridgeController`'s `BridgeLink`; the controller forwards every `LinkEvent` to `port.handle(_:)`.
- A `Calibration` from `CalibrationRunner` (the setup screen), stored in `CalibrationStore`.

## Questions for the spec and the owner

1. **Fn.** `key` carries the USB modifier bitmap, which has no Fn (Globe), so the Full Keyboard Access shortcuts Fn-H and Fn-Up of 9.3 cannot be sent. The Hands use Cmd-H (Home), Cmd-Tab (App Switcher), Cmd-Space (Spotlight), Cmd-[ (back) and the consumer-page Home (`HidProfile.homeKey`). All of them are device items (9.7). If Fn is needed, the protocol needs a way to send it.
2. **Recents and Spotlight as verbs.** The line grammar (`validKeys`) has no `recents` or `spotlight`; `ShortcutMap` has them (`open` uses Spotlight), but a model cannot ask for the App Switcher. Adding `press recents` changes the grammar and its golden files, which are not this phase's.
3. **The token.** `GateToken` carries only the command, so the click token (text hash, box, frame number) is built when `perform` starts, from the command (an element's name and box are what the gate judged) and the newest frame. The 1,500 ms start at that moment: with 5 frames a second a tap needing three corrections can run out of time and ends as "the token is too old", which is the safe side. Whether the age should start at the gate is the spec's call (9.5).
4. **The pointer hides.** AssistiveTouch hides its pointer after a few idle seconds; the tracker then loses it and the planner homes (about 400 ms). 9.7 item 2 will show how often.


## Phase I14: DriveSession on iPhone (written but not finished: completion waits for the owner's 9.7 hardware go/no-go)

`Sources/ControllerKit/Drive/`: `DriveActor` (resolve, gate, device gate, confirm, re-judge, execute as one serial section; the only file that imports GuideCore's `@_spi(Actor)` and the only caller of `Hands.perform`), `ConfirmationBroker` (unspoken two-digit number, board button, finger; 24 s; three wrong numbers cancel; `isPending` is the Hands' `ConfirmationState`), `DriveSession` (planner loop, Dry-run and Drive, every stop path, pause and resume), `DrivePreflight` (what a run needs), `ActPrompt`, `AuditLog`, `KillSwitch`, `FrontAppTracker` (the belief and the `HandsObserver`), `BoardEvents`, `DriveActivity` (what the Live Activity shows), `ControllerSettings`. The device side is in `ios/ControllerApp`, `ControllerShared`, `ControllerWidgets`, `ControllerBroadcast`, built only by the `UpdraftController` targets of `project.yml`.

Decisions:

- **Where the code lives.** A separate app, `UpdraftController` (own bundle id, App Group `group.<id>.controller`, private Keychain group, Bluetooth string and `bluetooth-central` mode, its own broadcast and widget extensions). The four guide targets are unchanged. Check 6 enforces the split and names the controller targets.
- **Recents.** `press recents|notifications|quicksettings` parse only with `ParseOptions.native` (GuideCore; with it off the golden parity is untouched). `recents` is the App Switcher shortcut; the other two have no keyboard shortcut and the Hands refuse them (`notSupported`). The device gate treats `press recents` like any acting `press`: with an unknown front app it is refused (spec 9.4 lets only `open`, `press home` and show verbs run then). Widening that to recents is the owner's call.
- **The GateToken clock** (question 3 above, answered). The 1,500 ms of the click token count from the moment the Actor issues the `GateToken`, which is its final judgement on the newest frame, a few milliseconds before `perform`, as 9.5 says ("issue a GateToken ... move; then ... younger than 1,500 ms"). `GateToken.issuedAtMs` carries it; `ActionScope.issuedAtMs` hands it to `ClickSequence`. An action with no time starts the clock at the move, as in I13. A tap that needs many corrections can run out of time: the safe side.
- **Signature.** `app|role|name|risk|opens|idName` (driver.md section 11); on an OCR row risk, opens and idName are empty. The approval compare also allows 24 px of jitter.
- **Pay and credentials.** Refused (`perm:pay`, `perm:credentials`) unless "allow with board button" is on; then the only channel is the board's button, and no number is shown. Both also need the app's `pay` capability for pay.
- **Start.** A Drive run needs a paired, connected, armed board with a mouse, a calibration, a live broadcast with a frame under 5 s old, a passed self-test, the accepted disclosure, the provider allowed and the kill switch off. A Dry-run needs everything but the board and the calibration (it moves nothing).
- **`open`** names only a declared app or home (Spotlight opens anything; an undeclared name is `perm:app`).
- **Touch confirmation** is not offered until `touchDistinguishable` (9.7 item 7) is on; the Live Activity has only Stop.
- **Frames** go to the model never in I14 (the model gets the OCR table only; a blocked screen gets no text at all).

Device items added: OCR cost per frame at 720 px (9.7 item 4), whether AssistiveTouch's pointer is tracked at the extension's hash policy, the Live Activity layouts, Control Center toggle, speech while the app is in the background (item 5), the 24 s confirmation on the Lock Screen.


Phases I12 (BridgeKit, `ios/Packages/BridgeKit/README.md`) to I15 are all written but not finished; I16 is documents.

## Phase I15: fast path and workflows (written but not finished: completion waits for the owner's 9.7 hardware go/no-go)

`Sources/ControllerKit/Workflow/`, `Fast/`, `Perf/`. Device side: `ios/ControllerApp/Intents`, `ControllerPrefill.swift`, `Views/WorkflowsView.swift`, `Workflows/FileWorkflowFiles.swift`, `ios/Controller/Hands/ShortcutsLauncher.swift`.

| What | Where | Rule it holds |
|---|---|---|
| The workflow format (4.11) | `Workflow`, `WorkflowCodec`, `StepLine` | at most 40 steps, 5 inputs, 300-character lines, 40-character names, 30 stored; canonical JSON (members in the spec's order); unknown members refused; an import is marked imported and gets a **new id** |
| `{{inputs}}` that cannot inject a verb | `Placeholders`, `StepLine.parse`, `DriveSession.makeCommand` | `{{key}}` only inside the quoted text of `type`; replaced in the argument of the already parsed command, once; a value is one clean line of at most 300 characters and is never parsed |
| Steps by visible name | `StepLine`, `DriveSession.resolve` | `tap "Name"` (also `double`, `long`, `focus`): the folded name equals, or else uniquely contains, a row of the live OCR table; none or several stops the run. No `#N`, no coordinates, no `drag` |
| `wait`, `waitfor "text" MS`, `expect "text"` | `StepLine`, `WorkflowRun.swift` | `waitfor` at most 30,000 ms (default 3,000), `wait` at most 10,000 ms; `expect` reads the live table now and stops the run on failure; a blocked screen ends the run |
| Replay through the same gates | `DriveSession.runWorkflow` | each acting step goes to `DriveActor.process` (gate, device gate, confirmation, re-judgement, Hands); no stored approval; the 3-confirmation limit applies; Drive by default, Dry-run on request |
| The app it was recorded in | `runWorkflow` | another app in front stops the run: "This step was recorded in X". `open` and `press home|recents` are exempt |
| Only the person starts one | `WorkflowStart` (`voice`, `appTouch`), `WorkflowVoice` | a source scan (`FastPathTests`) fails if an intent, widget, notification, broadcast or the package's other files can create one |
| Imported is not the person's words | `runWorkflow` | an imported workflow runs with the model's origin, so every text it types is shown and flagged; the person's own typed text is not asked about beyond the ask level |
| Save what just ran | `DriveSession.ranSteps`, `WorkflowRecorder` | only commands the Actor reported as run; unnamed targets, sideways scrolls, drags and `{{` in typed text refuse the save; only words the person said can become inputs |
| Fast path for `open` | `ShortcutFastPath`, `ShortcutBindingStore`, `ShortcutURL` | a Shortcut the person bound to a declared app, tried before Spotlight, reached only from `HidBridgeHands.perform` after the Actor allowed the `open`; believed only if the screen changed by 30% and reads as the app; the one URL is `shortcuts://run-shortcut?name=<encoded>` |
| Intents and Shortcuts | `PrefillInbox`, `CommonAction`, `ControllerIntents.swift` | they only fill the task field or pick a workflow (open the app, read once, five minutes); the person taps Run. Stop is the only one that needs no tap |
| The perf log (9.6) | `PerfLog`, `PerfEntry`, `PerfStage` | five stages; an entry is `{stage, ms, ok}` and nothing else; local only; the newest 200; off switch; no text, app name or screen content |

Decisions and consequences:

- **Three confirmations per run, ask level Every action.** With the default level every acting step asks, so a workflow of more than three acting steps stops at the fourth ("asked 3 times"). That is the spec's rule and it is kept; *When it matters* (after the owner's numbers exist) lets ordinary steps run unasked. The owner decides whether workflows should get a larger limit on iPhone.
- **Format details the spec leaves open:** `createdAt` is integer milliseconds; the ids are `[a-z0-9-]{1,40}`; `app` is a declared app's id or `home`; an `open` step carries the app it opens, a `press home` step carries `home`. Android should read and write the same file: it has no workflow code yet.
- **The instant matcher has no phrase for the App Switcher**, so there is no "recents" common action; a model can still plan `press recents`.
- **Speech starts workflows only without inputs.** "run <name>" starts a workflow with no inputs; one with inputs is selected and the inputs are typed.
- **Workflows replay by name, not by position,** so a screen that moved still works and a screen that lost the text stops.

Owner and device items added: whether `UIApplication.open("shortcuts://...")` runs from the background (9.7 item 5 territory); the speed of the Shortcut route against Spotlight (9.6: under 300 ms); how many workflow steps finish under 1 s at 5 frames a second (the settle wait after each step is one frame); the Live Activity and Siri phrasing of the Prepare actions.

## Phase I16: hardening and submission pack (controller)

The documents are `ios/submission/CONTROLLER-SETUP-GUIDE.md` (the board and AssistiveTouch, step by step, for the person), `CONTROLLER-REVIEW.md` (review notes and the pre-submission question for App Review), `CONTROLLER-INVARIANTS.md` (H1 to H6 and the tests that hold them: see the table there), the controller and board sections of `docs/DEVICE-TEST-CHECKLIST.md` and the controller addendum of `docs/PENTEST-SCOPE.md`. `HardeningTests` fails if a test named in the invariants table does not exist, if a document loses a part, or if the guide app's targets pick up controller code.

| Invariant | Held by (one of several; the full list is in `ios/submission/CONTROLLER-INVARIANTS.md`) |
|---|---|
| H1 command needs a valid code and the next counter | firmware `test_session.c::test_counter_must_be_exactly_last_plus_one`, BridgeKit `SafetyTests.testTamperedFramesAreNeverAccepted` |
| H2 the stop latches, only the board re-arms | firmware `test_latch.c::test_no_authentic_frame_of_any_opcode_and_shape_leaves_stopped`, BridgeKit `LinkTests.testStopFromTheAppEndsTheConnectionForGood` |
| H3 everything released within 100 ms | firmware `test_state.c::test_stop_releases_everything_in_the_same_call_without_waiting_for_pacing`, `test_heartbeat_timeout_is_exactly_1500_ms` |
| H4 no Wi-Fi, no OTA, no stored macros | `HardeningTests.testTheBoardHasOneApplicationSlotAndNoOverTheAirPartition`, `testTheProtocolHasNoOpcodeThatStoresSchedulesOrRepeatsInput` |
| H5 no typing on a blocked screen, no pasteboard for text not cleared | `TypingTests.testNoTypingAndNoPasteboardOnAScreenWithAPasswordOrPaymentMarker`, `testTextTheUserDidNotClearNeverReachesThePasteboard` |
| H6 nothing sent while a confirmation is pending; pay only by the board button | `GuardTests.testNothingIsSentWhileTheAppsOwnConfirmationIsPending`, `ConfirmationTests.testAPayConfirmationIsAnsweredOnlyByTheBoardButton` |

What I16 cannot do: nothing in it has an App Review answer, a board or an iPhone behind it; those are the owner's items (9.7 item 9, the checklist rows C1 to C24 and B1 to B14).

## Rules added by the security review of I10 to I16

Each has a regression test in `Tests/ControllerKitTests/SecurityReviewI16Tests.swift` or GateKit's file of the same name.

| Rule | Where |
|---|---|
| The blocked-screen rule reads **every** text of the frame, also the rows past the 120-row cap, the part of a name past 80 characters and boxes the recogniser was not sure of (`OcrTable.unlisted`, `texts`). The model's table stays capped | GateKit `OcrLayout`, `OcrTypes` |
| A click needs a pointer that was **seen to follow** a move of the board in the same action (at least 24 px, as commanded); found on the target with no such move, it is nudged 30 px in a random direction first. A drawing does not follow | `MovePlanner.move` |
| No click when a second pointer-like shape is next to the pointer on the verified frame | `PointerTracker.candidates`, `PointerSensor.lookalikes`, `ClickSequence.arrive` |
| `tap X Y` reaches the Hands as the row (or bare spot) the Actor judged, so text and place are checked like any element | `DriveActor.judge` (`bound`) |
| While Updraft itself is not in the background no other app is believed to be in front, its frames do not feed the belief, and coming to the front ends a belief | `FrontAppTracker.setOwnAppInFront`, `DriveCoordinator` |
| After the person answered, a judgement that carries a reason they were not shown, or that the channel they used may not answer (pay, credentials: the board's button), ends the step as "the screen changed" | `DriveActor.covered` |
| Text the person did not write is typed only up to 120 characters a step (`limit:type-length`, not terminal), and the confirmation and the Live Activity show all of it | `DriveActor.maxShownTypeChars`, `DriveActivityContent` |
| The confirmation is spoken (never its number). The number is never one that the spoken sentence contains, and hearing such a number is not an answer | `DriveSession.confirmationSpeech`, `ConfirmationBroker.open`, `SpokenNumber.mentioned` |
| Words of an utterance that were heard before the confirmation opened or while Updraft spoke are dropped from the front of its later reports; the app calls `utteranceEnded` on the recogniser's final result | `ConfirmationBroker.heard` |
| The model is shown the OCR table only of a believed, declared app that has `read`; otherwise it gets the "not shown" sentence | `DriveSession.mayShowScreen`, `ActPrompt.turn(unreadable:)` |

Left open, with the reason, in the review's report: Spotlight and the front-app belief can still be imitated by an app that draws the right words (9.4: declared, not verified); the text *near* a target is judged at the gate and not hashed again at the click; a paste can be swapped by the app in front between the write and Cmd-V; an oscillating drawing can follow a nudge by luck (about one direction in four, and the timing); a rogue radio that relays the link pairing (protocol section 9 item 8).

## Spoken sentences (REALTIME-VOICE-SPEC, phase I-S2)

`ClauseStream` (GateKit) cuts a sentence into clauses; `ClauseDriver` (`Voice/`) is the one place that turns its events into the calls that exist: `DriveSession.runClause` (the clause door, `Drive/ClauseDoor.swift`) for a local clause, `DriveSession.run(task:prelude:)` for the part that needs the model, `stop` and the confirmation's "no" for a control word. It makes no command line and no `GatedAction`.

| Rule | Where |
|---|---|
| A clause heard before the end of the sentence runs only if it is a scroll, `clear`, `press back`, `press home` or (with the setting) `open` of a declared, enabled, non-sensitive app, **and** the gate's verdict is plainly `run`, now and again just before the action. Anything else waits for the final: no confirmation from a partial, no refusal recorded, nothing sent to the board | `DriveSession.earlyAllowed`, `earlyOpenAllowed`, `DriveActor.process(streamed:)` |
| With the default ask level every action asks, so nothing runs early until the owner unlocks *When it matters* | `DriveSettings`, spec 6.3 |
| Nothing commits while a confirmation is up, a run that is not the driver's is going, or the controller is not ready; the final is then dropped and says why | `ClauseDriver.refreshHold` (R12) |
| The clauses of one sentence share the three confirmations; a new sentence starts over | `runClause(firstOfUtterance:)`, `runCore(fresh:)` |
| A scroll that waited for the final does not become the memory of "again" | `InstantMatcher.restore(lastScroll:)` |
| A result of a recognition that ended is dropped before anything reads it | `ClauseDriver.acceptGeneration`, `SpeechRecognizerController.generation` (R10) |
| Stop and cancel also count as the last clause of a longer sentence ("scroll down, stop"), not while Updraft speaks; a cancel word answers a confirmation no, else stops the run; `StopWords` stays as it was | `DriveSession.heard`, `SpokenControls` |
| Sentences are cut in English only until the other lists have a native reviewer; elsewhere, or with the setting off, a sentence is one task at the end | `ClauseDriver.reviewedLanguages` (K2) |

## The account hold (docs/ACCOUNTS-SPEC.md section 5, phase IA4)

`ActionHold` is one yes or no, "an account screen is open", set by the app from the account latch and read by the Actor (first check, again just before the
action), `DriveSession.runCore` (no run starts: `blocked: sign-in open`), the clause door (a streamed clause waits), `ClauseDriver.refreshHold` (`.hold(why: "latch")`)
and `ConfirmationBroker` (an "allow" is turned into a cancel; declining stays possible). `StopReason.accountScreen` is the stop the app uses before the latch is granted.
This package knows no account type and imports no account module (a source scan in `AccountHoldTests` checks it).
