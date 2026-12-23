# App Privacy answers, privacy manifest and export compliance (iOS guide)

**(owner)** You answer these in App Store Connect; this page is what to answer and why, checked against the code of phase I9. Where the answer is a judgement,
it says so. The product statement behind it (docs/NATIVE-APPS-SPEC.md 7.5): *Updraft has no server. It sends data only to the model provider you chose, with your key, and only during a task you started. Nothing is collected by the developer.*

## App Privacy ("nutrition label")

| Question | Answer | Why |
|---|---|---|
| Do you or your third-party partners collect data from this app? | **Owner decision U1, recommended: No (Data Not Collected)** | The developer runs no server and receives nothing. Pictures and questions go straight from the iPhone to the provider the person chose, with their own key. There is no analytics, advertising or other SDK. |
| Fallback if App Review disagrees | Declare **User Content > Other User Content** (screen pictures and typed or spoken questions) and **Photos or Videos**: purpose *App Functionality*, **not linked to the person**, **not used for tracking** | Apple's definition of collection includes data sent to a third party; the provider is chosen and keyed by the person, so "Not Collected" is defensible, but the fallback is safe to declare. If you pick it, add the same types to `NSPrivacyCollectedDataTypes` in `Shared/PrivacyInfo.xcprivacy` and update check 4 of `scripts/native/ios-validate.mjs` and the I9 test in `SourceRulesTests.swift`, which pin the manifest to "empty". |
| Is any data used to track you? | **No** | `NSPrivacyTracking` is false; there are no tracking domains. |
| Audio | not collected | speech is recognised on the iPhone where the language allows it; otherwise iOS may send audio to Apple, only after the person agrees (Apple's service, not Updraft's) |
| Identifiers, location, contacts, purchases, health, browsing history | not collected | not accessed |
| Diagnostics | not collected | no crash or analytics SDK (Apple's own crash reports reach you only if the person shares them) |

## Privacy manifest (`ios/Shared/PrivacyInfo.xcprivacy`, built into all four bundles)

| Entry | Value | Reason |
|---|---|---|
| `NSPrivacyTracking` | false | no tracking |
| `NSPrivacyTrackingDomains` | empty | none |
| `NSPrivacyCollectedDataTypes` | empty | matches answer U1; see the fallback above |
| `NSPrivacyAccessedAPICategoryUserDefaults` | `1C8F.1` | settings, consent records, saved answers and two small hand-over records are kept in the **App Group's** defaults suite so the app, the share extension and the widgets agree. Nothing uses the standard defaults (a test checks) |
| File timestamp, system boot time, disk space, active keyboards | not declared | the code does not use them (a test searches the sources for each API); the frame store counts frames by sequence number and `SystemSessionClock` uses wall-clock time |

Third-party SDKs: none, so there is no SDK manifest or signature to collect.

## Export compliance

`ITSAppUsesNonExemptEncryption` is `false` in `Config/App.Info.plist`: the app uses only the operating system's HTTPS and the Keychain, no encryption of its own. Answer the App Store Connect export question with "uses standard encryption provided by the operating system only" and **(owner)** confirm it matches your jurisdiction's rules.

## Other forms **(owner)**

- **Age rating:** answer the questionnaire truthfully. The app shows text written by an AI model chosen by the person and has no web view or user-to-user content; decide the rating with that in mind.
- **Accounts:** none, so no Sign in with Apple and no account-deletion requirement. This page describes a build without accounts. In a build with
  `config/accounts.json` (docs/ACCOUNTS-SPEC.md 12.9) accounts are optional, Sign in with Apple is offered next to Google, deletion is at Settings,
  Account, and App Privacy must declare Email Address, User ID and Name (App Functionality, linked to the person, not used for tracking);
  `scripts/native/ios-accounts.mjs` generates the matching privacy manifest.
- **In-app purchases / subscriptions:** none.
- **Category:** Utilities (alternative: Productivity).
- **Privacy policy URL and support URL:** required; you host them. Draft policy paragraph (adapt, do not publish unreviewed):

> Updraft Guide has no server and no account. It does not collect, store or share your data. When you start a guide session or ask about a screenshot, Updraft sends your question and pictures of your screen or screenshot to the AI provider you chose, using your own API key, and only after you allowed that provider by name. If you choose a model server that runs on your iPhone instead, the pictures go to the app that is listening at the local address you allowed. That provider's own privacy policy applies to what it receives. Your API key stays in the iOS Keychain on your iPhone and is sent only to your provider. While a screen broadcast is running, up to three recent pictures of the screen are kept on your iPhone, outside any backup; they are deleted when the broadcast or the session ends. Updraft recognises your voice on your iPhone where your language allows it; otherwise, only if you agree, iOS may send the audio to Apple. You can stop a session at any time and remove every key and allowed provider in Settings.
