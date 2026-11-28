"""Cross-platform artifact smoke checks shared by local validation and CI."""
from pathlib import Path
import ctypes
import os
import plistlib
import subprocess
import sys
import tempfile
import time
import zipfile
from automation import ROOT, environment, git, main, require, run, version


def one(pattern):
    matches = sorted(ROOT.glob(pattern))
    require(len(matches) == 1, f"Expected one artifact matching {pattern}, found {len(matches)}")
    return matches[0]


def zip_entries(path, required):
    with zipfile.ZipFile(path) as archive:
        missing = set(required) - set(archive.namelist())
    require(not missing, f"{path} is missing {sorted(missing)}")


def jar():
    result = run(["java", "-Djava.awt.headless=true", "-jar", ROOT / "app-gui/build/distributions/instagene-gui.jar"],
                 env=environment(), capture=True, check=False)
    require(result.returncode == 2 and "No display available" in result.stdout + result.stderr,
            f"Unexpected headless GUI result: {result.returncode}\n{result.stdout}{result.stderr}")


def native(binary):
    binary = Path(binary).resolve()
    require(binary.is_file(), f"Missing native CLI: {binary}")
    result = run([binary, "--help"], capture=True)
    (Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir())) / "instagene-native-help.txt").write_text(result.stdout)
    base = version()
    tags = git("tag", "--points-at", "HEAD", capture=True).stdout.splitlines()
    expected = f"InstaGene {base}"
    if base not in tags and f"v{base}" not in tags:
        head = git("rev-parse", "--short", "HEAD", capture=True).stdout.strip() or "unknown"
        expected += f"+{head}"
    actual = run([binary, "--version"], capture=True).stdout.strip()
    require(actual == expected, f"Unexpected native CLI version: expected {expected!r}, got {actual!r}")


def check_deb_desktop_entries(directory, logo):
    desktops = [path for path in directory.rglob("*.desktop") if path.is_file()]
    require(desktops, "DEB has no desktop entry")
    for desktop in desktops:
        icon = next((line.split("=", 1)[1] for line in desktop.read_text().splitlines() if line.startswith("Icon=")), "")
        target = directory / icon.lstrip("/")
        require(icon and target.is_file() and target.read_bytes() == logo, "DEB desktop entry has an incorrect icon")


def deb():
    package = one("app-gui/build/jpackage/dist/*.deb")
    require("instagene" in run(["dpkg-deb", "-I", package], capture=True).stdout.lower(), "Incorrect DEB metadata")
    with tempfile.TemporaryDirectory(prefix="instagene-deb-") as temp:
        directory = Path(temp)
        run(["dpkg-deb", "-x", package, directory])
        run(["dpkg-deb", "-e", package, directory / "control"])
        require(os.access(directory / "usr/bin/instagene", os.X_OK), "DEB has no executable terminal launcher")
        require("text/x-fasta" in (directory / "opt/instagene/lib/instagene-InstaGene-MimeInfo.xml").read_text(), "Missing FASTA MIME type")
        require("xdg-mime install" in (directory / "control/postinst").read_text(), "Missing MIME registration")
        icons = list(directory.rglob("*.png"))
        logo = (ROOT / "app-gui/src/native-package/icons/logo.png").read_bytes()
        require(any(p.read_bytes() == logo for p in icons), "DEB does not contain the canonical logo")
        check_deb_desktop_entries(directory, logo)


