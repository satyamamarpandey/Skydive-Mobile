/*
 * Updraft HID bridge: board-independent glue logic (pure C99, no ESP headers, no heap).
 *
 * Everything in here is the decision making that the ESP-IDF code in src/ needs but that does not
 * touch hardware: the stop-button gesture detector, the LED pattern generator, the event dispatcher,
 * the HID report and descriptor builders, the stored-secret blob and the ATT error mapping.
 * The board code in src/ only moves bytes between these functions and real peripherals.
 * Tested on the host: test/test_glue_*.c. Normative protocol: shared/spec/hid-bridge-protocol.md.
 */
#ifndef GLUE_H
#define GLUE_H

#include "proto.h"

/* ------------------------------------------------------------------------------------------------
 * Stop button gestures. Active-low hardware is converted to "level_down" by the caller.
 * The press-down edge is reported at once (no debounce on the way down: stop must be immediate);
 * the release is debounced, which is what keeps contact bounce from producing a phantom second press.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_BTN_RELEASE_DEBOUNCE_MS 25u    /* the level must stay up this long before the button counts as released */
#define GLUE_BTN_DOUBLE_WINDOW_MS    500u   /* second press at most this long after the first */
#define GLUE_BTN_SETTLE_MS           800u   /* a "double" needs a quiet button for this long before its first press */
#define GLUE_BTN_LONG_MS             5000u

typedef struct {
    bool     down;                 /* accepted as pressed, not yet debounced-released */
    bool     up_valid;
    uint32_t up_since_ms;
    uint32_t down_ms;
    bool     long_fired;
    bool     hold_unset;           /* held since boot: the hold is timed from the first feed */
    bool     have_edge;
    uint32_t last_edge_ms;
    bool     first_valid;          /* a first press is waiting for a possible second one */
    bool     first_arms_double;    /* the board was latched and the button had been quiet at that first press */
    uint32_t first_ms;
} glue_btn_t;

/* level_down: the button is down now (for a board whose ISR saw an edge since the last call, pass true even if
 * the level has gone back up: a glitch is still a press). */
void glue_btn_init(glue_btn_t *b, bool level_down);
/* Returns true and sets *out when a gesture is due. latched: proto_state() == PROTO_ST_STOPPED right now.
 * Sequence rules: the first down edge is PRESS. A second down edge within 500 ms is DOUBLE only if the board
 * was already STOPPED at the first press and the button had been quiet for 800 ms before it (so a panicked
 * mash of the button can never unlatch); otherwise it is another PRESS. Holding 5 s after a down edge gives
 * LONG5 once per hold. */
bool glue_btn_feed(glue_btn_t *b, bool level_down, bool latched, uint32_t now_ms, proto_btn_t *out);

/* ------------------------------------------------------------------------------------------------
 * LED patterns. 0..255 per channel (the board scales for brightness).
 * ---------------------------------------------------------------------------------------------- */
typedef struct { uint8_t r, g, b; } glue_rgb_t;

#define GLUE_LED_CODE_DIGITS 4u
typedef struct {
    bool     code_active;
    uint8_t  digit[GLUE_LED_CODE_DIGITS];   /* most significant first */
    uint32_t start_ms;
    bool     select_active;        /* power-on profile selection (phase F3): shows the profile number */
    uint8_t  select_n;             /* blink count = profile + 1 */
    bool     select_ble;
    uint32_t select_start_ms;
} glue_led_t;

void       glue_led_init(glue_led_t *l);
/* Show the pairing code (0000..9999): white blinks, one group per digit (thousands first) with a 1.5 s pause
 * between digits and a 3 s pause before it repeats. A digit 0 is one long blink (about 0.8 s) so it cannot be
 * mistaken for "nothing". The code is a secret of the pairing window: it goes to the LED and nowhere else. */
void       glue_led_code(glue_led_t *l, uint16_t value, uint32_t now_ms);
void       glue_led_code_stop(glue_led_t *l);
uint32_t   glue_led_code_cycle_ms(uint16_t value);
/* Profile selection display (only during the power-on window, before any command can arrive): the profile
 * index + 1 as blinks, cyan for a USB profile, violet for a BLE one, a 1.5 s pause, repeated. Overrides every mode. */
void       glue_led_select(glue_led_t *l, uint8_t profile, uint32_t now_ms);
void       glue_led_select_stop(glue_led_t *l);
glue_rgb_t glue_led_render(const glue_led_t *l, proto_led_t mode, uint32_t now_ms);

/* ------------------------------------------------------------------------------------------------
 * HID: report IDs, report bytes, descriptor per profile.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_RID_MOUSE    1u
#define GLUE_RID_KEYBOARD 2u
#define GLUE_RID_CONSUMER 3u
#define GLUE_HID_MAX_DATA 8u       /* longest report body (keyboard), without the report ID */
#define GLUE_HID_DESC_MAX 160u

