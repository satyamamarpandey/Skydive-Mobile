/* LED pattern generator (glue_led.c). */
#include "helpers.h"
#include "glue.h"

static bool lit(glue_rgb_t c) { return c.r || c.g || c.b; }

/* count the blinks (rising edges) in each lit group of one cycle, groups separated by >= 1 s dark */
static int groups(const glue_led_t *l, uint16_t value, int out[8], bool *zero_long)
{
    uint32_t cycle = glue_led_code_cycle_ms(value), t, dark = 100000, ng = 0, lit_run = 0;
    bool prev = false;
    int cur = 0;
    for (t = 0; t < cycle; t++) {
        bool on = lit(glue_led_render(l, PROTO_LED_BLUE_PAIR, 1000 + t));
        if (on) { lit_run++; dark = 0; } else { if (dark < 100000) dark++; if (prev && lit_run > 700) *zero_long = true; lit_run = 0; }
        if (on && !prev) cur++;
        prev = on;
        if (!on && dark == 1000 && cur) { out[ng++] = cur; cur = 0; }
        if (ng >= 7) break;
    }
    if (cur && ng < 8) out[ng++] = cur;
    return (int)ng;
}

static void test_led_solid_states(void)
{
    glue_led_t l; uint32_t t;
    glue_led_init(&l);
    for (t = 0; t < 5000; t += 37) {
        TEST_ASSERT_FALSE(lit(glue_led_render(&l, PROTO_LED_OFF, t)));
        TEST_ASSERT_TRUE(glue_led_render(&l, PROTO_LED_RED, t).r == 255 && glue_led_render(&l, PROTO_LED_RED, t).g == 0);
        TEST_ASSERT_TRUE(glue_led_render(&l, PROTO_LED_AMBER, t).r > 0 && glue_led_render(&l, PROTO_LED_AMBER, t).g > 0);
    }
}

static void test_led_slow_green_is_a_short_flash_every_two_seconds(void)
{
    glue_led_t l; uint32_t on = 0, t;
    glue_led_init(&l);
    for (t = 0; t < 2000; t++) {
        glue_rgb_t c = glue_led_render(&l, PROTO_LED_GREEN_SLOW, t);
        if (lit(c)) { on++; TEST_ASSERT_TRUE(c.g > 0 && c.r == 0 && c.b == 0); }
    }
    TEST_ASSERT_EQUAL(150, on);
    TEST_ASSERT_TRUE(lit(glue_led_render(&l, PROTO_LED_GREEN_SLOW, 4000)));
}

static void test_led_pairing_pattern_is_blue_and_distinct_from_the_other_states(void)
{
    glue_led_t l; uint32_t t; int edges = 0; bool prev = false;
    glue_led_init(&l);
    for (t = 0; t < 1600; t++) {
        glue_rgb_t c = glue_led_render(&l, PROTO_LED_BLUE_PAIR, t);
        bool on = lit(c);
        if (on) TEST_ASSERT_TRUE(c.b == 255 && c.r == 0 && c.g == 0);
        if (on && !prev) edges++;
        prev = on;
    }
    TEST_ASSERT_EQUAL(2, edges);                          /* a double blink per 1.6 s */
}

static void test_led_confirm_pulse_ramps_up_and_down_in_white(void)
{
    glue_led_t l;
    glue_rgb_t lo, hi, mid;
    glue_led_init(&l);
    lo = glue_led_render(&l, PROTO_LED_WHITE_PULSE, 0);
    hi = glue_led_render(&l, PROTO_LED_WHITE_PULSE, 500);
    mid = glue_led_render(&l, PROTO_LED_WHITE_PULSE, 250);
    TEST_ASSERT_EQUAL(0, lo.r);
    TEST_ASSERT_EQUAL(255, hi.r);
    TEST_ASSERT_TRUE(mid.r > lo.r && mid.r < hi.r);
    TEST_ASSERT_TRUE(hi.r == hi.g && hi.g == hi.b);
}

