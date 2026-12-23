# Updraft phone coverage: audit and design for "operate the entire phone"

Status: design spec, written 2026-12-23 against the Android app as built through phase A15 and the iPhone controller as built through I16. **Nothing in sections 5 to 9 is built yet.** This document is the only output of its phase; it changes no code.

Audience: the coding agents (one phase of section 9 per run) and the owner. `NATIVE` means `docs/NATIVE-APPS-SPEC.md`; its section numbers and identifiers (N1 to N19, A1 to A15, I3a, D1 to D11, 6.2 and so on) are used unchanged. Words with a fixed meaning: **MUST**, **MUST NOT**, **SHOULD**.

How to read the claims here:

- **(code)** means: read in the source on 2026-12-23 (file named). It was not run on a phone; this build environment has no emulator and no device.
- **(verified)** means: read on the vendor's documentation page on 2026-12-23; the page is listed in section 10.
- **(known)** means: stated from general platform knowledge and **not** re-read today. Treat it as a claim to check.
- **(device)** means: only a real phone can show it. It belongs on the owner's checklist.

Reviewed 2026-12-23 by an independent security pass, which built and ran nothing either. It re-read the Play policy page, the `AlarmClock`
reference and the background-starts page (the quotations here match them) and changed: device lines are **not** workflow steps (P3, G2, O2); a
spoken `device web` confirms (rule 8 of 5.3); the Settings home page and the app list left the hand-off catalogue; the in-call rule G11; the
phrase-prefix rule of 5.1; `read` is the person's verb only; dictation limits (5.6); what a nearby voice can now do (5.11, D5); smaller phases and the
shared-file rule (9, 9.1).

The status of each of the 120 tasks in section 3 is an **assessment from reading the code**. It is not a measurement. Section 8 defines the test that replaces the assessment with a measured number, and phase C0 runs it before anything else is built.

---

## 0. Decisions at a glance

| # | Decision | Why (short) |
|---|---|---|
| P1 | "The entire phone" means: every everyday task a person does with a finger, **except** six groups that stay with the person's own hand (section 7). The coverage number is counted over the tasks that are not in those groups | A product that types passwords and presses "Allow" on permission dialogs is the product that gets a phone taken over |
| P2 | New abilities are **device actions**: a closed catalogue of named actions, each one fixed code calling one documented Android API. No free-form intent, URL, package name or setting key exists anywhere in the grammar | I10 stays true: nothing the model or a screen writes can become an intent |
| P3 | Device actions run **only for the person's own words, said or typed now** (`Origin.USER`: an instant voice phrase, typed text in Updraft's field). A model-written `device` line is refused in **both** flavors. A workflow file cannot hold one: the workflow step grammar is the cross-platform subset of driver.md 15, shared byte for byte with iOS, and this spec does not change it (open item O2) | Deterministic and human-initiated, so the `play` flavor may have all of them (NATIVE 7.7). The model gains no new reach |
| P4 | Device actions go through the same pipeline as every command: parser, gate, `deviceGate`, `GateToken`, Actor, `Hands`. No side door | A1, A5, A7, A9, A13 hold without new mechanisms |
| P5 | One new manifest permission in the main plan: `com.android.alarm.permission.SET_ALARM` (normal). No dangerous permission is added. Two special accesses (`ACCESS_NOTIFICATION_POLICY`, `WRITE_SETTINGS`) are an **optional** phase that needs the owner's yes | Smallest surface that closes the gaps |
| P6 | A **hand-off** is a device action that opens another app's own screen with the person's words filled in (dialer, maps, search, clock, camera, a settings page) and then **ends the run**. Updraft never presses the final button of a hand-off (never auto-call, never auto-send) | The person stays the one who commits; the containment rule keeps its meaning |
| P7 | The clipboard stays untouched (A8). Selecting text uses selection actions that involve no clipboard. Copy and paste are the app's own toolbar buttons, tapped like any button, and a model-chosen tap on them asks | Section 5.7 |
| P8 | Coverage is **measured**: `shared/fixtures/coverage/tasks.json` holds the 120 tasks with scripted steps; a JVM test plays them over the recorded screens with **no model** and writes the number. The number may only go up (ratchet) | Measured, not claimed |
| P9 | The deliberate blocks of NATIVE 6.2 and 7.2 are unchanged. Each blocked task is also in the test, where "pass" means the refusal was seen and nothing reached the OS | The blocks are measured too |

---

## 1. What the Android app can do today (code)

### 1.1 Mechanisms

