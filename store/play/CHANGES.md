# Sentences that become false once optional accounts ship

**Applied (phase AC9, 2026-12-23):** sections 1, 2 (the Android rows), 4 are done: all 14 `full_description.txt`, the in-app disclosure (`DISCLOSURE_VERSION` 3; the account sentence is `n.disclosure.neverAccounts`, shown only in builds with accounts, while `n.disclosure.never` stays for builds without), `a11y_description`, `android/README.md`, `android/release/*`, `data_safety.md` and `CONSOLE-ANSWERS.md`. Still open: the `docs/NATIVE-APPS-SPEC.md` row of section 2, and the native-speaker review of the 13 translated bullets. The other locales do not yet mention the new features of this version; `en-US` does. The text below is kept as the record of what had to change.

Scope: the texts in this folder describe the `play` flavor as built at commit `f42a9ba`, which has **no accounts**. When a build with accounts configured (`config/accounts.json`, `docs/ACCOUNTS-SPEC.md`) is released, the sentences below stop being true and must be replaced everywhere they appear, in the same release. This follows `docs/ACCOUNTS-SPEC.md` 12.9: "Nothing is collected by the developer" and "Updraft has no server" become false for those builds.

Translations in every folder except `en-US` are **drafts** written without a native-speaker review. Have each one read by a native speaker (Play listings are public) before publishing, and redo the replaced sentence in each language when accounts ship. Words the app itself shows in English or marks beta are described as such in the texts. Languages are Play locale codes: `ar`, `bn-BD`, `de-DE`, `es-419`, `fr-FR`, `hi-IN`, `id`, `ja-JP`, `pt-BR`, `ru-RU`, `tr-TR`, `ur`, `zh-CN`. The app also has a `zh-Hans` catalog (Simplified Chinese); `zh-CN` is the matching Play code. Traditional Chinese is not a separate catalog in the app, so no `zh-TW` listing is made.

## 1. Listing text (every `full_description.txt`)

First bullet under "Your data stays yours" (or its translation):

> No account, no advertising, no analytics, no crash reporting. The developer receives nothing.

Replace with:

> No advertising, no analytics, no crash reporting. An account is optional: Updraft works without one. If you create one, your email address and a sign-in identifier are kept by Google Firebase Authentication, and nothing else about you or your phone is sent to the developer.

Third bullet of the same list ("send screen text to the provider you chose...") stays true. The heading stays true.

`short_description.txt` and `title.txt` contain no such sentence.

## 2. Texts inside the app and its release folder

| Where | False sentence | Replacement |
|---|---|---|
| `shared/data/native-locales/en.json` `n.disclosure.never` and `android/release/PROMINENT-DISCLOSURE.md` | "Nothing is collected by the developer." | "Your phone's content is never collected by the developer. If you create an optional account, only its email address and sign-in details are kept by Google Firebase Authentication." Raises `DISCLOSURE_VERSION`, so every person sees the disclosure again; `ReleaseDocsTest` ties the two files together. |
| `android/app/src/main/res/values/strings.xml` `a11y_description` | "Nothing is collected by the developer." | "Your screen, speech and keys are never collected by the developer." |
| `android/README.md` "Privacy in one paragraph" | "No account, ... The developer receives nothing." | The 12.9 paragraph, adapted. |
| `android/release/PLAY-LISTING.md`, `android/release/DATA-SAFETY.md` header | "no account", "The developer runs no server and receives nothing" | As in section 1 and in `data_safety.md` B. |
| `docs/NATIVE-APPS-SPEC.md` 7.5 | "Updraft has no server ... Nothing is collected by the developer." | 12.9 paragraph. |

## 3. This site (`store/site/`)

`privacy.html` and `delete-account.html` are written to be true in both cases (they tell the reader how to tell whether their copy has accounts: an Account item under Settings). They need **no wording change** when accounts ship. What does change when accounts ship:

* `index.html` "Your data" paragraph says the developer runs no server that receives your phone's data. Still true (Firebase is Google's service), but add "unless you create an optional account" if the owner prefers a stricter reading.
* Host the site first and give Play the real URLs.

## 4. Store forms

`data_safety.md` section B replaces section A. `CONSOLE-ANSWERS.md` "App access" gains the account-deletion URL and a note that sign-in is optional.

## 5. Corrections made on 2026-12-23, in every locale

These sentences were wrong or incomplete for the `play` build and were replaced in all 14 `full_description.txt` files. The non-English versions are drafts like the rest.

* "Banking, payment, password and system apps are protected." Not exact: such apps and the Settings app are *sensitive* (off until turned on with the screen lock, then a question before every action); only the system's permission, install and credential dialogs can never be used. Now says so.
* The model bullet named only screen text. It now also says that a picture of the screen can be sent when that switch is on, and that live voice streams microphone audio to the provider.
* "Keys are sealed by the phone's hardware-backed storage." Now: a saved key is sealed with the Android Keystore, hardware-backed where the phone has it.
* "Android asks you every time" was said of screenshots too. Android asks before every *recording*; a screenshot needs the "Screen capture" switch in Updraft instead.
* English only: the hands-free sentence now also names attaching and sensitive apps, as the app's own text does. The other locales still list sending, calling and deleting only; add it when they are reviewed.
* Section headings are no longer in capitals.

## 6. Placeholders to replace before hosting

`{{CONTACT_EMAIL}}`, `{{EFFECTIVE_DATE}}` (privacy.html and delete-account.html), and `{{DEVELOPER_NAME}}` (all three pages; Play wants the deletion page to name the app and the developer, and the name must match the Play developer account). The last one is a third placeholder added because the policy and deletion page need a publisher name; no name is written into any file.
