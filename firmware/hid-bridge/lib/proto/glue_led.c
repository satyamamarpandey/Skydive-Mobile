/* LED pattern generator. Pure function of (mode, time, pairing code). */
#include "glue.h"
#include <string.h>

#define BLINK_ON_MS   200u
#define BLINK_OFF_MS  250u
#define ZERO_ON_MS    800u
#define DIGIT_GAP_MS  1500u
#define TAIL_MS       3000u

void glue_led_init(glue_led_t *l) { memset(l, 0, sizeof *l); }

static void split_digits(uint16_t value, uint8_t d[GLUE_LED_CODE_DIGITS])
{
    size_t i;
    if (value > PROTO_PAIR_CODE_MAX) value = PROTO_PAIR_CODE_MAX;
    for (i = GLUE_LED_CODE_DIGITS; i > 0; i--) { d[i - 1] = (uint8_t)(value % 10u); value = (uint16_t)(value / 10u); }
}

void glue_led_code(glue_led_t *l, uint16_t value, uint32_t now_ms)
{
    l->code_active = true;
    split_digits(value, l->digit);
    l->start_ms = now_ms;
}

void glue_led_code_stop(glue_led_t *l)
{
    l->code_active = false;
    memset(l->digit, 0, sizeof l->digit);
}

void glue_led_select(glue_led_t *l, uint8_t profile, uint32_t now_ms)
{
    l->select_active = true;
    l->select_n = (uint8_t)(profile + 1u);
    l->select_ble = glue_profile_transport(profile) == GLUE_XPORT_BLE;
    l->select_start_ms = now_ms;
}

void glue_led_select_stop(glue_led_t *l) { l->select_active = false; }

static uint32_t digit_ms(uint8_t d)
{
    return d == 0 ? ZERO_ON_MS + BLINK_OFF_MS : (uint32_t)d * (BLINK_ON_MS + BLINK_OFF_MS);
}

static uint32_t cycle_ms(const uint8_t d[GLUE_LED_CODE_DIGITS])
{
    uint32_t t = TAIL_MS + (GLUE_LED_CODE_DIGITS - 1u) * DIGIT_GAP_MS;
    size_t i;
    for (i = 0; i < GLUE_LED_CODE_DIGITS; i++) t += digit_ms(d[i]);
    return t;
}

uint32_t glue_led_code_cycle_ms(uint16_t value)
{
    uint8_t d[GLUE_LED_CODE_DIGITS];
    split_digits(value, d);
    return cycle_ms(d);
}

/* true when a digit shows light at offset t (ms from the start of that digit) */
static bool digit_on(uint8_t d, uint32_t t)
{
    if (d == 0) return t < ZERO_ON_MS;
    return (t % (BLINK_ON_MS + BLINK_OFF_MS)) < BLINK_ON_MS;
}

static bool code_on(const glue_led_t *l, uint32_t now_ms)
{
    uint32_t t = (uint32_t)(now_ms - l->start_ms) % cycle_ms(l->digit);
    size_t i;
    for (i = 0; i < GLUE_LED_CODE_DIGITS; i++) {
        uint32_t a = digit_ms(l->digit[i]);
        if (t < a) return digit_on(l->digit[i], t);
        t -= a;
        if (t < DIGIT_GAP_MS) return false;       /* after the last digit this is the start of the long pause */
        t -= DIGIT_GAP_MS;
    }
    return false;
}

glue_rgb_t glue_led_render(const glue_led_t *l, proto_led_t mode, uint32_t now_ms)
{
    glue_rgb_t off = {0, 0, 0};
    if (l->select_active) {
        uint32_t blink = BLINK_ON_MS + BLINK_OFF_MS;
        uint32_t t = (uint32_t)(now_ms - l->select_start_ms) % ((uint32_t)l->select_n * blink + DIGIT_GAP_MS);
        glue_rgb_t usb = {0, 200, 200}, ble = {160, 0, 255};
        if (t < (uint32_t)l->select_n * blink && (t % blink) < BLINK_ON_MS) return l->select_ble ? ble : usb;
        return off;
    }
    switch (mode) {
    case PROTO_LED_GREEN_SLOW: {
        glue_rgb_t c = {0, 200, 0};
        return (now_ms % 2000u) < 150u ? c : off;
    }
    case PROTO_LED_AMBER: { glue_rgb_t c = {255, 110, 0}; return c; }
    case PROTO_LED_RED:   { glue_rgb_t c = {255, 0, 0};   return c; }
    case PROTO_LED_BLUE_PAIR:
        if (l->code_active) {
            glue_rgb_t w = {255, 255, 255};
            return code_on(l, now_ms) ? w : off;
        } else {
            uint32_t m = now_ms % 1600u;
            glue_rgb_t c = {0, 0, 255};
            return (m < 120u || (m >= 240u && m < 360u)) ? c : off;
        }
    case PROTO_LED_WHITE_PULSE: {
        uint32_t ph = now_ms % 1000u;
        uint32_t v = (ph < 500u ? ph : 1000u - ph) * 255u / 500u;
        glue_rgb_t c = {(uint8_t)v, (uint8_t)v, (uint8_t)v};
        return c;
    }
    default: return off;
    }
}
