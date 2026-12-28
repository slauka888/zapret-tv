#!/usr/bin/env python3
"""Generate an APK self-update manifest for Zapret TV.

Reads versionCode / versionName from app/build.gradle unless overridden.

Usage:
    python tools/make_manifest.py --apk dist/zapret-tv-1.1.0.apk \
        --url https://example.com/zapret-tv-1.1.0.apk \
        --notes "Что нового: ..." --out dist/update.json
"""
import argparse
import hashlib
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GRADLE = os.path.join(ROOT, "app", "build.gradle")


def gradle_version():
    code, name = 1, "1.0.0"
    try:
        with open(GRADLE, encoding="utf-8") as fh:
            text = fh.read()
        m = re.search(r"versionCode\s+(\d+)", text)
        if m:
            code = int(m.group(1))
        m = re.search(r'versionName\s+"([^"]+)"', text)
        if m:
            name = m.group(1)
    except OSError:
        pass
    return code, name


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser(description="Generate Zapret TV update manifest JSON")
    ap.add_argument("--apk", help="path to the APK file (optional, for size/sha256)")
    ap.add_argument("--url", required=True, help="public https URL of the APK")
    ap.add_argument("--version-code", type=int, help="override versionCode")
    ap.add_argument("--version-name", help="override versionName")
    ap.add_argument("--notes", default="", help="release notes shown in the app")
    ap.add_argument("--out", help="output JSON path (default: stdout)")
    args = ap.parse_args()

    code, name = gradle_version()
    if args.version_code is not None:
        code = args.version_code
    if args.version_name is not None:
        name = args.version_name

    manifest = {
        "versionCode": code,
        "versionName": name,
        "apkUrl": args.url,
        "notes": args.notes,
    }
    if args.apk:
        if not os.path.isfile(args.apk):
            print(f"APK not found: {args.apk}", file=sys.stderr)
            return 1
        manifest["size"] = os.path.getsize(args.apk)
        manifest["sha256"] = sha256(args.apk)

    payload = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    if args.out:
        os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
        with open(args.out, "w", encoding="utf-8") as fh:
            fh.write(payload)
        print(f"Manifest written: {args.out}")
    else:
        sys.stdout.write(payload)
    return 0


if __name__ == "__main__":
    sys.exit(main())
