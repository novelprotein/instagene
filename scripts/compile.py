import sys
from automation import gradle, main

TASKS = {"engine": [":engine:compileKotlin"], "cli": [":app-cli:compileKotlin"],
         "gui": [":app-gui:compileKotlin"], "web": [":app-web:compileKotlin"],
         "all": ["compileKotlin", "compileTestKotlin"]}


def compile_main():
    target, *args = sys.argv[1:] or ["all"]
    if target not in TASKS:
        raise ValueError("Unknown compile target. Choose engine, cli, gui, web, or all.")
    gradle(*TASKS[target], "--quiet", *args)


if __name__ == "__main__":
    main(compile_main)
