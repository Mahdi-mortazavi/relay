#!/usr/bin/env python3
"""Draws every picture the READMEs and the store listing use, in the app's own look (DESIGN.md).

    pip install fonttools uharfbuzz playwright pillow
    python3 scripts/readme-media.py [--inter <Inter .otf folder>] [--chrome <path>]

The SVGs hold no text, only outlines: GitHub shows them with whatever fonts a reader has,
and a missing one breaks Persian apart. The pictures of the apps are the real screens, taken by the
device tests and kept in docs/assets/screens.
"""
import argparse
import base64
import tempfile
from pathlib import Path

import uharfbuzz as hb
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "docs/assets"
SCREENS = ASSETS / "screens"
ESTEDAD = ROOT / "android/app/src/main/assets/fonts/Estedad[wght].ttf"

GROUND, PANEL, INK, INK2, MUTED, RULE, EDGE = "#091111", "#131D1C", "#EAF0EF", "#C0C9C9", "#9BA8A6", "#26302F", "#6A7876"
READY, ACCENT, ACCENT_INK = "#C0C9C9", "#4ADFBF", "#05201B"

args = argparse.ArgumentParser()
args.add_argument("--inter", default="/usr/share/fonts/opentype/inter")
args.add_argument("--chrome", default="/usr/bin/google-chrome")
args = args.parse_args()

# --- text as outlines ---------------------------------------------------------------

WEIGHTS = {400: "Regular", 500: "Medium", 600: "SemiBold", 700: "Bold"}
_fonts = {}


def font(persian, weight):
    key = persian, weight
    if key not in _fonts:
        if persian:
            tt = instantiateVariableFont(TTFont(ESTEDAD), {"wght": weight})
        else:
            tt = TTFont(f"{args.inter}/Inter-{WEIGHTS[weight]}.otf")
        with tempfile.NamedTemporaryFile(suffix=".ttf") as f:
            tt.save(f.name)
            face = hb.Face(hb.Blob.from_file_path(f.name))
        _fonts[key] = tt, tt.getGlyphSet(), hb.Font(face), face.upem
    return _fonts[key]


def text(x, y, s, size, weight=400, fill=INK, anchor="start", extra=""):
    """[s] with its baseline at [y]. Words in Latin letters inside a Persian line keep their order."""
    persian = any("\u0600" <= c <= "\u06ff" for c in s)
    runs = []
    if persian:
        import re
        for part in reversed(re.findall(r"[A-Za-z0-9][A-Za-z0-9.\-]*(?: [A-Za-z][A-Za-z0-9.\-]*)*|[^A-Za-z0-9]+", s)):
            runs.append((part, not part[0].isascii() or part[0] in " .،"))
    else:
        runs.append((s, False))
    paths, at = [], 0.0
    for part, fa in runs:
        tt, glyphs, shaper, upem = font(fa, weight)
        buf = hb.Buffer()
        buf.add_str(part)
        buf.guess_segment_properties()
        if fa:
            buf.direction, buf.script = "rtl", "Arab"
        hb.shape(shaper, buf, {"kern": True, "liga": True})
        k = size / upem
        for info, pos in zip(buf.glyph_infos, buf.glyph_positions):
            pen = SVGPathPen(glyphs, ntos=lambda v: f"{v:.1f}".rstrip("0").rstrip("."))
            glyphs[tt.getGlyphName(info.codepoint)].draw(
                TransformPen(pen, (k, 0, 0, -k, at + pos.x_offset * k, -pos.y_offset * k)))
            paths.append(pen.getCommands())
            at += pos.x_advance * k
    x -= {"start": 0, "middle": at / 2, "end": at}[anchor]
    return f'<path transform="translate({x:.1f} {y})" fill="{fill}" {extra}d="{"".join(paths)}"/>'


# --- the span -------------------------------------------------------------------------

def span(x, y, w, extra=""):
    """The app's arc with its feet at y: M24,168 C24,-20 296,-20 296,168, whatever its width."""
    k = w / 272
    return f'M{x},{y} C{x},{y - 188 * k:.1f} {x + w},{y - 188 * k:.1f} {x + w},{y}'


