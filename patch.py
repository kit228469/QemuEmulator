#!/usr/bin/env python3
"""Патчер распакованного apktool-проекта: QemuEmulator, тёмная тема, иконка QEMU, доп. ROM."""
import os, re, sys, glob, shutil, subprocess, urllib.request, io

W = sys.argv[1]
HERE = os.path.dirname(os.path.abspath(__file__))
NAME = "QemuEmulator"

BG, SURFACE = "#0B0F1A", "#141B2D"
PRIMARY, PRIMARY_DARK, ACCENT = "#7C5CFF", "#0B0F1A", "#00E5C3"
TEXT1, TEXT2 = "#EAF0FF", "#9AA4C7"

def log(m): print("[patch]", m, flush=True)

# ---------- 1. Название ----------
n = 0
for f in glob.glob(f"{W}/res/values*/strings.xml"):
    s = open(f, encoding="utf-8").read(); o = s
    s = re.sub(r'(<string name="app_name"[^>]*>)[^<]*(</string>)', rf"\g<1>{NAME}\g<2>", s)
    s = re.sub(r"LimboVNC x86 PC Emulator|LimboVNC x86|Limbo PC Emulator|\bLimbo\b", NAME, s)
    if s != o:
        open(f, "w", encoding="utf-8").write(s); n += 1
log(f"strings patched: {n} files")

# ---------- 2. Цвета ----------
cf = f"{W}/res/values/colors.xml"
want = {"colorPrimary": PRIMARY, "colorPrimaryDark": PRIMARY_DARK, "colorAccent": ACCENT,
        "qe_bg": BG, "qe_surface": SURFACE, "qe_text": TEXT1, "qe_text2": TEXT2,
        "qe_glow": "#337C5CFF"}
if os.path.exists(cf):
    s = open(cf, encoding="utf-8").read()
    for k, v in want.items():
        if re.search(rf'<color name="{k}">', s):
            s = re.sub(rf'(<color name="{k}">)[^<]*(</color>)', rf"\g<1>{v}\g<2>", s)
        else:
            s = s.replace("</resources>", f'    <color name="{k}">{v}</color>\n</resources>')
    open(cf, "w", encoding="utf-8").write(s)
    log("colors.xml patched")

# ---------- 2b. Градиентный фон окна ----------
os.makedirs(f"{W}/res/drawable", exist_ok=True)
open(f"{W}/res/drawable/qe_bg_gradient.xml", "w").write(
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">\n'
    '    <gradient android:angle="315" android:startColor="#0B0F1A" '
    'android:centerColor="#12172B" android:endColor="#1B1440" />\n'
    '</shape>\n')

# ---------- 3. Стили (через XML-парсер) ----------
sf = f"{W}/res/values/styles.xml"
if os.path.exists(sf):
    try:
        import xml.etree.ElementTree as ET
        tree = ET.parse(sf)
        root = tree.getroot()
        names = {"colorPrimary": "@color/colorPrimary",
                 "colorPrimaryDark": "@color/colorPrimaryDark",
                 "colorAccent": "@color/colorAccent",
                 "android:windowBackground": "@drawable/qe_bg_gradient",
                 "colorControlNormal": "@color/qe_text2",
                 "colorControlActivated": "@color/colorAccent",
                 "colorControlHighlight": "@color/qe_glow",
                 "colorButtonNormal": "@color/colorPrimary",
                 "colorBackgroundFloating": "@color/qe_surface",
                 "android:textColorPrimary": "@color/qe_text",
                 "android:textColorSecondary": "@color/qe_text2",
                 "android:textColorHint": "@color/qe_text2",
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
                st.set("parent", parent.replace(".Light.DarkActionBar", "")
                       .replace(".Light.NoActionBar", ".NoActionBar").replace(".Light", ""))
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

# ---------- 4. Иконка QEMU ----------
SVG_URLS = [
    "https://raw.githubusercontent.com/qemu/qemu/v5.1.0/pc-bios/qemu_logo_no_text.svg",
    "https://raw.githubusercontent.com/qemu/qemu/v4.2.0/pc-bios/qemu_logo_no_text.svg",
    "https://raw.githubusercontent.com/qemu/qemu/master/pc-bios/qemu_logo_no_text.svg",
]

def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    return urllib.request.urlopen(req, timeout=60).read()

def render_svg(svg_bytes, px=768):
    """SVG -> PIL RGBA. Пробуем rsvg-convert, затем cairosvg."""
    from PIL import Image
    tmp = "/tmp/qemu_q.svg"; open(tmp, "wb").write(svg_bytes)
    if not shutil.which("rsvg-convert"):
        subprocess.run("sudo apt-get install -y librsvg2-bin >/dev/null 2>&1", shell=True)
    if shutil.which("rsvg-convert"):
        r = subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), "-a", "-o", "/tmp/qemu_q.png", tmp])
        if r.returncode == 0 and os.path.exists("/tmp/qemu_q.png"):
            return Image.open("/tmp/qemu_q.png").convert("RGBA")
    try:
        import cairosvg
    except ImportError:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "cairosvg"])
        import cairosvg
    png = cairosvg.svg2png(bytestring=svg_bytes, output_width=px)
    return Image.open(io.BytesIO(png)).convert("RGBA")

