# Store material for Updraft on Google Play (`play` flavor only)

Nothing in this folder was uploaded or submitted. It was checked on 2026-12-23 against the code at commit `f42a9ba` and against Google's public Play Console Help pages (preview assets, Metadata policy, Data safety, account deletion, AccessibilityService API, foreground service types, User Data policy).

## Read first: a blocker

In the `play` build as it stands, a command the person types or says is only planned (Dry-run) or refused (Guide); only saved workflows, "take a screenshot" and screen recording act. The listing says commands are carried out. Details, evidence and the two ways out are at the top of `play/CONSOLE-ANSWERS.md`. Do not publish the listing or record the review videos until the owner has settled this.

## What is here

| Path | What | Upload size |
|---|---|---|
| `play/<locale>/title.txt`, `short_description.txt`, `full_description.txt` | Listing text in 14 locales (30, 80 and 4000 characters at most; all within). Every locale but `en-US` is a draft that no native speaker has read. | text |
| `play/en-US/icon.png` | Store icon from `icons/icon.svg` | 512 x 512, 32-bit PNG |
| `play/alt/icon-launcher-match.png` | The icon as the Android launcher resources draw it today (white arrowhead on flat blue) | 512 x 512 |
| `play/en-US/featureGraphic.png` | Feature graphic | 1024 x 500, no alpha |
| `play/en-US/phoneScreenshots/` | 8 phone screenshots | 1080 x 2160, RGB |
| `play/en-US/sevenInchScreenshots/`, `tenInchScreenshots/` | 4 tablet screenshots each (Play wants at least 4 when a tablet set is given) | 1080 x 1920 and 1440 x 2560, RGB |
| `raw/` | The same screens without the heading, straight from the renderer | not for upload |
| `play/data_safety.md`, `play/CONSOLE-ANSWERS.md`, `play/CHANGES.md` | Form answers, declarations, video shot lists, and the sentences that change when accounts ship | |
| `site/` | Home page, privacy policy and deletion page (no script, no outside request). Placeholders to fill: `{{DEVELOPER_NAME}}`, `{{CONTACT_EMAIL}}`, `{{EFFECTIVE_DATE}}` | host, then give Play the URLs |
| `tools/frame.cjs` | Adds the heading and writes the upload sizes | |

## How the screenshots were made, and what is staged

They are the app's real Compose screens of the `play` flavor (dark theme, English), drawn by Robolectric's native graphics in `android/app/src/test/kotlin/dev/updraft/android/ui/StoreScreenshotsTest.kt`, not captured on a phone.

    cd android && ANDROID_HOME=<sdk> UPDRAFT_STORE_SHOTS=$PWD/../store/raw ./gradlew --offline :app:testPlayDebugUnitTest --tests '*StoreScreenshotsTest*'
    cd .. && NODE_PATH=$(npm root -g) node store/tools/frame.cjs store      # then convert the PNGs to RGB without alpha

* App names (Pocket Notes, Trail Maps, Tunebox, Chatterly, Plan Calendar, Photo Roll, Daily Read, Puzzle Park, Wake Clock, Northside Bank), the two workflows and the message in picture 05 are invented. No real app, person, message or logo appears.
* Activity lines (06) are seeded, in the exact words the app writes to its log.
* **Picture 05 is a composite.** The confirmation question is the app's real view with real strings, but it is drawn over Updraft's own Apps screen. On a phone it appears over the other app, and never over Updraft's own screen. Replace it with a capture from a phone when one exists, or leave it out.
* The status and navigation bar areas are empty bands, because Android draws those, not the app.
* The tablet pictures show the phone layout stretched: the app has no tablet layout. Tablet sets are optional on Play; leave them out if you prefer.
* The home and settings pictures show "Model: Demo (offline, no key)" and "Mode: Dry-run", the true defaults of this build.

## Still open (only the owner can do these)

1. The blocker above.
2. Icon: the store icon and the installed launcher icon differ. Use `alt/icon-launcher-match.png`, or change the launcher resources to the full artwork before release.
3. Native-speaker review of the 13 translated listings, including the sentences added on 2026-12-23 (sensitive apps, pictures and microphone audio sent to the provider, key storage, screenshots).
4. Host `site/`, fill the three placeholders, have the privacy policy read by someone qualified, and decide the 30-day promise on the deletion page.
5. `data_safety.md`: shared or not shared, and the encryption answer while the local-network server option exists.
6. Three review videos and screenshots from a real phone; alt text for each graphic in the Console.
7. `android/release/DATA-SAFETY.md` and `PLAY-LISTING.md` in the repository still carry statements corrected here ("collected: no"; "Android asks every time" for screenshots; "system apps are protected"; keys "sealed by hardware-backed storage" without the condition).
