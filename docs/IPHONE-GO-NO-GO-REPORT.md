# iPhone controller: go/no-go report (template)

Filled in by the owner on real hardware, before phases I12 to I15 are finished (`docs/NATIVE-APPS-SPEC.md` 9.7). Each test has a pass rule, written
here first so the numbers decide and not the mood. Copy this file, fill the blanks, and attach it to the pre-submission question (test 9).

Device: ______ iOS: ______ Board and firmware build hash: ______ Date: ______ Updraft build: ______

## Decision rules

- **Test 2 or test 4 fails: the controller is not shipped.** The iOS product stays the guide app.
- **Test 1 fails for every profile:** typing is limited to rungs 1 and 4 of the ladder (unshifted text, and the person dictating).
- Test 3 fails: use USB HID plus BLE commands (the board's default). Test 5 fails: the controller works only with Updraft in front.
- Test 6 fails: rung 2 (pasteboard) is removed. Test 7 fails: confirmation by a touch in the app is removed (the number and the board button stay).
- Test 8 slower than 2x the Android controller on more than three tasks: record it; it does not block shipping. Test 9 is the owner's answer from App Review.

## The nine tests

| # | Test | How | Record | Pass rule | Result | Pass? |
|---|---|---|---|---|---|---|
| 1 | Typing | For each profile (composite mouse and keyboard, keyboard only, USB keyboard plus BLE mouse), type "hello", "Hello", "a1!?" and an emoji into Notes by rung 1, then rung 2, then rung 3 | Per profile and rung: text that arrived, Shift present or not | At least one profile types the Shift cases correctly on 20 of 20 tries, by one rung that needs no setting the person must change by hand | | |
| 2 | Pointer accuracy after calibration | Calibrate, then click 100 targets 44 points tall at random places, on two screen sizes | Hits and misses per size, median and worst error in points | At least 95% of clicks land on the target, on both sizes | | |
| 3 | One BLE link for HID and commands | Run HID and the command service on one BLE link, then USB HID plus BLE commands | Drops, latency of a 1-count move, reconnects in 10 minutes | No dropped command report, a 1-count move under 60 ms, no reconnect in 10 minutes | | |
| 4 | Broadcast extension at 720 px and 5 frames a second | Run a Drive session for 10 minutes with the extension at 720 px, 5 fps | Peak extension memory (Xcode memory gauge), frame latency (capture to App Group), how many times iOS ended the broadcast | Memory under 45 MB, median frame latency under 250 ms, the broadcast ended 0 times in 10 minutes | | |
| 5 | Background life with voice | 30 minutes with voice active while another app is in front | Did the app stay alive, speech recognition and TTS working, any stop | Alive and responsive for 30 of 30 minutes | | |
| 6 | Pasteboard from the background | Write a local-only item with 10 s expiry while Updraft is in the background, then paste | Allowed or refused, iOS pasteboard banner shown | A write and paste succeed 10 of 10 times, or rung 2 is removed | | |
| 7 | Pointer click or finger touch in Updraft's own UI | With a confirmation up, click with the pointer and touch with a finger on its buttons | Does the touch type tell them apart (`UITouch.type`) | The two are told apart 20 of 20 times, or confirmation by touch is removed | | |
| 8 | Ten standard tasks end to end | The ten tasks of the Android controller list, timed, with the confirmations the default asks for | Seconds per task, finished or not, against the Android controller | At least 8 of 10 finished; median under 2.5 s from end of speech to the first action | | |
| 9 | Pre-submission question to App Review | Send the question in `ios/submission` (controller section), with this report | The reply, date, reviewer's conditions | A written answer that allows an app that drives the system pointer through an accessory | | |

## Also record (not pass or fail)

- Recognition languages the device offers for OCR (`VNRecognizeTextRequest.supportedRecognitionLanguages`) and whether Hindi, Bengali and Urdu read.
- Whether the Home Screen and the App Switcher are recognised by `ScreenKindDetector` on your icon layout (the belief rules end on both; a miss makes the controller trust an app it should not).
- The pointer's size in frame pixels at your Pointer Size setting, and whether the tracker holds on a dark and a light screen.
- Self-test (`SelfTest`): time on the device and result. It must pass, in under 100 ms.

## Result

Test 2: ____ Test 4: ____ Other failures: ____

[ ] GO: tests 2 and 4 pass; list the profile and rung chosen for typing: ____
[ ] NO-GO: the product stays the guide app.

Signed: ______ Date: ______
