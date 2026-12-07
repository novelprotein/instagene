# InstaGene Python automation

Use Python 3.12 or newer on Windows, macOS, and Linux. No Bash, PowerShell,
`curl`, or `jq` is needed for the Python scripts. Git itself uses tiny POSIX
launchers solely to locate Python for the hooks. Gradle's supplied wrappers stay
unchanged; the Python runner selects the correct wrapper for the operating system.

| Command | Behavior |
| --- | --- |
| `python scripts/compile.py [target]` | Compile main and test sources; default `all`. |
| `python scripts/test.py [target]` | Run JVM tests; `all` also runs every Python automation test. |
| `python scripts/run.py [target]` | Run `gui` (default), `cli`, or `web`; the engine is a library. |
| `python scripts/package.py TYPE` | Build DEB, RPM, MSI, DMG, or APP_IMAGE on its native host. |
| `python scripts/gradle.py TASK...` | Run other Gradle tasks through the script layer. |
| `python scripts/check-build.py` | Fresh full Python/JVM tests, then the complete build. |
| `python scripts/check-ci.py` | Full build gate, strict docs, and supported distribution checks against the working tree. |
| `python scripts/check-staged-ci.py` | Run the full build gate against the exact staged tree in a temporary checkout. |
| `python scripts/check-docs.py` | Strict MkDocs build using `docs/requirements.txt`. |
| `python scripts/check-distributions.py` | Verify JAR, CLI ZIP, associations, and canonical logo formats; Linux also checks DEB/app-image. |
| `python scripts/install-hooks.py` | Enable hooks and save this Python interpreter for IDE commits. |
| `python scripts/test-hooks.py` | Run only the isolated Git hook integration tests. |
| `python scripts/setup-9router.py` | Verify an existing remote HTTPS gateway and print IDE setup steps. |

Compile/test targets are `engine`, `cli`, `gui`, `web`, and `all`. Extra arguments
after the target are passed unchanged to Gradle, for example:

```text
python scripts/test.py gui --tests org.instagene.app.gui.ApplicationIconsTest
python scripts/run.py cli --args="help"
python scripts/gradle.py :app-cli:bench
```

The scripts work from any working directory. `JAVA_HOME` overrides the
repository-local `instagene.javaHome` Git setting. `INSTAGENE_PYTHON` overrides
`instagene.python`; otherwise child scripts use the current interpreter. Configure
these paths for IDE commits if needed:

```text
git config --local instagene.javaHome "C:/path/to/jdk-21"
python -m pip install -r docs/requirements.txt
python scripts/install-hooks.py
```

Normal commits require fully staged tracked changes. The pre-commit hook archives
the exact staged tree into a temporary Git checkout before running the full gate,
so untracked files cannot make a commit appear valid and Git-derived versioning
works with Gradle's configuration cache. Missing prerequisites, failed checks,
and changes to tracked files or the staged snapshot during checks block the
commit. The hook has no merge, cherry-pick, or revert exceptions. Git's explicit
`--no-verify` bypass remains available. Checks do not install dependencies.
Native Windows/macOS installer behavior remains covered by platform CI; opt-in
performance and memory tests keep their normal exclusions.

CI and release workflows call `benchmarks.py`, `smoke.py`, `publish-docs.py`,
`release.py`, and `workflow.py`. Gradle calls `repack-deb.py` when adding the
native launcher to a Linux package. Publication commands are only used by the
corresponding authorized workflow jobs; the local gate never deploys or publishes.

The sole icon artwork is `app-gui/src/native-package/icons/logo.png`. Gradle
bundles it as a GUI resource and derives ICO/ICNS files under `app-gui/build/`.
The welcome screen, About dialog, and window icons use that bundled resource.
The web build bundles the same PNG for its header and favicon. The MkDocs
branding hook includes the original PNG as `logo.png` for documentation and
benchmark-page branding; the README references the source directly. Update only
the canonical PNG when changing the artwork, then rebuild each distribution.
No Python runtime is required by the distributed GUI or native CLI.
The installed Linux terminal launcher remains a native shell bootstrap for that reason.
