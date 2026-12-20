# Setting up Updraft Controller: the board and AssistiveTouch

**Written but not finished: completion waits for the owner's 9.7 hardware go/no-go** (`docs/NATIVE-APPS-SPEC.md` 9.7). Nothing here has been done with a real board and a real iPhone yet; the steps follow the firmware's documentation (`firmware/hid-bridge/HARDWARE.md`) and iOS's own menus, and the owner's device pass (`docs/DEVICE-TEST-CHECKLIST.md`, controller and board sections) is what makes them true. This page is for the person who owns the iPhone and the board. It is not part of the guide app's submission pack.

Updraft Controller is a separate app from Updraft Guide. It cannot touch your iPhone's screen by itself: iOS does not allow that. Instead it tells a small accessory, the **Updraft board**, to behave like a mouse and keyboard plugged into the phone, and it reads your screen with iOS's own screen broadcast. Because the board is a real accessory, you can stop everything by pressing its button.

## What you need

1. The Updraft board (an ESP32-S3 with its own USB port, the stop button wired as in `firmware/hid-bridge/HARDWARE.md`). Flashed once by whoever built it (`firmware/hid-bridge/FLASHING.md`).
2. A cable from the board's USB port to the iPhone (USB-C to USB-C for iPhone 15 and newer; a Lightning adapter for older phones: untested).
3. An iPhone on iOS 18 or newer, with Updraft Controller installed.
4. A model provider key in Updraft's Settings (the same screen as Updraft Guide). The text of your screen goes to that provider while a task runs, and you must allow its host by name first.

## Part 1: turn on AssistiveTouch (the pointer)

iOS draws a round pointer when a mouse is connected and AssistiveTouch is on. Updraft finds that pointer in the broadcast frames and steers it. You turn this on yourself; Updraft never changes a setting.

1. Open **Settings > Accessibility > Touch > AssistiveTouch** and switch **AssistiveTouch** on.
2. In the same screen, make sure **Mouse Keys** is **off** (it would turn keyboard keys into pointer moves).
3. Open **Settings > Accessibility > Pointer Control**. Set **Pointer Size** to a medium or large size (a bigger pointer is easier to find in the pictures), **Color** to a high-contrast color, and **Auto-Hide Pointer** to **Never**, or to the longest time offered. If the pointer hides while Updraft works, Updraft has to find it again from the screen corner, which takes about 0.4 seconds each time.
4. Open **Settings > Accessibility > Keyboards > Full Keyboard Access** and leave it **off** unless the owner's device test told you otherwise. Updraft uses Command-Space (Spotlight), Command-H (Home) and Command-Tab (App Switcher), which work with a hardware keyboard without it.
5. Open **Settings > Accessibility > Touch > AssistiveTouch > Devices** later, with the board plugged in, to see it listed as a mouse and a keyboard (step 7 of Part 2).

Note for the owner: iOS has its own **Settings** screen, which Updraft will never act on. You change these settings yourself, with your own finger.

## Part 2: connect and pair the board

Pairing is done once. It needs the board's button and your eyes: no one can pair a board from across the room, because the board accepts a new pairing only for 60 seconds after you hold its button.

1. Plug the board into the iPhone. If iOS asks whether to allow the accessory, choose **Allow**. The board's LED stays **off**: that is the idle state.
2. Open Updraft Controller and go to the **Board** tab. Allow Bluetooth when iOS asks. The text says the board needs pairing.
3. **Hold the board's button for 5 seconds.** The LED shows a **blue double blink**: it is waiting to pair, and this erases any earlier pairing.
4. Within 60 seconds, tap **Pair** in the Board tab. The app listens for about 5 seconds and lists the boards it hears: each row shows the name, a signal strength (strong, good, fair, weak) and **ID** with four characters. The app never picks one for you, even when only one is listed. If two rows appear, unplug or move away any board that is not yours and tap **Scan again**; your board is normally the strongest. Tap your board. The app and the board then exchange a secret over an encrypted Bluetooth link. The app remembers that exact board (its ID) and will never connect to another one that advertises the same name.
5. The board now shows a **four-digit code as white blinks**, one group per digit (a zero is one long blink). Read it, type it into the app and tap **Send**. A wrong code fails and you start again from step 3. The code is the proof you picked the right board: if no code blinks on the board in your hand, tap **Cancel pairing**.
6. The Board tab shows the firmware version and build. If it says **Stopped**, the button was pressed: **double-press** the board's button, then tap **Arm** in the app. Only the board can undo its own stop.
7. In **Settings > Accessibility > Touch > AssistiveTouch > Devices** the board should now appear. Tap it once if iOS asks to **Pair** or **Allow** it as a keyboard.

