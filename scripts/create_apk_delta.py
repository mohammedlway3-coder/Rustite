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
ANCHOR_LEN = 32
BASE_STRIDE = 512
LOCAL_SEARCH_BACK = 128 * 1024
LOCAL_SEARCH_AHEAD = 2 * 1024 * 1024
LOCAL_SEARCH_INTERVAL = 4096
MAX_ANCHOR_HITS = 8
MAX_COPY_OP = 0xFFFFFFFF
ZIP_LOCAL_SIG = bytes((0x50, 0x4B, 0x03, 0x04))
MAX_OPERATIONS = 2_000_000
MAX_APK_BYTES = 1_500_000_000


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.digest()


def _extend_forward(base, target, b_off, t_off, base_size, target_size, step=65536):
    max_len = min(base_size - b_off, target_size - t_off)
    matched = 0
    while matched < max_len:
        n = min(step, max_len - matched)
        if base[b_off + matched:b_off + matched + n] == target[t_off + matched:t_off + matched + n]:
            matched += n
        else:
            lo, hi = 0, n
            while lo < hi:
                mid = (lo + hi + 1) // 2
                if base[b_off + matched:b_off + matched + mid] == target[t_off + matched:t_off + matched + mid]:
                    lo = mid
                else:
                    hi = mid - 1
            matched += lo
            break
    return matched


def _extend_backward(base, target, b_off, t_off, max_back, step=4096):
    limit = min(b_off, t_off, max_back)
    back = 0
    while back < limit:
        n = min(step, limit - back)
        if base[b_off - back - n:b_off - back] == target[t_off - back - n:t_off - back]:
            back += n
        else:
            lo, hi = 0, n
            while lo < hi:
                mid = (lo + hi + 1) // 2
                if base[b_off - back - mid:b_off - back] == target[t_off - back - mid:t_off - back]:
                    lo = mid
                else:
                    hi = mid - 1
            back += lo
            break
    return back


def _index_zip_headers(buf, size):
    headers = {}
    pos = 0
    while pos + 30 <= size:
        idx = buf.find(ZIP_LOCAL_SIG, pos)
        if idx < 0 or idx + 30 > size:
            break
        name_len, _extra_len = struct.unpack_from("<HH", buf, idx + 26)
        name_start = idx + 30
        name_end = name_start + name_len
        if 0 < name_len <= 1024 and name_end <= size:
            headers.setdefault(bytes(buf[name_start:name_end]), idx)
        pos = idx + 4
    return headers


def _build_base_index(base, base_size):
    index = {}
    if base_size < ANCHOR_LEN:
        return index
    for offset in range(0, base_size - ANCHOR_LEN + 1, BASE_STRIDE):
        key = bytes(base[offset:offset + ANCHOR_LEN])
        bucket = index.get(key)
        if bucket is None:
            index[key] = [offset]
        elif len(bucket) < MAX_ANCHOR_HITS:
            bucket.append(offset)
    return index


def _emit_copy(ops, pending_copy, base_offset, length):
    if pending_copy is not None:
        old_offset, old_length = pending_copy
        if old_offset + old_length == base_offset and old_length + length <= MAX_COPY_OP:
            return old_offset, old_length + length
        ops.append((0, old_offset, old_length))
    while length > MAX_COPY_OP:
        ops.append((0, base_offset, MAX_COPY_OP))
        base_offset += MAX_COPY_OP
        length -= MAX_COPY_OP
    return base_offset, length


