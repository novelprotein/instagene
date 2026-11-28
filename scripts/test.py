import sys
from automation import ROOT, gradle, main, run

FILTERS = {"engine": "org.instagene.core.*", "cli": "org.instagene.app.cli.*",
           "gui": "org.instagene.app.gui.*", "web": "org.instagene.app.web.*", "all": None}


def test_main():
    target, *args = sys.argv[1:] or ["all"]
    if target not in FILTERS:
        raise ValueError("Unknown test target. Choose engine, cli, gui, web, or all.")
    if target == "all":
        run([sys.executable, "-m", "unittest", "discover", "-s", ROOT / "scripts/tests", "-v"])
    filters = ["--tests", FILTERS[target]] if FILTERS[target] else []
    gradle(":tests:test", *filters, "--quiet", *args)


if __name__ == "__main__":
    main(test_main)
