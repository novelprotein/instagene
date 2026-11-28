"""Shared support for repository automation (Python 3.12+)."""
from pathlib import Path
import os
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent


def run(args, *, cwd=None, capture=False, check=True, env=None, **kwargs):
    return subprocess.run([str(a) for a in args], cwd=cwd or ROOT, env=env,
                          text=True, encoding="utf-8", errors="replace", check=check,
                          capture_output=capture, **kwargs)


def git(*args, **kwargs):
    return run(["git", *args], **kwargs)


def setting(name):
    result = git("config", "--get", name, capture=True, check=False)
    return result.stdout.strip() if result.returncode == 0 else ""


def environment():
    env = os.environ.copy()
    java_home = env.get("JAVA_HOME") or setting("instagene.javaHome")
    if java_home:
        env["JAVA_HOME"] = java_home
        env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")
    env["INSTAGENE_PYTHON"] = python_command()
    return env


def python_command():
    return os.environ.get("INSTAGENE_PYTHON") or setting("instagene.python") or sys.executable


def script(name, *args):
    return run([python_command(), ROOT / "scripts" / f"{name}.py", *args], env=environment())


def gradle(*args):
    return run([ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"), *args, "--console=plain"], env=environment())


def version():
    return next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                if line.startswith("instagene.version="))


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def main(function):
    try:
        require(sys.version_info >= (3, 12), "Python 3.12 or newer is required.")
        os.chdir(ROOT)
        function()
    except subprocess.CalledProcessError as error:
        print(f"Command failed ({error.returncode}): {error.cmd[0]}", file=sys.stderr)
        raise SystemExit(error.returncode if error.returncode > 0 else 1)
    except (RuntimeError, OSError, ValueError) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1)
    except KeyboardInterrupt:
        raise SystemExit(130)
