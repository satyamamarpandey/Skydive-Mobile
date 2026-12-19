/* Every transition of 10.4 and 10.5, the LED, the stop button, heartbeat, link loss and pairing. */
#include "helpers.h"

static void press(void) { proto_button(&R.p, R.now, PROTO_BTN_PRESS); }
static void dbl(void) { proto_button(&R.p, R.now, PROTO_BTN_DOUBLE); }
static void long5(void) { proto_button(&R.p, R.now, PROTO_BTN_LONG5); }

static void to_hold(void) { TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOLD, NULL, 0)); }

/* ---- IDLE / ARMED / HOLD ---- */
static void test_idle_to_armed_on_hello_only(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_armed_to_hold_to_armed(void)
{
    rig_armed();
    to_hold();
    TEST_ASSERT_EQUAL(PROTO_ST_HOLD, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_LED_AMBER, proto_led(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_RELEASE, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_state_events_follow_each_change(void)
{
    uint32_t a = 99;
    rig_armed();
    to_hold();
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_STATE, &a));
    TEST_ASSERT_EQUAL(PROTO_ST_HOLD, a);
}

/* ---- the stop button ---- */
static void test_press_from_armed_stops_and_latches(void)
{
    rig_armed();
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_LED_RED, proto_led(&R.p));
    TEST_ASSERT_EQUAL(1, ev_count_code(PROTO_EV_STOPPED));
}

static void test_press_from_hold_stops(void)
{
    rig_armed(); to_hold(); press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_press_from_idle_stops(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_press_during_pairing_stops(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_stop_releases_everything_in_the_same_call_without_waiting_for_pacing(void)
{
    proto_report_t r; int n = 0;
    rig_armed();
    send_button(1, PROTO_ACT_DOWN, 0);
    send_key(0, 0x04, PROTO_ACT_DOWN);
    send_move(800, 0, 0, 0);
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));      /* button down is out; the rest is queued */
    TEST_ASSERT_EQUAL(1, r.buttons);
    press();                                            /* same millisecond */
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); n++; }
    TEST_ASSERT_EQUAL(3, n);                            /* mouse, keyboard, consumer all neutral at once */
    TEST_ASSERT_EQUAL(0, R.p.ring_count);
    TEST_ASSERT_EQUAL(0, R.p.job_count);
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
    TEST_ASSERT_EQUAL(0, R.p.held_key);
}

static void test_nothing_but_neutral_reports_leaves_the_board_after_a_stop(void)
{
    proto_report_t r; int t, bad = 0;
    rig_armed();
    send_move(800, 0, 0, 0);
    press();
    for (t = 0; t < 5000; t++) {
        R.now++;
        while (proto_poll(&R.p, R.now, &r)) if (!is_neutral(&r)) bad++;
    }
    TEST_ASSERT_EQUAL(0, bad);
}

static void test_press_when_already_stopped_changes_nothing(void)
{
    rig_armed(); press(); ev_drain();
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(0, ev_drain());
}

static void test_double_press_leaves_stopped_for_idle_not_armed(void)
{
    rig_armed(); press();
    dbl();
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_LED_OFF, proto_led(&R.p));
    TEST_ASSERT_FALSE(R.p.session);
    TEST_ASSERT_EQUAL(PROTO_E_NOT_ARMED, rig_send(PROTO_OP_PING, NULL, 0));   /* still needs an authenticated hello */
}

static void test_double_press_outside_stopped_acts_like_a_press(void)
{
    rig_armed();
    dbl();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_after_re_arming_on_the_board_a_new_hello_arms_again(void)
{
    uint8_t n2[16];
    int i;
    rig_armed(); press(); dbl();
    for (i = 0; i < 16; i++) n2[i] = (uint8_t)(0x30 + i);
    proto_set_nonce(&R.p, n2);
    R.ctr = proto_ctr0(VEC_SECRET, n2);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send_ctr(PROTO_OP_HELLO, R.ctr, n2, 16));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_a_power_cycle_starts_idle_and_needs_hello(void)
{
    rig_armed(); press();
    proto_init(&R.p, PROTO_PROFILE_COMPOSITE, false);       /* reboot: nothing survives in RAM */
    proto_load_secret(&R.p, VEC_SECRET);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_E_NOT_ARMED, send_move(10, 0, 0, 0));
}

/* ---- heartbeat ---- */
static void test_heartbeat_timeout_is_exactly_1500_ms(void)
{
    proto_report_t r;
    rig_armed();
    R.now += 1499;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    R.now += 1;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_heartbeat_timeout_releases_everything(void)
{
    proto_report_t r; int n = 0;
    rig_armed();
    send_button(1, PROTO_ACT_DOWN, 0);
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));
    R.now += 1500;
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); n++; }
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
    TEST_ASSERT_FALSE(R.p.session);
}

