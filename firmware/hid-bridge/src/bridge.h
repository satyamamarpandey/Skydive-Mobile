/* Shared state of the bridge and the few calls the drivers make into it.
 *
 * Threading. lib/proto wants one context. Three tasks touch it (the bridge task, the NimBLE host task, the
 * button wake-up), so every call goes through bridge_lock(): only one of them runs inside the core at a time.
 * Nothing that can block on another driver (NimBLE, USB) is ever called while the lock is held: notifications,
 * disconnects and bond erasure are queued and carried out by the bridge task after it unlocks. */
#ifndef BRIDGE_H
#define BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "proto.h"

uint32_t bridge_now_ms(void);
void     bridge_poke(void);                                   /* wake the bridge task now */

/* called by ble_cmd.c (NimBLE host task) */
proto_err_t bridge_rx(const uint8_t *frame, size_t len);      /* one frame written to `command`; result is the ATT result */
void     bridge_link_changed(bool up);
void     bridge_notifications_enabled(void);                  /* the client subscribed to `event`: issue a fresh nonce */
bool     bridge_pairing_window(void);                         /* state == PAIRING */
void     bridge_info(uint8_t out[PROTO_INFO_LEN]);            /* content of the `info` characteristic */

#endif
