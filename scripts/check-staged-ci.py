"""Run the complete local gate against the exact staged tree."""
from pathlib import Path
import subprocess
import tarfile
import tempfile

from automation import ROOT, environment, git, main, python_command, require, run


def extract_archive(archive, destination):
    destination = destination.resolve()
    with tarfile.open(archive, "r") as source:
        members = source.getmembers()
        for member in members:
            target = (destination / member.name).resolve()
            require(target == destination or destination in target.parents,
                    f"Staged archive contains an unsafe path: {member.name}")
        source.extractall(destination, members=members, filter="data")


def snapshot_environment():
    env = environment()
    for name in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_PREFIX"):
        env.pop(name, None)
    return env


def initialize_snapshot(snapshot, env):
    run(["git", "init", "--quiet"], cwd=snapshot, env=env)
    run(["git", "add", "--all", "--force"], cwd=snapshot, env=env)
    run([
        "git", "-c", "user.name=InstaGene staged check",
        "-c", "user.email=instagene-staged-check@localhost",
        "-c", "commit.gpgsign=false",
        "commit", "--quiet", "--no-verify", "--allow-empty", "-m", "Staged snapshot for local verification",
    ], cwd=snapshot, env=env)


def check_staged_ci():
    tree = git("write-tree", capture=True).stdout.strip()
    require(tree, "Cannot verify an empty staged tree.")
    with tempfile.TemporaryDirectory(prefix="instagene staged check ", ignore_cleanup_errors=True) as directory:
        child_environment = snapshot_environment()
        temporary_root = Path(directory)
        snapshot = temporary_root / "workspace"
        snapshot.mkdir()
        archive = temporary_root / "staged.tar"
        with archive.open("wb") as output:
            subprocess.run(
                ["git", "archive", "--format=tar", tree],
                cwd=ROOT,
                stdout=output,
                check=True,
            )
        extract_archive(archive, snapshot)
        initialize_snapshot(snapshot, child_environment)
        check_script = snapshot / "scripts" / "check-ci.py"
        require(check_script.is_file(), "Staged tree is missing scripts/check-ci.py")
        run([python_command(), check_script], cwd=snapshot, env=child_environment)


if __name__ == "__main__":
    main(check_staged_ci)
