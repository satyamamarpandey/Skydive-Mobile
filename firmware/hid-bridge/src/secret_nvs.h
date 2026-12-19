#ifndef SECRET_NVS_H
#define SECRET_NVS_H
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "proto.h"

/* Initialise NVS (encrypted when CONFIG_NVS_ENCRYPTION is set, see HARDWARE.md). Fails closed: any error other
 * than a recoverable "no free pages" is returned and the caller must not start the radios. */
esp_err_t secret_nvs_init(void);
bool secret_nvs_load(uint8_t secret[PROTO_SECRET_LEN]);       /* false: unpaired, or the stored blob is bad */
bool secret_nvs_store(const uint8_t secret[PROTO_SECRET_LEN]);
void secret_nvs_erase(void);
bool secret_nvs_encrypted(void);
/* The output profile chosen at power-on (not a secret; it lives in the same namespace). */
bool secret_nvs_profile_load(uint8_t *profile);               /* false: never stored, or the stored blob is bad */
bool secret_nvs_profile_store(uint8_t profile);
#endif
