/* Session, authentication, command validation and the state machine (10.3 to 10.5). */
#include "proto_internal.h"
#include <string.h>

static int32_t iabs32(int32_t v) { return v < 0 ? -v : v; }
static uint16_t rd16(const uint8_t *b) { return (uint16_t)(b[0] | (b[1] << 8)); }
static uint32_t rd32(const uint8_t *b) { return (uint32_t)b[0] | ((uint32_t)b[1] << 8) | ((uint32_t)b[2] << 16) | ((uint32_t)b[3] << 24); }

void proto_ev_push(proto_t *p, uint8_t code, uint32_t arg)
{
    if (p->ev_count == PROTO_EVENT_QUEUE) {          /* overwrite the oldest; state is always readable */
        p->ev_head = (uint8_t)((p->ev_head + 1u) % PROTO_EVENT_QUEUE);
        p->ev_count--;
        p->ev_overflow++;
    }
    p->events[(p->ev_head + p->ev_count) % PROTO_EVENT_QUEUE].code = code;
    p->events[(p->ev_head + p->ev_count) % PROTO_EVENT_QUEUE].arg = arg;
    p->ev_count++;
}

bool proto_event_pop(proto_t *p, proto_event_t *ev)
{
    if (p->ev_count == 0) return false;
    *ev = p->events[p->ev_head];
    p->ev_head = (uint8_t)((p->ev_head + 1u) % PROTO_EVENT_QUEUE);
    p->ev_count--;
    return true;
}

void proto_init(proto_t *p, proto_profile_t profile, bool allow_shift)
{
    memset(p, 0, sizeof *p);
    p->profile = (uint8_t)profile;
    p->allow_shift = allow_shift;
    p->state = PROTO_ST_IDLE;      /* a power cycle always starts in IDLE (10.5) */
}

void proto_load_secret(proto_t *p, const uint8_t secret[PROTO_SECRET_LEN])
{
    memcpy(p->secret, secret, PROTO_SECRET_LEN);
    p->secret_set = true;
}

void proto_set_nonce(proto_t *p, const uint8_t nonce[PROTO_NONCE_LEN])
{
    memcpy(p->nonce, nonce, PROTO_NONCE_LEN);
    p->nonce_valid = true;
}

void proto_set_pair_code(proto_t *p, uint16_t code)
{
    if (p->state != PROTO_ST_PAIRING || code > PROTO_PAIR_CODE_MAX) return;
    p->pair_code = code;
    p->pair_code_valid = true;
}

proto_state_t proto_state(const proto_t *p) { return p->state; }
const uint8_t *proto_secret(const proto_t *p) { return p->secret_set ? p->secret : NULL; }

proto_led_t proto_led(const proto_t *p)
{
    switch (p->state) {
    case PROTO_ST_ARMED: return p->confirm_pending ? PROTO_LED_WHITE_PULSE : PROTO_LED_GREEN_SLOW;
    case PROTO_ST_HOLD: return p->confirm_pending ? PROTO_LED_WHITE_PULSE : PROTO_LED_AMBER;
    case PROTO_ST_STOPPED: return PROTO_LED_RED;
    case PROTO_ST_PAIRING: return PROTO_LED_BLUE_PAIR;
    default: return PROTO_LED_OFF;
    }
}

static void set_state(proto_t *p, proto_state_t s)
{
    if (p->state != s) {
        p->state = s;
        proto_ev_push(p, PROTO_EV_STATE, (uint32_t)s);
    }
}

static void session_end(proto_t *p)
{
    p->session = false;
    p->confirm_pending = false;
    p->nonce_valid = false;
    proto_ev_push(p, PROTO_EV_NONCE_NEEDED, 0);
}

/* Heartbeat timeout, link loss, drop-link: back to IDLE with everything released. STOPPED and PAIRING keep their state. */
static void lose_session(proto_t *p)
{
    bool active = (p->state == PROTO_ST_ARMED || p->state == PROTO_ST_HOLD);
    if (active) proto_seq_release_all(p);   /* IDLE, STOPPED and PAIRING already hold nothing down */
    session_end(p);
    if (active) set_state(p, PROTO_ST_IDLE);
}

