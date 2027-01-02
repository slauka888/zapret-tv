#!/usr/bin/env python3
"""Create a one-time Zapret TV pairing config without storing the code in Git."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import secrets
import time
from pathlib import Path

ITERATIONS = 150_000


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", default="active-pairing.json")
    parser.add_argument("--ttl-minutes", type=int, default=60)
    args = parser.parse_args()
    if not 5 <= args.ttl_minutes <= 240:
        parser.error("--ttl-minutes must be between 5 and 240")

    code = f"{secrets.randbelow(10**12):012d}"
    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac("sha256", code.encode("ascii"), salt, ITERATIONS, dklen=32)
    config = {
        "schema": "zapret-diagnostics-pairing/v1",
        "salt": b64url(salt),
        "hash": digest.hex(),
        "iterations": ITERATIONS,
        "expiresAt": int(time.time()) + args.ttl_minutes * 60,
    }
    output = Path(args.output)
    output.write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    try:
        output.chmod(0o600)
    except OSError:
        pass
    print(f"Pairing code (show once): {code}")
    print(f"Config file: {output}")
    print(f"Expires in: {args.ttl_minutes} minutes")


if __name__ == "__main__":
    main()
