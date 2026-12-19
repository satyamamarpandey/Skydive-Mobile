/* Pairing secret in (encrypted) NVS. One slot, one blob. The blob format and its checks are host-tested
 * (lib/proto/glue_misc.c); this file only moves it in and out of NVS. */
#include "secret_nvs.h"
#include "glue.h"
#include "esp_log.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "sdkconfig.h"
#include <string.h>

#if defined(BRIDGE_RELEASE) && !defined(CONFIG_NVS_ENCRYPTION)
#error "a release build must have encrypted NVS (sdkconfig.release.defaults)"
#endif

static const char *TAG = "secret";
#define NS  "updraft"
#define KEY "secret"
#define PKEY "profile"

bool secret_nvs_encrypted(void)
{
#ifdef CONFIG_NVS_ENCRYPTION
    return true;
#else
    return false;
#endif
}

esp_err_t secret_nvs_init(void)
{
    esp_err_t e = nvs_flash_init();
    if (e == ESP_ERR_NVS_NO_FREE_PAGES || e == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        /* A truncated or newer-format partition holds nothing we wrote. Erasing it means the board is unpaired,
         * which fails closed. It is never done for an encryption or key error: those are returned. */
        ESP_LOGW(TAG, "NVS partition unusable (%s): erasing, board will be unpaired", esp_err_to_name(e));
        e = nvs_flash_erase();
        if (e == ESP_OK) e = nvs_flash_init();
    }
    if (e != ESP_OK) ESP_LOGE(TAG, "NVS init failed: %s", esp_err_to_name(e));
    else if (!secret_nvs_encrypted()) ESP_LOGW(TAG, "NVS is NOT encrypted in this build (development build)");
    return e;
}

bool secret_nvs_load(uint8_t secret[PROTO_SECRET_LEN])
{
    nvs_handle_t h;
    uint8_t blob[GLUE_BLOB_LEN];
    size_t len = sizeof blob;
    bool ok = false;
    if (nvs_open(NS, NVS_READONLY, &h) != ESP_OK) return false;
    if (nvs_get_blob(h, KEY, blob, &len) == ESP_OK) ok = glue_secret_blob_decode(blob, len, secret);
    nvs_close(h);
    memset(blob, 0, sizeof blob);
    return ok;
}

bool secret_nvs_store(const uint8_t secret[PROTO_SECRET_LEN])
{
    nvs_handle_t h;
    uint8_t blob[GLUE_BLOB_LEN];
    bool ok = false;
    glue_secret_blob_encode(secret, blob);
    if (nvs_open(NS, NVS_READWRITE, &h) == ESP_OK) {
        ok = nvs_set_blob(h, KEY, blob, sizeof blob) == ESP_OK && nvs_commit(h) == ESP_OK;
        nvs_close(h);
    }
    memset(blob, 0, sizeof blob);
    return ok;
}

void secret_nvs_erase(void)
{
    nvs_handle_t h;
    if (nvs_open(NS, NVS_READWRITE, &h) == ESP_OK) {
        (void)nvs_erase_key(h, KEY);
        (void)nvs_commit(h);
        nvs_close(h);
    }
}

bool secret_nvs_profile_load(uint8_t *profile)
{
    nvs_handle_t h;
    uint8_t blob[GLUE_PBLOB_LEN];
    size_t len = sizeof blob;
    bool ok = false;
    if (nvs_open(NS, NVS_READONLY, &h) != ESP_OK) return false;
    if (nvs_get_blob(h, PKEY, blob, &len) == ESP_OK) ok = glue_profile_blob_decode(blob, len, profile);
    nvs_close(h);
    return ok;
}

bool secret_nvs_profile_store(uint8_t profile)
{
    nvs_handle_t h;
    uint8_t blob[GLUE_PBLOB_LEN];
    bool ok = false;
    glue_profile_blob_encode(profile, blob);
    if (nvs_open(NS, NVS_READWRITE, &h) == ESP_OK) {
        ok = nvs_set_blob(h, PKEY, blob, sizeof blob) == ESP_OK && nvs_commit(h) == ESP_OK;
        nvs_close(h);
    }
    return ok;
}
