#!/usr/bin/env python3
"""Generate shared/spec/hid-bridge-vectors.json and test/vectors_gen.h from an independent
Python reference (hashlib/hmac), so the C code is checked against a second implementation.

    python3 tools/vectors.py            # write both files
    python3 tools/vectors.py --check    # fail if either file is out of date
"""
import hashlib, hmac, json, struct, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JSON_OUT = ROOT.parents[1] / "shared" / "spec" / "hid-bridge-vectors.json"
H_OUT = ROOT / "test" / "vectors_gen.h"

UUIDS = {
    "service": "377d6472-c6bf-4e23-b9e1-6000a77c16b9",
    "command": "2adf854c-d166-420f-891a-8a78d42270b9",
    "event":   "9261b75f-85e4-4b67-88d8-49c741c988d9",
    "info":    "d13941a0-eec3-41da-83b9-cac970067180",
}

OP = dict(hello=0x01, ping=0x02, move=0x10, button=0x11, wheel=0x12, key=0x13, text=0x14,
          consumer=0x15, home=0x16, hold=0x20, release=0x21, release_all=0x22,
          expect_confirm=0x23, pair=0x30, pair_confirm=0x31)

def mac8(key, data):
    return hmac.new(key, data, hashlib.sha256).digest()[:8]

def frame(op, counter, payload, key, ver=1):
    body = bytes([ver, op]) + struct.pack("<I", counter) + payload
    return body + mac8(key, body)

def ctr0(secret, nonce):
    return struct.unpack("<I", hmac.new(secret, b"UPDRAFT-CTR0" + nonce, hashlib.sha256).digest()[:4])[0]

