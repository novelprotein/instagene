from pathlib import Path
import hashlib
import os
import re
import sys
from automation import ROOT, main, require, run, version


def validate(tag):
    require(bool(re.fullmatch(r"v\d+\.\d+\.\d+", tag)), f"Invalid release tag: {tag}")
    require(tag[1:] == version(), f"Tag {tag} does not match project version {version()}")


def checksums(directory):
    directory = Path(directory)
    files = sorted(p for p in directory.iterdir() if p.is_file() and p.name != "sha256sums.txt")
    require(bool(files), "No release artifacts found")
    lines = []
    for path in files:
        with path.open("rb") as stream:
            lines.append(f"{hashlib.file_digest(stream, 'sha256').hexdigest()}  {path.name}\n")
    text = "".join(lines)
    (directory / "sha256sums.txt").write_text(text, encoding="utf-8")


def publish(tag, directory):
    validate(tag)
    artifacts = sorted(Path(directory).glob("*"))
    require(bool(artifacts), "No release artifacts found")
    run(["gh", "release", "create", tag, *artifacts, "--repo", os.environ["GITHUB_REPOSITORY"],
         "--title", f"InstaGene {tag}", "--notes",
         f"Installers and distributions for InstaGene {tag}. See README.md for consumption of the `instagene-engine` library from GitHub Packages."])


if __name__ == "__main__":
    def dispatch():
        action, *args = sys.argv[1:]
        if action == "validate":
            validate(args[0] if args else os.environ["TAG"])
        elif action == "publish":
            publish(os.environ["TAG"], args[0])
        else:
            {"checksums": checksums}[action](*args)
    main(dispatch)
