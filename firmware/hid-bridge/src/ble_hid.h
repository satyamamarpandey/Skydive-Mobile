#ifndef BLE_HID_H
#define BLE_HID_H
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "proto.h"

/* HID over GATT (HOGP) for the BLE profiles 3 to 5. One GATT table on the same link as the command service. */
esp_err_t ble_hid_register(uint8_t profile);        /* before the host starts: adds HID, Device Information and Battery services */
void ble_hid_on_connect(uint16_t conn);
void ble_hid_on_disconnect(void);
void ble_hid_on_subscribe(uint16_t attr_handle, bool notify);   /* NimBLE host task; ignores handles that are not input reports */

/* Called with the bridge lock held: no NimBLE call, no blocking. Reports go into a small ring. */
bool ble_hid_ready(void);                           /* encrypted bonded link, every input report subscribed, ring has room */
bool ble_hid_send(const proto_report_t *r);
/* Called by the bridge task after it unlocked: pushes the ring out as notifications, in order. */
void ble_hid_flush(void);
/* Independent failsafe (timer task, bridge task stalled): drop the ring, notify neutral reports directly. */
void ble_hid_failsafe(void);
#endif
