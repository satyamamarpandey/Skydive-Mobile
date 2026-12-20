# The driver contract (Eyes, Hands, Driver, Surface)

Normative text for both implementations: Kotlin (`android/core`, package `dev.updraft.core.driver` and `dev.updraft.core.agent`) and
Swift (`GuideCore`, written in phase I8 and I14). The spec behind it is `docs/NATIVE-APPS-SPEC.md` 3.1, 6, 7.2 and 9.4. Where this
file and the code disagree, fix the code or change this file in the same commit. Status: written in phase A4; the Kotlin side is
built and tested (the act side in phase A8), the Swift side follows this text.

## 1. Why there is a seam

The planner, the gate, the voice loop and the workflow format are the same on every platform. What differs is how the screen is read
and how input is made. That is one seam of two small interfaces, `Eyes` and `Hands`, wrapped in a `Driver`, and a `Surface` that the
planner talks to (the PWA's `Surface` of `ARCHITECTURE.md` 2.1, built on a driver).

| Driver | Eyes | Hands | Fidelity | Front app |
|---|---|---|---|---|
| Android | `AccessibilityEyes` (node tree) | `AccessibilityHands` (node actions, gestures, global actions) | `TREE` | `Known` |
| iPhone guide | `BroadcastEyes` (frames; OCR from I11) | `NullHands` (no capability; `perform` returns unsupported) | `PIXELS`, then `OCR` | `Unknown` |
| iPhone controller | `BroadcastEyes` + OCR + pointer tracker | `HidBridgeHands` (section 9) | `OCR` | `Believed` at best |
| Tests | `ReplayEyes` | `RecordingHands` | any | scripted |

## 2. The interfaces

```kotlin
enum class Fidelity { TREE, OCR, PIXELS }
sealed interface FrontApp { Known(id) | Believed(id) | Unknown }       // Unknown has the empty id: the gate fails closed on it
enum class HandCap { TAP, TEXT, KEYS, SCROLL, GLOBAL, LAUNCH }

interface Eyes {
  val fidelity: Fidelity
  suspend fun observe(): Observation            // the raw screen (+ a frame only if policy allows)
  fun resolve(cmd: Command): Target?            // live, now
  fun frontApp(): FrontApp                      // live, never cached
  fun focused(): Target?
}
interface Hands {
  val capabilities: Set<HandCap>
  suspend fun perform(action: GatedAction): ActionResult   // never decides; throws while a confirmation is pending (A5)
  fun stop()                                               // takes effect within 100 ms, also mid-gesture
}
class Driver(val eyes: Eyes, val hands: Hands)

interface Surface {                              // what the planner loop (`Agent`) calls
  val gateSurface: policy.Surface?               // the value of `ctx.surface` handed to the ported gate (section 4)
  val fidelity: Fidelity
  val deviceGate: DeviceGate?                    // the platform stage (section 4)
  val registry: AppRegistry                      // installed apps and categories; PracticeRegistry in tests
  suspend fun snapshot(): Screen                 // RAW. The model only ever gets ModelView.of(snapshot, policy, registry)
  fun currentApp(): FrontApp                     // live, queried now, never cached
  fun resolve(cmd: Command): Target?
  fun focused(): Target?
  suspend fun execute(cmd: Command, token: GateToken, opts: ExecOpts): ExecResult
  suspend fun image(reason: ImageReason): Frame? // null when policy or the OS says no
  suspend fun home()
}
```

A `Target` is an element row (the same JSON-backed row as the element table: `id role name x y w h` plus the optional flags `app`,
`risk`, `opens`, `sens`, `secure`, `idName`, `preview`, `draft`, `enterRisk`, `sends`, `focused`, `dialog`, `value`).

## 3. Rules that hold for every driver

1. **No public constructor for an action.** `GatedAction` is built only by the Actor (a subclass of `ActorBase`, the one place that
   has the `protected gated(...)` factory) from a `GateToken`. `GateToken` has an internal constructor in the core and is issued
   only by the planner loop after the gate said run (or confirm and the person allowed it). A test scans the sources for both.
2. **Fidelity and the front app are inputs to `deviceGate`.** Lower fidelity and a less certain front app can only make a verdict
   stricter (spec 9.4). `FrontApp.Unknown` has the empty id, so the ported gate refuses (`perm:policy`) on it.
3. **`Hands` never decides.** A remote or hardware `Hands` executes; the stop and the confirmation live on the phone the person is
   holding.
4. **The model sees the model view.** `snapshot()` is raw (it may hold rows the model must not read). The loop reduces it with
   `ModelView.of` before anything is formatted or compared. Nothing that leaves the process, and nothing the model can probe, is
   computed from the raw screen.
5. **Stop.** `Hands.stop()` and the loop's `stop()` work at any time, also while paused and while a confirmation is pending, need
   no network and no model.

## 4. Duties of `deviceGate` (the part A8 must write)

The ported gate runs first and is the PWA's algorithm unchanged. `deviceGate` runs after it and can only make the verdict
stricter: `run` to `confirm` or `refuse`, `confirm` to `refuse`, nothing else. The loop enforces that with `DeviceGate.combine`
whatever the platform stage returns (a unit test checks it over 10,000 random pairs). A refusal whose code starts with `perm:` ends
the run like any permission refusal.

What the platform stage receives (`DeviceContext`): the command, the base verdict, `fidelity`, `frontApp` (with its certainty), the
registry, the user's task text, the **origin** of the command (`USER` for instant commands and numbers the person said, `MODEL` for
everything the model wrote), the live target and the focused element.

