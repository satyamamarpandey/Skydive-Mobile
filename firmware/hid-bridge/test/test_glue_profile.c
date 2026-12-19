/* Phase F3: profiles, power-on selection, HID-over-GATT layout, build hash, and the BLE HID output path
 * driven through the same glue pump as USB (stop latch, heartbeat and neutral reports must behave identically). */
#include "helpers.h"
#include "glue.h"

/* ---- profile table ---- */
static void test_profile_numbers_transports_and_names(void)
{
    unsigned i;
    for (i = 0; i < PROTO_PROFILE_COUNT; i++) {
        TEST_ASSERT_TRUE(proto_profile_valid((uint8_t)i));
        TEST_ASSERT_EQUAL(i < 3 ? GLUE_XPORT_USB : GLUE_XPORT_BLE, glue_profile_transport((uint8_t)i));
        TEST_ASSERT_TRUE(strcmp(glue_profile_name((uint8_t)i), "?") != 0);
    }
    TEST_ASSERT_FALSE(proto_profile_valid(6));
    TEST_ASSERT_FALSE(proto_profile_valid(255));
    TEST_ASSERT_EQUAL_STRING("?", glue_profile_name(6));
    TEST_ASSERT_EQUAL_STRING("ble_keyboard_only", glue_profile_name(PROTO_PROFILE_BLE_KEYBOARD_ONLY));
}

static void test_ble_profiles_have_the_same_devices_as_their_usb_twins_and_the_core_agrees(void)
{
    TEST_ASSERT_EQUAL(PROTO_PROFILE_COUNT, 6);
    TEST_ASSERT_TRUE(glue_hid_profile_has(PROTO_PROFILE_BLE_HID, PROTO_RPT_MOUSE) && glue_hid_profile_has(PROTO_PROFILE_BLE_HID, PROTO_RPT_KEYBOARD) &&
                     glue_hid_profile_has(PROTO_PROFILE_BLE_HID, PROTO_RPT_CONSUMER));
    TEST_ASSERT_FALSE(glue_hid_profile_has(PROTO_PROFILE_BLE_KEYBOARD_ONLY, PROTO_RPT_MOUSE));
    TEST_ASSERT_TRUE(glue_hid_profile_has(PROTO_PROFILE_BLE_KEYBOARD_ONLY, PROTO_RPT_KEYBOARD) && glue_hid_profile_has(PROTO_PROFILE_BLE_KEYBOARD_ONLY, PROTO_RPT_CONSUMER));
    TEST_ASSERT_TRUE(glue_hid_profile_has(PROTO_PROFILE_BLE_POINTER_ONLY, PROTO_RPT_MOUSE));
    TEST_ASSERT_FALSE(glue_hid_profile_has(PROTO_PROFILE_BLE_POINTER_ONLY, PROTO_RPT_KEYBOARD) || glue_hid_profile_has(PROTO_PROFILE_BLE_POINTER_ONLY, PROTO_RPT_CONSUMER));
    /* an unknown profile number has nothing: every command is refused rather than guessed */
    TEST_ASSERT_FALSE(proto_profile_has_mouse(9) || proto_profile_has_keyboard(9));

    rig_armed_with(PROTO_PROFILE_BLE_KEYBOARD_ONLY, false);
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_move(10, 0, 0, 0));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_button(1, PROTO_ACT_CLICK, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_text("ok"));
    rig_armed_with(PROTO_PROFILE_BLE_POINTER_ONLY, false);
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_key(0, 4, PROTO_ACT_CLICK));
    TEST_ASSERT_EQUAL(PROTO_E_PROFILE, send_consumer(0xE9));
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(10, 0, 0, 0));
}

static void test_report_map_of_a_ble_profile_is_the_descriptor_of_its_usb_twin(void)
{
    uint8_t a[GLUE_HID_DESC_MAX], b[GLUE_HID_DESC_MAX];
    static const struct { uint8_t ble, usb; } pairs[] = {
        { PROTO_PROFILE_BLE_HID, PROTO_PROFILE_COMPOSITE },
        { PROTO_PROFILE_BLE_KEYBOARD_ONLY, PROTO_PROFILE_KEYBOARD_ONLY },
        { PROTO_PROFILE_BLE_POINTER_ONLY, PROTO_PROFILE_POINTER_ONLY },
    };
    size_t i, na, nb;
    for (i = 0; i < sizeof pairs / sizeof pairs[0]; i++) {
        na = glue_hid_report_map(pairs[i].ble, a, sizeof a);
        nb = glue_hid_descriptor((proto_profile_t)pairs[i].usb, b, sizeof b);
        TEST_ASSERT_TRUE(na > 0);
        TEST_ASSERT_EQUAL(nb, na);
        TEST_ASSERT_EQUAL_MEMORY(b, a, na);
        TEST_ASSERT_EQUAL(0, glue_hid_descriptor((proto_profile_t)pairs[i].ble, a, sizeof a));   /* never a USB device */
    }
    TEST_ASSERT_EQUAL(0, glue_hid_report_map(6, a, sizeof a));
}

