/* Frame codec: ver | opcode | counter(4, LE) | payload | mac(8) = first 8 bytes of HMAC-SHA-256
 * over everything before the mac. */
#include "proto.h"
#include <string.h>

size_t proto_frame_encode(uint8_t opcode, uint32_t counter, const uint8_t *payload, size_t plen,
                          const uint8_t secret[PROTO_SECRET_LEN], uint8_t *out, size_t cap)
{
    uint8_t mac[32];
    size_t n = PROTO_HDR_LEN + plen;
    if (plen > PROTO_MAX_PAYLOAD || cap < n + PROTO_MAC_LEN) return 0;
    out[0] = (uint8_t)PROTO_VERSION;
    out[1] = opcode;
    out[2] = (uint8_t)counter;
    out[3] = (uint8_t)(counter >> 8);
    out[4] = (uint8_t)(counter >> 16);
    out[5] = (uint8_t)(counter >> 24);
    if (plen) memcpy(out + PROTO_HDR_LEN, payload, plen);
    proto_hmac_sha256(secret, PROTO_SECRET_LEN, out, n, mac);
    memcpy(out + n, mac, PROTO_MAC_LEN);
    return n + PROTO_MAC_LEN;
}

proto_err_t proto_frame_parse(const uint8_t *buf, size_t len, uint8_t *opcode, uint32_t *counter,
                              const uint8_t **payload, size_t *plen)
{
    if (buf == NULL || len < PROTO_MIN_FRAME || len > PROTO_MAX_FRAME) return PROTO_E_LEN;
    if (buf[0] != PROTO_VERSION) return PROTO_E_VERSION;
    *opcode = buf[1];
    *counter = (uint32_t)buf[2] | ((uint32_t)buf[3] << 8) | ((uint32_t)buf[4] << 16) | ((uint32_t)buf[5] << 24);
    *payload = buf + PROTO_HDR_LEN;
    *plen = len - PROTO_MIN_FRAME;
    return PROTO_OK;
}

bool proto_frame_mac_ok(const uint8_t *buf, size_t len, const uint8_t key[PROTO_SECRET_LEN])
{
    uint8_t mac[32];
    if (buf == NULL || len < PROTO_MIN_FRAME || len > PROTO_MAX_FRAME) return false;
    proto_hmac_sha256(key, PROTO_SECRET_LEN, buf, len - PROTO_MAC_LEN, mac);
    return proto_ct_equal(mac, buf + len - PROTO_MAC_LEN, PROTO_MAC_LEN);
}

size_t proto_event_encode(const proto_event_t *ev, const uint8_t nonce[PROTO_NONCE_LEN], uint8_t *out, size_t cap)
{
    size_t n = 2;
    if (ev == NULL || ev->code == 0 || ev->code >= 0x80 || cap < 2) return 0;
    out[0] = (uint8_t)PROTO_VERSION;
    out[1] = ev->code;
    switch (ev->code) {
    case PROTO_EV_STATE:
    case PROTO_EV_ERROR:
        if (cap < 3) return 0;
        out[n++] = (uint8_t)ev->arg;
        break;
    case PROTO_EV_CONFIRM:
        if (cap < 6) return 0;
        out[n++] = (uint8_t)ev->arg;
        out[n++] = (uint8_t)(ev->arg >> 8);
        out[n++] = (uint8_t)(ev->arg >> 16);
        out[n++] = (uint8_t)(ev->arg >> 24);
        break;
    case PROTO_EV_NONCE_NEEDED:
        if (nonce == NULL || cap < 2 + PROTO_NONCE_LEN) return 0;
        out[1] = 0x06;
        memcpy(out + 2, nonce, PROTO_NONCE_LEN);
        n += PROTO_NONCE_LEN;
        break;
    case PROTO_EV_STOPPED:
    case PROTO_EV_QUEUE_EMPTY:
    case PROTO_EV_CONFIRM_TIMEOUT:
        break;
    default:
        return 0;
    }
    return n;
}

size_t proto_info_encode(const proto_t *p, const uint8_t fw[3], const uint8_t build_hash[8], uint8_t out[14])
{
    out[0] = (uint8_t)PROTO_VERSION;
    out[1] = fw[0]; out[2] = fw[1]; out[3] = fw[2];
    out[4] = p->profile;
    out[5] = (uint8_t)p->state;
    memcpy(out + 6, build_hash, 8);
    return PROTO_INFO_LEN;
}
