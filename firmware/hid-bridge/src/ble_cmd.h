#ifndef BLE_CMD_H
#define BLE_CMD_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "esp_err.h"

esp_err_t ble_cmd_init(void);
void ble_cmd_notify(const uint8_t *data, size_t len);   /* `event` notification; silently dropped without a subscribed, encrypted link */
void ble_cmd_disconnect(void);
void ble_cmd_erase_bonds(void);                         /* one slot: forget every bond */
#endif
