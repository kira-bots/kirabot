"""Export native icon formats from kira.svg. Requires CairoSVG and Pillow."""
from io import BytesIO
from pathlib import Path
import xml.etree.ElementTree as ET

import cairosvg
from PIL import Image, ImageDraw, ImageOps


BRAND = Path(__file__).resolve().parent
ROOT = BRAND.parent.parent
ANDROID = ROOT / "app/android/src/main/res"
IOS = ROOT / "app/ios/Kira/Assets.xcassets/AppIcon.appiconset"
DESKTOP = ROOT / "app/desktop"
SVG = (BRAND / "kira.svg").read_bytes()
source = ET.fromstring(SVG)


def element(name):
    return source.find(f".//*[@id='{name}']")


def render(svg):
    return Image.open(BytesIO(cairosvg.svg2png(bytestring=svg))).convert("RGBA")


def tile(size, proportion, background, glyph, offset=(0, 0)):
    canvas = Image.new("RGBA", (size, size), background)
    limit = round(size * proportion)
    mark = ImageOps.contain(glyph, (limit, limit), Image.Resampling.LANCZOS)
    canvas.alpha_composite(mark, ((size - mark.width) // 2 + offset[0], (size - mark.height) // 2 + offset[1]))
    return canvas


def rounded(image):
    alpha = Image.new("L", image.size)
    ImageDraw.Draw(alpha).rounded_rectangle(
        (0, 0, image.width - 1, image.height - 1), radius=image.width * .22, fill=255
    )
    image.putalpha(alpha)
    return image


def native_vector(size, extent, color, offset=(0, 0)):
    scale = extent / max(glyph.size)
    x = size / 2 - (box[0] + box[2]) * scale / 2 + offset[0]
    y = size / 2 - (box[1] + box[3]) * scale / 2 + offset[1]
    return f'''<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{size}dp" android:height="{size}dp" android:viewportWidth="{size}" android:viewportHeight="{size}">
    <group android:scaleX="{scale:.7f}" android:scaleY="{scale:.7f}" android:translateX="{x:.4f}" android:translateY="{y:.4f}">
        <path android:fillColor="{color}" android:fillType="evenOdd"
            android:pathData="{silhouette}" />
    </group>
</vector>
'''


render(SVG).convert("RGB").save(BRAND / "kira-character.png", optimize=True)
background = element("background")
paper = background.get("fill")
source.remove(background)
mark = render(ET.tostring(source))
box = mark.getbbox()
glyph = mark.crop(box)
silhouette = " ".join(element(key).get("d") for key in ("body", "star", "monochrome-eye-cutouts"))
(BRAND / "kira-k.svg").write_text(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="215 220 700 845">'
    f'<path fill="currentColor" fill-rule="evenodd" d="{silhouette}"/></svg>\n'
)

gray = ImageOps.colorize(ImageOps.grayscale(glyph), "#787878", "#fcfcfc").convert("RGBA")
gray.putalpha(glyph.getchannel("A"))
for name, fill, mark in (("default", paper, glyph), ("dark", "#18243a", glyph), ("tinted", "#111111", gray)):
    tile(1024, .835, fill, mark).convert("RGB").save(IOS / f"Kira-{name}.png", optimize=True)

for density, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
    legacy = rounded(tile(size * 4, .835, paper, glyph)).resize((size, size), Image.Resampling.LANCZOS)
    legacy.save(ANDROID / f"mipmap-{density}/ic_launcher.png", optimize=True)

# The silhouette leans toward its star. Centre its enclosing circle just above the tile midpoint.
# On the 432px export, all antialiased pixels stay inside Android's 132px guaranteed radius.
adaptive_extent = 222
adaptive_offset = (1, -1)
tile(432, adaptive_extent / 432, (0, 0, 0, 0), glyph, adaptive_offset).save(
    ANDROID / "drawable-xxxhdpi/kira_launcher_foreground.webp", lossless=True, method=6
)
(ANDROID / "values/launcher_colors.xml").write_text(
    f'<resources>\n    <color name="kira_launcher_ink">{paper}</color>\n</resources>\n'
)
(ANDROID / "drawable/kira_launcher_monochrome.xml").write_text(
    native_vector(108, adaptive_extent / 4, "#FFFFFF", (adaptive_offset[0] / 4, adaptive_offset[1] / 4))
)
notification = ROOT / "platform/notifications/src/androidMain/res/drawable/ic_kira_notification.xml"
notification.write_text(native_vector(24, 21, "#FFFFFFFF"))

avatar = ROOT / "ui/designsystem/src/commonMain/composeResources/drawable/kira_character.png"
tile(192, .94, (0, 0, 0, 0), glyph).save(avatar, optimize=True)
desktop = rounded(tile(1024, .835, paper, glyph))
desktop.resize((512, 512), Image.Resampling.LANCZOS).save(
    DESKTOP / "src/main/resources/dev/kira/desktop/kira.png", optimize=True
)
desktop.save(DESKTOP / "icons/Kira.ico", sizes=[(n, n) for n in (16, 20, 24, 32, 40, 48, 64, 128, 256)],
             bitmap_format="bmp")
# Keep a transparent margin around the macOS icon plate while matching the optical size of the other launchers.
mac_plate = rounded(tile(1024, .90, paper, glyph))
tile(1024, .925, (0, 0, 0, 0), mac_plate).save(DESKTOP / "icons/Kira.icns")