LED meanings: off = idle; green flash every 2 seconds = armed; steady amber = holding (a question is open); **solid red = stopped**; slow white pulse = the app is waiting for you to confirm; blue blinks = pairing.

## Part 3: set Updraft up

1. **Setup tab:** read the disclosure and switch **I understand and accept** on.
2. **Apps Updraft may use:** type each app's name exactly as it appears under its icon, tap **Add app**, and turn it on. Everything is off until you turn it on. Banks, wallets, password managers, Settings and the App Store cannot be turned on.
3. **Start the screen broadcast:** in the Drive tab press **Run** once; Updraft asks you to start the broadcast and iOS shows its picker. Choose **Updraft Controller Broadcast**. The red status indicator shows while it runs. A Focus mode for the session is a good idea: the broadcast sees everything on the screen, including notifications.
4. **Calibrate the pointer, once:** with the broadcast running and the pointer visible, tap **Calibrate the pointer** and do not touch the phone for a few seconds. Updraft moves the pointer by known amounts and measures how far it goes. Do it again if you change the phone's orientation or Pointer Size.
5. **Try a Dry run first.** In the Drive tab choose **Dry run: plan only** and say or type "open Notes". Nothing moves; you see what Updraft would do.
6. **Drive.** Choose **Drive: act, asking first**. Every action asks first: say the two-digit number shown on the screen, or press the board's button once. Payments and sign-ins are refused unless you turned on **Allow payments and sign-ins with the board button**, and then only the board's button can allow them.

## Part 4: faster ways in (optional)

- **Shortcuts that open an app (Setup > Fast path).** Make a Shortcut in the Shortcuts app that does **Open App** for one app, then type its name next to that app. Updraft uses it instead of Spotlight, but only after the open itself was allowed, and only if the screen shows the app afterwards.
- **Siri and Shortcuts actions.** Updraft Controller adds actions such as "Prepare a task", "Prepare to open an app", "Prepare an action" and "Prepare a workflow". They open Updraft with the text ready. **They never start anything**: you still tap Run (or say your request in the app).
- **Workflows (Workflows tab).** After a task, **Save what I just did** keeps the steps that ran. A workflow asks first exactly like a task, stops if another app is in front, and can have up to five inputs. Import only workflows you trust: an imported workflow's steps are shown before the first run and everything it types is shown to you first.

## Stopping

Any of these stops everything at once, and none needs a network:

- the board's button (it latches: only a double press on the board, then **Arm**, clears it);
- **Stop** in the app, on the Lock Screen's Live Activity, or the Control Center control;
- saying **"stop"**;
- ending the broadcast from the red status bar;
- unplugging the board (it releases everything within a fraction of a second).

If anything surprises you, press the board's button first and read afterwards.

## If it does not work

| What you see | What to do |
|---|---|
| The board is not listed in AssistiveTouch Devices | Use a data cable, not a charge-only one. Unplug, plug in, wait 5 seconds. Some adapters do not give the board enough power (an owner test item). |
| "No pointer" or Updraft keeps homing | Raise Pointer Size, switch Auto-Hide Pointer to Never, move the mouse once. |
| Clicks land beside the target | Calibrate again. |
| Text comes out in lower case or is refused | Shifted letters are typed only after the owner's typing test passes; otherwise Updraft asks you to type that text. |
| "Start the screen broadcast first" | Run once and pick Updraft Controller Broadcast in the picker. |
| Several boards are listed, or your board is missing | Unplug other boards, move closer, and tap **Scan again**. Use **Forget this board** to remove the remembered board before pairing a replacement. |
| Pairing code is wrong or the window closed | Hold the button 5 seconds again and start over. |