static void test_heartbeat_applies_in_hold_too(void)
{
    proto_report_t r;
    rig_armed(); to_hold();
    R.now += 1500;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_any_accepted_frame_refreshes_the_heartbeat(void)
{
    proto_report_t r; int i;
    rig_armed();
    for (i = 0; i < 10; i++) {
        R.now += 1000;
        TEST_ASSERT_EQUAL(PROTO_OK, rig_send(i & 1 ? PROTO_OP_PING : PROTO_OP_RELEASE, NULL, 0));
        proto_poll(&R.p, R.now, &r);
    }
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_a_rejected_frame_does_not_refresh_the_heartbeat(void)
{
    proto_report_t r;
    rig_armed();
    R.now += 1000;
    rig_send_ctr(PROTO_OP_PING, R.ctr + 7, NULL, 0);    /* bad counter */
    R.now += 500;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_heartbeat_survives_the_millisecond_counter_wrapping(void)
{
    proto_report_t r;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    R.now = 0xFFFFFF00u;
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    R.now += 1000;                       /* wraps past 2^32 */
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    R.now += 500;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_a_session_timeout_asks_for_a_new_nonce(void)
{
    proto_report_t r;
    rig_armed();
    R.now += 1500;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_NONCE_NEEDED, NULL));
    TEST_ASSERT_FALSE(R.p.nonce_valid);
}

/* ---- link loss ---- */
static void test_link_loss_from_armed_and_hold_goes_idle_and_releases(void)
{
    proto_report_t r; int n = 0;
    rig_armed();
    send_button(1, PROTO_ACT_DOWN, 0);
    proto_poll(&R.p, R.now, &r);
    proto_link_down(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); n++; }
    TEST_ASSERT_EQUAL(3, n);
    rig_armed(); to_hold();
    proto_link_down(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_link_loss_keeps_stopped(void)
{
    rig_armed(); press();
    proto_link_down(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    proto_link_up(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_a_new_link_never_inherits_a_session(void)
{
    rig_armed();
    proto_link_down(&R.p, R.now);
    proto_link_up(&R.p, R.now);
    TEST_ASSERT_EQUAL(PROTO_E_NOT_ARMED, rig_send(PROTO_OP_PING, NULL, 0));
}

/* ---- confirm button ---- */
static void test_press_with_a_pending_confirmation_confirms_and_does_not_stop(void)
{
    uint32_t id = 0;
    rig_armed();
    send_expect(0xABCD1234u, 5000);
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_CONFIRM, &id));
    TEST_ASSERT_EQUAL_UINT32(0xABCD1234u, id);
    TEST_ASSERT_FALSE(R.p.confirm_pending);
    TEST_ASSERT_EQUAL(PROTO_LED_GREEN_SLOW, proto_led(&R.p));
}

static void test_the_second_press_after_a_confirmation_stops(void)
{
    rig_armed();
    send_expect(1, 5000);
    press(); press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_confirmation_works_in_hold_too(void)
{
    rig_armed();
    send_expect(7, 5000);
    to_hold();
    TEST_ASSERT_EQUAL(PROTO_LED_WHITE_PULSE, proto_led(&R.p));
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_HOLD, proto_state(&R.p));
    TEST_ASSERT_EQUAL(1, ev_count_code(PROTO_EV_CONFIRM));
}

static void test_without_a_pending_request_a_press_always_stops(void)
{
    rig_armed();
    press();
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_CONFIRM));
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_a_confirmation_expires_and_then_a_press_stops(void)
{
    proto_report_t r;
    rig_armed();
    send_expect(5, 1000);
    R.now += 999; rig_send(PROTO_OP_PING, NULL, 0); proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_TRUE(R.p.confirm_pending);
    R.now += 1; proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_FALSE(R.p.confirm_pending);
    TEST_ASSERT_EQUAL(1, ev_count_code(PROTO_EV_CONFIRM_TIMEOUT));
    press();
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

static void test_a_pending_confirmation_does_not_survive_link_loss_or_stop(void)
{
    rig_armed(); send_expect(1, 5000);
    proto_link_down(&R.p, R.now);
    TEST_ASSERT_FALSE(R.p.confirm_pending);
    rig_armed(); send_expect(1, 5000);
    proto_button(&R.p, R.now, PROTO_BTN_PRESS); proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_FALSE(R.p.confirm_pending);
}

/* ---- LED ---- */
static void test_led_shows_the_state(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    TEST_ASSERT_EQUAL(PROTO_LED_OFF, proto_led(&R.p));
    rig_hello();
    TEST_ASSERT_EQUAL(PROTO_LED_GREEN_SLOW, proto_led(&R.p));
    to_hold();
    TEST_ASSERT_EQUAL(PROTO_LED_AMBER, proto_led(&R.p));
    press();
    TEST_ASSERT_EQUAL(PROTO_LED_RED, proto_led(&R.p));
    long5();
    TEST_ASSERT_EQUAL(PROTO_LED_BLUE_PAIR, proto_led(&R.p));
}

/* ---- pairing (10.4) ---- */
static void test_long_press_opens_the_window_and_erases_the_old_secret(void)
{
    rig_armed();
    long5();
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    TEST_ASSERT_NULL(proto_secret(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));
    TEST_ASSERT_FALSE(R.p.session);
}

static void test_long_press_works_from_idle_and_from_stopped(void)
{
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    rig_armed(); press();
    long5();
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
}

static void test_pairing_window_closes_after_60_seconds(void)
{
    proto_report_t r;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    R.now += 59999;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    R.now += 1;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_NULL(proto_secret(&R.p));       /* the old secret is gone for good */
}

static void test_a_second_long_press_does_not_extend_the_window(void)
{
    proto_report_t r;
    rig_reset(PROTO_PROFILE_COMPOSITE, false);
    long5();
    R.now += 30000;
    long5();
    R.now += 30000;
    proto_poll(&R.p, R.now, &r);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_normal_commands_are_refused_while_pairing(void)
{
    rig_armed();
    long5();
    TEST_ASSERT_EQUAL(PROTO_E_NOSECRET, rig_send(PROTO_OP_PING, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_E_NOSECRET, send_move(10, 0, 0, 0));
}

static void test_pair_frame_outside_the_window_is_refused(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_NOT_NULL(proto_secret(&R.p));
}

static void test_pairing_with_a_matching_check_value_stores_the_secret(void)
{
    uint32_t chk = 999;
    rig_armed();
    long5(); ev_drain();
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_PAIR_CHECK, &chk));
    TEST_ASSERT_EQUAL(VEC_CHECK2, chk);
    TEST_ASSERT_NULL(proto_secret(&R.p));                  /* not stored until the user confirms */
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_COMMIT, NULL));
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_NOT_NULL(proto_secret(&R.p));
    TEST_ASSERT_EQUAL_HEX8_ARRAY(VEC_SECRET2, proto_secret(&R.p), 32);
}

static void test_the_new_secret_arms_and_the_old_one_no_longer_does(void)
{
    uint8_t f[200]; size_t n; uint32_t c0;
    rig_armed();
    long5();
    proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH);
    proto_set_nonce(&R.p, VEC_NONCE);
    n = rig_frame(f, PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16);                    /* old secret */
    TEST_ASSERT_EQUAL(PROTO_E_MAC, proto_rx(&R.p, R.now, f, n));
    c0 = proto_ctr0(VEC_SECRET2, VEC_NONCE);
    n = proto_frame_encode(PROTO_OP_HELLO, c0, VEC_NONCE, 16, VEC_SECRET2, f, sizeof f);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_a_mismatch_erases_the_secret_and_leaves_the_board_unpaired(void)
{
    rig_armed();
    long5(); ev_drain();
    proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_CONFIRM_MISMATCH, sizeof VEC_CONFIRM_MISMATCH));
    TEST_ASSERT_NULL(proto_secret(&R.p));
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_SECRET_ERASE, NULL));
    proto_set_nonce(&R.p, VEC_NONCE);
    TEST_ASSERT_EQUAL(PROTO_E_NOSECRET, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16));
}

