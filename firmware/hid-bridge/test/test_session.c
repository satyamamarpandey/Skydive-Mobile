/* hello, ping, counters, strikes, and replaying the reference frames. */
#include "helpers.h"

static proto_err_t err_from_name(const char *n)
{
    static const struct { const char *n; proto_err_t e; } t[] = {
        {"PROTO_E_MAC", PROTO_E_MAC}, {"PROTO_E_VERSION", PROTO_E_VERSION}, {"PROTO_E_LEN", PROTO_E_LEN},
        {"PROTO_E_COUNTER", PROTO_E_COUNTER}
    };
    size_t i;
    for (i = 0; i < ARRAY_LEN(t); i++) if (strcmp(t[i].n, n) == 0) return t[i].e;
    TEST_FAIL_MESSAGE("unknown error name in vectors");
    return PROTO_OK;
}

/* ---- hello ---- */
static void test_power_up_state_is_idle_and_not_armed(void)
{
    proto_t p;
    proto_init(&p, PROTO_PROFILE_COMPOSITE, false);
    proto_load_secret(&p, VEC_SECRET);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&p));
    TEST_ASSERT_EQUAL(PROTO_LED_OFF, proto_led(&p));
}

static void test_hello_with_the_right_nonce_arms_and_reports_state(void)
{
    uint32_t arg = 0;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    ev_drain();
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_STATE, &arg));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, arg);
    TEST_ASSERT_EQUAL(PROTO_LED_GREEN_SLOW, proto_led(&R.p));
}

static void test_first_counter_is_fixed_by_the_challenge(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0 + 1, VEC_NONCE, 16));
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_HELLO, 1, VEC_NONCE, 16));
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16));
}

static void test_hello_carrying_a_different_nonce_is_refused(void)
{
    uint8_t other[16];
    memcpy(other, VEC_NONCE, 16); other[3] ^= 0x10;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_E_NONCE, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, other, 16));
    TEST_ASSERT_EQUAL(PROTO_E_NONCE, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 15));
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_hello_without_a_live_nonce_is_refused(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    R.p.nonce_valid = false;
    TEST_ASSERT_EQUAL(PROTO_E_NONCE, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16));
}

static void test_a_nonce_answers_only_once(void)
{
    uint8_t f[200]; size_t n;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    n = rig_frame(f, PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, f, n));
    proto_link_down(&R.p, R.now);
    proto_link_up(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_E_NONCE, proto_rx(&R.p, R.now, f, n));      /* no fresh nonce yet */
    proto_set_nonce(&R.p, VEC_NONCE);                                   /* even a repeated nonce value... */
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, f, n));           /* ...is accepted only because the glue issued it */
}

static void test_link_up_asks_the_glue_for_a_fresh_nonce(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    ev_drain();
    proto_link_up(&R.p, R.now);
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_NONCE_NEEDED, NULL));
    TEST_ASSERT_FALSE(R.p.nonce_valid);
}

static void test_hello_inside_a_session_is_refused(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_SESSION, rig_send(PROTO_OP_HELLO, VEC_NONCE, 16));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_hello_needs_a_stored_secret(void)
{
    proto_t p; uint8_t f[200]; size_t n;
    proto_init(&p, PROTO_PROFILE_COMPOSITE, false);
    proto_link_up(&p, 0);
    proto_set_nonce(&p, VEC_NONCE);
    n = rig_frame(f, PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_E_NOSECRET, proto_rx(&p, 0, f, n));
}

static void test_hello_under_the_wrong_secret_fails_mac(void)
{
    uint8_t f[200]; size_t n;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    n = proto_frame_encode(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16, VEC_SECRET2, f, sizeof f);
    TEST_ASSERT_EQUAL(PROTO_E_MAC, proto_rx(&R.p, R.now, f, n));
}

/* ---- ping ---- */
static void test_ping_before_hello_is_refused(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_E_NOT_ARMED, rig_send_ctr(PROTO_OP_PING, VEC_CTR0 + 1, NULL, 0));
}

