# Play Console: ready-to-paste answers

Basis: the `play` flavor at commit `f42a9ba` (version `0.1.0`, `applicationId dev.updraft.android`, minSdk 31, targetSdk 37), no accounts. Nothing here was submitted to Google and no Google account or Console was used. The rules quoted here were re-read on Google's public Play Console Help pages on 2026-12-23 (preview assets, Metadata policy, Data safety, account deletion, AccessibilityService API, foreground service types, User Data policy); the live form's wording and order can still differ from what is listed, so match each answer to its question. Text in quotation blocks is meant to be pasted. **[OWNER]** marks what only the owner can truthfully decide or supply.

Files for the listing: `en-US/` and the 13 other locale folders (title, short description, full description), `en-US/icon.png`, `en-US/featureGraphic.png`, `data_safety.md`, `../site/`. Screenshots are in `en-US/phoneScreenshots/` (8), `en-US/sevenInchScreenshots/` (4) and `en-US/tenInchScreenshots/` (4); how they were made and what is staged in them is in `../README.md`.

## Before anything is submitted: the listing's main claim does not hold in this build

Found while checking the listing against the code on 2026-12-23. It is not fixed here, because the fix is in the app and this folder holds only store material.

* The listing, the screenshots' headings, the feature graphic and the accessibility declaration below all say that a spoken or typed command ("scroll down", "go back", "click 3", "open" an app) is carried out.
* In the `play` build a command the person types or says is started with the mode from Settings (`ServiceHost.start` calls `sess.run(u, s.mode)`), and the `play` build offers only **Dry-run** and **Guide** (`AppController.availableModes`; the settings loader turns a stored Drive into Dry-run). In Dry-run the gate answers every acting command with "planned only (dry run)", and in Guide it refuses it. A probe of the session class of the play build gave: Dry-run, "go back" and "scroll down": 0 actions, "dry run: nothing was changed"; Guide: 0 actions; Drive: 1 action each. The existing test `thePersonsOwnInstantCommandsStillWork` passes only because it asks for Drive directly.
* What does act in the `play` build as it stands: a saved workflow started with Run or by saying "run" and its name (it runs in Drive), "take a screenshot", and screen recording. "Show numbers" shows the labels.
* This was read from the code and measured in a unit-level probe, not seen on a phone. **[OWNER]** Confirm on a device with the play build: turn control on, allow Clock, type "open clock".

Until this is settled, do not publish the listing and do not record the review videos: step 5 of Video 1 would fail, and a listing whose main feature does not work breaks Play's rule that the description must match what the app does. Two ways out, the owner chooses: (a) make the person's own commands act in the `play` build (the specification, `docs/NATIVE-APPS-SPEC.md` 7.7, says the `play` flavor has instant commands, numbers and workflows; model-written commands stay refused by the device gate either way), then re-run the tests and re-check this folder; or (b) keep the build and rewrite the title, descriptions, headings and declaration around saved workflows.

## Store settings

| Field | Answer |
|---|---|
| App name | the text in `<locale>/title.txt` |
| Default language | English (United States) `en-US` |
| App or game | App |
| Free or paid | **[OWNER]** The repository states no price and no purchases. Free is assumed throughout; a free app cannot later become paid. |
| Category | Tools |
| Tags | Voice control, Hands-free, Productivity (pick the closest tags the form offers) |
| Contact email | **[OWNER]** an address you read. It is shown publicly. |
| Website | **[OWNER]** the URL of `store/site/index.html` once hosted |
| Privacy policy | **[OWNER]** the URL of `store/site/privacy.html` once hosted and its three placeholders replaced |
| Icon and feature graphic | `en-US/icon.png` (512 x 512, 32-bit PNG), `en-US/featureGraphic.png` (1024 x 500, no alpha). See `alt/icon-launcher-match.png`: the Android launcher icon is a plainer mark (white arrowhead on flat blue) than `icons/icon.svg` used for the store icon. Play expects the store icon to match the launcher icon; **[OWNER]** choose either the store icon here, or `alt/icon-launcher-match.png`, or update the launcher resources to the full artwork. |

