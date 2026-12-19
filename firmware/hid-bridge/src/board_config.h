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

/* USB profile (shared/spec/hid-bridge-protocol.md section 11). Fixed at build time, never by a command.
 * 0 composite, 1 keyboard_only, 2 pointer_only. 3 (BLE HID) is phase F3 and is refused at compile time. */
#ifndef BRIDGE_PROFILE
#define BRIDGE_PROFILE 0
#endif
#if BRIDGE_PROFILE < 0 || BRIDGE_PROFILE > 2
#error "BRIDGE_PROFILE must be 0, 1 or 2 (3 = BLE HID arrives with phase F3)"
#endif

/* Shift in typed text: off until the typing test on a real iPhone (spec 9.7 item 1) shows it works. */
#ifndef BRIDGE_ALLOW_SHIFT
#define BRIDGE_ALLOW_SHIFT 0
#endif

#define BRIDGE_FW_MAJOR 0
#define BRIDGE_FW_MINOR 2
#define BRIDGE_FW_PATCH 0

/* Main loop period and watchdog (ms). The task watchdog itself is set in sdkconfig (2 s, panic and reboot). */
#define BRIDGE_LOOP_MS          1
#define BRIDGE_STALL_MS         200    /* the independent timer releases everything if the loop is silent this long */
#define BRIDGE_HEARTBEAT_TIMER_MS 100

#endif
