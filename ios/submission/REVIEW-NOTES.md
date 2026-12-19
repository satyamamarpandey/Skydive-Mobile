# App Review notes (paste into App Store Connect > App Review Information)

Status: drafted from the code as of phase I9. **(owner)** items need your decision or your Apple account; everything else is ready to paste.
The video must be recorded on a real iPhone **(owner)**, see "Video".

## Notes text

> **What Updraft Guide does.** It explains, by voice and in words, what to tap next on the iPhone's own screen. The person says what they want to do ("turn on Personal Hotspot"), starts a screen broadcast from the system's broadcast picker, switches to the other app, and Updraft tells them where to look ("the Personal Hotspot row, near the top"). It never taps, types, scrolls or opens anything in another app: this version contains no code that can. It also explains a screenshot (picked, pasted, shared from the share sheet, or from a Shortcut).
>
> **How to try it without any key or account.** There is no sign-in. Open the app, finish the onboarding screens (the provider is already "Demo"), then:
> 1. Tab *Explain a screenshot*, tap *Choose a screenshot*, pick any picture, tap *Explain*. The demo provider answers offline with two numbered marks drawn on the picture.
> 2. Tab *Guide session*, type a goal, tap *Start*. Read the consent screen, tap *I understand, start*. Tap the system broadcast button that appears, choose *Updraft Broadcast*, tap *Start Broadcast*, switch to any app, then come back: the Live Activity shows the step and Next / Repeat / Stop. With the demo provider nothing leaves the device.
> 3. To see a real provider, Settings > AI provider > any hosted provider, paste your own API key; the app asks which host it may contact before the first request.
>
> **Screen broadcast (Guidelines 2.5.1, 5.1).** ReplayKit is used only so the person can show Updraft their own screen. Every session starts with a consent sheet that says plainly that a broadcast shows everything on the screen, including notifications and other people's messages, and recommends a Focus mode. The system's countdown and red status-bar indicator are always visible; the app never hides them. The broadcast extension keeps at most three small pictures in the app's shared container (excluded from backups), deletes them when the broadcast ends and at every app start, and holds nothing else. If iOS ends the extension without warning, the app notices within ten seconds (the extension stops refreshing a small "alive" time), sends nothing more, and deletes what was left. A picture is sent to the model provider only during a session the person started, only after they allowed that provider's host by name, at most 60 pictures and 10 minutes per session, and (default) only when they ask ("next") or tap Next.
>
> **Data (5.1.1, 5.1.2).** There is no Updraft server and no analytics. Pictures and the typed or spoken question go only to the provider the person chose, with the person's own API key, which stays in the iOS Keychain on that iPhone (`ThisDeviceOnly`, never synced, never in a backup). The developer receives nothing. Speech is turned into text on the iPhone where the language allows; otherwise voice input is offered only after a disclosure that iOS may send audio to Apple, and typing always works.
>
> **Background audio (2.5.4).** `UIBackgroundModes: audio` is used only while a guide session is running, to keep listening for the person's voice and to speak the guidance while another app is in front. The audio session is deactivated when the session ends.
>
> **Bring-your-own key (3.1).** No purchase unlocks anything; there are no in-app purchases. The demo provider works with no key, so every screen can be tested.
>
> **Local servers.** Two optional providers talk to a server running on the same iPhone over `http://localhost` (for example an on-device model server). App Transport Security is therefore relaxed only with `NSAllowsLocalNetworking`; there is no `NSAllowsArbitraryLoads` and no exception domain. Hosted providers are HTTPS only. A local server is allowed by address and port on the same consent sheet as any host, and the sheet says that whichever app listens there receives the pictures.
>
> **Live Activity, Control Center, Shortcuts, share sheet.** The Live Activity shows the current step with Next, Repeat and Stop. A Control Center control starts the guide (opens the app) and stops it. Shortcuts actions: Ask Updraft, Start guide, Stop guide, Explain screenshot (one screenshot in, text out, no broadcast). The share extension "Explain with Updraft" shows its answer inside the sheet. None of these changes settings, keys, the provider or consent, and none sends anything to a provider host the person has not allowed. What the guide speaks, shows on the Lock Screen or returns to a Shortcut never contains a web address unless the person named that address in their own question: an address the model read off the screen is replaced by the words "a web address".
>
> **Picture in Picture.** An optional floating "pointer window" exists behind a setting that is **off by default** (Settings > Pointer window). If it is on, a button in the guide screen starts it; it never starts by itself. (owner: if you submit with this setting removed from the build, delete this paragraph.)
>
> **Sign in / demo account:** not needed. **Contact:** (owner) name, phone, email.

## Video (owner)

App Review is helped by a 60 to 90 second screen recording **made on a real iPhone**, because the broadcast cannot run in the Simulator. Script:

1. Open the app, show onboarding, show Settings with the provider on Demo.
2. Explain tab: pick a screenshot, Explain, show the marks.
3. Guide tab: type "turn on hotspot", Start, show the consent text on screen for three seconds, tap *I understand, start*.
4. System broadcast picker: choose Updraft Broadcast, Start Broadcast, show the countdown and the red status-bar indicator.
5. Switch to Settings, say "what now"; show the Live Activity on the Lock Screen and Dynamic Island, the spoken answer (screen recording captures audio if the microphone icon is on), tap Next.
6. Stop from the Live Activity; show the red indicator disappear.
7. Settings: show *Allowed hosts* and *Forget all keys and allowed hosts*.

## Review risks and where each is answered (docs/NATIVE-APPS-SPEC.md 8.6)

| Risk | Guideline | Answer in the product | Where to look |
|---|---|---|---|
| ReplayKit used to analyse the screen rather than stream it | 2.5.1, 2.5.14, 5.1 | per-session consent naming everything visible; purpose text; system indicator always on; frames deleted at the end and at app start | `CONSENT-COPY.md` section 4; `Broadcast/SampleHandler.swift`; `FrameStore` tests |
| Personal data to a third-party AI service | 5.1.1, 5.1.2 | named host, consent before the first byte, the person's own key, nothing to the developer | `CONSENT-COPY.md` section 3; `PRIVACY-LABELS.md` |
| Background audio | 2.5.4 | only while a session runs | `Config/App.Info.plist`, `AudioSessionController.swift` |
| Bring-your-own key | 3.1 | no purchase unlocks anything | none needed |
| Minimum functionality | 4.2 | screenshot explanation, live guide, Shortcuts, share sheet, saved answers, Live Activity | this page |
| Picture in Picture as a pointer | 2.5, HIG | behind a setting, off by default, started by a tap | `Pip.swift`, `PipPointerController.swift` |
| Plain HTTP to localhost | ATS | `NSAllowsLocalNetworking` only, for two providers that are a server on the same iPhone | `Config/App.Info.plist` |
| Sensitive data in a broadcast | 5.1.1 | the guide cannot act, so the worst case is that a picture of a sensitive screen goes to the provider the person chose and allowed; Focus mode advice; Stop in four places | `CONSENT-COPY.md` section 4 |

## If App Review says no (owner)

- To the broadcast: offer a build with the broadcast target removed, keeping *Explain a screenshot*, the share sheet and the Shortcuts action (these need no broadcast and already work alone). It is a project change (`project.yml`: drop `UpdraftBroadcast`), not a rewrite.
- To Picture in Picture: remove the toggle in `SettingsView.swift`; the setting then stays off forever.
- To `NSAllowsLocalNetworking`: remove the key and the `ollama` / `custom` providers from `Providers.offered`; hosted providers are unaffected.
