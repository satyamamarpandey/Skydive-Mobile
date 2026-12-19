/* Stop button gestures (glue_btn.c) and how they drive the core. */
#include "helpers.h"
#include "glue.h"

static glue_btn_t B;
static proto_btn_t ev;

/* feed one sample; returns true and sets ev when a gesture fired */
static bool feed(bool down, bool latched, uint32_t t) { return glue_btn_feed(&B, down, latched, t, &ev); }

static void test_btn_press_is_reported_on_the_down_edge_itself(void)
{
    glue_btn_init(&B, false);
    TEST_ASSERT_FALSE(feed(false, false, 100));
    TEST_ASSERT_TRUE(feed(true, false, 101));            /* the very first sample with the button down */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
    TEST_ASSERT_FALSE(feed(true, true, 102));            /* held: no repeat */
    TEST_ASSERT_FALSE(feed(true, true, 2000));
}

static void test_btn_contact_bounce_on_release_is_not_a_second_press(void)
{
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, false, 1000));
    TEST_ASSERT_FALSE(feed(false, true, 1100));
    TEST_ASSERT_FALSE(feed(true, true, 1105));           /* bounce: up for 5 ms only */
    TEST_ASSERT_FALSE(feed(false, true, 1110));
    TEST_ASSERT_FALSE(feed(true, true, 1112));
    TEST_ASSERT_FALSE(feed(false, true, 1120));
    TEST_ASSERT_FALSE(feed(false, true, 1160));          /* now really released */
    TEST_ASSERT_TRUE(feed(true, true, 1400));            /* a genuine new press is seen */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
}

static void test_btn_double_press_on_a_latched_board_gives_double(void)
{
    uint32_t t = 5000;
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, true, t));               /* first press, board already STOPPED */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
    (void)feed(false, true, t + 10); (void)feed(false, true, t + 60);
    TEST_ASSERT_TRUE(feed(true, true, t + 200));
    TEST_ASSERT_EQUAL(PROTO_BTN_DOUBLE, ev);
}

static void test_btn_double_press_on_a_running_board_never_unlatches(void)
{
    /* ARMED board: press 1 stops it. Press 2 arrives with the board latched but press 1 was not. */
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, false, 5000));           /* board ARMED at this instant */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
    (void)feed(false, true, 5050); (void)feed(false, true, 5100);
    TEST_ASSERT_TRUE(feed(true, true, 5200));            /* board now STOPPED */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);              /* a second PRESS, not DOUBLE */
}

static void test_btn_mashing_never_unlatches(void)
{
    uint32_t t = 10000;
    int i, doubles = 0;
    glue_btn_init(&B, false);
    for (i = 0; i < 12; i++) {                           /* a panicked mash: 120 ms down, 120 ms up */
        uint32_t k;
        for (k = 0; k < 120; k++) if (feed(true, i > 0, t++) && ev == PROTO_BTN_DOUBLE) doubles++;
        for (k = 0; k < 120; k++) if (feed(false, i > 0, t++) && ev == PROTO_BTN_DOUBLE) doubles++;
    }
    TEST_ASSERT_EQUAL(0, doubles);
}

static void test_btn_second_press_after_the_window_is_a_new_first_press(void)
{
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, true, 1000));
    (void)feed(false, true, 1050); (void)feed(false, true, 1100);
    TEST_ASSERT_TRUE(feed(true, true, 1000 + GLUE_BTN_DOUBLE_WINDOW_MS + 1));
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
}

static void test_btn_hold_for_five_seconds_gives_long5_once(void)
{
    uint32_t t = 2000, n = 0;
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, false, t));
    for (; t < 2000 + GLUE_BTN_LONG_MS - 1; t++) TEST_ASSERT_FALSE(feed(true, true, t));   /* 4.999 s: nothing */
    for (; t < 2000 + GLUE_BTN_LONG_MS + 3000; t++) if (feed(true, true, t)) { n++; TEST_ASSERT_EQUAL(PROTO_BTN_LONG5, ev); }
    TEST_ASSERT_EQUAL(1, n);
}

