# Google Play listing (the `play` flavor)

Character limits are Play's. Text is English; translate the same statements for the other store languages, keeping every claim as it is.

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

You decide what it can do.
* It starts with no permissions. You turn on one app at a time, and for each app what Updraft may do there: read, tap, type, send.
* Banking, payment, password and system apps are protected. Updraft never reads or types a password and never touches the system's own dialogs.
* Before it sends a message, pays, calls or deletes, it asks you, and only a real touch on Allow or the number shown on screen says yes.
* A stop is always one move away: press volume down twice, say "stop", or use the notification or the quick-settings tile.
* It does nothing while the phone is locked or the screen is off.

Your data stays yours.
* No account, no advertising, no analytics, no crash reporting. The developer receives nothing.
* Speech is recognised on the phone unless you switch on a network recogniser. Phones without on-device recognition (Android 12) need that switch
  for voice; typing commands works on every phone.
* If you ask Updraft to explain or describe a screen with a model, the screen text goes only to the provider you chose, with your own key, during that task.
* Keys are sealed by the phone's hardware-backed storage and never leave it, and no backup carries them.

Important: Updraft uses Android's Accessibility API to read the names and text of controls and to tap, type and scroll on your behalf. It explains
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

Fixes commands doing nothing. The new default mode, "Do what I say", carries out what you say or type: scroll down, open an app, go back, show numbers, click a number. Dry-run now says on the Home screen that nothing is tapped, onboarding asks which mode to start in, and a request Updraft cannot do gets a spoken and written answer. No AI model ever taps for you.

## What not to claim

* Do not call Updraft an accessibility tool or say it is made for people with disabilities until Google has accepted that (7.7).
* Do not say the phone "cannot be hacked". The honest limits are in `docs/NATIVE-APPS-SPEC.md` 7.3 and `docs/PENTEST-SCOPE.md`.
* Do not offer the `full` flavor (model-planned control) on Play. It is built and shared outside Play.
