#!/usr/bin/env python3
"""MultiMuse launcher icon: white background, pink handwritten-style M.
Drawn as a tapered brush stroke along a Catmull-Rom spline (no font),
plus three small muted dots for the three accounts."""
from PIL import Image, ImageDraw
import math, os

ROOT = os.path.join(os.path.dirname(__file__), "..")
RES = os.path.join(ROOT, "app/src/main/res")
SS = 4  # supersample
PINK = (236, 84, 140, 255)
BG = (255, 252, 250, 255)
DOTS = [(46, 125, 90, 255), (201, 122, 46, 255), (58, 110, 165, 255)]

# Handwritten M control points in 0..1 space: entry flourish, up, dip, up, exit flourish
PTS = [(0.16,0.66),(0.22,0.70),(0.27,0.62),(0.31,0.40),(0.34,0.28),(0.38,0.30),
       (0.44,0.48),(0.50,0.60),(0.56,0.46),(0.63,0.29),(0.67,0.28),(0.70,0.42),
       (0.73,0.64),(0.77,0.71),(0.84,0.66)]

def spline(pts, samples=600):
    p = [pts[0]] + pts + [pts[-1]]
    out = []
    for i in range(len(p)-3):
        p0,p1,p2,p3 = p[i:i+4]
        n = max(8, samples//(len(pts)-1))
        for j in range(n):
            t = j/n; t2,t3 = t*t, t*t*t
            x = 0.5*((2*p1[0])+(-p0[0]+p2[0])*t+(2*p0[0]-5*p1[0]+4*p2[0]-p3[0])*t2+(-p0[0]+3*p1[0]-3*p2[0]+p3[0])*t3)
            y = 0.5*((2*p1[1])+(-p0[1]+p2[1])*t+(2*p0[1]-5*p1[1]+4*p2[1]-p3[1])*t2+(-p0[1]+3*p1[1]-3*p2[1]+p3[1])*t3)
            out.append((x,y))
    out.append(pts[-1]); return out

def draw_m(size, scale=1.0, dy=0.0):
    """Transparent layer with pink handwritten M + dots, centered."""
    S = size*SS
    img = Image.new("RGBA", (S,S), (0,0,0,0))
    d = ImageDraw.Draw(img)
    path = spline(PTS)
    cx = cy = 0.5
    pts = [((cx+(x-cx)*scale)*S, (cy+(y-cy)*scale+dy)*S) for x,y in path]
    base_w = 0.075*scale*S
    for i,(x,y) in enumerate(pts):
        t = i/(len(pts)-1)
        taper = min(1.0, min(t,1-t)*7)          # brush entry/exit taper
        w = base_w*(0.35+0.65*taper)*(1+0.12*math.sin(t*math.pi*3))
        d.ellipse([x-w/2,y-w/2,x+w/2,y+w/2], fill=PINK)
    # three small dots under the M
    r = 0.020*scale*S
    for k,c in enumerate(DOTS):
        x = (0.5+(k-1)*0.11*scale)*S; y = (0.5+0.30*scale+dy)*S
        d.ellipse([x-r,y-r,x+r,y+r], fill=c)
    return img.resize((size,size), Image.LANCZOS)

def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path); print(path, img.size)

# Adaptive icon layers (xxxhdpi 432px): white bg + foreground in safe zone
save(Image.new("RGBA",(432,432),BG), f"{RES}/drawable-xxxhdpi/ic_launcher_background.png")
save(draw_m(432, scale=0.72, dy=-0.03), f"{RES}/drawable-xxxhdpi/ic_launcher_foreground.png")

# Legacy mipmaps
for name, size in [("mdpi",48),("hdpi",72),("xhdpi",96),("xxhdpi",144),("xxxhdpi",192)]:
    for suffix in ("ic_launcher.png","ic_launcher_round.png"):
        img = Image.new("RGBA",(size,size),BG)
        img.alpha_composite(draw_m(size, scale=0.86, dy=-0.03))
        save(img, f"{RES}/mipmap-{name}/{suffix}")

# Preview: rounded square + circle on soft backdrop
prev = Image.new("RGBA",(760,420),(243,238,232,255))
for i,shape in enumerate(("roundrect","circle")):
    tile = Image.new("RGBA",(300,300),BG)
    tile.alpha_composite(draw_m(300, scale=0.86, dy=-0.03))
    mask = Image.new("L",(300,300),0); md = ImageDraw.Draw(mask)
    if shape=="circle": md.ellipse([0,0,300,300],fill=255)
    else: md.rounded_rectangle([0,0,300,300],radius=68,fill=255)
    prev.paste(tile,(50+i*360,60),mask)
save(prev, os.path.join(ROOT,"dist/icon-preview.png"))
