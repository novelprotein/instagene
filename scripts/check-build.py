import sys

from automation import main, script


def check_build(*gradle_args):
    script("test", "all", "--rerun", *gradle_args)
    script("compile", "all", "build", *gradle_args)


if __name__ == "__main__":
    main(lambda: check_build(*sys.argv[1:]))
