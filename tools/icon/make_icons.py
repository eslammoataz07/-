# usage: python make_icons.py 5934.png <app/src/main/res>
import sys, os
import numpy as np
from PIL import Image, ImageFilter

src, res = sys.argv[1], sys.argv[2]
im = Image.open(src).convert("RGB")
a = np.array(im).astype(float)
H, W = a.shape[:2]

# --- 1) the PNG has NO transparency: white margin + white corners around the rounded square.
white = a.min(axis=2) >= 225
def left_run(w):
    nz = ~w
    first = np.where(nz.any(axis=1), nz.argmax(axis=1), w.shape[1])
    return np.arange(w.shape[1])[None, :] < first[:, None]
outside = left_run(white) | left_run(white[:, ::-1])[:, ::-1]

# anti-aliased edge: un-matte the 2px band against white
band = (np.array(Image.fromarray((outside * 255).astype("uint8")).filter(ImageFilter.MaxFilter(5))) > 0) & ~outside
alpha = np.where(outside, 0.0, 1.0)
ab = np.clip((255 - a[:, :, 0]) / (255 - 10.0), 0, 1)
alpha[band] = ab[band]
rgb = a.copy()
for c in range(3):
    ch = rgb[:, :, c]
    ch[band] = np.clip((a[:, :, c][band] - (1 - ab[band]) * 255) / np.maximum(ab[band], 0.05), 0, 255)
rgba = np.dstack([rgb, alpha * 255]).astype("uint8")
ys, xs = np.where(~outside)
x0, y0, x1, y1 = xs.min(), ys.min(), xs.max() + 1, ys.max() + 1
sq = Image.fromarray(rgba, "RGBA").crop((x0, y0, x1, y1))
side = max(sq.size)
canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
canvas.paste(sq, ((side - sq.width) // 2, (side - sq.height) // 2))
logo = canvas                                   # rounded square, transparent corners

def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True)

# --- 2) in-app logo + legacy launcher icons (API 24-25)
save(logo.resize((512, 512), Image.LANCZOS), f"{res}/drawable-nodpi/app_logo.png")
for d, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
    save(logo.resize((px, px), Image.LANCZOS), f"{res}/mipmap-{d}/ic_launcher.png")

# --- 3) adaptive icon (108dp canvas = 432px): artwork must sit inside the ~66-72dp safe circle
art = (~outside) & ((a[:, :, 0] > 110) | (a[:, :, 1] > 130) | (a[:, :, 2] > 170))
rim = np.array(Image.fromarray((outside * 255).astype("uint8")).filter(ImageFilter.MaxFilter(81))) > 0
art &= ~rim
ays, axs = np.where(art)
ax0, ay0, ax1, ay1 = axs.min(), ays.min(), axs.max() + 1, ays.max() + 1
cx, cy = (ax0 + ax1) / 2, (ay0 + ay1) / 2
r_art = np.sqrt(((axs - cx) ** 2 + (ays - cy) ** 2).max())
CANVAS, SAFE_R = 432, 34 * 4                       # 34dp radius at xxxhdpi
s = SAFE_R / r_art
# background model: smooth polynomial fitted to the pure-blue pixels (so the foreground needs NO rectangular crop)
inner = ~(np.array(Image.fromarray((outside * 255).astype("uint8")).filter(ImageFilter.MaxFilter(41))) > 0)
bluish = (a[:, :, 0] < 45) & (a[:, :, 1] < 95) & (a[:, :, 2] < 150)
near_art = np.array(Image.fromarray(((a[:, :, 0] > 90) | (a[:, :, 1] > 120) | (a[:, :, 2] > 160)).astype("uint8") * 255).filter(ImageFilter.MaxFilter(25))) > 0
fit = inner & bluish & ~near_art
fy, fx = np.where(fit)
sel = np.arange(0, len(fx), 7)
def terms(x, y):
    x = (np.asarray(x, float) - W / 2) / (W / 2); y = (np.asarray(y, float) - H / 2) / (H / 2)
    return np.stack([x ** i * y ** j for i in range(4) for j in range(4 - i)], axis=-1)
coef = [np.linalg.lstsq(terms(fx[sel], fy[sel]), a[fy[sel], fx[sel], c], rcond=None)[0] for c in range(3)]
def bg_at(x, y):
    t = terms(x, y)
    return np.clip(np.stack([t @ coef[c] for c in range(3)], axis=-1), 0, 255)

# canvas pixel -> source pixel (art centre -> canvas centre); clamp so the model is never extrapolated wildly
gx = (np.arange(CANVAS) - CANVAS / 2) / s + cx
gy = (np.arange(CANVAS) - CANVAS / 2) / s + cy
GX, GY = np.meshgrid(np.clip(gx, 150, W - 150), np.clip(gy, 150, H - 150))
bg = bg_at(GX, GY)
save(Image.fromarray(bg.astype("uint8"), "RGB"), f"{res}/drawable-nodpi/ic_launcher_background.png")

# foreground = only the artwork: alpha from "differs from the blue model", closed, dilated and feathered
model_full = bg_at(*np.meshgrid(np.arange(W), np.arange(H)))
diff = np.abs(a - model_full).max(axis=2)
# ignore the original rounded-square rim/bevel (60px band) so only the logo artwork is kept
rim60 = np.array(Image.fromarray((outside * 255).astype("uint8")).filter(ImageFilter.MaxFilter(121))) > 0
art_a = (diff > 30) & ~rim60
art_img = Image.fromarray((art_a * 255).astype("uint8"))
art_img = art_img.filter(ImageFilter.MaxFilter(9)).filter(ImageFilter.MinFilter(9))     # close small holes
art_img = art_img.filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(1.6))  # dilate + feather
art_alpha = np.array(art_img).astype(float) * (~rim60)
fg_src = Image.fromarray(np.dstack([a, art_alpha]).astype("uint8"), "RGBA")
fg_big = fg_src.resize((int(W * s), int(H * s)), Image.LANCZOS)
fg = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
fg.paste(fg_big, (int(round(CANVAS / 2 - cx * s)), int(round(CANVAS / 2 - cy * s))))
save(fg, f"{res}/drawable-nodpi/ic_launcher_foreground.png")

# --- 4) legacy round icon = adaptive composite masked by a circle (visible area is 72dp of 108dp)
comp = Image.fromarray(bg.astype("uint8"), "RGB").convert("RGBA")
comp.alpha_composite(fg)
vis = int(CANVAS * 72 / 108)
o = (CANVAS - vis) // 2
rnd = comp.crop((o, o, o + vis, o + vis))
yy, xx = np.ogrid[:vis, :vis]
circ = (((xx - vis / 2 + .5) ** 2 + (yy - vis / 2 + .5) ** 2) <= (vis / 2) ** 2)
rnd.putalpha(Image.fromarray((circ * 255).astype("uint8")))
for d, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
    save(rnd.resize((px, px), Image.LANCZOS), f"{res}/mipmap-{d}/ic_launcher_round.png")

print("done. artwork bbox:", (ax0, ay0, ax1, ay1), "scale %.3f" % s)
