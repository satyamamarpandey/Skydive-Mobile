#!/usr/bin/env python3
"""Print the `info` build hash of a built image: the first 8 bytes of the ELF SHA-256 that the build stamps into the
ESP-IDF application descriptor (what the board reports in `info` bytes 6..13 and logs at boot in the development build).

    python3 tools/build_hash.py .pio/build/esp32s3/firmware.bin

Compare it with the Settings screen of the app, or with the board's boot log, to know which build is on a board.
"""
import struct, sys

MAGIC = 0xABCD5432
DESC_OFFSET = 32            # 24-byte image header + 8-byte first segment header
SHA_OFFSET = 4 + 4 + 8 + 32 + 32 + 16 + 16 + 32   # magic, secure_version, reserved, version, project, time, date, idf_ver


def build_hash(path):
    data = open(path, "rb").read(DESC_OFFSET + SHA_OFFSET + 32)
    if len(data) < DESC_OFFSET + SHA_OFFSET + 32 or struct.unpack_from("<I", data, DESC_OFFSET)[0] != MAGIC:
        raise SystemExit("not an ESP-IDF application image (descriptor magic missing): " + path)
    sha = data[DESC_OFFSET + SHA_OFFSET: DESC_OFFSET + SHA_OFFSET + 32]
    if not any(sha):
        raise SystemExit("image is not stamped with an ELF hash; the board will report a derived hash")
    return sha[:8].hex()


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    print(build_hash(sys.argv[1]))
