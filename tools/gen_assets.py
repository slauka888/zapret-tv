#!/usr/bin/env python3
"""Generates launcher icon PNGs and the Android TV banner."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app" / "src" / "main" / "res"
FONT_BOLD = r"C:\Windows\Fonts\segoeuib.ttf"
FONT_SEMI = r"C:\Windows\Fonts\seguisb.ttf"
FONT_REG = r"C:\Windows\Fonts\segoeui.ttf"
FONT_MONO = r"C:\Windows\Fonts\consolab.ttf"

ACCENT = (46, 230, 166, 255)
ACCENT2 = (79, 140, 255, 255)
BG0 = (6, 10, 19)
BG1 = (12, 26, 46)


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def gradient(w, h, c0, c1, diagonal=True):
    img = Image.new("RGB", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            t = (x / max(1, w - 1) * 0.65 + y / max(1, h - 1) * 0.35) if diagonal else (y / max(1, h - 1))
            px[x, y] = lerp(c0, c1, t)
    return img


def shield_points(cx, cy, w, h):
    # stylised shield polygon
    top = cy - h / 2
    bottom = cy + h / 2
    left = cx - w / 2
    right = cx + w / 2
    return [
        (cx, top - h * 0.04),
        (right, top + h * 0.10),
        (right, cy + h * 0.08),
        (cx + w * 0.30, bottom - h * 0.16),
        (cx, bottom),
        (cx - w * 0.30, bottom - h * 0.16),
        (left, cy + h * 0.08),
        (left, top + h * 0.10),
    ]


def draw_bolt(draw, cx, cy, scale, color):
    pts = [
        (0.10, -0.58), (-0.32, 0.02), (-0.05, 0.02), (-0.16, 0.58),
        (0.34, -0.10), (0.06, -0.10), (0.22, -0.58),
    ]
    poly = [(cx + x * scale, cy + y * scale) for x, y in pts]
    draw.polygon(poly, fill=color)


def make_icon(size, round_icon=False):
    ss = 4
    S = size * ss
    img = gradient(S, S, (10, 20, 36), (15, 43, 66))
    # glow
    glow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([S * 0.08, S * 0.05, S * 0.92, S * 0.95], fill=(46, 230, 166, 55))
    glow = glow.filter(ImageFilter.GaussianBlur(S * 0.12))
    img = Image.alpha_composite(img.convert("RGBA"), glow)
    d = ImageDraw.Draw(img)
    # shield gradient
    shield_mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(shield_mask)
    pts = shield_points(S * 0.5, S * 0.5, S * 0.56, S * 0.66)
    md.polygon(pts, fill=255)
    grad = Image.new("RGBA", (S, S))
    gp = grad.load()
    for y in range(S):
        for x in range(S):
            t = (x + y) / (2 * S)
            gp[x, y] = (*lerp((46, 230, 166), (56, 160, 255), t), 255)
    img.paste(grad, (0, 0), shield_mask)
    d = ImageDraw.Draw(img)
    # inner dark shield
    inner = shield_points(S * 0.5, S * 0.5, S * 0.44, S * 0.54)
    d.polygon(inner, fill=(8, 16, 28, 255))
    draw_bolt(d, S * 0.5, S * 0.5, S * 0.36, ACCENT)
    img = img.resize((size, size), Image.LANCZOS)
    if round_icon:
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse([0, 0, size - 1, size - 1], fill=255)
        out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        out.paste(img, (0, 0), mask)
        return out
    # rounded corners
    mask = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, size * 4 - 1, size * 4 - 1], radius=int(size * 4 * 0.22), fill=255)
    mask = mask.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def make_banner():
    W, H = 1280, 720
    img = gradient(W, H, BG0, BG1).convert("RGBA")
    # subtle diagonal bands
    overlay = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    for x in range(-H, W, 90):
        od.polygon([(x, H), (x + 46, H), (x + 46 + 260, 0), (x + 260, 0)], fill=(255, 255, 255, 5))
    img = Image.alpha_composite(img, overlay)
    # glows
    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([780, 30, 1420, 690], fill=(46, 230, 166, 70))
    gd.ellipse([980, 60, 1340, 420], fill=(79, 140, 255, 70))
    glow = glow.filter(ImageFilter.GaussianBlur(110))
    img = Image.alpha_composite(img, glow)
    d = ImageDraw.Draw(img)

    # grid dots
    for y in range(40, H, 36):
        for x in range(40, W, 36):
            d.ellipse([x, y, x + 2, y + 2], fill=(255, 255, 255, 16))

    # Right emblem: large shield + bolt
    cx, cy, sw, sh = 1010, 350, 370, 430
    shield_glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sgd = ImageDraw.Draw(shield_glow)
    sgd.polygon(shield_points(cx, cy, sw + 26, sh + 26), fill=(46, 230, 166, 120))
    shield_glow = shield_glow.filter(ImageFilter.GaussianBlur(30))
    img = Image.alpha_composite(img, shield_glow)
    d = ImageDraw.Draw(img)
    d.polygon(shield_points(cx, cy, sw, sh), fill=(10, 24, 38, 255), outline=ACCENT, width=10)
    # gradient fill inside shield
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).polygon(shield_points(cx, cy, sw - 26, sh - 26), fill=255)
    grad = Image.new("RGBA", (W, H), (12, 34, 54, 255))
    gp = grad.load()
    for y in range(H):
        t = max(0.0, min(1.0, (y - 120) / 450))
        col = (*lerp((22, 76, 98), (10, 24, 44), t), 255)
        for x in range(W):
            gp[x, y] = col
    img.paste(grad, (0, 0), mask)
    d = ImageDraw.Draw(img)
    draw_bolt(d, cx + 6, cy - 4, 430, ACCENT)
    # accent slash behind
    d.line([(842, 120), (842, 600)], fill=(46, 230, 166, 90), width=3)

    # Text block
    f_brand = ImageFont.truetype(FONT_BOLD, 148)
    f_tv = ImageFont.truetype(FONT_BOLD, 148)
    f_tag = ImageFont.truetype(FONT_SEMI, 40)
    f_chip = ImageFont.truetype(FONT_SEMI, 30)
    f_small = ImageFont.truetype(FONT_REG, 25)
    f_micro = ImageFont.truetype(FONT_MONO, 22)

    x0 = 78
    d.text((x0, 118), "ZAPRET", font=f_brand, fill=(244, 248, 255, 255))
    w_zap = d.textlength("ZAPRET", font=f_brand)
    d.text((x0 + w_zap + 24, 118), "TV", font=f_tv, fill=ACCENT)
    d.text((x0 + 6, 302), "DPI-обход для Android TV", font=f_tag, fill=(169, 186, 210, 255))
    d.text((x0 + 6, 358), "YouTube, Discord, Telegram и другие сервисы", font=f_small, fill=(130, 148, 176, 255))

    # chips
    chips = [("YouTube", ACCENT), ("Discord", ACCENT2), ("Telegram", (84, 190, 255, 255)), ("+ свои сервисы", (255, 190, 70, 255))]
    cx0 = x0 + 6
    cy0 = 438
    for label, col in chips:
        tw = d.textlength(label, font=f_chip)
        pad = 24
        w = int(tw + pad * 2)
        d.rounded_rectangle([cx0, cy0, cx0 + w, cy0 + 58], radius=29, fill=(14, 28, 46, 235), outline=col, width=2)
        d.text((cx0 + pad, cy0 + 11), label, font=f_chip, fill=(235, 243, 252, 255))
        cx0 += w + 16

    # bottom line
    d.rounded_rectangle([x0 + 6, 590, x0 + 480, 640], radius=12, fill=(10, 22, 38, 220), outline=(36, 58, 84, 255), width=2)
    d.ellipse([x0 + 24, 606, x0 + 42, 624], fill=ACCENT)
    d.text((x0 + 56, 601), "ByeDPI • hev-socks5-tunnel • без root", font=f_micro, fill=(152, 172, 198, 255))

    out = img.convert("RGB")
    dest = RES / "drawable-nodpi" / "banner.png"
    dest.parent.mkdir(parents=True, exist_ok=True)
    out.save(dest, "PNG", optimize=True)
    print("banner", dest, dest.stat().st_size)


def main():
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for name, size in dens.items():
        folder = RES / ("mipmap-" + name)
        folder.mkdir(parents=True, exist_ok=True)
        make_icon(size, False).save(folder / "ic_launcher.png", "PNG")
        make_icon(size, True).save(folder / "ic_launcher_round.png", "PNG")
    # 512 play store icon
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)
    make_icon(512, False).save(dist / "icon-512.png", "PNG")
    make_banner()


if __name__ == "__main__":
    main()
