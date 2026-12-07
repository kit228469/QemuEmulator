#!/usr/bin/env python3
"""Патчер распакованного apktool-проекта: бренд QemuEmulator, тёмная тема, иконка, доп. ROM."""
import os, re, sys, glob, shutil
from xml.sax.saxutils import escape

W = sys.argv[1]
HERE = os.path.dirname(os.path.abspath(__file__))
NAME = "QemuEmulator"

BG, SURFACE = "#0B0F1A", "#141B2D"
PRIMARY, PRIMARY_DARK, ACCENT = "#6C5CE7", "#0B0F1A", "#00D1B2"

def log(m): print("[patch]", m)

# 1. Название во всех строках
n = 0
for f in glob.glob(f"{W}/res/values*/strings.xml"):
    s = open(f, encoding="utf-8").read(); o = s
    s = re.sub(r'(<string name="app_name"[^>]*>)[^<]*(</string>)', rf"\g<1>{NAME}\g<2>", s)
    s = re.sub(r"LimboVNC x86 PC Emulator|LimboVNC x86|Limbo PC Emulator|\bLimbo\b", NAME, s)
    if s != o:
        open(f, "w", encoding="utf-8").write(s); n += 1
log(f"strings patched: {n} files")

# 2. Цвета: переопределяем стандартные имена, если они есть, и добавляем недостающие
cf = f"{W}/res/values/colors.xml"
want = {"colorPrimary": PRIMARY, "colorPrimaryDark": PRIMARY_DARK, "colorAccent": ACCENT,
        "qe_bg": BG, "qe_surface": SURFACE}
if os.path.exists(cf):
    s = open(cf, encoding="utf-8").read()
    for k, v in want.items():
        if re.search(rf'<color name="{k}">', s):
            s = re.sub(rf'(<color name="{k}">)[^<]*(</color>)', rf"\g<1>{v}\g<2>", s)
        else:
            s = s.replace("</resources>", f'    <color name="{k}">{v}</color>\n</resources>')
    open(cf, "w", encoding="utf-8").write(s)
    log("colors.xml patched")

# 3. Стили: тёмный фон и акценты во всех AppCompat-темах приложения (через XML-парсер)
sf = f"{W}/res/values/styles.xml"
if os.path.exists(sf):
    try:
        import xml.etree.ElementTree as ET
        tree = ET.parse(sf)
        root = tree.getroot()
        names = {"colorPrimary": "@color/colorPrimary",
                 "colorPrimaryDark": "@color/colorPrimaryDark",
                 "colorAccent": "@color/colorAccent",
                 "android:windowBackground": "@color/qe_bg",
                 "android:statusBarColor": "@color/qe_bg",
                 "android:navigationBarColor": "@color/qe_bg"}
        cnt = 0
        for st in root.findall("style"):
            parent = st.get("parent") or ""
            nm = st.get("name") or ""
            if not (parent.startswith("Theme.AppCompat") or parent.startswith("Theme.Material")
                    or (not parent and nm.startswith("Theme.AppCompat"))):
                continue
            if "Dialog" in parent or "Alert" in parent or "Dialog" in nm:
                continue
            if "Light" in parent:
                st.set("parent", parent.replace(".Light.DarkActionBar", "").replace(".Light.NoActionBar", ".NoActionBar").replace(".Light", ""))
            for it in list(st.findall("item")):
                if it.get("name") in names:
                    st.remove(it)
            for k, v in names.items():
                e = ET.SubElement(st, "item"); e.set("name", k); e.text = v
            cnt += 1
        tree.write(sf, encoding="utf-8", xml_declaration=True)
        log(f"styles.xml patched: {cnt} themes")
    except Exception as e:
        log(f"styles step skipped: {e}")

# 4. Иконка: градиент + «чип», те же размеры, что у оригинального limbo.png
try:
    from PIL import Image, ImageDraw
    def icon(sz):
        im = Image.new("RGBA", (sz, sz))
        px = im.load()
        a, b = (108, 92, 231), (0, 209, 178)
        for y in range(sz):
            for x in range(sz):
                t = (x + y) / (2 * sz)
                px[x, y] = tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3)) + (255,)
        m = Image.new("L", (sz, sz), 0)
        ImageDraw.Draw(m).rounded_rectangle([0, 0, sz - 1, sz - 1], radius=sz // 4, fill=255)
        im.putalpha(m)
        d = ImageDraw.Draw(im)
        c0, c1 = int(sz * .28), int(sz * .72)
        d.rounded_rectangle([c0, c0, c1, c1], radius=sz // 16, outline="white", width=max(2, sz // 24))
        k = max(2, sz // 24)
        for i in range(3):
            p = int(sz * (.38 + .12 * i))
            d.line([p, int(sz * .18), p, c0], fill="white", width=k)
            d.line([p, c1, p, int(sz * .82)], fill="white", width=k)
            d.line([int(sz * .18), p, c0, p], fill="white", width=k)
            d.line([c1, p, int(sz * .82), p], fill="white", width=k)
        return im
    cnt = 0
    for f in glob.glob(f"{W}/res/drawable*/limbo.png"):
        sz = Image.open(f).size[0]
        icon(sz).save(f); cnt += 1
    log(f"icons replaced: {cnt}")
except Exception as e:
    log(f"icon step skipped: {e}")

# 5. Дополнительные BIOS/UEFI/ROM из extra_roms/ -> assets/roms/
src = os.path.join(HERE, "extra_roms")
dst = f"{W}/assets/roms"
os.makedirs(dst, exist_ok=True)
c = 0
for f in (os.listdir(src) if os.path.isdir(src) else []):
    if f.startswith("."): continue
    shutil.copy(os.path.join(src, f), dst); c += 1
log(f"extra roms copied: {c}")
