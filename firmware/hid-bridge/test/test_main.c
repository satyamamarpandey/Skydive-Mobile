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
    return UNITY_END();
}
