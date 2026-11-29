"""Draws the GameCourier launcher icon (phone with a gamepad -> arrow -> laptop) and writes all sizes.

usage: make_icon.py <res_dir> [forum_png]
"""
import os, sys
from PIL import Image, ImageDraw

S = 800  # drawn large, scaled down for smooth edges
WHITE = (238, 242, 246, 255)
TEAL = (64, 224, 208, 255)
DARK = (16, 24, 36, 255)


def background():
    img = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    bg = Image.new('RGBA', (S, S))
    g = ImageDraw.Draw(bg)
    for y in range(S):
        t = y / (S - 1)
        g.line([(0, y), (S, y)], fill=(int(18 - 8 * t), int(24 + 46 * t), int(38 + 46 * t), 255))
    mask = Image.new('L', (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=170, fill=255)
    img.paste(bg, (0, 0), mask)
    return img


def gamepad(d, cx, cy, w, color, detail):
    h = int(w * 0.56)
    x0, y0 = cx - w // 2, cy - h // 2
    r = h // 2
    d.ellipse([x0, y0 + h * 0.10, x0 + h * 0.95, y0 + h * 1.15], fill=color)
    d.ellipse([x0 + w - h * 0.95, y0 + h * 0.10, x0 + w, y0 + h * 1.15], fill=color)
    d.rounded_rectangle([x0 + h * 0.25, y0, x0 + w - h * 0.25, y0 + h * 0.85], radius=int(r * 0.8), fill=color)
    u = w / 18.0
    lx, ly = x0 + w * 0.29, cy - h * 0.02
    d.rounded_rectangle([lx - 2.3 * u, ly - 0.8 * u, lx + 2.3 * u, ly + 0.8 * u], radius=int(0.4 * u), fill=detail)
    d.rounded_rectangle([lx - 0.8 * u, ly - 2.3 * u, lx + 0.8 * u, ly + 2.3 * u], radius=int(0.4 * u), fill=detail)
    rx, ry = x0 + w * 0.71, cy - h * 0.02
    for dx, dy in ((0, -1.55), (1.55, 0), (0, 1.55), (-1.55, 0)):
        d.ellipse([rx + dx * u - 0.85 * u, ry + dy * u - 0.85 * u, rx + dx * u + 0.85 * u, ry + dy * u + 0.85 * u], fill=detail)


def master():
    img = background()
    d = ImageDraw.Draw(img)
    # phone with a game in it
    d.rounded_rectangle([58, 196, 282, 604], radius=44, outline=WHITE, width=30)
    d.rounded_rectangle([142, 228, 198, 243], radius=7, fill=WHITE)
    gamepad(d, 170, 410, 160, TEAL, DARK)
    # the way to the computer
    d.rounded_rectangle([304, 382, 418, 430], radius=24, fill=TEAL)
    d.polygon([(400, 330), (482, 406), (400, 482)], fill=TEAL)
    # laptop
    d.rounded_rectangle([508, 290, 752, 488], radius=22, outline=WHITE, width=30)
    d.rounded_rectangle([474, 506, 786, 550], radius=22, fill=WHITE)
    return img


DENSITIES = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}

if __name__ == '__main__':
    res = sys.argv[1]
    m = master()
    for name, px in DENSITIES.items():
        d = os.path.join(res, 'mipmap-%s-v4' % name)
        os.makedirs(d, exist_ok=True)
        m.resize((px, px), Image.LANCZOS).save(os.path.join(d, 'ic_launcher.png'), optimize=True)
    if len(sys.argv) > 2:
        m.resize((200, 200), Image.LANCZOS).save(sys.argv[2], optimize=True)
