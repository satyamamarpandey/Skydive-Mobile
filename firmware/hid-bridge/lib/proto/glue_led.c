/* LED pattern generator. Pure function of (mode, time, check value). */
#include "glue.h"
#include <string.h>

#define BLINK_ON_MS   200u
#define BLINK_OFF_MS  250u
#define ZERO_ON_MS    800u
#define DIGIT_GAP_MS  1500u
#define TAIL_MS       3000u

void glue_led_init(glue_led_t *l) { memset(l, 0, sizeof *l); }

void glue_led_check(glue_led_t *l, uint8_t value, uint32_t now_ms)
{
    if (value > 99) value = 99;
    l->check_active = true;
    l->tens = (uint8_t)(value / 10);
    l->ones = (uint8_t)(value % 10);
    l->start_ms = now_ms;
}

void glue_led_check_stop(glue_led_t *l) { l->check_active = false; }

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

uint32_t glue_led_check_cycle_ms(uint8_t value)
{
    if (value > 99) value = 99;
    return digit_ms((uint8_t)(value / 10)) + DIGIT_GAP_MS + digit_ms((uint8_t)(value % 10)) + TAIL_MS;
}

/* true when a digit shows light at offset t (ms from the start of that digit) */
static bool digit_on(uint8_t d, uint32_t t)
{
    if (d == 0) return t < ZERO_ON_MS;
    return (t % (BLINK_ON_MS + BLINK_OFF_MS)) < BLINK_ON_MS;
}

static bool check_on(const glue_led_t *l, uint32_t now_ms)
{
    uint8_t value = (uint8_t)(l->tens * 10u + l->ones);
    uint32_t t = (uint32_t)(now_ms - l->start_ms) % glue_led_check_cycle_ms(value);
    uint32_t a = digit_ms(l->tens);
    if (t < a) return digit_on(l->tens, t);
    t -= a;
    if (t < DIGIT_GAP_MS) return false;
    t -= DIGIT_GAP_MS;
    if (t < digit_ms(l->ones)) return digit_on(l->ones, t);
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
        if (l->check_active) {
            glue_rgb_t w = {255, 255, 255};
            return check_on(l, now_ms) ? w : off;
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
