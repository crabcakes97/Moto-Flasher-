#!/usr/bin/env python3
# Cursed Moto M launcher icon (2.0.26, Kyle: "icon should be cursed moto m").
# Batwing M silhouette, visibly wrong: drooping right wing, off-centre
# valley, shear skew, RGB split, horizontal glitch slices, melt drips,
# a dark crack. Neon theme colours on the app's near-black #07040C.
# Renders legacy PNGs at all densities + round variants + the 432px
# adaptive foreground PNG. The adaptive vector foreground is written
# separately (res/drawable/ic_launcher_foreground.xml).
import math
import os
import random

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "res")
BG = (7, 4, 12, 255)
S = 1024  # render size

random.seed(20261206)


def cubic(p0, p1, p2, p3, n=24):
    pts = []
    for i in range(n + 1):
        t = i / n
        mt = 1 - t
        x = mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0]
        y = mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]
        pts.append((x, y))
    return pts


def m_silhouette(size):
    """Cursed batwing M outline, in a `size` x `size` box (M centred,
    roughly the adaptive safe zone). Returns polygon points."""
    u = size / 108.0

    def P(x, y):
        # Scale up around the centre so the M fills the frame.
        return ((54 + (x - 54) * 1.18) * u, (54 + (y - 54) * 1.18) * u)

    pts = []
    # Bottom-left foot -> up the left outer wing (bulging batwing curve)
    pts += cubic(P(29, 74), P(22, 58), P(23, 40), P(31, 27))     # left wing outer, tall peak
    # Left peak tip hook (slight outward kink)
    pts += [P(34, 30)]
    # Inner slope down to the valley (off-centre right, too deep)
    pts += cubic(P(34, 30), P(44, 38), P(52, 46), P(58, 55))
    # Up to the right peak (drooping: much lower than the left)
    pts += cubic(P(58, 55), P(66, 47), P(72, 41), P(77, 37))
    # Right outer wing down (bulge sags lower)
    pts += cubic(P(77, 37), P(85, 47), P(85, 63), P(79, 81))     # right foot lower
    # Bottom edge in to the notch (off-centre)
    pts += cubic(P(79, 81), P(70, 72), P(63, 67), P(57, 64))
    # Bottom edge back out to the left foot
    pts += cubic(P(57, 64), P(47, 68), P(37, 71), P(29, 74))
    return pts


def gradient_fill(mask):
    """Vertical neon gradient (magenta -> purple -> cyan) clipped by mask."""
    w, h = mask.size
    grad = Image.new("RGB", (1, h))
    stops = [(0.0, (255, 46, 136)), (0.45, (157, 77, 255)), (1.0, (0, 229, 255))]
    for y in range(h):
        t = y / max(h - 1, 1)
        for i in range(len(stops) - 1):
            t0, c0 = stops[i]
            t1, c1 = stops[i + 1]
            if t0 <= t <= t1:
                f = (t - t0) / (t1 - t0)
                grad.putpixel((0, y), tuple(int(c0[k] + (c1[k] - c0[k]) * f) for k in range(3)))
                break
    grad = grad.resize((w, h))
    out = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    out.paste(grad, (0, 0), mask)
    return out


def render_m_layer(size):
    """The cursed M on transparency, full glitch treatment."""
    mask = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(mask)
    d.polygon(m_silhouette(size), fill=255)
    layer = gradient_fill(mask)

    # Melt drips: rounded drips hanging off the bottom edge of the feet.
    u = size / 108.0
    dd = ImageDraw.Draw(layer)
    drips = [(26, 76, 8), (42, 72, 4), (81, 84, 10), (68, 74, 5)]
    for (x, y, length) in drips:
        x0, y0 = x * u, y * u
        wdt = 2.2 * u
        dd.rounded_rectangle([x0, y0 - 2 * u, x0 + wdt, y0 + length * u], radius=wdt / 2, fill=(0, 229, 255, 255))

    # Shear skew (top leans left).
    layer = layer.transform(
        (size, size), Image.AFFINE, (1, 0.07, -0.07 * size * 0.5, 0, 1, 0),
        resample=Image.BILINEAR,
    )

    # RGB channel split.
    r, g, b, a = layer.split()
    shift = max(2, size // 170)
    r = r.transform((size, size), Image.AFFINE, (1, 0, -shift, 0, 1, 0))
    b = b.transform((size, size), Image.AFFINE, (1, 0, shift, 0, 1, 0))
    layer = Image.merge("RGBA", (r, g, b, a))

    # Horizontal glitch slices: shift a couple of bands sideways.
    for _ in range(2):
        y0 = random.randint(int(size * 0.3), int(size * 0.7))
        bh = random.randint(size // 70, size // 40)
        dx = random.choice([-1, 1]) * random.randint(size // 140, size // 70)
        band = layer.crop((0, y0, size, y0 + bh))
        layer.paste(band, (dx, y0))

    return layer


def square_icon(size):
    img = Image.new("RGBA", (size, size), BG)
    m = render_m_layer(size)
    # Soft glow behind the M.
    glow = m.filter(ImageFilter.GaussianBlur(size // 40 + 1))
    img.alpha_composite(glow)
    img.alpha_composite(m)
    return img


def round_icon(size):
    img = square_icon(size)
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, size - 1, size - 1], fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def foreground_png(size):
    # Adaptive foreground raster: M only, on transparency.
    m = render_m_layer(size)
    glow = m.filter(ImageFilter.GaussianBlur(size // 40 + 1))
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.alpha_composite(glow)
    out.alpha_composite(m)
    return out


DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}

big_sq = square_icon(S)
big_rd = round_icon(S)
for name, px in DENSITIES.items():
    d = os.path.join(RES, f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    big_sq.resize((px, px), Image.LANCZOS).save(os.path.join(d, "ic_launcher.png"))
    big_rd.resize((px, px), Image.LANCZOS).save(os.path.join(d, "ic_launcher_round.png"))
    print(f"mipmap-{name}: {px}px square + round")

foreground_png(432).save(os.path.join(RES, "mipmap-xxxhdpi", "ic_launcher_foreground.png"))
print("mipmap-xxxhdpi: 432px foreground")
print("done")
