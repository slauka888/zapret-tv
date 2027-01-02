#!/usr/bin/env python3
"""Builds app assets/strategies.json from the ByeDPIAndroid strategy list.

The strategy option strings are functional parameters collected by the
ByeDPIAndroid project (GPL-3.0); human-readable Russian names and the extra
presets are generated here for Zapret TV.
"""
import json
import re
import shlex
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "_ref" / "ByeDPIAndroid" / "app" / "src" / "main" / "assets" / "proxytest_strategies.list"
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
    raw = [l.strip() for l in SRC.read_text(encoding="utf-8").splitlines() if l.strip()]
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
            "note": "Команда по умолчанию из ByeDPIAndroid",
        },
        {
            "id": "direct",
            "name": "Прямое подключение (без desync)",
            "args": "-R 99",
            "note": "Прокси без модификации пакетов. Полезна, если провайдер не режет TLS, а проблема только в DNS или в выбранной стратегии.",
        },
        {
            "id": "comm-393-blues",
            "name": "Сообщество: YouTube (blues-alex, byedpi#393)",
            "args": "-o1 -d3 -s8 -s8+s -o30+s -r26+s -T5 -At -X -b 65536",
            "note": "Рабочая стратегия для googlevideo из hufrea/byedpi#393; -X отключает IPv6, -b увеличивает буфер.",
        },
        {
            "id": "comm-393-glitch",
            "name": "Сообщество: YouTube (former-glitch, byedpi#393)",
            "args": "-o1 -r-5+se -a1 -At,r,s -d1 -n google.com -Qr -f-1 -a1",
            "note": "Из hufrea/byedpi#393.",
        },
        {
            "id": "comm-393-md5",
            "name": "Сообщество: YouTube (byedpi#393, MD5sig)",
            "args": "-d1 -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -r1+s -S -a1 -As -d1 -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -S -a1",
            "note": "Из hufrea/byedpi#393; использует -S (TCP MD5sig), поддерживается только на Linux/Android.",
        },
        {
            "id": "comm-yt-vasya",
            "name": "Сообщество: YouTube (vasya197635-collab, Beeline)",
            "args": "-s1 -q1 -f-1 -r1+s -d1+s -o1 -s29+s -a1",
            "note": "Из byedpi#432. Упрощённая версия без Linux-only флагов.",
        },
        {
            "id": "netfix-mobile",
            "name": "NetFix Mobile: Мобильные операторы (МегаФон, Т2, Билайн)",
            "args": "-U -d1 -d3+s -s6+s -s9+s -r1+s -t5 -f-1 -n www.google.com -At,r,s",
            "note": "Из Google AI/NetFix. Отключает QUIC, режет SNI на 3-байтовые фрагменты, кидает фейк с TTL=5.",
        },
        {
            "id": "comm-yt-taforever",
            "name": "Сообщество: YouTube (TAforever, Ростелеком СПб)",
            "args": "-Kt,h -n youtube.com -d1 -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -t15 -b4500 -r1+s -Mh,d -a1",
            "note": "Из byedpi#432. DNS 1.1.1.1 / 8.8.8.8. Может быть с подвисаниями видео.",
        },
        {
            "id": "comm-yt-deluxe",
            "name": "Сообщество: YouTube (Deluxe8135, Ростелеком)",
            "args": "-d1 -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -r1+s -a1",
            "note": "Из byedpi#432. DNS 8.8.8.8. Может быть с подвисаниями.",
        },
        {
            "id": "netfix-wired",
            "name": "NetFix: Проводной ШПД (Ростелеком, МГТС) Stateful DPI",
            "args": "-U -o1 -d1 -s0+s -d3+s -s6+s -s12+s -t8 -f-1 -n ya.ru -At,r,s",
            "note": "Из Google AI/NetFix. OOB-байт, глубокая фрагментация SNI, TTL=8.",
        },
        {
            "id": "netfix-safe",
            "name": "NetFix: Чистый disorder + мелкий split (без фейков)",
            "args": "-U -a1 -An -d1 -s0+s -d3+s -s6+s -s12+s -s18+s -At,r,s",
            "note": "Из Google AI/NetFix. Безопасно проходит через строгие NAT мобильных сетей.",
        },
        {
            "id": "comm-yt-serg",
            "name": "Сообщество: YouTube (serg-razuvaev, Ростелеком)",
            "args": "-Kt,h -s443+s -d443+s -a1",
            "note": "Из byedpi#432. DNS 1.1.1.1.",
        },
        {
            "id": "comm-google-fake",
            "name": "Сообщество: Fake SNI google.com + TTL 5",
            "args": "-f64+se -t5 -n google.com -a1",
            "note": "Из byedpi#432 (vasya). Подменяет SNI в фейке на google.com.",
        },
    ]
    for idx, line in enumerate(raw, 1):
        strategies.append({
            "id": f"s{idx:02d}",
            "name": f"{idx:02d}. {describe(line)}",
            "args": line,
        })
    doc = {
        "version": 1,
        "updated": "2027-01-02",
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
