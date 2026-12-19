/*
 * Updraft HID bridge: protocol core (pure C99, no ESP headers, no heap).
 * Normative text: shared/spec/hid-bridge-protocol.md. Spec: docs/NATIVE-APPS-SPEC.md section 10.
 *
 * Threading: every function must be called from ONE context (the board's main
 * task). The stop-button ISR only sets a flag; the task then calls
 * proto_button() immediately (the 100 ms budget of 10.5 is spent there).
 * Time is a free-running uint32_t millisecond counter; wrap-around is handled.
 */
#ifndef PROTO_H
#define PROTO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* ---- sizes and limits (10.3 and 10.5; the protocol text lists the same numbers) ---- */
#define PROTO_VERSION          1u
#define PROTO_HDR_LEN          6u    /* ver, opcode, counter(4) */
#define PROTO_MAC_LEN          8u
#define PROTO_MAX_FRAME        180u
#define PROTO_MIN_FRAME        (PROTO_HDR_LEN + PROTO_MAC_LEN)
#define PROTO_MAX_PAYLOAD      (PROTO_MAX_FRAME - PROTO_MIN_FRAME)
#define PROTO_SECRET_LEN       32u
#define PROTO_NONCE_LEN        16u
#define PROTO_MAX_BAD_FRAMES   3u
#define PROTO_HEARTBEAT_MS     1500u
#define PROTO_CMD_DEADLINE_MS  3000u
#define PROTO_PAIR_WINDOW_MS   60000u
#define PROTO_CONFIRM_MAX_MS   24000u
#define PROTO_CONFIRM_COOLDOWN_MS 2000u  /* after a press answered a confirmation, no new one for this long: a second press stops */
#define PROTO_PAIR_CODE_DIGITS 4u
#define PROTO_PAIR_CODE_MAX    9999u     /* the pairing code the board shows on its LED: 0000 to 9999 */
#define PROTO_PAIR_CODE_LIMIT  10000u
#define PROTO_MAX_MOVE_COUNTS  4000    /* |dx| + |dy| */
#define PROTO_MAX_STEP         127u
#define PROTO_MAX_INTERVAL_MS  50u
#define PROTO_DEFAULT_STEP     10u
#define PROTO_DEFAULT_INTERVAL 8u
#define PROTO_MAX_HOLD_MS      2000u
#define PROTO_MAX_WHEEL        30
#define PROTO_MAX_TEXT         64u
#define PROTO_RING_LEN         64u   /* report queue */
#define PROTO_JOB_QUEUE        8u    /* commands waiting behind the running one */
#define PROTO_EVENT_QUEUE      16u
#define PROTO_TAP_HOLD_MS      20u
#define PROTO_GAP_MS           8u
#define PROTO_TEXT_PACE_MS     10u
#define PROTO_HOME_REPORTS     25u   /* per axis */
#define PROTO_HOME_STEP        127

typedef enum {
    PROTO_OP_HELLO        = 0x01,
    PROTO_OP_PING         = 0x02,
    PROTO_OP_MOVE         = 0x10,
    PROTO_OP_BUTTON       = 0x11,
    PROTO_OP_WHEEL        = 0x12,
    PROTO_OP_KEY          = 0x13,
    PROTO_OP_TEXT         = 0x14,
    PROTO_OP_CONSUMER     = 0x15,
    PROTO_OP_HOME         = 0x16,
    PROTO_OP_HOLD         = 0x20,
    PROTO_OP_RELEASE      = 0x21,
    PROTO_OP_RELEASE_ALL  = 0x22,
    PROTO_OP_EXPECT_CONFIRM = 0x23,
    PROTO_OP_PAIR         = 0x30,
    PROTO_OP_PAIR_CONFIRM = 0x31
} proto_op_t;

