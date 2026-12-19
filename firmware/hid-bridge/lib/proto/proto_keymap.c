/* USB HID usage ids for the keys the text command can type, and the consumer allow-list. */
#include "proto.h"

bool proto_keymap_char(char c, uint8_t *usage, bool *shift)
{
    static const struct { char base; uint8_t usage; } punct[] = {
        {'\n', 0x28}, {'\t', 0x2B}, {' ', 0x2C}, {'-', 0x2D}, {'=', 0x2E}, {'[', 0x2F}, {']', 0x30},
        {'\\', 0x31}, {';', 0x33}, {'\'', 0x34}, {'`', 0x35}, {',', 0x36}, {'.', 0x37}, {'/', 0x38}
    };
    static const char shifted_digits[] = ")!@#$%^&*(";          /* shift + 0..9 */
    static const struct { char c; char base; } shifted_punct[] = {
        {'_', '-'}, {'+', '='}, {'{', '['}, {'}', ']'}, {'|', '\\'}, {':', ';'}, {'"', '\''},
        {'~', '`'}, {'<', ','}, {'>', '.'}, {'?', '/'}
    };
    size_t i;
    bool sh = false;
    uint8_t u = 0;
    char base = c;

    if (c >= 'a' && c <= 'z') u = (uint8_t)(0x04 + (c - 'a'));
    else if (c >= 'A' && c <= 'Z') { u = (uint8_t)(0x04 + (c - 'A')); sh = true; }
    else if (c >= '1' && c <= '9') u = (uint8_t)(0x1E + (c - '1'));
    else if (c == '0') u = 0x27;
    else {
        for (i = 0; i < sizeof shifted_digits - 1; i++) {
            if (c == shifted_digits[i]) { *usage = (uint8_t)(i == 0 ? 0x27 : 0x1E + (i - 1)); *shift = true; return true; }
        }
        for (i = 0; i < sizeof shifted_punct / sizeof shifted_punct[0]; i++) {
            if (c == shifted_punct[i].c) { base = shifted_punct[i].base; sh = true; break; }
        }
        for (i = 0; i < sizeof punct / sizeof punct[0]; i++) {
            if (base == punct[i].base) { u = punct[i].usage; break; }
        }
        if (u == 0) return false;
    }
    *usage = u;
    *shift = sh;
    return true;
}

bool proto_usage_valid(uint8_t usage)
{
    return (usage >= 0x04 && usage <= 0x73) || (usage >= 0xE0 && usage <= 0xE7);
}

bool proto_consumer_allowed(uint16_t usage)
{
    switch (usage) {
    case 0x00E9: /* volume up */
    case 0x00EA: /* volume down */
    case 0x00E2: /* mute */
    case 0x00CD: /* play / pause */
    case 0x00B5: /* next track */
    case 0x00B6: /* previous track */
    case 0x0040: /* menu */
    case 0x0223: /* AC Home */
        return true;
    default:
        return false;
    }
}
