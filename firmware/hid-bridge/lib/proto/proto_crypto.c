/* HMAC-SHA-256 (RFC 2104) over the vendored public-domain SHA-256, constant-time compare, and
 * the two derived values of the protocol (first counter of a session, pairing check number). */
#include "proto.h"
#include "vendor/sha256.h"
#include <string.h>

#define BLOCK 64u

void proto_hmac_sha256(const uint8_t *key, size_t klen, const uint8_t *msg, size_t mlen, uint8_t out[32])
{
    uint8_t k[BLOCK], pad[BLOCK], inner[SHA256_BLOCK_SIZE];
    SHA256_CTX c;
    size_t i;

    memset(k, 0, sizeof k);
    if (klen > BLOCK) {
        sha256_init(&c);
        sha256_update(&c, key, klen);
        sha256_final(&c, k);
    } else if (klen > 0) {
        memcpy(k, key, klen);
    }
    for (i = 0; i < BLOCK; i++) pad[i] = (uint8_t)(k[i] ^ 0x36u);
    sha256_init(&c);
    sha256_update(&c, pad, BLOCK);
    if (mlen > 0) sha256_update(&c, msg, mlen);
    sha256_final(&c, inner);
    for (i = 0; i < BLOCK; i++) pad[i] = (uint8_t)(k[i] ^ 0x5cu);
    sha256_init(&c);
    sha256_update(&c, pad, BLOCK);
    sha256_update(&c, inner, sizeof inner);
    sha256_final(&c, out);
    memset(k, 0, sizeof k);
    memset(inner, 0, sizeof inner);
}

bool proto_ct_equal(const uint8_t *a, const uint8_t *b, size_t n)
{
    volatile uint8_t diff = 0;
    size_t i;
    for (i = 0; i < n; i++) diff = (uint8_t)(diff | (a[i] ^ b[i]));
    return diff == 0;
}

uint32_t proto_ctr0(const uint8_t secret[PROTO_SECRET_LEN], const uint8_t nonce[PROTO_NONCE_LEN])
{
    static const char label[] = "UPDRAFT-CTR0";   /* 12 bytes, no terminator */
    uint8_t msg[12 + PROTO_NONCE_LEN], d[32];
    memcpy(msg, label, 12);
    memcpy(msg + 12, nonce, PROTO_NONCE_LEN);
    proto_hmac_sha256(secret, PROTO_SECRET_LEN, msg, sizeof msg, d);
    return (uint32_t)d[0] | ((uint32_t)d[1] << 8) | ((uint32_t)d[2] << 16) | ((uint32_t)d[3] << 24);
}

uint8_t proto_check_value(const uint8_t secret[PROTO_SECRET_LEN])
{
    static const char label[] = "UPDRAFT-CHECK";  /* 13 bytes */
    uint8_t d[32];
    proto_hmac_sha256(secret, PROTO_SECRET_LEN, (const uint8_t *)label, 13, d);
    return (uint8_t)((((uint32_t)d[0]) | ((uint32_t)d[1] << 8)) % 100u);
}
