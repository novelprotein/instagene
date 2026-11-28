from automation import main, script


def check_build():
    script("test", "all", "--rerun")
    script("compile", "all", "build")


if __name__ == "__main__":
    main(check_build)
