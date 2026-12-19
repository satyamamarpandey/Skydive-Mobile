# Updraft HID bridge firmware

Phase F1: the protocol and the host-tested core. No board code yet (that is F2).

```
make -C firmware/hid-bridge test          # build with -Werror, run all host tests (gcc or clang)
make -C firmware/hid-bridge test-asan     # the same under ASan + UBSan
make -C firmware/hid-bridge vectors-check # test vectors are in step with tools/vectors.py
python3 firmware/hid-bridge/tools/vectors.py   # regenerate the vectors after changing the protocol
```

* Normative protocol: `shared/spec/hid-bridge-protocol.md`; vectors: `shared/spec/hid-bridge-vectors.json`.
* `lib/proto/`: pure C99, no heap, no ESP headers. Vendored public-domain SHA-256 in `lib/proto/vendor/`.
* `test/`: Unity tests (vendored, MIT, `test/vendor/UNITY-LICENSE.txt`). `test/vectors_gen.h` is generated.
* `platformio.ini`: `native` (builds lib/proto on the host; tests run via make) and `esp32s3` (target, built from F2 on; versions to be pinned by the first real build).

Test vectors come from an independent Python implementation (`hashlib`/`hmac`), so a bug that is common
to the C code and its own tests cannot hide.
