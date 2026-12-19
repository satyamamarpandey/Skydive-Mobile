/* Event dispatcher, report pump, secret blob and ATT mapping (glue_core.c, glue_misc.c). */
#include "helpers.h"
#include "glue.h"

typedef struct {
    bool rng_ok, ready, store_ok;
    uint8_t rng_next;
    uint8_t notes[16][40]; size_t note_len[16]; int notes_n;
    int disconnects, erases, stores;
    uint8_t stored[32];
    got_t sent[64]; int sent_n;
} fake_t;

static fake_t F;
static glue_t G;

static bool f_rng(void *c, uint8_t *b, size_t n) { size_t i; (void)c; if (!F.rng_ok) return false; for (i = 0; i < n; i++) b[i] = (uint8_t)(F.rng_next + i); F.rng_next = (uint8_t)(F.rng_next + 16); return true; }
static void f_notify(void *c, const uint8_t *d, size_t n) { (void)c; if (F.notes_n < 16 && n <= 40) { memcpy(F.notes[F.notes_n], d, n); F.note_len[F.notes_n++] = n; } }
static void f_disc(void *c) { (void)c; F.disconnects++; }
static bool f_store(void *c, const uint8_t *s) { (void)c; F.stores++; memcpy(F.stored, s, 32); return F.store_ok; }
static void f_erase(void *c) { (void)c; F.erases++; }
static bool f_ready(void *c) { (void)c; return F.ready; }
static bool f_send(void *c, const proto_report_t *r) { (void)c; if (F.sent_n < 64) { F.sent[F.sent_n].r = *r; F.sent[F.sent_n].t = R.now; F.sent_n++; } return true; }

static void rig_glue(proto_profile_t profile)
{
    glue_ops_t ops;
    memset(&F, 0, sizeof F);
    F.rng_ok = true; F.ready = true; F.store_ok = true; F.rng_next = 0x40;
    ops.ctx = NULL; ops.rng = f_rng; ops.notify = f_notify; ops.disconnect = f_disc; ops.secret_store = f_store;
    ops.secret_erase = f_erase; ops.hid_ready = f_ready; ops.hid_send = f_send;
    rig_reset(profile, false);
    R.p.nonce_valid = false;                                  /* the glue draws the nonce, not the rig */
    (void)ev_drain();
    glue_init(&G, &R.p, &ops);
}

/* what the app does after its user typed the digits the LED blinked */
static proto_err_t confirm_with_led_code(void)
{
    uint8_t f[200];
    size_t n = rig_confirm_frame(f, VEC_SECRET2, 1, R.p.pair_code);
    return proto_rx(&R.p, R.now, f, n);
}

static void hello_from_last_nonce(proto_err_t expect)
{
    uint8_t f[64]; size_t n; uint32_t c0;
    const uint8_t *nonce = &F.notes[F.notes_n - 1][2];
    c0 = proto_ctr0(VEC_SECRET, nonce);
    n = proto_frame_encode(PROTO_OP_HELLO, c0, nonce, 16, VEC_SECRET, f, sizeof f);
    TEST_ASSERT_EQUAL(expect, proto_rx(&R.p, R.now, f, n));
}

static void test_glue_link_up_draws_a_nonce_notifies_it_and_a_hello_on_it_arms(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_link_up(&R.p, R.now);
    TEST_ASSERT_TRUE(glue_pump_events(&G, R.now) >= 1);
    TEST_ASSERT_EQUAL(1, F.notes_n);
    TEST_ASSERT_EQUAL(18, F.note_len[0]);                     /* ver, code, 16 bytes */
    TEST_ASSERT_EQUAL_HEX8(1, F.notes[0][0]);
    TEST_ASSERT_EQUAL_HEX8(0x06, F.notes[0][1]);
    TEST_ASSERT_EQUAL_HEX8(0x40, F.notes[0][2]);              /* what the fake RNG produced */
    hello_from_last_nonce(PROTO_OK);
    TEST_ASSERT_EQUAL(PROTO_ST_ARMED, proto_state(&R.p));
}

static void test_glue_rng_failure_leaves_no_nonce_and_no_session(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    F.rng_ok = false;
    proto_link_up(&R.p, R.now);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(0, F.notes_n);
    TEST_ASSERT_EQUAL(1, G.rng_failures);
    TEST_ASSERT_EQUAL(PROTO_E_NONCE, rig_send_ctr(PROTO_OP_HELLO, VEC_CTR0, VEC_NONCE, 16));
}

