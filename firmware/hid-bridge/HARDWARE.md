# Updraft HID bridge: hardware

Status: **built, never run on a board.** The firmware compiles for the ESP32-S3 (section 6). Every behaviour that
needs a real board, a real iPhone or a Mac is a hardware test item for the owner (sections 7 and 9). Phase F3 added
Bluetooth HID output and profile selection (section 8).

## 1. What the board does

It plugs into the iPhone's charging port and shows up as one USB device with a mouse, a keyboard and a consumer-control
key (volume, play/pause, home). It listens on Bluetooth LE for authenticated commands from the Updraft app and turns
them into those USB reports (or, in the Bluetooth profiles of section 8, into Bluetooth HID reports on the same radio link, with no USB
device at all). Nothing else: no Wi-Fi, no screen capture, no memory of sequences, no firmware update
over the air, no USB storage, no USB host. Protocol: `shared/spec/hid-bridge-protocol.md`. Spec: `docs/NATIVE-APPS-SPEC.md` section 10.

## 2. Parts list

| Part | Notes |
|---|---|
| ESP32-S3 development board **with native USB** | See section 3. About 10 to 20 EUR. Needs the USB port wired to the chip's own USB pins (GPIO19 and GPIO20). Flash 4 MB or more. |
| USB cable, board to iPhone | USB-C to USB-C for iPhone 15 and newer. Older iPhones with a Lightning port need a Lightning to USB adapter. Which adapters give the board enough power is untested (section 7, item 2). |
| Stop button (optional but recommended) | Any normally-open momentary push button, panel mount, large cap. Wired in parallel with the board's BOOT button (section 4). |
| Two wires or a 2-pin JST for the button | |
| A second USB cable and a computer | To flash the board (`FLASHING.md`). |
| Optional: a plain LED and a 330 ohm resistor | Only if you do not want the board's built-in RGB LED (section 4). |

## 3. Which ESP32-S3 boards work

The firmware needs: ESP32-S3 (not S2, C3, C6 or the original ESP32: S2 has no Bluetooth, C3 and C6 have no USB device
controller, the original ESP32 has no native USB), the USB data pins on a connector you can plug into the phone, a
BOOT button on GPIO 0, 4 MB flash or more, and an LED you can drive.

| Board | Native USB port | Built-in LED (default `BRIDGE_PIN_LED`) | Notes |
|---|---|---|---|
| **Espressif ESP32-S3-DevKitC-1** (reference, N8 / N8R2 / N8R8 / N16R8) | The port labelled **USB** (not the one labelled UART) | WS2812 on **GPIO 48** (board v1.0) or **GPIO 38** (v1.1) | The board `platformio.ini` targets. If the LED stays dark build with `-DBRIDGE_PIN_LED=38`. |
| Espressif ESP32-S3-DevKitM-1 | USB port | WS2812 on GPIO 48 | Same chip family, smaller board. |
| Seeed XIAO ESP32S3 | The only USB-C port | Plain LED on GPIO 21 (active low) | Set `-DBRIDGE_LED_WS2812=0 -DBRIDGE_PIN_LED=21`; the active-low LED is lit in the "dark" phases, so the patterns are inverted. Use an external LED instead. Small: needs the BOOT pad. |
| Waveshare ESP32-S3-Zero / Tiny | USB-C | WS2812 on GPIO 21 | `-DBRIDGE_PIN_LED=21`. |
| Adafruit Feather ESP32-S3, Unexpected Maker FeatherS3 and TinyS3, LilyGO T-Display-S3 | USB-C | Differs per board | Pin per board schematic; set `BRIDGE_PIN_LED` and `BRIDGE_LED_WS2812` as above. Untested. |

Only the first row is the reference. The others are taken from the vendors' documentation and were not built or run here; check the LED pin in the board's schematic.
A board with a USB-to-serial chip as its only USB connector (some cheap "ESP32-S3" boards) will not work: the
phone must see the ESP32-S3's own USB.

## 4. Wiring

```
                 ESP32-S3 dev board

   BOOT button (on the board)  = GPIO 0 --+-----------+
                                          |           |
   optional external stop button          |   [ big   ]
   (normally open)                        +---[ button ]---+
                                                          |
                                          GND ------------+
```

* **Stop button**: GPIO 0 to GND. The firmware turns on the internal pull-up, so no resistor is needed. The board's own
  BOOT button already is this circuit; an external button goes **in parallel** with it. Press = low.
  GPIO 0 is a strapping pin: holding it low while the board powers up or resets enters the ROM flash mode instead of
  starting the firmware. So do not hold the stop button while plugging the board in.
