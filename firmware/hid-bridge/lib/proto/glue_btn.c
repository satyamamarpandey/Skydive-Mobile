/* Stop button gesture detector. See glue.h for the rules. Pure C99. */
#include "glue.h"
#include <string.h>

void glue_btn_init(glue_btn_t *b, bool level_down)
{
    memset(b, 0, sizeof *b);
    /* A button already down at boot is treated as held: no PRESS (the board starts in IDLE, nothing to stop),
     * and holding it 5 s after boot still reaches LONG5 (pairing), counted from the first feed. */
    b->down = level_down;
    b->hold_unset = level_down;
}

bool glue_btn_feed(glue_btn_t *b, bool level_down, bool latched, uint32_t now_ms, proto_btn_t *out)
{
    if (!level_down) {
        if (!b->up_valid) { b->up_valid = true; b->up_since_ms = now_ms; }
        if (b->down && (uint32_t)(now_ms - b->up_since_ms) >= GLUE_BTN_RELEASE_DEBOUNCE_MS) b->down = false;
        return false;
    }
    b->up_valid = false;

    if (!b->down) {                                       /* a fresh down edge */
        bool settled, in_window;
        b->down = true;
        b->down_ms = now_ms;
        b->long_fired = false;
        b->hold_unset = false;
        settled = !b->have_edge || (uint32_t)(now_ms - b->last_edge_ms) >= GLUE_BTN_SETTLE_MS;
        in_window = b->first_valid && (uint32_t)(now_ms - b->first_ms) <= GLUE_BTN_DOUBLE_WINDOW_MS;
        b->have_edge = true;
        b->last_edge_ms = now_ms;
        if (in_window) {
            b->first_valid = false;                       /* a pair is consumed whichever way it went */
            *out = b->first_arms_double ? PROTO_BTN_DOUBLE : PROTO_BTN_PRESS;
            return true;
        }
        b->first_valid = true;
        b->first_ms = now_ms;
        b->first_arms_double = latched && settled;
        *out = PROTO_BTN_PRESS;
        return true;
    }

    if (b->hold_unset) { b->hold_unset = false; b->down_ms = now_ms; }
    if (!b->long_fired && (uint32_t)(now_ms - b->down_ms) >= GLUE_BTN_LONG_MS) {
        b->long_fired = true;
        *out = PROTO_BTN_LONG5;
        return true;
    }
    return false;
}