/* Forget the candidate secret and the window's code. */
static void pairing_clear(proto_t *p)
{
    p->pair_pending = false;
    memset(p->pair_secret, 0, sizeof p->pair_secret);
    p->pair_code_valid = false;
    p->pair_code = 0;
    p->pair_extended = false;
}

static void do_stop(proto_t *p)
{
    bool was_pairing = (p->state == PROTO_ST_PAIRING);
    proto_seq_release_all(p);
    p->confirm_pending = false;
    pairing_clear(p);
    if (was_pairing) proto_ev_push(p, PROTO_EV_SECRET_ERASE, 0);   /* the window ends unpaired: a bond made in it goes too */
    set_state(p, PROTO_ST_STOPPED);
    proto_ev_push(p, PROTO_EV_STOPPED, 0);
}

void proto_link_up(proto_t *p, uint32_t now_ms)
{
    (void)now_ms;
    p->bad_frames = 0;
    if (p->state != PROTO_ST_PAIRING) lose_session(p);   /* a new link never inherits a session */
    else { p->session = false; p->nonce_valid = false; proto_ev_push(p, PROTO_EV_NONCE_NEEDED, 0); }
}

void proto_link_down(proto_t *p, uint32_t now_ms)
{
    (void)now_ms;
    p->bad_frames = 0;
    if (p->state == PROTO_ST_PAIRING) {              /* an unconfirmed secret does not survive a disconnect */
        p->pair_pending = false;
        memset(p->pair_secret, 0, sizeof p->pair_secret);
        proto_seq_release_all(p);
        p->session = false;
        p->nonce_valid = false;
    } else {
        lose_session(p);
    }
}

static void pairing_end(proto_t *p)
{
    pairing_clear(p);
    set_state(p, PROTO_ST_IDLE);
    p->nonce_valid = false;
    proto_ev_push(p, PROTO_EV_NONCE_NEEDED, 0);
}

void proto_button(proto_t *p, uint32_t now_ms, proto_btn_t ev)
{
    switch (ev) {
    case PROTO_BTN_PRESS:
    case PROTO_BTN_DOUBLE:
        if (p->state == PROTO_ST_STOPPED) {
            if (ev == PROTO_BTN_DOUBLE) {            /* the only way out of the latch besides the pairing gesture */
                p->session = false;
                p->nonce_valid = false;
                set_state(p, PROTO_ST_IDLE);
                proto_ev_push(p, PROTO_EV_NONCE_NEEDED, 0);
            }
            return;
        }
        if (p->confirm_pending && (p->state == PROTO_ST_ARMED || p->state == PROTO_ST_HOLD)) {
            p->confirm_pending = false;              /* answers the app's request; does not stop */
            p->confirm_cool = true;                  /* and for a while no new request is taken: a second press stops */
            p->confirm_cool_ms = now_ms;
            proto_ev_push(p, PROTO_EV_CONFIRM, p->confirm_id);
            return;
        }
        do_stop(p);
        break;
    case PROTO_BTN_LONG5:
        if (p->state == PROTO_ST_PAIRING) return;
        proto_seq_release_all(p);
        p->session = false;
        p->nonce_valid = false;
        p->confirm_pending = false;
        p->secret_set = false;                       /* one slot: starting a pairing erases the old secret */
        memset(p->secret, 0, sizeof p->secret);
        pairing_clear(p);
        p->pair_start_ms = now_ms;
        proto_ev_push(p, PROTO_EV_SECRET_ERASE, 0);
        set_state(p, PROTO_ST_PAIRING);
        proto_ev_push(p, PROTO_EV_PAIR_RNG_NEEDED, 0);   /* no pair frame is accepted until the glue has set the code */
        break;
    }
}

