/* One group of tests per row of the 10.3 table, plus the limits paragraph. */
#include "helpers.h"

/* ---- button ---- */
static void test_button_click_is_down_hold_up(void)
{
    got_t g[8]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(PROTO_BTN_LEFT, PROTO_ACT_CLICK, 100));
    n = rig_run(g, 8, 500);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL(1, g[0].r.buttons);
    TEST_ASSERT_EQUAL(0, g[1].r.buttons);
    TEST_ASSERT_EQUAL_UINT32(100, g[1].t - g[0].t);
}

static void test_button_click_default_hold_is_20_ms(void)
{
    got_t g[4];
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(PROTO_BTN_RIGHT, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(2, rig_run(g, 4, 500));
    TEST_ASSERT_EQUAL(2, g[0].r.buttons);
    TEST_ASSERT_EQUAL_UINT32(20, g[1].t - g[0].t);
}

static void test_button_down_stays_down_until_up_and_moves_carry_it(void)
{
    got_t g[16]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(PROTO_BTN_MIDDLE, PROTO_ACT_DOWN, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(20, 0, 10, 8));
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(PROTO_BTN_MIDDLE, PROTO_ACT_UP, 0));
    n = rig_run(g, 16, 500);
    TEST_ASSERT_EQUAL(4, n);
    TEST_ASSERT_EQUAL(4, g[0].r.buttons);   /* down */
    TEST_ASSERT_EQUAL(4, g[1].r.buttons);   /* drag */
    TEST_ASSERT_EQUAL(4, g[2].r.buttons);
    TEST_ASSERT_EQUAL(0, g[3].r.buttons);   /* up */
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
}

static void test_button_hold_limit_is_2000_ms(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_button(1, PROTO_ACT_CLICK, 2001));
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_CLICK, 2000));
}

static void test_button_rejects_bad_fields(void)
{
    uint8_t b[3] = {1, 3, 0};
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_button(0, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_button(4, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_button(1, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_button(1, 4, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_button(1, PROTO_ACT_DOWN, 50));   /* hold only means something for click */
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_BUTTON, b, 3));
}

/* ---- key ---- */
static void test_key_tap_down_up(void)
{
    got_t g[4];
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0x08, 0x2C, PROTO_ACT_CLICK));   /* Cmd-Space */
    TEST_ASSERT_EQUAL(2, rig_run(g, 4, 500));
    TEST_ASSERT_EQUAL(PROTO_RPT_KEYBOARD, g[0].r.kind);
    TEST_ASSERT_EQUAL(0x08, g[0].r.modifiers); TEST_ASSERT_EQUAL(0x2C, g[0].r.key);
    TEST_ASSERT_EQUAL(0, g[1].r.modifiers);    TEST_ASSERT_EQUAL(0, g[1].r.key);
}

static void test_key_down_holds_until_up_and_no_auto_repeat(void)
{
    got_t g[8]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, PROTO_ACT_DOWN));
    n = rig_run(g, 8, 2000);
    TEST_ASSERT_EQUAL(1, n);                     /* one report, nothing repeats while the key is held */
    TEST_ASSERT_EQUAL(0x04, R.p.held_key);
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, PROTO_ACT_UP));
    TEST_ASSERT_EQUAL(1, rig_run(g, 8, 100));
    TEST_ASSERT_EQUAL(0, R.p.held_key);
}

static void test_key_shift_refused_unless_the_profile_allows_it(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_SHIFT, send_key(0x02, 0x04, PROTO_ACT_CLICK));   /* left shift */
    TEST_ASSERT_EQUAL(PROTO_E_SHIFT, send_key(0x20, 0x04, PROTO_ACT_CLICK));   /* right shift */
    TEST_ASSERT_EQUAL(PROTO_E_SHIFT, send_key(0x0A, 0x04, PROTO_ACT_CLICK));   /* cmd + shift */
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0x01, 0x04, PROTO_ACT_CLICK));        /* ctrl is fine */
    rig_armed_with(PROTO_PROFILE_COMPOSITE, true);
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0x02, 0x04, PROTO_ACT_CLICK));
}

