"""Small native-tool operations used by workflow steps."""
from pathlib import Path
import sys
from automation import ROOT, main, require, run


def install_linux_tool(package):
    require(package in {"rpm", "zlib1g-dev"}, "Unsupported build prerequisite")
    run(["sudo", "apt-get", "update"])
    run(["sudo", "apt-get", "install", "-y", package])


def site():
    require((ROOT / "site/index.html").is_file() and any(p.is_file() for p in (ROOT / "site").rglob("*")), "Documentation site is empty")


if __name__ == "__main__":
    def dispatch():
        action, *args = sys.argv[1:]
        {"install-linux-tool": install_linux_tool, "site": site}[action](*args)
    main(dispatch)
