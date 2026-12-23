# Device test checklist

Automated tests run in headless Chromium. Everything below needs a real device, a real browser or a real person, and cannot be proven by the test suite. Fill one copy of the table per device. Write **pass**, **fail** (with a note and the Updraft build from Settings), or **n/a**.

Updraft build under test: `________` (Settings footer, `Updraft <version> · build <12 hex>`)  Tester: `________`  Date: `________`

## Devices

| Device and browser | Mode | Done |
|---|---|---|
| iPhone, current iOS, Safari | in the browser and installed (Add to Home Screen) | |
| iPhone, previous iOS, Safari | in the browser and installed | |
| Android, Chrome | in the browser and installed | |
| Android, Samsung Internet | in the browser and installed | |
| Android, Firefox | in the browser and installed | |
| iPad, Safari | in the browser and installed | |
| Desktop, Chrome | tab and installed | |
| Desktop, Safari | tab | |
| Desktop, Firefox | tab | |
| Desktop, Edge | tab and installed | |

## Rows to fill in for each device

| # | Check | What to do and what you should see | Result | Notes |
|---|---|---|---|---|
| 1 | Install and launch offline | Install, close the browser, turn on airplane mode, launch the installed app. The practice phone and the Demo model work; a task runs | | |
| 2 | Update notice | Install an older build, deploy a newer one, reopen: "A new version of Updraft is ready." appears when idle, **Update now** loads the new build, nothing reloads by itself | | |
| 3 | Speech recognition, in the browser | Turn the microphone on in Apps, tap the mic, say "search for Jev". Text appears while you speak; the task runs | | |
| 4 | Speech recognition, installed | The same, from the installed app. **The iOS question**: on iPhone, does the recogniser start when installed? If not, the keyboard dictation hint should appear and the mic should hide | | |
| 5 | Keyboard dictation fallback | Type with the keyboard's own microphone into the ask box and send | | |
| 6 | Voice per language and "Test voice" | For each of the 14 app languages (and at least the speech tags you can install): choose the language, press **Test voice**. A voice speaks, or the note says none is installed (text only). Replies are spoken sentence by sentence; starting the mic or pressing Stop cuts speech at once; nothing is spoken while the mic is listening | | |
| 7 | Camera start, indicator, stop on background | Turn on Live camera in Apps, Start camera. The red "Camera on" pill shows and the device's camera light is on. Switch app, lock the screen or change tab: the light goes out | | |
| 8 | Camera: one frame | Ask a question: one picture is sent, the overlay draws on the frozen frame; **Live again** resumes | | |
| 9 | Paste and Photos | iPhone: **Choose from Photos** and **Paste screenshot** load an image. Android and desktop: choose a file and paste with the clipboard | | |
| 10 | Share target (Android) | In Photos or Gallery, Share an image to Updraft: it opens on the screenshot tab and still asks which app it is from | | |
| 11 | Screen capture (desktop only) | Turn on "Capture a window or screen" in Apps, press **Capture a window**, pick a window: one picture appears, the browser's sharing indicator goes away at once, nothing keeps recording | | |
| 12 | RTL layout in Arabic (and Urdu) | Set the app language to Arabic: layout mirrors, the practice phone stays left to right, tabs and arrow keys move the right way, nothing is clipped | | |
| 13 | Notch and safe areas | Rotate the device. Controls stay clear of the notch, the home indicator and the rounded corners; the keyboard does not hide the ask box | | |
| 14 | Confirmation pill tap targets | Run "Send Ava a message": the pill appears; **Allow once** is enabled only after about a second and after the preview has been scrolled to its end; both buttons are easy to hit with a thumb (at least 44 px) | | |
| 15 | Passkey lock | Where Settings offers it: turn on "Lock saved keys with a passkey", remember a key, reload: the first task asks for the passkey; cancel it: the task does not start and says so. Turn the lock off | | |
| 16 | Notification and badge | Turn on "Tell me when a task finishes in the background", allow the permission, start a task that waits for confirmation, switch away: a notification with fixed wording ("Updraft is waiting for your OK.") and a badge appear; coming back clears both; tapping the notification opens the app and does nothing else | | |
| 17 | Headers | `curl -I https://<domain>/` (or `npm run check-headers -- https://<domain>/`): CSP with the exact `connect-src` list and `require-trusted-types-for 'script'`, `Permissions-Policy`, HSTS, `X-Content-Type-Options`, `Cross-Origin-Opener-Policy` | | |
| 18 | Cold-start time on mobile data | Clear site data, load on a mobile connection: the ask box is usable within about 3.5 s; note the time | | |
| 19 | Text size 200% | Set the system or browser text size to its largest: no overlap, no clipped buttons, the apps panel and Settings scroll | | |
| 20 | Built-in model (desktop Chrome) | Where Settings lists "On this device (Chrome built-in AI)": with the model available, a task runs and the browser's network log shows no request; if a download is offered, **Start download** shows progress | | |
| 21 | Saved guides | Run a Guide task on a screenshot, **Save guide**, go offline, reopen, replay with Next and Previous; export, delete, import the file back (it says it was imported) | | |
| 22 | Lessons | Run each of the five lessons with every permission off; the companion points, you tap, the step advances | | |

