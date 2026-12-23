# Play Console: Data safety answers (both flavors)

Basis: the code and the manifest of this repository at the version in `app/build.gradle.kts`. The developer runs no server and receives nothing: no
analytics, no crash reporting, no advertising id, no account (`LoggingBanTest` and `ManifestSurfaceTest` fail on an SDK, a permission or a dependency
that would change this). The only network traffic is to the model provider the person chose, with the person's own key, during a task they started
(and, if they switch it on, the network speech recogniser and the realtime voice provider they chose).

## Form answers

| Question | Answer | Reason |
|---|---|---|
| Does the app collect or share any of the required user data types? | **Collected by the developer: no.** | Nothing is sent to the developer. |
| Is all of the user data encrypted in transit? | Yes | Every provider request is HTTPS (a private-address server on the person's own network is the one disclosed exception, and the person types its address and consents). |
| Do you provide a way for users to request that their data be deleted? | Not applicable: no data is held by the developer. On the phone: Revoke all, "Withdraw consent" for a provider, removing a saved key, and uninstall remove what the app holds. | |
| Independent security review | No | Not done. `docs/PENTEST-SCOPE.md` has the scope for one. |

## Data types the app handles on the phone and may send to the provider the person chose

Play lets data that is transferred to a third party **at the user's direction** (the user picks the provider and types the key) be described as
user-initiated; the owner must confirm this reading with Play before submission. If Play instead wants it declared as "shared", declare these:

| Data type | Handled | Sent to the chosen provider | Purpose | Optional |
|---|---|---|---|---|
| App activity: other actions / screen content (text and names of controls of permitted apps) | Yes | Yes, in `full` model-planned runs, in Guide and in realtime voice | App functionality | Yes (only while the person runs a task) |
| Audio: voice or sound recordings | Yes, in memory only, never stored | Only if the person chose the network recogniser or realtime voice | App functionality | Yes |
| Photos and videos: screenshots and screen recordings | Yes: frames in memory; a screenshot or recording only in the private cache until the person shares or deletes it | A frame goes to the model only for a run the person started and only when the capture switch is on | App functionality | Yes |
| Personal info, financial info, health, location, contacts, messages (SMS), call log, files, calendar | Not accessed by the app. Content that a permitted app shows on screen can appear in screen content; sensitive apps, credential screens and password fields are never read for the model | | | |
| Device or other IDs | No | | | |

## Permissions in the merged manifest and why

| Permission or service | Why |
|---|---|
| `INTERNET` | Requests to the chosen provider. |
| `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE` | Speech recognition and realtime voice, started only by the person's touch; audio is not stored. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | The microphone service and the screen recording the person asks for (system consent every time). |
| `POST_NOTIFICATIONS` | The persistent "active" notification and its Stop action. |
| `USE_BIOMETRIC` | The device credential before a hands-free session. |
| `VIBRATE` | Listed by spec 3.3 for a haptic cue on a confirmation; the current code does not call it. The owner may drop it (and its test line) if Play asks. |
| Accessibility service (system binding) | The feature itself; see `PROMINENT-DISCLOSURE.md`. |

No contacts, SMS, call log, location, storage, camera, `QUERY_ALL_PACKAGES` or overlay permission is requested; `ManifestSurfaceTest` enforces the list.
Backups are off (`allowBackup=false`), so keys and settings never leave the phone through a backup.

## Privacy policy

Required by Play and not written here: the owner publishes a page that repeats the table above in plain words. `docs/OWNER-CHECKLIST.md` tracks it.
