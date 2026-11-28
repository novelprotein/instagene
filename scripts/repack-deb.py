"""Add the native terminal launcher to a DEB without requiring Python at runtime."""
from pathlib import Path
import shutil
import sys
import tempfile
from automation import ROOT, main, require, run


def repack(package_directory, launcher_script, work_directory):
    packages = Path(package_directory).resolve()
    launcher = Path(launcher_script).resolve()
    work = Path(work_directory).resolve()
    require(work.is_relative_to((ROOT / "app-gui/build").resolve()) and not work.is_relative_to(packages),
            "Repack work directory must be under app-gui/build and outside the package directory")
    require(launcher.is_file(), f"Missing launcher: {launcher}")
    matches = list(packages.glob("*.deb"))
    require(len(matches) == 1, f"Expected one DEB in {packages}")
    work.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="extract-", dir=work) as temp:
        directory = Path(temp)
        run(["dpkg-deb", "-x", matches[0], directory])
        run(["dpkg-deb", "-e", matches[0], directory / "DEBIAN"])
        target = directory / "usr/bin/instagene"
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(launcher, target)
        target.chmod(0o755)
        run(["dpkg-deb", "-b", "--root-owner-group", directory, matches[0]])


if __name__ == "__main__":
    main(lambda: repack(*sys.argv[1:]))
