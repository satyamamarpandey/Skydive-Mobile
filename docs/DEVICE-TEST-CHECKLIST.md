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
