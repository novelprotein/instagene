import os
from pathlib import Path
import json
import subprocess
import sys
from automation import ROOT, gradle, main, run
from publishing import publish_branch


def execute():
    with (ROOT / "bench-results.txt").open("w", encoding="utf-8") as log:
        gradle_result = run([sys.executable, ROOT / "scripts/gradle.py", ":app-cli:bench", ":app-gui:desktopBench"], stdout=log, stderr=subprocess.STDOUT, check=False)
    print((ROOT / "bench-results.txt").read_text(encoding="utf-8"))
    gradle_result.check_returncode()


def baseline():
    result = run(["gh", "api", "repos/" + os.environ["GITHUB_REPOSITORY"] + "/contents/benchmarks/latest.json?ref=benchmark-baseline", "-H", "Accept: application/vnd.github.raw"], capture=True, check=False)
    data = {}
    if result.returncode == 0:
        try:
            data = json.loads(result.stdout)
        except ValueError:
            pass
    (ROOT / "baseline.json").write_text(json.dumps(data), encoding="utf-8")
    if data and os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            output.write("found=true\n")


def publish():
    publish_branch("benchmark-baseline", {"benchmarks/latest.json": (ROOT / "bench-results.json").read_bytes()}, "bench: " + os.environ["GITHUB_SHA"][:7])


def parse(commit):
    import json, sys, re, datetime

    commit = commit[:7]
    ts = datetime.datetime.now(datetime.timezone.utc).isoformat()
    results = []
    section = ""
    seq_name = ""
    seq_len = 0
    with open("bench-results.txt") as f:
        for line in f:
            line = line.rstrip()
            m = re.match(r"^--- (.+?) ---$", line)
            if m:
                section = m.group(1).replace(" ", "")
                continue
            m = re.match(r"^\s{2}(.+?)\s{2,}([\d.]+) ms$", line)
            if m:
                label = m.group(1)
                ms = float(m.group(2))
                results.append({"label": f"{section}/{label}", "ms": ms})
            m = re.match(r"^== Benchmark: (.+?) \((\d+) (bp|aa)\) ==$", line)
            if m:
                seq_name, seq_len = m.group(1), int(m.group(2))

    data = {
        "commit": commit,
        "timestamp": ts,
        "sequence": seq_name,
        "length": seq_len,
        "results": results,
    }
    with open("bench-results.json", "w") as f:
        json.dump(data, f, indent=2)
    print(f"Parsed {len(results)} benchmarks for {seq_name} ({seq_len} bp)")


def summary(summary_path=None):
    summary_path = summary_path or os.environ["GITHUB_STEP_SUMMARY"]

    with open("bench-results.json") as f:
        new = json.load(f)

    old = None
    if os.path.exists("baseline.json"):
        try:
            with open("baseline.json") as f:
                old = json.load(f)
        except (json.JSONDecodeError, ValueError):
            old = None

    with open(summary_path, "w") as out:
        out.write(f"## Benchmark: {new['sequence']} ({new['length']} bp)\n\n")

        if old:
            out.write(f"**{new['commit']}** vs previous **{old['commit']}**\n\n")

            old_map = {r["label"]: r["ms"] for r in old["results"]}
            new_map = {r["label"]: r["ms"] for r in new["results"]}
            all_keys = sorted(set(old_map) | set(new_map))

            out.write("| Benchmark | Old | New | Delta |\n")
            out.write("|-----------|----:|----:|------:|\n")
            regressions = []
            for k in all_keys:
                o = old_map.get(k)
                n = new_map.get(k)
                if o is None:
                    out.write(f"| `{k}` | -- | {n:.1f} ms | _new_ |\n")
                elif n is None:
                    out.write(f"| `{k}` | {o:.1f} ms | -- | _removed_ |\n")
                else:
                    pct = ((n - o) / o) * 100 if o else 0
                    sign = "+" if pct >= 0 else ""
                    flag = " :watch:" if pct > 15 else (" :zap:" if pct < -15 else "")
                    out.write(f"| `{k}` | {o:.1f} ms | {n:.1f} ms | {sign}{pct:.1f}%{flag} |\n")
                    if pct > 15:
                        regressions.append((k, o, n, pct))
            if regressions:
                out.write(f"\n> **{len(regressions)} regression(s)** (>15% slower):\n")
                for k, o, n, p in regressions:
                    out.write(f"> - `{k}`: {o:.1f} -> {n:.1f} ms (+{p:.1f}%)\n")
        else:
            out.write("_No previous baseline found. This is the first run._\n\n")
            out.write("| Benchmark | Time |\n")
            out.write("|-----------|-----:|\n")
            for r in new["results"]:
                out.write(f"| `{r['label']}` | {r['ms']:.1f} ms |\n")

        out.write(f"\n---\n_Run {new['commit']} at {new['timestamp'][:19]}Z_\n")
    print("Job summary written.")

if __name__ == "__main__":
    def dispatch():
        action, *args = sys.argv[1:]
        {"run": execute, "parse": parse, "baseline": baseline, "summary": summary, "publish": publish}[action](*args)
    main(dispatch)
