#include "helpers.h"

static void test_every_reference_key_maps_to_the_expected_usage(void)
{
    size_t i;
    for (i = 0; i < VEC_KEYS_N; i++) {
        uint8_t u = 0; bool sh = false;
        TEST_ASSERT_TRUE_MESSAGE(proto_keymap_char((char)VEC_KEYS[i].c, &u, &sh), "mapped");
        TEST_ASSERT_EQUAL_MESSAGE(VEC_KEYS[i].usage, u, "usage");
        TEST_ASSERT_EQUAL_MESSAGE(VEC_KEYS[i].shift, sh, "shift");
    }
}

static void test_exactly_the_reference_characters_are_mapped(void)
{
    int c, mapped = 0;
    for (c = 0; c < 256; c++) {
        uint8_t u; bool sh;
        if (proto_keymap_char((char)c, &u, &sh)) mapped++;
    }
    TEST_ASSERT_EQUAL((int)VEC_KEYS_N, mapped);
    TEST_ASSERT_EQUAL(97, mapped);
}

static void test_unmapped_characters_are_rejected(void)
{
    int i;
    for (i = 0; i < VEC_UNMAPPED_N; i++) {
        uint8_t u; bool sh;
        TEST_ASSERT_FALSE(proto_keymap_char((char)VEC_UNMAPPED[i], &u, &sh));
    }
}

static void test_unshifted_set_needs_no_shift(void)
{
    const char *s = "the quick brown fox 0123456789 -=[]\\;'`,./\n\t";
    for (; *s; s++) {
        uint8_t u; bool sh = true;
        TEST_ASSERT_TRUE(proto_keymap_char(*s, &u, &sh));
        TEST_ASSERT_FALSE(sh);
        TEST_ASSERT_TRUE(u != 0);
    }
}

static void test_shifted_characters_share_the_usage_of_their_base_key(void)
{
    uint8_t a, b; bool sh;
    proto_keymap_char('a', &a, &sh); proto_keymap_char('A', &b, &sh);
    TEST_ASSERT_EQUAL(a, b); TEST_ASSERT_TRUE(sh);
    proto_keymap_char('1', &a, &sh); proto_keymap_char('!', &b, &sh);
    TEST_ASSERT_EQUAL(a, b); TEST_ASSERT_TRUE(sh);
    proto_keymap_char('0', &a, &sh); proto_keymap_char(')', &b, &sh);
    TEST_ASSERT_EQUAL(a, b); TEST_ASSERT_TRUE(sh);
}

static void test_usage_validity_bounds(void)
{
    TEST_ASSERT_FALSE(proto_usage_valid(0x00));
    TEST_ASSERT_FALSE(proto_usage_valid(0x03));
    TEST_ASSERT_TRUE(proto_usage_valid(0x04));
    TEST_ASSERT_TRUE(proto_usage_valid(0x73));
    TEST_ASSERT_FALSE(proto_usage_valid(0x74));
    TEST_ASSERT_FALSE(proto_usage_valid(0xDF));
    TEST_ASSERT_TRUE(proto_usage_valid(0xE0));
    TEST_ASSERT_TRUE(proto_usage_valid(0xE7));
    TEST_ASSERT_FALSE(proto_usage_valid(0xE8));
}

static void test_consumer_allow_list_is_exactly_eight_usages(void)
{
    unsigned u, n = 0;
    for (u = 0; u < 0x10000; u++) if (proto_consumer_allowed((uint16_t)u)) n++;
    TEST_ASSERT_EQUAL(8, n);
    TEST_ASSERT_TRUE(proto_consumer_allowed(0x00E9));
    TEST_ASSERT_TRUE(proto_consumer_allowed(0x0223));
    TEST_ASSERT_FALSE(proto_consumer_allowed(0x0030));   /* power: never */
    TEST_ASSERT_FALSE(proto_consumer_allowed(0));
}

void run_keymap(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_every_reference_key_maps_to_the_expected_usage);
    RUN_TEST(test_exactly_the_reference_characters_are_mapped);
    RUN_TEST(test_unmapped_characters_are_rejected);
    RUN_TEST(test_unshifted_set_needs_no_shift);
    RUN_TEST(test_shifted_characters_share_the_usage_of_their_base_key);
    RUN_TEST(test_usage_validity_bounds);
    RUN_TEST(test_consumer_allow_list_is_exactly_eight_usages);
}