bool   glue_hid_profile_has(proto_profile_t profile, proto_rpt_kind_t kind);
/* Body of the report for the USB HID class (the report ID is returned separately). Returns the body length,
 * 0 for an unknown kind. Mouse 5 (buttons, x, y, wheel, pan), keyboard 8 (modifiers, 0, key, 0 x5), consumer 2. */
size_t glue_hid_encode(const proto_report_t *r, uint8_t *rid, uint8_t out[GLUE_HID_MAX_DATA]);
/* Report descriptor for the USB device of a profile; returns its length, 0 if cap is too small or the profile
 * has no USB device (the BLE profiles 3 to 5: they are served by glue_hid_report_map over HID-over-GATT). */
size_t glue_hid_descriptor(proto_profile_t profile, uint8_t *out, size_t cap);
/* The same bytes for any valid profile, USB or BLE: the HID-over-GATT Report Map characteristic of the BLE
 * profiles is byte for byte the descriptor of the USB profile with the same devices (3 = composite,
 * 4 = keyboard_only, 5 = pointer_only), so one set of host-tested descriptors serves both transports. */
size_t glue_hid_report_map(uint8_t profile, uint8_t *out, size_t cap);
/* The all-zero reports that release everything of a profile (one per kind it has, mouse, keyboard, consumer
 * order). Used by the independent failsafe on either transport. Returns how many (0 for an unknown profile). */
size_t glue_neutral_reports(uint8_t profile, proto_report_t out[3]);

/* ------------------------------------------------------------------------------------------------
 * Profiles and transports (phase F3). Profile numbers are the `info` byte 4 (protocol section 11).
 * ---------------------------------------------------------------------------------------------- */
typedef enum { GLUE_XPORT_USB = 0, GLUE_XPORT_BLE = 1 } glue_xport_t;
#define GLUE_PROFILE_MASK_ALL 0x3Fu                /* bit n = profile n may be chosen */
glue_xport_t glue_profile_transport(uint8_t profile);          /* profiles 0..2 USB, 3..5 BLE HID */
const char  *glue_profile_name(uint8_t profile);               /* "composite", ..., "?" for an unknown number */
/* The profile after `cur` (wrapping) whose bit is set in mask; cur itself if mask allows nothing else. */
uint8_t      glue_profile_next(uint8_t cur, uint8_t mask);
/* Changing between these two profiles changes what the iPhone has bonded (its cached GATT table, or whether the
 * board is a Bluetooth keyboard at all), so the bond and the pairing secret are erased: the owner pairs again. */
bool         glue_profile_needs_rebond(uint8_t old_profile, uint8_t new_profile);
/* Stored choice: "PF" profile ~profile (4 bytes). */
#define GLUE_PBLOB_LEN 4u
void         glue_profile_blob_encode(uint8_t profile, uint8_t out[GLUE_PBLOB_LEN]);
bool         glue_profile_blob_decode(const uint8_t *blob, size_t len, uint8_t *profile);

/* Power-on selection window. It runs before USB and the radio are started, so no command can arrive during it.
 * The button is read as a level, debounced: each press (after the button was up for 30 ms) steps to the next
 * allowed profile. The window closes 3 s after the last press (or after the start), at most 15 s in all. A button
 * that is already down at start counts only after it has been released (a held button never changes anything). */
#define GLUE_PSEL_WINDOW_MS   3000u
#define GLUE_PSEL_MAX_MS      15000u
#define GLUE_PSEL_DEBOUNCE_MS 30u
typedef struct {
    uint8_t  profile, mask;
    bool     changed, armed, up_valid;
    uint32_t start_ms, last_ms, up_since_ms;
} glue_psel_t;
void glue_psel_init(glue_psel_t *s, uint8_t profile, uint8_t mask, bool level_down, uint32_t now_ms);
/* Returns true once the window is closed; s->profile is then the choice and s->changed says whether a press moved it. */
bool glue_psel_feed(glue_psel_t *s, bool level_down, uint32_t now_ms);

/* ------------------------------------------------------------------------------------------------
 * HID over GATT (BLE profiles 3 to 5). The board is a Bluetooth keyboard and mouse to the iPhone on the very
 * link that the Updraft app uses for commands (one connection, two roles).
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_HOGP_MAX_REPORTS 4u
#define GLUE_HOGP_INPUT  1u        /* Report Reference descriptor "report type" values */
#define GLUE_HOGP_OUTPUT 2u
typedef struct {
    uint8_t kind;                  /* proto_rpt_kind_t */
    uint8_t report_id;             /* the Report ID in the report map */
    uint8_t type;                  /* GLUE_HOGP_INPUT or GLUE_HOGP_OUTPUT */
    uint8_t len;                   /* body length without the report ID */
} glue_hogp_report_t;
/* The Report characteristics of the HID service for a profile: its input reports, then the keyboard LED output
 * report (the descriptor declares it, so the characteristic must exist). Returns the count, 0 for a USB profile. */
