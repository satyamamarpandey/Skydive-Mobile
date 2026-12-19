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

typedef struct {
    bool     check_active;
    uint8_t  tens, ones;
    uint32_t start_ms;
} glue_led_t;

void       glue_led_init(glue_led_t *l);
/* Show the pairing check value (0..99): white blinks, tens, pause, ones, long pause, repeated.
 * A digit 0 is one long blink (about 0.8 s) so it cannot be mistaken for "nothing". */
void       glue_led_check(glue_led_t *l, uint8_t value, uint32_t now_ms);
void       glue_led_check_stop(glue_led_t *l);
uint32_t   glue_led_check_cycle_ms(uint8_t value);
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
/* Report descriptor for a profile; returns its length, 0 if cap is too small or the profile has no USB device
 * (BLE-only profile). */
size_t glue_hid_descriptor(proto_profile_t profile, uint8_t *out, size_t cap);

/* ------------------------------------------------------------------------------------------------
 * Secret blob kept in encrypted NVS: "UDSB" ver pad[3] secret[32] crc32(LE) = 44 bytes.
 * ---------------------------------------------------------------------------------------------- */
#define GLUE_BLOB_LEN 44u
uint32_t glue_crc32(const uint8_t *d, size_t n);
void     glue_secret_blob_encode(const uint8_t secret[PROTO_SECRET_LEN], uint8_t out[GLUE_BLOB_LEN]);
/* False for anything that is not exactly a good blob (length, magic, version, padding, CRC, all-zero secret). */
bool     glue_secret_blob_decode(const uint8_t *blob, size_t len, uint8_t secret[PROTO_SECRET_LEN]);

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
/* Handle every queued core event. Returns how many were handled. */
unsigned glue_pump_events(glue_t *g, uint32_t now_ms);
/* Poll the core and send due reports while the endpoint is ready, at most `max` per call. Returns reports sent. */
unsigned glue_pump_reports(glue_t *g, uint32_t now_ms, unsigned max);

#endif
