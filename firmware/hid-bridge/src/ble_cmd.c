/* NimBLE GATT server for the command service (shared/spec/hid-bridge-protocol.md section 1).
 *
 * Link security: LE Secure Connections only (legacy pairing is compiled out in sdkconfig.defaults), bonding,
 * "just works" association (the board has no display), 16-byte keys. `command` and `info` carry the encrypted
 * permission flags; the access callbacks additionally refuse anything on a link that is not encrypted with a full
 * size key. The AUTHEN (MITM) permission flag is deliberately not used: with just-works pairing the key is by
 * definition not authenticated, so that flag would lock out every client. The per-frame MAC is what authenticates
 * the app (protocol section 9).
 *
 * New pairings at link level are possible only while the board is in PAIRING (button held 5 s).
 *
 * BLE HID profiles (3 to 5): the same single connection also carries the HID service (ble_hid.c). The iPhone's system
 * is the HID host, the Updraft app is the command client, both over one encrypted, bonded link, so one bond slot and
 * one pairing window serve both. */
#include "ble_cmd.h"
#include "ble_hid.h"
#include "board_config.h"
#include "bridge.h"
#include "glue.h"
#include "proto_uuids.h"
#include "esp_log.h"
#include "host/ble_hs.h"
#include "host/ble_store.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include <string.h>

void ble_store_config_init(void);      /* NimBLE's persistent store (NVS), part of the stack */

static const char *TAG = "ble";

static const ble_uuid128_t UUID_SERVICE = { .u = { .type = BLE_UUID_TYPE_128 }, .value = PROTO_UUID_SERVICE_LE };
static const ble_uuid128_t UUID_COMMAND = { .u = { .type = BLE_UUID_TYPE_128 }, .value = PROTO_UUID_COMMAND_LE };
static const ble_uuid128_t UUID_EVENT   = { .u = { .type = BLE_UUID_TYPE_128 }, .value = PROTO_UUID_EVENT_LE };
static const ble_uuid128_t UUID_INFO    = { .u = { .type = BLE_UUID_TYPE_128 }, .value = PROTO_UUID_INFO_LE };

#define NO_CONN 0xFFFFu
static uint16_t s_conn = NO_CONN;
static uint16_t s_event_handle;
static volatile bool s_subscribed;
static uint8_t s_own_addr_type;
static uint8_t s_profile;
static volatile bool s_reject_peer;   /* this link paired outside the pairing window: its bond is deleted when it drops */
static bool s_hid;                 /* a BLE HID profile: advertise and serve the HID service as well */

static void advertise(void);

/* A link we are willing to talk over: encrypted, 128-bit key, bonded. */
static bool link_ok(const struct ble_gap_conn_desc *d)
{
    return d->sec_state.encrypted && d->sec_state.key_size >= 16 && d->sec_state.bonded;
}

bool ble_cmd_link_ok(uint16_t conn)
{
    struct ble_gap_conn_desc d;
    return ble_gap_conn_find(conn, &d) == 0 && link_ok(&d);
}

static int cmd_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    struct ble_gap_conn_desc d;
    uint8_t frame[PROTO_MAX_FRAME + 1];
    uint16_t have = 0;
    proto_err_t e;
    (void)attr; (void)arg;
    if (ctxt->op != BLE_GATT_ACCESS_OP_WRITE_CHR) return BLE_ATT_ERR_UNLIKELY;
    if (ble_gap_conn_find(conn, &d) != 0) return BLE_ATT_ERR_UNLIKELY;
    if (!link_ok(&d)) return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
    /* A write longer than a frame can be is cut at 181 bytes, which the core counts as E_LEN without us buffering more. */
    if (ble_hs_mbuf_to_flat(ctxt->om, frame, sizeof frame, &have) != 0) return BLE_ATT_ERR_UNLIKELY;
    e = bridge_rx(frame, have);
    return glue_att_code(e);
}

static int info_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    struct ble_gap_conn_desc d;
    uint8_t info[PROTO_INFO_LEN];
    (void)attr; (void)arg;
    if (ctxt->op != BLE_GATT_ACCESS_OP_READ_CHR) return BLE_ATT_ERR_UNLIKELY;
    if (ble_gap_conn_find(conn, &d) != 0) return BLE_ATT_ERR_UNLIKELY;
    if (!link_ok(&d)) return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
    bridge_info(info);
    return os_mbuf_append(ctxt->om, info, sizeof info) == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
}

static int event_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    (void)conn; (void)attr; (void)ctxt; (void)arg;
    return BLE_ATT_ERR_READ_NOT_PERMITTED;     /* notify only */
}