def phone(x, y, h, color, width):
    w = h * .56
    return (f'<rect x="{x - w / 2:.1f}" y="{y}" width="{w:.1f}" height="{h}" rx="{h * .13:.1f}" fill="none" stroke="{color}" stroke-width="{width}"/>'
            f'<path d="M{x - h * .08:.1f},{y + h * .83:.1f}h{h * .16:.1f}" stroke="{color}" stroke-width="{width}" stroke-linecap="round"/>')


def laptop(x, y, h, color, width):
    w = h * 1.2
    return (f'<rect x="{x - w / 2:.1f}" y="{y + h * .1:.1f}" width="{w:.1f}" height="{h * .7:.1f}" rx="{h * .1:.1f}" fill="none" stroke="{color}" stroke-width="{width}"/>'
            f'<path d="M{x - w * .68:.1f},{y + h * .96:.1f}h{w * 1.36:.1f}" stroke="{color}" stroke-width="{width}" stroke-linecap="round"/>')


# The first frame of every animation is not the resting one here, so without motion, and
# where animation is off, the arc is simply whole.
MOTION = f"""
.fill{{stroke-dasharray:1;animation:fill 2.4s cubic-bezier(.3,0,.1,1) .3s both}}
@keyframes fill{{0%{{stroke-dashoffset:1;stroke:{READY}}}45%,58%{{stroke-dashoffset:.5;stroke:{READY}}}100%{{stroke-dashoffset:0;stroke:{ACCENT}}}}}
.flow{{stroke-dasharray:.0001 .1;opacity:.5;animation:come .6s linear 2.6s backwards,flow 1.6s linear infinite}}
@keyframes flow{{to{{stroke-dashoffset:-.1001}}}}
@keyframes come{{0%{{opacity:0}}100%{{opacity:.5}}}}
.pc{{animation:pc .5s linear 2.3s both}}
@keyframes pc{{0%{{stroke:{EDGE}}}100%{{stroke:{INK}}}}}
@media (prefers-reduced-motion:reduce){{*{{animation:none!important}}.flow{{display:none}}}}
"""


def bridge(x, y, w, stroke, moving=True, icon=46):
    d = span(x, y, w)
    line = f'd="{d}" fill="none" stroke-linecap="round" pathLength="1"'
    out = [f'<path {line} stroke="{EDGE}" stroke-width="{stroke}"/>',
           f'<path {line} stroke="{GROUND}" stroke-width="{stroke - 5}"/>',
           f'<path class="fill" {line} stroke="{ACCENT}" stroke-width="{stroke}"/>']
    if moving:
        out.append(f'<path class="flow" {line} stroke="{ACCENT_INK}" stroke-width="{stroke * .2:.1f}"/>')
    out.append(phone(x, y + stroke * .95, icon, INK, 4))
    out.append(f'<g class="pc" stroke="{INK}">' + laptop(x + w, y + stroke * .95, icon, "inherit", 4).replace('stroke="inherit" ', "") + "</g>")
    return "".join(out)


def svg(name, w, h, title, body, radius=24, style=""):
    (ASSETS / name).write_text(
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" role="img" aria-label="{title}">\n'
        f'<!-- Drawn by scripts/readme-media.py. Change that, not this. -->\n<title>{title}</title>'
        + (f"<style>{style}</style>" if style else "")
        + f'<rect width="{w}" height="{h}" rx="{radius}" fill="{GROUND}"/>{body}</svg>\n')


TITLE = "Relay: your phone’s internet, on your PC. اینترنت گوشی‌ات، روی کامپیوترت"


def cover():
    wide = (text(56, 84, "Relay", 34, 700)
            + text(1224, 82, "Free and open source", 22, 500, MUTED, "end")
            + bridge(290, 440, 700, 62)
            + text(640, 312, "Your phone’s internet,", 50, 700, anchor="middle")
            + text(640, 374, "on your PC", 50, 700, anchor="middle")
            + text(640, 430, "اینترنت گوشی‌ات، روی کامپیوترت", 28, 600, ACCENT, "middle")
            + text(640, 598, "Every app, through an encrypted WireGuard tunnel. Your VPN comes along.", 25, 500, INK2, "middle"))
    svg("cover.svg", 1280, 640, TITLE, wide, 28, MOTION)
    narrow = (text(44, 78, "Relay", 38, 700)
              + bridge(82, 500, 556, 54, icon=48)
              + text(360, 372, "Your phone’s", 50, 700, anchor="middle")
              + text(360, 432, "internet, on", 50, 700, anchor="middle")
              + text(360, 492, "your PC", 50, 700, anchor="middle")
              + text(360, 682, "اینترنت گوشی‌ات، روی کامپیوترت", 34, 600, ACCENT, "middle")
              + text(360, 738, "Encrypted. Your VPN comes along.", 29, 500, INK2, "middle"))
    svg("cover-mobile.svg", 720, 800, TITLE, narrow, 28, MOTION)


