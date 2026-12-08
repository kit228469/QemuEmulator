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

# ---------- 2b. Liquid glass: drawables ----------
D = f"{W}/res/drawable"
os.makedirs(D, exist_ok=True)
NS = 'xmlns:android="http://schemas.android.com/apk/res/android"'
HDR = '<?xml version="1.0" encoding="utf-8"?>\n'

def w(name, body):
    open(f"{D}/{name}", "w", encoding="utf-8").write(HDR + body)

# фон окна: тёмный градиент + три цветных «шара» света (их и «преломляет» стекло)
w("qe_bg_gradient.xml", f"""<layer-list {NS}>
    <item>
        <shape android:shape="rectangle">
            <gradient android:angle="300" android:startColor="#0A0E1C" android:centerColor="#101533" android:endColor="#1A1040" />
        </shape>
    </item>
    <item android:width="420dp" android:height="420dp" android:gravity="top|end" android:top="-120dp" android:right="-140dp">
        <shape android:shape="oval">
            <gradient android:type="radial" android:gradientRadius="50%p" android:startColor="#887C5CFF" android:endColor="#007C5CFF" />
        </shape>
    </item>
    <item android:width="460dp" android:height="460dp" android:gravity="bottom|start" android:bottom="-160dp" android:left="-160dp">
        <shape android:shape="oval">
            <gradient android:type="radial" android:gradientRadius="50%p" android:startColor="#7700E5C3" android:endColor="#0000E5C3" />
        </shape>
    </item>
    <item android:width="360dp" android:height="360dp" android:gravity="center_vertical|end" android:right="-200dp">
        <shape android:shape="oval">
            <gradient android:type="radial" android:gradientRadius="50%p" android:startColor="#55FF4FB8" android:endColor="#00FF4FB8" />
        </shape>
    </item>
</layer-list>
""")

# стеклянная карточка (перекрывает серый border.xml, который использует главный экран)
glass_card = f"""<layer-list {NS}>
    <item android:left="4dp" android:top="6dp" android:right="4dp" android:bottom="6dp">
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#38FFFFFF" android:endColor="#0EFFFFFF" />
            <stroke android:width="1dp" android:color="#66FFFFFF" />
            <corners android:radius="24dp" />
        </shape>
    </item>
    <item android:left="5dp" android:top="7dp" android:right="5dp" android:bottom="7dp">
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#2CFFFFFF" android:centerColor="#00FFFFFF" android:endColor="#00FFFFFF" android:centerY="0.28" />
            <corners android:radius="23dp" />
        </shape>
    </item>
</layer-list>
"""
w("border.xml", glass_card)
w("qe_glass_card.xml", glass_card)

w("qe_glass_bar.xml", f"""<layer-list {NS}>
    <item>
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#4DFFFFFF" android:endColor="#1AFFFFFF" />
        </shape>
    </item>
</layer-list>
""")

w("qe_glass_btn.xml", f"""<selector {NS}>
    <item android:state_pressed="true">
        <layer-list>
            <item android:left="4dp" android:top="4dp" android:right="4dp" android:bottom="4dp">
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#667C5CFF" android:endColor="#3300E5C3" />
                    <stroke android:width="1dp" android:color="#CC00E5C3" />
                    <corners android:radius="20dp" />
                </shape>
            </item>
        </layer-list>
    </item>
    <item>
        <layer-list>
            <item android:left="4dp" android:top="4dp" android:right="4dp" android:bottom="4dp">
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#40FFFFFF" android:endColor="#14FFFFFF" />
                    <stroke android:width="1dp" android:color="#66FFFFFF" />
                    <corners android:radius="20dp" />
                </shape>
            </item>
        </layer-list>
    </item>
</selector>
""")
log("glass drawables written")

# ---------- 3. Стили: все values*/styles.xml ----------
def norm(p):
    return re.sub(r"^@?\*?(android:)?(style/)?", "", p or "")

names = {"colorPrimary": "@color/colorPrimary",
         "colorPrimaryDark": "@color/colorPrimaryDark",
         "colorAccent": "@color/colorAccent",
         "android:windowBackground": "@drawable/qe_bg_gradient",
         "android:colorBackground": "@color/qe_bg",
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
total = 0
for sf in glob.glob(f"{W}/res/values*/styles.xml"):
    try:
        import xml.etree.ElementTree as ET
        tree = ET.parse(sf); root = tree.getroot(); cnt = 0
        for st in root.findall("style"):
            nm = st.get("name") or ""
            parent = norm(st.get("parent"))
            TARGETS = ("Theme.AppCompat.NoActionBar", "Theme.AppCompat.Light.NoActionBar")
            if nm not in TARGETS and nm.startswith(("Theme.", "Base.", "Platform.", "ThemeOverlay", "Widget.", "TextAppearance")):
                continue
            ok = (nm in TARGETS or nm == "AppTheme" or parent.startswith(("Theme.AppCompat", "Theme.Material", "AppTheme")))
            if not ok or "Dialog" in parent or "Alert" in parent or "Dialog" in nm:
                continue
            if "Light" in parent:
                pr = st.get("parent")
                st.set("parent", pr.replace(".Light.DarkActionBar", "").replace(".Light.NoActionBar", ".NoActionBar").replace(".Light", ""))
            for it in list(st.findall("item")):
                if it.get("name") in names:
                    st.remove(it)
            for k, v in names.items():
                e = ET.SubElement(st, "item"); e.set("name", k); e.text = v
            cnt += 1
        if cnt:
            tree.write(sf, encoding="utf-8", xml_declaration=True)
        total += cnt
        log(f"styles: {os.path.relpath(sf, W)} -> {cnt} themes")
    except Exception as e:
        log(f"styles step skipped for {sf}: {e}")
log(f"styles total patched: {total}")

# ---------- 3b. Макеты: стеклянная шапка и кнопки ----------
def set_attr(tag, name, value):
    if re.search(rf'\s{name}="[^"]*"', tag):
        return re.sub(rf'(\s{name}=")[^"]*(")', rf"\g<1>{value}\g<2>", tag, count=1)
    return re.sub(r"^(<[\w.]+)", rf'\g<1> {name}="{value}"', tag, count=1)

lf = f"{W}/res/layout/limbo_main.xml"
if os.path.exists(lf):
    t = open(lf, encoding="utf-8").read(); o = t
    t = re.sub(r"<android\.support\.v7\.widget\.Toolbar\b[^>]*>",
               lambda m: set_attr(m.group(0), "android:background", "@drawable/qe_glass_bar"), t)
    t = re.sub(r"<ImageButton\b[^>]*>",
               lambda m: set_attr(m.group(0), "android:background", "@drawable/qe_glass_btn"), t)
    if t != o:
        open(lf, "w", encoding="utf-8").write(t)
    log(f"limbo_main.xml patched: toolbar={t.count('qe_glass_bar')} buttons={t.count('qe_glass_btn')}")
else:
    log("limbo_main.xml not found")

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
