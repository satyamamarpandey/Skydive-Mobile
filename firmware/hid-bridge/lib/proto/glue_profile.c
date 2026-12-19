/* Profiles, the power-on selection window, HID-over-GATT layout and the build hash. Pure C99.
 * Decisions in shared/spec/hid-bridge-protocol.md section 11 and firmware/hid-bridge/HARDWARE.md section 8. */
#include "glue.h"
#include <string.h>

glue_xport_t glue_profile_transport(uint8_t profile)
{
    return profile >= PROTO_PROFILE_BLE_HID ? GLUE_XPORT_BLE : GLUE_XPORT_USB;
}

const char *glue_profile_name(uint8_t profile)
{
    switch (profile) {
    case PROTO_PROFILE_COMPOSITE:         return "composite";
    case PROTO_PROFILE_KEYBOARD_ONLY:     return "keyboard_only";
    case PROTO_PROFILE_POINTER_ONLY:      return "pointer_only";
    case PROTO_PROFILE_BLE_HID:           return "ble_hid";
    case PROTO_PROFILE_BLE_KEYBOARD_ONLY: return "ble_keyboard_only";
    case PROTO_PROFILE_BLE_POINTER_ONLY:  return "ble_pointer_only";
    default:                              return "?";
    }
}

uint8_t glue_profile_next(uint8_t cur, uint8_t mask)
{
    unsigned i;
    if (!proto_profile_valid(cur)) cur = 0;
    for (i = 1; i <= PROTO_PROFILE_COUNT; i++) {
        uint8_t c = (uint8_t)((cur + i) % PROTO_PROFILE_COUNT);
        if (mask & (1u << c)) return c;
    }
    return cur;
}

bool glue_profile_needs_rebond(uint8_t old_profile, uint8_t new_profile)
{
    if (old_profile == new_profile) return false;
    return glue_profile_transport(old_profile) == GLUE_XPORT_BLE || glue_profile_transport(new_profile) == GLUE_XPORT_BLE;
}

void glue_profile_blob_encode(uint8_t profile, uint8_t out[GLUE_PBLOB_LEN])
{
    out[0] = 'P'; out[1] = 'F'; out[2] = profile; out[3] = (uint8_t)~profile;
}

bool glue_profile_blob_decode(const uint8_t *blob, size_t len, uint8_t *profile)
{
    if (!blob || len != GLUE_PBLOB_LEN) return false;
    if (blob[0] != 'P' || blob[1] != 'F' || blob[3] != (uint8_t)~blob[2] || !proto_profile_valid(blob[2])) return false;
    *profile = blob[2];
    return true;
}

/* ---- power-on selection window ---- */
void glue_psel_init(glue_psel_t *s, uint8_t profile, uint8_t mask, bool level_down, uint32_t now_ms)
{
    memset(s, 0, sizeof *s);
    s->profile = proto_profile_valid(profile) ? profile : 0;
    s->mask = (uint8_t)(mask & GLUE_PROFILE_MASK_ALL);
    s->start_ms = s->last_ms = now_ms;
    s->armed = false;
    s->up_valid = !level_down;                 /* a button already down must go up and stay up first */
    s->up_since_ms = now_ms;
}

bool glue_psel_feed(glue_psel_t *s, bool level_down, uint32_t now_ms)
{
    if (level_down) {
        if (s->armed) {
            s->armed = false;
            s->profile = glue_profile_next(s->profile, s->mask);
            s->changed = true;
            s->last_ms = now_ms;
        }
        s->up_valid = false;
    } else if (!s->up_valid) {
        s->up_valid = true;
        s->up_since_ms = now_ms;
    } else if (!s->armed && (uint32_t)(now_ms - s->up_since_ms) >= GLUE_PSEL_DEBOUNCE_MS) {
        s->armed = true;
    }
    return (uint32_t)(now_ms - s->last_ms) >= GLUE_PSEL_WINDOW_MS || (uint32_t)(now_ms - s->start_ms) >= GLUE_PSEL_MAX_MS;
}

/* ---- HID over GATT ---- */
size_t glue_hogp_layout(uint8_t profile, glue_hogp_report_t out[GLUE_HOGP_MAX_REPORTS])
{
    size_t n = 0;
    if (glue_profile_transport(profile) != GLUE_XPORT_BLE || !proto_profile_valid(profile)) return 0;
    if (proto_profile_has_mouse(profile)) {
        out[n].kind = PROTO_RPT_MOUSE; out[n].report_id = GLUE_RID_MOUSE; out[n].type = GLUE_HOGP_INPUT; out[n].len = 5; n++;
    }
    if (proto_profile_has_keyboard(profile)) {
        out[n].kind = PROTO_RPT_KEYBOARD; out[n].report_id = GLUE_RID_KEYBOARD; out[n].type = GLUE_HOGP_INPUT; out[n].len = 8; n++;
        out[n].kind = PROTO_RPT_KEYBOARD; out[n].report_id = GLUE_RID_KEYBOARD; out[n].type = GLUE_HOGP_OUTPUT; out[n].len = 1; n++;
        out[n].kind = PROTO_RPT_CONSUMER; out[n].report_id = GLUE_RID_CONSUMER; out[n].type = GLUE_HOGP_INPUT; out[n].len = 2; n++;
    }
    return n;
}

bool glue_hogp_ready(uint8_t profile, uint8_t subscribed_mask, bool link_ok)
{
    glue_hogp_report_t l[GLUE_HOGP_MAX_REPORTS];
    size_t n = glue_hogp_layout(profile, l), i;
    if (n == 0 || !link_ok) return false;
    for (i = 0; i < n; i++) {
        if (l[i].type == GLUE_HOGP_INPUT && !(subscribed_mask & (1u << l[i].report_id))) return false;
    }
    return true;
}

uint16_t glue_ble_appearance(uint8_t profile)
{
    switch (profile) {
    case PROTO_PROFILE_BLE_HID:           return 0x03C0;   /* Generic HID */
    case PROTO_PROFILE_BLE_KEYBOARD_ONLY: return 0x03C1;   /* Keyboard */
    case PROTO_PROFILE_BLE_POINTER_ONLY:  return 0x03C2;   /* Mouse */
    default:                              return 0;
    }
}

const char *glue_ble_name(uint8_t profile)
{
    switch (profile) {
    case PROTO_PROFILE_BLE_KEYBOARD_ONLY: return "Updraft Keys";
    case PROTO_PROFILE_BLE_POINTER_ONLY:  return "Updraft Mouse";
    default:                              return "Updraft HID";
    }
}

/* ---- build hash ---- */
void glue_build_hash(const uint8_t elf_sha256[32], const char *fallback, uint8_t out[8])
{
    uint8_t acc = 0, h[32];
    size_t i;
    for (i = 0; i < 32; i++) acc |= elf_sha256[i];
    if (acc) {
        memcpy(out, elf_sha256, 8);
        return;
    }
    {
        static const uint8_t key[] = "UPDRAFT-BUILD";
        proto_hmac_sha256(key, sizeof key - 1, (const uint8_t *)fallback, fallback ? strlen(fallback) : 0, h);
        memcpy(out, h, 8);
        acc = 0;
        for (i = 0; i < 8; i++) acc |= out[i];
        if (!acc) out[0] = 1;
    }
}

void glue_build_hash_hex(const uint8_t hash[8], char out[17])
{
    static const char hex[] = "0123456789abcdef";
    size_t i;
    for (i = 0; i < 8; i++) { out[2 * i] = hex[hash[i] >> 4]; out[2 * i + 1] = hex[hash[i] & 15]; }
    out[16] = 0;
}
