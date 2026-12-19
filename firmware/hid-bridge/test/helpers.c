#include "helpers.h"

rig_t R;

size_t rig_frame(uint8_t *out, uint8_t op, uint32_t ctr, const void *payload, size_t n)
{
    return proto_frame_encode(op, ctr, (const uint8_t *)payload, n, VEC_SECRET, out, 200);
}

proto_err_t rig_send_ctr(uint8_t op, uint32_t ctr, const void *payload, size_t n)
{
    uint8_t f[200];
    size_t len = rig_frame(f, op, ctr, payload, n);
    return proto_rx(&R.p, R.now, f, len);
}

proto_err_t rig_send(uint8_t op, const void *payload, size_t n)
{
    proto_err_t e;
    R.ctr++;
    e = rig_send_ctr(op, R.ctr, payload, n);
    if (op == PROTO_OP_PING) R.last_ping = R.now;
    return e;
}

void rig_reset(proto_profile_t profile, bool allow_shift)
{
    memset(&R, 0, sizeof R);
    R.now = 1000;
    proto_init(&R.p, profile, allow_shift);
    proto_load_secret(&R.p, VEC_SECRET);
    proto_link_up(&R.p, R.now);
    proto_set_nonce(&R.p, VEC_NONCE);
}

proto_err_t rig_hello(void)
{
    proto_err_t e = rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, PROTO_NONCE_LEN);
    R.ctr = VEC_CTR0;
    R.last_ping = R.now;
    return e;
}

void rig_armed_with(proto_profile_t profile, bool allow_shift)
{
    rig_reset(profile, allow_shift);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    ev_drain();
}

void rig_armed(void) { rig_armed_with(PROTO_PROFILE_COMPOSITE, false); }

static void keepalive(void)
{
    if ((R.p.state == PROTO_ST_ARMED || R.p.state == PROTO_ST_HOLD) && R.p.session &&
        (uint32_t)(R.now - R.last_ping) >= 400u) {
        (void)rig_send(PROTO_OP_PING, NULL, 0);
    }
}

int rig_run(got_t *out, int max, uint32_t max_ms)
{
    int n = 0;
    uint32_t end = R.now + max_ms;
    proto_report_t r;
    for (;;) {
        keepalive();
        while (proto_poll(&R.p, R.now, &r)) {
            if (out && n < max) { out[n].r = r; out[n].t = R.now; }
            n++;
        }
        if (R.p.ring_count == 0 && R.p.job_count == 0) break;
        if ((int32_t)(R.now - end) >= 0) break;
        R.now++;
    }
    return n;
}

void rig_idle_ms(uint32_t ms)
{
    uint32_t end = R.now + ms;
    proto_report_t r;
    while ((int32_t)(R.now - end) < 0) {
        keepalive();
        while (proto_poll(&R.p, R.now, &r)) {}
        R.now++;
    }
}

int ev_drain(void)
{
    proto_event_t e;
    int n = 0;
    while (proto_event_pop(&R.p, &e)) n++;
    return n;
}

bool ev_seen(uint8_t code, uint32_t *arg)
{
    proto_event_t e;
    bool found = false;
    while (proto_event_pop(&R.p, &e)) {
        if (e.code == code && !found) { found = true; if (arg) *arg = e.arg; }
    }
    return found;
}

int ev_count_code(uint8_t code)
{
    proto_event_t e;
    int n = 0;
    while (proto_event_pop(&R.p, &e)) if (e.code == code) n++;
    return n;
}

size_t rig_confirm_frame(uint8_t *out, const uint8_t secret[PROTO_SECRET_LEN], int match, uint16_t code)
{
    uint8_t pl[3];
    pl[0] = (uint8_t)match; pl[1] = (uint8_t)code; pl[2] = (uint8_t)(code >> 8);
    return proto_frame_encode(PROTO_OP_PAIR_CONFIRM, 1, pl, match ? 3 : 1, secret, out, 200);
}

bool is_neutral(const proto_report_t *r)
{
    return r->buttons == 0 && r->dx == 0 && r->dy == 0 && r->wheel == 0 && r->pan == 0 &&
           r->modifiers == 0 && r->key == 0 && r->usage == 0;
}

proto_err_t send_move(int dx, int dy, unsigned step, unsigned interval)
{
    uint8_t b[6] = {(uint8_t)dx, (uint8_t)(dx >> 8), (uint8_t)dy, (uint8_t)(dy >> 8), (uint8_t)step, (uint8_t)interval};
    return rig_send(PROTO_OP_MOVE, b, 6);
}
proto_err_t send_button(unsigned which, unsigned action, unsigned hold)
{
    uint8_t b[4] = {(uint8_t)which, (uint8_t)action, (uint8_t)hold, (uint8_t)(hold >> 8)};
    return rig_send(PROTO_OP_BUTTON, b, 4);
}
proto_err_t send_wheel(int dy, int dx)
{
    uint8_t b[2] = {(uint8_t)dy, (uint8_t)dx};
    return rig_send(PROTO_OP_WHEEL, b, 2);
}
proto_err_t send_key(unsigned mods, unsigned usage, unsigned action)
{
    uint8_t b[3] = {(uint8_t)mods, (uint8_t)usage, (uint8_t)action};
    return rig_send(PROTO_OP_KEY, b, 3);
}
proto_err_t send_text(const char *s)
{
    return rig_send(PROTO_OP_TEXT, s, strlen(s));
}
proto_err_t send_consumer(unsigned usage)
{
    uint8_t b[2] = {(uint8_t)usage, (uint8_t)(usage >> 8)};
    return rig_send(PROTO_OP_CONSUMER, b, 2);
}
proto_err_t send_expect(uint32_t id, unsigned timeout_ms)
{
    uint8_t b[6] = {(uint8_t)id, (uint8_t)(id >> 8), (uint8_t)(id >> 16), (uint8_t)(id >> 24), (uint8_t)timeout_ms, (uint8_t)(timeout_ms >> 8)};
    return rig_send(PROTO_OP_EXPECT_CONFIRM, b, 6);
}
