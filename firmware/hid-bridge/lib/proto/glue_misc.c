/* Secret blob, CRC and ATT error mapping. Pure C99. */
#include "glue.h"
#include <string.h>

uint32_t glue_crc32(const uint8_t *d, size_t n)
{
    uint32_t c = 0xFFFFFFFFu;
    size_t i;
    int k;
    for (i = 0; i < n; i++) {
        c ^= d[i];
        for (k = 0; k < 8; k++) c = (c >> 1) ^ (0xEDB88320u & (uint32_t)(-(int32_t)(c & 1u)));
    }
    return ~c;
}

static const uint8_t BLOB_MAGIC[4] = { 'U', 'D', 'S', 'B' };

void glue_secret_blob_encode(const uint8_t secret[PROTO_SECRET_LEN], uint8_t out[GLUE_BLOB_LEN])
{
    uint32_t crc;
    memcpy(out, BLOB_MAGIC, 4);
    out[4] = 1; out[5] = 0; out[6] = 0; out[7] = 0;
    memcpy(out + 8, secret, PROTO_SECRET_LEN);
    crc = glue_crc32(out, 8 + PROTO_SECRET_LEN);
    out[40] = (uint8_t)crc; out[41] = (uint8_t)(crc >> 8); out[42] = (uint8_t)(crc >> 16); out[43] = (uint8_t)(crc >> 24);
}

bool glue_secret_blob_decode(const uint8_t *blob, size_t len, uint8_t secret[PROTO_SECRET_LEN])
{
    uint32_t crc;
    uint8_t acc = 0;
    size_t i;
    if (!blob || len != GLUE_BLOB_LEN) return false;
    if (memcmp(blob, BLOB_MAGIC, 4) != 0 || blob[4] != 1 || blob[5] || blob[6] || blob[7]) return false;
    crc = (uint32_t)blob[40] | ((uint32_t)blob[41] << 8) | ((uint32_t)blob[42] << 16) | ((uint32_t)blob[43] << 24);
    if (crc != glue_crc32(blob, 8 + PROTO_SECRET_LEN)) return false;
    for (i = 0; i < PROTO_SECRET_LEN; i++) acc |= blob[8 + i];
    if (acc == 0) return false;                       /* an all-zero secret is never a pairing */
    memcpy(secret, blob + 8, PROTO_SECRET_LEN);
    return true;
}

uint8_t glue_att_code(proto_err_t e)
{
    if (e == PROTO_OK) return 0;
    return (uint8_t)(GLUE_ATT_APP_BASE + (unsigned)e);
}

uint32_t glue_latch_mark(proto_state_t state)
{
    return state == PROTO_ST_STOPPED ? GLUE_LATCH_MARK : 0u;
}

bool glue_latch_restore(uint32_t mark, bool power_on_reset)
{
    return !power_on_reset && mark == GLUE_LATCH_MARK;
}