# --- how it works ---------------------------------------------------------------------

def how():
    words = {
        "": dict(title="How Relay works: the phone’s internet, or its VPN, reaches every app on the PC through one encrypted tunnel",
                 net=["The internet", "mobile data, Wi-Fi", "or the phone’s VPN"], phone=["Your phone", "asks you before", "a PC gets in"],
                 tunnel="WireGuard tunnel", over="over Wi-Fi, hotspot or USB", pc=["Your PC", "every app,", "TCP and UDP"], none="No server and no account in between"),
        "-fa": dict(title="رله چطور کار می‌کند: اینترنت گوشی یا VPN آن، از یک تونل رمزنگاری‌شده به همهٔ برنامه‌های کامپیوتر می‌رسد",
                    net=["اینترنت", "اینترنت همراه، وای‌فای", "یا VPN گوشی"], phone=["گوشی تو", "قبل از ورود کامپیوتر", "از تو می‌پرسد"],
                    tunnel="تونل WireGuard", over="روی وای‌فای، هات‌اسپات یا USB", pc=["کامپیوترت", "همهٔ برنامه‌ها،", "هم TCP هم UDP"], none="نه سروری در میانه هست، نه حساب کاربری"),
    }
    for suffix, w in words.items():
        fa = bool(suffix)
        at = lambda x: 1200 - x if fa else x  # Persian reads from the right.
        lines = lambda x, l: (text(x, 306, l[0], 25, 700, anchor="middle") + text(x, 338, l[1], 19, 400, INK2, "middle")
                              + text(x, 366, l[2], 19, 400, INK2, "middle"))
        a, b = sorted((at(556), at(1000)))
        arrow = f'M{at(250)},196 H{at(400)}'
        body = (f'<g fill="none" stroke="{INK}" stroke-width="4"><circle cx="{at(170)}" cy="196" r="42"/>'
                f'<ellipse cx="{at(170)}" cy="196" rx="18" ry="42"/><path d="M{at(170) - 42},196h84"/></g>'
                + f'<path class="flow2" d="{arrow}" fill="none" stroke="{MUTED}" stroke-width="7" stroke-linecap="round" stroke-dasharray="0 18"/>'
                + phone(at(480), 146, 100, INK, 4.5)
                + f'<path d="M{a},226 C{a},46 {b},46 {b},226" fill="none" stroke="{ACCENT}" stroke-width="26" stroke-linecap="round"/>'
                + laptop(at(1090), 150, 92, INK, 4.5)
                + text(at(778), 186, w["tunnel"], 25, 700, anchor="middle") + text(at(778), 218, w["over"], 19, 400, INK2, "middle")
                + lines(at(170), w["net"]) + lines(at(480), w["phone"]) + lines(at(1090), w["pc"])
                + text(600, 436, w["none"], 20, 500, MUTED, "middle"))
        style = (".flow2{animation:f2 1.2s linear infinite}@keyframes f2{to{stroke-dashoffset:-36}}"
                 "@media (prefers-reduced-motion:reduce){*{animation:none!important}}")
        svg(f"readme/how-it-works{suffix}.svg", 1200, 470, w["title"], body, 24, style)


# --- buttons and small icons ------------------------------------------------------------

def button(name, label, main=True):
    w = 236
    fill, edge, ink = (ACCENT, ACCENT, ACCENT_INK) if main else (PANEL, EDGE, INK)
    (ASSETS / name).write_text(
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} 52" width="{w}" height="52" role="img" aria-label="{label}">'
        f'<rect x="1" y="1" width="{w - 2}" height="50" rx="14" fill="{fill}" stroke="{edge}" stroke-width="1.5"/>'
        + text(w / 2, 32.5, label, 17, 600, ink, "middle") + "</svg>\n")


def buttons():
    button("btn-windows.svg", "Download for Windows")
    button("btn-android.svg", "Download for Android")
    button("btn-guide-fa.svg", "راهنمای فارسی", False)
    button("btn-windows-fa.svg", "دانلود برای ویندوز")
    button("btn-android-fa.svg", "دانلود برای اندروید")
    button("btn-english.svg", "Read in English", False)