typedef enum {
    PROTO_OK = 0,
    PROTO_E_LEN,        /*  1 frame shorter than 14 or longer than 180 bytes          (strike) */
    PROTO_E_VERSION,    /*  2 unknown protocol version                                (strike) */
    PROTO_E_NOSECRET,   /*  3 no pairing secret stored                                (strike) */
    PROTO_E_MAC,        /*  4 authentication code does not verify                     (strike) */
    PROTO_E_COUNTER,    /*  5 counter is not exactly last + 1 (or hello's fixed one)  (strike) */
    PROTO_E_NONCE,      /*  6 hello without a live nonce, or with a different one     (strike) */
    PROTO_E_NOT_ARMED,  /*  7 no session: only hello is accepted                      (strike) */
    PROTO_E_OPCODE,     /*  8 authentic frame, unknown opcode */
    PROTO_E_PAYLOAD,    /*  9 wrong payload length or an enumeration value not defined */
    PROTO_E_RANGE,      /* 10 a limit of 10.3 is exceeded */
    PROTO_E_HOLD,       /* 11 state HOLD: motion, button, key commands refused */
    PROTO_E_STOPPED,    /* 12 state STOPPED: everything refused */
    PROTO_E_BUSY,       /* 13 command queue full, or a confirmation is already pending */
    PROTO_E_SHIFT,      /* 14 Shift requested in a profile that does not allow it */
    PROTO_E_CHAR,       /* 15 text contains a character that has no key */
    PROTO_E_PROFILE,    /* 16 the command needs a device the profile does not have */
    PROTO_E_SESSION,    /* 17 hello inside a running session */
    PROTO_E_PAIRING,    /* 18 pairing frame outside the pairing window, one already pending, or a wrong pairing code */
    PROTO_E_TIMEOUT     /* 19 (event only) a command ran past 3 s and was dropped */
} proto_err_t;

typedef enum {
    PROTO_ST_IDLE = 0,
    PROTO_ST_ARMED,
    PROTO_ST_HOLD,
    PROTO_ST_STOPPED,
    PROTO_ST_PAIRING
} proto_state_t;

typedef enum {
    PROTO_BTN_PRESS = 1,   /* a press (on the press-down edge: stop must be immediate) */
    PROTO_BTN_DOUBLE,      /* a double press */
    PROTO_BTN_LONG5        /* held for 5 s */
} proto_btn_t;

typedef enum {
    PROTO_LED_OFF = 0, PROTO_LED_GREEN_SLOW, PROTO_LED_AMBER, PROTO_LED_RED,
    PROTO_LED_BLUE_PAIR, PROTO_LED_WHITE_PULSE
} proto_led_t;

typedef enum {
    PROTO_PROFILE_COMPOSITE = 0,
    PROTO_PROFILE_KEYBOARD_ONLY,
    PROTO_PROFILE_POINTER_ONLY,
    PROTO_PROFILE_BLE_HID,           /* 3: mouse + keyboard + consumer over HID-over-GATT (phase F3) */
    PROTO_PROFILE_BLE_KEYBOARD_ONLY, /* 4: keyboard + consumer over HID-over-GATT (types Shift correctly on iPhone) */
    PROTO_PROFILE_BLE_POINTER_ONLY   /* 5: mouse over HID-over-GATT */
} proto_profile_t;
#define PROTO_PROFILE_COUNT 6u

typedef enum { PROTO_BTN_LEFT = 1, PROTO_BTN_RIGHT = 2, PROTO_BTN_MIDDLE = 3 } proto_mouse_btn_t;
typedef enum { PROTO_ACT_DOWN = 1, PROTO_ACT_UP = 2, PROTO_ACT_CLICK = 3 } proto_action_t;

/* Events. Wire events (0x01..0x07) are notified as ver|code|data; local events (0x80..) never leave the board. */
typedef enum {
    PROTO_EV_STATE = 0x01,           /* arg = proto_state_t */
    PROTO_EV_STOPPED = 0x02,
    PROTO_EV_CONFIRM = 0x03,         /* arg = request id */
    PROTO_EV_QUEUE_EMPTY = 0x04,
    PROTO_EV_ERROR = 0x05,           /* arg = proto_err_t (authentic frame refused, or PROTO_E_TIMEOUT) */
    PROTO_EV_NONCE_NEEDED = 0x06,    /* glue: draw 16 random bytes, proto_set_nonce(), notify them (wire nonce event) */
    PROTO_EV_CONFIRM_TIMEOUT = 0x07,
    PROTO_EV_DROP_LINK = 0x80,       /* glue: disconnect the central now */
    PROTO_EV_SECRET_COMMIT = 0x81,   /* glue: write proto_secret() to encrypted NVS */
    PROTO_EV_SECRET_ERASE = 0x82,    /* glue: erase the stored secret */
    PROTO_EV_PAIR_CODE = 0x83,       /* glue: blink arg (0..9999) as four digits; only someone who sees the LED can confirm */
    PROTO_EV_PAIR_RNG_NEEDED = 0x84  /* glue: draw a uniform random code 0..9999 and call proto_set_pair_code() */
} proto_ev_code_t;