static void tick(proto_t *p, uint32_t now_ms)
{
    if ((p->state == PROTO_ST_ARMED || p->state == PROTO_ST_HOLD) && p->session &&
        (uint32_t)(now_ms - p->last_rx_ms) >= PROTO_HEARTBEAT_MS) {
        lose_session(p);
    }
    if (p->confirm_pending && (int32_t)(now_ms - p->confirm_deadline_ms) >= 0) {
        p->confirm_pending = false;
        proto_ev_push(p, PROTO_EV_CONFIRM_TIMEOUT, 0);
    }
    if (p->confirm_cool && (uint32_t)(now_ms - p->confirm_cool_ms) >= PROTO_CONFIRM_COOLDOWN_MS) p->confirm_cool = false;
    if (p->state == PROTO_ST_PAIRING && (uint32_t)(now_ms - p->pair_start_ms) >= PROTO_PAIR_WINDOW_MS) {
        proto_ev_push(p, PROTO_EV_SECRET_ERASE, 0);  /* unpaired: whoever bonded in the window loses the bond */
        pairing_end(p);
    }
    if (proto_seq_deadline_passed(p, now_ms) || proto_seq_stalled(p, now_ms)) {
        proto_seq_release_all(p);
        proto_ev_push(p, PROTO_EV_ERROR, PROTO_E_TIMEOUT);
    }
}

void proto_tick(proto_t *p, uint32_t now_ms)
{
    tick(p, now_ms);
}

bool proto_poll(proto_t *p, uint32_t now_ms, proto_report_t *out)
{
    tick(p, now_ms);
    return proto_seq_pop(p, now_ms, out);
}

/* ---------------- command validation ---------------- */

static bool is_motion_op(uint8_t op)
{
    return op == PROTO_OP_MOVE || op == PROTO_OP_BUTTON || op == PROTO_OP_WHEEL || op == PROTO_OP_KEY ||
           op == PROTO_OP_TEXT || op == PROTO_OP_CONSUMER || op == PROTO_OP_HOME;
}

bool proto_profile_valid(uint8_t profile) { return profile < PROTO_PROFILE_COUNT; }
bool proto_profile_has_mouse(uint8_t profile)
{
    return profile == PROTO_PROFILE_COMPOSITE || profile == PROTO_PROFILE_POINTER_ONLY || profile == PROTO_PROFILE_BLE_HID ||
           profile == PROTO_PROFILE_BLE_POINTER_ONLY;
}
bool proto_profile_has_keyboard(uint8_t profile)
{
    return profile == PROTO_PROFILE_COMPOSITE || profile == PROTO_PROFILE_KEYBOARD_ONLY || profile == PROTO_PROFILE_BLE_HID ||
           profile == PROTO_PROFILE_BLE_KEYBOARD_ONLY;
}
static bool profile_has_mouse(const proto_t *p) { return proto_profile_has_mouse(p->profile); }
static bool profile_has_keyboard(const proto_t *p) { return proto_profile_has_keyboard(p->profile); }

