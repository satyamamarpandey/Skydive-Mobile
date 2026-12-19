/* HID report bytes and the USB report descriptor per profile. Pure C99; the descriptor is raw bytes (not
 * TinyUSB macros) so a host test can parse it and check it against the report encoder. */
#include "glue.h"
#include <string.h>

/* Mouse, report ID 1: 3 buttons, X, Y (relative, -127..127), wheel, AC Pan. Body 5 bytes. */
static const uint8_t DESC_MOUSE[] = {
    0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, GLUE_RID_MOUSE,
    0x09, 0x01, 0xA1, 0x00,
    0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
    0x95, 0x01, 0x75, 0x05, 0x81, 0x03,
    0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
    0x05, 0x0C, 0x0A, 0x38, 0x02, 0x95, 0x01, 0x81, 0x06,
    0xC0, 0xC0
};

/* Keyboard, report ID 2: modifiers, reserved, 5 LED outputs (ignored), 6 key slots. Body 8 bytes. */
static const uint8_t DESC_KEYBOARD[] = {
    0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, GLUE_RID_KEYBOARD,
    0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
    0x95, 0x01, 0x75, 0x08, 0x81, 0x03,
    0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91, 0x02,
    0x95, 0x01, 0x75, 0x03, 0x91, 0x03,
    0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x05, 0x07, 0x19, 0x00, 0x2A, 0xFF, 0x00, 0x81, 0x00,
    0xC0
};

/* Consumer control, report ID 3: one 16-bit usage (0 = none). Body 2 bytes. */
static const uint8_t DESC_CONSUMER[] = {
    0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, GLUE_RID_CONSUMER,
    0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
    0xC0
};

bool glue_hid_profile_has(proto_profile_t profile, proto_rpt_kind_t kind)
{
    if (kind == PROTO_RPT_MOUSE) return proto_profile_has_mouse((uint8_t)profile);
    if (kind == PROTO_RPT_KEYBOARD || kind == PROTO_RPT_CONSUMER) return proto_profile_has_keyboard((uint8_t)profile);
    return false;
}

size_t glue_hid_encode(const proto_report_t *r, uint8_t *rid, uint8_t out[GLUE_HID_MAX_DATA])
{
    memset(out, 0, GLUE_HID_MAX_DATA);
    switch (r->kind) {
    case PROTO_RPT_MOUSE:
        *rid = GLUE_RID_MOUSE;
        out[0] = (uint8_t)(r->buttons & 0x07u);
        out[1] = (uint8_t)r->dx; out[2] = (uint8_t)r->dy; out[3] = (uint8_t)r->wheel; out[4] = (uint8_t)r->pan;
        return 5;
    case PROTO_RPT_KEYBOARD:
        *rid = GLUE_RID_KEYBOARD;
        out[0] = r->modifiers; out[1] = 0; out[2] = r->key;
        return 8;
    case PROTO_RPT_CONSUMER:
        *rid = GLUE_RID_CONSUMER;
        out[0] = (uint8_t)(r->usage & 0xFFu); out[1] = (uint8_t)(r->usage >> 8);
        return 2;
    default:
        return 0;
    }
}

static size_t put(uint8_t *out, size_t cap, size_t at, const uint8_t *src, size_t n)
{
    if (at + n > cap) return (size_t)-1;
    memcpy(out + at, src, n);
    return at + n;
}

size_t glue_hid_report_map(uint8_t profile, uint8_t *out, size_t cap)
{
    size_t n = 0;
    proto_profile_t pr = (proto_profile_t)profile;
    if (!proto_profile_valid(profile)) return 0;
    if (glue_hid_profile_has(pr, PROTO_RPT_MOUSE))    n = put(out, cap, n, DESC_MOUSE, sizeof DESC_MOUSE);
    if (n != (size_t)-1 && glue_hid_profile_has(pr, PROTO_RPT_KEYBOARD)) n = put(out, cap, n, DESC_KEYBOARD, sizeof DESC_KEYBOARD);
    if (n != (size_t)-1 && glue_hid_profile_has(pr, PROTO_RPT_CONSUMER)) n = put(out, cap, n, DESC_CONSUMER, sizeof DESC_CONSUMER);
    return n == (size_t)-1 ? 0 : n;
}

size_t glue_hid_descriptor(proto_profile_t profile, uint8_t *out, size_t cap)
{
    if (glue_profile_transport((uint8_t)profile) != GLUE_XPORT_USB) return 0;   /* BLE profiles: no USB device */
    return glue_hid_report_map((uint8_t)profile, out, cap);
}

size_t glue_neutral_reports(uint8_t profile, proto_report_t out[3])
{
    static const proto_rpt_kind_t kinds[3] = { PROTO_RPT_MOUSE, PROTO_RPT_KEYBOARD, PROTO_RPT_CONSUMER };
    size_t i, n = 0;
    for (i = 0; i < 3; i++) {
        if (!glue_hid_profile_has((proto_profile_t)profile, kinds[i])) continue;
        memset(&out[n], 0, sizeof out[n]);
        out[n].kind = (uint8_t)kinds[i];
        n++;
    }
    return n;
}
