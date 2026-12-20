# Updraft Controller: App Review notes and the pre-submission question

**Written but not finished: completion waits for the owner's 9.7 hardware go/no-go.** The controller (spec section 9) is a **separate, later submission**: its own app (`UpdraftController`, own bundle id, App Group and Keychain group). The guide app (`ios/submission/REVIEW-NOTES.md`) is submitted first and stands alone, so an answer of "no" to the controller cannot affect it. This page is for the owner; nothing is sent from here.

## The question to ask App Review before building the store version (9.7 item 9)

Send it through the App Store Connect "Contact Us" route (or the pre-submission channel the owner has), together with the filled-in `docs/IPHONE-GO-NO-GO-REPORT.md`:

> We are preparing an accessibility-oriented app, "Updraft Controller", for iPhone. It uses **only public APIs**: ReplayKit broadcast (the user starts it from the system picker; the system's recording indicator stays visible), Vision text recognition on the frames, Speech, CoreBluetooth, Live Activities and App Intents. The app does **not** control the phone by itself. It talks over Bluetooth to a small **hardware accessory the user owns** that presents itself to iOS as a standard USB keyboard and mouse, which the user has enabled in Settings > Accessibility > Touch > AssistiveTouch. The accessory has a physical stop button that cannot be overridden by the app.
>
> Before any action the user's phone asks for confirmation (a spoken number or the accessory's button), payments and sign-ins are refused unless the user enables a button-only confirmation, and the app never acts on passcode, password, payment, Settings or other protected screens. Screen text is sent only to the model provider the user chose, after per-host consent. No analytics, no tracking. The guide app of the same developer is separate and ships without any of this.
>
> **Question:** Is an app that drives the iPhone through an external accessory acting as a keyboard and pointer, with the safeguards above, acceptable under guidelines 2.4.4, 2.5.1 and 2.5.9? If not, which part is the problem (the use of the screen broadcast to read the screen, the accessory's input, or both), and what change would make it acceptable? May we submit a demo video and a loaner accessory?

Record the date, the reviewer's answer and conditions in the go/no-go report (test 9). Without a written answer that allows it, the controller is not submitted.

## Review notes for the controller's submission (when there is a yes)

**Summary.** Updraft Controller lets a person operate their own iPhone by voice through an accessory they own. It reads the screen with a ReplayKit broadcast the user starts, finds buttons by their visible text with Vision, and tells the accessory what keys and pointer moves to make. Every action is confirmed first by default.

**How to test without the accessory.** Choose the **Dry run** mode in the Drive tab: Updraft plans from the real screen and moves nothing. Provider: Demo (no key). The reviewer can run the whole app, read the confirmation screens and the Setup screen without hardware. **A loaner accessory and a demo video are provided** (owner: attach both in App Store Connect).

**Where each review risk is answered**

| Risk | Guideline area | Answer in the design | Where in the code |
|---|---|---|---|
| The app controls the device | 2.4.4, 2.5.1 | It does not: an external accessory the user owns acts as a keyboard and pointer. Only public APIs. The user turns AssistiveTouch on themselves | `ControllerKit/HidBridgeHands.swift`, `BridgeKit` |
| Screen reading with a broadcast | 2.5.14, 5.1 | Per-session start by the user, system indicator, frames in memory only, not stored; consent names the provider host | `ControllerBroadcast/`, `CONSENT-COPY.md` controller section |
| Private data to a third party | 5.1.1, 5.1.2 | The user's own key, per-host consent, nothing to the developer, no frame sent from a blocked screen | `GateKit/OcrDeviceGate`, `ConsentLedger` |
| Background activity | 2.5.4 | Audio and Bluetooth-central only while a run is active or the board is connected; both purpose strings are quoted in `CONSENT-COPY.md` | `Config/Controller.Info.plist` |
| Unannounced or automatic actions | 2.5.2, 5.1.1 | Nothing starts a run but the user's voice or a tap in the app. Shortcuts and Siri only fill in text. A kill switch and the accessory's button stop everything | `FastPathTests` (source scan), `KillSwitch` |
| Safety of the accessory | 2.5.9 | Authenticated commands only; the stop button latches in hardware; no Wi-Fi, no over-the-air update | `CONTROLLER-INVARIANTS.md` |
| Minimum functionality | 4.2 | Voice control of a phone with confirmations, workflows, Shortcuts actions | |

**Demo path (about 4 minutes).** 1. Setup: accept the disclosure, add Notes. 2. Dry run: "open Notes and write hello". 3. With the board: Drive, the same request; show the confirmation number and the board's LED. 4. Press the board's button: the run stops and the LED turns red. 5. Say "stop" during a run. 6. Show the Workflows tab: save what ran, see the steps, run it (it asks again). 7. Show that the Shortcuts actions only fill in text.

**Owner items.** Attach the loaner accessory shipping details and the demo video; fill in the privacy answers for the controller as a second app (not the guide app's labels); keep the controller out of the guide app's build (`node scripts/native/ios-validate.mjs` check 6 does this).
