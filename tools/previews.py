#!/usr/bin/env python3
"""Картинки-превью виджетов для окна выбора виджетов (лаунчер, LockStar и др.).
Рисует круги так же, как GaugeArt (те же пропорции и цвета), и кладёт PNG в app/src/main/res/drawable-nodpi.
Запуск: python3 tools/previews.py   (нужен rsvg-convert)
"""
import math, pathlib, subprocess

root = pathlib.Path(__file__).resolve().parent.parent
out = root / "app/src/main/res/drawable-nodpi"
out.mkdir(parents=True, exist_ok=True)

BG, TRACK = "#1E2024", "#3A3D44"
GREEN, YELLOW, RED = "#30A46C", "#F5C524", "#E5484D"
TEMP = "#B8BEC8"
FONT = "Roboto, sans-serif"

ICONS = {
    "phone": [("M17,1.01L7,1c-1.1,0 -2,0.9 -2,2v18c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-1.99 -2,-1.99zM17,19H7V5h10v14z", 1, "nonzero")],
    "fold": [("M1.8,3.2L11.3,5.2L11.3,20.2L1.8,21.6ZM2.9,4.5L10.2,6.5L10.2,18.9L2.9,20.3Z", 1, "evenodd"),
             ("M2.9,4.5L10.2,6.5L10.2,18.9L2.9,20.3Z", .30, "nonzero"),
             ("M12.7,5.2L22.2,3.2L22.2,21.6L12.7,20.2ZM13.8,6.5L21.1,4.5L21.1,20.3L13.8,18.9Z", 1, "evenodd"),
             ("M13.8,6.5L21.1,4.5L21.1,20.3L13.8,18.9Z", .44, "nonzero"),
             ("M11.95,4.6h0.1a0.7,0.7 0 0 1 0.7,0.7v14.8a0.7,0.7 0 0 1 -0.7,0.7h-0.1a0.7,0.7 0 0 1 -0.7,-0.7V5.3a0.7,0.7 0 0 1 0.7,-0.7z", 1, "nonzero")],
    "tab": [("M3,4.5h18a2,2 0 0 1 2,2v11a2,2 0 0 1 -2,2H3a2,2 0 0 1 -2,-2v-11a2,2 0 0 1 2,-2zM2.6,6.1v11.8h18.8V6.1zM11.55,5.3a0.45,0.45 0 1 0 0.9,0a0.45,0.45 0 1 0 -0.9,0z", 1, "evenodd"),
            ("M2.6,6.1h18.8v11.8h-18.8z", .30, "nonzero")],
    "watch": [("M20,12c0,-2.54 -1.19,-4.81 -3.04,-6.27L16,0H8L7.05,5.73C5.19,7.19 4,9.45 4,12s1.19,4.81 3.05,6.27L8,24h8l0.96,-5.73C18.81,16.81 20,14.54 20,12zM6,12c0,-3.31 2.69,-6 6,-6s6,2.69 6,6 -2.69,6 -6,6 -6,-2.69 -6,-6z", 1, "nonzero")],
    "car": [("M18.92,6.01C18.72,5.42 18.16,5 17.5,5h-11c-0.66,0 -1.21,0.42 -1.42,1.01L3,12v8c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-1h12v1c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-8l-2.08,-5.99zM6.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,13 6.5,13s1.5,0.67 1.5,1.5S7.33,16 6.5,16zM17.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM5,11l1.5,-4.5h11L19,11H5z", 1, "nonzero")],
    "fuel": [("M19.77,7.23l0.01,-0.01 -3.72,-3.72L15,4.56l2.11,2.11c-0.94,0.36 -1.61,1.26 -1.61,2.33 0,1.38 1.12,2.5 2.5,2.5 0.36,0 0.69,-0.08 1,-0.21v7.21c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V14c0,-1.1 -0.9,-2 -2,-2h-1V5c0,-1.1 -0.9,-2 -2,-2H6c-1.1,0 -2,0.9 -2,2v16h10v-7.5h1.5v5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V9c0,-0.69 -0.28,-1.32 -0.73,-1.77zM12,10H6V5h6v5zM18,10c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1z", 1, "nonzero")],
    "headset": [("M12,1c-4.97,0 -9,4.03 -9,9v7c0,1.66 1.34,3 3,3h3v-8H5v-2c0,-3.87 3.13,-7 7,-7s7,3.13 7,7v2h-4v8h3c1.66,0 3,-1.34 3,-3v-7c0,-4.97 -4.03,-9 -9,-9z", 1, "nonzero")],
}

