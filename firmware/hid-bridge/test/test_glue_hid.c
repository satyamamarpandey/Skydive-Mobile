/* HID report bytes and descriptors (glue_hid.c), checked against a small HID descriptor parser. */
#include "helpers.h"
#include "glue.h"

typedef struct { unsigned in_bits[8]; unsigned out_bits[8]; int depth, min_depth; bool seen[8]; } desc_info_t;

/* Walk short items. Tracks Report Size / Count / ID and sums Input and Output bits per report ID. */
static bool parse(const uint8_t *d, size_t n, desc_info_t *info)
{
    unsigned size = 0, count = 0, rid = 0;
    size_t i = 0;
    memset(info, 0, sizeof *info);
    while (i < n) {
        uint8_t b = d[i];
        unsigned len = b & 3u, type = (b >> 2) & 3u, tag = b >> 4;
        uint32_t v = 0;
        unsigned k;
        if (b == 0xFE) return false;                        /* long items are not used */
        if (len == 3) len = 4;
        if (i + 1 + len > n) return false;
        for (k = 0; k < len; k++) v |= (uint32_t)d[i + 1 + k] << (8 * k);
        if (type == 1) {                                    /* global */
            if (tag == 7) size = v;
            else if (tag == 9) count = v;
            else if (tag == 8) { rid = v; if (rid >= 8) return false; info->seen[rid] = true; }
        } else if (type == 0) {                             /* main */
            if (tag == 8) info->in_bits[rid] += size * count;
            else if (tag == 9) info->out_bits[rid] += size * count;
            else if (tag == 10) info->depth++;
            else if (tag == 12) { info->depth--; if (info->depth < info->min_depth) info->min_depth = info->depth; }
        }
        i += 1 + len;
    }
    return info->depth == 0 && info->min_depth == 0;
}

static void test_hid_report_bytes_for_each_kind(void)
{
    proto_report_t r; uint8_t rid = 0, b[GLUE_HID_MAX_DATA]; size_t n;
    memset(&r, 0, sizeof r);
    r.kind = PROTO_RPT_MOUSE; r.buttons = 0x05; r.dx = -3; r.dy = 127; r.wheel = -1; r.pan = 1;
    n = glue_hid_encode(&r, &rid, b);
    TEST_ASSERT_EQUAL(5, n); TEST_ASSERT_EQUAL(GLUE_RID_MOUSE, rid);
    TEST_ASSERT_EQUAL_HEX8(0x05, b[0]); TEST_ASSERT_EQUAL_HEX8(0xFD, b[1]); TEST_ASSERT_EQUAL_HEX8(0x7F, b[2]);
    TEST_ASSERT_EQUAL_HEX8(0xFF, b[3]); TEST_ASSERT_EQUAL_HEX8(0x01, b[4]);
    memset(&r, 0, sizeof r);
    r.kind = PROTO_RPT_KEYBOARD; r.modifiers = 0x02; r.key = 0x04;
    n = glue_hid_encode(&r, &rid, b);
    TEST_ASSERT_EQUAL(8, n); TEST_ASSERT_EQUAL(GLUE_RID_KEYBOARD, rid);
    TEST_ASSERT_EQUAL_HEX8(0x02, b[0]); TEST_ASSERT_EQUAL_HEX8(0x00, b[1]); TEST_ASSERT_EQUAL_HEX8(0x04, b[2]); TEST_ASSERT_EQUAL_HEX8(0, b[7]);
    memset(&r, 0, sizeof r);
    r.kind = PROTO_RPT_CONSUMER; r.usage = 0x0223;
    n = glue_hid_encode(&r, &rid, b);
    TEST_ASSERT_EQUAL(2, n); TEST_ASSERT_EQUAL(GLUE_RID_CONSUMER, rid);
    TEST_ASSERT_EQUAL_HEX8(0x23, b[0]); TEST_ASSERT_EQUAL_HEX8(0x02, b[1]);
    r.kind = 99;
    TEST_ASSERT_EQUAL(0, glue_hid_encode(&r, &rid, b));
}

static void test_hid_mouse_buttons_are_masked_to_three_bits(void)
{
    proto_report_t r; uint8_t rid, b[GLUE_HID_MAX_DATA];
    memset(&r, 0, sizeof r);
    r.kind = PROTO_RPT_MOUSE; r.buttons = 0xFF;
    (void)glue_hid_encode(&r, &rid, b);
    TEST_ASSERT_EQUAL_HEX8(0x07, b[0]);
}

