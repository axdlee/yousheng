# 从 design/assets/icon-cand-c.png（GPT Image 产物：纯黑底 + 单色金）生成全套启动图标：
# 自适应图标前景 mipmap-*dpi/ic_launcher_foreground.png（108dp 画布，主体占 62% 落在安全区）
# + 传统方形 ic_launcher.png（48dp，圆角 18%）与圆形 ic_launcher_round.png。
# 需 Pillow；用 DSH runtime python（load_workspace_dependencies 的 python）在项目根目录运行。
from PIL import Image, ImageDraw
import os
SRC = "design/assets/icon-cand-c.png"
RES = "app/src/main/res"
BG = (14, 14, 16, 255)
im = Image.open(SRC).convert("RGBA")
w, h = im.size
px = im.load()
# 按最大通道亮度抠 alpha：底色约 (8,8,12)，金色远高于它；颜色统一成主体平均金色，得到干净的扁平单色图标
alphas = Image.new("L", (w, h))
ap = alphas.load()
rs = gs = bs = n = 0
for y in range(h):
    for x in range(w):
        r, g, b, _ = px[x, y]
        m = max(r, g, b)
        a = 0 if m <= 40 else (255 if m >= 110 else int((m - 40) * 255 / 70))
        ap[x, y] = a
        if a == 255:
            rs += r; gs += g; bs += b; n += 1
gold = (rs // n, gs // n, bs // n, 255)
print("gold", gold)
flat = Image.new("RGBA", (w, h), gold)
flat.putalpha(alphas)
bbox = alphas.getbbox()
disc = flat.crop(bbox)
print("disc size", disc.size)
DENS = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
for d, s in DENS.items():
    # 自适应图标前景：108dp 画布，主体占 62%（安全区 66/108≈61%）
    canvas = int(108 * s)
    fg = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    dd = disc.resize((int(canvas * 0.62), int(canvas * 0.62)), Image.LANCZOS)
    fg.paste(dd, ((canvas - dd.width) // 2, (canvas - dd.height) // 2), dd)
    fg.save(f"{RES}/mipmap-{d}/ic_launcher_foreground.png")
    # 传统图标：方（圆角 18%）与圆形
    side = int(48 * s)
    sq = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    ImageDraw.Draw(sq).rounded_rectangle((0, 0, side - 1, side - 1), radius=int(side * 0.18), fill=BG)
    dd2 = disc.resize((int(side * 0.70), int(side * 0.70)), Image.LANCZOS)
    sq.paste(dd2, ((side - dd2.width) // 2, (side - dd2.height) // 2), dd2)
    sq.save(f"{RES}/mipmap-{d}/ic_launcher.png")
    rd = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    ImageDraw.Draw(rd).ellipse((0, 0, side - 1, side - 1), fill=BG)
    rd.paste(dd2, ((side - dd2.width) // 2, (side - dd2.height) // 2), dd2)
    rd.save(f"{RES}/mipmap-{d}/ic_launcher_round.png")
p = f"{RES}/drawable-nodpi/ic_launcher_foreground.png"
if os.path.exists(p): os.remove(p)
print("done")