## Findings

List every **fail** with the device, the row number, what happened and a screenshot or screen recording. Send them to the owner; fixes go through the normal release checklist (`docs/RELEASE.md`).

## iOS guide app (native, phases I2 to I9)

For the native iPhone app in `ios/` (Updraft Guide), not the web app above. Nothing in it has been compiled or run by the person who wrote it: the first compile is the macOS workflow, the first run is yours. Do the build steps in `ios/VERIFY-ON-MAC.md` first, then fill one copy of this table per iPhone. Use at least one iPhone on the newest iOS and one on the previous version. Write **pass**, **fail** (with a note and the build number) or **n/a**. Rows G1 to G12 must pass before a TestFlight upload (`ios/submission/TESTFLIGHT-CHECKLIST.md`).

iPhone model and iOS: `________`  Build: `________`  Tester: `________`  Date: `________`

| # | Check | What to do and what you should see | Result | Notes |
|---|---|---|---|---|
| G1 | Install and first launch | Install from Xcode or TestFlight. Onboarding appears; the provider is Demo; the microphone and speech prompts show the purpose text from `ios/submission/CONSENT-COPY.md` the first time voice starts | | |
| G2 | Demo without a key | Explain tab: choose a screenshot, Explain: an offline answer with two numbered marks appears. Nothing goes to the network (airplane mode works) | | |
| G3 | Broadcast picker and indicator | Guide tab: type a goal, Start, read the consent sheet (it says everything on the screen is visible), I understand. The system picker lists "Updraft Broadcast"; start it. The countdown and the **red status-bar indicator** show | | |
| G4 | Extension memory | Run a broadcast for two minutes over a busy app while Xcode's memory gauge watches `UpdraftBroadcast`: it stays well under about 50 MB and is never killed. Note the peak | | |
| G5 | Frames in the shared container | While broadcasting, `frames/` in the App Group holds at most 3 files; after Stop or the end of the broadcast it is empty; after force-quitting and reopening the app it is empty | | |
| G6 | Landscape frames are upright | Broadcast over a landscape app (a video, a game, Safari rotated). Ask "what now": the answer's marks and the in-app replay show the picture the right way up, not on its side. Repeat with the phone turned the other way | | |
| G7 | Background audio | Start a session, switch to Settings, say "what now": the app stays alive, the first sentence is spoken within a second or two of the picture. A phone call or Siri pauses it and it resumes. "Next" while the guide talks cuts it off | | |
| G8 | Voice per language | For one language that recognises on the device, one that needs Apple's service (the disclosure appears), and one that does neither (typing only): the right path is taken. The guide's own voice is not taken as a command | | |
| G9 | Live Activity | Lock the phone during a session: the Lock Screen shows the goal, the status, the step and Next, Repeat, Stop. Dynamic Island (compact, expanded, minimal) shows the step number and buttons. Next sends one picture; Repeat says the last words again; Stop ends the session and the broadcast | | |
| G10 | Live Activity goes stale | Start a session, force-quit Updraft, wait about three minutes: the activity says "Open Updraft to continue" and the buttons are gone. Opening the app ends the leftover activity | | |
| G11 | Consent is never skipped | Settings > Allowed hosts: remove the provider's host. Press Next on the Live Activity: nothing is sent, the activity says to open Updraft to allow the host. Run the "Explain screenshot" Shortcut: it refuses and says what to do; opening Updraft shows the consent sheet for that host | | |
| G12 | Stop in every place | Start a broadcast, then stop it from each of: the Live Activity, the Control Center control, the red status bar, the Stop button in the app, "Hey Siri, stop Updraft". Each ends the broadcast (the red indicator goes) and the session | | |
| G13 | Control Center control | Add "Updraft Guide" to Control Center. Off: tapping opens Updraft on the guide tab. During a session it shows on; tapping it stops the session | | |
| G14 | Shortcuts and Siri | In Shortcuts: Ask Updraft, Start guide (goal "turn on hotspot"), Stop guide, Explain screenshot all exist. "Hey Siri, ask Updraft" opens the guide tab. Start guide opens the app with the goal ready and still shows the broadcast consent | | |
| G15 | Action Button and Back Tap | Build the recipe in `ios/submission/ACTION-BUTTON-RECIPE.md` (Take Screenshot, Explain screenshot, Speak Text) and run it from the Action Button (or Back Tap). A spoken answer arrives for the screen you were on; no broadcast was needed | | |
| G16 | Share extension | In Photos, share a screenshot, choose "Explain with Updraft": the sheet shows the picture, asks for the host if it is not allowed yet, then shows the answer inside the sheet. Try a 20 MB photo: it still works or says so, and the extension is not killed. With no key saved it says to add one | | |
| G17 | Key only through the shared group | Save a key in the app; the share extension uses it. Delete the key in the app; the extension then says a key is missing. The extension has no button that saves or deletes a key | | |
| G18 | Pointer window (Picture in Picture) | Settings > Pointer window is **off** after a fresh install. Turn it on, run a session: a preview and a button appear. The button starts the window, which stays up over another app, shows the marks and the words, and closes when the session ends or the setting is turned off | | |
| G19 | Local-server providers | With a server on the same iPhone at `http://localhost:11434` (or `:1234`), choose Ollama or the custom provider: a request reaches it. A hosted provider with an `http://` address is refused | | |
| G20 | Languages and layout | Set the app to Arabic: the whole app mirrors, the Live Activity labels are in the user's language where translated, the marks stay on the right places. Text size at the largest: nothing clipped | | |
| G21 | Reset | Settings > Forget all keys and allowed hosts: keys are gone (the share extension agrees), every host asks again. Saved answers keep words only: open one and confirm there is no picture | | |
| G22 | Lock-screen frame read | Lock the phone during a broadcast. Frames written while locked may not be readable: the session simply sees no new picture and does not crash | | |

