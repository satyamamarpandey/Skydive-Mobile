#ifndef SAFETY_H
#define SAFETY_H
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "glue.h"

/* Button: the ISR runs on the press-down edge and wakes the bridge task, which handles it at once. */
esp_err_t safety_init(void *bridge_task_to_wake);
void safety_set_task(void *bridge_task);
bool safety_button_down(void);              /* level, or an edge seen by the ISR since the last call */
void safety_led_set(glue_rgb_t c);
void safety_fault_blink(void);              /* never returns: storage or radio could not be started */

/* Task watchdog and the independent heartbeat timer. */
void safety_watchdog_add_current_task(void);
void safety_watchdog_feed(void);
void safety_loop_alive(void);               /* the bridge task calls this every pass */
void safety_start_heartbeat_timer(void (*failsafe)(void));
#endif
