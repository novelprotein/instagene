"""Run only the Git hook integration tests."""
import sys
from automation import ROOT, main, run

if __name__ == "__main__":
    main(lambda: run([sys.executable, "-m", "unittest", "discover", "-s", ROOT / "scripts/tests", "-p", "test_hooks.py", "-v"]))