static void test_btn_long5_can_happen_again_after_a_release(void)
{
    uint32_t t = 100, n = 0, round;
    glue_btn_init(&B, false);
    for (round = 0; round < 2; round++) {
        uint32_t k;
        for (k = 0; k < GLUE_BTN_LONG_MS + 10; k++) if (feed(true, false, t++) && ev == PROTO_BTN_LONG5) n++;
        for (k = 0; k < 1000; k++) (void)feed(false, false, t++);
    }
    TEST_ASSERT_EQUAL(2, n);
}

static void test_btn_held_at_boot_gives_no_press_but_still_reaches_long5(void)
{
    uint32_t t = 0, presses = 0, longs = 0;
    glue_btn_init(&B, true);
    for (; t < GLUE_BTN_LONG_MS + 50; t++) {
        if (feed(true, false, t)) { if (ev == PROTO_BTN_PRESS) presses++; if (ev == PROTO_BTN_LONG5) longs++; }
    }
    TEST_ASSERT_EQUAL(0, presses);
    TEST_ASSERT_EQUAL(1, longs);
}

static void test_btn_one_sample_glitch_still_counts_as_a_press(void)
{
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, false, 777));            /* the ISR saw an edge: the caller passes true once */
    TEST_ASSERT_EQUAL(PROTO_BTN_PRESS, ev);
    TEST_ASSERT_FALSE(feed(false, true, 778));
}

static void test_btn_counter_wrap_does_not_break_gestures(void)
{
    uint32_t t = 0xFFFFFFF0u;
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, true, t));
    (void)feed(false, true, t + 5); (void)feed(false, true, t + 40);
    TEST_ASSERT_TRUE(feed(true, true, t + 100));         /* wraps past zero */
    TEST_ASSERT_EQUAL(PROTO_BTN_DOUBLE, ev);
}

/* ---- with the real core ---- */
static void test_btn_press_stops_an_armed_core_and_double_press_releases_the_latch(void)
{
    uint32_t t = R.now = 50000;
    rig_armed();
    t = R.now;
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, proto_state(&R.p) == PROTO_ST_STOPPED, t));
    proto_button(&R.p, t, ev);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    t += 1000;
    (void)feed(false, true, t - 900); (void)feed(false, true, t - 800);
    TEST_ASSERT_TRUE(feed(true, proto_state(&R.p) == PROTO_ST_STOPPED, t));
    proto_button(&R.p, t, ev);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));   /* first press of a pair: still latched */
    (void)feed(false, true, t + 50); (void)feed(false, true, t + 100);
    TEST_ASSERT_TRUE(feed(true, true, t + 200));
    TEST_ASSERT_EQUAL(PROTO_BTN_DOUBLE, ev);
    proto_button(&R.p, t + 200, ev);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_btn_double_press_on_an_armed_core_ends_stopped_not_idle(void)
{
    uint32_t t;
    rig_armed();
    t = R.now;
    glue_btn_init(&B, false);
    TEST_ASSERT_TRUE(feed(true, proto_state(&R.p) == PROTO_ST_STOPPED, t));
    proto_button(&R.p, t, ev);
    (void)feed(false, true, t + 50); (void)feed(false, true, t + 100);
    TEST_ASSERT_TRUE(feed(true, proto_state(&R.p) == PROTO_ST_STOPPED, t + 150));
    proto_button(&R.p, t + 150, ev);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
}

void run_glue_btn(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_btn_press_is_reported_on_the_down_edge_itself);
    RUN_TEST(test_btn_contact_bounce_on_release_is_not_a_second_press);
    RUN_TEST(test_btn_double_press_on_a_latched_board_gives_double);
    RUN_TEST(test_btn_double_press_on_a_running_board_never_unlatches);
    RUN_TEST(test_btn_mashing_never_unlatches);
    RUN_TEST(test_btn_second_press_after_the_window_is_a_new_first_press);
    RUN_TEST(test_btn_hold_for_five_seconds_gives_long5_once);
    RUN_TEST(test_btn_long5_can_happen_again_after_a_release);
    RUN_TEST(test_btn_held_at_boot_gives_no_press_but_still_reaches_long5);
    RUN_TEST(test_btn_one_sample_glitch_still_counts_as_a_press);
    RUN_TEST(test_btn_counter_wrap_does_not_break_gestures);
    RUN_TEST(test_btn_press_stops_an_armed_core_and_double_press_releases_the_latch);
    RUN_TEST(test_btn_double_press_on_an_armed_core_ends_stopped_not_idle);
}
