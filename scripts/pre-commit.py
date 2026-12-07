from automation import git, main, require, script


def require_staged():
    require(git("diff", "--quiet", "--ignore-submodules=none", check=False).returncode == 0,
            "Commit blocked: stage or restore all unstaged tracked changes before validation.")


def pre_commit():
    require_staged()
    tree = git("write-tree", capture=True).stdout.strip()
    try:
        script("check-staged-ci")
    except Exception:
        print("Commit blocked: local checks failed.")
        raise
    require_staged()
    require(git("write-tree", capture=True).stdout.strip() == tree,
            "Commit blocked: staged files changed during validation. Commit again to recheck them.")
    print("Commit OK: all local checks passed.")


if __name__ == "__main__":
    main(pre_commit)
