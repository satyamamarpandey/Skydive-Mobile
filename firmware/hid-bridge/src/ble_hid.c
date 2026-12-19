/* HID over GATT (Bluetooth keyboard, mouse and consumer control) next to the command service, on one connection.
 *
 * What is decided where: the report bytes, the report map, which Report characteristics exist and when the host may be
 * sent anything are board-independent and host-tested (lib/proto/glue_hid.c, glue_profile.c). This file builds the NimBLE
 * tables from that layout and moves bytes.
 *
 * Lock discipline: ble_hid_ready and ble_hid_send run under the bridge lock and never call NimBLE (a NimBLE call can
 * wait on the host task, which can wait on the bridge lock). They only touch a small ring guarded by its own spinlock.
 * The bridge task empties the ring with ble_hid_flush after it released the bridge lock, so the stop button's neutral
 * reports leave in the same pass that created them, in order, behind whatever was queued before. */
#include "ble_hid.h"
#include "ble_cmd.h"
#include "glue.h"
#include "board_config.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "host/ble_hs.h"
#include "os/os_mbuf.h"
#include <string.h>

static const char *TAG = "blehid";

#define NO_CONN 0xFFFFu
#define RING_LEN 16u

typedef struct { uint8_t kind, len; uint8_t d[GLUE_HID_MAX_DATA]; } ring_item_t;

static uint8_t s_profile;
static volatile uint16_t s_conn = NO_CONN;
static volatile uint8_t s_sub_mask;            /* bit report_id: the host enabled notifications of that input report */
static volatile bool s_link_ok;                /* refreshed by ble_hid_flush, outside the bridge lock */
static ring_item_t s_ring[RING_LEN];
static uint8_t s_head, s_count;
static portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
static uint32_t s_dropped;

static glue_hogp_report_t s_layout[GLUE_HOGP_MAX_REPORTS];
static size_t s_layout_n;
static uint16_t s_val_handle[GLUE_HOGP_MAX_REPORTS];
static uint8_t s_ref[GLUE_HOGP_MAX_REPORTS][2];          /* Report Reference descriptor value: report id, type */
static uint8_t s_map[GLUE_HID_DESC_MAX];
static size_t s_map_len;
static uint8_t s_protocol_mode = 1;                      /* report protocol */

static const ble_uuid16_t U_HID      = BLE_UUID16_INIT(0x1812);
static const ble_uuid16_t U_PROTO    = BLE_UUID16_INIT(0x2A4E);
static const ble_uuid16_t U_REPORT   = BLE_UUID16_INIT(0x2A4D);
static const ble_uuid16_t U_MAP      = BLE_UUID16_INIT(0x2A4B);
static const ble_uuid16_t U_INFO     = BLE_UUID16_INIT(0x2A4A);
static const ble_uuid16_t U_CTRL     = BLE_UUID16_INIT(0x2A4C);
static const ble_uuid16_t U_REPREF   = BLE_UUID16_INIT(0x2908);
static const ble_uuid16_t U_DIS      = BLE_UUID16_INIT(0x180A);
static const ble_uuid16_t U_PNP      = BLE_UUID16_INIT(0x2A50);
static const ble_uuid16_t U_MANUF    = BLE_UUID16_INIT(0x2A29);
static const ble_uuid16_t U_BAS      = BLE_UUID16_INIT(0x180F);
static const ble_uuid16_t U_BATT     = BLE_UUID16_INIT(0x2A19);

/* what a characteristic's access callback should serve (the arg of the definition) */
enum { A_PROTO = 1, A_MAP, A_INFO, A_CTRL, A_REPORT_BASE = 16, A_PNP = 64, A_MANUF, A_BATT };

static int add(struct os_mbuf *om, const void *p, size_t n) { return os_mbuf_append(om, p, (uint16_t)n) == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES; }

static int hid_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    uintptr_t what = (uintptr_t)arg;
    (void)conn; (void)attr;
    if (what >= A_REPORT_BASE && what < A_REPORT_BASE + GLUE_HOGP_MAX_REPORTS) {
        const glue_hogp_report_t *r = &s_layout[what - A_REPORT_BASE];
        if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) {
            uint8_t zero[GLUE_HID_MAX_DATA] = {0};
            return add(ctxt->om, zero, r->len);
        }
        return 0;       /* the keyboard LED output report: accepted and ignored */
    }
    switch (what) {
    case A_PROTO:
        if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) return add(ctxt->om, &s_protocol_mode, 1);
        if (OS_MBUF_PKTLEN(ctxt->om) == 1) { uint8_t v; if (os_mbuf_copydata(ctxt->om, 0, 1, &v) == 0 && v <= 1) s_protocol_mode = v; }
        return 0;       /* the report map is the same in both modes: there is no separate boot keyboard */
    case A_MAP:  return add(ctxt->om, s_map, s_map_len);
    case A_INFO: { static const uint8_t info[4] = { 0x11, 0x01, 0x00, 0x02 }; return add(ctxt->om, info, sizeof info); }   /* HID 1.11, no country, normally connectable */
    case A_CTRL: return 0;       /* suspend / exit suspend: nothing to do, the bridge never sleeps its radio */
    case A_PNP: { static const uint8_t pnp[7] = { 0x02, 0x3A, 0x30, 0x09, 0x40, 0x00, 0x02 }; return add(ctxt->om, pnp, sizeof pnp); }   /* USB-IF source, VID 0x303A, PID 0x4009, v2.0 */
    case A_MANUF: return add(ctxt->om, "Updraft", 7);
    case A_BATT: { static const uint8_t full = 100; return add(ctxt->om, &full, 1); }   /* powered by the phone or a cable: reported as full */
    default: return BLE_ATT_ERR_UNLIKELY;
    }
}

