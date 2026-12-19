# ControllerKit

The iPhone controller's Hands (docs/NATIVE-APPS-SPEC.md 12.4, phase I13): `HidBridgeHands` turns an allowed command into what the HID bridge board can do.

**Status: written but not finished. Completion waits for the owner's 9.7 hardware go/no-go.** Everything here is complete as code and as far as a simulated pointer, board and broadcast can test it on Linux. Nothing has moved a real pointer. Pure Swift (Foundation, GuideCore, GateKit, BridgeKit); no UIKit, Vision or CoreBluetooth. Not linked by the guide app: only the test bundle links it (`scripts/native/ios-validate.mjs`, check 6). The one piece of device code, the pasteboard, is `ios/Controller/Hands/UIPasteboardWriter.swift`.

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
