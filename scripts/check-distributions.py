from pathlib import Path
import platform
import struct
import zipfile
from automation import ROOT, gradle, main, require
import smoke

LOGO_RESOURCE = "org/instagene/app/gui/icons/logo.png"


def check_icons():
    source = (ROOT / "app-gui/src/native-package/icons/logo.png").read_bytes()
    with zipfile.ZipFile(ROOT / "app-gui/build/distributions/instagene-gui.jar") as archive:
        require(archive.read(LOGO_RESOURCE) == source, "Standalone JAR logo differs from logo.png")
    directory = ROOT / "app-gui/build/native-package"
    ico = (directory / "instagene.ico").read_bytes()
    require(struct.unpack_from("<HH", ico) == (0, 1), "Invalid ICO header")
    entries = struct.unpack_from("<H", ico, 4)[0]
    found = False
    for i in range(entries):
        entry = 6 + i * 16
        if ico[entry:entry + 2] == b"\x00\x00":  # ICO encodes 256 as zero.
            size, offset = struct.unpack_from("<II", ico, entry + 8)
            png = ico[offset:offset + size]
            found |= (len(png) == size and len(png) >= 24 and
                      png.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR") and
                      struct.unpack_from(">II", png, 16) == (256, 256))
    require(found, "ICO has no 256px PNG logo entry")
    icns = (directory / "instagene.icns").read_bytes()
    require(icns[:4] == b"icns" and struct.unpack_from(">I", icns, 4)[0] == len(icns), "Invalid ICNS header")
    offset = 8
    found = False
    while offset < len(icns):
        size = struct.unpack_from(">I", icns, offset + 4)[0]
        require(size > 8 and offset + size <= len(icns), "Invalid ICNS chunk")
        found |= icns[offset:offset + 4] == b"ic09" and icns[offset + 8:offset + size] == source
        offset += size
    require(found, "ICNS has no unchanged 512px logo in its ic09 chunk")
    properties = directory / "associations"
    files = sorted(properties.glob("*.properties"))
    require(len(files) == len(list((ROOT / "app-gui/src/native-package/associations").glob("*.properties"))),
            "Generated file association metadata is incomplete")
    for file in files:
        icon = next(line.split("=", 1)[1] for line in file.read_text().splitlines() if line.startswith("icon="))
        expected = directory / ("instagene.ico" if platform.system() == "Windows" else "instagene.icns")
        if platform.system() == "Linux":
            expected = ROOT / "app-gui/src/native-package/icons/logo.png"
        require(Path(icon).resolve() == expected.resolve(), f"Incorrect file association icon in {file}")


def check_distributions():
    gradle(":app-gui:verifyStandaloneJar", ":app-gui:prepareNativeFileAssociations", ":app-cli:distZip")
    smoke.zip_entries(ROOT / "app-cli/build/distributions/instagene-cli.zip",
                      ["instagene-cli/bin/app-cli", "instagene-cli/bin/app-cli.bat"])
    check_icons()
    if platform.system() == "Linux":
        gradle(":app-gui:jpackage", "-PjpackageType=DEB")
        smoke.deb()
        gradle(":app-gui:jpackageAppImageZip", "-PjpackageType=APP_IMAGE")
        smoke.zip_entries(ROOT / "app-gui/build/jpackage/instagene-app-image.zip", ["instagene", "bin/InstaGene"])
    else:
        print("Native installer checks remain in the platform CI jobs.")
    print("Distribution checks passed.")


if __name__ == "__main__":
    main(check_distributions)
