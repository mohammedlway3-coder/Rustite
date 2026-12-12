#!/usr/bin/env python3
"""Create a compact, exact-byte Rustite APK delta.

Format: 8-byte magic "RUSTDLT1", followed by gzip-compressed records:
  uint64 target_size, uint32 operation_count
  COPY: uint8(0), uint64 base_offset, uint32 length
  DATA: uint8(1), uint32 length, literal bytes
Fixed-size matching deliberately favors safety and simple Android-side
reconstruction over aggressive compression. APKs remain fully signed.
"""
import gzip
import hashlib
import mmap
import os
import struct
import sys

MAGIC = b"RUSTDLT1"
BLOCK = 4096


def main(base_path, target_path, output_path):
    base_size = os.path.getsize(base_path)
    target_size = os.path.getsize(target_path)
    if not base_size or not target_size:
        raise SystemExit("Base and target APKs must be non-empty")

    with open(base_path, "rb") as base_file, open(target_path, "rb") as target_file:
        base = mmap.mmap(base_file.fileno(), 0, access=mmap.ACCESS_READ)
        target = mmap.mmap(target_file.fileno(), 0, access=mmap.ACCESS_READ)

        index = {}
        for offset in range(0, base_size - BLOCK + 1, BLOCK):
            key = hashlib.blake2s(base[offset:offset + BLOCK], digest_size=16).digest()
            index.setdefault(key, []).append(offset)

        ops = []
        literal = bytearray()
        pending_copy = None

        def flush_literal():
            nonlocal literal
            if literal:
                ops.append((1, bytes(literal)))
                literal = bytearray()

        def flush_copy():
            nonlocal pending_copy
            if pending_copy:
                ops.append((0, pending_copy[0], pending_copy[1]))
                pending_copy = None

        for offset in range(0, target_size, BLOCK):
            chunk = target[offset:min(offset + BLOCK, target_size)]
            match = None
            if len(chunk) == BLOCK:
                key = hashlib.blake2s(chunk, digest_size=16).digest()
                for candidate in index.get(key, ()):
                    if base[candidate:candidate + BLOCK] == chunk:
                        match = candidate
                        break

            if match is not None:
                flush_literal()
                if pending_copy and pending_copy[0] + pending_copy[1] == match:
                    pending_copy = (pending_copy[0], pending_copy[1] + len(chunk))
                else:
                    flush_copy()
                    pending_copy = (match, len(chunk))
            else:
                flush_copy()
                literal.extend(chunk)

        flush_literal()
        flush_copy()

        temp_path = output_path + ".tmp"
        with open(temp_path, "wb") as raw:
            raw.write(MAGIC)
            with gzip.GzipFile(fileobj=raw, mode="wb", compresslevel=6, mtime=0) as zipped:
                zipped.write(struct.pack(">QI", target_size, len(ops)))
                for op in ops:
                    if op[0] == 0:
                        zipped.write(struct.pack(">BQI", 0, op[1], op[2]))
                    else:
                        zipped.write(struct.pack(">BI", 1, len(op[1])))
                        zipped.write(op[1])
        os.replace(temp_path, output_path)
        base.close()
        target.close()

    print(f"base={base_size} target={target_size} patch={os.path.getsize(output_path)} ops={len(ops)}")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("usage: create_apk_delta.py BASE.apk TARGET.apk OUTPUT.rdp")
    main(*sys.argv[1:])
