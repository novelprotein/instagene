import sys
from automation import git, main


def install():
    git("config", "--local", "core.hooksPath", ".githooks")
    git("config", "--local", "instagene.python", sys.executable)
    print("Hooks installed. Normal commits require fully staged tracked changes and the complete local gate.")
    print("Run python scripts/check-ci.py to check without committing.")


if __name__ == "__main__":
    main(install)
