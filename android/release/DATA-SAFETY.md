# Play Console: Data safety answers (both flavors)

Basis: the code and the manifest of this repository at the version in `app/build.gradle.kts`. No analytics, no crash reporting, no advertising id
(`LoggingBanTest` and `ManifestSurfaceTest` fail on an SDK, a permission or a dependency that would change this). The developer runs no server of its own.

**The release that goes to Google Play is built with accounts configured** (`config/accounts.json`, `docs/ACCOUNTS-SPEC.md`): sign-in with email or
Google is optional, and the account record is kept by Google Firebase Authentication in the developer's project. The network traffic is then: the model
provider the person chose, with the person's own key, during a task they started (and, if they switch it on, the network speech recogniser and the
realtime voice provider they chose); and, only if the person uses the account screens or is signed in, Identity Toolkit and Secure Token (signed in:
about one check a day). A build with no configuration has no account code path and sends nothing to the developer. The exact Play form answers are in
`store/play/data_safety.md`.

## Form answers

| Question | Answer | Reason |
|---|---|---|
| Does the app collect or share any of the required user data types? | **Yes.** | Play counts data sent to a chosen model or voice provider as collected, and the account data below. |
| Account data, build with accounts (the Play release) | **Collected by the developer: yes**, only if the person creates an account: email address, user ID, name (purpose: account management; optional). Not shared (Firebase is the developer's service provider). | Email and password or Google sign-in. Google may supply a name and picture, which Updraft asks Firebase to discard. No phone content goes into the account. |
| Account data, build without accounts | **Collected by the developer: no.** | There is no account code path. |
| Account creation methods | Username and password, OAuth (Google) | None in a build without accounts. |
| Is all of the user data encrypted in transit? | Yes | Every provider request is HTTPS (a private-address server on the person's own network is the one disclosed exception, and the person types its address and consents). |
| Do you provide a way for users to request that their data be deleted? | **Yes** with accounts: Settings, Account, Delete account, or https://updraft-app-741697.web.app/delete-account. On the phone: Revoke all, "Withdraw consent" for a provider, removing a saved key, and uninstall remove what the app holds. | |
| Independent security review | No | Not done. `docs/PENTEST-SCOPE.md` has the scope for one. |

## Data types the app handles on the phone and may send to the provider the person chose

Play lets data that is transferred to a third party **at the user's direction** (the user picks the provider and types the key) be described as
user-initiated; the owner must confirm this reading with Play before submission. If Play instead wants it declared as "shared", declare these:

| Data type | Handled | Sent to the chosen provider | Purpose | Optional |
|---|---|---|---|---|
| App activity: other actions / screen content (text and names of controls of permitted apps) | Yes | Yes, in `full` model-planned runs, in Guide and in realtime voice | App functionality | Yes (only while the person runs a task) |
| Audio: voice or sound recordings | Yes, in memory only, never stored | Only if the person chose the network recogniser or realtime voice | App functionality | Yes |
| Photos and videos: screenshots and screen recordings | Yes: frames in memory; a screenshot or recording only in the private cache until the person shares or deletes it | A frame goes to the model only for a run the person started and only when the capture switch is on | App functionality | Yes |
| Personal info: email address, user ID, name (account builds only) | Yes, if an account is made | Not to a model provider; to Google Firebase Authentication | Account management | Yes (optional sign-in) |
| Other personal info, financial info, health, location, contacts, messages (SMS), call log, files, calendar | Not accessed by the app. Content that a permitted app shows on screen can appear in screen content; sensitive apps, credential screens and password fields are never read for the model | | | |
| Device or other IDs | No | | | |

## Permissions in the merged manifest and why

| Permission or service | Why |
|---|---|
| `INTERNET` | Requests to the chosen provider and, in a build with accounts, to the sign-in service. |
| `com.android.alarm.permission.SET_ALARM` | A normal permission: hands an alarm or timer the person said to the clock app. |
| `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE` | Speech recognition and realtime voice, started only by the person's touch; audio is not stored. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | The microphone service and the screen recording the person asks for (system consent every time). |
| `POST_NOTIFICATIONS` | The persistent "active" notification and its Stop action. |
| `USE_BIOMETRIC` | The device credential before a hands-free session. |
| `VIBRATE` | Listed by spec 3.3 for a haptic cue on a confirmation; the current code does not call it. The owner may drop it (and its test line) if Play asks. |
| Accessibility service (system binding) | The feature itself; see `PROMINENT-DISCLOSURE.md`. |

No contacts, SMS, call log, location, storage, camera, `QUERY_ALL_PACKAGES` or overlay permission is requested; `ManifestSurfaceTest` enforces the list.
Backups are off (`allowBackup=false`), so keys and settings never leave the phone through a backup.

## Privacy policy

Required by Play and not written here: the owner publishes a page that repeats the table above in plain words, including the account paragraph of `docs/ACCOUNTS-SPEC.md` 12.9. `docs/OWNER-CHECKLIST.md` tracks it.