static void test_hid_descriptors_parse_and_match_the_encoder(void)
{
    static const proto_profile_t profiles[] = { PROTO_PROFILE_COMPOSITE, PROTO_PROFILE_KEYBOARD_ONLY, PROTO_PROFILE_POINTER_ONLY };
    size_t pi;
    for (pi = 0; pi < sizeof profiles / sizeof profiles[0]; pi++) {
        uint8_t d[GLUE_HID_DESC_MAX]; desc_info_t in; size_t n;
        n = glue_hid_descriptor(profiles[pi], d, sizeof d);
        TEST_ASSERT_TRUE(n > 0);
        TEST_ASSERT_TRUE(parse(d, n, &in));
        TEST_ASSERT_EQUAL(glue_hid_profile_has(profiles[pi], PROTO_RPT_MOUSE), in.seen[GLUE_RID_MOUSE]);
        TEST_ASSERT_EQUAL(glue_hid_profile_has(profiles[pi], PROTO_RPT_KEYBOARD), in.seen[GLUE_RID_KEYBOARD]);
        TEST_ASSERT_EQUAL(glue_hid_profile_has(profiles[pi], PROTO_RPT_CONSUMER), in.seen[GLUE_RID_CONSUMER]);
        if (in.seen[GLUE_RID_MOUSE])    TEST_ASSERT_EQUAL(5 * 8, in.in_bits[GLUE_RID_MOUSE]);
        if (in.seen[GLUE_RID_KEYBOARD]) { TEST_ASSERT_EQUAL(8 * 8, in.in_bits[GLUE_RID_KEYBOARD]); TEST_ASSERT_EQUAL(8, in.out_bits[GLUE_RID_KEYBOARD]); }
        if (in.seen[GLUE_RID_CONSUMER]) TEST_ASSERT_EQUAL(2 * 8, in.in_bits[GLUE_RID_CONSUMER]);
        TEST_ASSERT_FALSE(in.seen[0]);                      /* every report has an ID */
    }
}

static void test_hid_descriptor_sizes_fit_and_a_small_buffer_is_refused(void)
{
    uint8_t d[GLUE_HID_DESC_MAX]; size_t full = glue_hid_descriptor(PROTO_PROFILE_COMPOSITE, d, sizeof d);
    TEST_ASSERT_TRUE(full > 0 && full <= GLUE_HID_DESC_MAX);
    TEST_ASSERT_EQUAL(0, glue_hid_descriptor(PROTO_PROFILE_COMPOSITE, d, full - 1));
    TEST_ASSERT_EQUAL(full, glue_hid_descriptor(PROTO_PROFILE_COMPOSITE, d, full));
    TEST_ASSERT_TRUE(glue_hid_descriptor(PROTO_PROFILE_POINTER_ONLY, d, sizeof d) < full);
}

static void test_hid_ble_profile_has_no_usb_device(void)
{
    uint8_t d[GLUE_HID_DESC_MAX];
    TEST_ASSERT_EQUAL(0, glue_hid_descriptor(PROTO_PROFILE_BLE_HID, d, sizeof d));
    TEST_ASSERT_EQUAL(0, glue_hid_descriptor(PROTO_PROFILE_BLE_KEYBOARD_ONLY, d, sizeof d));
    TEST_ASSERT_EQUAL(0, glue_hid_descriptor(PROTO_PROFILE_BLE_POINTER_ONLY, d, sizeof d));
    /* F3: the BLE profiles do produce reports (over HID-over-GATT), they just have no USB descriptor */
    TEST_ASSERT_TRUE(glue_hid_profile_has(PROTO_PROFILE_BLE_HID, PROTO_RPT_MOUSE));
}

static void test_hid_every_report_the_core_can_make_is_covered_by_the_composite_descriptor(void)
{
    /* run a drag, a key and a consumer press through the core and encode everything it emits */
    got_t got[400]; int n, i;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(-300, 200, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, 3));
    TEST_ASSERT_EQUAL(PROTO_OK, send_consumer(0x00E9));
    TEST_ASSERT_EQUAL(PROTO_OK, send_wheel(-3, 2));
    n = rig_run(got, 400, 3000);
    TEST_ASSERT_TRUE(n > 20);
    for (i = 0; i < n && i < 400; i++) {
        uint8_t rid, b[GLUE_HID_MAX_DATA];
        TEST_ASSERT_TRUE(glue_hid_profile_has(PROTO_PROFILE_COMPOSITE, (proto_rpt_kind_t)got[i].r.kind));
        TEST_ASSERT_TRUE(glue_hid_encode(&got[i].r, &rid, b) > 0);
    }
}

void run_glue_hid(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_hid_report_bytes_for_each_kind);
    RUN_TEST(test_hid_mouse_buttons_are_masked_to_three_bits);
    RUN_TEST(test_hid_descriptors_parse_and_match_the_encoder);
    RUN_TEST(test_hid_descriptor_sizes_fit_and_a_small_buffer_is_refused);
    RUN_TEST(test_hid_ble_profile_has_no_usb_device);
    RUN_TEST(test_hid_every_report_the_core_can_make_is_covered_by_the_composite_descriptor);
}
