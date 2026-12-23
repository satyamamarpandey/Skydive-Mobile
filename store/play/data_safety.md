# Play Console: Data safety form, answer by answer

Basis: the code and the manifest at this commit (version `0.1.0`, `play` flavor), and Google's public help page for the form as read on 2026-12-23. The wording and order of the Play form can change; the owner checks each question against the live form. Nothing here was submitted to Google. Items marked **[OWNER]** can only be decided by the owner.

**The build about to go to Play has optional accounts (email and Google), so submit section B** (`docs/ACCOUNTS-SPEC.md` 12.9), which is section A plus the changes listed there. Section A alone is only true for a build with no `config/accounts.json`. Check that the file was in place when you built the bundle.

## What "collected" means on this form, and why A is answered Yes

Read on Google's Play Console Help page "Provide information for Google Play's Data safety section" on 2026-12-23:

* "Collect" means transmitting data from the app off the user's device, whether it goes to the developer or to a third party. Data sent by the app to a model or voice provider is therefore **collected** in Play's sense, although the developer never receives it.
* Data handled only on the device is not collected.
* "Ephemeral" processing (data held only in memory and kept no longer than the request needs) must still be declared.
* A transfer to a third party that follows a specific action the user started, or a prominent in-app disclosure and consent, does not count as "shared". Updraft has both (the person picks the provider, types the key and agrees to a consent sheet that names the host). The narrow exemption Google gives for uploads to the user's own storage account does not clearly fit a model provider.

So the earlier reading in `android/release/DATA-SAFETY.md` ("collected: no") does not match Google's definition and must not be used. `android/release/DATA-SAFETY.md` should be corrected in the same sense; it was not changed here because this work is limited to the `store/` folder.

## A. Base answers (complete only for a build with no accounts)

### A.1 Data collection and security

| # | Question | Answer |
|---|---|---|
| 1 | Does your app collect or share any of the required user data types? | **Yes** |
| 2 | Is all of the user data collected by your app encrypted in transit? | **Yes** for every provider on the internet (HTTPS only; cleartext is off in the manifest). **[OWNER]** The app also lets a person type the address of a model server on their own private network, and that traffic is not encrypted (the app warns about it). If you want the answer to be Yes without a footnote, remove that option from the Play build; otherwise answer **No** or keep Yes knowing this exception, which the privacy policy states. |
| 3 | Which of the following methods of account creation does your app support? | **None** (no account) |
| 4 | Do you provide a way for users to request that their data be deleted? | **Yes**, with the URL of `delete-account.html` once hosted **[OWNER]**. The developer holds nothing; the page says how to remove what is on the phone and that data sent to a provider must be deleted at that provider. |

### A.2 Data types

For each type below: *Collected* = **yes**; *Required or optional* = **optional** (the app works with none of it); *Purpose* = **App functionality** only.

*Shared*: **[OWNER]** Google's user-initiated exception fits (see above), so "not shared" is defensible; declaring **shared = yes** is the cautious choice and is never a violation. Pick one and use it for all three rows.

*Processed ephemerally*: answer **No**. The app itself keeps this data only in memory, but the provider the person chose receives it and may keep it, and the developer cannot promise otherwise.

| Play category and type | What it is in Updraft | When it leaves the phone |
|---|---|---|
| App activity: **Other user-generated content** | The request the person typed or said, and the names and text of on-screen controls of permitted apps ("screen content"; Play has no closer type) | Only during a task the person started that uses a model: Guide, dry run, explain, live voice |
| Audio: **Voice or sound recordings** | Microphone audio | Only in live voice (the app streams it to the live voice provider). With the network recogniser switched on, the phone's own speech service, not the app, may send audio to its provider |
| Photos and videos: **Photos** | A picture of the screen | Only for a task the person started, only while "Allow pictures of the screen to go to the model" is on, never for sensitive apps or a screen with a password field |