typedef struct { uint8_t code; uint32_t arg; } proto_event_t;

typedef enum { PROTO_RPT_MOUSE = 1, PROTO_RPT_KEYBOARD, PROTO_RPT_CONSUMER } proto_rpt_kind_t;

typedef struct {
    uint8_t  kind;
    uint8_t  buttons;     /* mouse: bit0 left, bit1 right, bit2 middle */
    int8_t   dx, dy, wheel, pan;
    uint8_t  modifiers;   /* keyboard */
    uint8_t  key;         /* keyboard usage, 0 = none */
    uint16_t usage;       /* consumer usage, 0 = none */
} proto_report_t;

/* ---- internal job and ring types (public so the context can live in static memory) ---- */
typedef enum { PJ_NONE = 0, PJ_MOVE, PJ_BUTTON, PJ_WHEEL, PJ_KEY, PJ_TEXT, PJ_CONSUMER, PJ_HOME } proto_job_type_t;

typedef struct {
    uint8_t  type;
    uint8_t  step, interval;       /* move */
    int16_t  dx, dy;               /* move, wheel (dy, dx as counts) */
    uint16_t total;                /* reports this job expands to */
    uint16_t next;                 /* next report index to generate */
    uint16_t hold_ms;
    uint8_t  which, action;        /* button; key action */
    uint8_t  mods, usage;          /* key */
    uint16_t cusage;               /* consumer */
    uint8_t  len;
    char     text[PROTO_MAX_TEXT];
} proto_job_t;

#define PROTO_RF_FIRST  1u
#define PROTO_RF_LAST   2u
#define PROTO_RF_URGENT 4u
typedef struct { proto_report_t r; uint16_t delay_ms; uint8_t flags; } proto_ring_entry_t;

typedef struct {
    /* configuration */
    uint8_t profile;
    bool    allow_shift;
    /* state machine */
    proto_state_t state;
    bool     secret_set;
    uint8_t  secret[PROTO_SECRET_LEN];
    bool     pair_pending;
    uint8_t  pair_secret[PROTO_SECRET_LEN];
    uint32_t pair_start_ms;
    bool     pair_code_valid;      /* the glue supplied this window's random code */
    bool     pair_extended;        /* the window was restarted once by an accepted pair frame */
    uint16_t pair_code;
    /* link and session */
    bool     nonce_valid;
    uint8_t  nonce[PROTO_NONCE_LEN];
    bool     session;
    uint32_t last_counter;
    uint32_t last_rx_ms;
    uint8_t  bad_frames;
    /* confirmation */
    bool     confirm_pending;
    uint32_t confirm_id;
    uint32_t confirm_deadline_ms;
    bool     confirm_cool;         /* a press answered a confirmation less than PROTO_CONFIRM_COOLDOWN_MS ago */
    uint32_t confirm_cool_ms;
    /* sequencer */
    proto_job_t jobs[PROTO_JOB_QUEUE];       /* [0] is the one being expanded */
    uint8_t  job_count;
    proto_ring_entry_t ring[PROTO_RING_LEN];
    uint8_t  ring_head, ring_count;
    uint32_t next_due_ms;
    bool     job_active;
    uint32_t job_start_ms;
    bool     stall_valid;          /* a report is due and has not been taken since stall_since_ms */
    uint32_t stall_since_ms;
    bool     busy;                 /* something was queued since the last queue-empty event */
    uint8_t  held_buttons, held_mods, held_key;
    uint16_t held_usage;
    /* events */
    proto_event_t events[PROTO_EVENT_QUEUE];
    uint8_t  ev_head, ev_count;
    uint32_t ev_overflow;
} proto_t;