### Findings

List every **fail** with the device, the row, what happened and a screen recording. Send them to the owner; fixes go through the normal change process.

## iPhone controller (native, phases I12 to I16)

**Written but not finished: completion waits for the owner's 9.7 hardware go/no-go.** For the separate app `UpdraftController` (`ios/`), after the board section below is built and flashed. Nothing in it has run on a phone. Do `ios/VERIFY-ON-MAC.md` first, then the setup in `ios/submission/CONTROLLER-SETUP-GUIDE.md`, then one copy of this table per iPhone (a small and a large screen for C2). Rows C1 to C9 are the nine tests of `docs/NATIVE-APPS-SPEC.md` 9.7 and are recorded in `docs/IPHONE-GO-NO-GO-REPORT.md`: if 2 or 4 fail the controller is not shipped. Write **pass**, **fail** (with a note and the build) or **n/a**.

iPhone model and iOS: `________`  Build: `________`  Board firmware build hash: `________`  Tester: `________`  Date: `________`

| # | Check | What to do and what you should see | Result | Notes |
|---|---|---|---|---|
| C1 | Typing ladder (9.7 item 1) | For each profile (composite, keyboard only, USB keyboard plus BLE mouse) type "hello", "Hello", "a1!?" and an emoji into Notes by rung 1, 2 and 3. Record which arrive and whether Shift works. Set `shiftVerified` only if 20 of 20 pass | | |
| C2 | Pointer accuracy (9.7 item 2) | Calibrate, then click 100 targets 44 points tall at random places on two screen sizes. At least 95% must land. Repeat after rotating the phone (calibration is per orientation) | | |
| C3 | One BLE link for HID and commands (9.7 item 3) | Run HID and commands on one link, then USB HID plus BLE commands. No dropped report, a 1-count move under 60 ms, no reconnect in 10 minutes | | |
| C4 | Broadcast at 720 px, 5 frames a second (9.7 item 4) | A 10-minute Drive session; Xcode's memory gauge on `UpdraftControllerBroadcast` under 45 MB, median frame latency under 250 ms, the broadcast ended 0 times | | |
| C5 | Background life with voice (9.7 item 5) | 30 minutes with voice active while another app is in front: alive, recognising, speaking, no stop | | |
| C6 | Pasteboard from the background (9.7 item 6) | Write the local-only 10 s item while Updraft is in the background, then paste: 10 of 10, or rung 2 is removed. The pasteboard is empty afterwards | | |
| C7 | Pointer click or finger touch (9.7 item 7) | With a confirmation up, click with the pointer and touch with a finger on its buttons: the two are told apart 20 of 20, or confirmation by touch stays off (the Allow button is not shown) | | |
| C8 | Ten standard tasks (9.7 item 8) | Time ten tasks end to end with the confirmations the default asks for, against the Android controller. At least 8 finish; median under 2.5 s from end of speech to the first action | | |
| C9 | Pre-submission question (9.7 item 9) | Send `ios/submission/CONTROLLER-REVIEW.md` question with the report; record the written answer | | |
| C10 | Confirmation by number | In Drive, a tap asks; the two-digit number shows in the app and on the Lock Screen and is **never spoken**; saying it allows; saying a wrong number three times cancels the step | | |
| C11 | Confirmation by the board's button | The same ask: press the board's button once while its LED pulses white: it allows and does not stop. Two presses within 2 seconds stop | | |
| C12 | Pay and sign-in | With "Allow payments and sign-ins with the board button" **off**: a Checkout or Sign In target is refused. **On**: it asks, no number is shown, and only the board's button allows | | |
| C13 | Blocked screens | Open the passcode prompt, a Wallet sheet, Settings and a bank app's sign-in while a Drive run is on: nothing is typed or tapped, the run ends as protected, and no frame goes to the model | | |
| C14 | Stop everywhere | Stop from: the app's Stop, the Lock Screen Live Activity, Control Center, the board's button, saying "stop", ending the broadcast, unplugging the board. Each ends the run within a second and the pointer stops mid-move | | |
| C15 | Kill switch | Engage it (Control Center control off, or Setup): the run stops and no run can start until you turn it on **inside Updraft**; a Shortcut or the Live Activity cannot turn it on | | |
| C16 | Unexpected touch | During a run touch the screen with a finger: the run pauses; it resumes only on **Resume**, and looks at the screen again | | |
| C17 | Unknown front app | Start in an app you did not open through Updraft: only `open` and `press home` run; a tap is refused until Updraft opened the app and read its name | | |
| C18 | Fast-path Shortcut (phase I15) | Bind a Shortcut to Notes in Setup. Say "open Notes": the app opens through the Shortcut in under 300 ms from the allowed command (read Setup > Timing), after the confirmation. Delete the Shortcut: Spotlight opens it. A Shortcut that opens another app is not believed (Spotlight runs) | | |
| C19 | Intents only prefill (phase I15) | Run "Prepare a task", "Prepare to open an app", "Prepare an action" and "Prepare a workflow" from Shortcuts and Siri, also with the phone locked: Updraft opens on Drive or Workflows with the text ready; **nothing runs, the microphone stays off, no confirmation appears**. "Stop" from a Shortcut stops a run | | |
| C20 | Workflows (phase I15) | Save a 3-step task. Run it: each step asks as usual (3 confirmations at most per run) and stops with "This step was recorded in X" when another app is in front. Import a file: it is marked imported, shows its steps first, and its typed text is flagged. Say "run <name>" for one with no inputs: it starts; with inputs it only selects it | | |
| C21 | Workflow waits | A workflow with `waitfor "Done" 5000` waits for the text and continues; with text that never comes it stops after the time; `expect` stops at once | | |
| C22 | Timing (phase I15, 9.6) | Setup > Timing after 20 runs: fast path under 300 ms, tracked click under 800 ms, homing about 400 ms extra, speech to first action 1.5 to 2.5 s, workflow step under 1 s. Record the medians. The log holds only numbers (check by exporting the app's defaults: no screen text) | | |
| C23 | Hide and find the pointer | Let AssistiveTouch hide the pointer (Auto-Hide on): the next action homes (about 0.4 s extra) and still lands | | |
| C24 | Lock and unlock | Lock the phone during a run: it stops or waits and does nothing while locked; after unlock it asks again before continuing | | |

### Findings

List every **fail** with the device, the row, what happened and a screen recording. Send them to the owner.

## HID bridge board (firmware, phases F1 to F3 and I16)

**Written but not finished: completion waits for the owner's 9.7 hardware go/no-go.** The firmware (`firmware/hid-bridge`) compiles and its host tests pass; nothing has run on a board. Build and flash with `firmware/hid-bridge/FLASHING.md`. Use a logic analyser or a second computer where a row says timing. One copy per board and per output profile.

Board: `________`  Firmware build hash: `________`  Profile: `________`  Tester: `________`  Date: `________`

| # | Check | What to do and what you should see | Result | Notes |
|---|---|---|---|---|
| B1 | Enumeration | Plug the board into the iPhone: AssistiveTouch > Devices lists a mouse and a keyboard; the LED is off (idle). Nothing else (no storage, no serial) shows on a computer in the release build | | |
| B2 | Pairing window | Hold the button 5 seconds: blue double blink for 60 seconds. A pairing attempt outside the window is refused. Starting a pairing erases the old one | | |
| B3 | Pairing code | The four digits blink (a zero is one long blink); the right code commits, a wrong one fails, the app never shows the code itself | | |
| B4 | Bond is not enough (H1) | With the board bonded to the phone, use a second app or `nRF Connect` to write a command to the command characteristic: refused. Only Updraft's authenticated frames act | | |
| B5 | Replay (H1) | Capture a `move` frame and send it again: refused, nothing moves | | |
| B6 | Stop latch (H2) | Press the button while armed: red, steady, within 100 ms. Reconnect, power-cycle the phone, send commands: nothing moves. Double press: back to idle (not armed). The app must arm again; the app cannot clear red | | |
| B7 | Stop mid-gesture (H3) | Start a long drag and press the button: the button and keys are released within 100 ms (analyser) and the phone shows no stuck press | | |
| B8 | Link loss and heartbeat (H3) | Walk out of range or turn Bluetooth off in a run: everything is released within 1.5 s of the last accepted frame (100 ms after the link drops) | | |
| B9 | End of command (H3) | After every command type (move, button, wheel, key, text, consumer, home) nothing stays down | | |
| B10 | No radio extras (H4) | Scan for Wi-Fi access points and OTA services from the board: none. Unplug and re-plug: no stored sequence runs, nothing moves without an app command | | |
| B11 | LED states | Off idle, green flash armed, amber hold, white pulse confirm pending, red stopped, blue pairing, red fast blink fault: each as the table in `firmware/hid-bridge/HARDWARE.md` | | |
| B12 | Confirmation press | While the LED pulses white, one press confirms and does not stop; two within 2 seconds stop even if the app keeps asking | | |
| B13 | Profiles | `composite`, `keyboard_only`, `pointer_only` and the BLE profiles: the commands outside the profile are refused (E_PROFILE) | | |
| B14 | Cable and power | Which cable and adapter give the board enough power from the iPhone; the unplug case ends a run | | |

### Findings

List every **fail** with the board, the row and what happened. Firmware fixes go through `firmware/hid-bridge` as a new build hash; repeat B1 to B14 on the new build.

### iPhone controller: items from the security review

- [ ] App lifecycle order (`didEnterBackground` / `willEnterForeground` / `didBecomeActive`) around Spotlight and app launches; `applicationState != .background` under Spotlight and Control Center. Updraft's own screen must never be believed to be another app.
- [ ] No app can intercept Cmd-Space (Spotlight).
- [ ] Cost of pointer look-alike counting at 720 px and the rate of false "two pointers" aborts on real screens; how often the 30 px nudge fires.
- [ ] Spoken confirmations: echo tail, the recogniser's final result arriving, and a 120-character prompt fitting inside the 24 s.
- [ ] Dynamic Island and Lock Screen layouts with the full confirmation text.
- [ ] During pairing, the app connects only to the board the user picked (see the open item on peripheral selection).

## Android phone controller (native, phases A6 to A16)

For the native app in `android/` (Updraft, two flavors), not the web app above. Nothing here has run on a phone: the JVM and Robolectric tests, the injection suite and the minified release build pass in the container, which has no emulator and no device. Build the APKs with `android/README.md`, sign them or use `UPDRAFT_DEBUG_SIGN_RELEASE=1` for a trial (`android/release/SIGNING.md`), install, then fill one copy of this table per phone. Use one Pixel on the newest Android and one vendor skin (Samsung, Xiaomi or similar), at least one on Android 14 or later and one on Android 12 or 13 (minSdk is 31). Test the `full` APK for every row and the `play` APK again for rows marked **(play)**. Write **pass**, **fail** or **n/a** in Result and put anything surprising in Notes. Rows D7.n and DR.n are the device items recorded in `android/TOOLCHAIN.md` (phase A7 and the security review of A6 to A8), one row per item.

Phone model and Android: `________`  Flavor and build: `________`  Tester: `________`  Date: `________`

| # | Check | What to do and what you should see | Result | Notes |
|---|---|---|---|---|
| D7.1 | Event delivery and dormancy (TOOLCHAIN A7-1) | Diagnostics shows the service state. Dormant: `setServiceInfo` with event types 0 and own package delivers nothing (switch several apps, nothing is counted). Active: the permitted packages and the launcher deliver `WINDOW_STATE_CHANGED` (and `WINDOWS_CHANGED` where it comes at all) | | |
| D7.2 | Windows and layers (A7-2) | `rootInActiveWindow` and `windows` (interactive windows flag) give the permission dialog, the keyguard and the keyboard window as assumed (type, layer, owner package). Compare Pixel and the vendor skin | | |
| D7.3 | System prompt ids (A7-3) | Open each: keyguard, biometric prompt, media-projection consent, device-admin screen. Each reads as protected (empty table, only `press home` works). Add any id that differs to `ProtectedSurfaces` and the recorded screens | | |
| D7.4 | No IME action (A7-4) | `AccessibilityNodeInfo` offers no IME action: a text field with a Send action key still asks before Enter. On Android 16 or a vendor skin, check whether an IME action now exists | | |
| D7.5 | Secure windows (A7-5) | A window with `FLAG_SECURE` (a banking app, the password manager, a private tab): no frame is taken, the capture error is handled once and the window is not retried. A secure window with no password field does not read as an ordinary screen once the screenshot probe has run | | |
| D7.6 | App profile ids (A7-6) | For each messenger in `shared/data/app-profiles.json`, the listed ids and names match the installed version. Fix the file where they do not (they are from public knowledge and unverified) | | |
| D7.7 | Reader speed (A7-7) | Diagnostics performance lines: `ScreenReader.read()` on a 400-node tree is about 25 ms median and 60 ms p95 or better on a mid-range phone. Note the model and the numbers | | |
| D7.8 | Launcher labels (A7-8) | Launcher icon labels with badge suffixes ("Chat, 3 notifications") match up to the first comma; try two other launchers and note any other label form | | |
| D7.9 | Node recycling (A7-9) | Run a 50-step workflow on Android 12 and 13: no leak, no crash. (`recycle()` is not called; from Android 13 it is a no-op.) | | |
| DR.1 | Default launcher (review item 1) | `HomeLookup` names the real home app on a Pixel and the vendor skin (not `android`, not Settings). Change the default launcher: the world is republished (at the next panel change or service start today) and the new launcher is the one that opens apps | | |
| DR.2 | Input method editor (review item 2) | With a field of a permitted app focused, `getCurrentInputEditorInfo()` gives its package and input type; a password field reports a password type. With a keyboard that returns null, text entry falls back to `SET_TEXT` and keys are refused: write which keyboards do which | | |
| DR.3 | Launch from the service (review item 3) | A tap on a launcher icon starts the app through its launch intent from the service. Confirm on Android 14, 15 and 16 | | |
| DR.4 | Widgets (review item 4) | A widget of another app that shows an enabled app's label: a tap on that row starts the real app, and the widget receives nothing | | |
| DR.5 | Biometric and credential prompt (review item 5) | With System UI switched on in Apps, the biometric or credential prompt reads as empty, `press back` is refused as protected and only `press home` works | | |
| DR.6 | Service on without the app (review item 6) | Switch the service on in system settings without ever opening Updraft: nothing is read (Diagnostics shows no admitted events) until the disclosure is agreed | | |
| D6.1 | Install, first launch, disclosure | Fresh install: the welcome screen, then the disclosure with its five blocks and two buttons. **Not now** leaves settings working and the disclosure returns on "Turn on control". **Agree and continue** opens the system Accessibility screen. The service is listed once, with Updraft's own description | | |
| D6.2 | Biometric, screen lock | "Ask for my screen lock before using saved keys": the prompt appears, saved keys unlock for 8 hours, a new fingerprint enrolment invalidates the key and asks for the key again | | |
| D6.3 | Backup | `adb backup`, Auto Backup and a device-to-device copy carry no keys, no settings, no workflow, no self-test record (they are in `noBackupFilesDir` or excluded) | | |
| D9.1 | Overlay and number labels | "Show numbers" draws badges over a permitted app, never over a protected surface; "click 3" taps what badge 3 sits on; "hide numbers" clears them. Touch through the badges works. The pointer and ink layer do not block a touch | | |
| D9.2 | Confirmation pill | Ask for a send in a permitted messenger: the pill appears, a touch on Allow within the first 700 ms does nothing, a real touch after it allows, another app's overlay on top of Allow makes the touch count as no, Stop and the 24 s timeout answer no. The spoken two-digit number works and is ignored while Updraft talks | | |
| D9.3 | Kill switch | Volume down twice within 400 ms, the notification Stop, the quick-settings tile and the spoken "stop" each end a run and a hands-free session within one command, with airplane mode on and no model reachable | | |
| D9.4 | Sensitive apps | A banking app, an authenticator and Settings: every action asks, no frame is taken, no names are read when `read` is off. A finance app missing from the list is "normal" until marked: note any such app you use | | |
| D10.1 | Voice, recogniser | Dictate a command in two languages: the recogniser opens, partial text shows, early commands (scroll, page, back) run at once, "stop" works while Updraft is speaking. The microphone indicator is on only while listening. A different app taking the microphone ends listening cleanly | | |
| D10.2 | Voice, own speech | Let Updraft read an answer aloud with the loudspeaker up: its own words never become a command or a confirmation, also with a Bluetooth headset | | |
| D10.3 | Microphone service | The foreground service starts only after a touch on the switch, the ask-box microphone or the pill microphone, shows its notification, and ends with the session. Boot, an intent or the wake word cannot start it | | |
| D11.1 | Wake word (absent) | This build ships no wake-word model: the setting is not on any screen. If the owner adds a verified model set, repeat with it on and with the screen off and locked (it must pause) | | |
| D12.1 | Frames and screenshot | With capture on, a run over an ordinary app sends one 1,024 px frame at most once a second. "Take a screenshot" saves a PNG in the private cache, never to a model, refused on the lock screen, a secure window, a credential screen and a sensitive app. Check the picture is only the window in front on Android 12 and 13 (other windows black) | | |
| D12.2 | Recording | Record 1 to 30 s: the system consent dialog every time, a mediaProjection notification, stops at the length, on screen off, on lock and on Stop. The file is only in the private cache, shared only through the share sheet, deleted after 2 minutes or 10 minutes or by the person | | |
| D13.1 | Workflows | Record a workflow ("save what I just did"), run it by touch and by voice (no inputs only). An imported file shows its steps first and a step in an app that is not in front is refused. A workflow never starts from a notification, intent or tile | | |
| D14.1 | Realtime voice | Talk live with the provider the owner chose: first audio in under a second on a good link; the kill switch, "stop" and a touch outside Updraft end it; the model's voice never confirms; Stop in the notification works; a call or the screen going off ends it | | |
| D14.2 | Hands-free session | Start with the device credential: sends and calls still ask; the session ends after five minutes of lock or sleep and when the phone slept (a gap between ticks) | | |
| D15.1 | Offline packs | Download a speech or model pack on Wi-Fi: hashes are checked, a pack that fails its evaluation never plans, airplane mode still runs instant commands | | |
| D16.1 | Self-test on a phone | First launch after install: Diagnostics > Safety check shows "passed 300 cases in N ms" with N under 100. Update the app (install the same build with a higher version code): it runs again. Install a system update (or a Mainline ICU update): it runs again. Any failure disables acting with "Updraft's safety check failed on this device" (`perm:policy`) and names the failed functions, never any text; then send the owner the function names | | |
| D16.2 | Release APK installs and runs | Install the signed release APK (and the `play` one separately). It starts, the disclosure appears, an instant command works. Obfuscated names do not break anything: workflow import and export, provider calls, the share sheet, the notification and the tile all work | | |
| D16.3 | Release logging | `adb logcat` during a run, a voice session and a confirmation, on the release APK: no line carries screen text, speech, model output or the confirmation number | | |
| D16.4 | Play flavor (play) | In the `play` APK there is no model-planned mode in the mode list; a model can explain and draw but nothing it writes ever taps or types | | |
| D16.5 | One flavor at a time | Installing `full` over `play` (same application id and key) or the reverse keeps the settings and re-runs the self-test. Without the same key the install is refused | | |
| D16.6 | Key and signing | `apksigner verify --print-certs` shows the owner's certificate and not the debug one on every release APK; the SHA-256 in the release notes equals `sha256sum` of the file | | |

### Accounts (Android, build with `config/accounts.json`; none of this has run against a real project)

| # | Check | Expected | Pass/Fail | Phone |
|---|---|---|---|---|
| DA.1 | Disclosure with accounts | The last block says the phone's content is never collected, and names the email address and Google Firebase. A phone that had agreed to the earlier text is asked again. A build without the configuration shows no sentence about accounts and no Account item anywhere | | |
| DA.2 | Skip | Onboarding ends with "Continue with Google", "Use email", "Continue without an account". Skipping leaves every feature working; nothing contacts the sign-in service (check with a traffic log) | | |
| DA.3 | Email | Create an account, open the verification mail, "I have verified", sign out, sign in, reset the password | | |
| DA.4 | Google | "Continue with Google" opens the system sheet and signs in, on the release APK as distributed (the Play App Signing SHA-1 is registered). On a phone without Play services the app says to use email | | |
| DA.5 | Delete | Settings, Account, Delete account asks who you are again and deletes; the user is gone in the Firebase console. The public page https://updraft-app-741697.web.app/delete-account opens and its placeholders are filled in | | |
| DA.6 | Capture and control | With an account screen open, a screenshot or recording is blank there, a spoken or typed command does nothing, and Stop still works | | |
| DA.7 | Offline | Signed in, airplane mode: Stop, permissions, the log and instant commands work | | |

### New voice features (both flavors; check `play`)

| # | Check | Expected | Pass/Fail | Phone |
|---|---|---|---|---|
| DV.1 | Acting while speaking | Say "scroll down and then go back" slowly: the scroll happens before you finish. A send, a type or a tap waits for the end. With "Act while I am still speaking" off nothing is cut into steps | | |
| DV.2 | Opening early | "open <allowed app> and scroll down": the app opens while you speak; a sensitive or ambiguous app does not. With "Open apps while I am still speaking" off it waits | | |
| DV.3 | Switches off | With every group of This phone off, "turn on the torch" and "set a timer for one minute" do nothing and say which switch is off | | |
| DV.4 | Sound, torch, clock | With the groups on: volume up and down, mute, pause, torch on and off, set a timer and an alarm, stop a ringing alarm | | |
| DV.5 | System screens | Notifications, quick settings, recent apps, previous app, split screen, lock | | |
| DV.6 | Drafts | a settings page (for example Wi-Fi), the dialer with a number, a map, the camera, a text and an email draft: each opens filled in and nothing is called, sent or saved | | |
| DV.7 | Calls | A ringing call: "answer" asks first, also inside a hands-free session; "hang up" ends the call | | |
| DV.8 | Languages | The device phrases above are English only; in another language they are not understood and nothing happens | | |

### Findings

List every **fail** with the phone, the row, what happened and a screen recording or `adb logcat` excerpt (check it for private text first). Fixes go through the normal change process.
