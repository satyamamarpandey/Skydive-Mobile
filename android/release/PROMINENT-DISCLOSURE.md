# Prominent disclosure and consent (Google Play, both flavors)

Policy: "Use of the AccessibilityService API" (`docs/NATIVE-APPS-SPEC.md` 7.7). The disclosure is shown inside the app, in normal use, before the system
Accessibility settings screen is opened, with two buttons. `WorldFeed` publishes no world (the service reads nothing) until the stored settings hold
consent to the current text (`DISCLOSURE_VERSION`), also when the service was switched on from the system settings without ever opening the app.

## The text on the screen (English; strings `n.disclosure.*` in `shared/data/native-locales/en.json`)

**Before Updraft can control this phone**

**What it is used for.** Updraft uses Android's Accessibility API to read the names and text of the controls on the screen, in the apps you permit, and to tap, type and scroll in them when you ask. If you switch them on in This phone, it also changes the volume, controls playback, turns the torch on and off, sets alarms and timers, shows the notifications, quick settings and recent apps, locks the phone, opens other apps with your words filled in, and answers or ends a call, when you ask.

**What data it can see.** The content of the screen of the apps you permit, only while a task you started is running.

**Where it goes.** Only to the model provider you choose, with your own key, during that task. Speech is recognised on this phone unless you switch on the network recogniser.

**What it never does** (a build with no accounts configured). Nothing is collected by the developer. Nothing is read in apps you have not permitted. Passwords are never read or typed. It asks you before it sends, pays, calls or deletes. A timed hands-free session, which only you can start with your screen lock, stops asking about some of these until it ends, but never about paying.

**What it never does** (a build with accounts configured, which is the build going to Play; it replaces the paragraph above). Your phone's content is never collected by the developer. If you create an account, your email address and sign-in details are kept by Google Firebase Authentication; with Google sign-in, Google may also pass your name and picture, which Updraft asks Firebase to discard. Nothing is read in apps you have not permitted. Passwords are never read or typed. It asks you before it sends, pays, calls or deletes. A timed hands-free session, which only you can start with your screen lock, stops asking about some of these until it ends, but never about paying.

Buttons: **Agree and continue** and **Not now**. "Not now" leaves a working app (settings, the other screens); the disclosure is shown again when the
person asks Updraft to take control.

If this text changes, `DISCLOSURE_VERSION` is raised and every person sees it again before anything is read. `ReleaseDocsTest` compares this file with
the strings in `en.json`, so the two cannot drift apart.

## Play Console: Permission Declaration Form (Accessibility API)

* **Core functionality that needs the API:** a hands-free phone controller. The person says or types what to do ("open settings", "click 3",
  "scroll down", a workflow they recorded), and Updraft performs the touch the person would have made, in the apps the person allowed.
* **Is it an accessibility tool?** Not declared. `isAccessibilityTool` is false in both flavors (7.7). Whether to apply for that status is the owner's
  decision with Google.
* **`play` flavor (the one for Play):** deterministic control only: instant commands, numbered labels, pointer, saved workflows (a static, human-written
  script). A model may explain or draw on the screen; no path leads from model output to an action (tested: `ActionScansTest` and `KillSurfacesTest` scan the
  sources, and `InjectionSuiteTest.inThePlayFlavorTheSameModelActsOnNothingAnywhere` runs the hostile model against the play build).
* **Device controls through the API** (each group off until the person turns it on in This phone): show the notifications, quick settings and recent apps, go back to the previous app, split the screen, lock the phone, and answer or end a call (global actions), only for the person's own words.
* **Data accessed through the API:** names, text and positions of controls in the apps the person permitted, only during a task the person started.
  Never password fields, never a window the OS reports as secure, never a protected surface (system dialogs, Updraft's own windows).
* **Where it goes:** to the model provider the person chose with their own key, only during that task. No screen content goes to the developer. The optional account (email, sign-in details) is separate from the API: it never carries anything the service reads.
* **Safety limits (each tested):** dormant by default; no events requested without a run; text-changed and notification events never requested; the
  person's confirmation (a real touch, or the unspoken number) before send, pay, call, delete and credentials; kill switch in one command (volume down
  twice, the notification, the tile, spoken "stop").

## Video for the Play review (what to record)

1. Fresh install, first launch: the welcome screen, then the prominent disclosure, with its text readable, including the sentence about the optional account (record the build you upload).
2. Tap **Not now**: the app still works (settings, apps list); then ask for control and see the disclosure again.
3. Tap **Agree and continue**: the system Accessibility settings screen opens; turn Updraft on; return.
4. Allow one app; say "open settings" is refused for a protected app and "open <that app>" works.
5. A core feature: "scroll down", "click 3" after "show numbers". Show the pill asking before a send, and Stop.
6. The data-safety page and the privacy text in Settings.