def compose(logo, sz):
    """Светлая скруглённая плашка + логотип QEMU по центру."""
    from PIL import Image, ImageDraw
    S = 1024
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    m = Image.new("L", (S, S), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, S - 1, S - 1], radius=S // 4, fill=255)
    plate = Image.new("RGBA", (S, S), (244, 246, 250, 255)); plate.putalpha(m)
    base.alpha_composite(plate)
    bbox = logo.getbbox()
    if bbox:
        logo = logo.crop(bbox)
    t = int(S * 0.66)
    k = t / max(logo.size)
    logo = logo.resize((max(1, int(logo.size[0] * k)), max(1, int(logo.size[1] * k))), Image.LANCZOS)
    base.alpha_composite(logo, ((S - logo.size[0]) // 2, (S - logo.size[1]) // 2))
    return base.resize((sz, sz), Image.LANCZOS)

def generated_icon(sz):
    """Запасной вариант: нарисованная буква Q."""
    from PIL import Image, ImageDraw
    S = max(sz * 4, 512)
    def grad(c1, c2):
        g = Image.new("RGB", (S, S)); p = g.load()
        for y in range(S):
            for x in range(S):
                t = (x + y) / (2 * S)
                p[x, y] = tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3))
        return g
    bg = grad((11, 15, 26), (36, 24, 78)).convert("RGBA")
    rm = Image.new("L", (S, S), 0)
    ImageDraw.Draw(rm).rounded_rectangle([0, 0, S - 1, S - 1], radius=S // 4, fill=255)
    bg.putalpha(rm)
    mk = Image.new("L", (S, S), 0); d = ImageDraw.Draw(mk)
    c = S // 2; R = int(S * .30); w = int(S * .115)
    d.ellipse([c - R, c - R, c + R, c + R], outline=255, width=w)
    d.line([int(S * .56), int(S * .56), int(S * .80), int(S * .80)], fill=255, width=int(w * 1.15))
    fg = grad((124, 92, 255), (0, 229, 195)).convert("RGBA"); fg.putalpha(mk)
    bg.alpha_composite(fg)
    return bg.resize((sz, sz), Image.LANCZOS)

try:
    from PIL import Image
    logo = None
    for u in SVG_URLS:
        try:
            logo = render_svg(fetch(u))
            log(f"QEMU logo loaded: {u}")
            break
        except Exception as e:
            log(f"logo url failed ({u.split('/')[5]}): {e}")
    cnt = 0
    for f in glob.glob(f"{W}/res/drawable*/limbo.png"):
        sz = Image.open(f).size[0]
        (compose(logo, sz) if logo is not None else generated_icon(sz)).save(f); cnt += 1
    log(f"icons replaced: {cnt} ({'official QEMU Q' if logo is not None else 'fallback Q'})")
    if logo is not None:
        os.makedirs(f"{W}/assets", exist_ok=True)
        open(f"{W}/assets/ICON_CREDITS.txt", "w").write(
            "QEMU logo (Q) (c) Benoit Canet, licensed CC-BY 3.0. Source: qemu/qemu pc-bios/qemu_logo_no_text.svg\n")
except Exception as e:
    log(f"icon step skipped: {e}")

# ---------- 5. Доп. ROM ----------
src = os.path.join(HERE, "extra_roms")
dst = f"{W}/assets/roms"
os.makedirs(dst, exist_ok=True)
c = 0
for f in (os.listdir(src) if os.path.isdir(src) else []):
    if f.startswith("."): continue
    shutil.copy(os.path.join(src, f), dst); c += 1
log(f"extra roms copied: {c}")
