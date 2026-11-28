"""Publish generated files using an isolated Git worktree, never the source checkout."""
from pathlib import Path
import os
import shutil
import tempfile
from automation import git, require


def fetch(branch):
    remote = git("ls-remote", "--exit-code", "--heads", "origin", f"refs/heads/{branch}", check=False, capture=True)
    if remote.returncode == 2:
        return False
    remote.check_returncode()
    git("fetch", "origin", f"{branch}:refs/remotes/origin/{branch}")
    return True


def publish_branch(branch, files, message, *, replace=False, force=False):
    exists = fetch(branch)
    with tempfile.TemporaryDirectory(prefix="instagene-publish-", dir=os.environ.get("RUNNER_TEMP")) as temp:
        target = (Path(temp) / "worktree").resolve()
        require(target.is_relative_to(Path(temp).resolve()), "Unsafe worktree path")
        git("worktree", "add", "--detach", target, f"origin/{branch}" if exists else "HEAD")
        try:
            if not exists:
                git("checkout", "--orphan", branch, cwd=target)
            if replace or not exists:
                for path in target.iterdir():
                    if path.name == ".git":
                        continue
                    require(path.resolve().is_relative_to(target) or path.is_symlink(), "Unsafe publication path")
                    if path.is_dir() and not path.is_symlink():
                        shutil.rmtree(path)
                    else:
                        path.unlink()
            for name, data in files.items():
                path = target / name
                require(path.resolve().is_relative_to(target), "Unsafe artifact path")
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
            git("add", "-A", cwd=target)
            if git("diff", "--cached", "--quiet", cwd=target, check=False).returncode:
                git("-c", "user.name=github-actions[bot]", "-c", "user.email=github-actions[bot]@users.noreply.github.com",
                    "commit", "-m", message, cwd=target)
            git("push", "origin", f"HEAD:refs/heads/{branch}", *(["--force"] if force else []), cwd=target)
        finally:
            git("worktree", "remove", "--force", target)
