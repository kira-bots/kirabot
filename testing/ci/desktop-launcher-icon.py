#!/usr/bin/env python3
"""Check the launcher resources emitted by jpackage alongside the desktop installer."""
from pathlib import Path
import plistlib
import struct
import sys
import zipfile

desktop = Path("app/desktop")
products = desktop / "build/compose/binaries/main"
target = sys.argv[1]
extension = {"linux": "deb", "macos": "dmg", "windows": "msi"}[target]
installer, = (products / extension).glob(f"*.{extension}")
if not installer.stat().st_size:
    raise ValueError(f"Empty installer: {installer}")

image = products / "app"
runtime_path = "dev/kira/desktop/kira.png"
png = (desktop / "src/main/resources" / runtime_path).read_bytes()
found = False
for jar in image.rglob("*.jar"):
    with zipfile.ZipFile(jar) as archive:
        if runtime_path in archive.namelist():
            if archive.read(runtime_path) != png:
                raise ValueError(f"Incorrect runtime icon in {jar}")
            found = True
            break
if not found:
    raise ValueError("Missing runtime window/tray icon in packaged jars")

if target == "macos":
    contents, = image.glob("*.app/Contents")
    with (contents / "Info.plist").open("rb") as stream:
        name = plistlib.load(stream)["CFBundleIconFile"]
    icon = contents / "Resources" / name
    if icon.with_suffix(".icns").read_bytes() != (desktop / "icons/Kira.icns").read_bytes():
        raise ValueError("Bundle icon differs from the approved ICNS")
elif target == "linux":
    if not any(path.read_bytes() == png for path in image.rglob("*.png")):
        raise ValueError("Linux launcher PNG differs from the approved icon")
else:
    exe, = image.glob("*/Kira.exe")
    binary = exe.read_bytes()
    ico = (desktop / "icons/Kira.ico").read_bytes()
    count = struct.unpack_from("<H", ico, 4)[0]
    # Windows embeds each ICO directory entry as an individual RT_ICON resource.
    for index in range(count):
        size, offset = struct.unpack_from("<II", ico, 6 + index * 16 + 8)
        if ico[offset:offset + size] not in binary:
            raise ValueError(f"Windows launcher is missing icon frame {index}")

print(f"Verified installer {installer.name}, native launcher icon, and window/tray resource")
