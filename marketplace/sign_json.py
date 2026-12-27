#!/usr/bin/env python3
"""Sign a Rustite Marketplace catalog or component manifest with Ed25519."""

import argparse
import base64
import json
from pathlib import Path

from cryptography.hazmat.primitives import serialization


KEY_ID = "rustite-marketplace-2026-12"


def canonical_json(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True, help="Unsigned JSON document")
    parser.add_argument("--output", required=True, help="Destination for signed JSON")
    parser.add_argument("--private-key", required=True, help="Ed25519 private key in PEM format")
    parser.add_argument("--key-id", default=KEY_ID)
    args = parser.parse_args()

    document = json.loads(Path(args.input).read_text(encoding="utf-8"))
    document.pop("signature", None)
    private_key = serialization.load_pem_private_key(
        Path(args.private_key).read_bytes(),
        password=None,
    )
    signature = private_key.sign(canonical_json(document).encode("utf-8"))
    document["signature"] = {
        "algorithm": "Ed25519",
        "keyId": args.key_id,
        "value": base64.b64encode(signature).decode("ascii"),
    }
    Path(args.output).write_text(
        json.dumps(document, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
