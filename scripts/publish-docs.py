from pathlib import Path
import json
import os
import sys
from automation import ROOT, git, main, require
from publishing import fetch, publish_branch


def archive():
    destination = ROOT / "site/benchmarks/archive"
    destination.mkdir(parents=True, exist_ok=True)
    if fetch("gh-pages"):
        files = git("ls-tree", "-r", "--name-only", "origin/gh-pages", "benchmarks/archive/", capture=True).stdout.splitlines()
        for name in files:
            if name.endswith(".json"):
                target = destination / Path(name).name
                if not target.exists():
                    target.write_text(git("show", f"origin/gh-pages:{name}", capture=True).stdout, encoding="utf-8")
    if fetch("benchmark-baseline"):
        result = git("show", "origin/benchmark-baseline:benchmarks/latest.json", capture=True)
        data = json.loads(result.stdout)
        sha = data.get("commit", os.environ.get("GITHUB_SHA", "latest")[:7])
        require(Path(sha).name == sha and "/" not in sha and "\\" not in sha, "Invalid benchmark commit")
        (destination / f"{sha}.json").write_text(result.stdout, encoding="utf-8")
    manifest = {}
    for path in sorted(destination.glob("*.json")):
        data = json.loads(path.read_text(encoding="utf-8"))
        sha = data.get("commit", path.stem)
        manifest[sha] = {"sha": sha, "ts": data.get("timestamp", ""), "seq": data.get("sequence", "")}
    (destination.parent / "manifest.json").write_text(json.dumps(sorted(manifest.values(), key=lambda item: item["ts"]), indent=2), encoding="utf-8")


def deploy():
    site = ROOT / "site"
    require((site / "index.html").is_file(), "Cannot deploy an empty documentation site")
    files = {p.relative_to(site).as_posix(): p.read_bytes() for p in site.rglob("*") if p.is_file()}
    publish_branch("gh-pages", files, f"Deployed {os.environ.get('GITHUB_SHA', 'documentation')[:7]}", replace=True, force=True)


if __name__ == "__main__":
    main(lambda: {"archive": archive, "deploy": deploy}[sys.argv[1]]())
