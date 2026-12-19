/* Security review regressions (phases F1 to F3). Each group is an attack that worked before its fix.
 * Protocol text: shared/spec/hid-bridge-protocol.md sections 4.10, 4.11, 5, 9 and 14 (decisions 22 to 26). */
#include "helpers.h"
#include "glue.h"

static void press(void) { proto_button(&R.p, R.now, PROTO_BTN_PRESS); }
/* the 5 s hold, and the glue's answer to PROTO_EV_PAIR_RNG_NEEDED */
static void long5(void) { proto_button(&R.p, R.now, PROTO_BTN_LONG5); proto_set_pair_code(&R.p, VEC_PAIR_CODE); }
static proto_err_t confirm(const uint8_t *secret, int match, uint16_t code)
{
    uint8_t f[200];
    size_t n = rig_confirm_frame(f, secret, match, code);
    return proto_rx(&R.p, R.now, f, n);
}

/* ---- S1: whoever writes `pair` first must not be able to commit the secret without seeing the board's LED ----
 * The attacker is another app on the same iPhone (iOS shares the bond) or a radio nearby that bonded in the window.
 * It knows its own secret, so it can key both pairing frames. Before the fix `pair_confirm(1)` from the same
 * writer committed at once; the check value was derived from the secret, so the attacker knew it too. */
static void test_a_racing_writer_cannot_commit_its_own_secret_by_confirming_it_itself(void)
{
    static const uint8_t yes[1] = { 1 };
    uint8_t f[200]; size_t n;
    rig_armed();
    long5(); ev_drain();
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    n = proto_frame_encode(PROTO_OP_PAIR_CONFIRM, 1, yes, sizeof yes, VEC_SECRET2, f, sizeof f);   /* the version 1 "match" */
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_NULL(proto_secret(&R.p));
    TEST_ASSERT_FALSE(ev_seen(PROTO_EV_SECRET_COMMIT, NULL));
}

static void test_a_wrong_code_ends_the_window_unpaired_so_there_is_one_guess_per_button_hold(void)
{
    rig_armed();
    long5(); ev_drain();
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_CONFIRM_WRONG_CODE, sizeof VEC_CONFIRM_WRONG_CODE));
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_NULL(proto_secret(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));                 /* secret and bond go; the link is dropped */
    /* no second guess, and no second candidate, until the button is held again */
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_NULL(proto_secret(&R.p));
    TEST_ASSERT_FALSE(R.p.pair_code_valid);
}

static void test_only_the_exact_code_commits_over_all_ten_thousand(void)
{
    unsigned guess, committed = 0;
    for (guess = 0; guess <= PROTO_PAIR_CODE_MAX; guess++) {
        rig_reset(PROTO_PROFILE_COMPOSITE, false);
        long5();
        (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
        (void)confirm(VEC_SECRET2, 1, (uint16_t)guess);
        if (proto_secret(&R.p)) { committed++; TEST_ASSERT_EQUAL(VEC_PAIR_CODE, guess); }
        TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    }
    TEST_ASSERT_EQUAL(1, committed);
}

static void test_a_code_above_9999_never_commits(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, confirm(VEC_SECRET2, 1, (uint16_t)(VEC_PAIR_CODE + 10000)));
    TEST_ASSERT_NULL(proto_secret(&R.p));
}

static void test_without_a_random_code_no_pair_frame_is_taken(void)
{
    rig_armed();
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);                             /* the glue's RNG failed: no code */
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_FALSE(R.p.pair_pending);
}

static void test_the_code_is_only_taken_in_the_window_and_in_range(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    proto_set_pair_code(&R.p, 1234);
    TEST_ASSERT_FALSE(R.p.pair_code_valid);                                 /* not PAIRING */
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    proto_set_pair_code(&R.p, 10000);
    TEST_ASSERT_FALSE(R.p.pair_code_valid);
    proto_set_pair_code(&R.p, 9999);
    TEST_ASSERT_TRUE(R.p.pair_code_valid);
}