def dmg():
    package = one("app-gui/build/jpackage/dist/*.dmg")
    with tempfile.TemporaryDirectory(prefix="instagene-dmg-") as temp:
        run(["hdiutil", "attach", package, "-mountpoint", temp, "-nobrowse", "-quiet"])
        try:
            app = Path(temp) / "InstaGene.app/Contents"
            require((app / "MacOS/InstaGene").is_file(), "DMG has no executable")
            info = plistlib.loads((app / "Info.plist").read_bytes())
            require("fa" in str(info.get("CFBundleDocumentTypes", [])), "Missing macOS FASTA association")
            expected = ROOT / "app-gui/build/native-package/instagene.icns"
            require(any(p.read_bytes() == expected.read_bytes() for p in (app / "Resources").glob("*.icns")), "Incorrect macOS icon")
            for name in [info.get("CFBundleIconFile", "")] + [
                    doc.get("CFBundleTypeIconFile", "") for doc in info.get("CFBundleDocumentTypes", [])]:
                icon = app / "Resources" / name
                if not icon.suffix:
                    icon = icon.with_suffix(".icns")
                require(name and icon.is_file() and icon.read_bytes() == expected.read_bytes(),
                        "Incorrect macOS application or associated-file icon")
        finally:
            run(["hdiutil", "detach", temp, "-quiet"])


def msi():
    import winreg
    package = one("app-gui/build/jpackage/dist/*.msi")
    with tempfile.TemporaryDirectory(prefix="instagene-msi-") as temp:
        log = Path(temp) / "install.log"
        result = run(["msiexec.exe", "/i", package, "/qn", "/norestart", "/l*v", log], check=False)
        require(result.returncode == 0, f"MSI installation failed ({result.returncode}):\n{log.read_text(errors='replace') if log.exists() else ''}")
        try:
            location = None
            for hive in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
                try:
                    with winreg.OpenKey(hive, r"Software\Microsoft\Windows\CurrentVersion\Uninstall") as key:
                        for i in range(winreg.QueryInfoKey(key)[0]):
                            with winreg.OpenKey(key, winreg.EnumKey(key, i)) as entry:
                                try:
                                    if winreg.QueryValueEx(entry, "DisplayName")[0] == "InstaGene":
                                        location = Path(winreg.QueryValueEx(entry, "InstallLocation")[0])
                                except FileNotFoundError:
                                    pass
                except FileNotFoundError:
                    pass
            require(location is not None and (location / "InstaGene.exe").is_file(), "Missing installed InstaGene executable")
            shortcut = Path(os.environ["APPDATA"]) / "Microsoft/Windows/Start Menu/Programs/InstaGene/InstaGene.lnk"
            require(shortcut.is_file(), "Missing Start Menu shortcut")
            for prop in (ROOT / "app-gui/src/native-package/associations").glob("*.properties"):
                for line in prop.read_text().splitlines():
                    if line.startswith("extension="):
                        for extension in line.split("=", 1)[1].split():
                            base = "Software\\Classes\\"
                            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, base + "." + extension) as key:
                                association = winreg.QueryValue(key, None)
                            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, base + association + r"\shell\open\command") as key:
                                require("instagene.exe" in winreg.QueryValue(key, None).lower(), f"Missing open command for {extension}")
                            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, base + association + r"\DefaultIcon") as key:
                                value = winreg.QueryValue(key, None)
                            icon = Path(os.path.expandvars(value.rsplit(",", 1)[0].strip('"')))
                            require(icon.is_file() and icon.read_bytes() == (ROOT / "app-gui/build/native-package/instagene.ico").read_bytes(),
                                    f"Incorrect associated-file icon for {extension}")
            sample = Path(temp) / "association.fa"
            sample.write_text(">smoke\nACGT", encoding="ascii")
            require(ctypes.windll.shell32.ShellExecuteW(None, "open", str(sample), None, None, 0) > 32, "Could not open FASTA association")
            time.sleep(3)
            result = run(["tasklist", "/FI", "IMAGENAME eq InstaGene.exe", "/FO", "CSV"], capture=True)
            require('"instagene.exe"' in result.stdout.lower(), "FASTA association did not launch InstaGene")
            run(["taskkill", "/IM", "InstaGene.exe", "/F"], check=False)
        finally:
            run(["msiexec.exe", "/x", package, "/qn", "/norestart"])


if __name__ == "__main__":
    def dispatch():
        action, *args = sys.argv[1:]
        {"jar": jar, "native": native, "deb": deb, "dmg": dmg, "msi": msi}[action](*args)
    main(dispatch)
