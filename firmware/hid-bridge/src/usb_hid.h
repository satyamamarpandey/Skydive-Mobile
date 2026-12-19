#ifndef USB_HID_H
#define USB_HID_H
#include <stdbool.h>
#include "esp_err.h"
#include "proto.h"

esp_err_t usb_hid_init(proto_profile_t profile);
bool usb_hid_ready(void);                           /* mounted, not suspended, endpoint free */
bool usb_hid_send(const proto_report_t *r);         /* false if it could not be queued */
void usb_hid_send_neutral_all(void);                /* independent failsafe path: all-zero reports of the profile's kinds */
#endif