* **LED**: nothing to wire on a DevKitC-1, the RGB LED on board is used. For a plain LED: GPIO 2, then a 330 ohm resistor,
  then the LED anode; the cathode to GND; build with `-DBRIDGE_LED_WS2812=0 -DBRIDGE_PIN_LED=2`. A plain LED is on for
  every colour, so the states differ by timing only (the patterns below are still distinguishable, but a colour LED is better).
* Pin and LED choices are `#define`s with defaults in `src/board_config.h`; override them with `build_flags` in
  `platformio.ini` (for example `-DBRIDGE_PIN_BUTTON=4`).
* **Bigger external stop button for use on a desk**: use a mushroom or arcade button with a 2-wire lead to GPIO 0 and
  GND on the board's header; keep the leads short (under 30 cm) or twisted, because the input has no extra filtering
  (the firmware debounces the release in software; the press is acted on at once).

### What the LED and the button mean

| State | LED | Button |
|---|---|---|
| `IDLE` (not armed) | off | a press stops (latches `STOPPED`) |
| `ARMED` | green flash every 2 s | press = **stop**, unless the app asked for a confirmation |
| `HOLD` | amber, steady | press = stop |
| `STOPPED` | **red, steady** | double press = back to `IDLE` (the app must then arm the board again). Presses in a rapid mash never count as a double |
| Confirmation pending | white pulse (nothing moves meanwhile) | one press = "yes" for the app, does not stop. **Two presses within 2 seconds always stop**, in every state |
| `PAIRING` | blue double blink; after the app sent its secret: the **pairing code** as white blinks | 60 s window, restarted once when the code starts blinking |
| Fault (storage or radio could not start) | red fast blink forever | unplug and plug in again |

Holding the button for **5 seconds** (from any state) opens the 60 s pairing window and **erases** the stored secret
and the Bluetooth bond (one slot). **Pairing code**: four digits as white blinks, one group per digit, a pause of
1.5 s between digits and 3 s before it repeats. Digit 1 to 9 is that many blinks; digit 0 is one long blink.
4207 = four blinks, two blinks, one long blink, seven blinks. You type the four digits into the app. The code is
random, new for every pairing, and exists only as light on the board: it is the proof that the app writing the secret
belongs to the person holding the board. A wrong code ends the pairing (hold the button again). If the code blinks
although your app says it could not pair, someone else's app or radio got in first: do not type anything, press the
button once (red), and start again.

## 5. Secret storage and the one-way eFuse step (read this before flashing the release build)

| Environment | Pairing secret stored in | Console | eFuse |
|---|---|---|---|
| `esp32s3-dev` | plain NVS (the log says so) | UART console, info logs | **untouched** |
| `esp32s3` (release) | NVS encrypted with XTS-AES, keys derived from an HMAC key | none | **first boot burns a one-time HMAC key into eFuse block KEY5** |

The release build uses ESP-IDF's HMAC-based NVS encryption (`CONFIG_NVS_SEC_KEY_PROTECT_USING_HMAC`, key block 5). On
the first boot ESP-IDF generates a random key and writes it into eFuse key block 5 with the purpose "HMAC upstream".
That key can never be read out, changed or erased, and that block cannot be used for anything else afterwards.
It is not reversible, but it does not stop you re-flashing the board. What it protects: someone reading the flash chip
cannot recover the pairing secret. What it does **not** protect (flash encryption and secure boot are not enabled,
as both are irreversible choices that are for the owner to make): someone with the board in hand can flash different
firmware onto it. With physical access to the board, the stop button and the USB port, an attacker already controls the
device; the secret binds the board to your app, it is not a defence against theft of the board.

Stated plainly, from the security review: without secure boot, a person who has the board for a few minutes can put it
in download mode (the stop button is the BOOT strap), flash their own program, let *that* program ask the chip's HMAC
peripheral for the NVS keys (the eFuse key cannot be read, but any code running on the chip may use it), read your
pairing secret and Bluetooth bond, and flash the original firmware back. In the Bluetooth profiles the USB port is
also the chip's built-in USB JTAG debugger. If the board can be out of your hands, enable Secure Boot v2 and flash
encryption in release mode and burn the JTAG-disable eFuses before first use (owner decision, irreversible), or
re-pair after any time the board was out of your sight.

