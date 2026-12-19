/* Stop-button interrupt, LED driver, task watchdog and the independent heartbeat timer. */
#include "safety.h"
#include "board_config.h"
#include "driver/gpio.h"
#include "driver/rmt_tx.h"
#include "esp_attr.h"
#include "esp_log.h"
#include "esp_task_wdt.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static const char *TAG = "safety";

/* ---------------- stop button ---------------- */
static TaskHandle_t s_task;
static volatile bool s_edge_seen;

static void IRAM_ATTR button_isr(void *arg)
{
    BaseType_t woken = pdFALSE;
    (void)arg;
    if (gpio_get_level((gpio_num_t)BRIDGE_PIN_BUTTON) == 0) s_edge_seen = true;   /* down edge: remember it even if it bounces back */
    if (s_task) vTaskNotifyGiveFromISR(s_task, &woken);
    if (woken) portYIELD_FROM_ISR();
}

bool safety_button_down(void)
{
    bool edge = s_edge_seen;
    s_edge_seen = false;
    return edge || gpio_get_level((gpio_num_t)BRIDGE_PIN_BUTTON) == 0;
}

void safety_set_task(void *bridge_task) { s_task = (TaskHandle_t)bridge_task; }

/* ---------------- LED ---------------- */
#if BRIDGE_LED_WS2812
static rmt_channel_handle_t s_chan;
static rmt_encoder_handle_t s_enc;
static glue_rgb_t s_last = {1, 1, 1};     /* impossible first value so the first call always writes */

static esp_err_t led_init(void)
{
    rmt_tx_channel_config_t tx = {
        .clk_src = RMT_CLK_SRC_DEFAULT,
        .gpio_num = (gpio_num_t)BRIDGE_PIN_LED,
        .mem_block_symbols = 64,
        .resolution_hz = 10 * 1000 * 1000,           /* 0.1 us per tick */
        .trans_queue_depth = 2,
    };
    rmt_bytes_encoder_config_t enc = {
        .bit0 = { .level0 = 1, .duration0 = 3, .level1 = 0, .duration1 = 9 },   /* 0.3 us high, 0.9 us low */
        .bit1 = { .level0 = 1, .duration0 = 9, .level1 = 0, .duration1 = 3 },
        .flags.msb_first = 1,
    };
    esp_err_t e = rmt_new_tx_channel(&tx, &s_chan);
    if (e != ESP_OK) return e;
    e = rmt_new_bytes_encoder(&enc, &s_enc);
    if (e != ESP_OK) return e;
    return rmt_enable(s_chan);
}

void safety_led_set(glue_rgb_t c)
{
    uint8_t grb[3];
    rmt_transmit_config_t cfg = { .loop_count = 0 };
    if (!s_chan || (c.r == s_last.r && c.g == s_last.g && c.b == s_last.b)) return;
    s_last = c;
    grb[0] = (uint8_t)(((unsigned)c.g * BRIDGE_LED_BRIGHTNESS) / 255u);
    grb[1] = (uint8_t)(((unsigned)c.r * BRIDGE_LED_BRIGHTNESS) / 255u);
    grb[2] = (uint8_t)(((unsigned)c.b * BRIDGE_LED_BRIGHTNESS) / 255u);
    if (rmt_transmit(s_chan, s_enc, grb, sizeof grb, &cfg) == ESP_OK) (void)rmt_tx_wait_all_done(s_chan, 5);
}
#else
static glue_rgb_t s_last = {1, 1, 1};
static esp_err_t led_init(void)
{
    gpio_config_t io = { .pin_bit_mask = 1ULL << BRIDGE_PIN_LED, .mode = GPIO_MODE_OUTPUT };
    return gpio_config(&io);
}
void safety_led_set(glue_rgb_t c)
{
    if (c.r == s_last.r && c.g == s_last.g && c.b == s_last.b) return;
    s_last = c;
    gpio_set_level((gpio_num_t)BRIDGE_PIN_LED, (c.r | c.g | c.b) ? 1 : 0);
}
#endif

void safety_fault_blink(void)
{
    glue_rgb_t red = {255, 0, 0}, off = {0, 0, 0};
    for (;;) {
        safety_led_set(red); vTaskDelay(pdMS_TO_TICKS(120));
        safety_led_set(off); vTaskDelay(pdMS_TO_TICKS(120));
    }
}

esp_err_t safety_init(void *bridge_task_to_wake)
{
    gpio_config_t io = {
        .pin_bit_mask = 1ULL << BRIDGE_PIN_BUTTON,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .intr_type = GPIO_INTR_ANYEDGE,
    };
    esp_err_t e;
    s_task = (TaskHandle_t)bridge_task_to_wake;
    e = led_init();
    if (e != ESP_OK) ESP_LOGW(TAG, "LED init failed: %s (continuing without LED)", esp_err_to_name(e));
    e = gpio_config(&io);
    if (e != ESP_OK) return e;
    e = gpio_install_isr_service(ESP_INTR_FLAG_IRAM);
    if (e != ESP_OK && e != ESP_ERR_INVALID_STATE) return e;
    return gpio_isr_handler_add((gpio_num_t)BRIDGE_PIN_BUTTON, button_isr, NULL);
}

/* ---------------- watchdog and heartbeat timer ---------------- */
void safety_watchdog_add_current_task(void) { (void)esp_task_wdt_add(NULL); }
void safety_watchdog_feed(void)             { (void)esp_task_wdt_reset(); }

static volatile uint32_t s_loop_counter;
static uint32_t s_seen_counter;
static uint32_t s_silent_ms;
static void (*s_failsafe)(void);

void safety_loop_alive(void) { s_loop_counter++; }

/* Runs from the esp_timer task, independent of the bridge task. If the bridge task stops making progress for
 * BRIDGE_STALL_MS it releases everything over USB directly; the task watchdog reboots the board shortly after. */
static void heartbeat_cb(void *arg)
{
    uint32_t c = s_loop_counter;
    (void)arg;
    if (c != s_seen_counter) { s_seen_counter = c; s_silent_ms = 0; return; }
    s_silent_ms += BRIDGE_HEARTBEAT_TIMER_MS;
    if (s_silent_ms >= BRIDGE_STALL_MS && s_failsafe) s_failsafe();
}

void safety_start_heartbeat_timer(void (*failsafe)(void))
{
    static esp_timer_handle_t t;
    const esp_timer_create_args_t args = { .callback = heartbeat_cb, .name = "heartbeat" };
    s_failsafe = failsafe;
    if (esp_timer_create(&args, &t) == ESP_OK) (void)esp_timer_start_periodic(t, BRIDGE_HEARTBEAT_TIMER_MS * 1000ULL);
}
