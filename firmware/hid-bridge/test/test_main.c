#include "helpers.h"

void setUp(void) {}
void tearDown(void) {}

void run_crypto(void);
void run_codec(void);
void run_keymap(void);
void run_splitter(void);
void run_commands(void);
void run_session(void);
void run_state(void);
void run_latch(void);
void run_glue_btn(void);
void run_glue_led(void);
void run_glue_hid(void);
void run_glue_core(void);
void run_glue_profile(void);
void run_security(void);

int main(void)
{
    UNITY_BEGIN();
    run_crypto();
    run_codec();
    run_keymap();
    run_splitter();
    run_commands();
    run_session();
    run_state();
    run_latch();
    run_glue_btn();
    run_glue_led();
    run_glue_hid();
    run_glue_core();
    run_glue_profile();
    run_security();
    return UNITY_END();
}
