#include "helpers.h"

static void test_encoder_reproduces_every_reference_frame(void)
{
    size_t i;
    for (i = 0; i < VEC_FRAMES_N; i++) {
        const vec_frame_t *v = &VEC_FRAMES[i];
        uint8_t out[200], pl[200];
        uint8_t op; uint32_t ctr; const uint8_t *p; size_t n;
        TEST_ASSERT_EQUAL_MESSAGE(PROTO_OK, proto_frame_parse(v->frame, v->flen, &op, &ctr, &p, &n), v->name);
        memcpy(pl, p, n);
        TEST_ASSERT_EQUAL_MESSAGE(v->flen, proto_frame_encode(v->opcode, v->counter, pl, n, VEC_SECRET, out, sizeof out), v->name);
        TEST_ASSERT_EQUAL_HEX8_ARRAY_MESSAGE(v->frame, out, v->flen, v->name);
    }
}

static void test_every_reference_frame_parses_and_verifies(void)
{
    size_t i;
    for (i = 0; i < VEC_FRAMES_N; i++) {
        const vec_frame_t *v = &VEC_FRAMES[i];
        uint8_t op; uint32_t ctr; const uint8_t *p; size_t n;
        TEST_ASSERT_EQUAL(PROTO_OK, proto_frame_parse(v->frame, v->flen, &op, &ctr, &p, &n));
        TEST_ASSERT_EQUAL_MESSAGE(v->opcode, op, v->name);
        TEST_ASSERT_EQUAL_MESSAGE(v->counter, ctr, v->name);
        TEST_ASSERT_EQUAL_MESSAGE(v->flen - PROTO_MIN_FRAME, n, v->name);
        TEST_ASSERT_TRUE_MESSAGE(proto_frame_mac_ok(v->frame, v->flen, VEC_SECRET), v->name);
        TEST_ASSERT_FALSE_MESSAGE(proto_frame_mac_ok(v->frame, v->flen, VEC_SECRET2), v->name);
    }
}

static void test_counter_is_little_endian_in_bytes_2_to_5(void)
{
    uint8_t f[200];
    size_t n = proto_frame_encode(PROTO_OP_PING, 0x04030201u, NULL, 0, VEC_SECRET, f, sizeof f);
    TEST_ASSERT_EQUAL(14, n);
    TEST_ASSERT_EQUAL_HEX8(1, f[0]);
    TEST_ASSERT_EQUAL_HEX8(PROTO_OP_PING, f[1]);
    TEST_ASSERT_EQUAL_HEX8(1, f[2]); TEST_ASSERT_EQUAL_HEX8(2, f[3]);
    TEST_ASSERT_EQUAL_HEX8(3, f[4]); TEST_ASSERT_EQUAL_HEX8(4, f[5]);
}

static void test_largest_frame_is_180_bytes(void)
{
    uint8_t f[200], pl[PROTO_MAX_PAYLOAD] = {0};
    TEST_ASSERT_EQUAL(180, proto_frame_encode(PROTO_OP_TEXT, 1, pl, sizeof pl, VEC_SECRET, f, sizeof f));
}

static void test_payload_over_166_bytes_is_not_encoded(void)
{
    uint8_t f[300], pl[200] = {0};
    TEST_ASSERT_EQUAL(0, proto_frame_encode(PROTO_OP_TEXT, 1, pl, 167, VEC_SECRET, f, sizeof f));
}

static void test_encoder_refuses_a_buffer_that_is_too_small(void)
{
    uint8_t f[13];
    TEST_ASSERT_EQUAL(0, proto_frame_encode(PROTO_OP_PING, 1, NULL, 0, VEC_SECRET, f, sizeof f));
}

static void test_parse_length_bounds(void)
{
    uint8_t f[200] = {0}, op; uint32_t c; const uint8_t *p; size_t n;
    f[0] = 1;
    TEST_ASSERT_EQUAL(PROTO_E_LEN, proto_frame_parse(f, 0, &op, &c, &p, &n));
    TEST_ASSERT_EQUAL(PROTO_E_LEN, proto_frame_parse(f, 13, &op, &c, &p, &n));
    TEST_ASSERT_EQUAL(PROTO_OK, proto_frame_parse(f, 14, &op, &c, &p, &n));
    TEST_ASSERT_EQUAL(0, n);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_frame_parse(f, 180, &op, &c, &p, &n));
    TEST_ASSERT_EQUAL(166, n);
    TEST_ASSERT_EQUAL(PROTO_E_LEN, proto_frame_parse(f, 181, &op, &c, &p, &n));
    TEST_ASSERT_EQUAL(PROTO_E_LEN, proto_frame_parse(NULL, 20, &op, &c, &p, &n));
}