static void test_glue_issue_nonce_after_subscribe_gives_a_fresh_challenge_once(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_link_up(&R.p, R.now);
    (void)glue_pump_events(&G, R.now);                        /* first nonce: the client had not subscribed yet */
    TEST_ASSERT_TRUE(glue_issue_nonce(&G));                   /* client enables notifications: fresh nonce */
    TEST_ASSERT_EQUAL(2, F.notes_n);
    TEST_ASSERT_TRUE(memcmp(&F.notes[0][2], &F.notes[1][2], 16) != 0);
    hello_from_last_nonce(PROTO_OK);
    TEST_ASSERT_FALSE(glue_issue_nonce(&G));                  /* a running session needs no challenge */
    TEST_ASSERT_EQUAL(2, F.notes_n);
}

static void test_glue_state_changes_are_notified_with_the_state_number(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_link_up(&R.p, R.now);
    (void)glue_pump_events(&G, R.now);
    hello_from_last_nonce(PROTO_OK);
    F.notes_n = 0;
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(1, F.notes_n);
    TEST_ASSERT_EQUAL(3, F.note_len[0]);
    TEST_ASSERT_EQUAL_HEX8(0x01, F.notes[0][1]);
    TEST_ASSERT_EQUAL_HEX8(PROTO_ST_ARMED, F.notes[0][2]);
}

static void test_glue_three_bad_frames_disconnect_the_central(void)
{
    uint8_t junk[20] = {0};
    int i;
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_link_up(&R.p, R.now);
    (void)glue_pump_events(&G, R.now);
    junk[0] = 1; junk[1] = PROTO_OP_PING;
    for (i = 0; i < 3; i++) (void)proto_rx(&R.p, R.now, junk, sizeof junk);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_TRUE(F.disconnects >= 1);
}

static void test_glue_pairing_commit_stores_the_candidate_and_erase_clears_and_disconnects(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(1, F.erases);                           /* starting a pairing erases secret and bond */
    TEST_ASSERT_EQUAL(1, F.disconnects);
    TEST_ASSERT_EQUAL(PROTO_OK, proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME));
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(0, F.stores);                           /* nothing stored before the user confirms */
    TEST_ASSERT_EQUAL(PROTO_OK, confirm_with_led_code());
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(1, F.stores);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(VEC_SECRET2, F.stored, 32);
    TEST_ASSERT_EQUAL(0, G.store_failures);
}