static int ref_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    (void)conn; (void)attr;
    if (ctxt->op != BLE_GATT_ACCESS_OP_READ_DSC) return BLE_ATT_ERR_UNLIKELY;
    return add(ctxt->om, arg, 2);
}

#define ENC_R (BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_READ_ENC)

static struct ble_gatt_dsc_def s_dscs[GLUE_HOGP_MAX_REPORTS][2];
static struct ble_gatt_chr_def s_hid_chrs[GLUE_HOGP_MAX_REPORTS + 5];
static struct ble_gatt_chr_def s_dis_chrs[3];
static struct ble_gatt_chr_def s_bas_chrs[2];
static struct ble_gatt_svc_def s_svcs[4];

esp_err_t ble_hid_register(uint8_t profile)
{
    size_t i, n = 0;
    s_profile = profile;
    s_layout_n = glue_hogp_layout(profile, s_layout);
    s_map_len = glue_hid_report_map(profile, s_map, sizeof s_map);
    if (s_layout_n == 0 || s_map_len == 0) return ESP_ERR_INVALID_ARG;

    s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_PROTO.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_PROTO,
        .flags = ENC_R | BLE_GATT_CHR_F_WRITE_NO_RSP | BLE_GATT_CHR_F_WRITE_ENC, .min_key_size = 16 };
    for (i = 0; i < s_layout_n; i++) {
        s_ref[i][0] = s_layout[i].report_id;
        s_ref[i][1] = s_layout[i].type;
        s_dscs[i][0] = (struct ble_gatt_dsc_def){ .uuid = &U_REPREF.u, .att_flags = BLE_ATT_F_READ | BLE_ATT_F_READ_ENC, .min_key_size = 16,
                                                  .access_cb = ref_access, .arg = s_ref[i] };
        memset(&s_dscs[i][1], 0, sizeof s_dscs[i][1]);
        if (s_layout[i].type == GLUE_HOGP_INPUT) {
            s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_REPORT.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)(A_REPORT_BASE + i),
                .descriptors = s_dscs[i], .flags = ENC_R | BLE_GATT_CHR_F_NOTIFY, .min_key_size = 16, .val_handle = &s_val_handle[i] };
        } else {
            s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_REPORT.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)(A_REPORT_BASE + i),
                .descriptors = s_dscs[i], .flags = ENC_R | BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP | BLE_GATT_CHR_F_WRITE_ENC, .min_key_size = 16 };
        }
    }
    s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_MAP.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_MAP, .flags = ENC_R, .min_key_size = 16 };
    s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_INFO.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_INFO, .flags = ENC_R, .min_key_size = 16 };
    s_hid_chrs[n++] = (struct ble_gatt_chr_def){ .uuid = &U_CTRL.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_CTRL,
        .flags = BLE_GATT_CHR_F_WRITE_NO_RSP | BLE_GATT_CHR_F_WRITE_ENC, .min_key_size = 16 };
    memset(&s_hid_chrs[n], 0, sizeof s_hid_chrs[n]);

    s_dis_chrs[0] = (struct ble_gatt_chr_def){ .uuid = &U_PNP.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_PNP, .flags = BLE_GATT_CHR_F_READ };
    s_dis_chrs[1] = (struct ble_gatt_chr_def){ .uuid = &U_MANUF.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_MANUF, .flags = BLE_GATT_CHR_F_READ };
    memset(&s_dis_chrs[2], 0, sizeof s_dis_chrs[2]);
    s_bas_chrs[0] = (struct ble_gatt_chr_def){ .uuid = &U_BATT.u, .access_cb = hid_access, .arg = (void *)(uintptr_t)A_BATT, .flags = BLE_GATT_CHR_F_READ };
    memset(&s_bas_chrs[1], 0, sizeof s_bas_chrs[1]);

    s_svcs[0] = (struct ble_gatt_svc_def){ .type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &U_HID.u, .characteristics = s_hid_chrs };
    s_svcs[1] = (struct ble_gatt_svc_def){ .type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &U_DIS.u, .characteristics = s_dis_chrs };
    s_svcs[2] = (struct ble_gatt_svc_def){ .type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &U_BAS.u, .characteristics = s_bas_chrs };
    memset(&s_svcs[3], 0, sizeof s_svcs[3]);
    if (ble_gatts_count_cfg(s_svcs) != 0 || ble_gatts_add_svcs(s_svcs) != 0) return ESP_FAIL;
    ESP_LOGI(TAG, "HID service: profile %d, %u reports, map %u bytes", (int)profile, (unsigned)s_layout_n, (unsigned)s_map_len);
    return ESP_OK;
}