static void test_the_code_is_forgotten_when_the_window_ends_any_way(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5(); press();
    TEST_ASSERT_FALSE(R.p.pair_code_valid); TEST_ASSERT_EQUAL(0, R.p.pair_code);
    long5(); R.now += PROTO_PAIR_WINDOW_MS; proto_tick(&R.p, R.now);
    TEST_ASSERT_FALSE(R.p.pair_code_valid); TEST_ASSERT_EQUAL(0, R.p.pair_code);
    long5(); (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_FALSE(R.p.pair_code_valid); TEST_ASSERT_EQUAL(0, R.p.pair_code);
}

static void test_the_code_event_is_local_and_never_encodes_for_the_wire(void)
{
    proto_event_t e; uint8_t out[32];
    e.code = PROTO_EV_PAIR_CODE; e.arg = VEC_PAIR_CODE;
    TEST_ASSERT_EQUAL(0, proto_event_encode(&e, NULL, out, sizeof out));
    e.code = PROTO_EV_PAIR_RNG_NEEDED; e.arg = 0;
    TEST_ASSERT_EQUAL(0, proto_event_encode(&e, NULL, out, sizeof out));
}

static void test_an_accepted_pair_frame_restarts_the_window_once_and_only_once(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    R.now += 50000;
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    R.now += 50000; proto_tick(&R.p, R.now);                                /* 100 s after the hold: still open */
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    proto_link_down(&R.p, R.now); proto_link_up(&R.p, R.now);               /* candidate dropped; a second pair frame */
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    R.now += 10000; proto_tick(&R.p, R.now);                                /* 60 s after the first pair frame: closed */
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_NULL(proto_secret(&R.p));
}

static void test_an_all_zero_secret_is_not_a_pairing(void)
{
    uint8_t z[32] = {0}, f[200]; size_t n;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    n = proto_frame_encode(PROTO_OP_PAIR, 0, z, sizeof z, z, f, sizeof f);
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_FALSE(R.p.pair_pending);
}

/* the glue draws the code: uniform by rejection, fail closed */
static uint32_t s_rng_words[8]; static int s_rng_n, s_rng_at; static bool s_rng_ok;
static bool g_rng(void *c, uint8_t *b, size_t n)
{
    uint32_t v;
    (void)c;
    if (!s_rng_ok) return false;
    if (n != 4) { memset(b, 0x5A, n); return true; }                        /* a nonce */
    v = s_rng_at < s_rng_n ? s_rng_words[s_rng_at++] : 0;
    b[0] = (uint8_t)v; b[1] = (uint8_t)(v >> 8); b[2] = (uint8_t)(v >> 16); b[3] = (uint8_t)(v >> 24);
    return true;
}
static glue_t G;
static void glue_rig(void)
{
    glue_ops_t ops;
    memset(&ops, 0, sizeof ops);
    ops.rng = g_rng;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    glue_init(&G, &R.p, &ops);
    s_rng_ok = true; s_rng_at = 0; s_rng_n = 0;
}

static void test_glue_draws_the_code_without_modulo_bias(void)
{
    glue_rig();
    s_rng_words[0] = 0xFFFFFFFFu; s_rng_words[1] = 4294960000u;             /* both in the biased tail: drawn again */
    s_rng_words[2] = 4294959999u; s_rng_n = 3;                              /* the largest value that is kept */
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_TRUE(R.p.pair_code_valid);
    TEST_ASSERT_EQUAL(9999, R.p.pair_code);
    TEST_ASSERT_EQUAL(3, s_rng_at);
}

static void test_glue_draws_a_new_code_for_every_window(void)
{
    glue_rig();
    s_rng_words[0] = 1234; s_rng_words[1] = 15678; s_rng_n = 2;
    proto_button(&R.p, R.now, PROTO_BTN_LONG5); (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(1234, R.p.pair_code);
    R.now += PROTO_PAIR_WINDOW_MS; proto_tick(&R.p, R.now); (void)glue_pump_events(&G, R.now);
    proto_button(&R.p, R.now, PROTO_BTN_LONG5); (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(5678, R.p.pair_code);
}

static void test_glue_rng_failure_means_no_pairing_at_all(void)
{
    glue_rig();
    s_rng_ok = false;
    proto_button(&R.p, R.now, PROTO_BTN_LONG5); (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_FALSE(R.p.pair_code_valid);
    TEST_ASSERT_TRUE(G.rng_failures >= 1);
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_FALSE(glue_issue_pair_code(&G));
}

static void test_glue_issues_no_code_outside_the_window(void)
{
    glue_rig();
    s_rng_words[0] = 42; s_rng_n = 1;
    TEST_ASSERT_FALSE(glue_issue_pair_code(&G));
    TEST_ASSERT_FALSE(R.p.pair_code_valid);
    TEST_ASSERT_EQUAL(0, s_rng_at);
}

/* ---- S2: the app must not be able to switch the stop button off with expect_confirm (H2) ----
 * Before the fix a press with a request pending only answered the request, a new request could follow at once, and
 * commands kept running meanwhile: an app holding the session could make every press a "confirm". */
static void test_two_presses_stop_even_if_the_app_rearms_the_confirmation_in_between(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(1, 24000));
    press();                                             /* answers request 1 */
    TEST_ASSERT_EQUAL(PROTO_E_BUSY, send_expect(2, 24000));   /* a hostile app asks again at once */
    R.now += 150;
    press();                                             /* the user's second press */
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_a_second_press_stops_at_any_moment_of_the_cooldown(void)
{
    uint32_t gap;
    for (gap = 0; gap < PROTO_CONFIRM_COOLDOWN_MS; gap += 37) {
        uint32_t t;
        rig_armed();
        (void)send_expect(1, 24000);
        press();
        for (t = 0; t < gap; t++) {                      /* the app tries to re-arm on every millisecond */
            (void)send_expect(2 + t, 24000);
            proto_tick(&R.p, R.now);
            R.now++;
        }
        (void)send_expect(77, 24000);
        press();
        TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    }
}

static void test_a_new_confirmation_is_possible_after_the_cooldown(void)
{
    rig_armed();
    (void)send_expect(1, 5000);
    press();
    R.now += PROTO_CONFIRM_COOLDOWN_MS - 1; (void)rig_send(PROTO_OP_PING, NULL, 0); proto_tick(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_E_BUSY, send_expect(2, 5000));
    R.now += 1; proto_tick(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(3, 5000));
    TEST_ASSERT_EQUAL(PROTO_LED_WHITE_PULSE, proto_led(&R.p));
}

static void test_nothing_moves_while_a_confirmation_is_pending(void)
{
    got_t g[16]; int n, i;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_DOWN, 0));
    rig_run(NULL, 0, 100);
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(100, 0, 0, 0));          /* in flight when the request arrives */
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(9, 5000));             /* releases the held button, drops the move */
    TEST_ASSERT_EQUAL(PROTO_E_HOLD, send_move(50, 50, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_E_HOLD, send_text("a"));
    TEST_ASSERT_EQUAL(PROTO_E_HOLD, send_button(1, PROTO_ACT_DOWN, 0));
    n = rig_run(g, 16, 500);
    TEST_ASSERT_EQUAL(3, n);
    for (i = 0; i < n; i++) TEST_ASSERT_TRUE(is_neutral(&g[i].r));
    TEST_ASSERT_TRUE(R.p.confirm_pending);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    press();                                                        /* answered: the app may move again */
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(5, 0, 0, 0));
}