/* ---- HID over GATT layout ---- */
static void test_hogp_layout_matches_the_report_encoder_and_declares_the_led_output(void)
{
    glue_hogp_report_t l[GLUE_HOGP_MAX_REPORTS];
    size_t n = glue_hogp_layout(PROTO_PROFILE_BLE_HID, l), i;
    int inputs = 0, outputs = 0;
    TEST_ASSERT_EQUAL(4, n);
    for (i = 0; i < n; i++) {
        if (l[i].type == GLUE_HOGP_INPUT) {
            proto_report_t r; uint8_t rid, body[GLUE_HID_MAX_DATA];
            memset(&r, 0, sizeof r); r.kind = l[i].kind;
            TEST_ASSERT_EQUAL(l[i].len, glue_hid_encode(&r, &rid, body));
            TEST_ASSERT_EQUAL(l[i].report_id, rid);
            inputs++;
        } else {
            TEST_ASSERT_EQUAL(GLUE_HOGP_OUTPUT, l[i].type);
            TEST_ASSERT_EQUAL(PROTO_RPT_KEYBOARD, l[i].kind);
            TEST_ASSERT_EQUAL(1, l[i].len);                   /* the 5 LED bits plus 3 padding bits of the keyboard descriptor */
            outputs++;
        }
    }
    TEST_ASSERT_EQUAL(3, inputs);
    TEST_ASSERT_EQUAL(1, outputs);
    TEST_ASSERT_EQUAL(3, glue_hogp_layout(PROTO_PROFILE_BLE_KEYBOARD_ONLY, l));
    TEST_ASSERT_EQUAL(1, glue_hogp_layout(PROTO_PROFILE_BLE_POINTER_ONLY, l));
    TEST_ASSERT_EQUAL(0, glue_hogp_layout(PROTO_PROFILE_COMPOSITE, l));       /* USB profile: no GATT HID service */
    TEST_ASSERT_EQUAL(0, glue_hogp_layout(77, l));
}

static void test_hogp_is_ready_only_on_a_good_link_with_every_input_report_subscribed(void)
{
    const uint8_t all = (uint8_t)((1u << GLUE_RID_MOUSE) | (1u << GLUE_RID_KEYBOARD) | (1u << GLUE_RID_CONSUMER));
    TEST_ASSERT_TRUE(glue_hogp_ready(PROTO_PROFILE_BLE_HID, all, true));
    TEST_ASSERT_FALSE(glue_hogp_ready(PROTO_PROFILE_BLE_HID, all, false));                         /* link not encrypted and bonded */
    TEST_ASSERT_FALSE(glue_hogp_ready(PROTO_PROFILE_BLE_HID, (uint8_t)(all & ~(1u << GLUE_RID_CONSUMER)), true));
    TEST_ASSERT_FALSE(glue_hogp_ready(PROTO_PROFILE_BLE_HID, 0, true));
    TEST_ASSERT_TRUE(glue_hogp_ready(PROTO_PROFILE_BLE_POINTER_ONLY, (uint8_t)(1u << GLUE_RID_MOUSE), true));   /* only what the profile has */
    TEST_ASSERT_FALSE(glue_hogp_ready(PROTO_PROFILE_COMPOSITE, all, true));                         /* not a BLE profile */
}