def split(dx, dy, step):
    m = max(abs(dx), abs(dy))
    n = -(-m // step)
    def cum(d, i):
        return (1 if d >= 0 else -1) * (abs(d) * i // n)
    return [[cum(dx, i + 1) - cum(dx, i), cum(dy, i + 1) - cum(dy, i)] for i in range(n)]

# RFC 4231 test cases 1-7 (HMAC-SHA-256 column). Asserted against hashlib below.
RFC4231 = [
    ("tc1", "0b" * 20, b"Hi There".hex(), "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7", 32),
    ("tc2", b"Jefe".hex(), b"what do ya want for nothing?".hex(), "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", 32),
    ("tc3", "aa" * 20, "dd" * 50, "773ea91e36800e46854db8ebd09181a72959098b3ef8c122d9635514ced565fe", 32),
    ("tc4", bytes(range(1, 26)).hex(), "cd" * 50, "82558a389a443c0ea4cc819899f2083a85f0faa3e578f8077a2e3ff46729665b", 32),
    ("tc5_truncated_128", "0c" * 20, b"Test With Truncation".hex(), "a3b6167473100ee06e0c796c2955552b", 16),
    ("tc6_long_key", "aa" * 131, b"Test Using Larger Than Block-Size Key - Hash Key First".hex(),
     "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54", 32),
    ("tc7_long_key_long_data", "aa" * 131,
     b"This is a test using a larger than block-size key and a larger than block-size data. The key needs to be hashed before being used by the HMAC algorithm.".hex(),
     "9b09ffa71b942fcb27635fbcd5b0e944bfdc63644f0713938a7f51535c3a35e2", 32),
]

UNSHIFTED = ("abcdefghijklmnopqrstuvwxyz" + "1234567890" + "\n\t -=[]\\;'`,./")
UNSHIFTED_USAGE = list(range(0x04, 0x1E)) + list(range(0x1E, 0x28)) + [0x28, 0x2B, 0x2C, 0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38]
SHIFTED = ("ABCDEFGHIJKLMNOPQRSTUVWXYZ" + "!@#$%^&*()" + '_+{}|:"~<>?')
SHIFTED_BASE = ("abcdefghijklmnopqrstuvwxyz" + "1234567890" + "-=[]\\;'`,./")

def build():
    secret = bytes(range(32))
    nonce = bytes(range(0xA0, 0xB0))
    c0 = ctr0(secret, nonce)
    secret2 = bytes(range(0x40, 0x60))

    hm = []
    for name, key, data, mac, tl in RFC4231:
        got = hmac.new(bytes.fromhex(key), bytes.fromhex(data), hashlib.sha256).hexdigest()[: tl * 2]
        assert got == mac, f"RFC 4231 {name}: python says {got}"
        hm.append({"name": name, "key": key, "data": data, "mac": mac, "truncate": tl})

    seq = [  # name, opcode, payload; counters run c0, c0+1, ...
        ("hello", "hello", nonce),
        ("ping", "ping", b""),
        ("move_default", "move", struct.pack("<hhBB", 100, -40, 0, 0)),
        ("move_explicit", "move", struct.pack("<hhBB", -7, 3, 4, 16)),
        ("button_click", "button", struct.pack("<BBH", 1, 3, 40)),
        ("button_down", "button", struct.pack("<BBH", 1, 1, 0)),
        ("wheel", "wheel", struct.pack("<bb", -5, 2)),
        ("key_tap", "key", struct.pack("<BBB", 0x08, 0x2C, 3)),
        ("text_abc", "text", b"abc 1"),
        ("consumer_volume_up", "consumer", struct.pack("<H", 0x00E9)),
        ("home", "home", b""),
        ("hold", "hold", b""),
        ("release", "release", b""),
        ("release_all", "release_all", b""),
        ("expect_confirm", "expect_confirm", struct.pack("<IH", 0xC0FFEE01, 5000)),
    ]
    frames = []
    for i, (name, opn, pl) in enumerate(seq):
        f = frame(OP[opn], c0 + i, pl, secret)
        frames.append({"name": name, "opcode": OP[opn], "counter": c0 + i, "payload": pl.hex(), "frame": f.hex()})

    ping = frame(OP["ping"], c0 + 1, b"", secret)
    flipped = bytearray(ping); flipped[-1] ^= 1
    tamper = bytearray(frame(OP["move"], c0 + 1, struct.pack("<hhBB", 5, 5, 0, 0), secret)); tamper[6] ^= 0xFF
    bad = [
        {"name": "bad_mac", "frame": bytes(flipped).hex(), "error": "PROTO_E_MAC"},
        {"name": "payload_tampered", "frame": tamper.hex(), "error": "PROTO_E_MAC"},
        {"name": "wrong_version", "frame": frame(OP["ping"], c0 + 1, b"", secret, ver=2).hex(), "error": "PROTO_E_VERSION"},
        {"name": "too_short", "frame": ping[:13].hex(), "error": "PROTO_E_LEN"},
        {"name": "too_long", "frame": (frame(OP["text"], c0 + 1, b"a" * 166, secret) + b"\x00").hex(), "error": "PROTO_E_LEN"},
        {"name": "replayed_hello_counter", "frame": frame(OP["ping"], c0, b"", secret).hex(), "error": "PROTO_E_COUNTER"},
        {"name": "counter_skipped", "frame": frame(OP["ping"], c0 + 2, b"", secret).hex(), "error": "PROTO_E_COUNTER"},
        {"name": "wrong_key", "frame": frame(OP["ping"], c0 + 1, b"", secret2).hex(), "error": "PROTO_E_MAC"},
    ]

    pair_pl = secret2
    code = 4207   # an example of the random code the board shows on its LED (it is never derived from the secret)
    pair = {
        "secret": secret2.hex(),
        "code": code,
        "pair_frame": frame(OP["pair"], 0, pair_pl, secret2).hex(),
        "confirm_match": frame(OP["pair_confirm"], 1, b"\x01" + struct.pack("<H", code), secret2).hex(),
        "confirm_wrong_code": frame(OP["pair_confirm"], 1, b"\x01" + struct.pack("<H", code + 1), secret2).hex(),
        "confirm_cancel": frame(OP["pair_confirm"], 1, b"\x00", secret2).hex(),
    }

    moves = []
    for dx, dy, step in [(100, 0, 10), (0, -100, 10), (7, -3, 4), (-13, 29, 7), (1, 1, 1), (3, 0, 127), (-250, 90, 127), (55, 55, 10)]:
        r = split(dx, dy, step)
        moves.append({"dx": dx, "dy": dy, "step": step, "count": len(r), "reports": r})
    for dx, dy, step in [(4000, 0, 127), (-2000, 2000, 50), (3999, 1, 33)]:
        r = split(dx, dy, step)
        moves.append({"dx": dx, "dy": dy, "step": step, "count": len(r), "reports": []})

    keymap = [{"char": c, "usage": u, "shift": False} for c, u in zip(UNSHIFTED, UNSHIFTED_USAGE)]
    for i, c in enumerate(SHIFTED):
        if c.isalpha():
            u = 0x04 + ord(c) - ord("A")
        else:  # a shifted symbol uses the usage of its unshifted base key
            u = UNSHIFTED_USAGE[UNSHIFTED.index(SHIFTED_BASE[i])]
        keymap.append({"char": c, "usage": u, "shift": True})

    data = {
        "version": 1,
        "note": "Generated by firmware/hid-bridge/tools/vectors.py from an independent Python reference. Do not edit by hand.",
        "uuids": UUIDS,
        "secret": secret.hex(),
        "nonce": nonce.hex(),
        "ctr0": c0,
        "hmac_rfc4231": hm,
        "frames": frames,
        "bad_frames": bad,
        "pairing": pair,
        "moves": moves,
        "keymap": keymap,
        "unmapped_chars": ["\x00", "\x08", "\x1b", "\x7f", "\u00e9", "\u20ac"],
        "homing": {"reports": [[-127, 0]] * 25 + [[0, -127]] * 25},
    }
    return data

def c_bytes(hexs):
    b = bytes.fromhex(hexs)
    return "{" + ",".join(str(x) for x in b) + "}", len(b)

def header(d):
    o = ["/* Generated by tools/vectors.py: do not edit. */", "#ifndef VECTORS_GEN_H", "#define VECTORS_GEN_H", "#include <stdint.h>", "#include <stddef.h>", ""]
    o.append("typedef struct { const char *name; const char *key; size_t klen; const char *data; size_t dlen; const char *mac; size_t mlen; } vec_hmac_t;")
    o.append("typedef struct { const char *name; uint8_t opcode; uint32_t counter; size_t flen; uint8_t frame[200]; } vec_frame_t;")
    o.append("typedef struct { const char *name; const char *error; size_t flen; uint8_t frame[200]; } vec_bad_t;")
    o.append("typedef struct { int dx, dy, step, count; int has_reports; int reports[2][2]; } vec_move_t;")
    o.append("typedef struct { int c; int usage; int shift; } vec_key_t;")
    o.append("")
    for k, v in d["uuids"].items():
        o.append('#define VEC_UUID_%s "%s"' % (k.upper(), v))
    o.append("static const uint8_t VEC_SECRET[32] = %s;" % c_bytes(d["secret"])[0])
    o.append("static const uint8_t VEC_NONCE[16] = %s;" % c_bytes(d["nonce"])[0])
    o.append("#define VEC_CTR0 %du" % d["ctr0"])
    p = d["pairing"]
    o.append("static const uint8_t VEC_SECRET2[32] = %s;" % c_bytes(p["secret"])[0])
    o.append("#define VEC_PAIR_CODE %d" % p["code"])
    for k in ("pair_frame", "confirm_match", "confirm_wrong_code", "confirm_cancel"):
        b, n = c_bytes(p[k])
        o.append("static const uint8_t VEC_%s[%d] = %s;" % (k.upper(), n, b))
    o.append("")
    o.append("static const vec_hmac_t VEC_HMAC[] = {")
    for h in d["hmac_rfc4231"]:
        o.append('  {"%s", "%s", %d, "%s", %d, "%s", %d},' % (h["name"], h["key"], len(h["key"]) // 2, h["data"], len(h["data"]) // 2, h["mac"], h["truncate"]))
    o.append("};")
    o.append("#define VEC_HMAC_N %d" % len(d["hmac_rfc4231"]))
    o.append("static const vec_frame_t VEC_FRAMES[] = {")
    for f in d["frames"]:
        b, n = c_bytes(f["frame"])
        o.append('  {"%s", %d, %du, %d, %s},' % (f["name"], f["opcode"], f["counter"], n, b))
    o.append("};")
    o.append("#define VEC_FRAMES_N %d" % len(d["frames"]))
    o.append("static const vec_bad_t VEC_BAD[] = {")
    for f in d["bad_frames"]:
        b, n = c_bytes(f["frame"])
        o.append('  {"%s", "%s", %d, %s},' % (f["name"], f["error"], n, b))
    o.append("};")
    o.append("#define VEC_BAD_N %d" % len(d["bad_frames"]))
    # moves: reports stored as flat int arrays in a side table
    o.append("static const int VEC_MOVE_REPORTS[] = {")
    flat = []
    offs = []
    for m in d["moves"]:
        offs.append(len(flat))
        for r in m["reports"]:
            flat += r
    o.append("  " + (",".join(str(x) for x in flat) if flat else "0"))
    o.append("};")
    o.append("typedef struct { int dx, dy, step, count, off, has; } vec_move2_t;")
    o.append("static const vec_move2_t VEC_MOVES[] = {")
    for m, off in zip(d["moves"], offs):
        o.append("  {%d, %d, %d, %d, %d, %d}," % (m["dx"], m["dy"], m["step"], m["count"], off, 1 if m["reports"] else 0))
    o.append("};")
    o.append("#define VEC_MOVES_N %d" % len(d["moves"]))
    o.append("static const vec_key_t VEC_KEYS[] = {")
    for k in d["keymap"]:
        o.append("  {%d, %d, %d}," % (ord(k["char"]), k["usage"], 1 if k["shift"] else 0))
    o.append("};")
    o.append("#define VEC_KEYS_N %d" % len(d["keymap"]))
    o.append("static const int VEC_UNMAPPED[] = {%s};" % ",".join(str(ord(c)) for c in d["unmapped_chars"]))
    o.append("#define VEC_UNMAPPED_N %d" % len(d["unmapped_chars"]))
    o.append("#endif")
    # drop the unused first vec_move_t typedef line to keep the header tidy
    return "\n".join(l for l in o if not l.startswith("typedef struct { int dx, dy, step, count; int has_reports")) + "\n"

def main():
    d = build()
    js = json.dumps(d, indent=1, sort_keys=False) + "\n"
    h = header(d)
    if "--check" in sys.argv:
        ok = JSON_OUT.read_text() == js and H_OUT.read_text() == h
        if not ok:
            print("vectors are out of date: run python3 firmware/hid-bridge/tools/vectors.py", file=sys.stderr)
            sys.exit(1)
        print("vectors up to date")
        return
    JSON_OUT.parent.mkdir(parents=True, exist_ok=True)
    JSON_OUT.write_text(js)
    H_OUT.write_text(h)
    print("wrote", JSON_OUT, H_OUT)

main()