static void test_led_pairing_code_is_blinked_as_four_digit_groups(void)
{
    glue_led_t l; int g[8] = {0}; bool zl = false; int n;
    glue_led_init(&l);
    glue_led_code(&l, 4273, 1000);
    n = groups(&l, 4273, g, &zl);
    TEST_ASSERT_EQUAL(4, n);
    TEST_ASSERT_EQUAL(4, g[0]);
    TEST_ASSERT_EQUAL(2, g[1]);
    TEST_ASSERT_EQUAL(7, g[2]);
    TEST_ASSERT_EQUAL(3, g[3]);
    TEST_ASSERT_FALSE(zl);
}

static void test_led_every_code_fits_twice_in_the_pairing_window(void)
{
    /* worst case 9999: the user must be able to see the whole code at least twice after the pair frame */
    TEST_ASSERT_TRUE(2u * glue_led_code_cycle_ms(9999) <= PROTO_PAIR_WINDOW_MS);
    TEST_ASSERT_TRUE(glue_led_code_cycle_ms(12345) == glue_led_code_cycle_ms(9999));   /* out of range is clamped */
}

static void test_led_a_zero_digit_is_one_long_blink(void)
{
    glue_led_t l; int g[8] = {0}; bool zl = false; int n;
    glue_led_init(&l);
    glue_led_code(&l, 5, 1000);                          /* 0005: three long blinks, then five short ones */
    n = groups(&l, 5, g, &zl);
    TEST_ASSERT_EQUAL(4, n);
    TEST_ASSERT_EQUAL(1, g[0]);
    TEST_ASSERT_EQUAL(1, g[1]);
    TEST_ASSERT_EQUAL(1, g[2]);
    TEST_ASSERT_EQUAL(5, g[3]);
    TEST_ASSERT_TRUE(zl);
}

static void test_led_pairing_code_repeats_and_is_white_not_blue(void)
{
    glue_led_t l; uint32_t cycle, t; bool same = true;
    glue_led_init(&l);
    glue_led_code(&l, 9099, 5000);
    cycle = glue_led_code_cycle_ms(9099);
    for (t = 0; t < cycle; t += 7) {
        glue_rgb_t a = glue_led_render(&l, PROTO_LED_BLUE_PAIR, 5000 + t);
        glue_rgb_t b = glue_led_render(&l, PROTO_LED_BLUE_PAIR, 5000 + t + cycle);
        if (a.r != b.r || a.g != b.g || a.b != b.b) same = false;
        if (lit(a)) TEST_ASSERT_TRUE(a.r == 255 && a.g == 255 && a.b == 255);
    }
    TEST_ASSERT_TRUE(same);
}

static void test_led_code_display_ends_when_stopped_and_only_shows_while_pairing(void)
{
    glue_led_t l;
    glue_led_init(&l);
    glue_led_code(&l, 17, 0);
    TEST_ASSERT_FALSE(lit(glue_led_render(&l, PROTO_LED_RED, 100)) && glue_led_render(&l, PROTO_LED_RED, 100).g);   /* red stays red */
    glue_led_code_stop(&l);
    TEST_ASSERT_TRUE(lit(glue_led_render(&l, PROTO_LED_BLUE_PAIR, 0)));
    TEST_ASSERT_TRUE(glue_led_render(&l, PROTO_LED_BLUE_PAIR, 0).b == 255 && glue_led_render(&l, PROTO_LED_BLUE_PAIR, 0).r == 0);
}

void run_glue_led(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_led_solid_states);
    RUN_TEST(test_led_slow_green_is_a_short_flash_every_two_seconds);
    RUN_TEST(test_led_pairing_pattern_is_blue_and_distinct_from_the_other_states);
    RUN_TEST(test_led_confirm_pulse_ramps_up_and_down_in_white);
    RUN_TEST(test_led_pairing_code_is_blinked_as_four_digit_groups);
    RUN_TEST(test_led_every_code_fits_twice_in_the_pairing_window);
    RUN_TEST(test_led_a_zero_digit_is_one_long_blink);
    RUN_TEST(test_led_pairing_code_repeats_and_is_white_not_blue);
    RUN_TEST(test_led_code_display_ends_when_stopped_and_only_shows_while_pairing);
}