static void test_only_one_pair_frame_is_taken_per_window(void)
{
    rig_armed();
    long5();
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
}

static void test_a_confirm_that_is_not_keyed_by_the_candidate_is_refused(void)
{
    uint8_t f[200]; size_t n;
    rig_armed();
    long5();
    proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    n = proto_frame_encode(PROTO_OP_PAIR_CONFIRM, 1, (const uint8_t *)"\x01", 1, VEC_SECRET, f, sizeof f);
    TEST_ASSERT_EQUAL(PROTO_E_MAC, proto_rx(&R.p, R.now, f, n));
    TEST_ASSERT_NULL(proto_secret(&R.p));
}

static void test_a_pair_frame_with_a_corrupted_mac_is_refused(void)
{
    uint8_t f[sizeof VEC_PAIR_FRAME];
    rig_armed();
    long5();
    memcpy(f, VEC_PAIR_FRAME, sizeof f);
    f[sizeof f - 1] ^= 1;
    TEST_ASSERT_EQUAL(PROTO_E_MAC, proto_rx(&R.p, R.now, f, sizeof f));
}

static void test_a_disconnect_discards_an_unconfirmed_secret(void)
{
    rig_armed();
    long5();
    proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    proto_link_down(&R.p, R.now);
    TEST_ASSERT_FALSE(R.p.pair_pending);
    TEST_ASSERT_EQUAL(PROTO_ST_PAIRING, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_E_PAIRING, proto_rx(&R.p, R.now, VEC_CONFIRM_MATCH, sizeof VEC_CONFIRM_MATCH));
    TEST_ASSERT_NULL(proto_secret(&R.p));
}