* If you only want to try the board: build and flash `esp32s3-dev`. No eFuse is written.
* If KEY5 is already used on your board, the release build refuses to start storage and shows the fault blink. Use another
  key block: `CONFIG_NVS_SEC_HMAC_EFUSE_KEY_ID` in `sdkconfig.release.defaults` (0 to 5).
* A board that ran the release build holds an encrypted NVS partition; running `esp32s3-dev` on it finds the partition
  unreadable and erases it (you will be unpaired). The reverse also holds.

## 6. Versions that were built

Built in this repository's container (Linux x86-64, Python 3.13) with:

| Component | Version |
|---|---|
| PlatformIO Core | 6.2.0 (`pip install --user platformio==6.2.0`, the newest the package index offered) |
| Platform | `espressif32 @ 6.9.0` |
| Framework | ESP-IDF 5.3.1 (`framework-espidf 3.50301.0`) |
| Toolchain | xtensa-esp-elf GCC 13.2.0 (20240530) |
| USB | managed component `espressif/esp_tinyusb` 2.4.0 with `espressif/tinyusb` 0.21.0~6, locked in `dependencies.lock` (fetched from components.espressif.com on the first build) |
| Bluetooth | NimBLE, from ESP-IDF 5.3.1 |

`pio run -e esp32s3`, `-e esp32s3-dev` and `-e esp32s3-ble-dev` all build without warnings (the release build also with
`-Werror`); flash use is 0.48 MB (release) and 0.56 MB (development) of the 1.5 MB application slot.
`make -C firmware/hid-bridge test` runs 235 host tests (no board needed).
What the build proves: the code compiles and links against those versions, the descriptors and tables are well formed
(host tests parse the HID descriptor). What it does not prove: anything about behaviour on a board.

Things you may notice in the image: the Wi-Fi driver cannot be left out of an ESP-IDF 5.3 build (the option is not
configurable), but nothing initialises it and the linker drops it; the only Wi-Fi-named symbols left are the radio
power-domain and PHY helpers that Bluetooth shares. The only OTA-named symbol is a read-only query
(`esp_ota_get_running_partition`) pulled in by the IDF core; the partition table has one application slot and no OTA data partition.

## 7. Hardware test list, USB (owner)

Run these in order on a real board and iPhone; record results in `docs/OWNER-CHECKLIST.md` (not edited by this phase).

1. **Flash and boot.** Flash `esp32s3-dev` (`FLASHING.md`). The serial log shows `up: fw 0.3.0 build <hash>, profile 0 (composite), paired no, nvs plain (dev)`.
   The LED is off (IDLE). The board is a USB device with exactly one interface, class HID, no serial port (check with
   `lsusb -v` on a computer or System Information on a Mac).
2. **Power from the iPhone.** Plug into the iPhone. Does the board boot, keep running and keep Bluetooth up for 10 minutes?
   Note the iPhone model, the cable and any adapter; a Lightning iPhone may need a powered adapter.
3. **iPhone sees the devices.** With AssistiveTouch on (Settings, Accessibility, Touch, AssistiveTouch), the iPhone shows a
   pointer when the bridge moves it, and a keyboard report types into the Notes app. This needs commands from a client that
   speaks the protocol: the iPhone controller app (phase I12 onward) or the Android test phone. F2 ships no command-line client.
4. **Pairing window.** Hold the button 5 s: the LED goes blue (double blink). It ends after 60 s untouched (LED off).
5. **Pairing.** With the app in pairing mode: it connects, writes the secret, the LED blinks a four-digit code, you type it
   into the app and the board is paired (zero digit test: repeat pairings until a code with a 0 digit appears and check
   the long blink). A wrong code, a cancel, a press or a timeout leaves the board unpaired **and without a Bluetooth bond**
   (check with a second phone: after a failed pairing it cannot read `info` on reconnect).
6. **Link security.** A generic BLE scanner app (nRF Connect) can connect and bond only inside the pairing window. Outside the
   window a new phone that tries to pair is disconnected. Reading `info` and writing `command` before encryption fails with
   an "insufficient authentication or encryption" error. Check that legacy pairing from a legacy-only central (an old Android
   with Bluetooth 4.0) is refused.
7. **Authentication.** A frame with a wrong MAC is refused with ATT error `0x84`; three in a row disconnect the phone.
   A replayed frame is refused (`0x85`). `hello` works only with the latest `nonce` event.