/* ---- crypto (proto_crypto.c) ---- */
void     proto_hmac_sha256(const uint8_t *key, size_t klen, const uint8_t *msg, size_t mlen, uint8_t out[32]);
bool     proto_ct_equal(const uint8_t *a, const uint8_t *b, size_t n);   /* constant time over n */
uint32_t proto_ctr0(const uint8_t secret[PROTO_SECRET_LEN], const uint8_t nonce[PROTO_NONCE_LEN]);

/* ---- codec (proto_codec.c) ---- */
/* Build a frame; returns its length, or 0 if payload too long / cap too small. */
size_t   proto_frame_encode(uint8_t opcode, uint32_t counter, const uint8_t *payload, size_t plen,
                            const uint8_t secret[PROTO_SECRET_LEN], uint8_t *out, size_t cap);
/* Parse the header without authenticating. Returns PROTO_OK, PROTO_E_LEN or PROTO_E_VERSION. */
proto_err_t proto_frame_parse(const uint8_t *buf, size_t len, uint8_t *opcode, uint32_t *counter,
                              const uint8_t **payload, size_t *plen);
/* True when the trailing MAC verifies under the key (constant time). Call after proto_frame_parse. */
bool     proto_frame_mac_ok(const uint8_t *buf, size_t len, const uint8_t key[PROTO_SECRET_LEN]);
/* Board to app. Returns length, 0 for local events or if cap is too small. nonce is used by PROTO_EV_NONCE_NEEDED only. */
size_t   proto_event_encode(const proto_event_t *ev, const uint8_t nonce[PROTO_NONCE_LEN], uint8_t *out, size_t cap);
size_t   proto_info_encode(const proto_t *p, const uint8_t fw[3], const uint8_t build_hash[8], uint8_t out[14]);
#define  PROTO_INFO_LEN 14u

/* ---- profiles (proto_core.c): which report kinds a profile has. False for an unknown profile. ---- */
bool     proto_profile_valid(uint8_t profile);
bool     proto_profile_has_mouse(uint8_t profile);
bool     proto_profile_has_keyboard(uint8_t profile);    /* keyboard and consumer control go together */

/* ---- key map (proto_keymap.c) ---- */
bool     proto_keymap_char(char c, uint8_t *usage, bool *shift);
bool     proto_consumer_allowed(uint16_t usage);
bool     proto_usage_valid(uint8_t usage);

/* ---- splitter helpers (proto_seq.c) ---- */
uint16_t proto_move_report_count(int32_t dx, int32_t dy, uint8_t step);
int32_t  proto_move_delta(int32_t d, uint32_t n, uint32_t i);   /* component of report i (0-based) of n */

/* ---- core (proto_core.c, proto_seq.c) ---- */
void     proto_init(proto_t *p, proto_profile_t profile, bool allow_shift);
void     proto_load_secret(proto_t *p, const uint8_t secret[PROTO_SECRET_LEN]);   /* from NVS at boot */
void     proto_set_nonce(proto_t *p, const uint8_t nonce[PROTO_NONCE_LEN]);
/* The pairing code of the open window (answer to PROTO_EV_PAIR_RNG_NEEDED). Must be uniform in 0..9999 and come
 * from the hardware RNG. Ignored outside PAIRING or when out of range. Without it no pair frame is accepted. */
void     proto_set_pair_code(proto_t *p, uint16_t code);
void     proto_link_up(proto_t *p, uint32_t now_ms);
void     proto_link_down(proto_t *p, uint32_t now_ms);
proto_err_t proto_rx(proto_t *p, uint32_t now_ms, const uint8_t *frame, size_t len);
void     proto_button(proto_t *p, uint32_t now_ms, proto_btn_t ev);
/* Run the timers only (heartbeat, confirmation, pairing window, command deadline), without taking a report.
 * The board calls this every loop, even while its USB endpoint is busy. Calling it before proto_poll is harmless. */
void     proto_tick(proto_t *p, uint32_t now_ms);
/* Run timers, then produce the next due report. Returns true and fills *out when a report must be sent now. */
bool     proto_poll(proto_t *p, uint32_t now_ms, proto_report_t *out);
bool     proto_event_pop(proto_t *p, proto_event_t *ev);
proto_state_t proto_state(const proto_t *p);
proto_led_t   proto_led(const proto_t *p);
const uint8_t *proto_secret(const proto_t *p);   /* NULL when none */

#endif