static proto_err_t build_job(const proto_t *p, uint8_t op, const uint8_t *pl, size_t n, proto_job_t *j)
{
    memset(j, 0, sizeof *j);
    switch (op) {
    case PROTO_OP_MOVE: {
        int32_t dx, dy;
        uint32_t step, interval;
        if (!profile_has_mouse(p)) return PROTO_E_PROFILE;
        if (n != 6) return PROTO_E_PAYLOAD;
        dx = (int16_t)rd16(pl); dy = (int16_t)rd16(pl + 2);
        step = pl[4] ? pl[4] : PROTO_DEFAULT_STEP;
        interval = pl[5] ? pl[5] : PROTO_DEFAULT_INTERVAL;
        if (step > PROTO_MAX_STEP || interval > PROTO_MAX_INTERVAL_MS) return PROTO_E_RANGE;
        if ((dx == 0 && dy == 0) || iabs32(dx) + iabs32(dy) > PROTO_MAX_MOVE_COUNTS) return PROTO_E_RANGE;
        j->type = PJ_MOVE; j->dx = (int16_t)dx; j->dy = (int16_t)dy;
        j->step = (uint8_t)step; j->interval = (uint8_t)interval;
        j->total = proto_move_report_count(dx, dy, (uint8_t)step);
        return PROTO_OK;
    }
    case PROTO_OP_BUTTON: {
        uint16_t hold;
        if (!profile_has_mouse(p)) return PROTO_E_PROFILE;
        if (n != 4) return PROTO_E_PAYLOAD;
        if (pl[0] < PROTO_BTN_LEFT || pl[0] > PROTO_BTN_MIDDLE) return PROTO_E_PAYLOAD;
        if (pl[1] < PROTO_ACT_DOWN || pl[1] > PROTO_ACT_CLICK) return PROTO_E_PAYLOAD;
        hold = rd16(pl + 2);
        if (hold > PROTO_MAX_HOLD_MS) return PROTO_E_RANGE;
        if (hold != 0 && pl[1] != PROTO_ACT_CLICK) return PROTO_E_PAYLOAD;
        j->type = PJ_BUTTON; j->which = pl[0]; j->action = pl[1]; j->hold_ms = hold;
        j->total = (pl[1] == PROTO_ACT_CLICK) ? 2 : 1;
        return PROTO_OK;
    }
    case PROTO_OP_WHEEL: {
        int32_t dy, dx, m;
        if (!profile_has_mouse(p)) return PROTO_E_PROFILE;
        if (n != 2) return PROTO_E_PAYLOAD;
        dy = (int8_t)pl[0]; dx = (int8_t)pl[1];
        if ((dy == 0 && dx == 0) || iabs32(dy) > PROTO_MAX_WHEEL || iabs32(dx) > PROTO_MAX_WHEEL) return PROTO_E_RANGE;
        m = iabs32(dy) > iabs32(dx) ? iabs32(dy) : iabs32(dx);
        j->type = PJ_WHEEL; j->dy = (int16_t)dy; j->dx = (int16_t)dx; j->total = (uint16_t)m;
        return PROTO_OK;
    }
    case PROTO_OP_KEY:
        if (!profile_has_keyboard(p)) return PROTO_E_PROFILE;
        if (n != 3) return PROTO_E_PAYLOAD;
        if (!proto_usage_valid(pl[1]) || pl[2] < PROTO_ACT_DOWN || pl[2] > PROTO_ACT_CLICK) return PROTO_E_PAYLOAD;
        if ((pl[0] & 0x22u) && !p->allow_shift) return PROTO_E_SHIFT;
        j->type = PJ_KEY; j->mods = pl[0]; j->usage = pl[1]; j->action = pl[2];
        j->total = (pl[2] == PROTO_ACT_CLICK) ? 2 : 1;
        return PROTO_OK;
    case PROTO_OP_TEXT: {
        size_t i;
        uint8_t u;
        bool sh;
        if (!profile_has_keyboard(p)) return PROTO_E_PROFILE;
        if (n == 0) return PROTO_E_PAYLOAD;
        if (n > PROTO_MAX_TEXT) return PROTO_E_RANGE;
        for (i = 0; i < n; i++) {
            if (!proto_keymap_char((char)pl[i], &u, &sh)) return PROTO_E_CHAR;
            if (sh && !p->allow_shift) return PROTO_E_SHIFT;
        }
        j->type = PJ_TEXT; j->len = (uint8_t)n; j->total = (uint16_t)(2u * n);
        memcpy(j->text, pl, n);
        return PROTO_OK;
    }
    case PROTO_OP_CONSUMER:
        if (!profile_has_keyboard(p)) return PROTO_E_PROFILE;
        if (n != 2) return PROTO_E_PAYLOAD;
        if (!proto_consumer_allowed(rd16(pl))) return PROTO_E_RANGE;
        j->type = PJ_CONSUMER; j->cusage = rd16(pl); j->total = 2;
        return PROTO_OK;
    case PROTO_OP_HOME:
        if (!profile_has_mouse(p)) return PROTO_E_PROFILE;
        if (n != 0) return PROTO_E_PAYLOAD;
        j->type = PJ_HOME; j->total = 2u * PROTO_HOME_REPORTS;
        return PROTO_OK;
    default:
        return PROTO_E_OPCODE;
    }
}

static proto_err_t refuse(proto_t *p, proto_err_t e)
{
    proto_ev_push(p, PROTO_EV_ERROR, (uint32_t)e);
    return e;
}

static proto_err_t pairing_fail(proto_t *p, proto_err_t e)
{
    p->secret_set = false;
    memset(p->secret, 0, sizeof p->secret);
    proto_ev_push(p, PROTO_EV_SECRET_ERASE, 0);
    pairing_end(p);
    return e;
}