size_t glue_hogp_layout(uint8_t profile, glue_hogp_report_t out[GLUE_HOGP_MAX_REPORTS]);
/* The board may send a report only on an encrypted, bonded link, and only when the host has switched on
 * notifications of every input report of the profile (bit `report_id` of subscribed_mask). */
bool glue_hogp_ready(uint8_t profile, uint8_t subscribed_mask, bool link_ok);
/* GAP appearance and advertised name of a BLE profile (0 and the default name for a USB profile). */
uint16_t     glue_ble_appearance(uint8_t profile);
const char  *glue_ble_name(uint8_t profile);

/* Build hash for `info` (8 bytes): the first 8 bytes of the image's ELF SHA-256 from the application descriptor;
 * if that field is all zero (not stamped), a hash of `fallback` (version and build time) so the field is never
 * blank. Never all zero. */
void glue_build_hash(const uint8_t elf_sha256[32], const char *fallback, uint8_t out[8]);
void glue_build_hash_hex(const uint8_t hash[8], char out[17]);

/* ------------------------------------------------------------------------------------------------
 * Secret blob kept in encrypted NVS: "UDSB" ver pad[3] secret[32] crc32(LE) = 44 bytes.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_BLOB_LEN 44u
uint32_t glue_crc32(const uint8_t *d, size_t n);
void     glue_secret_blob_encode(const uint8_t secret[PROTO_SECRET_LEN], uint8_t out[GLUE_BLOB_LEN]);
/* False for anything that is not exactly a good blob (length, magic, version, padding, CRC, all-zero secret). */
bool     glue_secret_blob_decode(const uint8_t *blob, size_t len, uint8_t secret[PROTO_SECRET_LEN]);

/* ------------------------------------------------------------------------------------------------
 * The stop latch across a reset. STOPPED must not be left by anything but the button, and a reset that is not a
 * power cycle (watchdog, panic, brown-out, software) is not the button: the board keeps a mark in memory that
 * survives such a reset and starts STOPPED again when it finds it. A power cycle (the user unplugged the board)
 * starts IDLE. The mark is written by the bridge task on every loop.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_LATCH_MARK 0x53544F50u                    /* "STOP" */
uint32_t glue_latch_mark(proto_state_t state);         /* the value to keep for this state (0 unless STOPPED) */
bool     glue_latch_restore(uint32_t mark, bool power_on_reset);

/* ------------------------------------------------------------------------------------------------
 * ATT result of a write to `command`: 0 for success, 0x80 + proto_err_t otherwise. 0x80..0x9F is the range the
 * ATT protocol reserves for application errors, so the code cannot be mistaken for a standard ATT error.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_ATT_APP_BASE 0x80u
uint8_t glue_att_code(proto_err_t e);

/* ------------------------------------------------------------------------------------------------
 * Event dispatcher and report pump. The board supplies the operations; this is all the logic.
 * ---------------------------------------------------------------------------------------------- */
typedef struct {
    void *ctx;
    bool (*rng)(void *ctx, uint8_t *buf, size_t n);                    /* hardware random bytes; false on failure */
    void (*notify)(void *ctx, const uint8_t *data, size_t len);        /* notify `event` (dropped if no link) */
    void (*disconnect)(void *ctx);                                     /* drop the central now */
    bool (*secret_store)(void *ctx, const uint8_t secret[PROTO_SECRET_LEN]);   /* encrypted NVS; false on failure */
    void (*secret_erase)(void *ctx);                                   /* erase stored secret and the BLE bond */
    bool (*hid_ready)(void *ctx);                                      /* the USB endpoint can take a report now */
    bool (*hid_send)(void *ctx, const proto_report_t *r);              /* false if the send failed */
} glue_ops_t;

typedef struct {
    proto_t   *p;
    glue_ops_t ops;
    glue_led_t led;
    uint32_t   store_failures;
    uint32_t   rng_failures;
    uint32_t   send_failures;
    uint32_t   reports_sent;
    uint32_t   reports_skipped;    /* neutral reports for a device the profile does not have */
} glue_t;

void glue_init(glue_t *g, proto_t *p, const glue_ops_t *ops);
/* Draw a fresh nonce, give it to the core and notify it, if no session is running. Used when a client
 * enables notifications (a nonce notified before that would be lost). Fails closed: no nonce on rng failure. */
bool glue_issue_nonce(glue_t *g);
/* Draw the pairing code of the open window from the hardware RNG (uniform in 0..9999, by rejection) and give it
 * to the core. Fails closed: without a code the core accepts no pair frame. */
bool glue_issue_pair_code(glue_t *g);
/* Handle every queued core event. Returns how many were handled. */
unsigned glue_pump_events(glue_t *g, uint32_t now_ms);
/* Poll the core and send due reports while the endpoint is ready, at most `max` per call. Returns reports sent. */
unsigned glue_pump_reports(glue_t *g, uint32_t now_ms, unsigned max);

#endif