## App access

> Updraft has no account and no sign-in. Every screen is reachable without credentials. The core feature needs one setting that only the person using the phone can change: Android's Accessibility settings. To review it: open Updraft, tap Continue, read the disclosure, tap "Agree and continue", turn Updraft on in Accessibility settings, return, open Apps, allow one ordinary app (for example Clock or Calculator: turn it on and turn on "Read content" and "Tap, type and scroll"), and say or type "open clock", "show numbers", "click 3", "scroll down". Do not use the Settings app for this: Updraft treats Settings, banking, payment and password apps as sensitive, so they need the screen lock to turn on and Updraft asks before every action in them. See "Before anything is submitted" above: in the build at this commit these commands are only planned, so re-test this paragraph on the build you upload. Features that use a model (explaining a screen, Guide, live voice) are optional and need the tester's own provider key; the core feature does not.

**[OWNER]** If you want the reviewers to try the model features, you can add a low-limit test key here, but it is visible to Google staff and anyone with Console access; the app is fully reviewable without one. When accounts ship, add: "Signing in is optional. Test account: ..." with a verified email and password.

## Ads

"Does your app contain ads?" **No.** The app has no advertising SDK and no ad permission.

## Content rating questionnaire

Category: **Utility, Productivity, Communication, or Other** (not Game, not Social). Typical answers; read each question and correct any that does not fit:

| Question | Answer |
|---|---|
| Violence, blood, sexual content, nudity, profanity, crude humor, controlled substances (use, reference, depiction), gambling, simulated gambling | **No** to each. The app has no content of its own. |
| Does the app let users interact or exchange content with each other (chat, sharing, forums)? | **No.** The app has no user-to-user feature. It makes touches in other apps at the person's request; it does not provide messaging. |
| Does the app share the user's current location with other users? | **No** |
| Does the app allow users to purchase digital goods? | **No** |
| Does the app provide unrestricted access to the internet or web browsing? | **No.** It connects only to the model or voice provider the person set up. |
| Is the app a news or health product, or does it promote or sell regulated goods? | **No** |

Expected result: the lowest rating (everyone). **[OWNER]** You attest that the answers are true; re-read them against the build you upload.

## Target audience and content

* Target age groups: **18 and over** is the suggested choice, because the app can operate banking-adjacent and messaging apps on the person's behalf. **[OWNER]** You may choose to include 13 to 17; do not include anyone under 13.
* "Could the app appeal to children?" **No**: no cartoon characters, games or child-themed content.
* Not part of the Designed for Families program; do not opt in.

## News app

"Is your app a news app?" **No.**

## Government apps

"Does your app represent or is it affiliated with a government?" **No.**

## Financial features

Select **"My app doesn't provide any financial features."** Updraft is not a bank, wallet, loan, trading or crypto app. Protected banking and payment apps are on the person's phone and are treated as sensitive; Updraft always asks before any payment, and in a hands-free session it still asks for payments.

## Health

Select that the app has **no health features**, including no Health Connect use and no medical or fitness function. Not a COVID-19 contact-tracing or status app.

## Other App content items

| Item | Answer |
|---|---|
| Data safety | `data_safety.md` |
| Advertising ID | **No**: not used; no `AD_ID` permission in the merged manifest |
| Account deletion | Not shown while there are no accounts; with accounts, the URL of `store/site/delete-account.html` |
| Exact alarms, full-screen intents, all-files access, `QUERY_ALL_PACKAGES`, SMS and call log, VPN, photo and video permissions | **Not used.** The manifest has none of these. |
| Financial, gambling, health, government declarations | none apply |

## Foreground service types

Console: Policy and programs, App content, Foreground service permissions. One entry per type declared in the manifest. For each, Play asks what the service does, what the user sees and what happens if it does not run, and wants a video link. Use the same video host and account as for the accessibility declaration. **[OWNER]** records and uploads the videos; shot lists are at the end.

