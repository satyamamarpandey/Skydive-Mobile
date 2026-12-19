/* Sequencer: validated commands become jobs; jobs expand lazily into paced HID reports held in a
 * 64-entry ring. Also the move splitter, the homing sequence and the 3 s command deadline. */
#include "proto_internal.h"
#include <string.h>

static int32_t iabs(int32_t v) { return v < 0 ? -v : v; }

uint16_t proto_move_report_count(int32_t dx, int32_t dy, uint8_t step)
{
    int32_t m = iabs(dx) > iabs(dy) ? iabs(dx) : iabs(dy);
    if (step == 0 || m == 0) return 0;
    return (uint16_t)((m + step - 1) / step);
}

/* Cumulative share: report i carries trunc(d*(i+1)/n) - trunc(d*i/n). Sum over i is exactly d; each
 * report is within one count of the ideal d/n; for the longer axis |delta| <= ceil(|d|/n) <= step. */
int32_t proto_move_delta(int32_t d, uint32_t n, uint32_t i)
{
    int64_t a, b;
    if (n == 0 || i >= n) return 0;
    a = ((int64_t)d * (int64_t)(i + 1u)) / (int64_t)n;
    b = ((int64_t)d * (int64_t)i) / (int64_t)n;
    return (int32_t)(a - b);
}

static uint16_t tap_hold(uint16_t h) { return h ? h : (uint16_t)PROTO_TAP_HOLD_MS; }

uint32_t proto_job_duration_ms(const proto_job_t *j)
{
    switch (j->type) {
    case PJ_MOVE:     return (uint32_t)j->total * j->interval;
    case PJ_BUTTON:   return j->action == PROTO_ACT_CLICK ? (uint32_t)tap_hold(j->hold_ms) + PROTO_GAP_MS : PROTO_GAP_MS;
    case PJ_WHEEL:    return (uint32_t)j->total * PROTO_GAP_MS;
    case PJ_KEY:      return j->action == PROTO_ACT_CLICK ? PROTO_TAP_HOLD_MS + PROTO_GAP_MS : PROTO_GAP_MS;
    case PJ_TEXT:     return (uint32_t)j->len * 2u * PROTO_TEXT_PACE_MS;
    case PJ_CONSUMER: return PROTO_TAP_HOLD_MS + PROTO_GAP_MS;
    case PJ_HOME:     return (uint32_t)j->total * PROTO_GAP_MS;
    default:          return 0;
    }
}

static void ring_push(proto_t *p, const proto_report_t *r, uint16_t delay, uint8_t flags)
{
    uint8_t idx = (uint8_t)((p->ring_head + p->ring_count) % PROTO_RING_LEN);
    p->ring[idx].r = *r;
    p->ring[idx].delay_ms = delay;
    p->ring[idx].flags = flags;
    p->ring_count++;
}

static void neutral(proto_report_t *r, uint8_t kind)
{
    memset(r, 0, sizeof *r);
    r->kind = kind;
}

/* Generate report i of job j. Updates held-input bookkeeping (jobs are expanded strictly in order). */
static void job_report(proto_t *p, const proto_job_t *j, uint16_t i, proto_report_t *r, uint16_t *delay)
{
    uint8_t mask;
    bool shift = false;
    uint8_t usage = 0;
    switch (j->type) {
    case PJ_MOVE:
        neutral(r, PROTO_RPT_MOUSE);
        r->buttons = p->held_buttons;
        r->dx = (int8_t)proto_move_delta(j->dx, j->total, i);
        r->dy = (int8_t)proto_move_delta(j->dy, j->total, i);
        *delay = j->interval;
        break;
    case PJ_HOME:
        neutral(r, PROTO_RPT_MOUSE);
        r->buttons = p->held_buttons;
        if (i < PROTO_HOME_REPORTS) r->dx = (int8_t)-PROTO_HOME_STEP; else r->dy = (int8_t)-PROTO_HOME_STEP;
        *delay = PROTO_GAP_MS;
        break;
    case PJ_BUTTON:
        mask = (uint8_t)(1u << (j->which - 1u));
        neutral(r, PROTO_RPT_MOUSE);
        if (j->action == PROTO_ACT_UP || (j->action == PROTO_ACT_CLICK && i == 1)) p->held_buttons &= (uint8_t)~mask;
        else p->held_buttons |= mask;
        r->buttons = p->held_buttons;
        *delay = (j->action == PROTO_ACT_CLICK && i == 0) ? tap_hold(j->hold_ms) : (uint16_t)PROTO_GAP_MS;
        break;
    case PJ_WHEEL:
        neutral(r, PROTO_RPT_MOUSE);
        r->buttons = p->held_buttons;
        if (i < (uint16_t)iabs(j->dy)) r->wheel = (int8_t)(j->dy < 0 ? -1 : 1);
        if (i < (uint16_t)iabs(j->dx)) r->pan = (int8_t)(j->dx < 0 ? -1 : 1);
        *delay = PROTO_GAP_MS;
        break;
    case PJ_KEY:
        neutral(r, PROTO_RPT_KEYBOARD);
        if (j->action == PROTO_ACT_UP || (j->action == PROTO_ACT_CLICK && i == 1)) {
            p->held_mods = 0; p->held_key = 0;
        } else {
            p->held_mods = j->mods; p->held_key = j->usage;
        }
        r->modifiers = p->held_mods; r->key = p->held_key;
        *delay = (j->action == PROTO_ACT_CLICK && i == 0) ? (uint16_t)PROTO_TAP_HOLD_MS : (uint16_t)PROTO_GAP_MS;
        break;
    case PJ_TEXT:
        neutral(r, PROTO_RPT_KEYBOARD);
        if ((i & 1u) == 0) {
            (void)proto_keymap_char(j->text[i / 2u], &usage, &shift);   /* validated at admission */
            p->held_mods = shift ? 0x02 : 0; p->held_key = usage;
        } else {
            p->held_mods = 0; p->held_key = 0;
        }
        r->modifiers = p->held_mods; r->key = p->held_key;
        *delay = PROTO_TEXT_PACE_MS;
        break;
    case PJ_CONSUMER:
    default:
        neutral(r, PROTO_RPT_CONSUMER);
        p->held_usage = (i == 0) ? j->cusage : 0;
        r->usage = p->held_usage;
        *delay = (i == 0) ? (uint16_t)PROTO_TAP_HOLD_MS : (uint16_t)PROTO_GAP_MS;
        break;
    }
}