8. **Stop latency.** Run a long `move`; press the button: the pointer stops, the LED goes red, the app receives `stopped`.
   Measure press to last pointer movement with a phone slow-motion video (target 100 ms; below 200 ms is acceptable for a first pass).
9. **Latch.** In `STOPPED`: reconnecting, re-arming commands and a power cycle must not arm it (power cycle starts `IDLE`). A reset that is not a power cycle keeps the latch: in `STOPPED`, make the chip reset without removing power (for example a development build with a deliberate watchdog timeout) and check the LED is red again after the restart; then unplug and replug and check it starts `IDLE`. Which reset reasons the board's own RESET button produces depends on the board: note it.
   A double press returns to `IDLE`. A mash of ten fast presses does not.
10. **Dead man.** Kill the app mid-move: within 1.5 s everything is released and the LED stops flashing green.
    Switch Bluetooth off on the phone: the same.
11. **Stall failsafe and watchdog.** Not reachable without a debugger; optional: build with a deliberate `while(1)` in the bridge
    task and confirm the board reboots within about 2 s and the pointer stops.
12. **Typing test (spec 9.7 item 1).** Does `text` type correctly on iOS: letters, digits, punctuation; does Shift work
    (decides `BRIDGE_ALLOW_SHIFT`)? Does the iPhone accept the `AC Home` consumer usage (`0x0223`)?
13. **Release build.** Flash `esp32s3` on a **board you are willing to burn one eFuse block on**. First boot log is silent
    (no console); the board works and keeps its pairing across power cycles. Confirm with `espefuse.py summary` that KEY5
    has purpose `HMAC_UP` and is read-protected.
14. **Large frames.** A 64-character `text` command (180-byte frame) is accepted on iOS (needs ATT MTU 183 or more) and
    on the Android test phone.
15. **Pairing erases the old bond.** Pair phone A, then pair phone B: A can no longer write, and iOS "Forget this device"
    on A is not needed for it to stop working.

## 8. Profiles, Bluetooth HID and the power-on selection (phase F3)

### 8.1 The profiles

| # | Name | Output to the phone | Devices | LED blinks in the selection window |
|---|---|---|---|---|
| 0 | `composite` | USB cable | mouse, keyboard, consumer | 1, cyan |
| 1 | `keyboard_only` | USB cable | keyboard, consumer | 2, cyan |
| 2 | `pointer_only` | USB cable | mouse | 3, cyan |
| 3 | `ble_hid` | Bluetooth, no USB device | mouse, keyboard, consumer | 4, violet |
| 4 | `ble_keyboard_only` | Bluetooth, no USB device | keyboard, consumer | 5, violet |
| 5 | `ble_pointer_only` | Bluetooth, no USB device | mouse | 6, violet |

The profile number is byte 4 of `info`. Profile numbers 0 to 2 are unchanged from F2.

### 8.2 One radio, two roles (why this can work, and what is not proven)

The ESP32-S3 has one Bluetooth LE radio and the firmware allows **one connection** (`CONFIG_BT_NIMBLE_MAX_CONNECTIONS=1`,
one bond). The iPhone is two things at once: the **HID host** (iOS itself, which owns the Bluetooth keyboard and mouse
pairing in Settings) and the **command client** (the Updraft app, through CoreBluetooth). Both talk to the same peripheral
over the **same link**: the board's GATT table holds the HID service (`0x1812`, with Device Information `0x180A` and Battery
`0x180F`, which HID over GATT expects) next to the Updraft command service (its pinned 128-bit UUID). NimBLE builds a table
from several service arrays (`ble_gatts_count_cfg` + `ble_gatts_add_svcs` per array); a central that is connected to one
peripheral simply sees all of its services. iOS lets an app use a custom service of a peripheral that the system has
connected for HID; iOS does not let an app read or write the HID service itself, which is exactly what we want. What the app
does is ask CoreBluetooth for already-connected peripherals that have the command service UUID and connect to that one; a
scan does not list a device the system is already connected to.

What this design is based on: NimBLE's documented multi-service registration, the HID-over-GATT specification, and Apple's
published behaviour for HID accessories (Settings > Bluetooth lists devices that advertise the HID service). **What has not
been run:** the board has never connected to an iPhone. Whether iOS keeps one link for both uses, whether the app can reach
the command service while iOS holds the link for HID, and the latency of mouse reports over the connection interval iOS grants are
the three questions of test items 16 to 18. If item 17 fails, the fallback is the USB profile (0 to 2) for the HID output and
Bluetooth for commands only, which is how F2 works.