### `microphone` (`VoiceService`, permission `FOREGROUND_SERVICE_MICROPHONE`)

> Use case: speech recognition and live voice conversation. When the person taps the microphone in Updraft's own screen (the switch, the ask box or the status pill), a foreground service of type microphone starts and shows a persistent notification, "Updraft voice is on. The microphone opens only when you touch a microphone button.", with a button "Turn voice off". It lets listening continue while the person has another app in front, which is the point of controlling other apps by voice. Audio is processed in memory and never stored. Speech is recognised on the phone unless the person switched on the network recogniser or live voice. The service is not exported, has no intent filter, starts only with a one-time permit given by the person's touch, is not restarted by the system, and stops when the person presses the button in the notification or turns voice off in the app. Use case to pick in the form: background audio access for voice commands, without saving the audio. If it did not run, voice control would stop as soon as the person leaves Updraft's screen.

### `mediaProjection` (`RecordingService`, permission `FOREGROUND_SERVICE_MEDIA_PROJECTION`)

> Use case: a screen recording of up to 30 seconds that the person asks for (video only, no sound). Use case to pick in the form: recording with the MediaProjection API. Updraft first shows Android's own screen-capture consent dialog, every time. Only after the person agrees does the foreground service of type media projection start, with a notification "Updraft is recording the screen" and a Stop button. It stops by itself at the time limit. The file stays in Updraft's private storage until the person shares or deletes it, and is deleted automatically a few minutes after sharing or after ten minutes. Nothing is recorded in the background and a recording is never sent to a model. If it did not run, the person could not make a recording. (A single screenshot does not use this service: it is taken through the accessibility service, only after the person switched "Screen capture" on in Updraft and asked for it.)

## AccessibilityService declaration (Permissions declaration form)

Basis: `android/release/PROMINENT-DISCLOSURE.md`. The in-app disclosure text is in `shared/data/native-locales/en.json` (`n.disclosure.*`) and is compared with that file by `ReleaseDocsTest`.

| Question | Answer |
|---|---|
| Is the app an accessibility tool? | **No.** `isAccessibilityTool` is `false`. **[OWNER]** Whether to apply for accessibility-tool status is your decision with Google; do not change the manifest flag quietly. |
| Core functionality that needs the API | > A hands-free phone controller. The person says or types what to do ("open settings", "click 3", "scroll down", or a workflow they recorded) and Updraft performs the touch the person would have made, only in the apps the person allowed. |
| How the API is used | > Read the names, text and positions of controls on the screen of apps the person permitted, only while a task the person started is running. Tap, type and scroll in those apps when asked. Take a screenshot when asked. Watch the volume-down key so that pressing it twice stops everything. |
| Why each capability | > `canRetrieveWindowContent`: find the control the person names. `canPerformGestures`: tap and scroll. `flagInputMethodEditor`: type text the person dictated. `canTakeScreenshot`: the screenshot the person asked for. `canRequestFilterKeyEvents`: the volume-down-twice stop, switched on only while Updraft is running and off afterwards. The service requests no events when idle and never requests text-changed or notification events. |
| Is the use autonomous? | > No. Updraft only acts on a command the person gave by voice or touch, or on a saved workflow the person wrote or recorded and started, which is a static, human-defined script. In the Google Play version no path leads from a model's output to an action: the model can explain, point and draw. This is checked by tests that scan the sources and run a hostile model against the build. |
| Data accessed | > Control names, text and positions in permitted apps only. Never password fields, never a window Android marks secure, never system dialogs or Updraft's own windows. |
| Where the data goes | > Nowhere by default. To the model or voice provider the person chose, with the person's own key, only during a task the person started. Nothing to the developer. |
| Safeguards | > Dormant by default: reads nothing until the person agreed to the disclosure. Every app starts off. Confirmation by a real touch or an unspoken number before sending, paying, calling, deleting and credentials. Kill switch: volume down twice, the notification, the quick-settings tile, the spoken word "stop". Does nothing while the phone is locked or the screen is off. |
| Prominent disclosure | Shown inside the app, in normal use, before the system Accessibility screen opens, with two buttons: "Agree and continue" and "Not now". Quoted in `android/release/PROMINENT-DISCLOSURE.md`. "Not now" leaves a working app. |
| Video link | **[OWNER]** records it: shot list below |

