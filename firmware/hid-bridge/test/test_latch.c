/* The stop latch (10.5, H2): once STOPPED, no frame, event or timer can leave it. Only the two
 * physical gestures on the board can (double press, long press). Exhaustive over opcodes. */
#include "helpers.h"
#include <stdlib.h>

static const size_t SHAPES[] = {0, 1, 2, 3, 4, 6, 16, 32, 64, 166};

static void stop_with_live_session(void)
{
    rig_armed_with(PROTO_PROFILE_COMPOSITE, true);
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_no_authentic_frame_of_any_opcode_and_shape_leaves_stopped(void)
{
    int op;
    size_t s;
    uint8_t pl[PROTO_MAX_PAYLOAD];
    for (op = 0; op < 256; op++) {
        for (s = 0; s < ARRAY_LEN(SHAPES); s++) {
            proto_err_t e;
            memset(pl, 0x01, sizeof pl);
            stop_with_live_session();
            e = rig_send((uint8_t)op, pl, SHAPES[s]);          /* correct MAC, correct next counter */
            TEST_ASSERT_EQUAL_MESSAGE((op == PROTO_OP_PAIR || op == PROTO_OP_PAIR_CONFIRM) ? PROTO_E_PAIRING : PROTO_E_STOPPED, e,
                                      "authentic frame must be refused as STOPPED");
            TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
            TEST_ASSERT_EQUAL(0, R.p.job_count);
            TEST_ASSERT_EQUAL(PROTO_LED_RED, proto_led(&R.p));
        }
    }
}

static void test_no_frame_of_any_opcode_leaves_stopped_after_a_reconnect_and_fresh_hello(void)
{
    int op;
    for (op = 0; op < 256; op++) {
        uint8_t f[200]; size_t n;
        stop_with_live_session();
        proto_link_down(&R.p, R.now);
        proto_link_up(&R.p, R.now);
        proto_set_nonce(&R.p, VEC_NONCE);
        n = rig_frame(f, PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16);
        TEST_ASSERT_EQUAL(PROTO_E_STOPPED, proto_rx(&R.p, R.now, f, n));          /* hello cannot re-arm */
        n = rig_frame(f, (uint8_t)op, VEC_CTR0 + 1, "\x01\x02", 2);
        (void)proto_rx(&R.p, R.now, f, n);
        TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    }
}

static void test_no_frame_of_any_opcode_with_any_counter_leaves_stopped(void)
{
    int op, k;
    static const uint32_t ctrs[] = {0, 1, 2, 0xFFFFFFFFu, 0x80000000u};
    stop_with_live_session();
    for (op = 0; op < 256; op++) for (k = 0; k < 5; k++) {
        uint8_t f[200]; size_t n;
        n = rig_frame(f, (uint8_t)op, ctrs[k] + (uint32_t)(op & 1), "\x10\x00\x00\x00\x00\x00", 6);
        (void)proto_rx(&R.p, R.now, f, n);
        TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
        (void)proto_rx(&R.p, R.now, f, n - 1);
        if (proto_state(&R.p) != PROTO_ST_STOPPED) TEST_FAIL_MESSAGE("left STOPPED");
        proto_link_up(&R.p, R.now);                       /* the third strike drops the link; keep going */
    }
}

static void test_frames_with_invalid_macs_for_every_opcode_cannot_leave_stopped(void)
{
    int op;
    stop_with_live_session();
    for (op = 0; op < 256; op++) {
        uint8_t f[200]; size_t n;
        n = rig_frame(f, (uint8_t)op, R.ctr + 1, NULL, 0);
        f[n - 3] ^= 0x55;
        (void)proto_rx(&R.p, R.now, f, n);
        TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    }
}

static void test_the_pairing_opcodes_cannot_leave_stopped_either(void)
{
    stop_with_live_session();
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_link_events_and_timers_cannot_leave_stopped(void)
{
    proto_report_t r;
    uint32_t t;
    stop_with_live_session();
    for (t = 0; t < 130000; t += 997) {
        proto_link_down(&R.p, R.now + t);
        proto_link_up(&R.p, R.now + t);
        (void)proto_poll(&R.p, R.now + t, &r);
        TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    }
}

static void test_every_button_event_has_a_defined_effect_on_the_latch(void)
{
    int ev;
    for (ev = PROTO_BTN_PRESS; ev <= PROTO_BTN_LONG5; ev++) {
        stop_with_live_session();
        proto_button(&R.p, R.now, (proto_btn_t)ev);
        if (ev == PROTO_BTN_PRESS) TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
        if (ev == PROTO_BTN_DOUBLE) TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
        if (ev == PROTO_BTN_LONG5) TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    }
}

static void test_stopped_board_produces_only_neutral_reports_under_frame_spam(void)
{
    int op, t;
    proto_report_t r;
    stop_with_live_session();
    for (t = 0; t < 3000; t++) {
        R.now++;
        if (t % 11 == 0) rig_send((uint8_t)(t % 256), "\x10\x00\x10\x00\x00\x00", 6);
        while (proto_poll(&R.p, R.now, &r)) TEST_ASSERT_TRUE(is_neutral(&r));
    }
    (void)op;
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_random_frames_never_break_the_queue_bounds_in_any_state(void)
{
    uint32_t seed = 12345u;
    int i, k;
    for (k = 0; k < 4; k++) {
        rig_armed_with(PROTO_PROFILE_COMPOSITE, k & 1);
        for (i = 0; i < 6000; i++) {
            uint8_t f[200]; size_t n, plen; uint8_t pl[PROTO_MAX_PAYLOAD]; size_t j; proto_report_t r;
            seed = seed * 1664525u + 1013904223u;
            plen = (seed >> 8) % 20u;
            for (j = 0; j < plen; j++) { seed = seed * 1664525u + 1013904223u; pl[j] = (uint8_t)(seed >> 16); }
            seed = seed * 1664525u + 1013904223u;
            n = rig_frame(f, (uint8_t)((seed >> 8) % 0x40u), (seed & 3u) ? R.ctr + 1u : (seed >> 4), pl, plen);
            if (proto_rx(&R.p, R.now, f, n) == PROTO_OK && (f[1] != PROTO_OP_HELLO)) R.ctr = R.p.last_counter;
            seed = seed * 1664525u + 1013904223u;
            if ((seed >> 20) % 97u == 0) proto_button(&R.p, R.now, (proto_btn_t)(1 + (seed >> 8) % 3u));
            R.now += (seed >> 12) % 50u;
            while (proto_poll(&R.p, R.now, &r)) {}
            TEST_ASSERT_TRUE(R.p.ring_count <= PROTO_RING_LEN);
            TEST_ASSERT_TRUE(R.p.job_count <= PROTO_JOB_QUEUE);
            TEST_ASSERT_TRUE(R.p.ev_count <= PROTO_EVENT_QUEUE);
            if (proto_state(&R.p) == PROTO_ST_STOPPED) TEST_ASSERT_EQUAL(0, R.p.job_count);
        }
    }
}

void run_latch(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_no_authentic_frame_of_any_opcode_and_shape_leaves_stopped);
    RUN_TEST(test_no_frame_of_any_opcode_leaves_stopped_after_a_reconnect_and_fresh_hello);
    RUN_TEST(test_no_frame_of_any_opcode_with_any_counter_leaves_stopped);
    RUN_TEST(test_frames_with_invalid_macs_for_every_opcode_cannot_leave_stopped);
    RUN_TEST(test_the_pairing_opcodes_cannot_leave_stopped_either);
    RUN_TEST(test_link_events_and_timers_cannot_leave_stopped);
    RUN_TEST(test_every_button_event_has_a_defined_effect_on_the_latch);
    RUN_TEST(test_stopped_board_produces_only_neutral_reports_under_frame_spam);
    RUN_TEST(test_random_frames_never_break_the_queue_bounds_in_any_state);
}