The consequences that are implemented, because they follow from "one link":

* **One bond, one pairing window.** The 5 s button hold opens the 60 s window as before (LED blue). Inside it you pair the board
  in **iOS Settings > Bluetooth** (it appears as "Updraft HID", "Updraft Keys" or "Updraft Mouse") and the Updraft app writes
  `pair` on the same link. A pairing that completes outside the window is still refused. Start the iOS pairing promptly: the window is 60 s.
* **The stop button, the heartbeat and the latch are unchanged** and do not depend on the output. On stop the same neutral
  reports (one per device of the profile) go out in the same pass; if the Bluetooth link is gone the phone already released
  everything by itself. The independent stall failsafe (bridge task silent 200 ms) sends neutral reports directly and
  discards queued ones; the 2 s watchdog then reboots the board, which drops the link and starts `IDLE` (or `STOPPED`, if it was `STOPPED`).
* **Reports wait for the phone, for at most 3 s.** Nothing is sent until the link is encrypted and bonded and iOS has switched on
  notifications of every input report of the profile; until then the core keeps them queued (stop still latches at once). A report
  that could not leave for 3 s is dropped with everything behind it (`E_TIMEOUT`), so input never plays long after it was commanded.
* **No USB device in a Bluetooth profile.** The USB port is then only power (and the board is not even a USB device): useful if
  you want a Bluetooth-only bridge with no cable data path.
* **Connection interval.** The board asks for 15 to 30 ms, no slave latency (`BRIDGE_BLE_ITVL_MIN/MAX`, units of 1.25 ms).
  Reports paced 8 ms apart arrive in bursts per connection event; whether iOS pointer acceleration behaves as it does over USB
  is test item 18.

### 8.3 The Shift problem and the separate-profile option

`docs/IPHONE-CONTROL-RESEARCH.md` (typing section) reports that an iPhone strips Shift from text typed by an accessory that
has any mouse role ("A" arrives as "a"), while a keyboard-only accessory types correctly, and that putting keyboard and mouse
in two HID services of one device did not help (a third-party report, not measured here). So a composite BLE profile (3) is expected to
have the problem and `BRIDGE_ALLOW_SHIFT` stays 0 for it. The option for correct capitals:

* **Two devices.** One board in profile 4 (`ble_keyboard_only`, advertised as "Updraft Keys", appearance keyboard) and a
  second board in profile 5 (`ble_pointer_only`, "Updraft Mouse") or a USB board in profile 2. Each is its own Bluetooth
  accessory to the iPhone, which is what the research's workaround 3 describes. Build the keyboard board with
  `-DBRIDGE_ALLOW_SHIFT=1` only after test item 19 shows Shift works.
* **One device, no Shift.** Profile 3 or 0 with `text` limited to unshifted characters (the default), plus the other workarounds
  of the research (clipboard and paste, on-screen keyboard, dictation key), which are app work.

The app must pair each board separately (each has its own secret and bond slot) and use the profile number in `info` to know which
board does what; a multi-board app flow is not part of F3.

### 8.4 Choosing the profile at power-on

Two mechanisms, both fixed outside any command:

1. **Build flag** `-DBRIDGE_PROFILE=n` (default 0): the profile of a board that never had a choice stored.
   `pio run -e esp32s3-ble-dev` is the development build with default 3.
2. **Button gesture** (on unless built with `-DBRIDGE_PROFILE_SELECT=0`; `-DBRIDGE_PROFILE_MASK=0x07` removes the Bluetooth
   profiles from the choice): after power-up the LED blinks the current profile (table above; cyan USB, violet Bluetooth) for
   3 seconds. **Press the button during those 3 seconds** (each press steps to the next profile, the LED shows the new
   number, the window restarts 3 s after the last press, at most 15 s in all). When the window closes the choice is stored
   in the board's NVS and kept across power cycles. No press: nothing changes. The window runs before USB and the radio start,
   so no command can arrive during it, and a button already held when the board powers up changes nothing until it is released.

   Why "press after power-up" and not "hold while powering on": GPIO 0 is the stop button and the ROM loader's boot-mode strap, so holding it at
   reset starts flash mode instead of the firmware (section 4). If your stop button is on another pin (`-DBRIDGE_PIN_BUTTON=n`),
   the same gesture works unchanged.