static void test_the_check_value_is_the_two_digit_number_both_sides_show(void)
{
    TEST_ASSERT_TRUE(VEC_CHECK2 < 100);
    TEST_ASSERT_EQUAL(VEC_CHECK2, proto_check_value(VEC_SECRET2));
}

/* ---- events queue ---- */
static void test_event_queue_overwrites_the_oldest_and_counts_the_loss(void)
{
    proto_event_t e; int i, n = 0;
    rig_armed();
    for (i = 0; i < 40; i++) send_wheel(99, 0);      /* each refusal pushes an error event */
    while (proto_event_pop(&R.p, &e)) n++;
    TEST_ASSERT_EQUAL(PROTO_EVENT_QUEUE, n);
    TEST_ASSERT_TRUE(R.p.ev_overflow >= 24);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));   /* state stays readable whatever was lost */
}

void run_state(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_idle_to_armed_on_hello_only);
    RUN_TEST(test_armed_to_hold_to_armed);
    RUN_TEST(test_state_events_follow_each_change);
    RUN_TEST(test_press_from_armed_stops_and_latches);
    RUN_TEST(test_press_from_hold_stops);
    RUN_TEST(test_press_from_idle_stops);
    RUN_TEST(test_press_during_pairing_stops);
    RUN_TEST(test_stop_releases_everything_in_the_same_call_without_waiting_for_pacing);
    RUN_TEST(test_nothing_but_neutral_reports_leaves_the_board_after_a_stop);
    RUN_TEST(test_press_when_already_stopped_changes_nothing);
    RUN_TEST(test_double_press_leaves_stopped_for_idle_not_armed);
    RUN_TEST(test_double_press_outside_stopped_acts_like_a_press);
    RUN_TEST(test_after_re_arming_on_the_board_a_new_hello_arms_again);
    RUN_TEST(test_a_power_cycle_starts_idle_and_needs_hello);
    RUN_TEST(test_heartbeat_timeout_is_exactly_1500_ms);
    RUN_TEST(test_heartbeat_timeout_releases_everything);
    RUN_TEST(test_heartbeat_applies_in_hold_too);
    RUN_TEST(test_any_accepted_frame_refreshes_the_heartbeat);
    RUN_TEST(test_a_rejected_frame_does_not_refresh_the_heartbeat);
    RUN_TEST(test_heartbeat_survives_the_millisecond_counter_wrapping);
    RUN_TEST(test_a_session_timeout_asks_for_a_new_nonce);
    RUN_TEST(test_link_loss_from_armed_and_hold_goes_idle_and_releases);
    RUN_TEST(test_link_loss_keeps_stopped);
    RUN_TEST(test_a_new_link_never_inherits_a_session);
    RUN_TEST(test_press_with_a_pending_confirmation_confirms_and_does_not_stop);
    RUN_TEST(test_the_second_press_after_a_confirmation_stops);
    RUN_TEST(test_confirmation_works_in_hold_too);
    RUN_TEST(test_without_a_pending_request_a_press_always_stops);
    RUN_TEST(test_a_confirmation_expires_and_then_a_press_stops);
    RUN_TEST(test_a_pending_confirmation_does_not_survive_link_loss_or_stop);
    RUN_TEST(test_led_shows_the_state);
    RUN_TEST(test_long_press_opens_the_window_and_erases_the_old_secret);
    RUN_TEST(test_long_press_works_from_idle_and_from_stopped);
    RUN_TEST(test_pairing_window_closes_after_60_seconds);
    RUN_TEST(test_a_second_long_press_does_not_extend_the_window);
    RUN_TEST(test_normal_commands_are_refused_while_pairing);
    RUN_TEST(test_pair_frame_outside_the_window_is_refused);
    RUN_TEST(test_pairing_with_a_matching_check_value_stores_the_secret);
    RUN_TEST(test_the_new_secret_arms_and_the_old_one_no_longer_does);
    RUN_TEST(test_a_mismatch_erases_the_secret_and_leaves_the_board_unpaired);
    RUN_TEST(test_only_one_pair_frame_is_taken_per_window);
    RUN_TEST(test_a_confirm_that_is_not_keyed_by_the_candidate_is_refused);
    RUN_TEST(test_a_pair_frame_with_a_corrupted_mac_is_refused);
    RUN_TEST(test_a_disconnect_discards_an_unconfirmed_secret);
    RUN_TEST(test_the_check_value_is_the_two_digit_number_both_sides_show);
    RUN_TEST(test_event_queue_overwrites_the_oldest_and_counts_the_loss);
}
