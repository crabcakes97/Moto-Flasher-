#!/usr/bin/env python3
"""Moto Flasher 2.0.15 launcher icon renderer.

Design: near-black background (#07040C, the app's neon page bg) with a
neon magenta lightning bolt (#FF2E88, the title-bar bolt colour) and a
soft magenta glow. Angular bolt, drawn only — no emoji.

Renders legacy mipmap PNGs (square + round) at all densities and the
xxxhdpi adaptive foreground PNG (transparent, bolt in the safe zone).
Supersampled 4x then downscaled for clean edges.
"""
import os
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.expanduser("~/workspace/moto-flasher-remake")
BG = (7, 4, 12, 255)            # #07040C
BOLT = (255, 46, 136, 255)      # #FF2E88
GLOW = (255, 46, 136, 150)

# Bolt polygon in unit coordinates (matches the vector drawable /108).
BOLT_PTS = [
    (60 / 108, 22 / 108),
    (38 / 108, 56 / 108),
    (50 / 108, 56 / 108),
    (44 / 108, 86 / 108),
    (70 / 108, 50 / 108),
    (56 / 108, 50 / 108),
]

SS = 4  # supersampling factor


def render(size, with_bg=True, round_mask=False):
    big = size * SS
    img = Image.new("RGBA", (big, big), BG if with_bg else (0, 0, 0, 0))
    pts = [(x * big, y * big) for x, y in BOLT_PTS]

    # glow layer: translucent bolt, blurred
    glow = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.polygon(pts, fill=GLOW)
    glow = glow.filter(ImageFilter.GaussianBlur(big * 0.035))
    img.alpha_composite(glow)

    # bolt
    d = ImageDraw.Draw(img)
    d.polygon(pts, fill=BOLT)

    if round_mask:
        mask = Image.new("L", (big, big), 0)
        md = ImageDraw.Draw(mask)
        md.ellipse([0, 0, big - 1, big - 1], fill=255)
        out = Image.new("RGBA", (big, big), (0, 0, 0, 0))
        out.paste(img, (0, 0), mask)
        img = out

    return img.resize((size, size), Image.LANCZOS)


DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}

for name, px in DENSITIES.items():
    folder = os.path.join(ROOT, "res", f"mipmap-{name}")
    os.makedirs(folder, exist_ok=True)
    render(px, with_bg=True).save(os.path.join(folder, "ic_launcher.png"))
    render(px, with_bg=True, round_mask=True).save(os.path.join(folder, "ic_launcher_round.png"))
    print(f"{name}: {px}px square + round")

# adaptive foreground PNG (legacy reference, transparent bg, 432px)
fg = render(432, with_bg=False)
fg.save(os.path.join(ROOT, "res", "mipmap-xxxhdpi", "ic_launcher_foreground.png"))
print("foreground: 432px transparent")

# preview strip for the build notes (not shipped in the APK)
prev = Image.new("RGBA", (192 * 3 + 32, 192 + 16), (40, 40, 48, 255))
for i, px in enumerate([48, 96, 192]):
    im = render(px, with_bg=True).resize((192, 192), Image.NEAREST)
    prev.paste(im, (8 + i * (192 + 8), 8))
prev.save("/tmp/icon_preview.png")
print("preview -> /tmp/icon_preview.png")