static void test_every_command_before_hello_is_refused(void)
{
    static const uint8_t ops[] = {PROTO_OP_PING, PROTO_OP_MOVE, PROTO_OP_BUTTON, PROTO_OP_WHEEL, PROTO_OP_KEY, PROTO_OP_TEXT,
        PROTO_OP_CONSUMER, PROTO_OP_HOME, PROTO_OP_HOLD, PROTO_OP_RELEASE, PROTO_OP_RELEASE_ALL, PROTO_OP_EXPECT_CONFIRM};
    size_t i;
    for (i = 0; i < sizeof ops; i++) {
        rig_reset(PROTO_PROFILE_COMPOSITE, false);
        TEST_ASSERT_EQUAL_MESSAGE(PROTO_E_NOT_ARMED, rig_send_ctr(ops[i], VEC_CTR0, "\x01\x00\x01\x00\x00\x00", 6), "needs hello first");
        TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
        TEST_ASSERT_EQUAL(0, R.p.ring_count);
    }
}

/* ---- counter ---- */
static void test_counter_must_be_exactly_last_plus_one(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr + 2, NULL, 0));   /* skip */
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr, NULL, 0));       /* repeat of the last */
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send_ctr(PROTO_OP_PING, R.ctr + 1, NULL, 0));          /* in order: resets the strikes */
    R.ctr++;
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr - 1, NULL, 0));   /* older */
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send_ctr(PROTO_OP_PING, R.ctr + 1, NULL, 0));
}

static void test_a_replayed_motion_frame_does_nothing(void)
{
    uint8_t f[200]; size_t n; got_t g[40]; int cnt;
    rig_armed();
    R.ctr++;
    n = rig_frame(f, PROTO_OP_MOVE, R.ctr, "\x64\x00\x00\x00\x00\x00", 6);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, proto_rx(&R.p, R.now, f, n));
    cnt = rig_run(g, 40, 500);
    TEST_ASSERT_EQUAL(10, cnt);   /* once, not twice */
}

static void test_a_refused_but_authentic_frame_still_consumes_its_counter(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(99, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_wheel(1, 0));      /* next counter works */
}

static void test_a_failed_frame_does_not_consume_a_counter(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr + 5, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));
}

static void test_the_last_counter_value_is_never_used_and_ends_the_session(void)
{
    rig_armed();
    R.p.last_counter = 0xFFFFFFFDu; R.ctr = 0xFFFFFFFDu;
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));              /* 0xFFFFFFFE */
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send(PROTO_OP_PING, NULL, 0));       /* 0xFFFFFFFF */
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_FALSE(R.p.session);
    TEST_ASSERT_EQUAL(PROTO_E_NOT_ARMED, rig_send_ctr(PROTO_OP_PING, 0, NULL, 0));   /* no wrap-around to 0 */
}

/* ---- strikes ---- */
static void test_three_bad_frames_in_a_row_drop_the_link(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr + 9, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_E_COUNTER, rig_send_ctr(PROTO_OP_PING, R.ctr + 9, NULL, 0));
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_DROP_LINK));
    rig_send_ctr(PROTO_OP_PING, R.ctr + 9, NULL, 0);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_EQUAL(0, R.p.bad_frames);
}

static void test_the_third_strike_emits_drop_link(void)
{
    uint8_t junk[20] = {0};
    rig_armed();
    proto_rx(&R.p, R.now, junk, 20);
    proto_rx(&R.p, R.now, junk, 20);
    proto_rx(&R.p, R.now, junk, 20);
    TEST_ASSERT_EQUAL(1, ev_count_code(PROTO_EV_DROP_LINK));
}

static void test_a_good_frame_resets_the_strike_count(void)
{
    uint8_t junk[20] = {0};
    int i;
    rig_armed();
    for (i = 0; i < 5; i++) {
        proto_rx(&R.p, R.now, junk, 20);
        proto_rx(&R.p, R.now, junk, 20);
        TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));
    }
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_DROP_LINK));
}

static void test_refusals_of_authentic_frames_are_not_strikes(void)
{
    int i;
    rig_armed();
    for (i = 0; i < 10; i++) TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(99, 0));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_DROP_LINK));
}

