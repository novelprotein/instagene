import sys
from automation import gradle, main

TASKS = {"gui": ":app-gui:runGui", "cli": ":app-cli:runCli", "web": ":app-web:runWeb"}


def run_main():
    target, *args = sys.argv[1:] or ["gui"]
    if target not in TASKS:
        raise ValueError("Choose gui, cli, or web. The engine is a library with no run task.")
    gradle(TASKS[target], "--quiet", *args)


if __name__ == "__main__":
    main(run_main)
