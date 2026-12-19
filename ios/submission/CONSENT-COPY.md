# Consent and purpose copy (iOS guide)

Every sentence the guide app shows or the system shows on its behalf before anything leaves the iPhone, in English, exactly as the app has it.
`SubmissionPackTests` (in `ios/Packages/GuideCore`, runs on Linux and on the Mac) fails when this file and the app disagree, so edit the app strings in
`Shell/NativeStrings.swift` or `Config/App.Info.plist` first and then regenerate this page by hand from them. The 13 other languages show these `ios.*` sentences in English until a native speaker has reviewed translations (`ios/VERIFY-ON-MAC.md`, item 14). The two system permission prompts below show the English purpose strings, because the project has no `InfoPlist.strings` localisation yet; say so in the review notes.

Placeholders: `{host}` is the provider's host name (for example `api.openai.com`), `{provider}` its display name.

## 1. System permission prompts (purpose strings in `Config/App.Info.plist`)

| Key | When iOS shows it | Text |
|---|---|---|
| `NSMicrophoneUsageDescription` | the first time voice is started in a session | Updraft listens to your question while a guide session is running, so you can ask by voice. Audio is turned into text on your iPhone where your language allows it and is never saved. |
| `NSSpeechRecognitionUsageDescription` | the first time voice is started in a session | Updraft turns your spoken question into text. It uses on-device recognition where your language supports it; otherwise it asks you first. |

No camera, photo-library, location, contacts, Bluetooth, local-network or tracking permission is requested. The photo picker (`PhotosPicker`) runs out of process and needs no permission.
The broadcast is started by the person from the system's own picker; iOS shows its own countdown and the red status-bar indicator, and Updraft cannot change either.

## 2. Welcome and privacy (first launch)

**`ios.onboarding.welcome.title`**

> Updraft Guide

**`ios.onboarding.welcome.body`**

> Ask how to do something on your iPhone. Updraft looks at your screen while you broadcast it and tells you, by voice and in words, what to tap next. It never taps, types or opens anything for you.

**`ios.onboarding.privacy.title`**

> What leaves your iPhone

**`ios.onboarding.privacy.body`**

> Screen pictures go to the AI provider you choose, only during a session you start, and are deleted when it ends. Nothing is sent to the developer of Updraft. There is no analytics.


## 3. Before the first picture or question goes to a provider (per host)

Shown by the app on the first use of each host (guide session, Explain tab and the share extension). The sheet also shows the line below (`egress.remote`), which names the host again and says where the key is kept. Consent is stored per host, version 1; raising `ConsentLedger.currentVersion` asks everyone again. Settings lists every allowed host and revokes any of them.

**`ios.consent.title`**

> Send to {host}?

**`ios.consent.body`**

> Updraft will send your question and screen pictures to {host}. A broadcast shows everything on your screen, including notifications and other people's messages. Turn on a Focus mode first if that matters.

**`ios.consent.bodyLocalServer`** (used in place of `ios.consent.body` when the provider is a server on this iPhone: `{host}` is then `localhost` or `127.0.0.1` with its port, and consent is asked again when the port changes)

> Updraft will send your question and screen pictures to {host}, a server on this iPhone. Whichever app is listening at that address receives them, so use this only with a server app you trust and keep it running. A broadcast shows everything on your screen, including notifications and other people's messages.

**`ios.consent.allow`**

> Allow {host}

**`ios.consent.decline`**

> Not now


## 3a. The disclosure line under the host consent

**`egress.remote`**

> Your request and any screenshot or screen picture you share go to {host}. Your key is kept in the iOS Keychain on this iPhone and sent only to {host}.


## 4. Before every broadcast session (shown every time)

`body` is used when the provider is a host on the internet or a server on this iPhone (which is named by address and port: another app receives the pictures); `bodyLocal` only for the demo, which sends nothing. The system broadcast picker appears only after the person has tapped the start button of this sheet, and a session sends nothing until the broadcast is also running.

**`ios.consent.broadcast.title`**

> Start this session?

**`ios.consent.broadcast.body`**

> While the broadcast runs, everything on your screen can be sent to {host}: notifications, messages from other people, passwords you type. A Focus mode helps. You can stop at any time from the red status bar, Control Center, or this app.

**`ios.consent.broadcast.bodyLocal`**

> While the broadcast runs, Updraft can see everything on your screen: notifications, messages from other people, passwords you type. With this provider nothing leaves your iPhone. A Focus mode helps. You can stop at any time from the red status bar, Control Center, or this app.

**`ios.consent.broadcast.start`**

> I understand, start

**`ios.session.focusTip`**

> Tip: turn on a Focus mode so notifications do not appear in the pictures.


## 5. Speech recognition that may leave the iPhone

Shown only for a language the iPhone cannot recognise on the device. Declining leaves typing.

**`ios.speech.disclosure.title`**

> Use Apple's speech service?

**`ios.speech.disclosure.body`**

> Your language cannot be recognised on this iPhone alone. If you allow it, iOS sends the audio of what you say to Apple to turn it into text. Updraft does not receive the audio. You can type instead.

**`ios.speech.allow`**

> Allow for voice input

**`ios.speech.decline`**

> Type instead

**`voicenotice.body`**

> Where your language allows it, your iPhone turns speech into text on the device. Otherwise iOS may send the audio to Apple's speech service, and Updraft asks you first. Updraft does not receive the audio.


## 6. Keys

**`settings.rememberOn`**

> Saved in the iOS Keychain on this iPhone only. It is never synced, never backed up to iCloud and never sent anywhere except to your provider.


## 7. Optional pointer window (Picture in Picture), off by default

**`ios.settings.pip`**

> Pointer window (Picture in Picture)

**`ios.settings.pip.note`**

> Shows the marked picture in a small floating window while a session runs, so you can see where to look without leaving the other app. Off by default.


## 8. Shortcuts, Siri, Control Center and the share sheet: what they say when consent is missing

None of these sends anything without the host being allowed first; the intents queue the consent sheet for the next time the app is in front. The share extension shows the same host consent sheet as the app, and allows exactly the host it names.

**`ios.intent.needsOnboarding`**

> Open Updraft once to set it up, then try again.

**`ios.intent.needsConsent`**

> Open Updraft and allow {host} first. Nothing was sent.

**`ios.share.needsOnboarding`**

> Open Updraft once to set it up, then share the picture again.

**`ios.share.noteConsent`**

> Nothing is sent until you allow this host.


---

## Controller (the separate app `UpdraftController`, phase I14)

Written but not finished: completion waits for the owner's 9.7 hardware go/no-go. None of this belongs to the guide app, whose purpose strings are above. The controller is a different app with its own bundle id, App Group and Keychain group; only it has a Bluetooth purpose string, the `bluetooth-central` background mode and the private Keychain group that holds the board's pairing secret.

**`NSBluetoothAlwaysUsageDescription`** (controller app only)

> Updraft uses Bluetooth to talk to your Updraft board, the small device that plugs into or pairs with your iPhone and acts as its keyboard and pointer. It connects only to that board, and only while you use the controller.

**Disclosure the person accepts before the first run (Setup screen)**

> Updraft Controller drives your iPhone through the Updraft board, a keyboard and pointer, and reads the screen with the broadcast. It asks before every action. It never acts on a passcode, password, payment or Settings screen. You can stop it at any time: the Stop button, the board's button, the Lock Screen, Control Center, or by saying stop.

**Pay and sign-in option (off by default)**

> When on, a payment or sign-in step is allowed only by pressing the button on the board. The app's number and touch never allow it.