# Пример устройств: (иконка, заряд, температура, зарядка)
DEV = [("fold", 88, 31, False), ("watch", 100, 30, False), ("car", 64, None, False),
       ("phone", 72, 29, True), ("tab", 54, 27, False), ("fuel", 40, None, False),
       ("headset", 80, None, False), ("phone", 23, 33, False), ("watch", 12, 34, True),
       ("fold", 47, 39, False), ("tab", 91, 26, False), ("car", 30, None, True)]


def col(p): return RED if p <= 15 else YELLOW if p <= 30 else GREEN


def arc(cx, cy, r, a0, sw):
    a1 = a0 + sw
    x0, y0 = cx + r * math.cos(math.radians(a0)), cy + r * math.sin(math.radians(a0))
    x1, y1 = cx + r * math.cos(math.radians(a1)), cy + r * math.sin(math.radians(a1))
    return f"M{x0:.2f},{y0:.2f} A{r:.2f},{r:.2f} 0 {1 if sw > 180 else 0} 1 {x1:.2f},{y1:.2f}"


def gauge(cx, cy, d, icon, pct, temp, charging):
    s = []
    stroke = d * 0.12; rad = d / 2 - stroke / 2
    top = cy - d * 0.5 + stroke / 2 - d * 0.04
    ocy = top + rad
    has_t = temp is not None
    t_size = d * 0.19 * 1.1
    gap = 0
    if has_t:
        half = len(f"{temp}°") * t_size * 0.29 + stroke / 2 + d * 0.03
        gap = max(60, min(130, 2 * math.degrees(math.asin(min(half / rad, .95)))))
    segs = [(135, 135 - gap / 2), (270 + gap / 2, 135 - gap / 2)] if has_t else [(135, 270)]
    for a0, sw in segs:
        s.append(f'<path d="{arc(cx, ocy, rad, a0, sw)}" stroke="{TRACK}" stroke-width="{stroke:.2f}" fill="none" stroke-linecap="round"/>')
    left = (270 - gap) * pct / 100
    for a0, sw in segs:
        f = min(sw, left)
        if f > .1:
            s.append(f'<path d="{arc(cx, ocy, rad, a0, f)}" stroke="{col(pct)}" stroke-width="{stroke:.2f}" fill="none" stroke-linecap="round"/>')
        left -= f
    sz = d * 0.30
    ix = cx - sz / 2; iy = ocy - sz / 2 - (-d * 0.01 if has_t else d * 0.02)
    for p, a, rule in ICONS[icon]:
        s.append(f'<path transform="translate({ix:.2f},{iy:.2f}) scale({sz / 24:.4f})" d="{p}" fill="#FFFFFF" fill-opacity="{a}" fill-rule="{rule}"/>')
    if icon == "car":
        k = sz / 24
        pts = [(13.5, 3), (7.5, 13), (11.5, 13), (10, 21), (16.5, 10.5), (12.5, 10.5)]
        pd = "M" + " L".join(f"{ix + x * k:.2f},{iy + y * k:.2f}" for x, y in pts) + "Z"
        s.append(f'<path d="{pd}" fill="#FFFFFF" stroke="{BG}" stroke-width="{1.6 * k:.2f}" stroke-linejoin="round"/>')
    n_size = d * (0.24 if has_t else 0.30) * 0.9
    ny = top + 2 * rad + d * (0.04 if has_t else 0.06)
    s.append(f'<text x="{cx:.2f}" y="{ny:.2f}" font-family="{FONT}" font-size="{n_size:.2f}" fill="#FFFFFF" text-anchor="middle">{pct}</text>')
    if charging:
        bh = n_size * 0.7; bw = bh * 0.6
        bx = cx - len(str(pct)) * n_size * 0.28 - d * 0.03 - bw; by = ny - bh * 1.05
        pts = [(.65, 0), (0, .58), (.45, .58), (.30, 1), (1, .38), (.55, .38)]
        pd = "M" + " L".join(f"{bx + x * bw:.2f},{by + y * bh:.2f}" for x, y in pts) + "Z"
        s.append(f'<path d="{pd}" fill="#FFFFFF"/>')
    if has_t:
        s.append(f'<text x="{cx:.2f}" y="{top + t_size * 0.36:.2f}" font-family="{FONT}" font-size="{t_size:.2f}" fill="{TEMP}" text-anchor="middle">{temp}°</text>')
    return "\n".join(s)