static proto_err_t handle_pair(proto_t *p, uint32_t now_ms, uint8_t op, uint32_t counter, const uint8_t *buf, size_t len,
                               const uint8_t *pl, size_t n)
{
    uint8_t want[2], acc = 0;
    size_t i;
    if (p->state != PROTO_ST_PAIRING) return PROTO_E_PAIRING;
    if (op == PROTO_OP_PAIR) {
        if (n != PROTO_SECRET_LEN || counter != 0) return PROTO_E_PAYLOAD;
        if (p->pair_pending) return PROTO_E_PAIRING;           /* first writer wins; it still needs the code on the LED */
        if (!p->pair_code_valid) return PROTO_E_PAIRING;       /* no random code (RNG failure): fail closed */
        if (!proto_frame_mac_ok(buf, len, pl)) return PROTO_E_MAC;   /* self-keyed: guards against corruption only */
        for (i = 0; i < PROTO_SECRET_LEN; i++) acc |= pl[i];
        if (acc == 0) return PROTO_E_PAYLOAD;                  /* an all-zero secret is never a pairing */
        memcpy(p->pair_secret, pl, PROTO_SECRET_LEN);
        p->pair_pending = true;
        if (!p->pair_extended) {                               /* time to read four digits: the window restarts, once */
            p->pair_extended = true;
            p->pair_start_ms = now_ms;
        }
        proto_ev_push(p, PROTO_EV_PAIR_CODE, p->pair_code);
        return PROTO_OK;
    }
    /* PAIR_CONFIRM, keyed by the candidate secret, counter 1 */
    if (!p->pair_pending) return PROTO_E_PAIRING;
    if (counter != 1) return PROTO_E_COUNTER;
    if (!proto_frame_mac_ok(buf, len, p->pair_secret)) return PROTO_E_MAC;
    if (n == 1 && pl[0] == 0) {                                /* the app's user cancelled */
        (void)pairing_fail(p, PROTO_OK);
        return PROTO_OK;
    }
    if (n != 3 || pl[0] != 1) return PROTO_E_PAYLOAD;
    /* The code is the proof that whoever sent the secret can see this board's LED. One guess per window: a wrong
     * code ends the window unpaired. Compared in constant time. */
    want[0] = (uint8_t)p->pair_code; want[1] = (uint8_t)(p->pair_code >> 8);
    if (!p->pair_code_valid || !proto_ct_equal(pl + 1, want, 2)) return pairing_fail(p, PROTO_E_PAIRING);
    memcpy(p->secret, p->pair_secret, PROTO_SECRET_LEN);
    p->secret_set = true;
    proto_ev_push(p, PROTO_EV_SECRET_COMMIT, 0);
    pairing_end(p);
    return PROTO_OK;
}

static bool is_strike(proto_err_t e)
{
    return e == PROTO_E_LEN || e == PROTO_E_VERSION || e == PROTO_E_NOSECRET || e == PROTO_E_MAC ||
           e == PROTO_E_COUNTER || e == PROTO_E_NONCE || e == PROTO_E_NOT_ARMED || e == PROTO_E_PAIRING;
}