static void test_each_authentication_failure_kind_is_a_strike(void)
{
    uint8_t f[200], big[200] = {1}; size_t n;
    rig_armed();
    n = rig_frame(f, PROTO_OP_PING, R.ctr + 1, NULL, 0);
    f[n - 1] ^= 1;
    TEST_ASSERT_EQUAL(PROTO_E_MAC, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_EQUAL(1, R.p.bad_frames);
    TEST_ASSERT_EQUAL(PROTO_E_LEN, proto_rx(&R.p, R.now, f, 5));
    TEST_ASSERT_EQUAL(2, R.p.bad_frames);
    f[0] = 9;
    TEST_ASSERT_EQUAL(PROTO_E_VERSION, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_EQUAL(0, R.p.bad_frames);   /* third strike dropped the link and reset the count */
    (void)big;
}

/* ---- reference vectors ---- */
static void test_reference_frames_are_accepted_in_order_by_the_core(void)
{
    size_t i;
    int t;
    rig_reset(PROTO_PROFILE_COMPOSITE, true);
    for (i = 0; i < VEC_FRAMES_N; i++) {
        const vec_frame_t *v = &VEC_FRAMES[i];
        proto_report_t r;
        TEST_ASSERT_EQUAL_MESSAGE(PROTO_OK, proto_rx(&R.p, R.now, v->frame, v->flen), v->name);
        for (t = 0; t < 3100; t++) {             /* let the queue run dry; keep the heartbeat out of this test */
            R.now++;
            R.p.last_rx_ms = R.now;
            while (proto_poll(&R.p, R.now, &r)) {}
            if (R.p.ring_count == 0 && R.p.job_count == 0) break;
        }
    }
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_reference_bad_frames_fail_with_the_expected_error(void)
{
    size_t i;
    for (i = 0; i < VEC_BAD_N; i++) {
        const vec_bad_t *v = &VEC_BAD[i];
        rig_armed();
        TEST_ASSERT_EQUAL_MESSAGE(err_from_name(v->error), proto_rx(&R.p, R.now, v->frame, v->flen), v->name);
        TEST_ASSERT_EQUAL_MESSAGE(PROTO_ST_ARMED, proto_state(&R.p), v->name);
    }
}

static void test_reference_hello_frame_is_the_one_the_core_expects(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_FRAMES[0].frame, VEC_FRAMES[0].flen));
    TEST_ASSERT_EQUAL(VEC_CTR0, VEC_FRAMES[0].counter);
}

void run_session(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_power_up_state_is_idle_and_not_armed);
    RUN_TEST(test_hello_with_the_right_nonce_arms_and_reports_state);
    RUN_TEST(test_first_counter_is_fixed_by_the_challenge);
    RUN_TEST(test_hello_carrying_a_different_nonce_is_refused);
    RUN_TEST(test_hello_without_a_live_nonce_is_refused);
    RUN_TEST(test_a_nonce_answers_only_once);
    RUN_TEST(test_link_up_asks_the_glue_for_a_fresh_nonce);
    RUN_TEST(test_hello_inside_a_session_is_refused);
    RUN_TEST(test_hello_needs_a_stored_secret);
    RUN_TEST(test_hello_under_the_wrong_secret_fails_mac);
    RUN_TEST(test_ping_before_hello_is_refused);
    RUN_TEST(test_every_command_before_hello_is_refused);
    RUN_TEST(test_counter_must_be_exactly_last_plus_one);
    RUN_TEST(test_a_replayed_motion_frame_does_nothing);
    RUN_TEST(test_a_refused_but_authentic_frame_still_consumes_its_counter);
    RUN_TEST(test_a_failed_frame_does_not_consume_a_counter);
    RUN_TEST(test_the_last_counter_value_is_never_used_and_ends_the_session);
    RUN_TEST(test_three_bad_frames_in_a_row_drop_the_link);
    RUN_TEST(test_the_third_strike_emits_drop_link);
    RUN_TEST(test_a_good_frame_resets_the_strike_count);
    RUN_TEST(test_refusals_of_authentic_frames_are_not_strikes);
    RUN_TEST(test_each_authentication_failure_kind_is_a_strike);
    RUN_TEST(test_reference_frames_are_accepted_in_order_by_the_core);
    RUN_TEST(test_reference_bad_frames_fail_with_the_expected_error);
    RUN_TEST(test_reference_hello_frame_is_the_one_the_core_expects);
}
