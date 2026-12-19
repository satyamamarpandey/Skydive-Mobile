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
