# Google Play listing (the `play` flavor)

This is the text for the release with optional accounts. The store folder (`store/play/`) holds the files that are uploaded. Character limits are Play's. Text is English; translate the same statements for the other store languages, keeping every claim as it is.

## Title (30)

Updraft: voice phone control

## Short description (80)

Control your phone by voice, app by app, and confirm anything risky first.

## Full description (4000)

Updraft lets you operate your phone with your voice, and only in the apps you choose.

Say what you want: "open settings", "scroll down", "show numbers", "click 3", "go back". Updraft makes the touch you would have made. Record a
sequence you repeat as a workflow and run it by name.

Three modes, chosen by you. "Do what I say" (the default) carries out your own commands. "Dry-run" only rehearses: nothing is tapped, and the Home
screen says so. "Guide" lets an AI model you connect explain what is on the screen and point at it, and never taps. In no mode does an AI model tap,
type or scroll for you. If you say something Updraft cannot do, it tells you what to try.

New in this version.
* Optional sign-in with email or Google. An account only identifies you: it does not sync, back up or unlock anything. Delete it in Settings, Account,
  or at https://updraft-app-741697.web.app/delete-account
* It can act while you are still speaking: safe steps such as scrolling, going back or home, showing numbers or opening an app you allowed. Everything
  else waits until you stop. You can turn this off.
* Phone controls you say or type in English, each group off until you turn it on in This phone: volume and playback, torch, alarms and timers,
  notifications, recent apps and lock, settings pages, dialer, map or camera, a text or email drafted for you to send yourself, and answering (it
  always asks) or ending a call.

You decide what it can do.
* It starts with no permissions. You turn on one app at a time, and for each app what Updraft may do there: read, tap, type, send.
* Banking, payment, password and system apps are protected. Updraft never reads or types a password and never touches the system's own dialogs.
* Before it sends a message, pays, calls or deletes, it asks you, and only a real touch on Allow or the number shown on screen says yes. A timed
  hands-free session that you start with your screen lock stops asking about some of these until it ends, but never about paying.
* A stop is always one move away: press volume down twice, say "stop", or use the notification or the quick-settings tile.
* It does nothing while the phone is locked or the screen is off.

Your data stays yours.
* No advertising, no analytics, no crash reporting. An account is optional. If you create one, your email address and sign-in details are kept by
  Google Firebase Authentication; with Google sign-in, Google may also pass your name and picture, which Updraft asks to have discarded. Nothing on
  your phone is sent to the developer.
* Speech is recognised on the phone unless you switch on a network recogniser. Phones without on-device recognition (Android 12) need that switch
  for voice; typing commands works on every phone.
* If you ask Updraft to explain or describe a screen with a model, the screen text goes only to the provider you chose, with your own key, during that task.
* Keys are sealed by the phone's hardware-backed storage and never leave it, and no backup carries them.

Important: Updraft uses Android's Accessibility API to read the names and text of controls and to tap, type and scroll on your behalf and, for the
controls you switch on, to show system screens, lock the phone and answer or end a call. It explains
this and asks for your agreement before it asks you to switch the service on, and you can say "Not now" and still use the rest of the app.

Works in 14 languages for commands: English, Arabic, Bengali, German, Spanish, French, Hindi, Indonesian, Japanese, Portuguese, Russian, Turkish,
Urdu and Chinese.

## Category and tags

Tools. Tags: voice control, hands-free, productivity.

## Contact and policy

Support address and privacy-policy URL: set by the owner (`docs/OWNER-CHECKLIST.md`).

## Content rating and target audience

Not directed at children. No user-generated content, no ads, no purchases.

## Release notes (500)

Optional sign-in with email or Google (the app works without it). It can act while you are still speaking on safe steps. Phone controls you switch on: volume, torch, alarms and timers, system screens, settings pages, drafts you send yourself, answering or ending calls (English).

## What not to claim

* Do not call Updraft an accessibility tool or say it is made for people with disabilities until Google has accepted that (7.7).
* Do not say the phone "cannot be hacked". The honest limits are in `docs/NATIVE-APPS-SPEC.md` 7.3 and `docs/PENTEST-SCOPE.md`.
* Do not offer the `full` flavor (model-planned control) on Play. It is built and shared outside Play.
