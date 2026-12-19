#include "helpers.h"
#include <stdlib.h>

static void test_splitter_matches_every_reference_vector(void)
{
    int i;
    for (i = 0; i < VEC_MOVES_N; i++) {
        const vec_move2_t *m = &VEC_MOVES[i];
        int k;
        long sx = 0, sy = 0;
        TEST_ASSERT_EQUAL(m->count, proto_move_report_count(m->dx, m->dy, (uint8_t)m->step));
        for (k = 0; k < m->count; k++) {
            int dx = proto_move_delta(m->dx, (uint32_t)m->count, (uint32_t)k);
            int dy = proto_move_delta(m->dy, (uint32_t)m->count, (uint32_t)k);
            if (m->has) {
                TEST_ASSERT_EQUAL(VEC_MOVE_REPORTS[m->off + 2 * k], dx);
                TEST_ASSERT_EQUAL(VEC_MOVE_REPORTS[m->off + 2 * k + 1], dy);
            }
            sx += dx; sy += dy;
        }
        TEST_ASSERT_EQUAL(m->dx, sx);
        TEST_ASSERT_EQUAL(m->dy, sy);
    }
}

static void test_splitter_property_sum_bound_and_evenness_over_a_grid(void)
{
    int dx, dy, step;
    static const int steps[] = {1, 2, 3, 7, 10, 64, 127};
    int s;
    for (s = 0; s < 7; s++) {
        step = steps[s];
        for (dx = -300; dx <= 300; dx += 37) for (dy = -300; dy <= 300; dy += 41) {
            int n = proto_move_report_count(dx, dy, (uint8_t)step), i, tx = 0, ty = 0;
            if (dx == 0 && dy == 0) { TEST_ASSERT_EQUAL(0, n); continue; }
            TEST_ASSERT_TRUE(n >= 1);
            for (i = 0; i < n; i++) {
                int ax = proto_move_delta(dx, (uint32_t)n, (uint32_t)i), ay = proto_move_delta(dy, (uint32_t)n, (uint32_t)i);
                TEST_ASSERT_TRUE(abs(ax) <= step && abs(ay) <= step);
                /* equal reports: each is within one count of the ideal share */
                TEST_ASSERT_TRUE(abs(ax) == abs(dx) / n || abs(ax) == abs(dx) / n + 1);
                TEST_ASSERT_TRUE(abs(ay) == abs(dy) / n || abs(ay) == abs(dy) / n + 1);
                tx += ax; ty += ay;
            }
            TEST_ASSERT_EQUAL(dx, tx);
            TEST_ASSERT_EQUAL(dy, ty);
        }
    }
}

static void test_splitter_is_symmetric_for_negative_counts(void)
{
    int i;
    for (i = 0; i < 25; i++) TEST_ASSERT_EQUAL(-proto_move_delta(123, 25, (uint32_t)i), proto_move_delta(-123, 25, (uint32_t)i));
}

static void test_splitter_degenerate_inputs(void)
{
    TEST_ASSERT_EQUAL(0, proto_move_report_count(5, 5, 0));
    TEST_ASSERT_EQUAL(0, proto_move_report_count(0, 0, 10));
    TEST_ASSERT_EQUAL(0, proto_move_delta(10, 0, 0));
    TEST_ASSERT_EQUAL(0, proto_move_delta(10, 3, 3));
}

static void test_default_pacing_is_ten_counts_every_8_ms(void)
{
    got_t g[32]; int n, i;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(100, 0, 0, 0));
    n = rig_run(g, 32, 500);
    TEST_ASSERT_EQUAL(10, n);
    for (i = 0; i < n; i++) {
        TEST_ASSERT_EQUAL(PROTO_RPT_MOUSE, g[i].r.kind);
        TEST_ASSERT_EQUAL(10, g[i].r.dx);
        TEST_ASSERT_EQUAL(0, g[i].r.dy);
        TEST_ASSERT_EQUAL_UINT32(g[0].t + 8u * (uint32_t)i, g[i].t);
    }
}

static void test_explicit_step_and_interval_are_honoured(void)
{
    got_t g[32]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(-7, 3, 4, 16));
    n = rig_run(g, 32, 500);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL(-3, g[0].r.dx); TEST_ASSERT_EQUAL(-4, g[1].r.dx);   /* trunc(-7/2), then the rest */
    TEST_ASSERT_EQUAL(1, g[0].r.dy);  TEST_ASSERT_EQUAL(2, g[1].r.dy);
    TEST_ASSERT_EQUAL_UINT32(16, g[1].t - g[0].t);
}

static void test_executed_reports_sum_to_the_requested_counts_at_the_limit(void)
{
    static got_t g[600]; int n, i; long sx = 0, sy = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(2000, -2000, 127, 8));   /* 4000 counts total, 16 reports */
    n = rig_run(g, 600, 3000);
    for (i = 0; i < n; i++) { sx += g[i].r.dx; sy += g[i].r.dy; }
    TEST_ASSERT_EQUAL(2000, sx);
    TEST_ASSERT_EQUAL(-2000, sy);
}