static const struct ble_gatt_svc_def GATT_SVCS[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &UUID_SERVICE.u,
        .characteristics = (struct ble_gatt_chr_def[]) {
            {
                .uuid = &UUID_COMMAND.u,
                .access_cb = cmd_access,
                .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC,
                .min_key_size = 16,
            },
            {
                .uuid = &UUID_EVENT.u,
                .access_cb = event_access,
                .val_handle = &s_event_handle,
                .flags = BLE_GATT_CHR_F_NOTIFY,
                .min_key_size = 16,
            },
            {
                .uuid = &UUID_INFO.u,
                .access_cb = info_access,
                .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_READ_ENC,
                .min_key_size = 16,
            },
            { 0 },
        },
    },
    { 0 },
};

static bool peer_has_bond(const struct ble_gap_conn_desc *d)
{
    struct ble_store_key_sec key;
    struct ble_store_value_sec val;
    memset(&key, 0, sizeof key);
    key.peer_addr = d->peer_id_addr;
    return ble_store_read_peer_sec(&key, &val) == 0;
}

static int gap_event(struct ble_gap_event *ev, void *arg)
{
    struct ble_gap_conn_desc d;
    (void)arg;
    switch (ev->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (ev->connect.status == 0) {
            s_conn = ev->connect.conn_handle;
            s_subscribed = false;
            s_reject_peer = false;
            if (s_hid) {
                /* HID wants a short interval: ask for 15 to 30 ms (what iOS grants an accessory), no slave latency. */
                struct ble_gap_upd_params up = { .itvl_min = BRIDGE_BLE_ITVL_MIN, .itvl_max = BRIDGE_BLE_ITVL_MAX, .latency = 0,
                                                 .supervision_timeout = 200, .min_ce_len = 0, .max_ce_len = 0 };
                ble_hid_on_connect(ev->connect.conn_handle);
                (void)ble_gap_update_params(ev->connect.conn_handle, &up);
            }
            bridge_link_changed(true);
        } else {
            advertise();
        }
        break;

    case BLE_GAP_EVENT_DISCONNECT:
        if (s_reject_peer) {
            /* NimBLE writes the keys of a completed pairing to its store after the ENC_CHANGE callback returns, so the
             * stranger refused there would otherwise keep a bond and be let in as "bonded" on its next connection. By
             * now the store entry exists (if there was room) and the descriptor carries the peer's identity address. */
            s_reject_peer = false;
            (void)ble_store_util_delete_peer(&ev->disconnect.conn.peer_id_addr);
        }
        s_conn = NO_CONN;
        s_subscribed = false;
        if (s_hid) ble_hid_on_disconnect();
        bridge_link_changed(false);
        advertise();
        break;

    case BLE_GAP_EVENT_ENC_CHANGE:
        if (ble_gap_conn_find(ev->enc_change.conn_handle, &d) != 0) break;
        if (ev->enc_change.status != 0 || d.sec_state.key_size < 16) {
            ble_gap_terminate(ev->enc_change.conn_handle, BLE_ERR_REM_USER_CONN_TERM);
        } else if (!bridge_pairing_window() && !peer_has_bond(&d)) {
            /* a stranger completed link pairing outside the pairing window: not accepted, and its bond is not kept */
            s_reject_peer = true;
            ble_gap_terminate(ev->enc_change.conn_handle, BLE_ERR_REM_USER_CONN_TERM);
        }
        break;

    case BLE_GAP_EVENT_REPEAT_PAIRING:
        if (bridge_pairing_window() && ble_gap_conn_find(ev->repeat_pairing.conn_handle, &d) == 0) {
            (void)ble_store_util_delete_peer(&d.peer_id_addr);   /* the button opened the window: a new pairing replaces the old */
            return BLE_GAP_REPEAT_PAIRING_RETRY;
        }
        return BLE_GAP_REPEAT_PAIRING_IGNORE;

    case BLE_GAP_EVENT_SUBSCRIBE:
        if (ev->subscribe.attr_handle == s_event_handle) {
            bool on = ev->subscribe.cur_notify && ble_gap_conn_find(ev->subscribe.conn_handle, &d) == 0 && link_ok(&d);
            s_subscribed = on;
            if (on) bridge_notifications_enabled();     /* a nonce sent before this point would have been lost */
        } else if (s_hid) {
            ble_hid_on_subscribe(ev->subscribe.attr_handle, ev->subscribe.cur_notify != 0);
        }
        break;

    case BLE_GAP_EVENT_ADV_COMPLETE:
        advertise();
        break;

    default:
        break;
    }
    return 0;
}