static void refill(proto_t *p)
{
    while (p->ring_count < PROTO_RING_LEN && p->job_count > 0) {
        proto_job_t *j = &p->jobs[0];
        proto_report_t r;
        uint16_t delay = 0;
        uint8_t flags = 0;
        job_report(p, j, j->next, &r, &delay);
        if (j->next == 0) flags |= PROTO_RF_FIRST;
        j->next++;
        if (j->next >= j->total) flags |= PROTO_RF_LAST;
        ring_push(p, &r, delay, flags);
        if (flags & PROTO_RF_LAST) {
            p->job_count--;
            memmove(&p->jobs[0], &p->jobs[1], (size_t)p->job_count * sizeof p->jobs[0]);
        }
    }
}

void proto_seq_reset(proto_t *p)
{
    p->ring_head = 0;
    p->ring_count = 0;
    p->job_count = 0;
    p->job_active = false;
    p->busy = false;
    p->stall_valid = false;
    p->held_buttons = 0;
    p->held_mods = 0;
    p->held_key = 0;
    p->held_usage = 0;
}

void proto_seq_release_all(proto_t *p)
{
    proto_report_t r;
    proto_seq_reset(p);
    neutral(&r, PROTO_RPT_MOUSE);    ring_push(p, &r, 0, PROTO_RF_URGENT);
    neutral(&r, PROTO_RPT_KEYBOARD); ring_push(p, &r, 0, PROTO_RF_URGENT);
    neutral(&r, PROTO_RPT_CONSUMER); ring_push(p, &r, 0, PROTO_RF_URGENT);
}

proto_err_t proto_seq_admit(proto_t *p, uint32_t now_ms, const proto_job_t *job)
{
    if (p->job_count >= PROTO_JOB_QUEUE) return PROTO_E_BUSY;
    if (proto_job_duration_ms(job) > PROTO_CMD_DEADLINE_MS) return PROTO_E_RANGE;
    if (p->ring_count == 0 && p->job_count == 0) p->next_due_ms = now_ms;
    p->jobs[p->job_count++] = *job;
    p->busy = true;
    refill(p);
    return PROTO_OK;
}

bool proto_seq_pop(proto_t *p, uint32_t now_ms, proto_report_t *out)
{
    proto_ring_entry_t *e;
    refill(p);
    if (p->ring_count == 0) return false;
    e = &p->ring[p->ring_head];
    if (!(e->flags & PROTO_RF_URGENT) && (int32_t)(now_ms - p->next_due_ms) < 0) return false;
    *out = e->r;
    p->stall_valid = false;
    if (e->flags & PROTO_RF_FIRST) { p->job_active = true; p->job_start_ms = now_ms; }
    p->next_due_ms = now_ms + ((e->flags & PROTO_RF_URGENT) ? 0u : e->delay_ms);
    if (e->flags & PROTO_RF_LAST) p->job_active = false;
    p->ring_head = (uint8_t)((p->ring_head + 1u) % PROTO_RING_LEN);
    p->ring_count--;
    refill(p);
    if (p->busy && p->ring_count == 0 && p->job_count == 0) {
        p->busy = false;
        proto_ev_push(p, PROTO_EV_QUEUE_EMPTY, 0);
    }
    return true;
}

bool proto_seq_deadline_passed(const proto_t *p, uint32_t now_ms)
{
    return p->job_active && (uint32_t)(now_ms - p->job_start_ms) > PROTO_CMD_DEADLINE_MS;
}

bool proto_seq_stalled(proto_t *p, uint32_t now_ms)
{
    const proto_ring_entry_t *e;
    /* busy is false when only the neutral reports of a release are waiting: those may wait as long as it takes */
    if (!p->busy || p->ring_count == 0) { p->stall_valid = false; return false; }
    e = &p->ring[p->ring_head];
    if (!(e->flags & PROTO_RF_URGENT) && (int32_t)(now_ms - p->next_due_ms) < 0) { p->stall_valid = false; return false; }
    if (!p->stall_valid) { p->stall_valid = true; p->stall_since_ms = now_ms; return false; }
    return (uint32_t)(now_ms - p->stall_since_ms) > PROTO_CMD_DEADLINE_MS;
}
