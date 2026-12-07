"""Real commits in disposable repositories; expensive checks use process stubs."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[2]


class CommitGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="instagene hook tests ")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "repo"
        self.root.mkdir()
        self.log = Path(self.temp.name) / "checks.log"
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.pop("INSTAGENE_PYTHON", None)
        self.env["CHECK_LOG"] = str(self.log)
        self.env["HOOK_ROOT"] = str(self.root)
        for name in (".githooks/pre-commit", ".githooks/commit-msg", ".githooks/run-python",
                     "scripts/automation.py", "scripts/pre-commit.py", "scripts/commit-msg.py",
                     "scripts/install-hooks.py", "scripts/check-ci.py", "scripts/check-staged-ci.py",
                     "scripts/check-build.py"):
            target = self.root / name
            target.parent.mkdir(exist_ok=True)
            shutil.copyfile(SOURCE / name, target)
            target.chmod(0o755)
        for script, phase in (("test", "tests"), ("compile", "build"), ("check-docs", "docs"),
                              ("check-distributions", "distributions")):
            (self.root / "scripts" / f"{script}.py").write_text(
                'import os, sys, subprocess\nfrom pathlib import Path\n'
                f'with open(os.environ["CHECK_LOG"], "a") as log: log.write("{phase}:" + " ".join(sys.argv[1:]) + "\\n")\n'
                f'if os.environ.get("FAIL_PHASE") == "{phase}": sys.exit(7)\n'
                f'if os.environ.get("REQUIRE_STAGED_DOC") == "1" and "{phase}" == "docs" and not Path("docs/desktop-parity.md").is_file(): sys.exit(7)\n'
                f'if os.environ.get("REQUIRE_STAGED_SOURCE") == "1" and "{phase}" == "build" and not Path("engine/src/main/kotlin/org/instagene/core/analysis/GelLayoutFile.kt").is_file(): sys.exit(7)\n'
                f'if os.environ.get("REQUIRE_STAGED_GIT") == "1" and "{phase}" == "build" and subprocess.run(["git", "rev-parse", "--verify", "HEAD"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode != 0: sys.exit(7)\n'
                f'if os.environ.get("MUTATE_PHASE") == "{phase}":\n'
                '    Path(os.environ.get("CHECK_MUTATION_TARGET", "fixture.txt")).write_text("changed-during-checks\\n")\n'
                '    if os.environ.get("STAGE_MUTATION") == "1": subprocess.run(["git", "-C", os.environ["HOOK_ROOT"], "add", "fixture.txt"], check=True)\n',
                encoding="utf-8")
        (self.root / "fixture.txt").write_text("base\n")
        self.env["CHECK_MUTATION_TARGET"] = str(self.root / "fixture.txt")
        self.git("init", "-q")
        for key, value in (("user.name", "Hook Test"), ("user.email", "hook-test@example.invalid"),
                           ("commit.gpgsign", "false"), ("core.autocrlf", "false"),
                           ("core.hooksPath", str(self.root / "disabled-hooks"))):
            self.git("config", key, value)
        self.git("add", ".")
        self.git("commit", "-qm", "Initial fixture")
        self.head = self.git("rev-parse", "HEAD").stdout.strip()
        self.command([sys.executable, self.root / "scripts/install-hooks.py"], cwd=self.temp.name)
        self.assertEqual(".githooks", self.git("config", "--get", "core.hooksPath").stdout.strip())
        (self.root / "fixture.txt").write_text("staged\n")
        self.git("add", "fixture.txt")

    def command(self, args, *, check=True, cwd=None):
        result = subprocess.run([str(a) for a in args], cwd=cwd or self.root, env=self.env,
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                encoding="utf-8", errors="replace", timeout=60)
        if check:
            self.assertEqual(0, result.returncode, result.stdout)
        return result

    def git(self, *args, check=True):
        return self.command(["git", *args], check=check)

    def blocked(self, message):
        result = self.git("commit", "-qm", "Validate commit gate", check=False)
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn(message, result.stdout)
        self.assertEqual(self.head, self.git("rev-parse", "HEAD").stdout.strip())

    def test_success_runs_fresh_tests_and_all_phases(self):
        self.git("commit", "-qm", "Validate commit gate")
        self.assertEqual(["tests:all --rerun", "build:all build", "docs:", "distributions:"], self.log.read_text().splitlines())

    def test_failure_stops_later_checks(self):
        phases = ["tests", "build", "docs", "distributions"]
        for index, phase in enumerate(phases):
            with self.subTest(phase=phase):
                self.log.unlink(missing_ok=True)
                self.env["FAIL_PHASE"] = phase
                self.blocked("Commit blocked: local checks failed")
                self.assertEqual(phases[:index + 1], [s.split(":")[0] for s in self.log.read_text().splitlines()])

    def test_unstaged_changes_block_before_checks(self):
        (self.root / "fixture.txt").write_text("unstaged\n")
        self.blocked("stage or restore all unstaged tracked changes")
        self.assertFalse(self.log.exists())

    def test_untracked_document_cannot_satisfy_the_staged_gate(self):
        (self.root / "docs").mkdir()
        (self.root / "docs/desktop-parity.md").write_text("# Untracked documentation\n")
        self.env["REQUIRE_STAGED_DOC"] = "1"
        self.blocked("Commit blocked: local checks failed")
        self.assertEqual(["tests:all --rerun", "build:all build", "docs:"], self.log.read_text().splitlines())

    def test_untracked_source_cannot_satisfy_the_staged_gate(self):
        source = self.root / "engine/src/main/kotlin/org/instagene/core/analysis"
        source.mkdir(parents=True)
        (source / "GelLayoutFile.kt").write_text("// Untracked source\n")
        self.env["REQUIRE_STAGED_SOURCE"] = "1"
        self.blocked("Commit blocked: local checks failed")
        self.assertEqual(["tests:all --rerun", "build:all build"], self.log.read_text().splitlines())

    def test_staged_gate_provides_git_metadata_to_builds(self):
        self.env["REQUIRE_STAGED_GIT"] = "1"
        self.git("commit", "-qm", "Validate staged Git metadata")
        self.assertEqual(["tests:all --rerun", "build:all build", "docs:", "distributions:"], self.log.read_text().splitlines())

    def test_working_tree_change_during_checks_blocks(self):
        self.env["MUTATE_PHASE"] = "docs"
        self.blocked("stage or restore all unstaged tracked changes")

    def test_index_change_during_checks_blocks(self):
        self.env.update(MUTATE_PHASE="docs", STAGE_MUTATION="1")
        self.blocked("staged files changed during validation")

    def test_merge_cherry_pick_and_revert_have_no_bypass(self):
        self.env["FAIL_PHASE"] = "tests"
        for marker in ("MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD"):
            path = self.root / ".git" / marker
            path.write_text(self.head + "\n")
            try:
                self.log.unlink(missing_ok=True)
                result = self.command(["git", "hook", "run", "pre-commit"], check=False)
                self.assertNotEqual(0, result.returncode, result.stdout)
                self.assertEqual(["tests:all --rerun"], self.log.read_text().splitlines())
            finally:
                path.unlink()

    def test_missing_configured_python_blocks(self):
        self.git("config", "instagene.python", str(self.root / "missing-python"))
        result = self.git("commit", "-qm", "Validate commit gate", check=False)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(self.log.exists())

    def test_commit_message_rules(self):
        self.blocked_message("fix", False)
        self.blocked_message("", False)
        self.blocked_message("A descriptive change", True)
        self.blocked_message("fixup! original change", True)

    def blocked_message(self, subject, valid):
        message = self.root / ".git/message.txt"
        message.write_text(subject + "\n")
        result = self.command([sys.executable, self.root / "scripts/commit-msg.py", message], check=False)
        self.assertEqual(valid, result.returncode == 0, result.stdout)