**When the choice changes between a USB profile and a Bluetooth one, or between two Bluetooth ones**, the board erases the
pairing secret and the Bluetooth bond at that start and begins unpaired (LED off, `IDLE`): the iPhone caches the GATT table of a
bonded device, and a bond made for another profile is worthless. Then: on the iPhone, Settings > Bluetooth > the board > **Forget This Device**;
hold the board's button 5 s; pair again (8.2). Changes among 0, 1 and 2 keep the pairing.

A **release** build keeps the selection window (physical access to the button already controls the board); remove it with
`-DBRIDGE_PROFILE_SELECT=0` for a bridge whose profile must never change without reflashing.

### 8.5 Build hash

`info` bytes 6 to 13 are the first 8 bytes of the image's ELF SHA-256 (stamped by the build into the application descriptor). The
development build also logs it at boot (`up: fw 0.3.0 build <16 hex digits>`), and `tools/build_hash.py .pio/build/<env>/firmware.bin` prints the same
value from a built image. A hash that is not stamped is replaced by one derived from version and build time, never all zero.
Two builds of identical sources on different paths can differ (the ELF contains paths); compare images by this value only for the exact file you flashed.

Hashes of the builds made for this phase (informational; they change with any source or toolchain path change):
`esp32s3` 97d3823d06ca7abe, `esp32s3-dev` ba9ecceb00d7aa61, `esp32s3-ble-dev` 1b80462f59efb743.

### 8.6 Release build flags

`esp32s3` (release): `-DBRIDGE_RELEASE=1 -DNDEBUG -Werror` (the build fails if NVS encryption is off or any warning appears);
sdkconfig: encrypted NVS, no console, no logging (application, bootloader and NimBLE), silent assertions, **silent panic reboot**
(a panic reboots at once: `IDLE`, link dropped), stack protector, size optimisation. Not enabled, and why: flash encryption and secure
boot (irreversible, the owner's decision, section 5); JTAG disabling (an eFuse, irreversible).

## 9. Hardware test list, Bluetooth HID and profiles (owner)

Needs a board, an iPhone and, for 16 to 19, a client that speaks the protocol (the iOS controller app, or a test phone running
the Android app, as for section 7).

16. **iPhone pairs it as a keyboard.** Flash `esp32s3-ble-dev`. Hold the button 5 s (LED blue). In iOS Settings > Bluetooth pick "Updraft HID".
    It pairs without a code and shows as connected. Repeat after "Forget This Device". Check that nothing else is listed
    as an accessory (no USB device was exposed).
17. **One link, two roles.** With the board connected as in 16, the Updraft app finds it (already-connected peripheral with the command service
    UUID) and completes `pair` / `hello` while iOS keeps it connected as a keyboard. Does the HID connection survive the app connecting
    and disconnecting? Does iOS ever drop the HID link when the app opens it? Note the iOS version.
18. **Pointer and keys over Bluetooth.** With AssistiveTouch on, a `move` shows the pointer; `key`, `text` and the consumer usages work; the
    release of a held key on stop, on dead man and when you switch the phone's Bluetooth off. Measure press-to-stop as in item 8.
    Pointer feel: compare the same `move` over USB (profile 0) and Bluetooth (profile 3); try `BRIDGE_BLE_ITVL_MIN/MAX` 9/12 and 12/24 and note the interval iOS granted.
19. **Typing and Shift.** In profile 3 type `Hello World!` (needs `-DBRIDGE_ALLOW_SHIFT=1`): do capitals appear? Repeat in profile 4 on a
    second board. This decides what the app offers (spec 9.7 item 1).
20. **Power-on gesture.** Power up and press the button once in the first 3 s: the LED shows the next profile's blinks; leave it: the profile
    is kept across a power cycle, and `info` byte 4 shows it. Hold the button during power-up: nothing changes. A change from 0 to 3 starts unpaired.
21. **Profile change and the old bond.** After 20, without "Forget This Device": the iPhone must not be able to use the old bond (the board erased it). After forgetting and pairing again,
    all of 16 to 18 work.
22. **Build hash.** `info` bytes 6 to 13 equal `tools/build_hash.py` on the flashed `firmware.bin` and the dev boot log.
23. **Release build, Bluetooth profile.** Flash `esp32s3` (burns KEY5, see section 5), choose profile 3 with the gesture, repeat 16 to 18: no console output,
    a deliberate panic is not needed to check; confirm the board starts `IDLE` after pulling the power while a key is held.
