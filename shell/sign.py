#!/usr/bin/env python3
"""sign.py IN.apk OUT.apk [FOLDER]: signs the app (APK Signature Scheme v2, RSA with SHA-256) with key.pem and cert.der in FOLDER.

It reads piece by piece, so that a large app needs no memory on the phone. The key stays on the phone: whoever has it can make
"updates" of this app, and without it no update installs over the app that is there."""
import hashlib
import os
import struct
import subprocess
import sys

MAGIC, V2, RSA_SHA256, PIECE = b"APK Sig Block 42", 0x7109871A, 0x0103, 1 << 20


def u32(n):
    return struct.pack("<I", n)


def lp(b):
    return u32(len(b)) + b


def openssl(*a, given=None):
    return subprocess.run(("openssl",) + a, input=given, stdout=subprocess.PIPE, check=True).stdout


def main(src, dst, keys="/root/linux-phone/sign"):
    with open(src, "rb") as f, open(dst + ".part", "wb") as out:
        size = f.seek(0, 2)
        f.seek(max(0, size - 65557))
        end = f.read()
        tail = bytearray(end[end.rindex(b"PK\5\6"):])
        many, body = struct.unpack_from("<II", tail, 12)  # the zip's directory: how long, and where
        if len(tail) != 22 + struct.unpack_from("<H", tail, 20)[0] or body + many + len(tail) != size:
            sys.exit("not a clean APK: something else is in it")
        f.seek(body)
        directory = f.read(many)
        f.seek(body - 24)
        foot = f.read(24)
        if foot[8:] == MAGIC:  # a signature it had goes
            body -= struct.unpack_from("<Q", foot)[0] + 8
        struct.pack_into("<I", tail, 16, body)

        sums = []

        def count(b):
            sums.append(hashlib.sha256(b"\xa5" + u32(len(b)) + b).digest())
        f.seek(0)
        left = body
        while left:
            b = f.read(min(PIECE, left))
            if not b:
                sys.exit("the file ends too early")
            count(b)
            out.write(b)
            left -= len(b)
        for b in directory, bytes(tail):
            for i in range(0, len(b), PIECE):
                count(b[i:i + PIECE])
        digest = hashlib.sha256(b"\x5a" + u32(len(sums)) + b"".join(sums)).digest()

        key = keys + "/key.pem"
        with open(keys + "/cert.der", "rb") as c:
            signed = lp(lp(u32(RSA_SHA256) + lp(digest))) + lp(lp(c.read())) + lp(b"")
        signature = openssl("dgst", "-sha256", "-sign", key, given=signed)
        value = lp(lp(lp(signed) + lp(lp(u32(RSA_SHA256) + lp(signature))) + lp(openssl("pkey", "-in", key, "-pubout", "-outform", "DER"))))
        pair = struct.pack("<QI", len(value) + 4, V2) + value
        long = struct.pack("<Q", len(pair) + 24)
        struct.pack_into("<I", tail, 16, body + len(pair) + 32)
        out.write(long + pair + long + MAGIC + directory + tail)
    os.replace(dst + ".part", dst)


if __name__ == "__main__":
    main(*sys.argv[1:])