def icons():
    """The six drawings stay; their tile takes the app's colours."""
    import re
    for f in sorted((ASSETS / "readme").glob("icon-*.svg")):
        s = f.read_text()
        s = re.sub(r"<defs>.*?</defs>", "", s, flags=re.S)
        s = re.sub(r'(<rect x="1" y="1" width="62" height="62" rx="17") fill="[^"]*" stroke="[^"]*"', rf'\1 fill="{GROUND}" stroke="{RULE}"', s)
        s = s.replace("url(#stroke)", ACCENT).replace("url(#accent)", ACCENT)
        f.write_text(s)


# --- pictures of the real apps ------------------------------------------------------------

def data(name):
    f = SCREENS / name
    return f"data:image/{'jpeg' if f.suffix == '.jpg' else 'png'};base64," + base64.b64encode(f.read_bytes()).decode()


CSS = f"""*{{margin:0;box-sizing:border-box}}body{{background:{GROUND};color:{INK};font-family:Inter,sans-serif;overflow:hidden;position:relative}}
.fa{{font-family:Estedad,Inter}}@font-face{{font-family:Estedad;src:url(data:font/ttf;base64,%s);font-weight:100 900}}
.p{{border:7px solid #2A3534;border-radius:44px;overflow:hidden;display:block;background:{GROUND}}}.p img{{width:100%%;display:block}}
.w{{border:1.5px solid #3A4746;border-radius:16px;overflow:hidden}}.w img{{width:100%%;display:block}}
.at{{position:absolute}}h2{{font-size:34px;font-weight:700;line-height:1.25}}p{{font-size:23px;line-height:1.5;color:{INK2}}}
.n{{color:{ACCENT};font-weight:700;font-size:27px}}"""


def demo(shot, lang, w):
    """The three steps as a loop of the real screens. The names of the old pictures stay, for links to them."""
    from PIL import Image
    steps = w["steps"]
    scenes = [("start", None, steps[0][1], 1500), ("code", "found", steps[1][1], 2200),
              ("allow", "found", steps[2][1], 1800), ("online", "connected", w["done"], 3400)]
    frames, times = [], []
    with tempfile.TemporaryDirectory() as tmp:
        for i, (phone_screen, pc, caption, ms) in enumerate(scenes):
            window = f'<div class="w" style="width:340px"><img src="{data(f"windows-{pc}-{lang}.png")}"></div>' if pc else '<div style="width:340px"></div>'
            dots = "".join(f'<i style="width:44px;height:6px;border-radius:3px;background:{ACCENT if j <= i else RULE}"></i>' for j in range(4))
            shot(f"{tmp}/{i}.png", 900, 740,
                 f'<div class="fa" dir="{"rtl" if lang == "fa" else "ltr"}" style="text-align:center;padding-top:32px"><h2 style="font-size:38px">{caption}</h2>'
                 f'<div style="display:flex;gap:10px;justify-content:center;margin:16px 0 26px">{dots}</div>'
                 f'<div style="display:flex;gap:90px;justify-content:center;align-items:center;height:570px">'
                 f'<div class="p" style="width:266px;border-width:6px;border-radius:38px"><img src="{data(f"android-{phone_screen}-{lang}.jpg")}"></div>{window}</div></div>', 1)
            frames.append(Image.open(f"{tmp}/{i}.png").convert("RGB"))
            times.append(ms)
        out, ms = [], []
        for i, f in enumerate(frames):
            out.append(f)
            ms.append(times[i])
            for k in range(1, 5):
                out.append(Image.blend(f, frames[(i + 1) % len(frames)], k / 5))
                ms.append(50)
    palette = frames[-1].quantize(128, dither=Image.Dither.NONE)
    out = [f.quantize(palette=palette, dither=Image.Dither.NONE) for f in out]
    out[0].save(ASSETS / f"relay-demo{'' if lang == 'en' else '-fa'}.gif", save_all=True, append_images=out[1:], duration=ms, loop=0, optimize=True)
    if lang == "en":
        Image.open(SCREENS / "android-code-en.jpg").save(ASSETS / "android-sharing.png")
        Image.open(SCREENS / "windows-found-en.png").save(ASSETS / "windows-idle.png")


