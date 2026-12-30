#!/usr/bin/env python3
"""Sign Rustite's update manifest with the dedicated Ed25519 release key."""
import argparse
import base64
import json
import os
import subprocess
import tempfile
from pathlib import Path

KEY_ID = "rustite-updates-2026-12"

def canonical_json(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True)
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    encoded_key = os.environ.get("RUSTITE_UPDATE_SIGNING_KEY_BASE64", "")
    if not encoded_key:
        raise SystemExit("RUSTITE_UPDATE_SIGNING_KEY_BASE64 is required")
    try:
        private_der = base64.b64decode(encoded_key, validate=True)
    except Exception as error:
        raise SystemExit("Update signing key secret is not valid base64") from error
    if len(private_der) != 48 or not private_der.startswith(bytes.fromhex("302e020100300506032b657004220420")):
        raise SystemExit("Update signing key must be an Ed25519 PKCS#8 DER key encoded as base64")
    document = json.loads(Path(args.input).read_text(encoding="utf-8"))
    document.pop("signature", None)
    payload = canonical_json(document).encode("utf-8")
    with tempfile.TemporaryDirectory() as temporary:
        key_path = Path(temporary) / "update-key.der"
        payload_path = Path(temporary) / "manifest.json"
        signature_path = Path(temporary) / "manifest.sig"
        key_path.write_bytes(private_der)
        os.chmod(key_path, 0o600)
        payload_path.write_bytes(payload)
        subprocess.run([
            "openssl", "pkeyutl", "-sign", "-rawin",
            "-inkey", str(key_path), "-keyform", "DER",
            "-in", str(payload_path), "-out", str(signature_path)
        ], check=True)
        signature = base64.b64encode(signature_path.read_bytes()).decode("ascii")
    document["signature"] = {"algorithm": "Ed25519", "keyId": KEY_ID, "value": signature}
    Path(args.output).write_text(json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

if __name__ == "__main__":
    main()
