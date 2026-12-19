/* Updraft HID bridge: board entry point and the bridge task.
 *
 * Wi-Fi is never initialised or linked. There is no over-the-air update path, no mass storage and no USB host.
 * Start-up order matters for safety: nothing is armed (proto starts IDLE), storage first (fail closed), then USB,
 * then the radio. */
#include "board_config.h"
#include "bridge.h"
#include "ble_cmd.h"
#include "glue.h"
#include "safety.h"
#include "secret_nvs.h"
#include "usb_hid.h"

#include "esp_app_desc.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include <string.h>

static const char *TAG = "bridge";

static proto_t   s_proto;
static glue_t    s_glue;
static glue_btn_t s_btn;
static SemaphoreHandle_t s_lock;
static TaskHandle_t s_task;

/* Work the glue asks for while the lock is held; done by the bridge task after it unlocks (see bridge.h). */
#define NOTE_MAX 8
#define NOTE_LEN 24
static struct { uint8_t d[NOTE_LEN]; uint8_t n; } s_notes[NOTE_MAX];
static uint8_t s_note_count;
static bool s_want_disconnect, s_want_bond_erase;

uint32_t bridge_now_ms(void) { return (uint32_t)(esp_timer_get_time() / 1000); }
void bridge_poke(void) { if (s_task) xTaskNotifyGive(s_task); }
static void lock(void)   { xSemaphoreTake(s_lock, portMAX_DELAY); }
static void unlock(void) { xSemaphoreGive(s_lock); }

/* ---- glue operations (all called with the lock held) ---- */
static bool op_rng(void *c, uint8_t *b, size_t n) { (void)c; esp_fill_random(b, n); return true; }   /* true RNG: the radio is on */
static void op_notify(void *c, const uint8_t *d, size_t n)
{
    (void)c;
    if (n > NOTE_LEN) return;
    if (s_note_count == NOTE_MAX) { memmove(&s_notes[0], &s_notes[1], sizeof s_notes[0] * (NOTE_MAX - 1)); s_note_count--; }
    memcpy(s_notes[s_note_count].d, d, n);
    s_notes[s_note_count].n = (uint8_t)n;
    s_note_count++;
}
static void op_disconnect(void *c) { (void)c; s_want_disconnect = true; }
static bool op_store(void *c, const uint8_t *s) { (void)c; return secret_nvs_store(s); }
static void op_erase(void *c) { (void)c; secret_nvs_erase(); s_want_bond_erase = true; }
static bool op_hid_ready(void *c) { (void)c; return usb_hid_ready(); }
static bool op_hid_send(void *c, const proto_report_t *r) { (void)c; return usb_hid_send(r); }

/* ---- calls from the BLE host task ---- */
proto_err_t bridge_rx(const uint8_t *frame, size_t len)
{
    proto_err_t e;
    lock();
    e = proto_rx(&s_proto, bridge_now_ms(), frame, len);
    unlock();
    bridge_poke();
    return e;
}

void bridge_link_changed(bool up)
{
    lock();
    if (up) proto_link_up(&s_proto, bridge_now_ms()); else proto_link_down(&s_proto, bridge_now_ms());
    unlock();
    bridge_poke();
}

void bridge_notifications_enabled(void)
{
    lock();
    (void)glue_issue_nonce(&s_glue);
    unlock();
    bridge_poke();
}

bool bridge_pairing_window(void)
{
    bool w;
    lock();
    w = proto_state(&s_proto) == PROTO_ST_PAIRING;
    unlock();
    return w;
}

void bridge_info(uint8_t out[PROTO_INFO_LEN])
{
    const esp_app_desc_t *app = esp_app_get_description();
    const uint8_t fw[3] = { BRIDGE_FW_MAJOR, BRIDGE_FW_MINOR, BRIDGE_FW_PATCH };
    lock();
    (void)proto_info_encode(&s_proto, fw, app->app_elf_sha256, out);   /* first 8 bytes of the ELF SHA-256 = build hash */
    unlock();
}

/* ---- the bridge task ---- */
static void flush_deferred(void)
{
    uint8_t n, i;
    typeof(s_notes) local;
    bool disc, erase;
    lock();
    n = s_note_count; memcpy(local, s_notes, sizeof local); s_note_count = 0;
    disc = s_want_disconnect; s_want_disconnect = false;
    erase = s_want_bond_erase; s_want_bond_erase = false;
    unlock();
    for (i = 0; i < n; i++) ble_cmd_notify(local[i].d, local[i].n);
    if (disc) ble_cmd_disconnect();
    if (erase) ble_cmd_erase_bonds();
}

static void bridge_task(void *arg)
{
    (void)arg;
    safety_watchdog_add_current_task();
    for (;;) {
        uint32_t now;
        proto_btn_t ev;
        bool down;
        (void)ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(BRIDGE_LOOP_MS));   /* woken at once by the button ISR or a command */
        safety_watchdog_feed();
        safety_loop_alive();
        down = safety_button_down();
        lock();
        now = bridge_now_ms();
        if (glue_btn_feed(&s_btn, down, proto_state(&s_proto) == PROTO_ST_STOPPED, now, &ev)) proto_button(&s_proto, now, ev);
        (void)glue_pump_reports(&s_glue, now, 4);        /* stop's neutral reports go out in this same pass */
        (void)glue_pump_events(&s_glue, now);
        safety_led_set(glue_led_render(&s_glue.led, proto_led(&s_proto), now));
        unlock();
        flush_deferred();
        if (s_glue.store_failures) { ESP_LOGE(TAG, "could not store the pairing secret"); s_glue.store_failures = 0; }
    }
}

static void failsafe_release(void) { usb_hid_send_neutral_all(); }

void app_main(void)
{
    glue_ops_t ops = {
        .ctx = NULL, .rng = op_rng, .notify = op_notify, .disconnect = op_disconnect, .secret_store = op_store,
        .secret_erase = op_erase, .hid_ready = op_hid_ready, .hid_send = op_hid_send,
    };
    uint8_t secret[PROTO_SECRET_LEN];
    proto_profile_t profile = (proto_profile_t)BRIDGE_PROFILE;

    s_lock = xSemaphoreCreateMutex();
    proto_init(&s_proto, profile, BRIDGE_ALLOW_SHIFT != 0);      /* state IDLE: a reset or power cycle never starts armed */
    glue_init(&s_glue, &s_proto, &ops);

    if (safety_init(NULL) != ESP_OK) ESP_LOGE(TAG, "button setup failed");
    if (secret_nvs_init() != ESP_OK) safety_fault_blink();       /* fail closed: no radio without safe storage */
    if (secret_nvs_load(secret)) { proto_load_secret(&s_proto, secret); memset(secret, 0, sizeof secret); }
    glue_btn_init(&s_btn, safety_button_down());

    if (usb_hid_init(profile) != ESP_OK) { ESP_LOGE(TAG, "USB init failed"); safety_fault_blink(); }
    if (ble_cmd_init() != ESP_OK) { ESP_LOGE(TAG, "BLE init failed"); safety_fault_blink(); }

    if (xTaskCreate(bridge_task, "bridge", 6144, NULL, configMAX_PRIORITIES - 4, &s_task) != pdPASS) safety_fault_blink();
    safety_set_task(s_task);
    safety_start_heartbeat_timer(failsafe_release);
    ESP_LOGI(TAG, "up: profile %d, paired %s, nvs %s", (int)profile, proto_secret(&s_proto) ? "yes" : "no",
             secret_nvs_encrypted() ? "encrypted" : "plain (dev)");
}