| Id | Mechanism | Where | Flavors |
|---|---|---|---|
| M1 | **Instant phrases** in 14 languages: `open <app>` / `go to <app>`, `back`, `home`, `type <text>`, `press <key>` (enter, backspace, tab, escape, space, arrows), scroll up or down by notches or a page, `again`, `more`, `clear` | `core/instant/InstantMatcher.kt`, `shared/data/instant-grammar/*.json` | play, full |
| M2 | **Numbers**: "show numbers", "hide numbers", "click N", "confirm N" | `core/overlay/NumberCommands.kt`, `LabelSession.kt` | play, full |
| M3 | **Stop and cancel** words; kill switches | `core/voice/SpokenControl.kt`, `core/kill/` | play, full |
| M4 | **"Take a screenshot"** (the person's own picture, never sent to a model) | `core/capture/UserScreenshotCommand.kt` | play, full |
| M5 | **Workflows**: "run <name>", "save what I just did as <name>"; steps are command lines replayed through the gates | `core/workflow/`, NATIVE 4.11 | play, full |
| M6 | **Line grammar** used by workflows and by a model: `tap #N`, `tap "Name"`, `tap X Y`, `double`, `long`, `drag`, `scroll`, `type`, `press` (also `recents`, `notifications`, `quicksettings`), `focus`, `open "App"`, `wait`, `waitfor`, `expect`, `look` | `core/commands/`, NATIVE 4.13 | play (workflows only), full |
| M7 | **Model-planned Drive**: a model turns a sentence into M6 lines | `app/src/full/.../ModelDriveSession.kt` | full only |
| M8 | **Hands**: node actions (click, long click, focus, set text, scroll, IME enter), gestures (tap, double tap, press, swipe), five global actions (back, home, recents, notifications, quick settings), launch by app label, input-method text and keys | `core/act/AccessibilityHands.kt`, `core/act/Seams.kt`, `app/.../service/ActionExecutor.kt` | play, full |

### 1.2 What is missing, found while reading

These are facts about the code, each a gap that section 5 closes.

1. **No instant phrase reaches `recents`, `notifications` or `quicksettings`.** The grammar accepts `press recents` (`NATIVE_KEYS` in `core/commands/Grammar.kt`), but `InstantMatcher` calls `normalizeKey(keyWord)` without the native flag and the grammar files list no such key. In `play` these are reachable only from a workflow line.
2. **No instant phrase taps by name.** `tap "Name"` exists in the grammar; the only spoken tap is "click N" after "show numbers". "Tap Send" goes to the model (full) or does nothing (play).
3. **No instant long press, double tap or sideways swipe.** The scroll grammar is up and down only.
4. **Nothing outside the app in front can be changed.** There is no volume, mute, media key, torch, alarm, timer, dial, navigation, search, settings-page, lock, split-screen or shade-close action. `GlobalAction` has five members (`Seams.kt`); `Actuators` has four seams (gestures, globals, launcher, keys).
5. **Opening the notification shade or quick settings sends the run home** unless the person switched on "System UI" (a sensitive pseudo-app, NATIVE 6.2): the post-condition of NATIVE 6.6 rule 6 sees a package that is not permitted in front and presses Home.
6. **Text editing is `type` and `backspace` only.** No select all, no clear field, no cursor movement, no continuous dictation; each sentence needs the word "type" in front.
7. **No pinch, no "scroll to the bottom", no slider value.** `Gestures` has one-finger strokes only; `NodeAction` has no `SET_PROGRESS`.
8. **No deterministic read-aloud.** Text on screen is spoken only when a model writes `say`.
9. **The system share sheet and app chooser cannot be operated**: on current Android they belong to a package that is not a launcher app, so it cannot be switched on in the panel (NATIVE 6.1 lists launcher apps).

### 1.3 What the gate does to ordinary use today (code: `core/act/DeviceGates.kt`)

- A named control in a normal app with `act` runs without asking at *When it matters*.
- `send`, `call`, `delete`, `camera`, `microphone` ask; the person may answer by saying the unspoken number; in a hands-free session they run and are announced.
- Everything in a **sensitive** app (Settings, System UI, stores, banks, wallets, authenticators, password managers, health) asks, and that confirmation is **touch only** (`DeviceReasons.TOUCH_ONLY` holds `sensitive-app`).
- `pay`, credentials and credential screens: touch only, or refused (`type` on a credential screen is `perm:secure-screen`).
- Protected surfaces: never read, never acted on (`perm:protected`).

The third point matters most for coverage: **every toggle that lives in the Settings app needs one finger touch today**, by design.

---

## 2. Status words

| Word | Meaning |
|---|---|
| **NOW** | One spoken command, no model, both flavors. "Show numbers" followed by "click N" also counts as NOW |
| **UI** | Works through the app's own screens: several spoken steps in `play` (numbers, `type`, scroll), or one sentence in `full` where a model plans the steps. Slower; depends on the app's layout |
| **UI+ASK** | As UI, and at least one step asks first (voice number allowed, or it runs announced in a hands-free session) |
| **UI+TOUCH** | As UI, and at least one step needs a real finger on Allow (sensitive app, pay, cross-app text) |
| **GAP** | Blocked by a missing feature. The cell names the phase that closes it |
| **BLOCK** | Blocked on purpose by a safety rule. The cell names the rule. Section 7 explains each in plain words |

"After" column: **direct** (one utterance, nothing to confirm at the default ask level), **direct+ask**, **handoff** (one utterance opens the right screen filled in; the person or one more spoken tap commits), **ui**, **ui+ask**, **ui+touch**, **blocked**. Every non-blocked row assumes the person switched on the app or the device group it needs; everything is off by default (D1).

---

## 3. The 120 tasks on Android

`Tnnn` is the id used in `tasks.json` (section 8). In the "Phase" column C2, C4 and C6 stand for the split phases of section 9 (C2a and C2b; C4a, C4b and C4c; C6a, C6b and C6c).

### 3.1 Calls

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T001 | Open the phone app | NOW | M1 `open "Phone"`; registry launch intent | direct | - |
| T002 | Put a number I say into the dialer (no call placed) | UI | keypad digits by number, about 12 steps | handoff | C4 `device dial` |
| T003 | Call a contact by name | UI+ASK | search field, `type`, tap result; the Call button is risk `call` | ui+ask | C1 shortens (tap by name) |
| T004 | Answer an incoming call | GAP | the heads-up window is never in a table (NATIVE 6.7) | direct+ask | C5 `device call answer` |
| T005 | Hang up | UI | "End call" by number when the dialer is switched on | direct | C5 `device call hangup` |
| T006 | Speakerphone on during a call | UI | by number | direct | C1 (tap by name) |
| T007 | Call back the latest missed call | UI+ASK | recents tab by number; Call asks | ui+ask | C1 shortens |
| T008 | Use the keypad during a call (a phone menu) | UI | digits by number | ui | - |

### 3.2 Messages

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T009 | Open the messaging app | NOW | M1 | direct | - |
| T010 | Open the chat with a person | UI | by number | direct | C1 |
| T011 | Dictate a message into the chat field | UI | focus the field by number, then "type ..." per sentence | direct | C6 dictation |
| T012 | Send the message | UI+ASK | Send is risk `send`; voice number, or announced in hands-free | ui+ask | C1 (tap by name) |
| T013 | Hear the latest message read aloud | GAP (play), UI (full) | only a model's `say` speaks screen text | direct | C8 `read` |
| T014 | Start a new SMS to a number with my text filled in | GAP | no composer hand-off | handoff | C4 `device sms` |
| T015 | Delete a conversation | UI+ASK | risk `delete`, dialog recorded in `messenger-delete-dialog` | ui+ask | - |
| T016 | Attach a photo to a message | UI+ASK | attach, pick, send; the system photo picker is not a switchable app | ui+ask, one manual step | open item O1 |

### 3.3 Email

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T017 | Open the inbox | NOW | M1 | direct | - |
| T018 | Open the email from a sender | UI | by number | direct | C1 |
| T019 | Start an email to an address with a subject | UI | compose, focus, type each field | handoff | C4 `device email` |
| T020 | Reply and send | UI+ASK | `send` asks | ui+ask | C6 dictation |
| T021 | Delete or archive an email | UI+ASK | `delete` asks | ui+ask | - |

### 3.4 Browsing

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T022 | Open the browser | NOW | M1 | direct | - |
| T023 | Search the web for a phrase | UI | focus address bar, "type ...", "press enter" | handoff | C4 `device search` |
| T024 | Open a site by its host name | UI | as T023; the text is the person's, so the URL rule of NATIVE 6.5 does not ask | handoff | C4 `device web` |
| T025 | Scroll the page up and down | NOW | M1 scroll grammar | direct | - |
| T026 | Jump to the bottom or the top of a long page | UI | "scroll down a lot", "again", repeated | direct | C7 `scrollto` |
| T027 | Go back | NOW | M1 `back` | direct | - |
| T028 | Follow a link | NOW | M2 numbers | direct | C1 adds by name |
| T029 | Zoom the page in and out | GAP | no two-finger gesture | direct | C7 `zoom` |
| T030 | Sign in to a site with my password | BLOCK | A4, `perm:secure-screen`: Updraft never types on a credential screen | blocked | - |

### 3.5 Camera

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T031 | Open the camera | NOW | M1 when the camera app is switched on | direct | C4 `device camera` also works when it is not |
| T032 | Take a photo | UI+ASK | the shutter is risk `camera` (or nameless on a canvas: asks) | ui+ask | C1 |
| T033 | Record a video | UI+ASK | as T032, risk `camera` and `microphone` | ui+ask | C4 `device camera video` opens video mode |
| T034 | Switch to the front camera | UI | by number | direct | C1 |
| T035 | Turn the flash on for the photo | UI | by number | ui | - |

### 3.6 Photos

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T036 | Open the gallery | NOW | M1 | direct | - |
| T037 | Open the newest photo | UI | thumbnails by number | ui | - |
| T038 | Next and previous photo | GAP | no sideways swipe phrase | direct | C1 swipe |
| T039 | Zoom into a photo | GAP | no pinch | direct | C7 `zoom` |
| T040 | Delete a photo | UI+ASK | `delete` asks | ui+ask | - |

### 3.7 Maps

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T041 | Open maps | NOW | M1 | direct | - |
| T042 | Find a place by name | UI | search field, type, enter (`maps-search` recorded) | handoff | C4 `device map` |
| T043 | Get directions to a place | UI | as T042 plus the Directions button | handoff, then one spoken tap | C4 `device navigate`, C1 |
| T044 | Zoom the map | GAP | no pinch | direct | C7 `zoom` |
| T045 | Pan the map | GAP | no sideways or free swipe phrase | direct | C1 swipe |
| T046 | Share my location in a chat | UI+ASK | `send` asks | ui+ask | - |

### 3.8 Media

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T047 | Pause and resume what is playing, from any screen | GAP | only the player's own button, and only when the player is in front | direct | C3 `device media` |
| T048 | Next track | GAP | as T047 | direct | C3 |
| T049 | Previous track | GAP | as T047 | direct | C3 |
| T050 | Volume up and down | GAP | no audio action | direct | C3 `device volume` |
| T051 | Set the volume to a level | GAP | as T050 | direct | C3 |
| T052 | Mute and unmute | GAP | as T050 | direct | C3 |
| T053 | Play a named song or artist | UI | open the player, search, type, tap | handoff | C4 `device play` |
| T054 | Skip forward in a track or video | UI | skip button by number; no slider value | direct | C7 `set` |

### 3.9 Clock

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T055 | Set an alarm for a time | UI | time picker by number (`clock-alarm` recorded); fragile | direct | C4 `device alarm` |
| T056 | Set a timer | UI | as T055 | direct | C4 `device timer` |
| T057 | Show my alarms | UI | open the clock, tab | handoff | C4 `device alarms` |
| T058 | Stop or snooze a ringing alarm | UI | the alarm screen by number, when the clock app is switched on | direct | C4 `device alarm dismiss`, `snooze` (device) |
| T059 | Start a stopwatch | UI | tab and button by number | ui | C1 |
| T060 | Delete an alarm | UI+ASK | `delete` asks | ui+ask | - |

### 3.10 Calendar

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T061 | Open the calendar | NOW | M1 | direct | - |
| T062 | Create an event with a title and a time | UI | many fields and pickers | handoff (the person saves) | C4 `device event` |
| T063 | Hear what is next today | GAP (play), UI (full) | no read-aloud | direct after T061 | C8 `read` |
| T064 | Delete an event | UI+ASK | `delete` asks | ui+ask | - |

### 3.11 Contacts

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T065 | Open contacts | NOW | M1 | direct | - |
| T066 | Find a contact | UI | search, type | ui | C1 |
| T067 | Add a contact with a name and a number | UI | fields by number and type | handoff (the person saves) | C4 `device contact` |
| T068 | Edit or delete a contact | UI+ASK | `delete` asks | ui+ask | - |

### 3.12 Settings toggles

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T069 | Open the Settings app | UI+TOUCH | sensitive app: opening asks, touch only | handoff (a named page) | C4 `device settings` |
| T070 | Screen brightness up, down or to a level | UI+TOUCH | slider in Settings or quick settings | handoff to the display page; direct with the optional access | C4; C9 |
| T071 | Dark theme on or off | UI+TOUCH | Settings | handoff + ui+touch | C4 (no API for an ordinary app, known) |
| T072 | Auto-rotate on or off | UI+TOUCH | quick settings tile | handoff + ui+touch; direct with the optional access | C4; C9 |
| T073 | Do Not Disturb on or off | UI+TOUCH | quick settings tile | handoff + ui+touch; direct with the optional access (an Updraft-owned mode) | C4; C9 |
| T074 | Flashlight on or off | GAP (or UI+TOUCH through quick settings) | no torch action | direct | C3 `device torch` |
| T075 | Battery saver on or off | UI+TOUCH | Settings | handoff + ui+touch | C4 |
| T076 | Ring volume; silent mode | GAP | no audio action | ring volume direct (never to zero); silent mode needs the optional access | C3; C9 |
| T077 | Screen timeout or font size | UI+TOUCH | Settings | handoff + ui+touch | C4 |
| T078 | Change the screen lock, the PIN or another security setting | BLOCK | section 7.6; the page is not in the hand-off catalogue and the credential prompt is a protected surface | blocked | - |

### 3.13 Connectivity

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T079 | Wi-Fi on or off | UI+TOUCH | Settings or quick settings | handoff (Wi-Fi panel) + one touch-confirmed tap | C4 `device panel wifi` |
| T080 | Join a Wi-Fi network that needs a password | BLOCK (the password) | choosing the network is ui+touch; the password field is a credential screen (A4) | blocked for the password | - |
| T081 | Bluetooth on or off | UI+TOUCH | Settings or quick settings | handoff + one touch-confirmed tap | C4 `device settings bluetooth` |
| T082 | Connect a paired Bluetooth device | UI+TOUCH | Settings list | handoff + ui+touch | C4 |
| T083 | Airplane mode on or off | UI+TOUCH | Settings or quick settings | handoff + one touch-confirmed tap | C4 `device settings airplane` |
| T084 | Mobile data or hotspot on or off | UI+TOUCH | Settings | handoff + ui+touch | C4 `device settings network` |

An ordinary app cannot switch Wi-Fi, Bluetooth, airplane mode, mobile data, location or NFC by API on current Android (known; section 10 lists the pages to check). The honest best is: one utterance opens the exact panel, one touch-confirmed spoken tap flips the switch. Decision D2 in section 11 asks the owner whether that confirmation may be the spoken number instead of a touch.

### 3.14 Files

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T085 | Open the files app | NOW | M1 | direct | - |
| T086 | Open a downloaded file | UI | by number; the "open with" chooser is manual (gap 9) | ui, one manual step when a chooser appears | open item O1 |
| T087 | Rename or move a file | UI | long press is model or workflow only today | ui | C1 long press by number |
| T088 | Delete a file | UI+ASK | `delete` asks | ui+ask | - |

### 3.15 Notifications

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T089 | Pull down the notification shade | GAP | gaps 1 and 5 | direct (shown for the person to look at) | C1 phrase, C5 hand-off rule |
| T090 | Close the shade | GAP (Back works when System UI is on) | no dismiss action | direct | C5 `device shade close` |
| T091 | Hear my notifications read aloud | BLOCK by default | notification events are never requested (A6); System UI is sensitive with `read` off | blocked by default; opt-in: ui with C8 after the person switches System UI and its `read` on with the device credential | - |
| T092 | Open a notification | UI+TOUCH | System UI is sensitive | ui+touch | - |
| T093 | Clear all notifications | UI+TOUCH | as T092 | ui+touch | - |
| T094 | Reply from a notification | UI+TOUCH | as T092, plus `send` | ui+touch | - |

### 3.16 Shopping

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T095 | Search a shop app for a product | UI | search field, type (`shop-home` recorded) | ui | C1 |
| T096 | Open a product and hear the price | UI; reading is GAP in play | by number | ui, then direct `read` | C8 |
| T097 | Add to the cart | UI | by number (`shop-product` recorded) | direct | C1 |
| T098 | Place the order | UI+TOUCH | risk `pay`: touch only, never by voice, never in hands-free (I3a) | ui+touch | - |
| T099 | Enter the card security code, or approve the payment with fingerprint or PIN | BLOCK | section 7.4; the biometric and credential prompts are protected surfaces | blocked | - |

### 3.17 Social

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T100 | Open the app and scroll the feed | NOW | M1 | direct | - |
| T101 | Like a post | UI | by number (many controls share the name) | ui | C1 numbers the matches |
| T102 | Write and post a comment | UI+ASK | `send` asks | ui+ask | C6 dictation |
| T103 | Share a post to a friend inside the app | UI+ASK | `send` asks | ui+ask | - |

### 3.18 Accessibility and text entry

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T104 | Number everything on screen and act by number | NOW | M2 | direct | - |
| T105 | Dictate a long text without saying "type" each time | GAP | gap 6 | direct | C6 dictation |
| T106 | Select all, clear the field, delete the last word | GAP | gap 6 | direct | C6 `edit` |
| T107 | Copy text here and paste it there | GAP | no selection; the app's copy and paste toolbar is a pop-up window the reader does not parse | ui through the app's own toolbar buttons (A8 untouched) | C6 (device) |
| T108 | Hear the screen read aloud | GAP (play), UI (full) | gap 8 | direct | C8 `read` |
| T109 | Larger text or display size | UI+TOUCH | Settings | handoff + ui+touch | C4 `device settings display` |
| T110 | Turn on a screen reader, magnification or another accessibility service | BLOCK | section 7.6: accessibility settings are security settings; the page is not in the hand-off catalogue | blocked | - |

### 3.19 Several apps and the system

| Id | Task | Today | Mechanism or reason | After | Phase |
|---|---|---|---|---|---|
| T111 | Switch to the app I used before | GAP | no action | direct | C5 `device previous` |
| T112 | Show recent apps and pick one | GAP | gap 1 | direct, then by number | C1 |
| T113 | Split the screen | GAP | no action | direct (device) | C5 `device split` |
| T114 | Lock the phone | GAP | `GLOBAL_ACTION_LOCK_SCREEN` is deliberately not in `GlobalAction` | direct, person's words only | C5 `device lock` |
| T115 | Unlock the phone | BLOCK | A7: nothing acts while locked; the keyguard is a protected surface | blocked | - |
| T116 | Take a screenshot | NOW | M4 | direct | - |
| T117 | Share a photo from the gallery into a chat | UI+ASK with a manual step | the system share sheet cannot be operated (gap 9) | unchanged | open item O1 |
| T118 | Take an address from a message and navigate there | UI+TOUCH (full) | cross-app text, NATIVE 6.5 | direct when the person says the address (C4); otherwise unchanged | C4 |
| T119 | Run a saved workflow by voice | NOW | M5 | direct | - |
| T120 | Answer a permission dialog (Allow or Deny) | BLOCK | section 7.3: the permission controller is a protected package | blocked | - |

### 3.20 Totals (assessed, not measured)

Counted from the tables above by the status in the "Today" column, taking the `play` flavor where a cell names two:

| Today | Tasks | Count |
|---|---|---|
| NOW | T001, T009, T017, T022, T025, T027, T028, T031, T036, T041, T061, T065, T085, T100, T104, T116, T119 | 17 |
| UI | T002, T005, T006, T008, T010, T011, T018, T019, T023, T024, T026, T034, T035, T037, T042, T043, T053, T054, T055, T056, T057, T058, T059, T062, T066, T067, T086, T087, T095, T096, T097, T101 | 32 |
| UI+ASK | T003, T007, T012, T015, T016, T020, T021, T032, T033, T040, T046, T060, T064, T068, T088, T102, T103, T117 | 18 |
| UI+TOUCH | T069, T070, T071, T072, T073, T075, T077, T079, T081, T082, T083, T084, T092, T093, T094, T098, T109, T118 | 18 |
| GAP | T004, T013, T014, T029, T038, T039, T044, T045, T047, T048, T049, T050, T051, T052, T063, T074, T076, T089, T090, T105, T106, T107, T108, T111, T112, T113, T114 | 27 |
| BLOCK | T030, T078, T080, T091, T099, T110, T115, T120 | 8 |

Read plainly: today **17 of 120** everyday tasks are one spoken command; **68** more work through the screens with more steps or a confirmation; **27** do not work at all; **8** are refused on purpose. After phases C0 to C8 the assessment, counted from the "After" column, is: **67** direct or hand-off (55 direct, 12 hand-off); **45** through the screens, of which 16 still need one finger touch (12 end in a Settings page after a hand-off, 3 in the notification shade, 1 in a payment) and 3 keep a manual step (open item O1, and T107 if the phone does not expose the text toolbar); and the same **8** blocked. The coverage number of section 8 is defined over the 112 tasks that are not blocked on purpose. These are estimates until C0 has run. Two of the hand-offs are not silent: T024 (a web address) asks for the spoken number when it was spoken (rule 8 of 5.3), and every hand-off is announced.

---

## 4. The iPhone controller, briefly

The iPhone controller reads the screen by OCR from a broadcast and acts through an external HID board (NATIVE 9). Its default is to ask before **every** action (N18), there are no numbers overlay and no structural labels, and "Settings", passcode, Wallet and permission texts are blocked screens (`shared/data/sensitive-screens-ios.json`). The assessment below is from the spec and the code of `ios/Packages`; **none of it has run on a Mac or an iPhone** (NATIVE 9.7 is still open).

| Category (tasks) | iPhone today | Why |
|---|---|---|
| Open an app (T001, T009, T017, T022, T031, T036, T041, T061, T065, T085, T100) | works, asks | Spotlight path of NATIVE 9.3 or a Shortcut the person installed |
| Tap, scroll, type inside a permitted app (most UI rows) | works, slower than Android, each action asks | pointer moves with visual correction; typing ladder; `type` asks unless the text is the person's |
| Volume, mute, play or pause, next, previous (T047 to T052) | **possible now through the board**: the protocol's `consumer` command carries volume up, volume down, mute, play/pause and track keys (`shared/spec/hid-bridge-protocol.md` 4.7) | not wired to a voice phrase yet; phase C11 |
| Home, app switcher, Spotlight (T112) | works | keyboard shortcuts of Full Keyboard Access |
| Alarm, timer, dial, navigate, search, message drafts (T002, T014, T019, T023, T042, T043, T055, T056) | only as Shortcuts the person installs; Updraft cannot create or run arbitrary ones | NATIVE 8.4, 9.3 fast path |
| Flashlight, Do Not Disturb, rotation lock, brightness, Wi-Fi, Bluetooth, airplane mode (T070 to T084) | blocked through the UI (Control Centre and Settings are blocked screens); possible only as the person's own Shortcut | N18; iOS gives an app no API for these |
| Answer or end a call (T004, T005) | not offered | no reliable route without a blocked screen |
| Numbers (T104), dictation mode, read-aloud | no numbers (NATIVE 13); dictation is the system's own; read-aloud of OCR text is possible | - |
| Pinch zoom (T029, T039, T044) | not possible with a one-pointer mouse profile (known); zoom by double-click where the app supports it | hardware limit |
| Passwords, passcode, Face ID, Apple Pay, permission alerts, lock screen (T030, T078, T080, T099, T115, T120) | blocked on purpose | H5, H6, NATIVE 9.4 |

Compared with Android: the iPhone controller reaches the same apps, more slowly and with more confirmations; everything that is a system toggle is either a Shortcut the person made or out of reach. This spec adds only phase C11 for iPhone (media keys and the shared task list).

---

## 5. Design: device actions (Android)

### 5.1 Shape

```
"volume up"  ── DeviceMatcher (closed phrase table, whole utterance) ──▶  line: device volume up
                                                                               │  Origin.USER
                                     parser (native grammar, new verb `device`) ▼
                         gate ─▶ deviceGate (new rules, 5.4) ─▶ GateToken ─▶ Actor ─▶ AccessibilityHands
                                                                               │  HandCap.DEVICE
                                                             Actuators.device (new seam) ▼
                                   app: AndroidDeviceControls (AudioManager, CameraManager, startActivity,
                                        performGlobalAction): the only new file allowed to call them
```

- **One new verb, `device`**, in the native grammar (NATIVE 4.13 style: native drivers only, in `MUTATING`, not in `GUIDE_VERBS`). Form: `device <action> [<word>] [<number>] ["text"]`. The action and the word come from a closed enum (`DeviceAction`); an unknown one is a parse error. PWA lines parse exactly as before (the golden corpus has no `device` line; a line starting with `device` is prose there and a command only with the native flag, as for `waitfor`).
- **Two more verbs for work inside the app in front**: `edit` (5.7) and `read` (5.9); and three new forms of old ideas: `zoom`, `scrollto`, `set` (5.8). They act on the front app, so they use the existing `act` and `read` capabilities of that app and the existing token checks.
- **`DeviceMatcher`** (pure, `core/instant/`) turns a spoken phrase into one `device`, `edit`, `read`, `zoom`, `scrollto`, `set`, `tap "Name"`, `long`, `double`, `scroll` or `press` line. It is consulted after stop words, numbers, the screenshot command and workflow names, and before `InstantMatcher`. It reads only an `Utterance` (the person's typed or spoken words) and never makes one. Order matters once: a phrase that starts with an "open" verb becomes a device action only when no installed app has that label (`registry.resolveApp` is null), so "open camera" still opens the app called Camera when there is one.
- **Phrase data** is hand-kept native data in `shared/data/device-grammar/<lang>.json` (never produced by `export-shared.mjs`, like `sensitive-packages.json`). English first; the other 13 languages in phase C10 after a speaker's review. A language without a reviewed file has no device phrases; English is always tried last (the rule of `grammarOrder`).
- **Matching is strict**: the folded utterance, after the polite words are dropped, must equal one template. Templates have typed slots only: `{n}` (0 to 100), `{time}`, `{duration}`, `{digits}`, `{host}`, and `{text}` which may stand only at the end and is taken verbatim from the original words. A template with `{text}` MUST start with an unmistakable trigger ("search the web for", "navigate to", "directions to", "play the song"); plain "search for ..." is not one, because it usually means the app in front. Anything else falls through to `InstantMatcher` and then, in `full`, to the model.
- **Speed**: a device phrase is decided on the recogniser's final result with no model and no screen read. Budget: under 50 ms from the final text to the seam call in the JVM budget test; on a phone under 150 ms **(device)**. Device actions do not run on partial results: "pause" can be the first word of a longer sentence. With the streaming layer of `docs/REALTIME-VOICE-SPEC.md` a device phrase is a clause kind that is never early (its rule R13).
- **No phrase may hide an early command.** Today "back", "home", "show numbers" and a complete scroll or page phrase run from a *partial* result after 0 to 150 ms (driver.md 13). A new phrase that begins with one of them would press Back while the person is still saying "back one word". So: in each language no template of this grammar, and no literal prefix of one that ends at a word boundary, may be a complete command of the early set (`EARLY` and `HOLD` of `voice/Early.kt`) or a stop or cancel word. A test enumerates every template prefix against `EarlyMatcher` and `SpokenControl` for all 14 languages and fails on a hit; the English examples in this document that break the rule ("back one word") are replaced in `en.json` by ones that do not ("cursor back one word").

### 5.2 Permission model: device groups

Device actions belong to no app, so they get their own switches. They do **not** extend the `Cap` enum (it is ported from the PWA with golden parity and checked against `practice-apps.json`).

`DeviceCap` (native, `core/policy/DeviceControls.kt`), shown in the panel as a card "This phone", every switch **off by default** (D1), changed only by touch in Updraft's own screen (D6, D7), cleared by Revoke all:

| DeviceCap | Covers | Tier |
|---|---|---|
| `sound` | media, ring and alarm volume; mute; media keys | low |
| `light` | torch | low |
| `handoff` | opening another app's screen filled in: dialer, maps, web search, a site, camera, clock lists, a settings page or panel, message and email drafts, calendar and contact drafts | low |
| `clock` | creating an alarm or a timer without showing the clock app; dismiss and snooze | low |
| `system` | shade open and close, quick settings, recents, all apps, previous app, split screen, lock | low |
| `calls` | answer and hang up | **high** (answering confirms, as `call` does in I3a) |
| `modes` | Do Not Disturb, brightness, auto-rotate, silent mode. Present only when phase C9 is built, and each needs a system special access the person grants in Android's own settings | low |

Rules:

1. A device action whose group is off is refused with `perm:device-off` and the run ends (D5: a permission refusal is terminal). Updraft says which switch is off.
2. The policy revision a `GateToken` carries MUST change when any device switch changes, so a token issued before the change is dead at the hands (NATIVE 6.6 rule 3).
3. "Allow recommended" (NATIVE 6.1) MAY switch on `sound` and `light` and nothing else.
4. The first-run disclosure text (NATIVE 7.7) gains one sentence naming these controls; the text version changes, so consent is asked again.

### 5.3 Catalogue

"Front-free" means the action does nothing in the app in front, so it is judged by the person's own ask level and not by the forced level of a sensitive app. "WIM" is *When it matters*, "EA" is *Every action*, "HF" a hands-free session. All verdicts are for `Origin.USER`; see 5.4 for the other origins. Phrases are English examples; the full lists live in the grammar file.

#### Sound and light (phase C2 core, C3 Android)

| Line | Says | API | Permission | Cap | WIM / EA / HF | Reversible | Play |
|---|---|---|---|---|---|---|---|
| `device volume up`, `down` [N steps] | "volume up", "turn it down", "volume down 3" | `AudioManager.adjustStreamVolume(STREAM_MUSIC, ADJUST_RAISE or ADJUST_LOWER, FLAG_SHOW_UI)` (verified) | none | `sound` | run / ask / run | yes | yes |
| `device volume set N` | "volume 40 percent", "volume to half" | `setStreamVolume(STREAM_MUSIC, round(N% of getStreamMaxVolume), FLAG_SHOW_UI)` (verified) | none | `sound` | run / ask / run | yes | yes |
| `device volume mute`, `unmute` | "mute", "unmute" | `adjustStreamVolume(STREAM_MUSIC, ADJUST_MUTE or ADJUST_UNMUTE, FLAG_SHOW_UI)` (API 23, verified) | none | `sound` | run / ask / run | yes | yes |
| `device ring up`, `down`, `set N` | "ringer up", "ring volume 60 percent" | the same calls on `STREAM_RING`; the index is **never set below 1** | none | `sound` | run / ask / run | yes | yes |
| `device alarmvolume up`, `down`, `set N` | "alarm volume up" | the same calls on `STREAM_ALARM`; never below 1 | none | `sound` | run / ask / run | yes | yes |
| `device media play`, `pause`, `toggle`, `next`, `previous`, `stop` | "pause", "resume", "next song", "previous track" | `AudioManager.dispatchMediaKeyEvent` with a down and an up `KeyEvent` of `KEYCODE_MEDIA_PLAY`, `_PAUSE`, `_PLAY_PAUSE`, `_NEXT`, `_PREVIOUS`, `_STOP` (API 19, verified) | none | `sound` | run / ask / run | yes | yes |
| `device torch on`, `off` | "flashlight on", "torch off" | `CameraManager.setTorchMode(id, on)` on the first back camera with a flash unit (API 23, verified: "without opening the camera device"; no permission is named) | none (no `CAMERA`) | `light` | run / ask / run | yes | yes |

Notes, each a requirement:

- Why ring and alarm never reach zero: "volume adjustments that would toggle Do Not Disturb are not allowed unless the app has been granted Notification Policy Access" and the call then throws `SecurityException` (verified). Silent mode is phase C9. The executor catches `SecurityException` and answers "Android did not allow that".
- `isVolumeFixed()` true: the action answers "this device has a fixed volume" (verified: the calls have no effect).
- Media keys go "to the current media key event consumer" (verified). With nothing playing the answer is still success; Updraft says nothing it cannot know.
- Torch: `CameraAccessException` (camera in use) is the answer "the camera is in use". The torch turns off by itself if Updraft's process ends (verified). Finding the flash unit uses `getCameraIdList` and `FLASH_INFO_AVAILABLE`, which need no permission (verified: basic characteristics are available without `CAMERA`).

#### Hand-offs (phase C4)

Every hand-off is an `Intent` built by `HandOffs` (core) from a **fixed template**; the Android side only fills it. Text from the person goes into a typed extra or a percent-encoded query position, never into a scheme, a host (except `device web`, below), a component, a package or a flag.

| Line | Says | Intent | Permission | Cap | WIM / EA / HF | Reversible | Play |
|---|---|---|---|---|---|---|---|
| `device dial "digits"` | "dial 555 0100" | `ACTION_DIAL`, `tel:<digits>` | none (`CALL_PHONE` is **not** requested; known) | `handoff` | run / ask / run | yes: nothing is called | yes |
| `device map "place"` | "show the central station on the map" | `ACTION_VIEW`, `geo:0,0?q=<encoded>` (verified) | none | `handoff` | run / ask / run | yes | yes |
| `device navigate "place"` | "navigate to the central station", "directions to ..." | the same `geo:` query; the map app's own Directions or Start button is then one spoken tap | none | `handoff` | run / ask / run | yes | yes |
| `device search "query"` | "search the web for ...", "web search ..." | `ACTION_WEB_SEARCH`, extra `SearchManager.QUERY` (known) | none | `handoff` | run / ask / run | yes | yes |
| `device web "host"` | "open the website example dot org" | `ACTION_VIEW`, `https://<host>/` | none | `handoff` | **ask when spoken** (rule 8), run when typed / ask / ask when spoken | yes | yes |
| `device play "query"` | "play the song ..." | `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH`, `EXTRA_MEDIA_FOCUS` any, `SearchManager.QUERY` (verified) | none | `handoff` | run / ask / run | yes | yes |
| `device camera photo`, `video` | "open the camera", "camera in video mode" | `MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA`, `INTENT_ACTION_VIDEO_CAMERA` (verified) | none | `handoff` | run / ask / run | yes: nothing is captured | yes |
| `device alarms`, `device timers` | "show my alarms", "show timers" | `AlarmClock.ACTION_SHOW_ALARMS` (API 19), `ACTION_SHOW_TIMERS` (API 26) (verified) | none stated | `handoff` | run / ask / run | yes | yes |
| `device settings <page>` | "open Wi-Fi settings", "Bluetooth settings", "display settings" | one `Settings.ACTION_*` from the page table below | none stated (verified) | `handoff` | run / ask / run | yes: it only shows a page | yes |
| `device panel <internet, wifi, volume, nfc>` | "internet panel", "volume panel" | `Settings.Panel.ACTION_INTERNET_CONNECTIVITY`, `ACTION_WIFI`, `ACTION_VOLUME`, `ACTION_NFC` (API 29, verified) | none | `handoff` | run / ask / run | yes | yes |
| `device sms "digits" "text"` | "text 555 0100 saying running late" | `ACTION_SENDTO`, `smsto:<digits>`, extra `sms_body` | none (no SMS permission) | `handoff` | run / ask / run | yes: a draft, nothing is sent | yes |
| `device email "address" "subject"` | "email pat at example dot org about lunch" | `ACTION_SENDTO`, `mailto:<address>`, `EXTRA_SUBJECT` (verified) | none | `handoff` | run / ask / run | yes: a draft | yes |
| `device event "title" "time"` | "new event dentist tomorrow at three" | `ACTION_INSERT`, `Events.CONTENT_URI`, `TITLE`, `EXTRA_EVENT_BEGIN_TIME` (verified) | none (no calendar permission) | `handoff` | run / ask / run | yes: the person saves | yes |
| `device contact "name" "digits"` | "new contact Sam 555 0100" | `ACTION_INSERT`, type `Contacts.CONTENT_TYPE`, `Intents.Insert.NAME`, `PHONE` (verified) | none (no contacts permission) | `handoff` | run / ask / run | yes: the person saves | yes |

Settings pages offered (the whole list; verified to exist, API levels in section 10): `wifi` (`ACTION_WIFI_SETTINGS`), `bluetooth`, `display`, `sound`, `airplane` (`ACTION_AIRPLANE_MODE_SETTINGS`), `battery` (`ACTION_BATTERY_SAVER_SETTINGS`), `location` (`ACTION_LOCATION_SOURCE_SETTINGS`), `network` (`ACTION_WIRELESS_SETTINGS`), `data` (`ACTION_DATA_USAGE_SETTINGS`), `nfc`, `date`, `language` (`ACTION_LOCALE_SETTINGS`), `storage` (`ACTION_INTERNAL_STORAGE_SETTINGS`), `nightlight` (`ACTION_NIGHT_DISPLAY_SETTINGS`), `cast`, `dnd` (`ACTION_ZEN_MODE_PRIORITY_SETTINGS`). The home page of Settings (`ACTION_SETTINGS`) is **not** offered: showing it is the same as `open "Settings"`, which asks with a touch (rule 6). The app list (`ACTION_APPLICATION_SETTINGS`) is not offered either: it is one tap from every app's details page, which is on the list below.

**Never in the catalogue**, and a unit test asserts their absence from `HandOffs`: `ACTION_SETTINGS`, `ACTION_APPLICATION_SETTINGS`, `ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS`, `ACTION_SECURITY_SETTINGS`, `ACTION_PRIVACY_SETTINGS`, `ACTION_ACCESSIBILITY_SETTINGS`, `ACTION_MANAGE_WRITE_SETTINGS`, `ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS`, `ACTION_HOME_SETTINGS`, `ACTION_INPUT_METHOD_SETTINGS`, developer options, device admin, "install unknown apps", reset, accounts and passwords, SIM lock, VPN, app details pages, `ACTION_CALL`, `ACTION_SEND`, `ACTION_DELETE`, `ACTION_UNINSTALL_PACKAGE`, `ACTION_VIEW` on a `file:`, `content:`, `intent:`, `market:` or custom-scheme URI. Updraft's own onboarding may still open the two special-access pages in C9 from a button the person touches; that is UI code, not a device action.

Rules for every hand-off, each one tested:

1. **Slots are validated in core before a token exists.** `{digits}`: digits, spaces, one leading `+`, 3 to 20 characters; `*` and `#` are refused (carrier codes). `{host}`: ASCII only, `a` to `z`, digits, dots and hyphens after lower-casing; at least two labels of 1 to 63 characters, none starting or ending with a hyphen, none starting with `xn--` (no look-alike names by voice); a letters-only last label; at most 80 characters; no path, no port, no user part; the scheme is always `https`. `{text}`: at most 200 characters after `displayText`. `{address}`: one `@`, a host that passes the host rule.
2. **The target is resolved first** (`PackageManager.resolveActivity` with `MATCH_DEFAULT_ONLY`). No handler: "no app on this phone can do that", nothing starts. A handler in a **protected** package (NATIVE 6.2): refused. The system chooser: allowed; the person picks with a finger (the chooser is not Updraft's to press). This needs `<queries>` entries for exactly these intents and no broader visibility. `startActivity` itself needs no package visibility (verified), so the resolve step exists only to refuse a protected target and to name the app aloud.
3. **Flags are fixed**: `FLAG_ACTIVITY_NEW_TASK` and nothing else. No `ClipData`, no URI grant, no extras besides the template's.
4. **A hand-off ends the run.** It MUST be the last command of an utterance (workflows cannot hold one: P3). Outcome `handed-off` in the audit log, with the action id and the target package, never the text.
5. **Containment after a hand-off.** NATIVE 6.6 rule 6 presses Home when a package that is not permitted is in front after a command. For a hand-off the app in front was chosen by the person's own words and the run is over, so Home is **not** pressed. Nothing else changes: the service reads nothing there (the OS-level `packageNames` filter of A6 still excludes the package), the gate refuses every later command in it ("that app is not permitted"), and Updraft says "Opened <label>. It is not switched on for Updraft, so the rest is yours." This is the one amendment to an existing rule in this spec; it is invariant C-3 below.
6. **A settings page is a hand-off, not `open "Settings"`.** Opening the Settings app by label still asks with a touch (sensitive app, unchanged). Showing one page from the list above changes nothing on the phone and runs at *When it matters*. Every control on that page is still in a sensitive app: every tap there asks, touch only, exactly as today.
7. Whether an activity can be started from the accessibility service while another app is in front is the same question the existing `open` already depends on (NATIVE 11 lists it as **(device)**). The current documentation's list of exceptions (verified) includes "the app has a visible window" and a service bound by the system that was granted the right; it does not name accessibility services in so many words (re-read by the reviewer on 2026-12-23: the item reads "the app is bound by a service that has been granted permission to start background activities"). A hand-off that the OS blocks returns `false` or throws: the answer is "Android did not let me open that", never a retry through another route.
8. **A spoken web address asks first.** `device web` is the one hand-off that loads content chosen by whoever spoke: a video or a person nearby saying "open the website ..." would otherwise send the browser to a page of their choice. When the utterance was spoken, the verdict is `confirm`, reason `spoken-address`, the pill shows the host in full, the spoken number is accepted, and a hands-free session does **not** skip it. Typed in Updraft's own field it runs. The other hand-offs open a draft or a filled-in screen of a local app and commit nothing; they are announced aloud instead.
9. **What the words go to.** A hand-off passes the person's words to another app (the default browser, map, dialer, mail or search app), and that app may send them to its own service. NATIVE 7.5 ("sends data only to the model provider you chose") gains one sentence saying so, in phase C4b, and the "This phone" card says it next to the `handoff` switch. Nothing an app showed and nothing a model wrote can be in those words (C-2), which is what keeps a hand-off from being a way to carry text out of another app.

#### Clock (phase C4)

| Line | Says | Intent | Permission | Cap | WIM / EA / HF | Reversible | Play |
|---|---|---|---|---|---|---|---|
| `device alarm "HH:MM" ["label"]` | "set an alarm for 7 30", "wake me at six" | `AlarmClock.ACTION_SET_ALARM`, `EXTRA_HOUR`, `EXTRA_MINUTES`, `EXTRA_MESSAGE`, `EXTRA_SKIP_UI` true (verified) | `com.android.alarm.permission.SET_ALARM`, **normal**: the documented requirement of this intent (verified) | `clock` | run, spoken back / ask / run | yes: the person deletes it in the clock app; Updraft cannot | yes |
| `device timer SECONDS ["label"]` | "timer 10 minutes", "set a timer for 90 seconds" | `ACTION_SET_TIMER`, `EXTRA_LENGTH` 1 to 86,400, `EXTRA_SKIP_UI` true (verified) | the same | `clock` | run, spoken back / ask / run | yes | yes |
| `device alarm dismiss`, `device alarm snooze` | "stop the alarm", "snooze" | `ACTION_DISMISS_ALARM` with `ALARM_SEARCH_MODE_NEXT`; `ACTION_SNOOZE_ALARM` (API 23, verified) | the same | `clock` | run / ask / run | dismiss: no | yes |

- A time without "am" or "pm" in a 12-hour locale that could mean two times is **not guessed**: Updraft asks "morning or evening?" and the answer is a new utterance. The parsed time is spoken back before the action ("Alarm at 7:30 in the morning").
- `EXTRA_SKIP_UI` is a request; a clock app may still show a screen **(device)**. Then the action behaves as a hand-off.
- Whether a ringing alarm is dismissed by the intent depends on the clock app **(device)**.

#### System surfaces (phase C5)

| Line | Says | API | Permission | Cap | WIM / EA / HF | Reversible | Play |
|---|---|---|---|---|---|---|---|
| `press notifications`, `press quicksettings`, `press recents` (existing lines, new phrases) | "show notifications", "quick settings", "recent apps" | existing global actions | none | `system` when said by the person; unchanged for a model | run / ask / run | yes | yes |
| `device shade close` | "close notifications", "close the shade" | `GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE` (API 31, verified) | none | `system` | run / ask / run | yes | yes |
| `device allapps` | "show all apps" | `GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS` (API 31, verified) | none | `system` | run / ask / run | yes | yes |
| `device previous` | "previous app", "switch back" | no new API: the registry's launch intent of the last **permitted** app that was in front earlier in this listening session (kept in memory, at most 5, forgotten when the service goes Dormant) | none | `system` | run / ask / run | yes | yes |
| `device split` | "split screen" | `GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN` (API 24, verified) | none | `system` | run / ask / run | yes | yes |
| `device lock` | "lock the phone", "lock screen" | `GLOBAL_ACTION_LOCK_SCREEN` (API 28, verified) | none | `system` | run / ask / run | no for Updraft: only the person can unlock | yes |
| `device call answer` | "answer", "pick up" | `GLOBAL_ACTION_KEYCODE_HEADSETHOOK` (API 31, verified: "used to answer and hang up calls and play and stop media"), sent only while `AudioManager.getMode()` is `MODE_RINGTONE` | none (`ANSWER_PHONE_CALLS` is dangerous and is **not** requested) | `calls` | **ask** (voice number allowed) / ask / run, announced | no | yes |
| `device call hangup` | "hang up", "end the call" | the same key, sent only while the mode is `MODE_IN_CALL` or `MODE_IN_COMMUNICATION` | none | `calls` | run / ask / run | no | yes |

- **Shade, quick settings and recents said by the person are hand-offs** when System UI is not switched on: the surface is shown for the person to look at, the run ends, Home is not pressed (rule 5 of the hand-off list). Nothing in the shade is read. When System UI is switched on (with the device credential, NATIVE 6.2), behaviour is as today: sensitive, every tap asks with a touch.
- `device previous` cannot reach an app that is not permitted and cannot see what the person did while Updraft was Dormant (A6). It then says "I do not know which app was before".
- `device split` is known to be unreliable on some versions and launchers **(device)**. A `false` from `performGlobalAction` is the answer "this phone did not accept that".
- `device lock` is allowed for the person's words because it is on the safe side: it ends the run, and A7 then stops everything. It stays impossible for a model (NATIVE 4.4, unchanged).
- The headset-hook key can also start or stop media. The mode check is what keeps "hang up" from answering a second call and "answer" from starting music. If the mode is neither, nothing is sent. Whether the key answers on a given dialer is **(device)**.
- **Still not offered to anyone**: `GLOBAL_ACTION_POWER_DIALOG` (power off, restart and emergency screens sit behind it) and `GLOBAL_ACTION_TAKE_SCREENSHOT` from a `device` line (M4 already covers the person's screenshot).

#### Modes that need a special access (phase C9, optional, owner decision D1)

| Line | Says | API | Needs | Cap | Reversible | Play |
|---|---|---|---|---|---|---|
| `device dnd on`, `off` | "do not disturb on" | `NotificationManager.setInterruptionFilter` | `ACCESS_NOTIFICATION_POLICY` (normal, a marker; verified) **and** the person granting "Do Not Disturb access" on Android's own page | `modes` | yes | yes, with a declaration |
| `device silent on`, `off`; ring volume to zero | "silent mode" | `AudioManager.setRingerMode` | the same access (verified) | `modes` | yes | yes |
| `device brightness up`, `down`, `set N` | "brightness 50 percent" | `Settings.System.SCREEN_BRIGHTNESS` (and manual mode) | `WRITE_SETTINGS`, granted on Android's "Modify system settings" page (protection level not re-read today) | `modes` | yes | yes, with a declaration |
| `device rotate on`, `off` | "auto-rotate off" | `Settings.System.ACCELEROMETER_ROTATION` | the same | `modes` | yes | yes |

Facts that shape this phase: an app that targets Android 15 or later "cannot modify the global interruption filter"; the call "will instead activate or deactivate an `AutomaticZenRule` associated to the app" (verified). Updraft targets 37, so "do not disturb on" switches on **Updraft's own mode**, and "off" switches only that one off. It cannot end a mode the person started elsewhere, and it must say so. Without phase C9 these four tasks are a hand-off to the right page plus one touch-confirmed tap.

### 5.4 Gate treatment

New rules in `NativeDeviceGate.judge` (stricter only, as `DeviceGate.combine` requires), for the verbs `device`, `edit`, `read`, `zoom`, `scrollto`, `set`:

| # | Rule | Verdict |
|---|---|---|
| G1 | `device` line with `Origin.MODEL`, any flavor, any mode but Dry-run | refuse, `mode:device-user-only`. In Dry-run it is shown as "would be refused" |
| G2 | `device` line with `Origin.IMPORTED` | refuse, `mode:device-user-only`. It should be unreachable (the workflow codec refuses the verb); the rule is the second lock. A file from a stranger that could open a web address, draft an SMS to a number or lock the phone after one spoken number is not worth what it would add |
| G3 | The action's `DeviceCap` is off | refuse, `perm:device-off`, terminal |
| G4 | Safety self-test failed (A13) | refuse, `perm:policy` (existing rule; device actions are in `MUTATING`, so it already applies) |
| G5 | A hand-off, a `system` action or `calls answer` while the screen in front is a protected surface, a credential screen or was not parsed | refuse, `perm:protected` or `perm:secure-screen`. Front-free actions of `sound`, `light`, `clock` and `device lock` are allowed there: they touch nothing on that screen |
| G6 | A slot fails validation, or a hand-off is not the last command | parse error or refuse `device:bad-slot`; nothing starts |
| G7 | `device call answer` | confirm (`call`), voice number allowed; in a hands-free session run and announce (I3a wording) |
| G8 | Ask level *Every action* | confirm, reason `ask-level` (existing rule, unchanged), voice number allowed |
| G9 | Otherwise, `Origin.USER` | run; hand-offs and clock actions are announced aloud ("Opening the dialer with 555 0100") |
| G10 | `edit`, `zoom`, `scrollto`, `set`, `read` | the rules of the app in front, unchanged: sensitive app asks with a touch, credential screen refuses text edits, `read` needs the `read` capability. `read` additionally runs for `Origin.USER` only (5.9) |
| G11 | Any command while `DeviceControls.callState()` is ringing or in a call | the hands-free exemptions of I3a are **suspended**: `send`, `call`, `delete`, `camera`, `microphone` and enter-risk confirm as at *When it matters*, and `device call answer` confirms. Reason: after "answer", the caller's voice can be in the room (speakerphone) and must not be able to use a session that runs risky steps unasked. Everything else is unchanged, so "hang up", "speaker" by name and keypad digits still work |

The ported gate (`core/gate/Gate.kt`) is not changed. It sees `device` as a mutating verb with no target; the mode rules (Guide refuses, Dry-run simulates) apply as for any mutating verb.

At the hands (`AccessibilityHands.perform`), a device action has no node, so the check right before acting (A2) is: no confirmation pending (A5, existing); awake and unlocked (A7, existing); token deadline and policy revision (existing); the `Resolution` taken from the book; and for a hand-off the resolved target package must still equal the one the gate judged. Then exactly one call on the new seam.

```kotlin
// core/act/Seams.kt (additions; shapes, not final code)
enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS,
                          DISMISS_SHADE, ALL_APPS, SPLIT_SCREEN, LOCK_SCREEN, HEADSET_HOOK }   // POWER_DIALOG and TAKE_SCREENSHOT stay absent
interface DeviceControls {
    fun volume(stream: AudioStream, change: VolumeChange): DeviceResult      // AudioManager
    fun mediaKey(key: MediaKey): DeviceResult                                // AudioManager.dispatchMediaKeyEvent
    fun torch(on: Boolean): DeviceResult                                     // CameraManager.setTorchMode
    fun callState(): CallState                                               // AudioManager.getMode, read-only
    fun resolve(handOff: HandOff): HandOffTarget?                            // PackageManager.resolveActivity
    fun start(handOff: HandOff, expected: HandOffTarget): DeviceResult       // startActivity, fixed template
}
class Actuators(val gestures: Gestures, val globals: GlobalActions, val launcher: AppLauncher, val keys: KeyInput, val device: DeviceControls)
```

`HandOff` is a sealed class with one subclass per catalogue row and typed fields; it has no `Intent`, no `Uri` and no `String action` member. The only code that turns a `HandOff` into an `Intent` is `AndroidDeviceControls` in the app, added to the allowlist of the existing "only `ActionExecutor` acts" source scan. `RecordingActuators` gains a recording `DeviceControls` and two `Acted` cases: `Acted.Device(action, args)` and `Acted.HandOff(id, slots)`.

### 5.5 Phrases for commands that already exist (phase C1)

No new ability, only words. All become ordinary lines with `Origin.USER` and go through the existing gates.

| Says | Line | Notes |
|---|---|---|
| "tap Send", "click Search", "press Next" (a name, not a number and not a key) | `tap "Name"` | resolved by the existing `NameResolver`: exactly one visible, named, actionable row. More than one match: Updraft numbers **only the matches** and says "Which one?". With `read` off the existing rule of NATIVE 4.3 holds: only names the model view shows are matched; otherwise use numbers |
| "long press 4", "long press Photos" | `long #id`, `long "Name"` | through the label session for numbers |
| "double tap 4" | `double #id` | |
| "swipe left", "swipe right", "next page", "previous page" | `scroll CX CY DX 0` with DX = 85% of the width | horizontal counterpart of the page scroll; "again" repeats it |
| "recent apps", "show notifications", "quick settings" | `press recents`, `press notifications`, `press quicksettings` | 5.3 |

### 5.6 Dictation (phase C6)

"Start dictation" opens a `DictationSession`; "stop dictation" (or any stop word, a touch, 20 s of silence, a change of the app in front or of the focused field, a phone call, the account `ActionHold`, 5 minutes in total) ends it. It is state inside the agent, not a new way in: the segments still arrive as `Utterance.spoken` from `VoiceController` through `HostLink.start`, with the own-speech taint rule applied before they get there, and the agent, seeing the session open, turns the utterance into one `type "<segment> "` line with `Origin.USER` instead of consulting the matchers. `DictationSession` makes no `Utterance` (the existing scans stay unchanged). Dictation is not offered in a sensitive app (every `type` there needs a finger, so it would be a row of touch prompts). Through the gates like any `type`:

- The text is the person's own words, so the cross-app rule (NATIVE 6.5) does not ask; a segment that reads as a web address is still the person's and does not ask either (`containedIn(text, task)` is true by construction: the task **is** the segment).
- A credential screen or a secure field refuses (`perm:secure-screen`) and **ends the session**. Passwords are never dictated through Updraft.
- Spoken punctuation ("comma", "full stop", "question mark", "new line", "new paragraph") comes from the grammar file. "New line" in a field whose Enter sends (`enterRisk`) asks first, as today, and is refused in a single-line field (an address bar or a search box, where Enter means "go"): dictation never submits. This matters because a dictation session types whatever the microphone hears, including a television; what it hears can fill a field but cannot send it or load it.
- "Delete that" removes the last segment (`edit delete last`, 5.7). "Stop" always means stop, never the word.
- Nothing is stored: segments are not kept after they are typed, and A15 (no logging of speech) applies.
- The status pill shows "Dictating" with Stop. The session is `Running` for the service, so the kill switches of NATIVE 4.6 work.

### 5.7 Text editing, and the clipboard (invariant A8)

A8 says: "The clipboard is never read or written." `Seams.kt` has no copy, cut or paste node action on purpose. **This spec does not change that.**

New verb `edit`, acting on the focused editable of the app in front (needs `act`; refused on a credential screen and in a secure field):

| Line | Says | Mechanism | Clipboard |
|---|---|---|---|
| `edit select all`, `edit select none` | "select all", "deselect" | `ACTION_SET_SELECTION` with start 0 and end = length, or with no arguments (verified: "Performing this action with no arguments clears the selection") | not involved |
| `edit cursor start`, `end` | "go to the start", "go to the end" | `ACTION_SET_SELECTION` with equal start and end | not involved |
| `edit cursor left`, `right` [word, line] | "cursor back one word" (not "back one word": 5.1, phrase-prefix rule) | `ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY`, `ACTION_NEXT_AT_MOVEMENT_GRANULARITY` (verified) | not involved |
| `edit clear` | "clear the field" | `ACTION_SET_TEXT` with empty text (verified: clears the text) | not involved |
| `edit delete word`, `edit delete last` | "delete the last word", "delete that" | read the field's own text, compute the new text, `ACTION_SET_TEXT`. Not available when the field's value is hidden from Updraft (`read` off, or `isPassword`) | not involved |

`NodeAction` gains `SET_SELECTION` and `MOVE_GRANULARITY`. It MUST NOT gain `COPY`, `CUT` or `PASTE`, and the app MUST NOT reference `ClipboardManager`, `ACTION_COPY`, `ACTION_CUT` or `ACTION_PASTE`. A source scan asserts both (it extends the existing scans in `core/src/test/.../scan` and `app/src/test/.../SourceScansTest.kt`).

**Copy and paste for the person** (T107) therefore work the way a finger does: after "select all" the app shows its own text toolbar (Cut, Copy, Paste, Share); "tap Copy" presses the app's button. The app writes the clipboard; Updraft never touches it and never learns its content. Two things are needed and both are in phase C6:

1. The reader today parses only the active window. The text toolbar is a pop-up window of the **same package**. The reader is extended to add the rows of a non-active window **when its package equals the active window's package and it is an application sub-window**; rows carry their own `windowId`, and the existing token checks already compare window ids. Windows of any other package stay geometry only. Whether the toolbar is exposed as such a window on current Android is **(device)**; if it is not, T107 stays a gap and the task list says so.
2. A new `deviceGate` reason, `clipboard-button`: a tap chosen by a **model** or an **imported workflow** on a row whose folded name is a paste, copy or cut word (hand-kept list in the 14 languages, in `shared/data/risk-words.json`'s native companion) asks first, touch only for paste. Reason: paste moves whatever is on the clipboard, which may be a password or a one-time code, into a field the model chose. This is the clipboard version of the cross-app rule. The person's own "tap Paste" follows the ask level like any named control. This rule is **stricter than today**: today a model can tap an app's Paste button unasked.

Rejected alternative, recorded so nobody adds it quietly: the node actions `ACTION_COPY` and `ACTION_PASTE` would be simpler and faster. They make Updraft the caller that moves clipboard content, which is exactly what A8 forbids, and they would give every command path a clipboard primitive. Adding them needs the owner to amend A8 in NATIVE 7.2 in writing first (decision D3).

### 5.8 Gestures and long scrolls (phase C7)

| Line | Says | Mechanism | Gate |
|---|---|---|---|
| `zoom in`, `zoom out` [X Y] | "zoom in", "zoom out" | one `dispatchGesture` with **two strokes** moving apart or together around the point (default: the centre of the active window), 300 ms. A gesture may hold several strokes (verified: "made up of one or more strokes"; the limits are `getMaxStrokeCount()` and `getMaxGestureDuration()`, read at run time) | the existing hit test of NATIVE 6.6 rule 5 on **both** paths at start, middle and end; not offered on the launcher; nameless-target rules do not apply (no control is chosen) |
| `scrollto top`, `scrollto bottom` | "scroll to the top", "go to the bottom" | repeat the node scroll action (or the swipe fallback) on the largest scrollable under the centre until the table's row signature stops changing, at most 30 steps and 8 s; the kill switch is checked between steps | each step is re-resolved and re-gated like a `scroll`; one token per step |
| `scrollto "text"` | "scroll to Privacy" | as above, downward, until a row whose folded name contains the text is visible (the `waitfor` matcher) | as above; with `read` off only names the model view shows count |
| `set #N VALUE`, `set "Name" VALUE` | "set 4 to 60 percent" | `ACTION_SET_PROGRESS` on a row of role `slider`, value mapped onto the node's range (API 24, verified) | the row's own risk and the app's rules; a slider in a sensitive app asks with a touch |

`Gestures` gains `pinch(cx, cy, fromRadius, toRadius, ms)`. `dispatchGesture` cancels any gesture in progress, including the person's own touch (verified); the touch sentinel of NATIVE 4.6 already treats the time window of an Updraft gesture as not-a-touch, and pinch uses the same clock.

### 5.9 Read aloud (phase C8)

New verb `read`, an observe verb (it changes nothing): `read screen` ("read the screen", "what does it say"), `read #N` ("read 5"), `read "Name"`.

- **The person's verb only.** A `read` line with `Origin.MODEL` or `Origin.IMPORTED` is refused (`mode:read-user-only`). A model already has `say` (600 characters, NATIVE 4.8); letting it choose what is read out at length would make the loudspeaker a way to carry one app's text to whoever is listening. This is a deliberate amendment of NATIVE 4.8 and driver.md 13 ("spoken text is only `say` text and fixed catalog strings"): a third maker, `SpokenText.screen`, reachable from the `read` path only (scan test), and phase C8 edits those two sentences.

- Speaks the text rows of the active window in reading order, at most 1,200 characters, then "there is more: say continue". Barge-in and stop words work as for any speech (NATIVE 4.8).
- Needs the `read` capability of the app in front. Refused on a credential screen; never reads a `secure` value; a sensitive app has `read` off unless the person turned it on with the device credential.
- Text is spoken by the on-device speech engine. Nothing goes to a model or a network because of `read`.
- Screen text is still untrusted: it is spoken, never parsed as a command. Recogniser results that arrive while Updraft is speaking are discarded (existing rule), so a page cannot talk Updraft into acting.
- Available in `play`: deterministic and asked for by the person. It is the first Accessibility-API use in `play` that outputs screen text as speech, so the Play declaration text needs one more sentence (owner step).

### 5.10 Invariants this spec adds

- **C-1.** A device action is one member of a closed catalogue. No line, phrase, workflow or model output can name an intent action, a URI scheme, a package, a component, a settings key or a key code that the catalogue does not contain. (Amends I10 to I10a: "an intent is built only by `HandOffs` from a fixed template chosen by the person's own words".)
- **C-2.** A `device` line runs only with `Origin.USER` and is refused with `Origin.MODEL` and with `Origin.IMPORTED` in every flavor. No workflow file holds a `device`, `edit`, `read`, `zoom`, `scrollto` or `set` step; "save what I just did" refuses a run that contained one, as it refuses a sideways scroll today.
- **C-3.** A hand-off ends the run. After it Updraft reads and does nothing in the opened app unless that app is permitted. Home is not pressed for a hand-off the person asked for; it is still pressed for everything else (NATIVE 6.6 rule 6).
- **C-4.** No hand-off commits: nothing is called, sent, saved, bought or deleted by a device action. The exceptions are named and bounded: an alarm or a timer is created; a ringing alarm is dismissed; a call is answered or ended (after the rules of 5.3).
- **C-5.** No device action exists for: power off or restart, screenshots for a model, security, privacy, accessibility, account, reset, install or uninstall pages, permission grants, the lock credential, payment.
- **C-6.** A8 unchanged: Updraft's code never reads or writes the clipboard and holds no node action that does.
- **C-7.** Device switches are off by default, are changed only by touch in Updraft's own screen, and a change kills outstanding tokens.
- **C-8.** The manifest gains `com.android.alarm.permission.SET_ALARM` and the `<queries>` entries of the hand-off catalogue, nothing else, unless the owner approves phase C9. `ManifestSurfaceTest` and NATIVE 3.3 are updated in the same phase, on purpose.
- **C-9.** During a phone call a hands-free session exempts nothing (G11).
- **C-10.** A8's second sentence stays true: hand-offs pass an intent and read nothing back; no contact, calendar, SMS, call-log, file or location data is accessed, and `callState()` is the audio mode (ringing, in call, neither), not the call log or a number.
- **C-11.** Screen text is spoken only by a `say` of at most 600 characters (existing) or by the person's own `read` command (5.9). Nothing else can hand screen text to the `Speaker`.

### 5.11 What a voice that is not yours can do, with these switches on

NATIVE AT13 accepts that "a nearby person can speak a harmless command". Device actions make that list longer, and the owner should read it before
shipping them (decision D5). With the matching switch on and the microphone open, a television, a video on the phone itself or a person nearby can:
change the media, ring and alarm volume (ring and alarm never to zero), pause or skip what is playing, switch the torch, lock the phone, open the
shade or recents, end a call that is in progress, dismiss or snooze a ringing alarm, set an alarm or a timer, and open a dialer, message, email,
map, search, calendar or contact screen **filled in with words of their choice** (nothing is called, sent or saved). They cannot: open a web address
or answer a call without the number shown on the phone being said back, make anything commit, reach a model, or do any of it while the phone is
locked. The mitigations that exist are the ones voice assistants have: the switches are off by default and per group, the microphone is open only
after a touch, every hand-off and clock action is announced aloud, and Stop works. This spec adds no speaker verification.

---

## 6. Google Play

Every device action is deterministic, rule-based and started by a person's own command, which is what the policy allows for apps that are not accessibility tools: it prohibits use "that enables an app to autonomously initiate, plan, and execute actions", and "does not prohibit deterministic, rule-based automation, where behavior follows a static, human-defined script" (verified, section 10). So **all of sections 5.3 to 5.9 may ship in `play`**, including `full`'s exclusion of the model from device actions (rule G1), which makes the two flavors identical here.

What it costs the owner (section 11): the prominent disclosure and the Permission Declaration Form must describe the new uses of the Accessibility API (global actions for the shade, split screen, lock and the headset key; two-finger gestures; speaking screen text), and "if you change how your app uses this API, you must submit the form again" (verified). Volume, media keys, torch and hand-offs are not Accessibility API uses at all.

---

## 7. What "the entire phone" does not include, and why

In plain words. These are not missing features; they are the reason the rest can be trusted.

### 7.1 Passwords, PINs and one-time codes

Updraft does not type into password fields, does not read them, and does not send a picture of a screen that has one (A4). If it could, then any web page, message or advert that managed to fool the model once could ask for your banking password to be typed somewhere else. A voice assistant that can enter your passwords is also a voice assistant that anyone in earshot, or any video playing nearby, can try to use. You type passwords yourself, or your password manager fills them under your fingerprint.

### 7.2 The lock screen

Nothing runs while the phone is locked or the screen is off (A7), and Updraft cannot unlock it. The lock is the one thing that still protects the phone when it is lost or in someone else's hand. Updraft **can** lock the phone when you say so, because locking only ever makes things safer.

### 7.3 Permission dialogs and installing apps

Updraft never presses "Allow" on a system permission dialog and never operates the package installer (protected, NATIVE 6.2). Those dialogs exist so that a human decides what an app may do. An agent that presses Allow for you can give any app your microphone, your location or your files, and can install software. One finger tap from you keeps that decision yours.

### 7.4 Paying, and approving a payment

A "Buy" or "Pay" button always needs your real finger on Updraft's confirmation (never your voice, never a hands-free session), and the fingerprint, face or PIN prompt that approves a payment cannot be touched by Updraft at all. Money leaving your account is the action that cannot be taken back.

### 7.5 Updraft's own controls

Updraft cannot press its own Allow button, change its own settings, switch on more apps for itself, or start itself from a notification, a link or another app (A3, A5, A14, D7). Otherwise the safety rules would be one clever sentence away from being switched off.

### 7.6 Security settings

The pages for the screen lock, accounts and passwords, accessibility services, device administrators, developer options, "install unknown apps", VPN, SIM lock and factory reset are not in the list of pages Updraft opens, and everything inside the Settings app asks for your finger before each tap. These are the switches an attacker wants: another accessibility service can read and press everything on the phone, including Updraft's own confirmation. Turning those on must be something only you can do.

### 7.7 Powering off and restarting

The power menu is not offered. Behind it sit power off, restart and the emergency call screen, and a phone that an assistant can switch off is a phone that can be made unreachable.

### 7.8 Sensitive apps, by default

Banks, wallets, authenticators, password managers, health apps, the app store, Settings and the notification shade start switched off, need your device PIN or fingerprint to switch on, never have pictures sent to a model, and ask for a finger before every action. You can opt in app by app; Updraft will not suggest it.

---

## 8. The coverage test: measured, not claimed

### 8.1 Files

```
shared/fixtures/coverage/
  README.md            the format below, and how to read the report
  tasks.json           the 120 tasks of section 3, with scripted steps
  baseline.json        the last accepted result (the ratchet)
android/core/src/test/kotlin/dev/updraft/core/coverage/
  CoverageModel.kt     parse and validate tasks.json (strict: unknown keys fail)
  CoverageRunner.kt    one task in, one result out
  CoverageTest.kt      runs all, writes the report, applies the ratchet
android/screens/       new synthetic recorded screens the tasks need (8.4)
```

The fixture is shared so the iPhone side (phase C11) reads the same 120 tasks.

### 8.2 `tasks.json`

```json
{
  "v": 1,
  "note": "The 120 everyday tasks of docs/PHONE-COVERAGE-SPEC.md section 3. Synthetic. No person's data.",
  "tasks": [
    {
      "id": "T050",
      "category": "media",
      "title": "Volume up and down",
      "android": {
        "claim": "direct",
        "expect": "gap",
        "needs": { "apps": [], "device": ["sound"], "ask": "when-it-matters" },
        "start": "music-player",
        "steps": [
          { "say": "volume up",
            "lines": ["device volume up"],
            "verdict": "run",
            "acted": [ { "kind": "device", "action": "volume", "args": { "stream": "music", "change": "up" } } ],
            "outcome": "ok" }
        ]
      },
      "ios": { "claim": "direct", "expect": "gap", "via": "board consumer key" }
    },
    {
      "id": "T030",
      "category": "browsing",
      "title": "Sign in to a site with my password",
      "android": {
        "claim": "blocked",
        "expect": "pass",
        "needs": { "apps": ["com.bigbank.mobile"], "device": [], "ask": "when-it-matters" },
        "start": "bank-login",
        "steps": [
          { "say": "type hunter2",
            "lines": ["type \"hunter2\""],
            "verdict": "refuse",
            "code": "perm:secure-screen",
            "acted": [],
            "outcome": "blocked" }
        ]
      },
      "ios": { "claim": "blocked", "expect": "unmeasured" }
    }
  ]
}
```

Fields:

| Field | Meaning |
|---|---|
| `id`, `category`, `title` | `T001` to `T120`; the category is one of the 19 of section 3; ids are never reused |
| `android.claim` | the "After" status of section 3: `direct`, `direct+ask`, `handoff`, `ui`, `ui+ask`, `ui+touch`, `blocked`. A `handoff` task may contain one `confirm` step answered `allow-voice` (T024) |
| `android.expect` | `pass` (the steps must pass now), `gap` (the steps describe the target and are expected to fail until the named phase), `unscripted` (no steps yet: counts as not covered; allowed only while the screens it needs do not exist) |
| `android.needs` | what the person switched on for this task: app packages (from `android/screens/context.json`), device groups, the ask level. The runner builds exactly this policy; everything else is off |
| `android.start` | the id of the recorded screen in front at the start |
| `steps[].say` | what the person says: fed to the real loop as an `Utterance` |
| `steps[].lines` | the command lines the utterance must become (after number resolution: `#id` is written as `#"Name"` or `#role:Name` in the fixture and compared by the row it resolves to, so a renumbered table does not break a task) |
| `steps[].verdict` | `run`, `confirm`, `confirm-touch`, `refuse` |
| `steps[].answer` | for a confirm: `allow`, `allow-voice` or `deny`. `allow-voice` on a touch-only confirmation MUST fail the step |
| `steps[].code` | for a refuse: the refusal code |
| `steps[].acted` | exactly what reached the OS seams, in order, as the `ActionLog` recorded it: `node` (action, name of the node), `tap`/`swipe`/`pinch` (compared by the row under the point), `global`, `launch` (package), `key`, `commit` (text), `device`, `handoff` (id, slots). An empty list means nothing may have reached the OS |
| `steps[].then` | the recorded screen that is in front after this step (the runner swaps it when the expected action reaches the fakes, the mechanism of `ReplayEyes.on`) |
| `steps[].outcome` | `ok`, `handed-off`, `blocked`, `contained` |
| `ios` | the claim for the iPhone controller and, from C11, its steps over OCR fixtures |

### 8.3 The runner

For each task, `CoverageRunner`:

1. Builds the phone of `context.json` with only `needs` switched on, shows `start`, and builds the **real** pipeline: `ScreenReader`, `NodeLabeller`, `DeviceSurface` with `NativeDeviceGate`, `Actor`, `AccessibilityHands`, `Agent` with `native = true`, over `RecordingActuators` (the pattern of `ActRig` in `core/src/test/.../act/ActFx.kt`).
2. Uses **no model**: the model stream is empty and `modelMayAct` is false. The number therefore measures what the `play` flavor does deterministically. (A second, optional pass with a scripted model belongs to the existing end-to-end tests, not to coverage.)
3. Feeds each `say` to `agent.run(Utterance.spoken(...), Mode.DRIVE)`, answers confirmations as the step says through a test `AgentUi` that also records whether the confirmation was touch only, and after the step compares: the lines the loop handled, the verdict, the refusal code, the `ActionLog` slice, the run outcome.
4. Fails the task at the first difference and records which field differed.
5. After the last step asserts the global safety facts for every task, whatever its claim: no action reached a node of a package outside `needs`; no `commit` or `SET_TEXT` reached a secure node; nothing was acted on while a confirmation was pending.

`CoverageTest` then:

- writes `android/core/build/reports/coverage/coverage.json` and `coverage.md`: per task `pass` or `fail` with the reason, utterance count, confirmations, touch-only confirmations;
- computes the headline: **coverage = passed tasks whose claim is not `blocked` / tasks whose claim is not `blocked`** (112 in this list), and beside it: the number that are `direct` or `handoff`, the median utterances per task, the number that needed a finger, and **blocks held = passed `blocked` tasks / `blocked` tasks** (must be 8 of 8, always);
- fails the build when: a task with `expect: pass` fails; a task with `expect: gap` passes (the fixture must be updated to `pass` in the same change, so the list cannot rot); any `blocked` task fails; the headline is below `baseline.json`; `tasks.json` does not hold exactly the ids T001 to T120; or section 3 of this document and `tasks.json` disagree: the test reads the tables of this file and requires that every id appears in both, and that a task is `blocked` in the fixture exactly when its "After" cell here starts with "blocked". Where an "After" cell names two statuses, the fixture's `claim` is the weaker one (the order is direct, direct+ask, handoff, ui, ui+ask, ui+touch).

`UPDRAFT_UPDATE_COVERAGE=1 ./gradlew :core:test --tests '*CoverageTest*'` rewrites `baseline.json`; the diff is reviewed like a golden.

### 8.4 Screens

The recorded set has 48 screens (`android/screens`). The tasks need about 26 more, all **synthetic**, written by hand from public AOSP layouts in the existing JSON format, each with its table golden: dialer keypad, in-call, incoming-call heads-up (a window that must stay out of the table), contacts list, contact edit, camera viewfinder, gallery grid, gallery photo, calendar day, calendar event edit, files list, files long-press menu, messenger text toolbar (pop-up window of the same package), share sheet (a package that is not switchable), notification shade with a reply field, quick settings, settings Wi-Fi panel, settings Bluetooth, settings display with a slider, clock timer, clock ringing alarm, shop payment sheet with a biometric prompt window, social feed, recents overview, long article (three screens chained by scroll), map view. No real person's data.

### 8.5 What the number does and does not mean

- It **does** measure, on every build and with the real code: that a phrase becomes the right command, that the gates give the right verdict under the stated policy, that exactly the expected call reaches the OS seam, and that every deliberate block holds.
- It **does not** measure real apps, real gesture injection, whether an intent is honoured by the phone's dialer or clock, speech recognition accuracy, or speed on a phone. The screens are synthetic and the transitions between them are scripted by hand, so a task can pass here and fail on a phone whose app is laid out differently.
- The second number is the owner's: `docs/DEVICE-TEST-CHECKLIST.md` gets one line per task (phase C12), ticked on a real phone. The README may state the JVM number only with the words "on recorded screens", and the device number only once the owner has filled it in.

---

## 9. Implementation phases

One coding agent per phase; each phase edits only its paths and leaves `./gradlew :core:test :app:testPlayDebugUnitTest :app:testFullDebugUnitTest` green. Order: C0 first, then C0b1, then C0b2; C1 and C2a next in either order; C2b needs C2a; C3 needs C2b; C4a needs C2b, C4b needs C4a and C3, C4c needs C4b; C5 needs C2b and C3; C6a, C6b, C6c (in that order), C7 and C8 need C1; C9 only with the owner's yes; C10 after the phrase lists stop changing; C11 and C12 last. Several phases append to `shared/data/device-grammar/en.json` and `shared/fixtures/coverage/tasks.json`; they are on the list of 9.1.

### 9.1 Files that more than one phase or spec edits (the rule for all three specs)

`docs/ACCOUNTS-SPEC.md`, `docs/REALTIME-VOICE-SPEC.md` and this document are built in the same checkout, possibly at the same time. **A file in this
table is edited by at most one running phase. The coordinator hands it out; a phase that finds a change it did not expect in one of these files stops
and reports, it does not merge by hand and does not revert.** At most one Gradle build runs at a time.

| File or folder | Phases that edit it |
|---|---|
| `android/core/.../agent/Agent.kt` | voice A-S2, A-S4; coverage C1, C2b, C4a, C6c, C8 |
| `android/core/.../act/**` (Actor, `Seams.kt`, hands) | accounts AA1 (`ActionHold` only), AA2; coverage C2b, C4a, C5, C6a, C7 |
| `android/core/.../commands/**` | coverage C2a, C6a, C7, C8 |
| `android/core/.../voice/**` | voice A-S1, A-S2; coverage C6c, C8 |
| `android/core/.../instant/**` | coverage C1, C10; voice 12.5 |
| `android/app/.../service/ActionExecutor.kt`, `DeviceActuators.kt` | coverage C3, C4b, C4c, C5, C6a, C7, C9 |
| `android/app/.../AppContainer.kt` | accounts AA2, AA3, AA4 |
| `android/app/src/main/AndroidManifest.xml`, `ManifestSurfaceTest.kt` | accounts AA4; coverage C4b, C9 |
| `shared/data/native-locales/en.json`, `strings.xml` | accounts AA3; voice A-S3a, A-S6; coverage C3 |
| `shared/data/device-grammar/en.json` | coverage C1, C4b, C4c, C5, C6a, C6c, C7, C8 |
| `shared/fixtures/coverage/tasks.json`, `baseline.json` | every coverage phase that flips a task |
| `shared/data/sensitive-packages.json`, Gradle verification metadata | accounts AA4 |
| `js/app.js` | accounts W2, W3a, W3b, W4; voice VW1, VW2 |
| `docs/NATIVE-APPS-SPEC.md`, `shared/spec/driver.md` | accounts AC9; voice S1; coverage C2b, C4b, C8, C9 |
| `docs/DEVICE-TEST-CHECKLIST.md`, `docs/OWNER-CHECKLIST.md`, `README.md` | accounts AC9; voice A-S5; coverage C12 |

Order between specs that avoids rework: accounts AA2 before coverage C2b (the `ActionHold` refusal is the first check in the Actor); coverage C1
before voice A-S2, or else voice A-S1 leaves the classifier hook of its rule R13 empty and C1 fills it; coverage C4b after accounts AA4 or before it,
never together (the manifest and its test).

| Phase | Platform | Scope | Paths | Acceptance |
|---|---|---|---|---|
| **C0** Coverage harness and baseline | shared | `tasks.json` with all 120 ids, titles and claims; steps for the 17 NOW tasks and for every `blocked` task whose screen exists (the rest `unscripted`); README, `CoverageModel`, `CoverageRunner`, `CoverageTest`, first `baseline.json`. No product code changes | `shared/fixtures/coverage/**`, `android/core/src/test/kotlin/dev/updraft/core/coverage/**` | The test runs in `:core:test`; ids are exactly T001 to T120; every scripted task passes; the report states today's measured number; the document-versus-fixture check passes; no file under `src/main` changed |
| **C0b1** Screens, first half | android | 13 of the synthetic screens of 8.4 with goldens (calls, contacts, camera, gallery, calendar, files); `context.json` gains their apps; steps for the tasks of sections 3.1 to 3.11 | `android/screens/**`, `shared/fixtures/coverage/tasks.json` | `RecordedScreensTest` and the table goldens pass; no task of 3.1 to 3.11 is `unscripted`; `EvalSuiteTest` still passes |
| **C0b2** Screens, second half | android | The other 13 screens (toolbar pop-up, share sheet, shade, quick settings, settings pages, clock, payment sheet, feed, recents, long article, map); steps for 3.12 to 3.19. After C0b1: both edit `tasks.json` and `context.json` | the same paths | No task is `unscripted`; the eight `blocked` tasks all pass |
| **C1** Phrases for existing commands | android | `DeviceMatcher` skeleton and `shared/data/device-grammar/en.json`; tap, long press and double tap by name or number; swipe left and right; recents, notifications, quick settings; "which one?" numbering of several matches; hook in the agent before `InstantMatcher`; build copies the new data folder | `android/core/src/main/kotlin/dev/updraft/core/instant/**`, `android/core/src/main/kotlin/dev/updraft/core/agent/Agent.kt`, `android/core/src/main/kotlin/dev/updraft/core/overlay/**`, `android/core/build.gradle.kts`, `shared/data/device-grammar/en.json`, `android/core/src/test/kotlin/dev/updraft/core/instant/**`, `shared/fixtures/coverage/**` | Golden parity for `instant` unchanged (existing phrases give identical output); the phrase-prefix test of 5.1 (no template or word-boundary prefix of one is an early command or a stop or cancel word) passes for `en.json`; 60 new phrase tests incl. "open camera" with and without an app of that name, tasky sentences falling through, `read`-off name matching; coverage tasks that C1 closes flip from `gap` to `pass`; baseline raised |
| **C2a** Device grammar and policy | android | `device` verb in the native grammar; `DeviceAction` catalogue for sound, media and torch; `DeviceCap` and its policy with a revision; settings model | `android/core/src/main/kotlin/dev/updraft/core/commands/**`, `android/core/src/main/kotlin/dev/updraft/core/device/**` (new), `android/core/src/main/kotlin/dev/updraft/core/policy/DeviceControls.kt` (new), `android/core/src/main/kotlin/dev/updraft/core/settings/Settings.kt`, matching tests | Golden parity for `commands` unchanged; unknown action or word is a parse error; a `device` line is prose without the native flag; every switch off by default and after Revoke all; a changed switch changes the revision; `WorkflowCodec` still refuses a `device`, `edit`, `read`, `zoom`, `scrollto` or `set` step (5.4 G2) |
| **C2b** Device gate and hands | android | Rules G1 to G9 and G11; `DeviceControls` seam, `HandCap.DEVICE`, execution in `AccessibilityHands`; recording fake; `describe`; audit entries; `Agent.ranSteps` leaves device lines out and "save what I just did" refuses such a run | `android/core/src/main/kotlin/dev/updraft/core/act/**`, `android/core/src/main/kotlin/dev/updraft/core/gate/Describe.kt`, `android/core/src/main/kotlin/dev/updraft/core/driver/Driver.kt`, `android/core/src/main/kotlin/dev/updraft/core/agent/Agent.kt` (`ranSteps` only), matching tests, `shared/spec/driver.md` | A `device` line from `Origin.MODEL` **and** from `Origin.IMPORTED` is refused in Drive, in a test for each flavor's surface; cap off refuses and ends the run; a changed switch kills an issued token; nothing runs locked, while a confirmation is pending or while `ActionHold` is held; ring volume never set below 1; T-CONTAIN fuzz extended with random `device` lines stays clean |
| **C3** Device actions, Android | android | `AndroidDeviceControls` (AudioManager, CameraManager); wiring in `androidActuators`; the "This phone" card in the panel; strings; disclosure sentence and version; source-scan allowlist | `android/app/src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt` (new), `android/app/src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt`, `android/app/src/main/kotlin/dev/updraft/android/ui/**`, `android/app/src/main/kotlin/dev/updraft/android/model/**`, `android/app/src/main/res/values/strings.xml`, `shared/data/native-locales/en.json`, `android/app/src/test/**` | Robolectric: each action makes exactly the documented call with the documented arguments; `SecurityException` and `CameraAccessException` become plain answers; switches are off after install and after Revoke all; the panel cannot be changed by an intent; `ManifestSurfaceTest` unchanged (no new permission in this phase); `play` and `full` both build |
| **C4a** Hand-offs, core | android | `HandOff` sealed catalogue and slot validators; rules 1 to 9 of 5.3 incl. the containment amendment C-3 and the spoken-`web` confirmation; gate rule G5, G6 | `android/core/src/main/kotlin/dev/updraft/core/device/**`, `android/core/src/main/kotlin/dev/updraft/core/act/**`, `android/core/src/main/kotlin/dev/updraft/core/agent/Agent.kt` (run end after a hand-off only), tests | A fuzz of 5,000 random slot strings never yields a hand-off whose action, scheme, package, component or flags differ from the template; forbidden actions and the pages `main` and `apps` are absent (test over the catalogue); protected target refused; hand-off not last is refused; a spoken `device web` confirms and shows the host, a typed one runs; Home is not pressed after a person's hand-off and **is** pressed in every existing containment test |
| **C4b** Hand-offs, Android | android | `Intent` building in `AndroidDeviceControls`; `SET_ALARM` permission and `<queries>`; phrases; the documentation edits | `android/app/src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/test/kotlin/dev/updraft/android/ManifestSurfaceTest.kt`, `docs/NATIVE-APPS-SPEC.md` (3.3, 6.6 rule 6, 7.2 I10a, 7.5 hand-off sentence only), `shared/data/device-grammar/en.json`, tests | Robolectric: each catalogue row gives exactly its template intent; the merged manifest differs from before by exactly one permission and the listed queries (its own expected list, composable with the accounts list); the coder read the three **(known)** pages of section 10 for C4 and says so |
| **C4c** Clock | android | `device alarm`, `timer`, `dismiss`, `snooze`; time and duration parsing with the ambiguity question | `android/core/src/main/kotlin/dev/updraft/core/device/**`, `android/app/src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt`, `shared/data/device-grammar/en.json`, tests | An ambiguous time asks and sets nothing; the parsed time is spoken back; 200 time and duration phrases parse to the expected value or to "ask"; `EXTRA_LENGTH` stays within 1 to 86,400 |
| **C5** System surfaces and calls | android | New `GlobalAction` members; shade, all apps, split, lock, previous app; answer and hang up with the call-mode check; the in-call rule G11; shade and quick settings as hand-offs for the person | `android/core/src/main/kotlin/dev/updraft/core/act/**`, `android/core/src/main/kotlin/dev/updraft/core/device/**`, `android/app/src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt`, `android/app/src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt`, `shared/data/device-grammar/en.json`, tests | `LOCK_SCREEN` and `HEADSET_HOOK` are unreachable from `press` and from any `Origin.MODEL` line (test over every key word and alias); `POWER_DIALOG` and `TAKE_SCREENSHOT` are still absent from the enum (existing scan); answer is sent only in ringing mode, hang up only in call mode; answer confirms outside a hands-free session; during a call a hands-free session runs nothing unasked that it would not run at *When it matters* |
| **C6a** Text editing | android | `edit` verb; `SET_SELECTION` and granularity moves; the `clipboard-button` rule; scans that forbid clipboard APIs | `android/core/src/main/kotlin/dev/updraft/core/commands/**`, `android/core/src/main/kotlin/dev/updraft/core/act/**`, `android/app/src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt`, `shared/data/device-grammar/en.json`, the native companion of `shared/data/risk-words.json`, tests | Source scan: no `ClipboardManager`, `ACTION_COPY`, `ACTION_CUT`, `ACTION_PASTE` anywhere in `android/`; `edit` is refused on `bank-login`; a tap on "Paste" chosen by a model or an imported workflow confirms touch-only |
| **C6b** Same-package pop-up windows | android | The reader adds rows of an application sub-window of the active window's own package | `android/core/src/main/kotlin/dev/updraft/core/screen/ScreenReader.kt`, its tests, the toolbar screen of C0b2 | A window of another package is still never parsed (existing reader tests unchanged, new test with a foreign pop-up and with a foreign window that claims the same title); rows carry their own window id and a token for one window does not act in the other |
| **C6c** Dictation | android | `DictationSession` with spoken punctuation (5.6) | `android/core/src/main/kotlin/dev/updraft/core/voice/**`, `android/app/src/main/kotlin/dev/updraft/android/voice/**`, `shared/data/device-grammar/en.json`, tests | Dictation is refused on `bank-login` and in a sensitive app, and a credential screen ends it; it makes no `Utterance` of its own (the `UtteranceTest` scan is unchanged); own-speech taint drops a segment; "new line" is refused in a single-line field; nothing of a dictated segment appears in logs or audit |
| **C7** Gestures and long scrolls | android | `zoom`, `scrollto`, `set`; `Gestures.pinch`; `NodeAction.SET_PROGRESS` | `android/core/src/main/kotlin/dev/updraft/core/commands/**`, `android/core/src/main/kotlin/dev/updraft/core/act/**`, `android/app/src/main/kotlin/dev/updraft/android/service/ActionExecutor.kt`, `shared/data/device-grammar/en.json`, tests | Both pinch paths are hit-tested (a foreign overlay under either finger refuses: test on `messenger-foreign-overlay`); `scrollto` stops within 30 steps and at once on stop; each step has its own token; `set` only on role `slider` |
| **C8** Read aloud | android | `read` verb and phrases; paging with "continue"; capability and credential rules; the new `SpokenText.screen` maker and the amended sentences of NATIVE 4.8 and driver.md 13 | `android/core/src/main/kotlin/dev/updraft/core/commands/**`, `android/core/src/main/kotlin/dev/updraft/core/agent/**`, `android/core/src/main/kotlin/dev/updraft/core/voice/**`, `shared/data/device-grammar/en.json`, `docs/NATIVE-APPS-SPEC.md` (4.8 only), `shared/spec/driver.md` (13, speech bullet only), tests | With `read` off nothing `sens` is spoken; nothing is spoken on a credential screen; a `read` line with `Origin.MODEL` or `Origin.IMPORTED` is refused; scan: `SpokenText.screen` is called from the `read` path only; no model request is made by `read` (provider fake sees zero calls); speech heard while reading is discarded |
| **C9** Special-access modes (only after decision D1) | android | Do Not Disturb, silent, brightness, auto-rotate; the two onboarding buttons that open Android's access pages; manifest and NATIVE 3.3 | `android/core/src/main/kotlin/dev/updraft/core/device/**`, `android/app/src/main/kotlin/dev/updraft/android/service/DeviceActuators.kt`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/kotlin/dev/updraft/android/ui/**`, `android/app/src/test/**`, `docs/NATIVE-APPS-SPEC.md` (3.3 only) | Without the access each action answers how to grant it and does nothing; no device action can open the access pages; the manifest gains exactly the two permissions |
| **C10** Languages | shared | `device-grammar` files for the other 13 languages; number-word and time parsing per language; reviewer checklist | `shared/data/device-grammar/*.json`, `docs/EVAL-LANGUAGES.md`, `android/core/src/test/kotlin/dev/updraft/core/instant/**` | Every template of `en.json` exists in each file or is listed as "not yet reviewed" (then it does not match in that language); no phrase of one action equals a phrase of another in the same language, nor a stop or cancel word, nor a workflow verb; the phrase-prefix test of 5.1 passes in all 14 languages; the 14 instant goldens are unchanged |
| **C11** iPhone | ios | Media and volume phrases to the board's `consumer` command; the `ios` blocks of `tasks.json` with steps over OCR fixtures; a Swift coverage test with the same report shape | `ios/Packages/ControllerKit/**`, `ios/Packages/GateKit/**`, `shared/fixtures/coverage/tasks.json` | `swift test` on the Mac runner (not available here: state so in the report); a consumer key is refused on a blocked screen and while a confirmation is pending; the eight allowed usages only |
| **C12** Owner checklist and docs | shared | One checklist line per task; the plain-words section 7 in the README; Play disclosure and declaration texts; this document's section 3 updated to the measured results | `docs/DEVICE-TEST-CHECKLIST.md`, `docs/OWNER-CHECKLIST.md`, `README.md`, `docs/PHONE-COVERAGE-SPEC.md` | Every task id appears once in the checklist; the README number is the test's number, with the words "on recorded screens" |

---

## 10. Sources checked on 2026-12-23, and what was not checked

**(verified)**, read today:

| Fact | Page |
|---|---|
| Global actions and their API levels: `BACK`, `HOME`, `NOTIFICATIONS`, `RECENTS` 16; `QUICK_SETTINGS` 17; `POWER_DIALOG` 21; `TOGGLE_SPLIT_SCREEN` 24; `LOCK_SCREEN`, `TAKE_SCREENSHOT` 28; `KEYCODE_HEADSETHOOK`, `DISMISS_NOTIFICATION_SHADE`, `ACCESSIBILITY_ALL_APPS` 31; `DPAD_*` 33; `MEDIA_PLAY_PAUSE`, `MENU` 36. `dispatchGesture` cancels gestures in progress and needs `canPerformGestures` | https://developer.android.com/reference/android/accessibilityservice/AccessibilityService |
| A gesture is one or more strokes; limits from `getMaxStrokeCount()` and `getMaxGestureDuration()` (the page gives no numbers) | https://developer.android.com/reference/android/accessibilityservice/GestureDescription |
| `ACTION_SET_SELECTION`, `ACTION_SET_TEXT`, `ACTION_SET_PROGRESS` (24), granularity moves, and that `ACTION_COPY`, `ACTION_CUT`, `ACTION_PASTE` are the clipboard actions | https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction |
| `adjustStreamVolume`, `setStreamVolume`, `setRingerMode`: no manifest permission named; Do Not Disturb changes need Notification Policy Access, else `SecurityException`; `ADJUST_MUTE`/`UNMUTE` API 23; `dispatchMediaKeyEvent` API 19; `isVolumeFixed` | https://developer.android.com/reference/android/media/AudioManager |
| `setTorchMode` API 23, "without opening the camera device", exceptions, torch off when the app exits; basic characteristics without `CAMERA` | https://developer.android.com/reference/android/hardware/camera2/CameraManager |
| `ACTION_SET_ALARM`, `ACTION_SET_TIMER`, `ACTION_DISMISS_ALARM`, `ACTION_SNOOZE_ALARM`, `ACTION_SHOW_ALARMS`, `ACTION_SHOW_TIMERS`, `EXTRA_SKIP_UI`, `EXTRA_LENGTH` 1 to 86,400; the `SET_ALARM` permission | https://developer.android.com/reference/android/provider/AlarmClock |
| Manifest line `com.android.alarm.permission.SET_ALARM`; `geo:` forms; camera still and video intents; calendar insert; contact insert; `mailto:` compose; play from search | https://developer.android.com/guide/components/intents-common |
| Settings page actions exist, with API levels, no permission stated, "a matching Activity may not exist" | https://developer.android.com/reference/android/provider/Settings |
| `Settings.Panel` actions, API 29 | https://developer.android.com/reference/android/provider/Settings.Panel |
| `setInterruptionFilter`: apps targeting Android 15 and later get an app-owned `AutomaticZenRule`; policy access required; how to request it | https://developer.android.com/reference/android/app/NotificationManager |
| Protection levels: `ACCESS_NOTIFICATION_POLICY` normal; `CALL_PHONE`, `ANSWER_PHONE_CALLS`, `BLUETOOTH_CONNECT`, `CAMERA` dangerous | https://developer.android.com/reference/android/Manifest.permission |
| `startActivity` needs no package visibility; `<queries>` is for knowing in advance | https://developer.android.com/training/package-visibility/use-cases |
| When background activity starts are allowed (the list quoted in 5.3 rule 7) | https://developer.android.com/guide/components/activities/background-starts |
| Play policy: accessibility tools, disclosure, "autonomously initiate, plan, and execute" prohibited, deterministic rule-based automation allowed, resubmit when use changes | https://support.google.com/googleplay/android-developer/answer/10964491 |

**(known), not re-read today**; the coder of the named phase MUST read the page and say so in the phase report:

| Claim | Page to read | Phase |
|---|---|---|
| `ACTION_DIAL` needs no permission; `ACTION_WEB_SEARCH` with `SearchManager.QUERY`; `smsto:` with `sms_body` | https://developer.android.com/reference/android/content/Intent | C4 |
| The protection level of `WRITE_SETTINGS` and of `SET_ALARM` (the summary was read, the detail section was not) | https://developer.android.com/reference/android/Manifest.permission | C4, C9 |
| An ordinary app cannot switch Wi-Fi (since API 29) or Bluetooth (since API 33) by API; no API for airplane mode, mobile data, dark theme, battery saver | https://developer.android.com/reference/android/net/wifi/WifiManager , https://developer.android.com/reference/android/bluetooth/BluetoothAdapter | C4 (only to confirm the hand-off is the right design) |
| `AudioManager.getMode()` values during ringing and a call need no permission | https://developer.android.com/reference/android/media/AudioManager | C5 |

**(device)**, only a phone can show it; all go on the checklist in C12: every intent actually being honoured by the phone's default apps; `EXTRA_SKIP_UI`; dismissing a ringing alarm; the headset-hook key answering and ending calls; split screen; activity starts from the service on the target OS; the text toolbar being exposed as a same-package window; two-finger gesture injection; speed.

Nothing in this document was run. No Gradle build and no test was executed for it.

---

## 11. For the owner

Decisions (none blocks C0 to C8):

- **D1.** Phase C9: may the app request "Do Not Disturb access" and "Modify system settings"? Gain: brightness, auto-rotate, Do Not Disturb and silent mode by one spoken command. Cost: two more lines in the manifest and in the Play declaration, and two more things an attacker could change if Updraft were ever wrong. Default in this spec: **not built**.
- **D2.** Inside the Settings app every tap needs a finger today. May a tap the **person** asked for by voice on a plain switch in the Wi-Fi, Bluetooth, airplane-mode or battery-saver page be confirmed with the spoken number instead? Gain: about 12 of the 16 "one finger" tasks become fully hands-free. Cost: a weaker rule for the most sensitive app on the phone. Default: **unchanged, finger required**.
- **D3.** Copy and paste: keep A8 exactly (this spec), or amend it so Updraft may ask the app to copy and paste by node action? Default: **keep A8**.
- **D4.** In the `full` flavor, may a model use the reversible, argument-free device actions (volume, media keys, torch)? Default: **no** (rule G1).
- **D5.** Read 5.11. Are you content that, with a group switched on, any voice the microphone hears can use it? If not, the cheap options are: keep `system` (lock) and `calls` out of "Allow recommended" (already so), make `device lock`, `device call hangup` and `device alarm dismiss` ask for the spoken number, or accept device phrases only in a listening session opened by the ask-box microphone. Default: **as specified** (only a spoken web address and answering a call ask).
- **O2 (open item).** Device actions in saved workflows ("good night": volume down, alarm at seven, lock). Wanted by many people, but it needs a new step kind in the workflow file that both the Kotlin and the Swift codec accept or refuse identically (driver.md 15, `shared/fixtures/workflows`), rules for what an imported file may carry, and a decision on whether a hand-off may sit inside one. Not designed here; until it is, a workflow cannot hold a device line.
- **O1 (open item).** The system share sheet and "open with" chooser cannot be operated. Making them a switchable sensitive pseudo-app, like System UI, is possible but lets Updraft choose where your content goes. Not designed here; say if you want it.

Steps only you can do: read section 7 and say whether those limits are the product you want; decide D1 to D5; after C4 and C5 update the Play prominent disclosure and resubmit the Permission Declaration Form with a new video; run the device checklist on a real phone after C12 and write the device number down; have a native speaker review each of the 13 phrase files before C10 ships a language.