static void test_key_rejects_invalid_usage_action_and_length(void)
{
    uint8_t b[2] = {0, 0x04};
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_key(0, 0x00, PROTO_ACT_CLICK));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_key(0, 0x74, PROTO_ACT_CLICK));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_key(0, 0x04, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, send_key(0, 0x04, 4));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_KEY, b, 2));
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0xE1, PROTO_ACT_CLICK));   /* a modifier usage on its own */
}

/* ---- text ---- */
static void test_text_types_each_character_down_then_up_at_a_fixed_pace(void)
{
    got_t g[16]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("a b"));
    n = rig_run(g, 16, 500);
    TEST_ASSERT_EQUAL(6, n);
    TEST_ASSERT_EQUAL(0x04, g[0].r.key); TEST_ASSERT_EQUAL(0, g[1].r.key);
    TEST_ASSERT_EQUAL(0x2C, g[2].r.key); TEST_ASSERT_EQUAL(0, g[3].r.key);
    TEST_ASSERT_EQUAL(0x05, g[4].r.key); TEST_ASSERT_EQUAL(0, g[5].r.key);
    TEST_ASSERT_EQUAL_UINT32(10, g[1].t - g[0].t);
    TEST_ASSERT_EQUAL_UINT32(50, g[5].t - g[0].t);
}

static void test_text_repeated_letters_are_separated_by_a_release(void)
{
    got_t g[8];
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("ll"));
    TEST_ASSERT_EQUAL(4, rig_run(g, 8, 500));
    TEST_ASSERT_EQUAL(0x0F, g[0].r.key); TEST_ASSERT_EQUAL(0, g[1].r.key);
    TEST_ASSERT_EQUAL(0x0F, g[2].r.key); TEST_ASSERT_EQUAL(0, g[3].r.key);
}

static void test_text_64_characters_finish_inside_3_seconds_and_65_are_refused(void)
{
    char s[80]; got_t g[200]; int n;
    memset(s, 'x', 64); s[64] = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_text(s));
    n = rig_run(g, 200, 3000);
    TEST_ASSERT_EQUAL(128, n);
    TEST_ASSERT_TRUE(g[127].t - g[0].t < 3000);
    memset(s, 'x', 65); s[65] = 0;
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_text(s));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_TEXT, NULL, 0));
}

static void test_text_shifted_character_refused_without_shift_profile(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_SHIFT, send_text("Hello"));
    TEST_ASSERT_EQUAL(PROTO_E_SHIFT, send_text("a!"));
}

static void test_text_shifted_character_typed_with_shift_when_profile_allows(void)
{
    got_t g[8];
    rig_armed_with(PROTO_PROFILE_COMPOSITE, true);
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("A"));
    TEST_ASSERT_EQUAL(2, rig_run(g, 8, 200));
    TEST_ASSERT_EQUAL(0x02, g[0].r.modifiers); TEST_ASSERT_EQUAL(0x04, g[0].r.key);
    TEST_ASSERT_EQUAL(0, g[1].r.modifiers);
}

static void test_text_with_an_untypable_character_types_nothing(void)
{
    got_t g[8];
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_CHAR, send_text("ab\x01" "c"));
    TEST_ASSERT_EQUAL(PROTO_E_CHAR, send_text("caf\xc3\xa9"));
    TEST_ASSERT_EQUAL(0, rig_run(g, 8, 200));
    TEST_ASSERT_EQUAL(0, R.p.job_count);
}

/* ---- consumer ---- */
static void test_consumer_taps_an_allowed_usage(void)
{
    got_t g[4];
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_consumer(0x00E9));
    TEST_ASSERT_EQUAL(2, rig_run(g, 4, 200));
    TEST_ASSERT_EQUAL(PROTO_RPT_CONSUMER, g[0].r.kind);
    TEST_ASSERT_EQUAL(0x00E9, g[0].r.usage);
    TEST_ASSERT_EQUAL(0, g[1].r.usage);
}

