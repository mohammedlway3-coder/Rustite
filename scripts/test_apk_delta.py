#!/usr/bin/env python3
"""Regression tests for Rustite APK delta generation and reconstruction."""
import hashlib
import os
import random
import struct
import zlib
import tempfile
import unittest
from pathlib import Path

from create_apk_delta import apply_delta, create_delta, sha256_file


class ApkDeltaTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.base = self.root / "base.apk"
        self.target = self.root / "target.apk"
        self.patch = self.root / "update.rdp"
        self.output = self.root / "rebuilt.apk"

    def tearDown(self):
        self.temp.cleanup()

    def round_trip(self, base, target, legacy=False):
        self.base.write_bytes(base)
        self.target.write_bytes(target)
        create_delta(str(self.base), str(self.target), str(self.patch), legacy_v1=legacy)
        apply_delta(str(self.base), str(self.patch), str(self.output))
        self.assertEqual(self.output.read_bytes(), target)
        self.assertEqual(sha256_file(self.output), sha256_file(self.target))

    def test_v2_exact_copy(self):
        payload = b"PK\x03\x04" + os.urandom(12000)
        self.round_trip(payload, payload)

    def test_v2_modified_target(self):
        base = b"prefix" + os.urandom(9000) + b"suffix"
        target = b"prefix" + os.urandom(7000) + b"suffix"
        self.round_trip(base, target)

    def test_v2_insert_and_delete(self):
        common = os.urandom(16000)
        self.round_trip(common[:5000] + common[9000:], common[:5000] + b"new-data" * 300 + common[9000:])

    def test_v2_zip_entry_resynchronization(self):
        def entry(name, payload):
            encoded = name.encode("utf-8")
            crc = zlib.crc32(payload) & 0xFFFFFFFF
            header = struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, 0, 0, 0, 0,
                                 crc, len(payload), len(payload), len(encoded), 0)
            return header + encoded + payload

        base = entry("classes.dex", os.urandom(7000)) + entry("resources.arsc", os.urandom(5000))
        target = entry("added.bin", os.urandom(3000)) + base
        self.round_trip(base, target)

    def test_v2_randomized_shifted_round_trips(self):
        rng = random.Random(20261230)
        for case in range(24):
            blocks = [rng.randbytes(512) for _ in range(16)]
            base = b"".join(blocks)
            if case % 3 == 0:
                target = b"inserted-prefix" + b"".join(blocks[2:])
            elif case % 3 == 1:
                target = b"".join(blocks[:5]) + rng.randbytes(777) + b"".join(blocks[5:])
            else:
                target = b"".join(blocks[:7]) + b"".join(blocks[9:])
            with self.subTest(case=case):
                self.round_trip(base, target)

    def test_v1_compatibility(self):
        self.round_trip(b"A" * 9000, b"A" * 4096 + b"B" * 5000, legacy=True)

    def test_rejects_wrong_base(self):
        self.base.write_bytes(b"A" * 10000)
        self.target.write_bytes(b"B" * 10000)
        create_delta(str(self.base), str(self.target), str(self.patch))
        self.base.write_bytes(b"C" * 10000)
        with self.assertRaises(ValueError):
            apply_delta(str(self.base), str(self.patch), str(self.output))

    def test_rejects_corrupt_patch(self):
        self.base.write_bytes(b"A" * 10000)
        self.target.write_bytes(b"B" * 10000)
        create_delta(str(self.base), str(self.target), str(self.patch))
        data = bytearray(self.patch.read_bytes())
        data[-1] ^= 0xFF
        self.patch.write_bytes(data)
        with self.assertRaises(Exception):
            apply_delta(str(self.base), str(self.patch), str(self.output))

    def test_empty_inputs_rejected(self):
        self.base.write_bytes(b"")
        self.target.write_bytes(b"x")
        with self.assertRaises(ValueError):
            create_delta(str(self.base), str(self.target), str(self.patch))


if __name__ == "__main__":
    unittest.main()
