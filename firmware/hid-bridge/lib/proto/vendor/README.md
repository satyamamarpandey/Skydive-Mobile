# Vendored: SHA-256 (public domain)

`sha256.c` and `sha256.h` are Brad Conte's `crypto-algorithms` SHA-256, copied
unmodified from <https://github.com/B-Con/crypto-algorithms> (branch `master`,
fetched 2026-12-19). The upstream README states: "This code is released into the
public domain free of any restrictions." There is no licence file; the notice is
reproduced here. The author asks for acknowledgement: thank you, Brad Conte.

Only SHA-256 comes from there. HMAC-SHA-256 (RFC 2104) is the 20-line standard
construction in `../proto_crypto.c`, verified against RFC 4231 test cases 1 to 7
by `test/test_crypto.c` and, independently, against Python's `hmac` module by
`tools/vectors.py`.

Upstream states the code is not side-channel hardened. That is acceptable here:
the only secret-dependent comparison (the MAC check) is constant time in our own
code, and the board is not exposed to local timing observers beyond Bluetooth.
