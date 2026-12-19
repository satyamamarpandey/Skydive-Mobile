# Flashing the HID bridge

You need: the board, a USB cable to a computer, and a computer with Python 3.8 or newer. Nothing here touches the iPhone.
First time: read `HARDWARE.md` sections 4 and 5. If you only want to try the board, use the development build.

## 1. Install the tools (once)

```
python3 -m pip install --user platformio==6.2.0
export PATH="$PATH:$HOME/.local/bin"        # so that `pio` is found
```

The first build downloads and unpacks about 3.5 GB (PlatformIO platform `espressif32 @ 6.9.0` with ESP-IDF 5.3.1 and the
compilers, and the USB component from components.espressif.com). Later builds are offline and take about a minute.
Versions are pinned in `platformio.ini` and `dependencies.lock`.

## 2. Build

```
cd firmware/hid-bridge
pio run -e esp32s3-dev      # development: plain NVS, console on UART, no eFuse written
pio run -e esp32s3          # release: encrypted NVS, silent, -Werror. First boot burns eFuse KEY5 (irreversible).
pio run -e esp32s3-ble-dev  # development, default profile 3: the board starts as a Bluetooth keyboard and mouse
```

The images land in `.pio/build/<env>/` (`bootloader.bin`, `partitions.bin`, `firmware.bin`).
To change the board's pins or profile, add `-D` flags to `build_flags` of the environment, for example
`-DBRIDGE_PIN_LED=38` (DevKitC-1 v1.1) or `-DBRIDGE_PROFILE=1` (keyboard only). See `src/board_config.h`.
Every image contains all six profiles (USB and Bluetooth HID); `BRIDGE_PROFILE` is only the default of a board that has no
stored choice. Profiles: `HARDWARE.md` section 8.
A 4 MB or 16 MB flash board: change `CONFIG_ESPTOOLPY_FLASHSIZE_8MB` in `sdkconfig.defaults` (and `board_upload.flash_size`).

## 3. Put the board in flash mode

The firmware has no serial port on its USB, so the computer cannot reach it while it runs. Two ways:

* **Board with two USB ports (DevKitC-1)**: plug the port labelled **UART** into the computer. That port has its own USB
  to serial chip, which resets the board and flashes it by itself. Nothing to press.
* **Native USB port only** (the **USB** port, or a board with one port): hold **BOOT**, tap **RESET** (or plug the cable in
  while holding BOOT), release BOOT. The board now shows up as a USB serial device (`/dev/ttyACM0`, `/dev/cu.usbmodem*`).
  After flashing, tap RESET to run the firmware.

## 4. Flash

```
pio run -e esp32s3-dev -t upload
# or name the port:  pio run -e esp32s3-dev -t upload --upload-port /dev/ttyACM0
pio device monitor -e esp32s3-dev          # development build only: the log, 115200 baud, on the UART port
```

Expected log of the development build: `bridge: up: fw 0.3.0 build <hash>, profile 0 (composite), paired no, nvs plain (dev)`, then NimBLE messages.

The release build prints nothing at all.

## 4a. Choose the profile, check the build

After a flash the board starts in the default profile (0, or 3 for `esp32s3-ble-dev`). To change it: unplug, plug in, and **press the
button during the first 3 seconds** (the LED blinks the profile number; each press steps to the next; cyan = USB, violet = Bluetooth).
The choice is stored. Do not hold the button while plugging in (GPIO 0 low at reset selects flash mode). Changing between a USB and a
Bluetooth profile erases the pairing, so pair again afterwards (`HARDWARE.md` section 8.4).

To know which build is on a board: `python3 tools/build_hash.py .pio/build/<env>/firmware.bin` prints a 16-digit hash; the board reports the same
digits in `info` (the app shows it in Settings) and the development build logs it at boot.

## 5. Erase everything (back to factory, forgets pairing)

```
pio run -e esp32s3-dev -t erase
```

This does **not** undo the eFuse key of the release build. The pairing secret and the Bluetooth bond are gone after an erase.

## 6. Problems

| Symptom | Likely cause |
|---|---|
| Upload says "Failed to connect" or cannot find a port | The board is not in flash mode (section 3), or a charge-only cable. |
| The board runs but the LED is dark | Wrong LED pin for your board revision: `-DBRIDGE_PIN_LED=38` or `48`. |
| Fast red blinking at start | NVS or radio could not start. Release build on a board whose KEY5 is already used for something else: change `CONFIG_NVS_SEC_HMAC_EFUSE_KEY_ID`. |
| The board does not start after you plugged it in while pressing the stop button | GPIO 0 low at reset selects flash mode. Tap RESET without holding the button. |
| The first build fails to download | The machine needs HTTPS access to `github.com`, `dl.espressif.com`, `registry.platformio.org` and `components.espressif.com`. |