/* ---- link events (NimBLE host task) ---- */
void ble_hid_on_connect(uint16_t conn)
{
    s_sub_mask = 0;
    s_link_ok = false;
    s_conn = conn;
}

void ble_hid_on_disconnect(void)
{
    s_conn = NO_CONN;
    s_sub_mask = 0;
    s_link_ok = false;
    portENTER_CRITICAL(&s_mux);
    s_head = 0; s_count = 0;            /* stale motion must never play after a reconnect; the host drops all keys with the link */
    portEXIT_CRITICAL(&s_mux);
}

void ble_hid_on_subscribe(uint16_t attr_handle, bool notify)
{
    size_t i;
    for (i = 0; i < s_layout_n; i++) {
        if (s_layout[i].type != GLUE_HOGP_INPUT || s_val_handle[i] != attr_handle) continue;
        if (notify) s_sub_mask = (uint8_t)(s_sub_mask | (1u << s_layout[i].report_id));
        else s_sub_mask = (uint8_t)(s_sub_mask & ~(1u << s_layout[i].report_id));
    }
}

/* ---- output path ---- */
bool ble_hid_ready(void)
{
    bool room;
    if (!glue_hogp_ready(s_profile, s_sub_mask, s_link_ok)) return false;
    portENTER_CRITICAL(&s_mux);
    room = s_count < RING_LEN;
    portEXIT_CRITICAL(&s_mux);
    return room;
}

bool ble_hid_send(const proto_report_t *r)
{
    uint8_t rid = 0, body[GLUE_HID_MAX_DATA];
    size_t n = glue_hid_encode(r, &rid, body);
    bool ok = false;
    if (n == 0) return false;
    portENTER_CRITICAL(&s_mux);
    if (s_count < RING_LEN) {
        ring_item_t *it = &s_ring[(s_head + s_count) % RING_LEN];
        it->kind = r->kind; it->len = (uint8_t)n;
        memcpy(it->d, body, n);
        s_count++;
        ok = true;
    }
    portEXIT_CRITICAL(&s_mux);
    return ok;
}

static int notify_report(uint16_t conn, uint8_t kind, const uint8_t *d, uint8_t len)
{
    size_t i;
    struct os_mbuf *om;
    for (i = 0; i < s_layout_n; i++) {
        if (s_layout[i].type == GLUE_HOGP_INPUT && s_layout[i].kind == kind) break;
    }
    if (i == s_layout_n) return BLE_HS_EINVAL;
    om = ble_hs_mbuf_from_flat(d, len);
    if (!om) return BLE_HS_ENOMEM;
    return ble_gatts_notify_custom(conn, s_val_handle[i], om);     /* consumes om */
}

void ble_hid_flush(void)
{
    uint16_t conn = s_conn;
    if (conn == NO_CONN) { s_link_ok = false; return; }
    s_link_ok = ble_cmd_link_ok(conn);
    if (!s_link_ok) return;
    for (;;) {
        ring_item_t it;
        int rc;
        bool have;
        portENTER_CRITICAL(&s_mux);
        have = s_count > 0;
        if (have) it = s_ring[s_head];
        portEXIT_CRITICAL(&s_mux);
        if (!have) break;
        rc = notify_report(conn, it.kind, it.d, it.len);
        if (rc == BLE_HS_ENOMEM || rc == BLE_HS_EBUSY) break;       /* out of buffers: keep it and try again on the next pass */
        portENTER_CRITICAL(&s_mux);
        if (s_count > 0) { s_head = (uint8_t)((s_head + 1u) % RING_LEN); s_count--; }
        portEXIT_CRITICAL(&s_mux);
        if (rc != 0) { s_dropped++; if (rc == BLE_HS_ENOTCONN) break; }
    }
}

void ble_hid_failsafe(void)
{
    proto_report_t neutral[3];
    uint16_t conn = s_conn;
    size_t i, n;
    portENTER_CRITICAL(&s_mux);
    s_head = 0; s_count = 0;                                       /* whatever was queued is stale */
    portEXIT_CRITICAL(&s_mux);
    if (conn == NO_CONN) return;
    n = glue_neutral_reports(s_profile, neutral);
    for (i = 0; i < n; i++) {
        uint8_t rid, body[GLUE_HID_MAX_DATA];
        size_t len = glue_hid_encode(&neutral[i], &rid, body);
        if (len) (void)notify_report(conn, neutral[i].kind, body, (uint8_t)len);   /* best effort; repeated every 100 ms while stalled */
    }
}