static void test_parse_rejects_every_unknown_version(void)
{
    int v;
    for (v = 0; v < 256; v++) {
        uint8_t f[14] = {0}, op; uint32_t c; const uint8_t *p; size_t n;
        f[0] = (uint8_t)v;
        TEST_ASSERT_EQUAL(v == 1 ? PROTO_OK : PROTO_E_VERSION, proto_frame_parse(f, 14, &op, &c, &p, &n));
    }
}

static void test_mac_detects_every_single_bit_flip_in_a_frame(void)
{
    const vec_frame_t *v = &VEC_FRAMES[2];   /* move_default */
    size_t bit;
    for (bit = 0; bit < v->flen * 8; bit++) {
        uint8_t f[200];
        memcpy(f, v->frame, v->flen);
        f[bit / 8] ^= (uint8_t)(1u << (bit % 8));
        TEST_ASSERT_FALSE(proto_frame_mac_ok(f, v->flen, VEC_SECRET));
    }
}

static void test_mac_ok_refuses_bad_lengths(void)
{
    uint8_t f[200] = {1};
    TEST_ASSERT_FALSE(proto_frame_mac_ok(f, 13, VEC_SECRET));
    TEST_ASSERT_FALSE(proto_frame_mac_ok(f, 181, VEC_SECRET));
    TEST_ASSERT_FALSE(proto_frame_mac_ok(NULL, 20, VEC_SECRET));
}

static size_t ev(uint8_t code, uint32_t arg, uint8_t *out)
{
    proto_event_t e; e.code = code; e.arg = arg;
    return proto_event_encode(&e, VEC_NONCE, out, 64);
}

static void test_event_state_error_confirm_layouts(void)
{
    uint8_t o[64];
    TEST_ASSERT_EQUAL(3, ev(PROTO_EV_STATE, PROTO_ST_STOPPED, o));
    TEST_ASSERT_EQUAL_HEX8(1, o[0]); TEST_ASSERT_EQUAL_HEX8(0x01, o[1]); TEST_ASSERT_EQUAL_HEX8(3, o[2]);
    TEST_ASSERT_EQUAL(3, ev(PROTO_EV_ERROR, PROTO_E_HOLD, o));
    TEST_ASSERT_EQUAL_HEX8(0x05, o[1]); TEST_ASSERT_EQUAL_HEX8(PROTO_E_HOLD, o[2]);
    TEST_ASSERT_EQUAL(6, ev(PROTO_EV_CONFIRM, 0xC0FFEE01u, o));
    TEST_ASSERT_EQUAL_HEX8(0x03, o[1]);
    TEST_ASSERT_EQUAL_HEX8(0x01, o[2]); TEST_ASSERT_EQUAL_HEX8(0xEE, o[3]);
    TEST_ASSERT_EQUAL_HEX8(0xFF, o[4]); TEST_ASSERT_EQUAL_HEX8(0xC0, o[5]);
}

static void test_event_bare_and_nonce_layouts(void)
{
    uint8_t o[64];
    TEST_ASSERT_EQUAL(2, ev(PROTO_EV_STOPPED, 0, o));      TEST_ASSERT_EQUAL_HEX8(0x02, o[1]);
    TEST_ASSERT_EQUAL(2, ev(PROTO_EV_QUEUE_EMPTY, 0, o));  TEST_ASSERT_EQUAL_HEX8(0x04, o[1]);
    TEST_ASSERT_EQUAL(2, ev(PROTO_EV_CONFIRM_TIMEOUT, 0, o)); TEST_ASSERT_EQUAL_HEX8(0x07, o[1]);
    TEST_ASSERT_EQUAL(18, ev(PROTO_EV_NONCE_NEEDED, 0, o));
    TEST_ASSERT_EQUAL_HEX8(0x06, o[1]);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(VEC_NONCE, o + 2, 16);
}

static void test_local_events_never_encode_to_the_wire(void)
{
    uint8_t o[64];
    TEST_ASSERT_EQUAL(0, ev(PROTO_EV_DROP_LINK, 0, o));
    TEST_ASSERT_EQUAL(0, ev(PROTO_EV_SECRET_COMMIT, 0, o));
    TEST_ASSERT_EQUAL(0, ev(PROTO_EV_SECRET_ERASE, 0, o));
    TEST_ASSERT_EQUAL(0, ev(PROTO_EV_PAIR_CODE, 4207, o));
    TEST_ASSERT_EQUAL(0, ev(0, 0, o));
}

