# Updraft HID bridge firmware

Phase F1 (protocol and host-tested core) and F2 (board glue for the ESP32-S3: USB HID, BLE command service, button, LED, watchdog, encrypted secret storage). Hardware: `HARDWARE.md`. Flashing: `FLASHING.md`. Not yet run on a board.

```
make -C firmware/hid-bridge test          # build with -Werror, run all host tests (gcc or clang)
make -C firmware/hid-bridge test-asan     # the same under ASan + UBSan
make -C firmware/hid-bridge vectors-check # test vectors are in step with tools/vectors.py
python3 firmware/hid-bridge/tools/vectors.py   # regenerate the vectors after changing the protocol
```

* Normative protocol: `shared/spec/hid-bridge-protocol.md`; vectors: `shared/spec/hid-bridge-vectors.json`.
* `lib/proto/`: pure C99, no heap, no ESP headers. Vendored public-domain SHA-256 in `lib/proto/vendor/`.
* `test/`: Unity tests (vendored, MIT, `test/vendor/UNITY-LICENSE.txt`). `test/vectors_gen.h` is generated.
* `lib/proto/glue*.c`: board-independent glue logic (button gestures, LED patterns, event dispatch, HID descriptors, secret blob); host tested.
* `src/`: ESP-IDF code (see `src/README.md`). `sdkconfig*.defaults`: shared, release and dev configuration.
* `platformio.ini`: `native` (host build check), `esp32s3` (release: encrypted NVS, burns an eFuse key on first boot) and `esp32s3-dev`. Versions are pinned and were built (see `HARDWARE.md` section 6).

`test/test_security.c` holds the regressions of the security review (pairing code, stop button against `expect_confirm`, stale reports, bonds without a secret).

Test vectors come from an independent Python implementation (`hashlib`/`hmac`), so a bug that is common
to the C code and its own tests cannot hide.