static void test_consumer_refuses_usages_outside_the_allow_list(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_consumer(0x0030));   /* power */
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_consumer(0));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_CONSUMER, "\xE9", 1));
}

/* ---- hold, release, release_all ---- */
static void test_hold_blocks_every_motion_command_until_release(void)
{
    static const uint8_t ops[] = {PROTO_OP_MOVE, PROTO_OP_BUTTON, PROTO_OP_WHEEL, PROTO_OP_KEY, PROTO_OP_TEXT, PROTO_OP_CONSUMER, PROTO_OP_HOME};
    size_t i;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOLD, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_ST_HOLD, proto_state(&R.p));
    for (i = 0; i < sizeof ops; i++) TEST_ASSERT_EQUAL_MESSAGE(PROTO_E_HOLD, rig_send(ops[i], "", 0), "op refused in HOLD");
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));          /* ping still works */
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_RELEASE, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(10, 0, 0, 0));
}

static void test_hold_flushes_the_queue_and_releases_everything(void)
{
    proto_report_t r; int n = 0;
    rig_armed();
    send_button(1, PROTO_ACT_DOWN, 0);
    send_move(500, 0, 0, 0);
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));   /* the press goes out */
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOLD, NULL, 0));
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); n++; }
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
    TEST_ASSERT_EQUAL(0, R.p.job_count);
}

static void test_release_all_flushes_and_sends_three_neutral_reports(void)
{
    proto_report_t r; int n = 0, kinds = 0;
    rig_armed();
    send_key(0, 0x04, PROTO_ACT_DOWN);
    send_move(1000, 0, 0, 0);
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_RELEASE_ALL, NULL, 0));
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); kinds |= 1 << r.kind; n++; }
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL((1 << PROTO_RPT_MOUSE) | (1 << PROTO_RPT_KEYBOARD) | (1 << PROTO_RPT_CONSUMER), kinds);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));   /* state unchanged */
    TEST_ASSERT_EQUAL(0, R.p.held_key);
}

static void test_hold_and_release_are_idempotent(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_RELEASE, NULL, 0));   /* release while ARMED */
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOLD, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOLD, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_ST_HOLD, proto_state(&R.p));
}

static void test_control_commands_reject_payloads(void)
{
    uint8_t b[1] = {0};
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_PING, b, 1));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_HOLD, b, 1));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_RELEASE, b, 1));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_RELEASE_ALL, b, 1));
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

/* ---- expect_confirm ---- */
static void test_expect_confirm_sets_pending_and_the_white_pulse(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_LED_GREEN_SLOW, proto_led(&R.p));
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(0xC0FFEE01u, 5000));
    TEST_ASSERT_TRUE(R.p.confirm_pending);
    TEST_ASSERT_EQUAL(PROTO_LED_WHITE_PULSE, proto_led(&R.p));
}

static void test_expect_confirm_timeout_bounds(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_expect(1, 0));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_expect(1, 24001));
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(1, 24000));
}

static void test_expect_confirm_twice_is_busy(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_expect(1, 1000));
    TEST_ASSERT_EQUAL(PROTO_E_BUSY, send_expect(2, 1000));
    TEST_ASSERT_EQUAL(1, R.p.confirm_id);
}

static void test_expect_confirm_rejects_a_short_payload(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_EXPECT_CONFIRM, "\1\2\3\4", 4));
}

/* ---- limits ---- */
static void test_ninth_queued_command_is_refused_as_busy(void)
{
    int i;
    static const char *t64 = "abcdefghijklmnopqrstuvwxyz0123456789abcdefghijklmnopqrstuvwxyz01";
    rig_armed();
    for (i = 0; i < 8; i++) TEST_ASSERT_EQUAL(PROTO_OK, send_text(t64));
    TEST_ASSERT_EQUAL(PROTO_E_BUSY, send_text(t64));
    TEST_ASSERT_EQUAL(PROTO_E_BUSY, send_move(100, 0, 0, 0));
    TEST_ASSERT_TRUE(R.p.job_count <= PROTO_JOB_QUEUE);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));   /* a refusal is not a strike */
}