/* ---- S3: input that could not be sent must not play later ----
 * Before the fix a command that never got its first report out (USB not mounted or suspended, BLE HID host not
 * subscribed) stayed queued for as long as the session was kept alive, and was typed whenever the output came back. */
static void not_ready_ms(uint32_t ms)
{
    uint32_t t;
    for (t = 0; t < ms; t++) {                            /* the glue runs the timers but may not take a report */
        if (t % 400 == 0) (void)rig_send(PROTO_OP_PING, NULL, 0);
        proto_tick(&R.p, R.now);
        R.now++;
    }
}
static int drain_counting_input(void)
{
    proto_report_t r; int moved = 0; uint32_t t;
    for (t = 0; t < 2000; t++) {
        if (t % 400 == 0) (void)rig_send(PROTO_OP_PING, NULL, 0);
        while (proto_poll(&R.p, R.now, &r)) if (!is_neutral(&r)) moved++;
        R.now++;
    }
    return moved;
}

static void test_reports_that_could_not_leave_for_three_seconds_are_dropped_not_played_later(void)
{
    uint32_t err = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("abc"));
    not_ready_ms(PROTO_CMD_DEADLINE_MS + 5);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_ERROR, &err));
    TEST_ASSERT_EQUAL(PROTO_E_TIMEOUT, err);
    TEST_ASSERT_EQUAL(0, drain_counting_input());
}

