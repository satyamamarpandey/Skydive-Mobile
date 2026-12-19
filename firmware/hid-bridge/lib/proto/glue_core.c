/* Event dispatcher and report pump: the logic between lib/proto and the board's drivers. Pure C99. */
#include "glue.h"
#include <string.h>

void glue_init(glue_t *g, proto_t *p, const glue_ops_t *ops)
{
    memset(g, 0, sizeof *g);
    g->p = p;
    g->ops = *ops;
    glue_led_init(&g->led);
}

bool glue_issue_nonce(glue_t *g)
{
    uint8_t nonce[PROTO_NONCE_LEN];
    uint8_t buf[32];
    proto_event_t ev;
    size_t n;
    if (g->p->session) return false;                  /* a running session needs no challenge */
    if (!g->ops.rng || !g->ops.rng(g->ops.ctx, nonce, sizeof nonce)) { g->rng_failures++; return false; }
    proto_set_nonce(g->p, nonce);
    ev.code = PROTO_EV_NONCE_NEEDED; ev.arg = 0;
    n = proto_event_encode(&ev, nonce, buf, sizeof buf);
    if (n && g->ops.notify) g->ops.notify(g->ops.ctx, buf, n);
    memset(nonce, 0, sizeof nonce);
    return true;
}

bool glue_issue_pair_code(glue_t *g)
{
    /* 2^32 mod 10000 = 7296: values at or above 2^32 - 7296 are drawn again, so every code is equally likely */
    const uint32_t limit = 4294960000u;
    unsigned tries;
    if (proto_state(g->p) != PROTO_ST_PAIRING) return false;
    for (tries = 0; tries < 16u; tries++) {
        uint8_t b[4];
        uint32_t v;
        if (!g->ops.rng || !g->ops.rng(g->ops.ctx, b, sizeof b)) break;
        v = (uint32_t)b[0] | ((uint32_t)b[1] << 8) | ((uint32_t)b[2] << 16) | ((uint32_t)b[3] << 24);
        memset(b, 0, sizeof b);
        if (v < limit) {
            proto_set_pair_code(g->p, (uint16_t)(v % PROTO_PAIR_CODE_LIMIT));
            return true;
        }
    }
    g->rng_failures++;
    return false;
}

static void handle(glue_t *g, const proto_event_t *ev, uint32_t now_ms)
{
    uint8_t buf[32];
    size_t n;
    switch (ev->code) {
    case PROTO_EV_NONCE_NEEDED:
        (void)glue_issue_nonce(g);
        return;
    case PROTO_EV_DROP_LINK:
        if (g->ops.disconnect) g->ops.disconnect(g->ops.ctx);
        return;
    case PROTO_EV_SECRET_COMMIT: {
        const uint8_t *s = proto_secret(g->p);
        if (!s || !g->ops.secret_store || !g->ops.secret_store(g->ops.ctx, s)) g->store_failures++;
        return;
    }
    case PROTO_EV_SECRET_ERASE:
        if (g->ops.secret_erase) g->ops.secret_erase(g->ops.ctx);
        if (g->ops.disconnect) g->ops.disconnect(g->ops.ctx);   /* the next link starts from a clean bond */
        return;
    case PROTO_EV_PAIR_RNG_NEEDED:
        (void)glue_issue_pair_code(g);
        return;
    case PROTO_EV_PAIR_CODE:
        glue_led_code(&g->led, (uint16_t)ev->arg, now_ms);   /* to the LED only: never notified, never logged */
        return;
    case PROTO_EV_STATE:
        if (ev->arg != PROTO_ST_PAIRING) glue_led_code_stop(&g->led);
        break;                                         /* and notify it */
    default:
        break;
    }
    n = proto_event_encode(ev, NULL, buf, sizeof buf);
    if (n && g->ops.notify) g->ops.notify(g->ops.ctx, buf, n);
}

unsigned glue_pump_events(glue_t *g, uint32_t now_ms)
{
    proto_event_t ev;
    unsigned count = 0;
    while (count < 64u && proto_event_pop(g->p, &ev)) {
        handle(g, &ev, now_ms);
        count++;
    }
    return count;
}

unsigned glue_pump_reports(glue_t *g, uint32_t now_ms, unsigned max)
{
    proto_report_t r;
    unsigned sent = 0;
    proto_tick(g->p, now_ms);                          /* timers run even when the endpoint is busy or absent */
    while (sent < max) {
        if (g->ops.hid_ready && !g->ops.hid_ready(g->ops.ctx)) break;   /* never pop what cannot be sent */
        if (!proto_poll(g->p, now_ms, &r)) break;
        if (!glue_hid_profile_has((proto_profile_t)g->p->profile, (proto_rpt_kind_t)r.kind)) {
            g->reports_skipped++;                                       /* e.g. neutral keyboard report, pointer-only build */
            continue;
        }
        if (g->ops.hid_send && g->ops.hid_send(g->ops.ctx, &r)) { g->reports_sent++; sent++; }
        else g->send_failures++;
    }
    return sent;
}