static void test_move_limits_each_refused_with_range(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(0, 0, 10, 8));        /* nothing to do */
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(2001, 2000, 127, 8)); /* 4001 counts */
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(100, 0, 128, 8));     /* step above an int8 report */
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(100, 0, 10, 51));     /* interval above 50 ms */
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(-32768, 0, 10, 8));   /* far beyond 4000 */
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(2000, 2000, 127, 8));      /* exactly 4000 */
    TEST_ASSERT_TRUE(R.p.ring_count > 0);                            /* the accepted one is queued */
}

static void test_move_that_cannot_finish_in_3_seconds_is_refused(void)
{
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_move(3751, 0, 10, 8));   /* 376 reports * 8 ms = 3008 ms */
    TEST_ASSERT_EQUAL(PROTO_OK, send_move(3750, 0, 10, 8));        /* 375 * 8 = 3000 ms */
}

static void test_move_with_wrong_payload_length_is_refused(void)
{
    uint8_t b[7] = {0};
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_MOVE, b, 5));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_MOVE, b, 7));
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_MOVE, b, 0));
}

static void test_wheel_up_to_30_notches_and_no_more(void)
{
    got_t g[64]; int n, i, sum = 0, pan = 0;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(31, 0));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(0, -31));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(0, 0));
    TEST_ASSERT_EQUAL(PROTO_E_RANGE, send_wheel(-128, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, send_wheel(-30, 30));
    n = rig_run(g, 64, 1000);
    TEST_ASSERT_EQUAL(30, n);
    for (i = 0; i < n; i++) { sum += g[i].r.wheel; pan += g[i].r.pan; }
    TEST_ASSERT_EQUAL(-30, sum);
    TEST_ASSERT_EQUAL(30, pan);
}

static void test_wheel_axes_are_independent(void)
{
    got_t g[16]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_wheel(-5, 2));
    n = rig_run(g, 16, 500);
    TEST_ASSERT_EQUAL(5, n);
    TEST_ASSERT_EQUAL(-1, g[4].r.wheel); TEST_ASSERT_EQUAL(0, g[4].r.pan);
    TEST_ASSERT_EQUAL(1, g[1].r.pan);    TEST_ASSERT_EQUAL(0, g[2].r.pan);
}

static void test_homing_is_25_left_then_25_up_at_8_ms(void)
{
    got_t g[64]; int n, i;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOME, NULL, 0));
    n = rig_run(g, 64, 1000);
    TEST_ASSERT_EQUAL(50, n);
    for (i = 0; i < 25; i++) { TEST_ASSERT_EQUAL(-127, g[i].r.dx); TEST_ASSERT_EQUAL(0, g[i].r.dy); }
    for (i = 25; i < 50; i++) { TEST_ASSERT_EQUAL(0, g[i].r.dx); TEST_ASSERT_EQUAL(-127, g[i].r.dy); }
    TEST_ASSERT_EQUAL_UINT32(49 * 8, g[49].t - g[0].t);
}

static void test_homing_rejects_a_payload(void)
{
    uint8_t b[1] = {0};
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_E_PAYLOAD, rig_send(PROTO_OP_HOME, b, 1));
}

static void test_homing_keeps_a_held_button_down_so_it_drags_to_the_corner(void)
{
    got_t g[64]; int n;
    rig_armed();
    TEST_ASSERT_EQUAL(PROTO_OK, send_button(1, PROTO_ACT_DOWN, 0));
    TEST_ASSERT_EQUAL(PROTO_OK, rig_send(PROTO_OP_HOME, NULL, 0));
    n = rig_run(g, 64, 1000);
    TEST_ASSERT_EQUAL(51, n);
    TEST_ASSERT_EQUAL(1, g[0].r.buttons);
    TEST_ASSERT_EQUAL(1, g[50].r.buttons);
}

void run_splitter(void)
{
    Unity.TestFile = __FILE__;
    RUN_TEST(test_splitter_matches_every_reference_vector);
    RUN_TEST(test_splitter_property_sum_bound_and_evenness_over_a_grid);
    RUN_TEST(test_splitter_is_symmetric_for_negative_counts);
    RUN_TEST(test_splitter_degenerate_inputs);
    RUN_TEST(test_default_pacing_is_ten_counts_every_8_ms);
    RUN_TEST(test_explicit_step_and_interval_are_honoured);
    RUN_TEST(test_executed_reports_sum_to_the_requested_counts_at_the_limit);
    RUN_TEST(test_move_limits_each_refused_with_range);
    RUN_TEST(test_move_that_cannot_finish_in_3_seconds_is_refused);
    RUN_TEST(test_move_with_wrong_payload_length_is_refused);
    RUN_TEST(test_wheel_up_to_30_notches_and_no_more);
    RUN_TEST(test_wheel_axes_are_independent);
    RUN_TEST(test_homing_is_25_left_then_25_up_at_8_ms);
    RUN_TEST(test_homing_rejects_a_payload);
    RUN_TEST(test_homing_keeps_a_held_button_down_so_it_drags_to_the_corner);
}