static void test_a_short_wait_for_the_output_loses_nothing(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("abc"));
    not_ready_ms(PROTO_CMD_DEADLINE_MS - 5);
    TEST_ASSERT_EQUAL(3, drain_counting_input());         /* three key-down reports */
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_ERROR));
}

static void test_a_command_queued_behind_stuck_release_reports_is_dropped_too(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_RELEASE_ALL, NULL, 0));   /* three urgent neutral reports, not taken */
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("x"));
    not_ready_ms(PROTO_CMD_DEADLINE_MS + 5);
    TEST_ASSERT_EQUAL(0, drain_counting_input());
}

static void test_the_release_reports_of_a_stop_wait_for_the_output_as_long_as_it_takes(void)
{
    proto_report_t r; int n = 0; uint32_t t;
    rig_armed();
    (void)send_button(1, PROTO_ACT_DOWN, 0);
    press();
    for (t = 0; t < 20000; t++) { proto_tick(&R.p, R.now); R.now++; }
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); n++; }
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_ERROR));
}

/* ---- S4: a pairing that does not complete leaves no Bluetooth bond behind ----
 * Before the fix a device that bonded in the window and never wrote `pair` kept its bond after the timeout or a
 * stop press, and with it the `info` characteristic, the event stream and the only bond slot. */
static void test_a_pairing_window_that_times_out_erases_the_bond_made_in_it(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5(); ev_drain();
    R.now += PROTO_PAIR_WINDOW_MS;
    proto_tick(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));
}

static void test_a_press_in_the_pairing_window_erases_the_bond_made_in_it(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5(); ev_drain();
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));
}

static void test_a_stop_outside_the_window_erases_nothing(void)
{
    rig_armed();
    press();
    TEST_ASSERT_FALSE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));
    TEST_ASSERT_NOT_NULL(proto_secret(&R.p));
}

/* ---- S5: STOPPED survives a reset that is not a power cycle ----
 * Before the fix every reset started IDLE, so anything that could make the board reset (watchdog, panic, brown-out)
 * released the latch for the app, which only needs a new hello. */
static void test_the_latch_mark_is_kept_only_for_stopped(void)
{
    TEST_ASSERT_EQUAL_HEX32(GLUE_LATCH_MARK, glue_latch_mark(PROTO_ST_STOPPED));
    TEST_ASSERT_EQUAL_HEX32(0, glue_latch_mark(PROTO_ST_IDLE));
    TEST_ASSERT_EQUAL_HEX32(0, glue_latch_mark(PROTO_ST_ARMED));
    TEST_ASSERT_EQUAL_HEX32(0, glue_latch_mark(PROTO_ST_HOLD));
    TEST_ASSERT_EQUAL_HEX32(0, glue_latch_mark(PROTO_ST_PAIRING));
}

static void test_a_reset_restores_the_latch_and_a_power_cycle_does_not(void)
{
    TEST_ASSERT_TRUE(glue_latch_restore(GLUE_LATCH_MARK, false));
    TEST_ASSERT_FALSE(glue_latch_restore(GLUE_LATCH_MARK, true));          /* unplugging is a physical act */
    TEST_ASSERT_FALSE(glue_latch_restore(0, false));
    TEST_ASSERT_FALSE(glue_latch_restore(0xFFFFFFFFu, false));             /* uninitialised memory is not the mark */
    TEST_ASSERT_FALSE(glue_latch_restore(GLUE_LATCH_MARK ^ 1u, false));
}

static void test_a_board_that_restarts_latched_refuses_the_app_until_the_double_press(void)
{
    uint32_t mark;
    rig_armed();
    press();
    mark = glue_latch_mark(proto_state(&R.p));
    rig_reset(PROTO_PROFILE_COMPOSITE, false);                              /* the reset: a new core, the secret from NVS */
    if (glue_latch_restore(mark, false)) proto_button(&R.p, R.now, PROTO_BTN_PRESS);   /* what app_main does */
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    proto_set_nonce(&R.p, VEC_NONCE);
    TEST_ASSERT_EQUAL(PROTO_E_STOPPED, rig_hello());
    proto_button(&R.p, R.now, PROTO_BTN_DOUBLE);
    proto_set_nonce(&R.p, VEC_NONCE);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
}