def build_operations_v2(base, target, base_size, target_size):
    base_index = _build_base_index(base, base_size)
    zip_index = _index_zip_headers(base, base_size)
    ops, literal, pending_copy = [], bytearray(), None
    last_base_end = 0
    last_local_search_pos = -LOCAL_SEARCH_INTERVAL
    pos = 0

    def flush_literal():
        nonlocal literal
        if literal:
            ops.append((1, bytes(literal)))
            literal = bytearray()

    def flush_copy():
        nonlocal pending_copy
        if pending_copy is not None:
            ops.append((0, pending_copy[0], pending_copy[1]))
            pending_copy = None

    def find_match(t_pos):
        nonlocal last_local_search_pos
        if t_pos + ANCHOR_LEN > target_size:
            return None
        probe = bytes(target[t_pos:t_pos + ANCHOR_LEN])
        if last_base_end + ANCHOR_LEN <= base_size and base[last_base_end:last_base_end + ANCHOR_LEN] == probe:
            return last_base_end
        if t_pos - last_local_search_pos >= LOCAL_SEARCH_INTERVAL:
            last_local_search_pos = t_pos
            win_start = max(0, last_base_end - LOCAL_SEARCH_BACK)
            win_end = min(base_size, last_base_end + LOCAL_SEARCH_AHEAD)
            if win_end - win_start >= ANCHOR_LEN:
                hit = base.find(probe, win_start, win_end)
                if hit >= 0:
                    return hit
        if probe[:4] == ZIP_LOCAL_SIG and t_pos + 30 <= target_size:
            name_len = struct.unpack_from("<H", target, t_pos + 26)[0]
            if 0 < name_len <= 1024 and t_pos + 30 + name_len <= target_size:
                name = bytes(target[t_pos + 30:t_pos + 30 + name_len])
                header_offset = zip_index.get(name)
                if header_offset is not None and header_offset + ANCHOR_LEN <= base_size:
                    if base[header_offset:header_offset + ANCHOR_LEN] == probe:
                        return header_offset
                    payload_hint = header_offset + 30 + name_len
                    if payload_hint + ANCHOR_LEN <= base_size:
                        hit = base.find(probe, max(0, payload_hint - 64), min(base_size, payload_hint + 4096))
                        if hit >= 0:
                            return hit
        candidates = base_index.get(probe)
        if candidates:
            return min(candidates, key=lambda candidate: abs(candidate - last_base_end))
        return None

    while pos < target_size:
        match_off = find_match(pos)
        if match_off is not None:
            back = _extend_backward(base, target, match_off, pos, len(literal))
            if back > 0:
                del literal[-back:]
                match_off -= back
                pos -= back
            flush_literal()
            forward = _extend_forward(base, target, match_off, pos, base_size, target_size)
            if forward <= 0:
                literal.extend(target[pos:pos + 1])
                pos += 1
                continue
            pending_copy = _emit_copy(ops, pending_copy, match_off, forward)
            pos += forward
            last_base_end = match_off + forward
        else:
            flush_copy()
            step = min(BASE_STRIDE, target_size - pos)
            next_zip = target.find(ZIP_LOCAL_SIG, pos + 1, min(target_size, pos + step + 4))
            if next_zip > pos:
                step = next_zip - pos
            literal.extend(target[pos:pos + step])
            pos += step
    flush_literal()
    flush_copy()
    if not ops or len(ops) > MAX_OPERATIONS:
        return [(1, bytes(target[:target_size]))]
    return ops


def build_operations_v1(base, target, base_size, target_size):
    index = {}
    for offset in range(0, base_size - BLOCK + 1, BLOCK):
        key = hashlib.blake2s(base[offset:offset + BLOCK], digest_size=16).digest()
        index.setdefault(key, []).append(offset)
    ops, literal, pending_copy = [], bytearray(), None

    def flush_literal():
        nonlocal literal
        if literal:
            ops.append((1, bytes(literal)))
            literal = bytearray()

    def flush_copy():
        nonlocal pending_copy
        if pending_copy is not None:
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
            pending_copy = _emit_copy(ops, pending_copy, match, len(chunk))
        else:
            flush_copy()
            literal.extend(chunk)
    flush_literal()
    flush_copy()
    return ops



def create_delta(base_path, target_path, output_path, level=6, legacy_v1=False):
    base_size = os.path.getsize(base_path)
    target_size = os.path.getsize(target_path)
    if not (0 < base_size <= MAX_APK_BYTES and 0 < target_size <= MAX_APK_BYTES):
        raise ValueError("Base and target APK sizes must be between 1 byte and 1.5 GB")
    with open(base_path, "rb") as base_file, open(target_path, "rb") as target_file:
        with mmap.mmap(base_file.fileno(), 0, access=mmap.ACCESS_READ) as base, \
             mmap.mmap(target_file.fileno(), 0, access=mmap.ACCESS_READ) as target:
            operations = build_operations_v1(base, target, base_size, target_size) if legacy_v1 else build_operations_v2(base, target, base_size, target_size)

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
