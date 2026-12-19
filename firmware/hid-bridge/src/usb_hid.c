/* USB device: one HID interface carrying mouse, keyboard and consumer reports (report IDs 1 to 3).
 * Device only. No other class is configured (sdkconfig.defaults) and the board never enumerates anything. */
#include "usb_hid.h"
#include "glue.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "tinyusb.h"
#include "tinyusb_default_config.h"
#include "tusb.h"
#include <stdio.h>
#include <string.h>

static const char *TAG = "usb";

#define USB_VID 0x303A      /* Espressif's vendor ID, for the owner's private board. See HARDWARE.md before sharing boards. */
#define USB_PID 0x4008
#define EP_HID  0x81

static uint8_t s_report_desc[GLUE_HID_DESC_MAX];
static size_t  s_report_desc_len;
static proto_profile_t s_profile;
static char s_serial[24];

static const tusb_desc_device_t s_dev = {
    .bLength = sizeof(tusb_desc_device_t),
    .bDescriptorType = TUSB_DESC_DEVICE,
    .bcdUSB = 0x0200,
    .bDeviceClass = 0x00,
    .bDeviceSubClass = 0x00,
    .bDeviceProtocol = 0x00,
    .bMaxPacketSize0 = CFG_TUD_ENDPOINT0_SIZE,
    .idVendor = USB_VID,
    .idProduct = USB_PID,
    .bcdDevice = 0x0200,
    .iManufacturer = 0x01,
    .iProduct = 0x02,
    .iSerialNumber = 0x03,
    .bNumConfigurations = 0x01,
};

#define CFG_LEN (TUD_CONFIG_DESC_LEN + TUD_HID_DESC_LEN)
static uint8_t s_cfg[CFG_LEN];

static const char *s_strings[] = {
    (const char[]){ 0x09, 0x04 },     /* 0: English (US) */
    "Updraft",                        /* 1: manufacturer */
    "Updraft HID Bridge",             /* 2: product */
    s_serial,                         /* 3: serial, from the chip's MAC address */
    "Updraft HID",                    /* 4: HID interface */
};

/* TinyUSB callbacks (device HID class) */
uint8_t const *tud_hid_descriptor_report_cb(uint8_t instance)
{
    (void)instance;
    return s_report_desc;
}

uint16_t tud_hid_get_report_cb(uint8_t instance, uint8_t report_id, hid_report_type_t report_type, uint8_t *buffer, uint16_t reqlen)
{
    (void)instance; (void)report_id; (void)report_type; (void)buffer; (void)reqlen;
    return 0;                          /* no feature reports; the keyboard LED output report is ignored below */
}

void tud_hid_set_report_cb(uint8_t instance, uint8_t report_id, hid_report_type_t report_type, uint8_t const *buffer, uint16_t bufsize)
{
    (void)instance; (void)report_id; (void)report_type; (void)buffer; (void)bufsize;
}

esp_err_t usb_hid_init(proto_profile_t profile)
{
    uint8_t mac[6] = {0};
    s_profile = profile;
    s_report_desc_len = glue_hid_descriptor(profile, s_report_desc, sizeof s_report_desc);
    if (s_report_desc_len == 0) return ESP_ERR_INVALID_ARG;

    (void)esp_efuse_mac_get_default(mac);
    snprintf(s_serial, sizeof s_serial, "UPD-%02X%02X%02X%02X%02X%02X", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);

    {
        const uint8_t cfg[CFG_LEN] = {
            TUD_CONFIG_DESCRIPTOR(1, 1, 0, CFG_LEN, 0x00, 100),                       /* bus powered, 100 mA */
            TUD_HID_DESCRIPTOR(0, 4, HID_ITF_PROTOCOL_NONE, s_report_desc_len, EP_HID, 16, 1),
        };
        memcpy(s_cfg, cfg, sizeof cfg);
    }

    tinyusb_config_t tusb = TINYUSB_DEFAULT_CONFIG();
    tusb.descriptor.device = &s_dev;
    tusb.descriptor.string = s_strings;
    tusb.descriptor.string_count = sizeof s_strings / sizeof s_strings[0];
    tusb.descriptor.full_speed_config = s_cfg;
    ESP_LOGI(TAG, "HID descriptor %u bytes, profile %d", (unsigned)s_report_desc_len, (int)profile);
    return tinyusb_driver_install(&tusb);
}

bool usb_hid_ready(void)
{
    return tud_mounted() && !tud_suspended() && tud_hid_ready();
}

bool usb_hid_send(const proto_report_t *r)
{
    uint8_t rid = 0, body[GLUE_HID_MAX_DATA];
    size_t n = glue_hid_encode(r, &rid, body);
    if (n == 0) return false;
    return tud_hid_report(rid, body, (uint16_t)n);
}

void usb_hid_send_neutral_all(void)
{
    static const proto_rpt_kind_t kinds[] = { PROTO_RPT_MOUSE, PROTO_RPT_KEYBOARD, PROTO_RPT_CONSUMER };
    size_t i;
    if (!tud_mounted()) return;
    for (i = 0; i < sizeof kinds / sizeof kinds[0]; i++) {
        proto_report_t r;
        memset(&r, 0, sizeof r);
        r.kind = (uint8_t)kinds[i];
        if (!glue_hid_profile_has(s_profile, kinds[i])) continue;
        (void)usb_hid_send(&r);        /* best effort: the endpoint may be busy; the caller repeats */
    }
}