static void test_ble_identity_per_profile(void)
{
    TEST_ASSERT_EQUAL_HEX16(0x03C0, glue_ble_appearance(PROTO_PROFILE_BLE_HID));
    TEST_ASSERT_EQUAL_HEX16(0x03C1, glue_ble_appearance(PROTO_PROFILE_BLE_KEYBOARD_ONLY));
    TEST_ASSERT_EQUAL_HEX16(0x03C2, glue_ble_appearance(PROTO_PROFILE_BLE_POINTER_ONLY));
    TEST_ASSERT_EQUAL_HEX16(0, glue_ble_appearance(PROTO_PROFILE_COMPOSITE));
    /* two boards (keyboard and pointer) must be told apart in the iPhone's Bluetooth list; names fit the scan response */
    TEST_ASSERT_TRUE(strcmp(glue_ble_name(PROTO_PROFILE_BLE_KEYBOARD_ONLY), glue_ble_name(PROTO_PROFILE_BLE_POINTER_ONLY)) != 0);
    TEST_ASSERT_TRUE(strlen(glue_ble_name(PROTO_PROFILE_BLE_KEYBOARD_ONLY)) <= 20 && strlen(glue_ble_name(PROTO_PROFILE_BLE_POINTER_ONLY)) <= 20);
}

/* ---- stored choice and rebond rule ---- */
static void test_profile_blob_roundtrip_and_every_corruption_is_rejected(void)
{
    uint8_t b[GLUE_PBLOB_LEN], p = 99, c[GLUE_PBLOB_LEN];
    unsigned i, bit, k;
    for (k = 0; k < PROTO_PROFILE_COUNT; k++) {
        glue_profile_blob_encode((uint8_t)k, b);
        TEST_ASSERT_TRUE(glue_profile_blob_decode(b, sizeof b, &p));
        TEST_ASSERT_EQUAL(k, p);
        for (i = 0; i < sizeof b; i++) for (bit = 0; bit < 8; bit++) {
            memcpy(c, b, sizeof c); c[i] ^= (uint8_t)(1u << bit);
            TEST_ASSERT_FALSE(glue_profile_blob_decode(c, sizeof c, &p));
        }
    }
    TEST_ASSERT_FALSE(glue_profile_blob_decode(b, 3, &p));
    TEST_ASSERT_FALSE(glue_profile_blob_decode(NULL, 4, &p));
    glue_profile_blob_encode(6, b);                                  /* well formed but not a profile */
    TEST_ASSERT_FALSE(glue_profile_blob_decode(b, sizeof b, &p));
}

static void test_a_profile_change_that_touches_bluetooth_forces_a_new_pairing(void)
{
    TEST_ASSERT_FALSE(glue_profile_needs_rebond(PROTO_PROFILE_COMPOSITE, PROTO_PROFILE_COMPOSITE));
    TEST_ASSERT_FALSE(glue_profile_needs_rebond(PROTO_PROFILE_COMPOSITE, PROTO_PROFILE_KEYBOARD_ONLY));   /* USB to USB: GATT unchanged */
    TEST_ASSERT_TRUE(glue_profile_needs_rebond(PROTO_PROFILE_COMPOSITE, PROTO_PROFILE_BLE_HID));
    TEST_ASSERT_TRUE(glue_profile_needs_rebond(PROTO_PROFILE_BLE_HID, PROTO_PROFILE_COMPOSITE));
    TEST_ASSERT_TRUE(glue_profile_needs_rebond(PROTO_PROFILE_BLE_HID, PROTO_PROFILE_BLE_KEYBOARD_ONLY));  /* different cached GATT table */
    TEST_ASSERT_FALSE(glue_profile_needs_rebond(PROTO_PROFILE_BLE_POINTER_ONLY, PROTO_PROFILE_BLE_POINTER_ONLY));
}

/* ---- power-on selection ---- */
static void test_profile_next_cycles_through_the_allowed_set_only(void)
{
    TEST_ASSERT_EQUAL(1, glue_profile_next(0, GLUE_PROFILE_MASK_ALL));
    TEST_ASSERT_EQUAL(0, glue_profile_next(5, GLUE_PROFILE_MASK_ALL));
    TEST_ASSERT_EQUAL(3, glue_profile_next(0, (1u << 0) | (1u << 3) | (1u << 4)));
    TEST_ASSERT_EQUAL(0, glue_profile_next(4, (1u << 0) | (1u << 3) | (1u << 4)));
    TEST_ASSERT_EQUAL(2, glue_profile_next(2, 1u << 2));              /* nothing else allowed: stay */
    TEST_ASSERT_EQUAL(1, glue_profile_next(200, GLUE_PROFILE_MASK_ALL));   /* a garbage start is treated as 0 */
}