Do not describe the app, in any form field or reply to Google, as an accessibility tool, as impossible to hack, or as one that plans or acts by itself.

## Shot list for the review video

Use a physical phone or an emulator with Play-like system UI, screen recording on, narration optional, text overlay in English. Upload as an unlisted video that Google can open.

### Video 1: AccessibilityService

1. Fresh install, first launch. The welcome screen, then the disclosure, with its whole text readable (pause on it for several seconds).
2. Tap **Not now**. Show that the app still works: Settings, the apps list. Then ask for control and show the disclosure again.
3. Tap **Agree and continue**. The system Accessibility settings screen opens. Turn Updraft on, accept Android's own prompt, return.
4. Allow one ordinary app (for example Clock). Show that "open" of an app that is still off is refused, that a banking or password app is listed as Sensitive and needs the screen lock to turn on, and that "open clock" works.
5. A core feature: "show numbers", "click 3", "scroll down". Show a confirmation pill before a send or delete, the real tap on Allow, and Stop.
6. Show the kill switch: volume down twice. Show the privacy policy page on the site or in the app.

### Video 2: foreground service `microphone`

1. Open Updraft with microphone permission granted.
2. Tap the microphone. Show the persistent notification that says the microphone is on, with its button.
3. Switch to another app, tap the microphone on Updraft's status pill, say "scroll down", show it work.
4. Pull down the notification and tap "Turn voice off". The notification disappears.

### Video 3: foreground service `mediaProjection`

1. In Updraft, tap Record. Show Android's screen-capture consent dialog.
2. Tap Start. Show the notification "Updraft is recording the screen" with Stop.
3. Tap Stop (or wait for 30 seconds). Show the ready screen with Share and Delete.

### Screenshots for the listing

Rules read on the Play Console Help page "Add preview assets" on 2026-12-23: 2 to 8 phone screenshots; JPEG or 24-bit PNG without alpha; each side 320 to 3,840 px; 9:16 for portrait; to be eligible for promotion an app needs at least four at 1080 px or more. Tablet sets (7-inch and 10-inch) are optional, and when given need at least 4 each, 9:16, each side 1,080 to 7,680 px. A heading over a screenshot should take less than 20% of the picture, with no ranking, price or "download now" wording. Screenshots must show the real app.

The files in `en-US/` meet these numbers (phone 1080 x 2160, 7-inch 1080 x 1920, 10-inch 1440 x 2560, RGB without alpha). `../README.md` says how they were made, which one is staged (05, the question over a screen), and what a capture from a real phone would improve. **[OWNER]** looks at each file before upload. Add alt text for each picture in the Console (140 characters at most, not starting with "image of").

## Release

| Field | Answer |
|---|---|
| Release name | `0.1.0` |
| Release notes (500) | First release. Voice control of the apps you allow, numbered labels, workflows, hands-free sessions, a stop in one move, and a safety self-test that runs on your phone after every update. |
| App bundle | **[OWNER]** uploads the signed `.aab` (`android/release/SIGNING.md`; Play app signing is the recommended setup). Only the `play` flavor goes to Play. |
| Countries | **[OWNER]** |

## Things only the owner can decide, in one list

Price; contact email, website and privacy URLs; the developer name for the site; whether the store icon or the launcher icon is the one to keep; target age range; whether to add a test key for reviewers; whether to apply for accessibility-tool status; in `data_safety.md`, whether the three data types are declared as shared and what to answer for encryption in transit while the local-network server option exists; whether the app or the listing changes to settle the blocker at the top of this file; the three videos and the screenshots; the countries; the 30-day promise on the deletion page; and a native-speaker review of the 13 translated listings.
