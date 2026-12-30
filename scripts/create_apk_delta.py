#!/usr/bin/env python3
"""Create and verify exact-byte Rustite APK deltas.

RUSTDLT2 stores base/target sizes and SHA-256 digests inside the compressed
stream. RUSTDLT1 remains readable by the Android patcher and can be emitted
with --legacy-v1 for compatibility testing.
"""
import argparse
import gzip
import hashlib
import mmap
import os
import struct
import tempfile

MAGIC_V1 = b"RUSTDLT1"
MAGIC_V2 = b"RUSTDLT2"
BLOCK = 4096
MAX_OPERATIONS = 2_000_000
MAX_APK_BYTES = 1_500_000_000


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.digest()


def build_operations(base, target, base_size, target_size):
    index = {}
    for offset in range(0, base_size - BLOCK + 1, BLOCK):
        key = hashlib.blake2s(base[offset:offset + BLOCK], digest_size=16).digest()
        index.setdefault(key, []).append(offset)

    operations = []
    literal = bytearray()
    pending_copy = None

    def flush_literal():
        nonlocal literal
        if literal:
            operations.append((1, bytes(literal)))
            literal = bytearray()

    def flush_copy():
        nonlocal pending_copy
        if pending_copy is not None:
            operations.append((0, pending_copy[0], pending_copy[1]))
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
            if pending_copy is not None and pending_copy[0] + pending_copy[1] == match:
                pending_copy = (pending_copy[0], pending_copy[1] + len(chunk))
            else:
                flush_copy()
                pending_copy = (match, len(chunk))
        else:
            flush_copy()
            literal.extend(chunk)
    flush_literal()
    flush_copy()
    if not operations or len(operations) > MAX_OPERATIONS:
        raise ValueError("Invalid delta operation count")
    return operations


def create_delta(base_path, target_path, output_path, level=6, legacy_v1=False):
    base_size = os.path.getsize(base_path)
    target_size = os.path.getsize(target_path)
    if not (0 < base_size <= MAX_APK_BYTES and 0 < target_size <= MAX_APK_BYTES):
        raise ValueError("Base and target APK sizes must be between 1 byte and 1.5 GB")
    with open(base_path, "rb") as base_file, open(target_path, "rb") as target_file:
        with mmap.mmap(base_file.fileno(), 0, access=mmap.ACCESS_READ) as base, \
             mmap.mmap(target_file.fileno(), 0, access=mmap.ACCESS_READ) as target:
            operations = build_operations(base, target, base_size, target_size)

    temp_path = output_path + ".tmp"
    try:
        with open(temp_path, "wb") as raw:
            raw.write(MAGIC_V1 if legacy_v1 else MAGIC_V2)
            with gzip.GzipFile(fileobj=raw, mode="wb", compresslevel=level, mtime=0) as zipped:
                if legacy_v1:
                    zipped.write(struct.pack(">QI", target_size, len(operations)))
                else:
                    zipped.write(struct.pack(">QQ", base_size, target_size))
                    zipped.write(sha256_file(base_path))
                    zipped.write(sha256_file(target_path))
                    zipped.write(struct.pack(">I", len(operations)))
                for op in operations:
                    if op[0] == 0:
                        zipped.write(struct.pack(">BQI", 0, op[1], op[2]))
                    else:
                        zipped.write(struct.pack(">BI", 1, len(op[1])))
                        zipped.write(op[1])
        os.replace(temp_path, output_path)
    finally:
        if os.path.exists(temp_path):
            os.remove(temp_path)
    return len(operations)


def apply_delta(base_path, delta_path, output_path):
    with open(base_path, "rb") as base_file, open(delta_path, "rb") as raw:
        magic = raw.read(8)
        if magic not in (MAGIC_V1, MAGIC_V2):
            raise ValueError("Unsupported delta format")
        with gzip.GzipFile(fileobj=raw, mode="rb") as zipped:
            if magic == MAGIC_V1:
                target_size, operation_count = struct.unpack(">QI", zipped.read(12))
                base_digest = target_digest = None
            else:
                base_size, target_size = struct.unpack(">QQ", zipped.read(16))
                base_digest = zipped.read(32)
                target_digest = zipped.read(32)
                operation_count = struct.unpack(">I", zipped.read(4))[0]
                if base_size != os.path.getsize(base_path) or base_digest != sha256_file(base_path):
                    raise ValueError("Base APK size or SHA-256 mismatch")
            if not (0 < target_size <= MAX_APK_BYTES) or not (1 <= operation_count <= MAX_OPERATIONS):
                raise ValueError("Invalid target size or operation count")
            base_file.seek(0)
            base = mmap.mmap(base_file.fileno(), 0, access=mmap.ACCESS_READ)
            temp_path = output_path + ".tmp"
            try:
                written = 0
                with open(temp_path, "wb") as out:
                    for _ in range(operation_count):
                        opcode = zipped.read(1)
                        if len(opcode) != 1:
                            raise ValueError("Truncated delta operation")
                        if opcode[0] == 0:
                            header = zipped.read(12)
                            if len(header) != 12:
                                raise ValueError("Truncated COPY operation")
                            offset, length = struct.unpack(">QI", header)
                            if length <= 0 or offset + length > len(base) or written + length > target_size:
                                raise ValueError("COPY operation is outside the base APK")
                            out.write(base[offset:offset + length])
                            written += length
                        elif opcode[0] == 1:
                            header = zipped.read(4)
                            if len(header) != 4:
                                raise ValueError("Truncated DATA operation")
                            length = struct.unpack(">I", header)[0]
                            if length <= 0 or written + length > target_size:
                                raise ValueError("Invalid DATA operation length")
                            remaining = length
                            while remaining:
                                chunk = zipped.read(min(64 * 1024, remaining))
                                if not chunk:
                                    raise ValueError("Truncated DATA payload")
                                out.write(chunk)
                                remaining -= len(chunk)
                            written += length
                        else:
                            raise ValueError("Unknown delta operation")
                    if written != target_size or zipped.read(1):
                        raise ValueError("Delta output size mismatch or trailing data")
                    out.flush()
                    os.fsync(out.fileno())
                if target_digest is not None and sha256_file(temp_path) != target_digest:
                    raise ValueError("Reconstructed target SHA-256 mismatch")
                os.replace(temp_path, output_path)
            finally:
                base.close()
                if os.path.exists(temp_path):
                    os.remove(temp_path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("base")
    parser.add_argument("target")
    parser.add_argument("output")
    parser.add_argument("--level", type=int, default=6, choices=range(1, 10))
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--legacy-v1", action="store_true")
    args = parser.parse_args()
    count = create_delta(args.base, args.target, args.output, args.level, args.legacy_v1)
    if args.verify:
        fd, reconstructed = tempfile.mkstemp(prefix="rustite-delta-verify-")
        os.close(fd)
        try:
            apply_delta(args.base, args.output, reconstructed)
            if sha256_file(reconstructed) != sha256_file(args.target):
                raise SystemExit("Delta self-verification failed")
        finally:
            if os.path.exists(reconstructed):
                os.remove(reconstructed)
    print(f"base={os.path.getsize(args.base)} target={os.path.getsize(args.target)} "
          f"patch={os.path.getsize(args.output)} ops={count} verified={args.verify}")


if __name__ == "__main__":
    main()
