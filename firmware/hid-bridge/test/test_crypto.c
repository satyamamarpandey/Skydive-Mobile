#include "helpers.h"
#include <stdlib.h>

static int hexval(char c) { return c <= '9' ? c - '0' : (c | 32) - 'a' + 10; }
static size_t unhex(const char *s, size_t n, uint8_t *out)
{
    size_t i;
    for (i = 0; i < n; i++) out[i] = (uint8_t)(hexval(s[2 * i]) << 4 | hexval(s[2 * i + 1]));
    return n;
}

static void check_rfc(int i)
{
    const vec_hmac_t *v = &VEC_HMAC[i];
    uint8_t key[200], data[200], mac[32], want[32];
    unhex(v->key, v->klen, key);
    unhex(v->data, v->dlen, data);
    unhex(v->mac, v->mlen, want);
    proto_hmac_sha256(key, v->klen, data, v->dlen, mac);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, mac, v->mlen);
}

static void test_rfc4231_case1(void) { check_rfc(0); }
static void test_rfc4231_case2_short_key(void) { check_rfc(1); }
static void test_rfc4231_case3(void) { check_rfc(2); }
static void test_rfc4231_case4_25_byte_key(void) { check_rfc(3); }
static void test_rfc4231_case5_truncated_to_128_bits(void) { check_rfc(4); }
static void test_rfc4231_case6_key_longer_than_block(void) { check_rfc(5); }
static void test_rfc4231_case7_long_key_and_long_data(void) { check_rfc(6); }

static void test_rfc_table_has_all_seven_cases(void) { TEST_ASSERT_EQUAL(7, VEC_HMAC_N); }

static void test_hmac_empty_message_matches_python_reference(void)
{
    /* HMAC-SHA-256(key = 32 zero bytes, msg = "") from Python hmac, pinned here */
    static const uint8_t want[32] = {
        0xb6, 0x13, 0x67, 0x9a, 0x08, 0x14, 0xd9, 0xec, 0x77, 0x2f, 0x95, 0xd7, 0x78, 0xc3, 0x5f, 0xc5,
        0xff, 0x16, 0x97, 0xc4, 0x93, 0x71, 0x56, 0x53, 0xc6, 0xc7, 0x12, 0x14, 0x42, 0x92, 0xc5, 0xad };
    uint8_t key[32] = {0}, mac[32];
    proto_hmac_sha256(key, 32, NULL, 0, mac);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, mac, 32);
}

static void test_ct_equal_semantics(void)
{
    uint8_t a[8] = {1,2,3,4,5,6,7,8}, b[8] = {1,2,3,4,5,6,7,8};
    TEST_ASSERT_TRUE(proto_ct_equal(a, b, 8));
    b[7] ^= 0x80;
    TEST_ASSERT_FALSE(proto_ct_equal(a, b, 8));
    b[7] ^= 0x80; b[0] ^= 1;
    TEST_ASSERT_FALSE(proto_ct_equal(a, b, 8));
    TEST_ASSERT_TRUE(proto_ct_equal(a, b, 0));
}

static void test_ctr0_matches_independent_reference(void)
{
    TEST_ASSERT_EQUAL_UINT32(VEC_CTR0, proto_ctr0(VEC_SECRET, VEC_NONCE));
}

static void test_ctr0_depends_on_secret_and_nonce(void)
{
    uint8_t nonce[16];
    memcpy(nonce, VEC_NONCE, 16);
    nonce[15] ^= 1;
    TEST_ASSERT_NOT_EQUAL(VEC_CTR0, proto_ctr0(VEC_SECRET, nonce));
    TEST_ASSERT_NOT_EQUAL(VEC_CTR0, proto_ctr0(VEC_SECRET2, VEC_NONCE));
}

static void test_check_value_matches_independent_reference(void)
{
    TEST_ASSERT_EQUAL(VEC_CHECK, proto_check_value(VEC_SECRET));
    TEST_ASSERT_EQUAL(VEC_CHECK2, proto_check_value(VEC_SECRET2));
}

static void test_check_value_always_two_digits(void)
{
    uint8_t s[32];
    int i, seen[100] = {0}, distinct = 0;
    srand(7);
    for (i = 0; i < 2000; i++) {
        int j;
        uint8_t v;
        for (j = 0; j < 32; j++) s[j] = (uint8_t)rand();
        v = proto_check_value(s);
        TEST_ASSERT_TRUE(v < 100);
        seen[v] = 1;
    }
    for (i = 0; i < 100; i++) distinct += seen[i];
    TEST_ASSERT_TRUE(distinct > 90);   /* roughly uniform */
}

void run_crypto(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_rfc4231_case1);
    RUN_TEST(test_rfc4231_case2_short_key);
    RUN_TEST(test_rfc4231_case3);
    RUN_TEST(test_rfc4231_case4_25_byte_key);
    RUN_TEST(test_rfc4231_case5_truncated_to_128_bits);
    RUN_TEST(test_rfc4231_case6_key_longer_than_block);
    RUN_TEST(test_rfc4231_case7_long_key_and_long_data);
    RUN_TEST(test_rfc_table_has_all_seven_cases);
    RUN_TEST(test_hmac_empty_message_matches_python_reference);
    RUN_TEST(test_ct_equal_semantics);
    RUN_TEST(test_ctr0_matches_independent_reference);
    RUN_TEST(test_ctr0_depends_on_secret_and_nonce);
    RUN_TEST(test_check_value_matches_independent_reference);
    RUN_TEST(test_check_value_always_two_digits);
}
