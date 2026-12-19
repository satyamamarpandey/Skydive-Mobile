idf_component_register(
    SRCS "main.c" "usb_hid.c" "ble_cmd.c" "ble_hid.c" "safety.c" "secret_nvs.c"
    INCLUDE_DIRS "."
    REQUIRES esp_timer esp_driver_gpio esp_driver_rmt nvs_flash bt esp_app_format esp_hw_support
    PRIV_REQUIRES esp_system
)