static void test_info_layout(void)
{
    proto_t p;
    uint8_t out[14];
    static const uint8_t fw[3] = {1, 2, 3}, hash[8] = {9, 8, 7, 6, 5, 4, 3, 2};
    proto_init(&p, PROTO_PROFILE_POINTER_ONLY, false);
    TEST_ASSERT_EQUAL(14, proto_info_encode(&p, fw, hash, out));
    TEST_ASSERT_EQUAL_HEX8(1, out[0]);
    TEST_ASSERT_EQUAL_HEX8(1, out[1]); TEST_ASSERT_EQUAL_HEX8(2, out[2]); TEST_ASSERT_EQUAL_HEX8(3, out[3]);
    TEST_ASSERT_EQUAL_HEX8(PROTO_PROFILE_POINTER_ONLY, out[4]);
    TEST_ASSERT_EQUAL_HEX8(PROTO_ST_IDLE, out[5]);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(hash, out + 6, 8);
}

#include "proto_uuids.h"

static void test_uuid_strings_match_the_pinned_reference_list(void)
{
    TEST_ASSERT_EQUAL_STRING(VEC_UUID_SERVICE, PROTO_UUID_SERVICE);
    TEST_ASSERT_EQUAL_STRING(VEC_UUID_COMMAND, PROTO_UUID_COMMAND);
    TEST_ASSERT_EQUAL_STRING(VEC_UUID_EVENT, PROTO_UUID_EVENT);
    TEST_ASSERT_EQUAL_STRING(VEC_UUID_INFO, PROTO_UUID_INFO);
}

static void check_le(const char *s, const uint8_t le[16])
{
    uint8_t be[16]; int i, n = 0;
    for (i = 0; s[i] && n < 16; i++) {
        int hi, lo;
        if (s[i] == '-') continue;
        hi = s[i] <= '9' ? s[i] - '0' : s[i] - 'a' + 10;
        i++;
        lo = s[i] <= '9' ? s[i] - '0' : s[i] - 'a' + 10;
        be[n++] = (uint8_t)(hi << 4 | lo);
    }
    for (i = 0; i < 16; i++) TEST_ASSERT_EQUAL_HEX8(be[15 - i], le[i]);
}

static void test_uuid_little_endian_arrays_are_the_byte_reverse_of_the_strings(void)
{
    static const uint8_t a[16] = PROTO_UUID_SERVICE_LE, b[16] = PROTO_UUID_COMMAND_LE,
                         c[16] = PROTO_UUID_EVENT_LE, d[16] = PROTO_UUID_INFO_LE;
    check_le(PROTO_UUID_SERVICE, a); check_le(PROTO_UUID_COMMAND, b);
    check_le(PROTO_UUID_EVENT, c);   check_le(PROTO_UUID_INFO, d);
}

static void test_the_four_uuids_are_distinct_version_4(void)
{
    const char *u[4] = {PROTO_UUID_SERVICE, PROTO_UUID_COMMAND, PROTO_UUID_EVENT, PROTO_UUID_INFO};
    int i, j;
    for (i = 0; i < 4; i++) {
        TEST_ASSERT_EQUAL_CHAR('4', u[i][14]);
        for (j = i + 1; j < 4; j++) TEST_ASSERT_TRUE(strcmp(u[i], u[j]) != 0);
    }
}

void run_codec(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_encoder_reproduces_every_reference_frame);
    RUN_TEST(test_every_reference_frame_parses_and_verifies);
    RUN_TEST(test_counter_is_little_endian_in_bytes_2_to_5);
    RUN_TEST(test_largest_frame_is_180_bytes);
    RUN_TEST(test_payload_over_166_bytes_is_not_encoded);
    RUN_TEST(test_encoder_refuses_a_buffer_that_is_too_small);
    RUN_TEST(test_parse_length_bounds);
    RUN_TEST(test_parse_rejects_every_unknown_version);
    RUN_TEST(test_mac_detects_every_single_bit_flip_in_a_frame);
    RUN_TEST(test_mac_ok_refuses_bad_lengths);
    RUN_TEST(test_event_state_error_confirm_layouts);
    RUN_TEST(test_event_bare_and_nonce_layouts);
    RUN_TEST(test_local_events_never_encode_to_the_wire);
    RUN_TEST(test_info_layout);
    RUN_TEST(test_uuid_strings_match_the_pinned_reference_list);
    RUN_TEST(test_uuid_little_endian_arrays_are_the_byte_reverse_of_the_strings);
    RUN_TEST(test_the_four_uuids_are_distinct_version_4);
}