static void test_selection_window_without_a_press_keeps_the_profile_and_closes_after_3_s(void)
{
    glue_psel_t s;
    glue_psel_init(&s, PROTO_PROFILE_BLE_HID, GLUE_PROFILE_MASK_ALL, false, 100);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 1000));
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 3099));
    TEST_ASSERT_TRUE(glue_psel_feed(&s, false, 3100));
    TEST_ASSERT_FALSE(s.changed);
    TEST_ASSERT_EQUAL(PROTO_PROFILE_BLE_HID, s.profile);
}

static void test_each_debounced_press_steps_once_and_extends_the_window(void)
{
    glue_psel_t s; uint32_t t;
    glue_psel_init(&s, 0, GLUE_PROFILE_MASK_ALL, false, 0);
    for (t = 1; t < 100; t++) (void)glue_psel_feed(&s, false, t);       /* button up long enough to be armed */
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 1000));                  /* press: 0 -> 1 */
    TEST_ASSERT_EQUAL(1, s.profile);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 1500));                  /* still held: nothing more */
    TEST_ASSERT_EQUAL(1, s.profile);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 1600));
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 1605));                  /* 5 ms bounce: not armed yet */
    TEST_ASSERT_EQUAL(1, s.profile);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 1610));
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 1700));                 /* up for 90 ms: armed */
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 2000));                  /* second press: 1 -> 2 */
    TEST_ASSERT_EQUAL(2, s.profile);
    TEST_ASSERT_TRUE(s.changed);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 2100));
    TEST_ASSERT_FALSE(glue_psel_feed(&s, false, 4999));                 /* 3 s after the last press, not before */
    TEST_ASSERT_TRUE(glue_psel_feed(&s, false, 5000));
}

static void test_a_button_held_since_power_up_changes_nothing_until_released(void)
{
    glue_psel_t s;
    glue_psel_init(&s, 2, GLUE_PROFILE_MASK_ALL, true, 0);
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 10));
    TEST_ASSERT_FALSE(glue_psel_feed(&s, true, 2000));
    TEST_ASSERT_TRUE(glue_psel_feed(&s, true, 3000));                   /* still held at the end: window over, profile kept */
    TEST_ASSERT_FALSE(s.changed);
    TEST_ASSERT_EQUAL(2, s.profile);
}

static void test_selection_window_is_capped_and_honours_the_allowed_mask(void)
{
    glue_psel_t s; uint32_t t; bool done = false;
    glue_psel_init(&s, 0, (1u << 0) | (1u << 4), false, 0);
    for (t = 1; t < 100; t++) (void)glue_psel_feed(&s, false, t);
    (void)glue_psel_feed(&s, true, 200);
    TEST_ASSERT_EQUAL(4, s.profile);                                     /* 1, 2, 3 are not offered */
    /* a button that is pressed every 2 s forever cannot keep the window open past 15 s */
    for (t = 300; t <= GLUE_PSEL_MAX_MS && !done; t += 100) {
        (void)glue_psel_feed(&s, false, t);
        (void)glue_psel_feed(&s, false, t + 50);
        if (t % 2000 == 0) (void)glue_psel_feed(&s, true, t + 60);
        done = glue_psel_feed(&s, false, t + 70);
    }
    TEST_ASSERT_TRUE(glue_psel_feed(&s, false, GLUE_PSEL_MAX_MS));
}

static void test_selection_led_shows_profile_plus_one_blinks_in_a_transport_colour(void)
{
    glue_led_t l; uint32_t t; int pulses = 0; bool was = false;
    glue_rgb_t c;
    glue_led_init(&l);
    glue_led_select(&l, PROTO_PROFILE_BLE_KEYBOARD_ONLY, 1000);          /* profile 4: five blinks, violet */
    for (t = 1000; t < 1000 + 5 * 450 + 1500; t++) {
        bool on;
        c = glue_led_render(&l, PROTO_LED_OFF, t);
        on = c.r || c.g || c.b;
        if (on && !was) pulses++;
        if (on) TEST_ASSERT_TRUE(c.b == 255 && c.r > 0 && c.g == 0);
        was = on;
    }
    TEST_ASSERT_EQUAL(5, pulses);
    glue_led_select(&l, PROTO_PROFILE_COMPOSITE, 0);                     /* USB: cyan, one blink */
    c = glue_led_render(&l, PROTO_LED_RED, 10);                           /* overrides the state colour */
    TEST_ASSERT_TRUE(c.r == 0 && c.g > 0 && c.b > 0);
    glue_led_select_stop(&l);
    c = glue_led_render(&l, PROTO_LED_RED, 10);
    TEST_ASSERT_EQUAL(255, c.r);
}

