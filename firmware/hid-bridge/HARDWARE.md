# Updraft HID bridge: hardware

Status: **built, never run on a board.** The firmware compiles for the ESP32-S3 (section 6). Every behaviour that
needs a real board, a real iPhone or a Mac is a hardware test item for the owner (section 7).

## 1. What the board does

It plugs into the iPhone's charging port and shows up as one USB device with a mouse, a keyboard and a consumer-control
key (volume, play/pause, home). It listens on Bluetooth LE for authenticated commands from the Updraft app and turns
them into those USB reports. Nothing else: no Wi-Fi, no screen capture, no memory of sequences, no firmware update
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
| Confirmation pending | white pulse | one press = "yes" for the app, does not stop |
| `PAIRING` | blue double blink; after the app sent its code: the **check number** as white blinks | 60 s window |
| Fault (storage or radio could not start) | red fast blink forever | unplug and plug in again |

Holding the button for **5 seconds** (from any state) opens the 60 s pairing window and **erases** the stored secret
and the Bluetooth bond (one slot). **Pairing check number**: white blinks, tens digit, a pause, ones digit, a longer
pause, repeated. Digit 1 to 9 is that many blinks; digit 0 is one long blink. 42 = four blinks, pause, two blinks.
05 = one long blink, pause, five blinks. The number must equal the one the app shows.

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

Both `pio run -e esp32s3` and `pio run -e esp32s3-dev` build without warnings from our code; flash use is about 0.5 MB
of the 1.5 MB application slot. `make -C firmware/hid-bridge test` runs 215 host tests (no board needed).
What the build proves: the code compiles and links against those versions, the descriptors and tables are well formed
(host tests parse the HID descriptor). What it does not prove: anything about behaviour on a board.

Things you may notice in the image: the Wi-Fi driver cannot be left out of an ESP-IDF 5.3 build (the option is not
configurable), but nothing initialises it and the linker drops it; the only Wi-Fi-named symbols left are the radio
power-domain and PHY helpers that Bluetooth shares. The only OTA-named symbol is a read-only query
(`esp_ota_get_running_partition`) pulled in by the IDF core; the partition table has one application slot and no OTA data partition.

## 7. Hardware test list (owner)

Run these in order on a real board and iPhone; record results in `docs/OWNER-CHECKLIST.md` (not edited by this phase).

1. **Flash and boot.** Flash `esp32s3-dev` (`FLASHING.md`). The serial log shows `up: profile 0, paired no, nvs plain (dev)`.
   The LED is off (IDLE). The board is a USB device with exactly one interface, class HID, no serial port (check with
   `lsusb -v` on a computer or System Information on a Mac).
2. **Power from the iPhone.** Plug into the iPhone. Does the board boot, keep running and keep Bluetooth up for 10 minutes?
   Note the iPhone model, the cable and any adapter; a Lightning iPhone may need a powered adapter.
3. **iPhone sees the devices.** With AssistiveTouch on (Settings, Accessibility, Touch, AssistiveTouch), the iPhone shows a
   pointer when the bridge moves it, and a keyboard report types into the Notes app. This needs commands from a client that
   speaks the protocol: the iPhone controller app (phase I12 onward) or the Android test phone. F2 ships no command-line client.
4. **Pairing window.** Hold the button 5 s: the LED goes blue (double blink). It ends after 60 s untouched (LED off).
5. **Pairing.** With the app in pairing mode: it connects, writes the secret, both show the same check number (zero digit
   test: repeat pairings until a number with a 0 digit appears and check the long blink). A mismatch answer leaves the board unpaired.
6. **Link security.** A generic BLE scanner app (nRF Connect) can connect and bond only inside the pairing window. Outside the
   window a new phone that tries to pair is disconnected. Reading `info` and writing `command` before encryption fails with
   an "insufficient authentication or encryption" error. Check that legacy pairing from a legacy-only central (an old Android
   with Bluetooth 4.0) is refused.
7. **Authentication.** A frame with a wrong MAC is refused with ATT error `0x84`; three in a row disconnect the phone.
   A replayed frame is refused (`0x85`). `hello` works only with the latest `nonce` event.
8. **Stop latency.** Run a long `move`; press the button: the pointer stops, the LED goes red, the app receives `stopped`.
   Measure press to last pointer movement with a phone slow-motion video (target 100 ms; below 200 ms is acceptable for a first pass).
9. **Latch.** In `STOPPED`: reconnecting, re-arming commands and a power cycle must not arm it (power cycle starts `IDLE`).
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