static proto_err_t rx_inner(proto_t *p, uint32_t now_ms, const uint8_t *buf, size_t len)
{
    uint8_t op;
    uint32_t counter;
    const uint8_t *pl;
    size_t n;
    proto_err_t e;
    proto_job_t job;

    e = proto_frame_parse(buf, len, &op, &counter, &pl, &n);
    if (e != PROTO_OK) return e;

    if (op == PROTO_OP_PAIR || op == PROTO_OP_PAIR_CONFIRM) {
        e = handle_pair(p, now_ms, op, counter, buf, len, pl, n);
        return e;
    }

    /* 1. authenticate */
    if (!p->secret_set || p->state == PROTO_ST_PAIRING) return PROTO_E_NOSECRET;   /* PAIRING has no secret by construction; never arm from it */
    if (!proto_frame_mac_ok(buf, len, p->secret)) return PROTO_E_MAC;

    /* 2. STOPPED refuses every authentic frame; no counter or state is touched (10.5) */
    if (p->state == PROTO_ST_STOPPED) return refuse(p, PROTO_E_STOPPED);

    /* 3. counter */
    if (!p->session) {
        if (op != PROTO_OP_HELLO) return PROTO_E_NOT_ARMED;
        if (!p->nonce_valid) return PROTO_E_NONCE;
        if (counter != proto_ctr0(p->secret, p->nonce) || counter == 0xFFFFFFFFu) return PROTO_E_COUNTER;
        if (n != PROTO_NONCE_LEN || !proto_ct_equal(pl, p->nonce, PROTO_NONCE_LEN)) return PROTO_E_NONCE;
        p->nonce_valid = false;                      /* a nonce answers once */
        p->session = true;
        p->last_counter = counter;
        p->last_rx_ms = now_ms;
        p->bad_frames = 0;
        set_state(p, PROTO_ST_ARMED);
        return PROTO_OK;
    }
    if (counter != p->last_counter + 1u) return PROTO_E_COUNTER;
    if (counter == 0xFFFFFFFFu) {                    /* the last value is never used: the session ends, a new hello is needed */
        lose_session(p);
        return PROTO_E_COUNTER;
    }
    p->last_counter = counter;                       /* any authentic in-order frame consumes its counter */
    p->last_rx_ms = now_ms;
    p->bad_frames = 0;

    /* 4. dispatch */
    switch (op) {
    case PROTO_OP_HELLO:
        e = refuse(p, PROTO_E_SESSION);
        break;
    case PROTO_OP_PING:
        e = (n == 0) ? PROTO_OK : refuse(p, PROTO_E_PAYLOAD);
        break;
    case PROTO_OP_HOLD:
        if (n != 0) { e = refuse(p, PROTO_E_PAYLOAD); break; }
        proto_seq_release_all(p);                    /* HOLD also releases and flushes */
        set_state(p, PROTO_ST_HOLD);
        e = PROTO_OK;
        break;
    case PROTO_OP_RELEASE:
        if (n != 0) { e = refuse(p, PROTO_E_PAYLOAD); break; }
        set_state(p, PROTO_ST_ARMED);
        e = PROTO_OK;
        break;
    case PROTO_OP_RELEASE_ALL:
        if (n != 0) { e = refuse(p, PROTO_E_PAYLOAD); break; }
        proto_seq_release_all(p);
        e = PROTO_OK;
        break;
    case PROTO_OP_EXPECT_CONFIRM: {
        uint32_t t;
        if (n != 6) { e = refuse(p, PROTO_E_PAYLOAD); break; }
        t = rd16(pl + 4);
        if (t == 0 || t > PROTO_CONFIRM_MAX_MS) { e = refuse(p, PROTO_E_RANGE); break; }
        if (p->confirm_pending || p->confirm_cool) { e = refuse(p, PROTO_E_BUSY); break; }
        proto_seq_release_all(p);                    /* nothing moves while the button means "confirm" */
        p->confirm_pending = true;
        p->confirm_id = rd32(pl);
        p->confirm_deadline_ms = now_ms + t;
        e = PROTO_OK;
        break;
    }
    default:
        if (!is_motion_op(op)) { e = refuse(p, PROTO_E_OPCODE); break; }
        if (p->state == PROTO_ST_HOLD || p->confirm_pending) { e = refuse(p, PROTO_E_HOLD); break; }
        e = build_job(p, op, pl, n, &job);
        if (e == PROTO_OK) e = proto_seq_admit(p, now_ms, &job);
        if (e != PROTO_OK) e = refuse(p, e);
        break;
    }
    return e;
}

proto_err_t proto_rx(proto_t *p, uint32_t now_ms, const uint8_t *frame, size_t len)
{
    proto_err_t e = rx_inner(p, now_ms, frame, len);
    bool pairing_op = (len > 1 && frame != NULL && (frame[1] == PROTO_OP_PAIR || frame[1] == PROTO_OP_PAIR_CONFIRM));
    if (is_strike(e) || (pairing_op && e != PROTO_OK)) {
        if (++p->bad_frames >= PROTO_MAX_BAD_FRAMES) {
            p->bad_frames = 0;
            lose_session(p);
            proto_ev_push(p, PROTO_EV_DROP_LINK, 0);
        }
    }
    return e;
}