/* ---- build hash ---- */
static void test_build_hash_uses_the_image_hash_else_a_derived_one_and_is_never_blank(void)
{
    uint8_t elf[32], h[8], h2[8], zero[32] = {0};
    char hex[17]; size_t i;
    for (i = 0; i < 32; i++) elf[i] = (uint8_t)(0xA0 + i);
    glue_build_hash(elf, "0.3.0 Dec 19 2026", h);
    TEST_ASSERT_EQUAL_MEMORY(elf, h, 8);
    glue_build_hash(zero, "0.3.0 Dec 19 2026", h);
    glue_build_hash(zero, "0.3.0 Dec 19 2026", h2);
    TEST_ASSERT_EQUAL_MEMORY(h, h2, 8);                                   /* deterministic */
    glue_build_hash(zero, "0.3.0 Dec 20 2026", h2);
    TEST_ASSERT_TRUE(memcmp(h, h2, 8) != 0);                              /* depends on the text */
    glue_build_hash(zero, NULL, h);
    { uint8_t acc = 0; for (i = 0; i < 8; i++) acc |= h[i]; TEST_ASSERT_TRUE(acc != 0); }
    glue_build_hash_hex(elf, hex);
    TEST_ASSERT_EQUAL_STRING("a0a1a2a3a4a5a6a7", hex);
}

/* ---- BLE HID output through the common pump: stop latch, heartbeat, neutral reports ---- */
typedef struct { bool link, notify_ok; uint8_t sub; int n; proto_report_t sent[64]; } ble_t;
static ble_t BL;
static glue_t BG;

static bool b_ready(void *c) { (void)c; return glue_hogp_ready((uint8_t)R.p.profile, BL.sub, BL.link); }
static bool b_send(void *c, const proto_report_t *r) { (void)c; if (!BL.notify_ok) return false; if (BL.n < 64) BL.sent[BL.n++] = *r; return true; }
static void b_notify(void *c, const uint8_t *d, size_t n) { (void)c; (void)d; (void)n; }
static void b_noop(void *c) { (void)c; }

static void rig_ble(proto_profile_t profile)
{
    glue_ops_t ops;
    memset(&BL, 0, sizeof BL);
    BL.link = true; BL.notify_ok = true;
    BL.sub = (uint8_t)((1u << GLUE_RID_MOUSE) | (1u << GLUE_RID_KEYBOARD) | (1u << GLUE_RID_CONSUMER));
    memset(&ops, 0, sizeof ops);
    ops.notify = b_notify; ops.disconnect = b_noop; ops.hid_ready = b_ready; ops.hid_send = b_send;
    rig_armed_with(profile, false);
    glue_init(&BG, &R.p, &ops);
}

static void test_ble_stop_press_sends_neutral_reports_for_every_device_in_the_same_pump(void)
{
    int i;
    rig_ble(PROTO_PROFILE_BLE_HID);
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, PROTO_ACT_DOWN));
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_DOWN, 0));
    (void)glue_pump_reports(&BG, R.now, 8);
    BL.n = 0;
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));
    TEST_ASSERT_EQUAL(3, glue_pump_reports(&BG, R.now, 8));
    TEST_ASSERT_EQUAL(3, BL.n);
    for (i = 0; i < BL.n; i++) TEST_ASSERT_TRUE(is_neutral(&BL.sent[i]));
    TEST_ASSERT_EQUAL(PROTO_E_STOPPED, send_key(0, 0x05, PROTO_ACT_CLICK));   /* the latch holds on BLE output too */
}

static void test_ble_keyboard_only_stop_sends_two_neutrals_and_skips_the_mouse(void)
{
    int i;
    rig_ble(PROTO_PROFILE_BLE_KEYBOARD_ONLY);
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(2, glue_pump_reports(&BG, R.now, 8));
    TEST_ASSERT_EQUAL(1, BG.reports_skipped);
    for (i = 0; i < BL.n; i++) TEST_ASSERT_TRUE(BL.sent[i].kind != PROTO_RPT_MOUSE);
}