`combine` keeps the base action exactly as above, but where both verdicts are confirmations it also keeps the device stage's reasons (those whose
code the base does not already carry, and the base's capability before the device's), so a restriction such as "touch only" (6.4) or "only the
board's button confirms this" (spec 9.4, H6) survives the ported gate's own confirmation. Kotlin `DeviceGate.combine` and Swift
`DeviceGates.combine` have the same rule since A8 and the same random-pair test (10,000 pairs; also: no reason of either side is lost).

### 4.1 The E22 hand-over (A3 note 2)

The ported gate asks about a control with no structural safety label only when `ctx.surface == PHONE` (rule E22 of `ARCHITECTURE.md`
5.5: "on the phone surface an actionable target without a structural risk label never runs without a confirmation"). That is the
practice sandbox's rule and it is stricter than the native one on purpose of the PWA's invariant I12.

On a real device the surface passes `gateSurface = null`, so the ported gate does **not** apply E22. `deviceGate` therefore MUST add
the narrowed rule of spec 6.3 itself, with these exact semantics:

| Situation | Every action | When it matters | Hands-free session |
|---|---|---|---|
| A nameless actionable control (no name, no `idName`) chosen by the **model** | ask | ask | ask |
| The same control chosen by the **user** by number ("click 2", origin `USER`) | ask | run | run |
| Any other acting command in a normal app with `act` | ask | run | run |

Everything the table does not list keeps the base verdict. In sensitive apps and on any driver whose fidelity is below `TREE`, every
acting command confirms (invariant I12a). A driver that passes `PHONE` instead of null (the practice sandbox, test fakes) gets E22 from
the ported gate and needs none of this.

The other platform rules `deviceGate` owns: app categories and protected surfaces (6.2), cross-app text (6.5), the credential-screen
rule, secure rows, the ask levels (6.3), iPhone blocked screens (9.4).

### 4.2 The observe verbs (A3 note 1)

`waitfor "text" MS`, `expect "text"` and `look` read the screen and change nothing, so they need no capability and run in Drive and
Dry-run (Guide and screenshots refuse them). They compare **only against the policy-filtered model view** (`ModelView.namesOnScreen`):
a row the model may not read has no name in that view, so a plan cannot probe for hidden content by waiting for it. A driver never
implements these verbs; the loop does, through `snapshot()` and the model view. `waitfor` polls every 100 ms up to its limit
(at most 30,000 ms); a timeout or a failed `expect` ends the run (`stopped: ...`) and drops the rest of the turn. `look` asks for a
frame on the next turn only (`image(LOOK)`); the frame rules of 4.12 live in the driver's `image`.

## 5. The settle hook

The PWA waited a fixed `pace` after a command. The loop now calls `Settle.settle(cmd, result)` instead, once per batch (not between
commands that arrive together), after an acting command with its `ExecResult`, and with `null` after a show verb or a dry-run step.
A driver supplies a hook that waits for accessibility events (or an OCR frame) to quiet down; `Settle.pace(ms)` is the old fixed wait
and `Settle.none` waits for nothing.

