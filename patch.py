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

def set_attr(tag, name, value):
    if re.search(rf'\s{name}="[^"]*"', tag):
        return re.sub(rf'(\s{name}=")[^"]*(")', rf"\g<1>{value}\g<2>", tag, count=1)
    return re.sub(r"^(<[\w.]+)", rf'\g<1> {name}="{value}"', tag, count=1)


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

w("qe_glass_square.xml", f"""<selector {NS}>
    <item android:state_pressed="true">
        <layer-list>
            <item>
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#887C5CFF" android:endColor="#5500E5C3" />
                    <stroke android:width="1dp" android:color="#CC00E5C3" />
                    <corners android:radius="18dp" />
                </shape>
            </item>
        </layer-list>
    </item>
    <item>
        <layer-list>
            <item>
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#45FFFFFF" android:endColor="#12FFFFFF" />
                    <stroke android:width="1dp" android:color="#73FFFFFF" />
                    <corners android:radius="18dp" />
                </shape>
            </item>
            <item android:left="1dp" android:top="1dp" android:right="1dp" android:bottom="1dp">
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#38FFFFFF" android:centerColor="#00FFFFFF" android:endColor="#00FFFFFF" android:centerY="0.3" />
                    <corners android:radius="17dp" />
                </shape>
            </item>
        </layer-list>
    </item>
</selector>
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

# ---------- 2d. Анимации: ресурсы ----------
for _d in ("anim", "animator"):
    os.makedirs(f"{W}/res/{_d}", exist_ok=True)
ANS = 'xmlns:android="http://schemas.android.com/apk/res/android"'
def wa(sub, name, body):
    open(f"{W}/res/{sub}/{name}", "w", encoding="utf-8").write(HDR + body)

DEC = "@android:anim/decelerate_interpolator"
ACC = "@android:anim/accelerate_interpolator"

# переходы между экранами (подключаются через PerfBoost) и диалоги
wa("anim", "qe_act_enter.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="0.0" android:toAlpha="1.0" android:duration="300" android:interpolator="{DEC}" />
    <scale android:fromXScale="0.95" android:toXScale="1.0" android:fromYScale="0.95" android:toYScale="1.0"
        android:pivotX="50%" android:pivotY="50%" android:duration="320" android:interpolator="{DEC}" />
    <translate android:fromYDelta="4%" android:toYDelta="0" android:duration="320" android:interpolator="{DEC}" />
</set>
""")
wa("anim", "qe_act_exit.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="1.0" android:toAlpha="0.35" android:duration="240" android:interpolator="{ACC}" />
    <scale android:fromXScale="1.0" android:toXScale="0.96" android:fromYScale="1.0" android:toYScale="0.96"
        android:pivotX="50%" android:pivotY="50%" android:duration="240" android:interpolator="{ACC}" />
</set>
""")
wa("anim", "qe_act_back_enter.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="0.35" android:toAlpha="1.0" android:duration="260" android:interpolator="{DEC}" />
    <scale android:fromXScale="0.96" android:toXScale="1.0" android:fromYScale="0.96" android:toYScale="1.0"
        android:pivotX="50%" android:pivotY="50%" android:duration="260" android:interpolator="{DEC}" />
</set>
""")
wa("anim", "qe_act_back_exit.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="1.0" android:toAlpha="0.0" android:duration="220" android:interpolator="{ACC}" />
    <translate android:fromYDelta="0" android:toYDelta="5%" android:duration="220" android:interpolator="{ACC}" />
</set>
""")
wa("anim", "qe_dialog_in.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="0.0" android:toAlpha="1.0" android:duration="220" android:interpolator="{DEC}" />
    <scale android:fromXScale="0.88" android:toXScale="1.0" android:fromYScale="0.88" android:toYScale="1.0"
        android:pivotX="50%" android:pivotY="50%" android:duration="260" android:interpolator="@android:interpolator/overshoot" />
</set>
""")
wa("anim", "qe_dialog_out.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="1.0" android:toAlpha="0.0" android:duration="150" android:interpolator="{ACC}" />
    <scale android:fromXScale="1.0" android:toXScale="0.94" android:fromYScale="1.0" android:toYScale="0.94"
        android:pivotX="50%" android:pivotY="50%" android:duration="150" android:interpolator="{ACC}" />
</set>
""")

# появление карточек на главном экране по очереди
wa("anim", "qe_card_in.xml", f"""<set {ANS} android:shareInterpolator="false">
    <alpha android:fromAlpha="0.0" android:toAlpha="1.0" android:duration="420" android:interpolator="{DEC}" />
    <translate android:fromYDelta="12%" android:toYDelta="0" android:duration="460" android:interpolator="{DEC}" />
</set>
""")
wa("anim", "qe_layout_enter.xml",
   '<layoutAnimation xmlns:android="http://schemas.android.com/apk/res/android" '
   'android:delay="0.14" android:animationOrder="normal" android:animation="@anim/qe_card_in" />\n')

# «нажатие»: кнопка слегка проваливается и пружинит назад
def _press(scale, name):
    wa("animator", name, f"""<selector {ANS}>
    <item android:state_pressed="true">
        <set android:ordering="together">
            <objectAnimator android:propertyName="scaleX" android:valueTo="{scale}" android:valueType="floatType" android:duration="90" />
            <objectAnimator android:propertyName="scaleY" android:valueTo="{scale}" android:valueType="floatType" android:duration="90" />
        </set>
    </item>
    <item>
        <set android:ordering="together">
            <objectAnimator android:propertyName="scaleX" android:valueTo="1" android:valueType="floatType" android:duration="260" android:interpolator="@android:interpolator/overshoot" />
            <objectAnimator android:propertyName="scaleY" android:valueTo="1" android:valueType="floatType" android:duration="260" android:interpolator="@android:interpolator/overshoot" />
        </set>
    </item>
</selector>
""")
_press("0.92", "qe_press.xml")
_press("0.985", "qe_press_soft.xml")
log("animation resources written")

# ---------- 2c. Liquid glass: поля, списки, меню, диалоги ----------
_all_styles = set()
for _f in glob.glob(f"{W}/res/values*/*.xml"):
    try:
        _all_styles |= set(re.findall(r'<style name="([^"]+)"', open(_f, encoding="utf-8").read()))
    except Exception:
        pass

w("qe_arrow.xml", """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="20dp" android:height="20dp" android:viewportWidth="24" android:viewportHeight="24">
    <path android:fillColor="#CCEAF0FF" android:pathData="M7,10l5,5 5,-5z"/>
</vector>
""")

w("qe_field.xml", f"""<layer-list {NS}>
    <item android:left="2dp" android:top="3dp" android:right="2dp" android:bottom="3dp">
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#36FFFFFF" android:endColor="#10FFFFFF" />
            <stroke android:width="1dp" android:color="#59FFFFFF" />
            <corners android:radius="16dp" />
        </shape>
    </item>
    <item android:gravity="center_vertical|end" android:right="12dp" android:drawable="@drawable/qe_arrow" />
</layer-list>
""")

w("qe_field_plain.xml", f"""<layer-list {NS}>
    <item android:left="2dp" android:top="3dp" android:right="2dp" android:bottom="3dp">
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#30FFFFFF" android:endColor="#0DFFFFFF" />
            <stroke android:width="1dp" android:color="#59FFFFFF" />
            <corners android:radius="16dp" />
        </shape>
    </item>
</layer-list>
""")

_glass_dark = lambda r, a="F2": f"""<layer-list {NS}>
    <item>
        <shape android:shape="rectangle">
            <gradient android:angle="300" android:startColor="#{a}161B38" android:endColor="#{a}1E1548" />
            <stroke android:width="1dp" android:color="#73FFFFFF" />
            <corners android:radius="{r}dp" />
        </shape>
    </item>
    <item android:left="1dp" android:top="1dp" android:right="1dp" android:bottom="1dp">
        <shape android:shape="rectangle">
            <gradient android:angle="270" android:startColor="#26FFFFFF" android:centerColor="#00FFFFFF" android:endColor="#00FFFFFF" android:centerY="0.22" />
            <corners android:radius="{r}dp" />
        </shape>
    </item>
</layer-list>
"""
w("qe_popup_bg.xml", _glass_dark(18, "D6"))
w("qe_dialog_bg.xml", _glass_dark(28))

w("qe_dropdown_item.xml", f"""<selector {NS}>
    <item android:state_pressed="true">
        <layer-list>
            <item android:left="6dp" android:top="2dp" android:right="6dp" android:bottom="2dp">
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#777C5CFF" android:endColor="#4400E5C3" />
                    <corners android:radius="14dp" />
                </shape>
            </item>
        </layer-list>
    </item>
    <item android:state_checked="true">
        <layer-list>
            <item android:left="6dp" android:top="2dp" android:right="6dp" android:bottom="2dp">
                <shape android:shape="rectangle">
                    <gradient android:angle="270" android:startColor="#447C5CFF" android:endColor="#2200E5C3" />
                    <stroke android:width="1dp" android:color="#9900E5C3" />
                    <corners android:radius="14dp" />
                </shape>
            </item>
        </layer-list>
    </item>
    <item android:state_focused="true">
        <layer-list>
            <item android:left="6dp" android:top="2dp" android:right="6dp" android:bottom="2dp">
                <shape android:shape="rectangle">
                    <solid android:color="#33FFFFFF" />
                    <corners android:radius="14dp" />
                </shape>
            </item>
        </layer-list>
    </item>
    <item>
        <shape android:shape="rectangle"><solid android:color="#00000000" /></shape>
    </item>
</selector>
""")

# цвет текста пунктов выпадающих списков
_sc = f"{W}/res/color/spinner_color.xml"
if os.path.exists(_sc):
    open(_sc, "w").write(HDR + f'<selector {NS}><item android:color="@color/qe_text" /></selector>\n')

def _st(name, parent, items):
    if parent not in _all_styles and not parent.startswith("android:"):
        log(f"style {name} skipped: no parent {parent}")
        return ""
    body = "".join(f'    <item name="{k}">{v}</item>\n' for k, v in items.items())
    par = parent if parent.startswith("android:") else parent
    return f'    <style name="{name}" parent="@{"" if parent.startswith("android:") else "style/"}{par}">\n{body}    </style>\n'

_txt = {"android:textColor": "@color/qe_text", "android:textColorHint": "@color/qe_text2"}
_styles = """    <style name="QeDialogAnim">
        <item name="android:windowEnterAnimation">@anim/qe_dialog_in</item>
        <item name="android:windowExitAnimation">@anim/qe_dialog_out</item>
    </style>
"""
_extra = {}

x = _st("QeButton", "Widget.AppCompat.Button", {"android:background": "@drawable/qe_glass_btn", "android:stateListAnimator": "@animator/qe_press", **_txt})
if x: _styles += x; _extra["buttonStyle"] = "@style/QeButton"
x = _st("QeImageButton", "Widget.AppCompat.ImageButton", {"android:background": "@drawable/qe_glass_btn", "android:stateListAnimator": "@animator/qe_press"})
if x: _styles += x; _extra["imageButtonStyle"] = "@style/QeImageButton"
x = _st("QeSpinner", "Widget.AppCompat.Spinner", {"android:background": "@drawable/qe_field",
        "android:popupBackground": "@drawable/qe_popup_bg", "android:paddingLeft": "12dp", "android:paddingRight": "40dp",
        "android:dropDownVerticalOffset": "6dp"})
if x: _styles += x; _extra["spinnerStyle"] = "@style/QeSpinner"
x = _st("QeEditText", "Widget.AppCompat.EditText", {"android:background": "@drawable/qe_field_plain",
        "android:paddingLeft": "12dp", "android:paddingRight": "12dp", **_txt})
if x: _styles += x; _extra["editTextStyle"] = "@style/QeEditText"
x = _st("QeDropList", "Widget.AppCompat.ListView.DropDown", {"android:divider": "@android:color/transparent",
        "android:dividerHeight": "0dp", "android:listSelector": "@android:color/transparent",
        "android:paddingTop": "8dp", "android:paddingBottom": "8dp"})
if x: _styles += x; _extra["dropDownListViewStyle"] = "@style/QeDropList"
x = _st("QePopupMenu", "Widget.AppCompat.PopupMenu", {"android:popupBackground": "@drawable/qe_popup_bg"})
if x: _styles += x; _extra["popupMenuStyle"] = "@style/QePopupMenu"
x = _st("QeOverflow", "Widget.AppCompat.PopupMenu.Overflow", {"android:popupBackground": "@drawable/qe_popup_bg"})
if x: _styles += x; _extra["actionOverflowMenuStyle"] = "@style/QeOverflow"
x = _st("QeListPopup", "Widget.AppCompat.ListPopupWindow", {"android:popupBackground": "@drawable/qe_popup_bg"})
if x: _styles += x; _extra["listPopupWindowStyle"] = "@style/QeListPopup"

_dlg = {"android:windowBackground": "@drawable/qe_dialog_bg", "android:windowAnimationStyle": "@style/QeDialogAnim", "android:textColorPrimary": "@color/qe_text",
        "android:textColorSecondary": "@color/qe_text2", "colorAccent": "@color/colorAccent",
        **{k: v for k, v in _extra.items() if k in ("buttonStyle", "editTextStyle", "spinnerStyle")}}
x = _st("QeDialog", "Theme.AppCompat.Dialog.Alert", _dlg)
if x: _styles += x; _extra["alertDialogTheme"] = "@style/QeDialog"
_dlgfw = {"android:windowBackground": "@drawable/qe_dialog_bg", "android:windowAnimationStyle": "@style/QeDialogAnim", "android:textColorPrimary": "@color/qe_text",
          "android:textColorSecondary": "@color/qe_text2", "android:colorAccent": "@color/colorAccent"}
x = _st("QeDialogFw", "android:style/Theme.Material.Dialog.Alert", _dlgfw)
if x: _styles += x; _extra["android:alertDialogTheme"] = "@style/QeDialogFw"

open(f"{W}/res/values/qe_styles.xml", "w", encoding="utf-8").write(
    HDR + "<resources>\n" + _styles + "</resources>\n")
EXTRA = _extra
log(f"glass styles: {sorted(EXTRA)}")

def _dd(m):
    tg = m.group(0)
    for k, v in (("android:background", "@drawable/qe_dropdown_item"), ("android:paddingLeft", "20dp"),
                 ("android:paddingRight", "20dp"), ("android:textSize", "16sp"), ("android:gravity", "center_vertical")):
        tg = set_attr(tg, k, v)
    return tg
for _p in glob.glob(f"{W}/res/layout*/custom_spinner_dropdown_item.xml"):
    _t = open(_p, encoding="utf-8").read()
    _t = re.sub(r"<CheckedTextView\b[^>]*>", _dd, _t)
    open(_p, "w", encoding="utf-8").write(_t)
    log(f"dropdown item layout patched: {os.path.relpath(_p, W)}")

# заголовок списка ссылок: серо-голубой -> стекло
for _p in glob.glob(f"{W}/res/layout*/links_list.xml"):
    _t = open(_p, encoding="utf-8").read()
    _t2 = _t.replace('android:background="#ff708090"', 'android:background="@drawable/qe_glass_bar"')
    if _t2 != _t: open(_p, "w", encoding="utf-8").write(_t2)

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
names.update(EXTRA)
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

for lf in glob.glob(f"{W}/res/layout*/limbo_main.xml"):
    t = open(lf, encoding="utf-8").read(); o = t
    t = re.sub(r"<android\.support\.v7\.widget\.Toolbar\b[^>]*>",
               lambda m: set_attr(m.group(0), "android:background", "@drawable/qe_glass_bar"), t)
    def _sq(m):
        tg = m.group(0)
        for k, v in (("android:background", "@drawable/qe_glass_square"),
                     ("android:layout_width", "76dp"), ("android:layout_height", "76dp"),
                     ("android:layout_weight", "0"), ("android:layout_margin", "6dp"),
                     ("android:padding", "16dp"), ("android:scaleType", "centerInside"),
                     ("android:stateListAnimator", "@animator/qe_press")):
            tg = set_attr(tg, k, v)
        return tg
    t = re.sub(r"<ImageButton\b[^>]*>", _sq, t)
    t = re.sub(r"(<android\.support\.v4\.widget\.NestedScrollView\b[^>]*>\s*)(<LinearLayout\b[^>]*>)",
               lambda m: m.group(1) + set_attr(set_attr(m.group(2), "android:layoutAnimation", "@anim/qe_layout_enter"),
                                               "android:animateLayoutChanges", "true"), t, count=1)
    t = re.sub(r'<LinearLayout\b[^>]*android:background="@drawable/border"[^>]*>',
               lambda m: set_attr(set_attr(m.group(0), "android:animateLayoutChanges", "true"),
                                  "android:stateListAnimator", "@animator/qe_press_soft"), t)
    log(f"animations: layoutAnim={t.count('qe_layout_enter')} cards={t.count('qe_press_soft')}")
    if t != o:
        open(lf, "w", encoding="utf-8").write(t)
    log(f"{os.path.relpath(lf, W)} patched: toolbar={t.count('qe_glass_bar')} buttons={t.count('qe_glass_square')}")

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
# BIOS/UEFI-файлы, загруженные прямо в корень репозитория (bios*.bin / *.rom / *.fd)
for f in os.listdir(HERE):
    fl = f.lower()
    if os.path.isfile(os.path.join(HERE, f)) and ((fl.startswith("bios") and fl.endswith((".bin", ".rom", ".fd"))) or fl.endswith(".fd")):
        shutil.copy(os.path.join(HERE, f), dst); c += 1; log(f"custom BIOS added: {f}")
log(f"extra roms copied: {c}")

# версия приложения +1: чтобы Limbo заново установил файлы из assets (в т.ч. BIOS)
_y = f"{W}/apktool.yml"
if os.path.exists(_y):
    _t = open(_y, encoding="utf-8").read()
    _m = re.search(r"versionCode:\s*'?(\d+)'?", _t)
    if _m:
        _t = _t[:_m.start()] + f"versionCode: '{int(_m.group(1)) + 1}'" + _t[_m.end():]
        open(_y, "w", encoding="utf-8").write(_t)
        log(f"versionCode -> {int(_m.group(1)) + 1}")
    _t = open(_y, encoding="utf-8").read()
    _vn = re.search(r"versionName:[^\n]*", _t)
    if _vn:
        _t = _t[:_vn.start()] + "versionName: '1.0 (QEMU 5.1.0)'" + _t[_vn.end():]
        open(_y, "w", encoding="utf-8").write(_t)
        log("versionName -> 1.0 (QEMU 5.1.0)")

# ---------- 6. Boost: манифест + хуки в активности ----------
mf = f"{W}/AndroidManifest.xml"
if os.path.exists(mf):
    man = open(mf, encoding="utf-8").read()
    man2 = re.sub(r"<application\b[^>]*>",
                  lambda m: set_attr(set_attr(m.group(0), "android:appCategory", "game"), "android:largeHeap", "true"),
                  man, count=1)
    # названия в манифесте записаны текстом (не через @string): Limbo -> QemuEmulator
    def _lbl(m):
        v = m.group(2)
        if v.startswith("@"):
            return m.group(0)
        if "Service" in v and ("Limbo" in v or "Qemu" in v):
            return m.group(1) + "QemuEmulator Service" + m.group(3)
        if "Limbo" in v or "QEMU" in v:
            return m.group(1) + NAME + m.group(3)
        return m.group(0)
    man2 = re.sub(r'(android:label=")([^"]*)(")', _lbl, man2)
    log("manifest labels: " + ", ".join(re.findall(r'android:label="([^"@][^"]*)"', man2)))
    if "android.permission.WAKE_LOCK" not in man2:
        man2 = man2.replace("<application", '<uses-permission android:name="android.permission.WAKE_LOCK"/>\n    <application', 1)
    # помощница Китти: загрузка модели из репозитория и голос (TTS виден на Android 11+ только через queries)
    if "android.permission.INTERNET" not in man2:
        man2 = man2.replace("<application", '<uses-permission android:name="android.permission.INTERNET"/>\n    <application', 1)
    if "android.intent.action.TTS_SERVICE" not in man2:
        q = '<queries>\n        <intent><action android:name="android.intent.action.TTS_SERVICE"/></intent>\n    </queries>\n    '
        if "<queries>" in man2:
            man2 = man2.replace("<queries>", "<queries>\n        <intent><action android:name=\"android.intent.action.TTS_SERVICE\"/></intent>", 1)
        else:
            man2 = man2.replace("<application", q + "<application", 1)
    open(mf, "w", encoding="utf-8").write(man2)
    log("manifest: appCategory=game, largeHeap, INTERNET, TTS queries")

    if os.path.exists(os.path.join(HERE, "perf", "dex", "classes.dex")):
        pkg = (re.search(r'package="([^"]+)"', man2) or [None, ""])[1]
        HOOK = ("    :qe_try_s\n"
                "    invoke-static {p0}, Lcom/qemuemu/boost/PerfBoost;->apply(Landroid/app/Activity;)V\n"
                "    :qe_try_e\n"
                "    .catchall {:qe_try_s .. :qe_try_e} :qe_catch\n"
                "    :qe_catch\n")
        hooked = 0
        for nm in set(re.findall(r'<activity\b[^>]*?android:name="([^"]+)"', man2)):
            full = pkg + nm if nm.startswith(".") else (nm if "." in nm else pkg + "." + nm)
            rel = full.replace(".", "/") + ".smali"
            for p in glob.glob(f"{W}/smali*/{rel}"):
                t = open(p, encoding="utf-8").read()
                if "PerfBoost" in t:
                    continue
                m = re.search(r"\.method [^\n]*onCreate\(Landroid/os/Bundle;\)V\n(.*?)\n\.end method", t, re.S)
                if not m:
                    continue
                body = m.group(0)
                sm = re.search(r"[ \t]*invoke-super \{p0, p1\}, L[^;]+;->onCreate\(Landroid/os/Bundle;\)V\n", body)
                if not sm:
                    continue
                newbody = body[:sm.end()] + HOOK + body[sm.end():]
                open(p, "w", encoding="utf-8").write(t.replace(body, newbody, 1))
                hooked += 1
                log(f"hooked: {full}")
        log(f"boost hooks: {hooked} activities")
    else:
        log("boost dex not found: hooks skipped")


# ---------- 7. Новые иконки (векторные, в стиле стекла) ----------
def C(cx, cy, r):
    return f"M{cx-r},{cy}a{r},{r} 0 1 0 {2*r},0a{r},{r} 0 1 0 {-2*r},0z"
def RR(x, y, w, h, r):
    return (f"M{x+r},{y}h{w-2*r}a{r},{r} 0 0 1 {r},{r}v{h-2*r}a{r},{r} 0 0 1 {-r},{r}"
            f"h{-(w-2*r)}a{r},{r} 0 0 1 {-r},{-r}v{-(h-2*r)}a{r},{r} 0 0 1 {r},{-r}z")
# роли: B тело (фон + контур), L линии (контур), A акцент-линии, D акцент-заливка
ICONS = {
 "cpu": [("B", RR(7,7,10,10,2)), ("D", RR(10,10,4,4,1)),
         ("L","M9,3v4M12,3v4M15,3v4M9,17v4M12,17v4M15,17v4M3,9h4M3,12h4M3,15h4M17,9h4M17,12h4M17,15h4")],
 "harddisk": [("B", RR(3,7,18,10,3)), ("L","M6.5,12h6"), ("D", C(17,12,1.2))],
 "drives": [("B", RR(3,4,18,7,2.5)), ("B", RR(3,13,18,7,2.5)), ("D", C(17,7.5,1)), ("D", C(17,16.5,1)), ("L","M6.5,7.5h5M6.5,16.5h5")],
 "cdrom": [("B", C(12,12,9)), ("A", C(12,12,2.6)), ("L","M12,5.5a6.5,6.5 0 0 1 6.5,6.5")],
 "floppy": [("B","M5,3h11l3,3v13a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2z"), ("A","M8,3v5h7v-5"), ("L","M8,21v-7h8v7")],
 "sdcard": [("B","M7,2h8l4,4v14a2,2 0 0 1 -2,2h-10a2,2 0 0 1 -2,-2v-16a2,2 0 0 1 2,-2z"), ("A","M10,6v3M13,6v3M16,6v3")],
 "folder": [("B","M3,7a2,2 0 0 1 2,-2h4l2,2h8a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2z"), ("A","M3,10h18")],
 "screen": [("B", RR(3,4,18,12,2)), ("L","M9,20h6M12,16v4"), ("A","M7,8h6")],
 "ui": [("B", RR(3,4,18,16,2.5)), ("L","M3,9h18"), ("D", C(6,6.5,0.8)), ("D", C(9,6.5,0.8)), ("A","M7,13h10M7,16h6")],
 "keyboard": [("B", RR(2,6,20,12,2.5)), ("A","M6,10h.01M9,10h.01M12,10h.01M15,10h.01M18,10h.01M6,13.5h.01M9,13.5h.01M12,13.5h.01M15,13.5h.01M18,13.5h.01"), ("L","M8,16h8")],
 "mouse": [("B","M12,2.5a5.5,5.5 0 0 1 5.5,5.5v8a5.5,5.5 0 0 1 -11,0v-8a5.5,5.5 0 0 1 5.5,-5.5z"), ("A","M12,2.5v6"), ("L","M6.5,8.5h11")],
 "network": [("B", C(12,12,9)), ("A","M3,12h18"), ("L","M12,3a14,14 0 0 1 0,18a14,14 0 0 1 0,-18")],
 "networkcard": [("B", RR(3,6,18,11,2)), ("L","M7,17v3M12,17v3M17,17v3"), ("A","M7,10.5h2M11,10.5h2M15,10.5h2")],
 "dnsserver": [("B", RR(3,3,18,7,2)), ("B", RR(3,14,18,7,2)), ("D", C(7,6.5,1)), ("D", C(7,17.5,1)), ("L","M11,6.5h6M11,17.5h6M12,10v4")],
 "audiocard": [("B","M3,9.5v5h4l5,4v-13l-5,4z"), ("A","M15.5,9a4,4 0 0 1 0,6M18,6.5a8,8 0 0 1 0,11")],
 "bios_chip": [("B", RR(6,3,12,18,2)), ("D", C(12,6.5,1.2)), ("L","M3,8h3M3,12h3M3,16h3M18,8h3M18,12h3M18,16h3"), ("A","M9.5,12h5M9.5,15.5h5")],
 "machinetype": [("B", RR(3,3,18,18,2.5)), ("D", RR(6.5,6.5,5,5,1)), ("L","M14.5,7.5h3M14.5,10.5h3M6.5,15h11M6.5,18h6")],
 "arch": [("B","M12,3l9,5l-9,5l-9,-5z"), ("A","M3,12.5l9,5l9,-5"), ("L","M3,16.5l9,5l9,-5")],
 "advanced": [("L","M4,7h9M19,7h1M4,12h1M11,12h9M4,17h9M19,17h1"), ("B", C(16,7,2.4)), ("B", C(8,12,2.4)), ("B", C(16,17,2.4))],
 "sysfile": [("B","M6,2.5h8l5,5v14h-13z"), ("L","M14,2.5v5h5"), ("A","M9,12.5h6M9,16.5h6")],
 "snapshot": [("B","M3,8a2,2 0 0 1 2,-2h2.5l1.5,-2.5h6l1.5,2.5h2a2,2 0 0 1 2,2v10a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2z"), ("A", C(12,13,3.6))],
 "refresh": [("L","M20,12a8,8 0 1 1 -2.4,-5.7"), ("A","M20,4v5h-5")],
 "reset": [("L","M19.5,12a7.5,7.5 0 1 1 -2.2,-5.3"), ("A","M19.5,4.5v4.8h-4.8"), ("D", C(12,12,1.6))],
 "play": [("B","M8,5.5v13l11,-6.5z"), ("A","M8,5.5v13l11,-6.5z")],
 "stop": [("B", RR(6,6,12,12,2.5)), ("A", RR(6,6,12,12,2.5))],
 "pause": [("B", RR(6,5,4,14,1.5)), ("B", RR(14,5,4,14,1.5))],
 "close": [("A","M6,6l12,12M18,6l-12,12")],
 "exportvms": [("A","M12,15V3M8,7l4,-4l4,4"), ("L","M5,13v6a1,1 0 0 0 1,1h12a1,1 0 0 0 1,-1v-6")],
 "importvms": [("A","M12,3v12M8,11l4,4l4,-4"), ("L","M5,13v6a1,1 0 0 0 1,1h12a1,1 0 0 0 1,-1v-6")],
 "help": [("B", C(12,12,9)), ("L", C(12,12,3.8)), ("A","M5.6,5.6l3.7,3.7M14.7,14.7l3.7,3.7M18.4,5.6l-3.7,3.7M9.3,14.7l-3.7,3.7")],
 "install": [("A","M12,3v11M8,10l4,4l4,-4"), ("B","M4,15v4a1,1 0 0 0 1,1h14a1,1 0 0 0 1,-1v-4z")],
 "on": [("T","M12,2.8a6.2,6.2 0 0 0 -3.6,11.3v1.4h7.2v-1.4a6.2,6.2 0 0 0 -3.6,-11.3z"), ("A","M9,18.5h6M10.2,21.2h3.6"), ("D","M12,6.2a3,3 0 0 1 3,3")],
 "off": [("L","M12,2.8a6.2,6.2 0 0 0 -3.6,11.3v1.4h7.2v-1.4a6.2,6.2 0 0 0 -3.6,-11.3z"), ("L","M9,18.5h6M10.2,21.2h3.6")],
 "shutdown": [("A","M12,3v9"), ("L","M17.5,6.5a8,8 0 1 1 -11,0")],
 "settings": [("B", C(12,12,3.2)), ("L","M12,2.5v3M12,18.5v3M2.5,12h3M18.5,12h3M5.3,5.3l2.1,2.1M16.6,16.6l2.1,2.1M18.7,5.3l-2.1,2.1M7.4,16.6l-2.1,2.1"), ("A", C(12,12,7))],
 "delete": [("B","M6,7h12l-1,13a1,1 0 0 1 -1,1h-8a1,1 0 0 1 -1,-1z"), ("L","M4,7h16M9,7v-2a1,1 0 0 1 1,-1h4a1,1 0 0 1 1,1v2"), ("A","M10,11v6M14,11v6")],
 "savestate": [("B","M5,3h11l3,3v13a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2z"), ("A","M8,3v5h7v-5"), ("D", C(12,15,2.4))],
 "screen_shot": [("L","M4,8V6a2,2 0 0 1 2,-2h2M16,4h2a2,2 0 0 1 2,2v2M20,16v2a2,2 0 0 1 -2,2h-2M8,20H6a2,2 0 0 1 -2,-2v-2"), ("A", C(12,12,3.4))],
 "exit": [("L","M10,4H6a2,2 0 0 0 -2,2v12a2,2 0 0 0 2,2h4"), ("A","M15,8l4,4l-4,4M19,12H9")],
}
SIZES = {"close": 24, "help": 40, "install": 40, "on": 40, "off": 40, "pause": 32, "shutdown": 32,
         "settings": 32, "delete": 32, "savestate": 32, "screen_shot": 32, "exit": 32, "refresh": 32,
         "exportvms": 40, "importvms": 40}
STROKE, ACC, FILL = "#EAF0FF", "#00E5C3", "#557C5CFF"
def vector(name):
    sz = SIZES.get(name, 48)
    out = [f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{sz}dp" android:height="{sz}dp" android:viewportWidth="24" android:viewportHeight="24">']
    for role, d in ICONS[name]:
        if role == "B":
            a = f'android:fillColor="{FILL}" android:strokeColor="{STROKE}" android:strokeWidth="1.5"'
        elif role == "T":
            a = f'android:fillColor="#8800E5C3" android:strokeColor="{STROKE}" android:strokeWidth="1.5"'
        elif role == "L":
            a = f'android:strokeColor="{STROKE}" android:strokeWidth="1.5"'
        elif role == "A":
            a = f'android:strokeColor="{ACC}" android:strokeWidth="1.7"'
        else:
            a = f'android:fillColor="{ACC}"'
        extra = ' android:strokeLineCap="round" android:strokeLineJoin="round"' if role != "D" else ""
        out.append(f'    <path android:pathData="{d}" {a}{extra}/>')
    out.append("</vector>")
    return "\n".join(out) + "\n"

_n = 0
for _name in ICONS:
    for _old in glob.glob(f"{W}/res/drawable*/{_name}.png") + glob.glob(f"{W}/res/drawable*/{_name}.webp"):
        try:
            os.remove(_old)
        except OSError:
            pass
    open(f"{W}/res/drawable/{_name}.xml", "w", encoding="utf-8").write(HDR + vector(_name))
    _n += 1
log(f"icons: {_n} vector icons written")

# ---------- 8. Переключатели в разделе «Дополнительно» ----------
for _lf in glob.glob(f"{W}/res/layout*/limbo_main.xml"):
    _t = open(_lf, encoding="utf-8").read()
    _m = re.search(r'<LinearLayout\b[^>]*android:id="@id/extraparamsl"[^>]*>', _t)
    def _row(cid, title, hint):
        return (
            '<LinearLayout android:orientation="vertical" android:padding="10dp" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            '    <LinearLayout android:gravity="center_vertical" android:orientation="horizontal" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            f'        <TextView android:textSize="16sp" android:textStyle="bold" android:layout_width="0dp" '
            f'android:layout_height="wrap_content" android:layout_weight="1" android:text="{title}"/>\n'
            f'        <CheckBox android:id="@+id/{cid}" android:layout_width="wrap_content" '
            'android:layout_height="wrap_content"/>\n'
            '    </LinearLayout>\n'
            f'    <TextView android:textSize="12sp" android:textColor="@color/qe_text2" '
            f'android:layout_width="match_parent" android:layout_height="wrap_content" android:text="{hint}"/>\n'
            '</LinearLayout>\n')
    def _profile_row():
        return (
            '<LinearLayout android:orientation="vertical" android:padding="10dp" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            '    <TextView android:textSize="16sp" android:textStyle="bold" android:layout_width="match_parent" '
            'android:layout_height="wrap_content" android:text="Профиль производительности"/>\n'
            '    <Spinner android:id="@+id/qe_profile_val" android:layout_width="match_parent" '
            'android:layout_height="wrap_content"/>\n'
            '    <TextView android:textSize="12sp" android:textColor="@color/qe_text2" '
            'android:layout_width="match_parent" android:layout_height="wrap_content" '
            'android:text="Подставляет параметры QEMU под систему в Extra params этой машины (процессор, таймеры, кэш TCG)"/>\n'
            '</LinearLayout>\n')
    def _auto_row():
        return (
            '<LinearLayout android:orientation="vertical" android:padding="10dp" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            '    <Button android:id="@+id/qe_auto_btn" android:layout_width="match_parent" '
            'android:layout_height="wrap_content" android:text="Подобрать настройки под это устройство"/>\n'
            '    <TextView android:textSize="12sp" android:textColor="@color/qe_text2" '
            'android:layout_width="match_parent" android:layout_height="wrap_content" '
            'android:text="Считает ядра и память под ваше устройство и выбранную систему, выключает MTTCG, добавляет параметры QEMU"/>\n'
            '</LinearLayout>\n')
    def _log_row():
        return (
            '<LinearLayout android:orientation="vertical" android:padding="10dp" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            '    <Button android:id="@+id/qe_log_btn" android:layout_width="match_parent" '
            'android:layout_height="wrap_content" android:text="Показать журнал эмулятора (диагностика)"/>\n'
            '    <TextView android:textSize="12sp" android:textColor="@color/qe_text2" '
            'android:layout_width="match_parent" android:layout_height="wrap_content" '
            'android:text="Если экран не появился или система падает: нажмите после запуска, скопируйте текст и пришлите разработчику"/>\n'
            '</LinearLayout>\n')
    def _vm_row():
        return (
            '<LinearLayout android:orientation="vertical" android:padding="10dp" '
            'android:layout_width="match_parent" android:layout_height="wrap_content">\n'
            '    <Button android:id="@+id/qe_vm_btn" android:layout_width="match_parent" '
            'android:layout_height="wrap_content" android:text="Управление запущенной машиной"/>\n'
            '    <TextView android:textSize="12sp" android:textColor="@color/qe_text2" '
            'android:layout_width="match_parent" android:layout_height="wrap_content" '
            'android:text="Как в VirtualBox и VMware: Ctrl+Alt+Del и другие клавиши, пауза, перезагрузка, выключение, снимки состояния"/>\n'
            '</LinearLayout>\n')
    if _m and "qe_boost_val" not in _t:
        _ins = (_vm_row() + _auto_row() + _profile_row() + _row("qe_boost_val", "Максимальный приоритет (ускорение)",
                     "Высокий приоритет потоков эмулятора, экран не гаснет, процессор не засыпает")
                + _row("qe_fast_val", "Быстрая загрузка систем",
                       "Для выбранной машины: без меню загрузки BIOS и без таймера HPET. "
                       "Добавляет параметры в Extra params")
                + _row("qe_mybios_val", "Мой BIOS с меню загрузки",
                       "Запускает машину с вашим BIOS (bios-qemuemulator-bootmenu.bin) через параметр -bios. Выбор этого BIOS в списке «Загрузка» делает то же самое")
                + _row("qe_share_val", "Общая папка с телефоном",
                       "Папка QemuEmulator/Share на телефоне видна в Windows как отдельный диск. Удобно переносить файлы и установщики. Размер до ~500 МБ")
                + _row("qe_sharerw_val", "Разрешить запись из системы",
                       "Экспериментально: система сможет сохранять файлы в эту папку. Не меняйте папку на телефоне, пока машина запущена")
                + _row("qe_vmbtn_val", "Кнопка «VM» в окне машины",
                       "Маленькая кнопка в углу экрана запущенной машины: открывает то же меню управления")
                + _row("qe_mon_val", "Монитор производительности",
                       "В окне машины: загрузка процессора, главный поток, память, температура и перегрев")
                + _log_row())
        _t = _t[:_m.start()] + _ins + _t[_m.start():]
        open(_lf, "w", encoding="utf-8").write(_t)
        log(f"advanced switches added: {os.path.relpath(_lf, W)}")
    elif "qe_boost_val" in _t:
        log(f"advanced switches already present: {os.path.relpath(_lf, W)}")
    else:
        log(f"advanced: extraparamsl not found in {os.path.relpath(_lf, W)}")
