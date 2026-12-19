Board glue for the ESP32-S3 (phase F2). Build: `pio run -e esp32s3-dev` or `-e esp32s3` (see `../HARDWARE.md`, `../FLASHING.md`).

| File | Job |
|---|---|
| `main.c` | `app_main`, the bridge task (button, report pump, event pump, LED), the lock that serialises the core |
| `usb_hid.c` | TinyUSB device: one HID interface, mouse + keyboard + consumer report IDs, strings, profile |
| `ble_cmd.c` | NimBLE GATT server: `command`, `event`, `info`; LE Secure Connections, bonding, pairing window gate |
| `safety.c` | button ISR, WS2812 / plain LED, task watchdog, independent heartbeat timer |
| `secret_nvs.c` | the pairing secret in (encrypted) NVS |
| `board_config.h` | pins, profile, firmware version: override with `-D` in `platformio.ini` |
| `bridge.h` | the few calls the drivers make into `main.c` |

Rules: no decision logic here. Anything that can be decided without hardware lives in `../lib/proto` (`glue*.c`)
and has a host test. Nothing in this directory may mention Wi-Fi, OTA, mass-storage or USB-host APIs
(`.github/workflows/firmware.yml` greps for them).