## 6. What a driver must do with the token

`execute(cmd, token, opts)` receives the token the loop issued **right after** the final gate and the live re-resolve (nothing awaits
between them). The Actor then checks it again against the live screen immediately before acting (spec 6.6): package and window id,
node signature (`app|role|name|risk|opens|idName`; `idName` is empty on a driver that has none, so a PWA or OCR row compares as before), bounds, policy revision, a 400 ms deadline; any mismatch means nothing happens and the
result is "the screen changed". `opts.reveal` says whether the result text may echo content (read is on for the front app);
`opts.canEnter(app)` says whether an app may be entered (the post-condition: an app that was entered without permission sends the
phone home and ends the run as `contained`).

## 7. Swift notes

`GuideCore` mirrors the names above (`Eyes`, `Hands`, `Driver`, `Surface`, `Fidelity`, `FrontApp`, `GateToken`). Swift has no
`internal` constructor across modules for a class used by an extension target, so `GatedAction.init` is `fileprivate` inside the
`GuideCore` module and the one factory is on `ActorBase`. `NullHands.perform` returns `unsupported`; the guide app cannot act.
Golden parity for `instant` and `prompt` is replayed by `swift test` from the same `shared/golden` files.

## 8. What the Android reader adds to a `Screen` (phase A7)