**[OWNER]** Screen content can show anything a permitted app shows: messages, names, addresses. Updraft does not read these on purpose and never asks for the permissions that give direct access, but if you want the most cautious form, also tick *Messages: Other in-app messages* and *Personal info: Other info* with the same answers. This is a judgement call; over-declaring is safe.

Not collected, leave unticked: Location, Financial info, Health and fitness, Contacts, Calendar, Files and docs, Web browsing, App info and performance (crash logs, diagnostics, performance), Device or other IDs, and the other Personal info types. Sensitive apps, credential screens and password fields are never read for a model.

### A.3 Security practices, last section

| Question | Answer |
|---|---|
| Committed to follow the Play Families policy | **No** (not directed at children) |
| Independent security review | **No**. None has been done. `docs/PENTEST-SCOPE.md` is the scope for one. Do not tick it until a report exists. |

### A.4 Privacy policy URL (Store settings / App content)

`https://<site host>/privacy.html` **[OWNER]** after hosting `store/site/` and replacing the placeholders.

## B. This release: optional accounts (Firebase Authentication)

Everything in A stays as it is, except the rows below, which replace A's. Changes, from `docs/ACCOUNTS-SPEC.md` 12.9.

### B.1 Data collection and security

| # | Question | Answer |
|---|---|---|
| 1 | Does your app collect or share any of the required user data types? | **Yes** |
| 2 | Is all of the user data collected by your app encrypted in transit? | **Yes** (Identity Toolkit and Secure Token over TLS; provider requests as in A) |
| 3 | Which methods of account creation does your app support? | **Username and password** and **OAuth** (Google). Not "other". Leave "Username and password" ticked only while email sign-up is offered. |
| 4 | Do you provide a way for users to request that their data be deleted? | **Yes**. In-app: Settings, Account, Delete account. Web link: `https://updraft-app-741697.web.app/delete-account` (public). Play wants the link to name the app and the developer and to say what is deleted and what is kept: `store/site/delete-account.html` does; **[OWNER]** open the public page and check that its developer name, contact address and date are filled in. |
| 5 | Can users request deletion of some data without deleting the account? | **No** (there is no partial data; the record is deleted whole) |

### B.2 Data types

| Play category and type | Collected | Shared | Ephemeral | Required or optional | Purpose |
|---|---|---|---|---|---|
| Personal info: **Email address** | Yes | **No** (Google Firebase acts as the developer's service provider, which Play does not count as sharing) | **No** (stored until deleted) | **Optional** while the owner build flag `requireSignIn` is false; **Required** if it is true **[OWNER]** | **Account management** |
| Personal info: **User IDs** (the random account identifier) | Yes | No | No | same as email | Account management |
| Personal info: **Name** | Yes. Google supplies it to Firebase on Android even though Updraft asks Firebase to discard it and never shows it, so the form says collected | No | No | same as email | Account management |

Plus the rows of A.2.

Things the owner decides **[OWNER]**:

* Google also processes the IP address when the app talks to Firebase, and the sign-in times are stored. The spec declares only the three types above. If Play's help text for "Device or other IDs" or "App activity" includes these, tick them too; the privacy policy already says both.
* Whether the build sets `requireSignIn`. The spec recommends false (optional), which also keeps the app usable for a reviewer without credentials.
* Whether the service provider reading of "not shared" is accepted for Firebase. If Play disagrees, change Shared to Yes with purpose Account management.

## What the Console also asks that is not on this form

* **Advertising ID declaration** (App content): the app does not use it. The merged manifest has no `AD_ID` permission, and `ManifestSurfaceTest` fails the build if one appears. Answer **No**.
* **Account deletion** (App content, for apps with accounts): `https://updraft-app-741697.web.app/delete-account`, the same URL as B.1 item 4.

## Permissions in the manifest, for the reviewer's questions

Same table as `android/release/DATA-SAFETY.md`, with one correction to keep consistent: `VIBRATE` is declared but the current code never calls it. If Play asks, drop the permission and its line in `ManifestSurfaceTest` in the next build.