static void test_report_queue_never_holds_more_than_64_reports(void)
{
    int i;
    rig_armed();
    for (i = 0; i < 8; i++) TEST_ASSERT_EQUAL(PROTO_OK, send_text("abcdefghijklmnopqrstuvwxyz0123456789abcdefghijklmnopqrstuvwxyz01"));
    TEST_ASSERT_TRUE(R.p.ring_count <= PROTO_RING_LEN);
    TEST_ASSERT_EQUAL(PROTO_RING_LEN, R.p.ring_count);
}

static void test_a_command_that_stalls_past_3_seconds_is_dropped_and_released(void)
{
    proto_report_t r; proto_event_t e; bool err = false; int neutral_count = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_DOWN, 0));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(3000, 0, 40, 50));   /* 75 reports * 50 ms = 3750: refused up front */
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(1000, 0, 10, 29));   /* 100 reports * 29 ms = 2900 ms */
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));             /* button goes down */
    ev_drain();
    R.now += 10;
    TEST_ASSERT_TRUE(proto_poll(&R.p, R.now, &r));             /* first move report starts the 3 s clock */
    R.now += 1400; rig_send(PROTO_OP_PING, NULL, 0);           /* the link stays alive but nothing polls the queue */
    R.now += 1400; rig_send(PROTO_OP_PING, NULL, 0);
    R.now += 300;
    (void)proto_poll(&R.p, R.now, &r);
    while (proto_event_pop(&R.p, &e)) if (e.code == PROTO_EV_ERROR && e.arg == PROTO_E_TIMEOUT) err = true;
    TEST_ASSERT_TRUE(err);
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
    while (proto_poll(&R.p, R.now, &r)) { TEST_ASSERT_TRUE(is_neutral(&r)); neutral_count++; }
    TEST_ASSERT_TRUE(neutral_count <= 3);
}

static void test_every_command_ends_with_everything_released(void)
{
    rig_armed_with(PROTO_PROFILE_COMPOSITE, true);
    send_move(30, 5, 0, 0);
    send_button(1, PROTO_ACT_CLICK, 30);
    send_button(2, PROTO_ACT_CLICK, 0);
    send_wheel(3, -2);
    send_key(0x08, 0x2C, PROTO_ACT_CLICK);
    send_text("hello World");
    send_consumer(0x00CD);
    rig_send(PROTO_OP_HOME, NULL, 0);
    TEST_ASSERT_TRUE(rig_run(NULL, 0, 3000) > 80);
    TEST_ASSERT_EQUAL(0, R.p.held_buttons);
    TEST_ASSERT_EQUAL(0, R.p.held_mods);
    TEST_ASSERT_EQUAL(0, R.p.held_key);
    TEST_ASSERT_EQUAL(0, R.p.held_usage);
}

static void test_queue_empty_event_fires_once_after_the_last_report(void)
{
    got_t g[16];
    rig_armed();
    send_move(20, 0, 0, 0);
    send_wheel(2, 0);
    ev_drain();
    rig_run(g, 16, 500);
    TEST_ASSERT_EQUAL(1, ev_count_code(PROTO_EV_QUEUE_EMPTY));
    rig_idle_ms(100);
    TEST_ASSERT_EQUAL(0, ev_count_code(PROTO_EV_QUEUE_EMPTY));
}

static void test_refused_commands_report_an_error_event(void)
{
    uint32_t arg = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(99, 0));
    TEST_ASSERT_TRUE(ev_seen(PROTO_EV_ERROR, &arg));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, arg);
}

