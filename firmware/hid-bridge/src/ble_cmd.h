#ifndef BLE_CMD_H
#define BLE_CMD_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "esp_err.h"

/* Starts the radio. For the BLE profiles (3 to 5) the same GATT table also carries the HID service, so the iPhone is
 * the HID host and the command client on one connection. */
esp_err_t ble_cmd_init(uint8_t profile);
bool ble_cmd_link_ok(uint16_t conn);                    /* encrypted with a 16-byte key and bonded (never call with the bridge lock held) */
void ble_cmd_notify(const uint8_t *data, size_t len);   /* `event` notification; silently dropped without a subscribed, encrypted link */
void ble_cmd_disconnect(void);
void ble_cmd_erase_bonds(void);                         /* one slot: forget every bond */
#endif