def circles(name, cols, rows, w, h):
    """Та же сетка, что ArcRenderer.grid: поля 0.30d/0.12d, место 1.30d × 1.17d, круг занимает место."""
    dia = min((w / cols) / (1.30 + 0.60 / cols), (h / rows) / (1.17 + 0.24 / rows))
    pad_x, pad_y = dia * 0.30, dia * 0.12
    cw, ch = (w - 2 * pad_x) / cols, (h - 2 * pad_y) / rows
    d = min(cw * 0.82, ch * 0.86)
    r = min(h / 2, 80) if rows == 1 else min(56, h * 0.14)
    body = [f'<rect width="{w}" height="{h}" rx="{r:.1f}" fill="{BG}"/>']
    for i in range(cols * rows):
        icon, pct, t, ch_ = DEV[i % len(DEV)]
        body.append(gauge(pad_x + cw * (i % cols) + cw / 2, pad_y + ch * (i // cols) + ch / 2, d, icon, pct, t, ch_))
    render(name, w, h, body)


def listing(name, w, h):
    body = [f'<rect width="{w}" height="{h}" rx="40" fill="#14181F"/>',
            f'<text x="24" y="40" font-family="{FONT}" font-size="26" font-weight="bold" fill="#FFFFFF">Батареи</text>',
            f'<text x="{w - 24}" y="40" font-family="{FONT}" font-size="22" fill="#A0A8B5" text-anchor="end">22:40</text>']
    rows = [("fold", "Z Fold 8", 88, 31), ("phone", "S23 Ultra", 72, 29), ("watch", "Часы", 100, 30), ("car", "Geely · заряд", 64, None)]
    y = 62
    for icon, label, pct, t in rows:
        for p, a, rule in ICONS[icon]:
            body.append(f'<path transform="translate(24,{y}) scale({28 / 24:.4f})" d="{p}" fill="#A0A8B5" fill-opacity="{a}" fill-rule="{rule}"/>')
        body.append(f'<text x="62" y="{y + 22}" font-family="{FONT}" font-size="24" fill="#D0D5DD">{label}</text>')
        if t is not None:
            body.append(f'<text x="{w - 110}" y="{y + 22}" font-family="{FONT}" font-size="24" fill="#A0A8B5" text-anchor="end">{t}°</text>')
        body.append(f'<text x="{w - 24}" y="{y + 22}" font-family="{FONT}" font-size="26" font-weight="bold" fill="#FFFFFF" text-anchor="end">{pct}%</text>')
        body.append(f'<rect x="24" y="{y + 34}" width="{w - 48}" height="10" rx="5" fill="#2A303B"/>')
        body.append(f'<rect x="24" y="{y + 34}" width="{(w - 48) * pct / 100:.1f}" height="10" rx="5" fill="{col(pct)}"/>')
        y += 62
    render(name, w, h, body)


def render(name, w, h, body):
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}">' + "\n".join(body) + "</svg>"
    src = out / f"{name}.svg"
    src.write_text(svg)
    subprocess.run(["rsvg-convert", "-o", str(out / f"{name}.png"), str(src)], check=True)
    src.unlink()


circles("preview_circles_2x1", 3, 1, 440, 170)
circles("preview_circles_2x2", 3, 2, 440, 330)
circles("preview_circles_4x1", 6, 1, 880, 170)
circles("preview_circles_4x2", 6, 2, 880, 330)
circles("preview_circles_line", 7, 1, 960, 140)
listing("preview_list", 880, 330)
print("ok", sorted(p.name for p in out.glob("preview_*.png")))