/* ---- profiles ---- */
static void test_pointer_only_profile_refuses_keyboard_and_consumer(void)
{
    rig_armed_with(PROTO_PROFILE_POINTER_ONLY, false);
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_key(0, 4, PROTO_ACT_CLICK));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_text("a"));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_consumer(0xE9));
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(10, 0, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_wheel(1, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOME, NULL, 0));
}

static void test_keyboard_only_profile_refuses_pointer_commands(void)
{
    rig_armed_with(PROTO_PROFILE_KEYBOARD_ONLY, false);
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_move(10, 0, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_button(1, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_wheel(1, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, rig_send(PROTO_OP_HOME, NULL, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 4, PROTO_ACT_CLICK));
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("ok"));
    TEST_ASSERT_EQUAL(PROTO_OK, send_consumer(0xE9));
}

static void test_ble_hid_profile_has_both_devices(void)
{
    rig_armed_with(PROTO_PROFILE_BLE_HID, false);
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(10, 0, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("ok"));
}

/* ---- opcodes ---- */
static void test_unknown_authentic_opcode_is_refused_without_a_strike(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_OPCODE, rig_send(0x7F, NULL, 0));
    TEST_ASSERT_EQUAL(0, R.p.bad_frames);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_PING, NULL, 0));   /* counter was consumed, session intact */
}

void run_commands(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_button_click_is_down_hold_up);
    RUN_TEST(test_button_click_default_hold_is_20_ms);
    RUN_TEST(test_button_down_stays_down_until_up_and_moves_carry_it);
    RUN_TEST(test_button_hold_limit_is_2000_ms);
    RUN_TEST(test_button_rejects_bad_fields);
    RUN_TEST(test_key_tap_down_up);
    RUN_TEST(test_key_down_holds_until_up_and_no_auto_repeat);
    RUN_TEST(test_key_shift_refused_unless_the_profile_allows_it);
    RUN_TEST(test_key_rejects_invalid_usage_action_and_length);
    RUN_TEST(test_text_types_each_character_down_then_up_at_a_fixed_pace);
    RUN_TEST(test_text_repeated_letters_are_separated_by_a_release);
    RUN_TEST(test_text_64_characters_finish_inside_3_seconds_and_65_are_refused);
    RUN_TEST(test_text_shifted_character_refused_without_shift_profile);
    RUN_TEST(test_text_shifted_character_typed_with_shift_when_profile_allows);
    RUN_TEST(test_text_with_an_untypable_character_types_nothing);
    RUN_TEST(test_consumer_taps_an_allowed_usage);
    RUN_TEST(test_consumer_refuses_usages_outside_the_allow_list);
    RUN_TEST(test_hold_blocks_every_motion_command_until_release);
    RUN_TEST(test_hold_flushes_the_queue_and_releases_everything);
    RUN_TEST(test_release_all_flushes_and_sends_three_neutral_reports);
    RUN_TEST(test_hold_and_release_are_idempotent);
    RUN_TEST(test_control_commands_reject_payloads);
    RUN_TEST(test_expect_confirm_sets_pending_and_the_white_pulse);
    RUN_TEST(test_expect_confirm_timeout_bounds);
    RUN_TEST(test_expect_confirm_twice_is_busy);
    RUN_TEST(test_expect_confirm_rejects_a_short_payload);
    RUN_TEST(test_ninth_queued_command_is_refused_as_busy);
    RUN_TEST(test_report_queue_never_holds_more_than_64_reports);
    RUN_TEST(test_a_command_that_stalls_past_3_seconds_is_dropped_and_released);
    RUN_TEST(test_every_command_ends_with_everything_released);
    RUN_TEST(test_queue_empty_event_fires_once_after_the_last_report);
    RUN_TEST(test_refused_commands_report_an_error_event);
    RUN_TEST(test_pointer_only_profile_refuses_keyboard_and_consumer);
    RUN_TEST(test_keyboard_only_profile_refuses_pointer_commands);
    RUN_TEST(test_ble_hid_profile_has_both_devices);
    RUN_TEST(test_unknown_authentic_opcode_is_refused_without_a_strike);
}