def pictures():
    from playwright.sync_api import sync_playwright
    css = CSS % base64.b64encode(ESTEDAD.read_bytes()).decode()
    words = {
        "en": dict(steps=[("1", "Tap Start Sharing", "on the phone"), ("2", "Click your phone", "in Relay on the PC"), ("3", "Tap Allow", "and the PC is online")], done="Online. Every app on the PC."),
        "fa": dict(steps=[("۱", "«شروع اشتراک‌گذاری» را بزن", "روی گوشی"), ("۲", "روی گوشی‌ات کلیک کن", "در رلهٔ کامپیوتر"), ("۳", "«اجازه دادن» را بزن", "و کامپیوتر آنلاین می‌شود")], done="آنلاین شد؛ همهٔ برنامه‌های کامپیوتر."),
    }
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=args.chrome, args=["--no-sandbox"])

        def shot(path, w, h, body, scale=2, cls="", quality=None):
            page = browser.new_page(viewport={"width": w, "height": h}, device_scale_factor=scale)
            page.set_content(f'<style>{css}body{{width:{w}px;height:{h}px}}</style><body class="{cls}">{body}</body>')
            page.wait_for_timeout(300)
            Path(path).parent.mkdir(parents=True, exist_ok=True)
            page.screenshot(path=str(path), **({"type": "jpeg", "quality": quality} if quality else {}))
            page.close()

        for lang, w in words.items():
            rtl = lang == "fa"
            screens = [f'<div class="p" style="width:290px">\n<img src="{data(f"android-start-{lang}.jpg")}"></div>',
                       f'<div class="w" style="width:380px"><img src="{data(f"windows-found-{lang}.png")}"></div>',
                       f'<div class="p" style="width:290px"><img src="{data(f"android-allow-{lang}.jpg")}"></div>']
            cells = "".join(
                f'<div style="width:400px;text-align:center"><div class="n">{n}</div><h2>{a}</h2><p>{b}</p>'
                f'<div style="height:640px;display:flex;align-items:center;justify-content:center;margin-top:26px">{s}</div></div>'
                for (n, a, b), s in zip(w["steps"], screens))
            shot(ASSETS / f"steps-{lang}.jpg", 1280, 880,
                 f'<div dir="{"rtl" if rtl else "ltr"}" style="display:flex;justify-content:center;gap:10px;padding-top:44px">{cells}</div>', 1.5, "fa" if rtl else "", 90)
            shot(ASSETS / f"online-{lang}.jpg", 1280, 760,
                 f'<div style="display:flex;justify-content:center;align-items:center;gap:110px;height:100%;direction:{"rtl" if rtl else "ltr"}">'
                 f'<div class="p" style="width:320px"><img src="{data(f"android-online-{lang}.jpg")}"></div>'
                 f'<div class="w" style="width:410px"><img src="{data(f"windows-connected-{lang}.png")}"></div></div>', 1.5, "", 90)

            demo(shot, lang, w)

        still = lambda name: (ASSETS / name).read_text().replace("<style>", "<style>.flow{display:none!important}*{animation:none!important}")
        shot(ASSETS / "social-preview.png", 1280, 640, f'<style>svg{{display:block}}svg>rect:first-of-type{{rx:0}}</style>{still("cover.svg")}', 1)
        store = ROOT / "fastlane/metadata/android"
        for lang, folder in (("en", "en-US"), ("fa", "fa")):
            images = store / folder / "images"
            shot(images / "featureGraphic.png", 1024, 500,
                 f'<div style="height:512px;margin-top:-6px;display:flex;justify-content:center"><style>svg{{display:block;height:512px;width:1024px}}svg>rect:first-of-type{{rx:0}}</style>{still("cover.svg")}</div>', 1)
            from PIL import Image
            for i, name in enumerate(("online", "start", "code", "allow", "vpn"), 1):
                out = images / "phoneScreenshots" / f"{i}_{name}.jpg"
                out.parent.mkdir(parents=True, exist_ok=True)
                Image.open(SCREENS / f"android-{name}-{lang}.jpg").save(out, quality=88)
            page = browser.new_page(viewport={"width": 512, "height": 512})
            page.set_content("<style>body{margin:0}</style>" + (ASSETS / "icon.svg").read_text())
            page.screenshot(path=str(images / "icon.png"), omit_background=True)
            page.close()
        browser.close()


cover()
how()
buttons()
icons()
pictures()