static void advertise(void)
{
    struct ble_hs_adv_fields f, rsp;
    struct ble_gap_adv_params p;
    const char *name = glue_ble_name(s_profile);
    static const ble_uuid16_t HID16[1] = { BLE_UUID16_INIT(0x1812) };
    int rc;
    memset(&f, 0, sizeof f);
    f.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    f.uuids128 = (ble_uuid128_t *)&UUID_SERVICE;
    f.num_uuids128 = 1;
    f.uuids128_is_complete = 1;
    if (s_hid) {                       /* what iOS looks for in Settings > Bluetooth: the HID service and an appearance (29 of 31 bytes) */
        f.uuids16 = HID16; f.num_uuids16 = 1; f.uuids16_is_complete = 1;
        f.appearance = glue_ble_appearance(s_profile); f.appearance_is_present = 1;
    }
    rc = ble_gap_adv_set_fields(&f);
    if (rc != 0) { ESP_LOGE(TAG, "adv fields: %d", rc); return; }
    memset(&rsp, 0, sizeof rsp);
    rsp.name = (const uint8_t *)name;
    rsp.name_len = (uint8_t)strlen(name);
    rsp.name_is_complete = 1;
    (void)ble_gap_adv_rsp_set_fields(&rsp);
    memset(&p, 0, sizeof p);
    p.conn_mode = BLE_GAP_CONN_MODE_UND;
    p.disc_mode = BLE_GAP_DISC_MODE_GEN;
    rc = ble_gap_adv_start(s_own_addr_type, NULL, BLE_HS_FOREVER, &p, gap_event, NULL);
    if (rc != 0 && rc != BLE_HS_EALREADY) ESP_LOGE(TAG, "adv start: %d", rc);
}

static void on_sync(void)
{
    if (ble_hs_util_ensure_addr(0) != 0 || ble_hs_id_infer_auto(0, &s_own_addr_type) != 0) {
        ESP_LOGE(TAG, "no usable address");
        return;
    }
    advertise();
}

static void on_reset(int reason) { ESP_LOGW(TAG, "host reset, reason %d", reason); }

/* A full store means a second bond. Outside the pairing window that is refused, never evicted. Inside the window
 * (opened by the button, which already erased the old bond) the newest pairing replaces whatever bonded earlier in
 * the same window: otherwise a stranger who bonds first would silently keep the only slot, and the owner's phone,
 * paired a moment later, would have no bond on the board to reconnect with. */
static int store_status(struct ble_store_status_event *ev, void *arg)
{
    if (ev->event_code == BLE_STORE_EVENT_OVERFLOW) {
        return bridge_pairing_window() ? ble_store_util_status_rr(ev, arg) : BLE_HS_EUNKNOWN;
    }
    return 0;
}

static void host_task(void *param)
{
    (void)param;
    nimble_port_run();
    nimble_port_freertos_deinit();
}

esp_err_t ble_cmd_init(uint8_t profile)
{
    int rc;
    s_profile = profile;
    s_hid = glue_profile_transport(profile) == GLUE_XPORT_BLE;
    rc = nimble_port_init();
    if (rc != ESP_OK) return (esp_err_t)rc;
    ble_hs_cfg.reset_cb = on_reset;
    ble_hs_cfg.sync_cb = on_sync;
    ble_hs_cfg.store_status_cb = store_status;
    ble_hs_cfg.sm_io_cap = BLE_HS_IO_NO_INPUT_OUTPUT;     /* just works; the app MAC and the check value do the authenticating */
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_mitm = 0;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    rc = ble_gatts_count_cfg(GATT_SVCS);
    if (rc == 0) rc = ble_gatts_add_svcs(GATT_SVCS);
    if (rc != 0) return ESP_FAIL;
    if (s_hid) {
        if (ble_hid_register(profile) != ESP_OK) return ESP_FAIL;
        (void)ble_svc_gap_device_appearance_set(glue_ble_appearance(profile));
    }
    (void)ble_svc_gap_device_name_set(glue_ble_name(profile));
    ble_store_config_init();
    nimble_port_freertos_init(host_task);
    return ESP_OK;
}

void ble_cmd_notify(const uint8_t *data, size_t len)
{
    struct ble_gap_conn_desc d;
    struct os_mbuf *om;
    uint16_t conn = s_conn;
    if (conn == NO_CONN || !s_subscribed) return;
    if (ble_gap_conn_find(conn, &d) != 0 || !link_ok(&d)) return;
    om = ble_hs_mbuf_from_flat(data, (uint16_t)len);
    if (om) (void)ble_gatts_notify_custom(conn, s_event_handle, om);
}

void ble_cmd_disconnect(void)
{
    uint16_t conn = s_conn;
    if (conn != NO_CONN) (void)ble_gap_terminate(conn, BLE_ERR_REM_USER_CONN_TERM);
}

void ble_cmd_erase_bonds(void)
{
    (void)ble_store_clear();
}
