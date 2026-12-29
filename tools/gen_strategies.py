#!/usr/bin/env python3
"""Builds app assets/strategies.json from the ByeByeDPI strategy list.

The strategy option strings are functional parameters collected by the
ByeByeDPI project (GPL-3.0); human-readable Russian names and the extra
presets are generated here for Zapret TV.
"""
import json
import re
import shlex
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "_ref" / "ByeByeDPI" / "app" / "src" / "main" / "assets" / "proxytest_strategies.list"
OUT = ROOT / "app" / "src" / "main" / "assets" / "strategies.json"


def pretty_pos(value: str) -> str:
    m = re.match(r"^(-?\d+(?::\d+:\d+)?)(?:\+([a-z]+))?$", value)
    if not m:
        return value
    base, flags = m.groups()
    extras = []
    if flags:
        if "s" in flags:
            extras.append("SNI")
        if "h" in flags:
            extras.append("Host")
        if "m" in flags:
            extras.append("сер.")
        if "e" in flags:
            extras.append("конец")
        if "n" in flags:
            extras.append("0")
    return base + ("+" + "/".join(extras) if extras else "")


def tokenize(argstr: str):
    return shlex.split(argstr.replace("\\", "\\\\"))


def describe(argstr: str) -> str:
    toks = tokenize(argstr)
    parts = []
    i = 0
    auto = False
    while i < len(toks):
        t = toks[i]
        i += 1
        if t == "-A":
            auto = True
            continue
        if not t.startswith("-") or len(t) < 2:
            continue
        key = t[1]
        val = t[2:]
        if key == "A":
            auto = True
            continue
        if not val and key in "sdoqfrtnMKelOCVjIuWTL":
            val = toks[i] if i < len(toks) else ""
            i += 1
        if key == "s":
            parts.append("Split " + pretty_pos(val))
        elif key == "d":
            parts.append("Disorder " + pretty_pos(val))
        elif key == "o":
            parts.append("OOB " + pretty_pos(val))
        elif key == "q":
            parts.append("DisOOB " + pretty_pos(val))
        elif key == "f":
            parts.append("Fake " + pretty_pos(val))
        elif key == "r":
            parts.append("TLSrec " + pretty_pos(val))
        elif key == "n":
            parts.append("FakeSNI")
        elif key == "Q":
            parts.append("TLSmod " + val)
        elif key == "t":
            parts.append("TTL " + val)
        elif key == "T":
            parts.append("Timeout " + val)
        elif key == "W":
            parts.append("TLS-timeout " + val)
        elif key == "M":
            parts.append("HTTP-мод")
        elif key == "S":
            parts.append("MD5sig")
        elif key == "m":
            parts.append("TLSminor " + val)
        elif key == "O":
            parts.append("FakeOff " + val)
        elif key == "K":
            parts.append("proto " + val)
        elif key == "e":
            parts.append("OOB-байт")
        elif key == "a":
            pass
        elif key in "RBL":
            pass
        else:
            parts.append(t)
    # deduplicate consecutive / repeated generic labels while keeping order
    seen = []
    for p in parts:
        if p not in seen:
            seen.append(p)
    if not seen:
        seen = ["Базовый"]
    label = " + ".join(seen[:4])
    if len(seen) > 4:
        label += " +…"
    if auto:
        label += " + авто"
    return label


def main():
    if not SRC.is_file():
        raise SystemExit(
            "Missing upstream strategy list. Clone romanvht/ByeByeDPI into _ref/ByeByeDPI first."
        )
    raw = [
        line.strip()
        for line in SRC.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.lstrip().startswith("#")
    ]
    strategies = [
        {
            "id": "flowseal",
            "name": "YouTube: Disorder 1 + TLSrec 3+SNI",
            "args": "-d1 -r3+s -a1",
            "note": "Базовый пресет в духе Flowseal, минимум групп",
        },
        {
            "id": "flowseal-split",
            "name": "YouTube: Split 1 + TLSrec 3+SNI",
            "args": "-s1 -r3+s -a1",
            "note": "Мягкий сплит, помогает при простом DPI",
        },
        {
            "id": "flowseal-disorder-tls",
            "name": "YouTube: Disorder 1 + TLSrec 5+SNI + FakeSNI",
            "args": "-d1 -r5+s -f-1 -n {sni} -Qr -a1",
            "note": "Disorder + подмена SNI в фейковом пакете",
        },
        {
            "id": "byedpi-default",
            "name": "ByeDPI: OOB 1 + TLSrec -5",
            "args": "-o1 -a1 -r-5+se",
            "note": "Команда по умолчанию из ByeByeDPI",
        },
    ]
    seen_args = {item["args"] for item in strategies}
    for idx, line in enumerate(raw, 1):
        # Upstream lists can contain the same command more than once.
        if line in seen_args:
            continue
        seen_args.add(line)
        strategies.append({
            "id": f"s{idx:02d}",
            "name": f"{idx:02d}. {describe(line)}",
            "args": line,
        })
    # Preserve manually curated community and NetFix profiles on regeneration.
    existing = {}
    if OUT.is_file():
        try:
            existing_doc = json.loads(OUT.read_text(encoding="utf-8"))
            existing = {
                item.get("id"): item
                for item in existing_doc.get("strategies", [])
                if isinstance(item, dict) and item.get("id")
            }
        except (OSError, ValueError):
            existing = {}

    generated_ids = {item["id"] for item in strategies}
    generated_args = {item["args"] for item in strategies}
    for strategy_id, item in existing.items():
        args = item.get("args", "")
        if strategy_id in generated_ids or not args or args in generated_args:
            continue
        if strategy_id.startswith(("comm-", "netfix-")):
            strategies.append(item)
            generated_ids.add(strategy_id)
            generated_args.add(args)

    doc = {
        "version": 1,
        "updated": "2026-12-29",
        "sni": "www.google.com",
        "strategies": strategies,
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT} with {len(strategies)} strategies")
    for s in strategies[:12]:
        print(s["id"], "|", s["name"], "|", s["args"])


if __name__ == "__main__":
    main()