static void test_glue_a_pairing_mismatch_erases_again(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    (void)glue_pump_events(&G, R.now);
    (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    (void)proto_rx(&R.p, R.now, VEC_CONFIRM_CANCEL, sizeof VEC_CONFIRM_CANCEL);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(2, F.erases);
    TEST_ASSERT_EQUAL(0, F.stores);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_glue_a_failed_secret_write_is_counted(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    F.store_ok = false;
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    (void)glue_pump_events(&G, R.now);
    (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    (void)confirm_with_led_code();
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_EQUAL(1, G.store_failures);
}

static void test_glue_pairing_code_goes_to_the_led_only_and_leaves_with_the_pairing_state(void)
{
    glue_rgb_t c; uint32_t t; bool white = false; int i; uint16_t code;
    rig_glue(PROTO_PROFILE_COMPOSITE);
    proto_button(&R.p, R.now, PROTO_BTN_LONG5);
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_TRUE(R.p.pair_code_valid);
    TEST_ASSERT_FALSE(G.led.code_active);                     /* nothing is shown before a pair frame arrived */
    (void)proto_rx(&R.p, R.now, VEC_PAIR_FRAME, sizeof VEC_PAIR_FRAME);
    (void)glue_pump_events(&G, R.now);
    code = R.p.pair_code;
    TEST_ASSERT_TRUE(G.led.code_active);
    TEST_ASSERT_EQUAL(code, G.led.digit[0] * 1000 + G.led.digit[1] * 100 + G.led.digit[2] * 10 + G.led.digit[3]);
    for (i = 0; i < F.notes_n; i++) {                         /* the code never leaves over the radio */
        TEST_ASSERT_TRUE(F.notes[i][1] == PROTO_EV_STATE || F.notes[i][1] == PROTO_EV_NONCE_NEEDED);
    }
    for (t = 0; t < 400; t++) { c = glue_led_render(&G.led, proto_led(&R.p), R.now + t); if (c.r == 255 && c.b == 255) white = true; }
    TEST_ASSERT_TRUE(white);
    (void)confirm_with_led_code();
    (void)glue_pump_events(&G, R.now);
    TEST_ASSERT_FALSE(G.led.code_active);
    TEST_ASSERT_EQUAL(0, G.led.digit[0] + G.led.digit[1] + G.led.digit[2] + G.led.digit[3]);
}

static void test_glue_reports_are_sent_only_while_the_endpoint_is_ready(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    R.p.nonce_valid = true; memcpy(R.p.nonce, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    F.ready = false;
    TEST_ASSERT_EQUAL(PROTO_OK, send_key(0, 0x04, 3));
    TEST_ASSERT_EQUAL(0, glue_pump_reports(&G, R.now, 8));
    TEST_ASSERT_EQUAL(0, F.sent_n);
    F.ready = true;
    TEST_ASSERT_TRUE(glue_pump_reports(&G, R.now, 8) >= 1);
    TEST_ASSERT_EQUAL(PROTO_RPT_KEYBOARD, F.sent[0].r.kind);
    TEST_ASSERT_EQUAL(0x04, F.sent[0].r.key);
}

static void test_glue_heartbeat_timeout_still_runs_while_the_endpoint_is_busy(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    R.p.nonce_valid = true; memcpy(R.p.nonce, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    F.ready = false;
    R.now += PROTO_HEARTBEAT_MS + 1;
    (void)glue_pump_reports(&G, R.now, 8);
    TEST_ASSERT_EQUAL(PROTO_ST_IDLE, proto_state(&R.p));
}

static void test_glue_stop_press_sends_three_neutral_reports_in_the_first_pump(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    R.p.nonce_valid = true; memcpy(R.p.nonce, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(1000, 0, 0, 0));
    (void)glue_pump_reports(&G, R.now, 8);
    F.sent_n = 0;
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(3, glue_pump_reports(&G, R.now, 8));
    TEST_ASSERT_EQUAL(3, F.sent_n);
    TEST_ASSERT_TRUE(is_neutral(&F.sent[0].r) && is_neutral(&F.sent[1].r) && is_neutral(&F.sent[2].r));
}

static void test_glue_pointer_only_build_never_sends_keyboard_or_consumer_reports(void)
{
    int i;
    rig_glue(PROTO_PROFILE_POINTER_ONLY);
    R.p.nonce_valid = true; memcpy(R.p.nonce, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    (void)glue_pump_reports(&G, R.now, 8);
    TEST_ASSERT_EQUAL(1, F.sent_n);                           /* the mouse neutral report only */
    TEST_ASSERT_EQUAL(PROTO_RPT_MOUSE, F.sent[0].r.kind);
    TEST_ASSERT_EQUAL(2, G.reports_skipped);
    for (i = 0; i < F.sent_n; i++) TEST_ASSERT_EQUAL(PROTO_RPT_MOUSE, F.sent[i].r.kind);
}

static void test_glue_pump_respects_the_per_call_limit(void)
{
    rig_glue(PROTO_PROFILE_COMPOSITE);
    R.p.nonce_valid = true; memcpy(R.p.nonce, VEC_NONCE, 16);
    TEST_ASSERT_EQUAL(PROTO_OK, rig_hello());
    proto_button(&R.p, R.now, PROTO_BTN_PRESS);
    TEST_ASSERT_EQUAL(2, glue_pump_reports(&G, R.now, 2));
    TEST_ASSERT_EQUAL(1, glue_pump_reports(&G, R.now, 2));
}

/* ---- secret blob ---- */
static void test_blob_roundtrip_and_layout(void)
{
    uint8_t b[GLUE_BLOB_LEN], out[32];
    glue_secret_blob_encode(VEC_SECRET, b);
    TEST_ASSERT_EQUAL_MEMORY("UDSB", b, 4);
    TEST_ASSERT_EQUAL_MEMORY(VEC_SECRET, b + 8, 32);
    TEST_ASSERT_TRUE(glue_secret_blob_decode(b, sizeof b, out));
    TEST_ASSERT_EQUAL_HEX8_ARRAY(VEC_SECRET, out, 32);
}

static void test_blob_any_single_corrupted_byte_is_rejected(void)
{
    uint8_t b[GLUE_BLOB_LEN], out[32];
    size_t i;
    glue_secret_blob_encode(VEC_SECRET, b);
    for (i = 0; i < sizeof b; i++) {
        b[i] ^= 0x10;
        TEST_ASSERT_FALSE_MESSAGE(glue_secret_blob_decode(b, sizeof b, out), "corruption accepted");
        b[i] ^= 0x10;
    }
}

static void test_blob_wrong_length_and_all_zero_secret_are_rejected(void)
{
    uint8_t b[GLUE_BLOB_LEN + 1], z[32] = {0}, out[32];
    glue_secret_blob_encode(VEC_SECRET, b);
    TEST_ASSERT_FALSE(glue_secret_blob_decode(b, GLUE_BLOB_LEN - 1, out));
    TEST_ASSERT_FALSE(glue_secret_blob_decode(b, GLUE_BLOB_LEN + 1, out));
    TEST_ASSERT_FALSE(glue_secret_blob_decode(NULL, GLUE_BLOB_LEN, out));
    glue_secret_blob_encode(z, b);                            /* well formed, CRC right, but nothing was paired */
    TEST_ASSERT_FALSE(glue_secret_blob_decode(b, GLUE_BLOB_LEN, out));
}

static void test_crc32_matches_the_standard_check_value(void)
{
    TEST_ASSERT_EQUAL_HEX32(0xCBF43926u, glue_crc32((const uint8_t *)"123456789", 9));
    TEST_ASSERT_EQUAL_HEX32(0u, glue_crc32((const uint8_t *)"", 0));
}

static void test_att_codes_are_in_the_application_range_and_distinct(void)
{
    int e; uint8_t seen[256] = {0};
    TEST_ASSERT_EQUAL(0, glue_att_code(PROTO_OK));
    for (e = 1; e <= PROTO_E_SESSION + 1; e++) {
        uint8_t c = glue_att_code((proto_err_t)e);
        TEST_ASSERT_TRUE(c >= 0x80 && c <= 0x9F);
        TEST_ASSERT_EQUAL(0, seen[c]);
        seen[c] = 1;
    }
    TEST_ASSERT_EQUAL_HEX8(0x84, glue_att_code(PROTO_E_MAC));
}

void run_glue_core(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_glue_link_up_draws_a_nonce_notifies_it_and_a_hello_on_it_arms);
    RUN_TEST(test_glue_rng_failure_leaves_no_nonce_and_no_session);
    RUN_TEST(test_glue_issue_nonce_after_subscribe_gives_a_fresh_challenge_once);
    RUN_TEST(test_glue_state_changes_are_notified_with_the_state_number);
    RUN_TEST(test_glue_three_bad_frames_disconnect_the_central);
    RUN_TEST(test_glue_pairing_commit_stores_the_candidate_and_erase_clears_and_disconnects);
    RUN_TEST(test_glue_a_pairing_mismatch_erases_again);
    RUN_TEST(test_glue_a_failed_secret_write_is_counted);
    RUN_TEST(test_glue_pairing_code_goes_to_the_led_only_and_leaves_with_the_pairing_state);
    RUN_TEST(test_glue_reports_are_sent_only_while_the_endpoint_is_ready);
    RUN_TEST(test_glue_heartbeat_timeout_still_runs_while_the_endpoint_is_busy);
    RUN_TEST(test_glue_stop_press_sends_three_neutral_reports_in_the_first_pump);
    RUN_TEST(test_glue_pointer_only_build_never_sends_keyboard_or_consumer_reports);
    RUN_TEST(test_glue_pump_respects_the_per_call_limit);
    RUN_TEST(test_blob_roundtrip_and_layout);
    RUN_TEST(test_blob_any_single_corrupted_byte_is_rejected);
    RUN_TEST(test_blob_wrong_length_and_all_zero_secret_are_rejected);
    RUN_TEST(test_crc32_matches_the_standard_check_value);
    RUN_TEST(test_att_codes_are_in_the_application_range_and_distinct);
}