/* ---- S6: random authentic and garbage traffic, buttons, link events and time, under the sanitizers ----
 * Invariants: indices stay in range, nothing but neutral reports leaves outside ARMED, and STOPPED is left only by
 * a double press or the 5 s hold. */
static uint32_t s_seed;
static uint32_t rnd(void) { s_seed = s_seed * 1664525u + 1013904223u; return s_seed >> 8; }

static void test_random_traffic_keeps_the_invariants(void)
{
    static const uint8_t ops[] = { 0x01, 0x02, 0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x20, 0x21, 0x22, 0x23, 0x30, 0x31, 0x00, 0x7F, 0xFF };
    uint8_t f[260], pl[200];
    proto_report_t r;
    proto_event_t ev;
    long i;
    bool gesture;
    s_seed = 20261219u;
    rig_armed_with(PROTO_PROFILE_COMPOSITE, true);
    for (i = 0; i < 300000; i++) {
        uint32_t what = rnd() % 100u, k;
        proto_state_t before = proto_state(&R.p);
        size_t n = 0, plen;
        gesture = false;
        if (what < 55) {                                                   /* an authentic frame, usually in order */
            uint8_t op = ops[rnd() % sizeof ops];
            static const uint8_t lens[] = { 0, 1, 2, 3, 4, 6, 16, 32, 64, 65, 166 };
            plen = lens[rnd() % sizeof lens];
            for (k = 0; k < plen; k++) pl[k] = (uint8_t)((rnd() % 4u) ? (rnd() % 8u) : rnd());
            if (op == PROTO_OP_TEXT) for (k = 0; k < plen; k++) pl[k] = (uint8_t)('a' + rnd() % 26u);
            if (op == PROTO_OP_HELLO && plen == 16) memcpy(pl, R.p.nonce, 16);
            n = proto_frame_encode(op, op == PROTO_OP_HELLO ? proto_ctr0(VEC_SECRET, R.p.nonce) : R.p.last_counter + 1u + (rnd() % 50u == 0),
                                   pl, plen, (op == 0x30 || op == 0x31) && (rnd() & 1u) ? VEC_SECRET2 : VEC_SECRET, f, sizeof f);
            (void)proto_rx(&R.p, R.now, f, n);
        } else if (what < 65) {                                            /* garbage of any length, also too long */
            n = rnd() % sizeof f;
            for (k = 0; k < n; k++) f[k] = (uint8_t)rnd();
            if (n > 0 && (rnd() & 1u)) f[0] = 1;
            (void)proto_rx(&R.p, R.now, f, n);
        } else if (what < 67) {
            (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
        } else if (what < 69) {
            n = rig_confirm_frame(f, VEC_SECRET2, (int)(rnd() & 1u), (uint16_t)(rnd() % 3u ? R.p.pair_code : rnd()));
            (void)proto_rx(&R.p, R.now, f, n);
        } else if (what < 70) {
            proto_btn_t b = (proto_btn_t)(1u + rnd() % 3u);
            if (b == PROTO_BTN_LONG5 && (rnd() % 8u)) b = PROTO_BTN_PRESS;
            gesture = (b != PROTO_BTN_PRESS);
            proto_button(&R.p, R.now, b);
            if (b == PROTO_BTN_LONG5) proto_set_pair_code(&R.p, (uint16_t)(rnd() % 10000u));
        } else if (what < 71) {
            proto_link_down(&R.p, R.now); proto_link_up(&R.p, R.now);
        } else if (what < 73) {
            uint8_t nonce[16];
            for (k = 0; k < 16; k++) nonce[k] = (uint8_t)rnd();
            proto_set_nonce(&R.p, nonce);
            if (!proto_secret(&R.p) && (rnd() & 1u)) proto_load_secret(&R.p, VEC_SECRET);   /* as if paired again; even in the window */
        } else if (what < 76) {
            proto_tick(&R.p, R.now);                                       /* the output is not ready */
        } else {
            while (proto_poll(&R.p, R.now, &r)) {
                TEST_ASSERT_TRUE(r.kind >= PROTO_RPT_MOUSE && r.kind <= PROTO_RPT_CONSUMER);
                if (proto_state(&R.p) != PROTO_ST_ARMED) TEST_ASSERT_TRUE(is_neutral(&r));
                TEST_ASSERT_TRUE(r.dx >= -127 && r.dy >= -127);
            }
        }
        if (before == PROTO_ST_STOPPED && !gesture) TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
        TEST_ASSERT_TRUE(R.p.ring_count <= PROTO_RING_LEN && R.p.ring_head < PROTO_RING_LEN);
        TEST_ASSERT_TRUE(R.p.job_count <= PROTO_JOB_QUEUE && R.p.ev_count <= PROTO_EVENT_QUEUE);
        TEST_ASSERT_TRUE(R.p.bad_frames < PROTO_MAX_BAD_FRAMES);
        if (proto_state(&R.p) != PROTO_ST_PAIRING) TEST_ASSERT_FALSE(R.p.pair_pending || R.p.pair_code_valid);
        if (R.p.confirm_pending) TEST_ASSERT_EQUAL(0, R.p.job_count);
        if (rnd() % 4u == 0) while (proto_event_pop(&R.p, &ev)) {}
        R.now += rnd() % 40u;
        if (rnd() % 2000u == 0) R.now += 0x7FFF0000u;                      /* and across the 32-bit clock wrap */
    }
}

void run_security(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_a_racing_writer_cannot_commit_its_own_secret_by_confirming_it_itself);
    RUN_TEST(test_a_wrong_code_ends_the_window_unpaired_so_there_is_one_guess_per_button_hold);
    RUN_TEST(test_only_the_exact_code_commits_over_all_ten_thousand);
    RUN_TEST(test_a_code_above_9999_never_commits);
    RUN_TEST(test_without_a_random_code_no_pair_frame_is_taken);
    RUN_TEST(test_the_code_is_only_taken_in_the_window_and_in_range);
    RUN_TEST(test_the_code_is_forgotten_when_the_window_ends_any_way);
    RUN_TEST(test_the_code_event_is_local_and_never_encodes_for_the_wire);
    RUN_TEST(test_an_accepted_pair_frame_restarts_the_window_once_and_only_once);
    RUN_TEST(test_an_all_zero_secret_is_not_a_pairing);
    RUN_TEST(test_glue_draws_the_code_without_modulo_bias);
    RUN_TEST(test_glue_draws_a_new_code_for_every_window);
    RUN_TEST(test_glue_rng_failure_means_no_pairing_at_all);
    RUN_TEST(test_glue_issues_no_code_outside_the_window);
    RUN_TEST(test_two_presses_stop_even_if_the_app_rearms_the_confirmation_in_between);
    RUN_TEST(test_a_second_press_stops_at_any_moment_of_the_cooldown);
    RUN_TEST(test_a_new_confirmation_is_possible_after_the_cooldown);
    RUN_TEST(test_nothing_moves_while_a_confirmation_is_pending);
    RUN_TEST(test_reports_that_could_not_leave_for_three_seconds_are_dropped_not_played_later);
    RUN_TEST(test_a_short_wait_for_the_output_loses_nothing);
    RUN_TEST(test_a_command_queued_behind_stuck_release_reports_is_dropped_too);
    RUN_TEST(test_the_release_reports_of_a_stop_wait_for_the_output_as_long_as_it_takes);
    RUN_TEST(test_a_pairing_window_that_times_out_erases_the_bond_made_in_it);
    RUN_TEST(test_a_press_in_the_pairing_window_erases_the_bond_made_in_it);
    RUN_TEST(test_a_stop_outside_the_window_erases_nothing);
    RUN_TEST(test_the_latch_mark_is_kept_only_for_stopped);
    RUN_TEST(test_a_reset_restores_the_latch_and_a_power_cycle_does_not);
    RUN_TEST(test_a_board_that_restarts_latched_refuses_the_app_until_the_double_press);
    RUN_TEST(test_random_traffic_keeps_the_invariants);
}
