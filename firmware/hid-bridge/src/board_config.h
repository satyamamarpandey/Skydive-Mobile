/* Board and build configuration. Override any of these with -D in platformio.ini build_flags. */
#ifndef BOARD_CONFIG_H
#define BOARD_CONFIG_H

#include "proto.h"

/* Stop button: active low, internal pull-up, wired to GND. GPIO 0 is the BOOT button on every ESP32-S3 dev board,
 * so the board works with no wiring; an external stop button goes in parallel with it (HARDWARE.md). */
#ifndef BRIDGE_PIN_BUTTON
#define BRIDGE_PIN_BUTTON 0
#endif

/* Status LED. 1 = one WS2812 RGB LED (the DevKitC-1 has one: GPIO 48 on board v1.0, GPIO 38 on v1.1).
 * 0 = a plain LED on BRIDGE_PIN_LED (on for any colour, so the patterns still differ by timing). */
#ifndef BRIDGE_LED_WS2812
#define BRIDGE_LED_WS2812 1
#endif
#ifndef BRIDGE_PIN_LED
#define BRIDGE_PIN_LED 48
#endif
#ifndef BRIDGE_LED_BRIGHTNESS
#define BRIDGE_LED_BRIGHTNESS 40      /* 0..255, applied to the 0..255 pattern colours */
#endif

/* Output profile (shared/spec/hid-bridge-protocol.md section 11). Fixed at power-on, never by a command.
 *   0 composite   1 keyboard_only   2 pointer_only          USB HID device (the cable to the phone)
 *   3 ble_hid     4 ble_keyboard_only   5 ble_pointer_only  Bluetooth HID over GATT (no USB device at all)
 * BRIDGE_PROFILE is the profile of a board that has never had another one chosen. With BRIDGE_PROFILE_SELECT 1 (the
 * default) a button gesture in the first seconds after power-up can change it (HARDWARE.md section 8); the choice is
 * kept in NVS. With 0 the profile is exactly BRIDGE_PROFILE on every start and the gesture window does not exist. */
#ifndef BRIDGE_PROFILE
#define BRIDGE_PROFILE 0
#endif
#if BRIDGE_PROFILE < 0 || BRIDGE_PROFILE > 5
#error "BRIDGE_PROFILE must be 0 to 5"
#endif
#ifndef BRIDGE_PROFILE_SELECT
#define BRIDGE_PROFILE_SELECT 1
#endif
/* Profiles the gesture may choose (bit n = profile n). A bridge that must never be a Bluetooth keyboard can drop 3 to 5: 0x07. */
#ifndef BRIDGE_PROFILE_MASK
#define BRIDGE_PROFILE_MASK 0x3F
#endif

/* Connection interval asked of the iPhone in the BLE HID profiles, in 1.25 ms units (iOS wants min 15 ms, and
 * max at least 15 ms above min: Apple's accessory guidelines). Tune after the pointer test on a real iPhone. */
#ifndef BRIDGE_BLE_ITVL_MIN
#define BRIDGE_BLE_ITVL_MIN 12
#endif
#ifndef BRIDGE_BLE_ITVL_MAX
#define BRIDGE_BLE_ITVL_MAX 24
#endif

/* Shift in typed text: off until the typing test on a real iPhone (spec 9.7 item 1) shows it works. */
#ifndef BRIDGE_ALLOW_SHIFT
#define BRIDGE_ALLOW_SHIFT 0
#endif

#define BRIDGE_FW_MAJOR 0
#define BRIDGE_FW_STRING "0.3.0"
#define BRIDGE_FW_MINOR 3
#define BRIDGE_FW_PATCH 0

/* Main loop period and watchdog (ms). The task watchdog itself is set in sdkconfig (2 s, panic and reboot). */
#define BRIDGE_LOOP_MS          1
#define BRIDGE_STALL_MS         200    /* the independent timer releases everything if the loop is silent this long */
#define BRIDGE_HEARTBEAT_TIMER_MS 100

#endif