`Screen` has two flags the driver sets and the model view passes on: `credential` (a password field is on screen, or the window is known
secure: every name and value is already `[hidden]` in the rows, no frame may be taken, `type` is refused) and `truncated` (a node, row,
character or time budget was hit). A screen of an app that is not permitted, of a protected surface or of a locked or sleeping phone has
no rows at all, and the reader did not parse it. The launcher table holds only the icons of apps that are on (`opens` = the package, `app` =
`home`). A row may carry `covered` (the centre lies under another window that is above the app's window): the Actor refuses a gesture there.

## 9. What the Android act side adds (phase A8)

Written in `dev.updraft.core.act` (pure, tested on the JVM) and `ActionExecutor.kt` of the app (the only file that calls the OS to act).

- **One Actor.** `Actor : ActorBase` is the only caller of `Hands.perform` and the only code that makes a `GatedAction`. `execute` is serial (a mutex), and
  while a confirmation is pending (`ActorState.AWAITING_USER`, set by `ActorUi` around the one call that shows it) both the Actor and the hands throw (A5).
- **The token is bound to a resolution.** `GateToken` has no window id or bounds, because the planner loop cannot see windows. `DeviceSurface.resolve`
  records a `Resolution` (package, window id, app, the row's bounds, the finer signature of the row and of the focused field) for exactly that command
  object; it is single use. `AccessibilityHands.perform` re-reads the screen, finds the row again and compares: deadline, policy revision, package,
  window id, front app = `token.app`, `signature(row) == token.signature` (it carries `idName` since the review of section 11), bounds
  within 4 px, `node.refresh()`, the focused field for `type` and `press`. Any mismatch: `ExecResult(false, "the screen changed")` and nothing runs.
- **Rows with a hidden name** (read is off): the model's `#N` row has `name:"[hidden]"`; `ScreenReader.resolveIn` finds the live row by role, app and
  position (4 px) and returns the raw row, which the gate and the token use. The model never sees it. Because the model then acts blind, `deviceGate`
  asks (`hidden-target`) whenever the **model** chose such a row, by `#N` or by a point; the person is shown the real name and decides. Chosen by the
  person by number it follows the ask level. A name (`tap "Name"`) is never matched against a row the model view hides. See section 11.
- **Targets.** `tap`/`double`/`long` at a point resolve to the smallest actionable row under the point (so the ported gate judges what the tap would hit);
  a point with no row is a nameless tap (asks when the model chose it).
- **Gestures** (`HitTest`): the topmost window at the start, middle and end must be the token's window; a protected surface or a secure window under any
  point refuses, topmost or not; two windows on one layer fail closed. `AccessibilityWindowInfo` does not expose `FLAG_SECURE`: see section 10. A covered
  row (A7's `covered`) refuses click, long press, focus and double tap, by node action and by gesture. On the launcher only icons of permitted apps can be
  tapped; a drag is refused there.
- **Text.** `type` appends (`ACTION_SET_TEXT` with current text + new text; a line break is `IME_ENTER` between parts), falls back to the input method
  (API 33). Never on a credential screen, into a password or secure node, or on the launcher. `space` and `backspace` on a credential screen are refused by the
  gate (`perm:secure-screen`) and every editing key by the hands. `open` takes a label only; the registry names the package; a package name, intent or URL
  matches no label. There is no key for lock, power or screenshot, and no clipboard action.
- **`NativeDeviceGate`** is `deviceGate` of 4.1 and 4.2: refusals `perm:protected`, `perm:secure-screen` (terminal), `mode:no-model-drive` (play); asks
  `sensitive-app`, `credential-screen`, `low-fidelity`, `uncertain-app`, `nameless-control` (model: always; person: only at *Every action*), `ask-level`,
  `cross-app-text` (text the model wrote after something sensitive was read in another app, or a URL). `DeviceReasons.touchOnly` names the confirmations a
  voice may not answer. Hands-free loosening (6.3 right column) is not here: it is the confirmation UI's, in A9, and it cannot loosen what is touch only.
- **Flavors.** `play` builds the surface with `modelMayAct = false`: a command with origin `MODEL` is refused unless the base verdict is a dry run, and in
  Drive the session's model stream is empty. Only `ModelDriveSession` (`src/full`) builds with true; a test scans for the literal.
- **Settle.** `EventSettle`: 120 ms quiet, at most 600 ms (1,500 after `open`); nothing after a show verb or a dry-run step.
- **Containment.** The planner loop's backstop calls `Surface.home()`, which is `AccessibilityHands.containHome()`: the one move with no token. It does
  nothing but `GLOBAL_ACTION_HOME`, and nothing on a locked phone. A scan checks it.

## 10. Frames and secure windows (note for A12)

`AccessibilityWindowInfo` has no `FLAG_SECURE`, so `UiWindow.secure` is false until something learns better. `DeviceSurface.image` therefore asks the
OS and treats `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` (`ScreenshotSource.ERROR_SECURE_WINDOW`, 6, pinned against the SDK constant by a test) as final: the
window id goes into `SecureWindows`, the reader sees it as a credential screen from then on (`AndroidUiWindows(secureProbe = secure::isSecure)`), and the
request is never repeated while the mark lives. A mark is refreshed every time the window is asked about (every read of the screen in front), so a
secure window that stays in front stays secure; it ends 10 minutes after the window was last looked at. A frame that was taken counts as reading that app
for the cross-app rule (`readFrom`), whatever the table held. No frame is attempted for a credential screen, the launcher, a sensitive or protected app, an app with `read` off, or while the
screen-capture switch is off. A12 supplies the `ScreenshotSource` (`takeScreenshotOfWindow`), must map every failure through `ScreenshotSource.failure`, and
must not add a path to a frame that bypasses `DeviceSurface.image` (the recording and the model frame use the same rules).

## 11. Rules added by the security review of A6 to A8

Each has a regression test in `android/core/src/test/.../act/SecurityReviewA8Test.kt` or `SecurityReviewA8SeamsTest.kt` (and the app's `AndroidAdaptersTest`,
`WorldFeedAndServiceTest`). A Swift driver that gains the same abilities follows the same rules.

1. **What the model may not read it may not learn.** With `read` off: a `sens` row has no name in the model view; the dialog title is left out of the
   table; a name is matched only against rows the view shows by name; `waitfor` and `expect` compare with the view only (4.2). A model-chosen target
   that is hidden asks (`hidden-target`, every level; a voice may answer it unless another reason is touch only). The one thing a refusal can still tell a
   plan about a hidden row is that the app lacks the capability the row needs, and that refusal ends the run.
2. **The launcher** is the one default home app. A tap on its icon row is `launch(opens)` through the registry; the node is never clicked. Long press,
   focus and drag are refused there. A package that is protected, listed sensitive or marked sensitive is never the launcher.
3. **An unread screen takes nothing but `press home`.** `ReaderSnapshot.unread` says why a table is empty on purpose; `deviceGate` refuses
   `perm:protected` for a protected surface found by its markers inside a package that is only sensitive.
4. **The input method is checked as its own target** (`KeyInput.target()`: package and input type of the editor). Not the package in front, a password
   type, a credential screen or no answer: nothing is committed, no key is sent, no editor action is made.
5. **One signature**: `app|role|name|risk|opens|idName`, used for the token, for the approval compare and for finding a row again.
6. **Windows.** Only an accessibility overlay of Updraft's own package whose id Updraft listed is looked through by the hit-test. A window on the same
   layer as the app's covers a row (nobody can say which is on top), as it already refused a gesture.
7. **Consent.** `WorldFeed` publishes no world until the stored settings hold consent to the current disclosure text (spec 7.7).
8. **With `read` off a row labelled `credentials` asks by touch** (the dialog title that carried the words is withheld there, so the ported gate
   cannot find them itself).

## 12. What the overlay and the kill switch add (phase A9)

- **`Utterance`** is the only way a run starts: `Agent.run(Utterance)` is public, the string overload is `internal` to the core. Only the person's voice or touch in Updraft's UI may call `Utterance.spoken/typed` (scan). The tile, notification actions, volume keys and Stop pill hold a `StopControl` (`stop`, `pause`, `off`) and cannot start a run or carry text (A14).
- **Number commands** ("show numbers", "click N", "confirm N", 14 languages, `NumberCommands`) are looked at before the instant grammars through `NumberResolver`; "click N" becomes `tap #id` run as the person's own words through the normal gate. A session that cannot find the row again renumbers and acts on nothing. Rows whose names the model may not read are numbered too (names stay hidden).
- **Confirmation**: Allow only while the Actor is `AwaitingUser`, after the 700 ms arm delay, by a real unobscured touch (`ButtonGuard`) or the unspoken two-digit number (never for `DeviceReasons.touchOnly`, never while Updraft speaks; three wrong cancel). 24 s timeout, Stop, pause, revoke all complete with "no". A hands-free session answers only what `ConfirmPolicy.handsFreeMayAnswer` lists.
- **Ink layer** is looked through by the hit-test and by the reader with the same `InkLayer.isInk` test (own package, accessibility-overlay type, id listed by Updraft).

## 13. What voice adds (phase A10)

- **One way to start a run.** `HostLink.start(Utterance)` of the service host. The ask box (a screen: `Utterance.typed`) and the voice code (`VoiceController`: `Utterance.spoken`) are the only makers of an `Utterance`; scans in `:core` (`UtteranceTest`) and `:app` (`KillSurfacesTest`, `VoiceScansTest`) enforce it. The `full` flavor builds a `ModelDriveSession`, `play` a standard session (`RunSessions`, one per flavor).
- **Stop and cancel by voice** (`SpokenControl`, 14 languages, whole utterance only) are matched on partial results, also while Updraft speaks: a stop ends the run; a cancel answers a pending confirmation with no, also when the pill is touch only, and otherwise ends a run that is going. They can only end something, so the own-speech discard does not apply to them. "confirm N" is discarded while Updraft speaks and is never an early command.
- **Early commands** (`EarlyMatcher`): scroll, page, again, clear run on the partial at once; back, home, "show/hide numbers" and "click N" run when the partial has stayed unchanged for 150 ms; nothing that opens, types or presses.
- **Audio** lives in `AudioHub` only: 80 ms frames, a 1.5 s in-memory ring, four sink kinds (ring, recogniser, VAD, wake word); no file, socket or encoder in the voice code (scans). The recogniser gets the hub's audio through the in-memory pipe of `EXTRA_AUDIO_SOURCE`; if it refuses, the hub lets go and the recogniser opens the microphone itself.
- **The microphone service** starts only with a one-time `StartPermit` that a touch (the switch, the ask box mic, the pill mic) granted; boot, intents, schedules, the wake word, the model, workflows, the tile and notification actions cannot grant one.
- **Speech** is `SpokenText.say` (600 characters, only when the app in front allows `read`) or `SpokenText.catalog`; nothing else can be given to the `Speaker`.

## 14. What the wake word, frames and recording add (phases A11 and A12)

- **Wake word.** `WakeWordEngine` only scores 80 ms frames; a detection is a `WakeEvent` (a time, no text) and the one thing `WakeController` does with it is call a `ListenOpener` with no argument and no result: listening opens as `ListenOrigin.WAKE_WORD`, and what is said next is a fresh utterance that the person's words start (A10). It trims the hub's ring to the newest 8 frames (640 ms), so speech from before the phrase is not replayed to the recogniser. It never starts the microphone service (`StartTrigger.WAKE_WORD` cannot get a permit) and it pauses with battery saver, with the screen off or the phone locked (unless the person allowed it), and while the recogniser has the microphone. The setting exists only for a verified model set (`models.lock.json`, three SHA-256 values) **and** an engine; this build has neither, so it is absent from the screens.
- **Frames for the model** (`DeviceSurface.image`): in addition to section 10, no frame while the display is off or the phone is locked; the capture switch is checked before the screen is read; at most one request a second reaches the OS (`ShotLimiter`, shared with the person's own screenshot; a refusal by policy does not use it); a frame is 1,024 px on the long side, JPEG quality 70, in memory. `FramePolicy.autoReason` says when the planner asks by itself (fewer than 3 named actionable rows, more than 40% of the window under nameless rows, a Guide task), on a native surface only; the surface still decides.
- **The person's own screenshot** (`DeviceSurface.userShot`, "take a screenshot" in 14 languages, matched only on an `Utterance` at the service host's run entry, before any planner or model): full PNG to the private cache, never to a model, refused for a locked or sleeping phone, credential screens, secure windows, protected surfaces and sensitive apps; the `read` and capture switches are about the model and do not apply.
- **Recording** (`RecordRequest.fromTouch`, only in a screen; `RecordingController`): the system consent dialog every time (a protected surface, section 11 rule 3 applies), 1 to 30 s, no audio, a foreground service of type `mediaProjection` behind a one-time `RecordPermit`, stops by itself at the length, when the display goes off or the phone locks, on Stop and on revoke. The file (like a screenshot) lives only in `cacheDir/captures` (one at a time), is deleted by the person, 2 minutes after a share, 10 minutes after it was made, at start-up and on revoke, and is shared only through the non-exported `FileProvider`.

## 15. What workflows and follow-up memory add (phase A13)

- **The file is shared with iOS, byte for byte.** `android/core/.../workflow/WorkflowCodec.kt` and `ios/.../ControllerKit/Workflow/WorkflowCodec.swift` write the same canonical JSON and refuse the same files; `shared/fixtures/workflows/` holds the cases (see its README). A change to either codec changes a fixture first. A step is **one line of the cross-platform subset**: `tap|double|long|focus "Name"`, `type "text"` (the one place `{{key}}` may appear), `open "App"`, `press KEY`, `scroll up|down [PX]`, `wait MS`, `waitfor "text" MS`, `expect "text"`. No `#N`, no coordinates, no `drag`. `app` is a package name (Android), a declared app id (iOS) or `home`; a file of the other platform can be imported, read and edited, and runs only if every app it names is on this phone.
- **One way to start one.** `WorkflowStart` is to a workflow what `Utterance` is to a run: private constructor, `touched(...)` for the screens of the app (a tap on Run in Updraft's own UI), `fromSpoken(...)` internal to the core and reached only through `WorkflowVoice.match`, which takes an `Utterance` whose source is the person's voice. `Agent.runWorkflow` takes nothing else. An intent, tile, notification action, volume key, opened file, share, schedule or model reply cannot make one (scans in `WorkflowStartTest` and `WorkflowSourceScansTest`). A typed sentence "run x" is an ordinary task. By voice only a workflow **with no inputs that the person made themselves** starts; one with inputs, or an imported one, is opened in Updraft and started by a tap after its steps were shown.
- **Every step is an ordinary command.** `runWorkflow` calls the same `handle` as the planner loop, one step at a time, so the ported gate, `deviceGate`, the confirmation (every risky step asks every time; a workflow stores no approval; at most 3 confirmations a run), the re-judgement and the token all apply. A step runs only while the app it was recorded in is in front (`workflow:app`); `open` and `press home|recents` are exempt. `{{key}}` is replaced in the argument of the already parsed `type` command, once; the value is never parsed.
- **Origin.** A workflow acts as the person's own commands (`Origin.USER`), so it works in `play`; a workflow with `imported: true` acts as `Origin.IMPORTED`: it acts in every flavor, but the rules that distrust an author who is not the person (a nameless or hidden control, text that was not said, a URL typed after a cross-app read) apply to it as to the model. The text that counts as "said" for an imported workflow is the values the person typed for it and nothing else: its
  name is the file's, not the person's (section 16 rule 11).
- **Save what I just did.** `Agent.ranSteps` is filled only when the Actor reported the hands did the command (`ExecResult.ok`), never by a dry run, a refusal or a model line that did not run; a step with no visible name, a sideways scroll, a drag or a `{{` in typed text refuses the save; only words contained in the person's own task can become inputs.
- **Follow-up memory** (`FollowUpMemory`): last 6 `(task, done summary, notes)`, 5 minutes after the last finished task, in memory only, shown to the model as data on the first turn of the next task. Cleared by every Stop (`KillSwitch.stop`, which Revoke all calls), by a screen that is off or locked (polled every second by the service host: there is no receiver), and by a provider, model or endpoint change. `Agent.lastRun` (what "save what I just did" reads) is forgotten with it.

## 16. Rules added by the security review of A9 to A15

Each has a regression test in `android/core/src/test/.../review/ReviewA15*Test.kt` or `android/app/src/test/.../review/ReviewA15*Test.kt` (and
`RealtimeHostTest`). A Swift driver that gains the same abilities follows the same rules.

1. **An utterance that overlapped Updraft's own speech is not the person's.** The discard of section 13 is per utterance, not per instant: once Updraft
   spoke while a recognition was open, every partial, every stable-text ending and the final result of that recognition are dropped, also when they arrive
   after the speech and its tail are over or after a barge-in cut it. When the speech is over that recognition is cancelled and a new one starts. Stop
   and cancel are still honoured throughout (they only end something). Without this the model's `say` text came back as `Utterance.spoken`: a task, an
   instant command of the person, a workflow start, or a guess at the confirmation number.
2. **A realtime session has no task.** The provider's "user said" event is a message of the provider's server about a microphone that also hears the
   model's voice; it is never the person's own words to the gate. `Agent.runToolLines` runs with an empty task: every text a realtime model types is
   "written by the model", the cross-app rule and the address rule (spec 6.5) apply to all of it, and the pill says so. The transcript is used for two
   things only: the spoken stop and cancel (they only end something) and to open a new turn for the tool-call count.
3. **Tool calls.** At most 4 `act` calls a turn and 60 a conversation. A turn is opened by a non-empty transcript or by a touch, not by the provider's
   "speech started". Each call is at most 14 commands; the three confirmations span the conversation.
4. **A frame is one window.** Where the OS can only take a picture of the whole display (API 31 to 33), the picture is cut to the window the rules of
   4.12 were checked for, and every window on the same layer or above that is not that app's own application window is painted black: another app, the
   keyboard, a heads-up notification, the status bar, a picture-in-picture, Updraft's own pills (`FrameMasks`). The window list is read before and after
   the capture and both are applied; if the window in front is gone, moved or the picture has another size there is no picture. The same holds for the
   person's own screenshot. Stated residual: a window the OS does not list, and another app showing through a see-through window of the app in front.
5. **Follow-up memory carries the cross-app rule.** A run that is shown the follow-up memory starts with the `readFrom` set of the runs before it
   (`DeviceSurface.newRun(followsUp = true)`); the set is emptied by the first run that is shown no memory (after Stop, a lock, five quiet minutes, a
   provider change).
6. **A live conversation is Running.** The service is in the Running state from the start of a realtime session to its end: the volume-key kill switch
   and the "Stop" notification are there, as for a run. A touch outside Updraft's windows pauses (and so ends the session) while the model's commands
   are being carried out, and only silences the model otherwise.
7. **Updraft's own screens drop a touch that came through another app's window** (`FLAG_WINDOW_IS_OBSCURED`), as the pills do: a permission switch, a
   workflow's Run, Talk live, Record and Download count only when the person could see what they touched.
8. **The whole press of Allow lies after the arm delay**: a touch that went down before the 700 ms were over is not an answer, however long it is held.
   The number on the pill comes from `SecureRandom`.
9. **A hands-free session ends when the phone slept.** The lock rule is measured by a timer that stops with the screen: a gap of more than five minutes
   between two ticks, or a lock seen more than five minutes before the current tick, ends the session whatever the phone looks like now. What the
   session announces is the verb alone when the app in front may not be read (4.8).
10. **An on-device helper gives one command line for a task.** On every later turn of the same task the model is not asked and the task ends; a model
    that has not passed the evaluation for its exact pack never plans, one line a turn or otherwise.
11. **The name of an imported workflow is not the person's words** (section 15): only the values the person typed are.
