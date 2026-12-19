#ifndef HELPERS_H
#define HELPERS_H
#include "unity.h"
#include "proto.h"
#include "vectors_gen.h"
#include <string.h>

typedef struct { proto_t p; uint32_t ctr; uint32_t now; uint32_t last_ping; } rig_t;
extern rig_t R;
typedef struct { proto_report_t r; uint32_t t; } got_t;

void rig_reset(proto_profile_t profile, bool allow_shift);   /* init, secret, link up, nonce set, no hello */
proto_err_t rig_hello(void);
void rig_armed(void);                                         /* composite profile, shift off, hello done, events drained */
void rig_armed_with(proto_profile_t profile, bool allow_shift);
proto_err_t rig_send(uint8_t op, const void *payload, size_t n);   /* next counter, current time */
proto_err_t rig_send_ctr(uint8_t op, uint32_t ctr, const void *payload, size_t n);   /* explicit counter, no bookkeeping */
size_t rig_frame(uint8_t *out, uint8_t op, uint32_t ctr, const void *payload, size_t n);
/* Poll once per millisecond (pinging every 400 ms) until the queue is empty. Returns reports received. */
int rig_run(got_t *out, int max, uint32_t max_ms);
void rig_idle_ms(uint32_t ms);                                /* advance time with pings, discard reports */
int ev_drain(void);                                           /* discard all events, return how many */
bool ev_seen(uint8_t code, uint32_t *arg);                    /* consume events; true if one with code was present */
int ev_count_code(uint8_t code);                              /* consume events; how many carried code */
bool is_neutral(const proto_report_t *r);
/* pair_confirm keyed by `secret`: match 1 carries the code read from the LED, match 0 is the one-byte cancel */
size_t rig_confirm_frame(uint8_t *out, const uint8_t secret[PROTO_SECRET_LEN], int match, uint16_t code);

#define ARRAY_LEN(a) (sizeof(a) / sizeof((a)[0]))
#endif

/* command senders (little-endian payloads) */
proto_err_t send_move(int dx, int dy, unsigned step, unsigned interval);
proto_err_t send_button(unsigned which, unsigned action, unsigned hold);
proto_err_t send_wheel(int dy, int dx);
proto_err_t send_key(unsigned mods, unsigned usage, unsigned action);
proto_err_t send_text(const char *s);
proto_err_t send_consumer(unsigned usage);
proto_err_t send_expect(uint32_t id, unsigned timeout_ms);