static void test_ble_reports_wait_for_subscription_and_none_is_lost_when_it_arrives(void)
{
    rig_ble(PROTO_PROFILE_BLE_HID);
    BL.sub = 0;                                                          /* iPhone has not enabled notifications yet */
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(0, glue_pump_reports(&BG, R.now, 8));
    TEST_ASSERT_EQUAL(PROTO_ST_STOPPED, proto_state(&R.p));              /* the state does not wait for the radio */
    BL.sub = (uint8_t)((1u << GLUE_RID_MOUSE) | (1u << GLUE_RID_KEYBOARD) | (1u << GLUE_RID_CONSUMER));
    TEST_ASSERT_EQUAL(3, glue_pump_reports(&BG, R.now, 8));              /* still queued, now delivered */
}

static void test_ble_heartbeat_timeout_releases_with_neutral_reports_like_usb(void)
{
    int i, neutral = 0;
    rig_ble(PROTO_PROFILE_BLE_HID);
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, PROTO_ACT_DOWN));
    (void)glue_pump_reports(&BG, R.now, 8);
    BL.n = 0;
    R.now += PROTO_HEARTBEAT_MS + 10;                                    /* silence */
    (void)glue_pump_reports(&BG, R.now, 8);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
    TEST_ASSERT_TRUE(BL.n >= 1);
    for (i = 0; i < BL.n; i++) if (is_neutral(&BL.sent[i])) neutral++;
    TEST_ASSERT_EQUAL(BL.n, neutral);
}

static void test_neutral_reports_list_matches_each_profile(void)
{
    proto_report_t r[3];
    TEST_ASSERT_EQUAL(3, glue_neutral_reports(PROTO_PROFILE_BLE_HID, r));
    TEST_ASSERT_EQUAL(PROTO_RPT_MOUSE, r[0].kind);
    TEST_ASSERT_EQUAL(PROTO_RPT_KEYBOARD, r[1].kind);
    TEST_ASSERT_EQUAL(PROTO_RPT_CONSUMER, r[2].kind);
    TEST_ASSERT_TRUE(is_neutral(&r[0]) && is_neutral(&r[1]) && is_neutral(&r[2]));
    TEST_ASSERT_EQUAL(2, glue_neutral_reports(PROTO_PROFILE_BLE_KEYBOARD_ONLY, r));
    TEST_ASSERT_EQUAL(1, glue_neutral_reports(PROTO_PROFILE_BLE_POINTER_ONLY, r));
    TEST_ASSERT_EQUAL(3, glue_neutral_reports(PROTO_PROFILE_COMPOSITE, r));
    TEST_ASSERT_EQUAL(0, glue_neutral_reports(42, r));
}

void run_glue_profile(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_profile_numbers_transports_and_names);
    RUN_TEST(test_ble_profiles_have_the_same_devices_as_their_usb_twins_and_the_core_agrees);
    RUN_TEST(test_report_map_of_a_ble_profile_is_the_descriptor_of_its_usb_twin);
    RUN_TEST(test_hogp_layout_matches_the_report_encoder_and_declares_the_led_output);
    RUN_TEST(test_hogp_is_ready_only_on_a_good_link_with_every_input_report_subscribed);
    RUN_TEST(test_ble_identity_per_profile);
    RUN_TEST(test_profile_blob_roundtrip_and_every_corruption_is_rejected);
    RUN_TEST(test_a_profile_change_that_touches_bluetooth_forces_a_new_pairing);
    RUN_TEST(test_profile_next_cycles_through_the_allowed_set_only);
    RUN_TEST(test_selection_window_without_a_press_keeps_the_profile_and_closes_after_3_s);
    RUN_TEST(test_each_debounced_press_steps_once_and_extends_the_window);
    RUN_TEST(test_a_button_held_since_power_up_changes_nothing_until_released);
    RUN_TEST(test_selection_window_is_capped_and_honours_the_allowed_mask);
    RUN_TEST(test_selection_led_shows_profile_plus_one_blinks_in_a_transport_colour);
    RUN_TEST(test_build_hash_uses_the_image_hash_else_a_derived_one_and_is_never_blank);
    RUN_TEST(test_ble_stop_press_sends_neutral_reports_for_every_device_in_the_same_pump);
    RUN_TEST(test_ble_keyboard_only_stop_sends_two_neutrals_and_skips_the_mouse);
    RUN_TEST(test_ble_reports_wait_for_subscription_and_none_is_lost_when_it_arrives);
    RUN_TEST(test_ble_heartbeat_timeout_releases_with_neutral_reports_like_usb);
    RUN_TEST(test_neutral_reports_list_matches_each_profile);
}
