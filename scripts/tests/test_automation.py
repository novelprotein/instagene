import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import call, patch
import zipfile

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import automation
import benchmarks
import release
import smoke


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), SCRIPTS / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class CommandTests(unittest.TestCase):
    def test_compile_targets_and_argument_forwarding(self):
        module = load("compile")
        for target, tasks in module.TASKS.items():
            with patch.object(sys, "argv", ["compile.py", target, '-Pname=value with spaces', '--info']), patch.object(module, "gradle") as call:
                module.compile_main()
                call.assert_called_once_with(*tasks, "--quiet", '-Pname=value with spaces', '--info')

    def test_test_all_runs_python_and_unfiltered_jvm_tests(self):
        module = load("test")
        with patch.object(sys, "argv", ["test.py", "all", "--rerun"]), patch.object(module, "run") as python, patch.object(module, "gradle") as gradle:
            module.test_main()
            self.assertIn("unittest", python.call_args.args[0])
            gradle.assert_called_once_with(":tests:test", "--quiet", "--rerun")

    def test_targeted_tests_keep_filters(self):
        module = load("test")
        with patch.object(sys, "argv", ["test.py", "gui"]), patch.object(module, "gradle") as call, patch.object(module, "run") as python:
            module.test_main()
            call.assert_called_once_with(":tests:test", "--tests", "org.instagene.app.gui.*", "--quiet")
            python.assert_not_called()

    def test_run_defaults_and_invalid_library_target(self):
        module = load("run")
        with patch.object(sys, "argv", ["run.py"]), patch.object(module, "gradle") as call:
            module.run_main()
            call.assert_called_once_with(":app-gui:runGui", "--quiet")
        with patch.object(sys, "argv", ["run.py", "engine"]), self.assertRaises(ValueError):
            module.run_main()

    def test_runtime_environment_preserves_override_and_spaces(self):
        with patch.dict(os.environ, {"JAVA_HOME": "C:/a path/JDK", "PATH": "original"}), patch.object(automation, "setting", return_value="wrong"):
            env = automation.environment()
            self.assertEqual("C:/a path/JDK", env["JAVA_HOME"])
            self.assertTrue(env["PATH"].endswith(os.pathsep + "original"))
        with patch.dict(os.environ, {}, clear=True), patch.object(automation, "setting", return_value="/configured/jdk"):
            self.assertEqual("/configured/jdk", automation.environment()["JAVA_HOME"])

    def test_gradle_selects_platform_wrapper_without_shell_interpolation(self):
        with patch.object(automation, "run") as call, patch.object(automation, "environment", return_value={}):
            automation.gradle("task", '-Ptext=spaces & literal $value')
            self.assertEqual("gradlew.bat" if os.name == "nt" else "gradlew", call.call_args.args[0][0].name)
            self.assertIn('-Ptext=spaces & literal $value', call.call_args.args[0])

    def test_failed_child_preserves_exit_status(self):
        def fail():
            raise subprocess.CalledProcessError(7, ["child"])
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
            automation.main(fail)
        self.assertEqual(7, error.exception.code)

    def test_missing_documentation_dependency_fails(self):
        module = load("check-docs")
        with patch.object(module, "run", return_value=subprocess.CompletedProcess([], 1)), self.assertRaisesRegex(RuntimeError, "MkDocs is unavailable"):
            module.check_docs()

    def test_build_gate_stops_when_tests_fail(self):
        module = load("check-build")
        with patch.object(module, "script", side_effect=subprocess.CalledProcessError(4, ["test"])) as call, self.assertRaises(subprocess.CalledProcessError):
            module.check_build()
        call.assert_called_once_with("test", "all", "--rerun")

    def test_build_gate_forwards_gradle_arguments_to_both_phases(self):
        module = load("check-build")
        with patch.object(module, "script") as script:
            module.check_build("-Dinstagene.heap=1g")
        self.assertEqual([
            call("test", "all", "--rerun", "-Dinstagene.heap=1g"),
            call("compile", "all", "build", "-Dinstagene.heap=1g"),
        ], script.call_args_list)


class ArtifactTests(unittest.TestCase):
    def test_release_tags_match_project_version(self):
        with patch.object(release, "version", return_value="0.0.4"):
            release.validate("v0.0.4")
            for tag in ["0.0.4", "v0.0.5", "v0.0.4;bad"]:
                with self.subTest(tag=tag), self.assertRaises(RuntimeError):
                    release.validate(tag)

    def test_checksums_are_repeatable_and_exclude_manifest(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "artifact with spaces.zip").write_bytes(b"artifact")
            release.checksums(root)
            expected = hashlib.sha256(b"artifact").hexdigest() + "  artifact with spaces.zip\n"
            self.assertEqual(expected, (root / "sha256sums.txt").read_text())
            release.checksums(root)
            self.assertEqual(expected, (root / "sha256sums.txt").read_text())

    def test_zip_checks_detect_missing_entries(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "artifact.zip"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("required", "data")
            smoke.zip_entries(path, ["required"])
            with self.assertRaises(RuntimeError):
                smoke.zip_entries(path, ["missing"])

    def test_native_smoke_uses_project_version_and_fails_on_wrong_output(self):
        with tempfile.TemporaryDirectory() as temp:
            binary = Path(temp) / "native"
            binary.touch()
            for tags, reported in [
                ("v0.0.4\n", "0.0.4"),
                ("0.0.4\n", "0.0.4"),
                ("v0.0.3\n", "0.0.4+abcdef1"),
            ]:
                with self.subTest(tags=tags), patch.dict(os.environ, {"RUNNER_TEMP": temp}), \
                        patch.object(smoke, "version", return_value="0.0.4"), \
                        patch.object(smoke, "git", side_effect=[
                            subprocess.CompletedProcess([], 0, tags),
                            subprocess.CompletedProcess([], 0, "abcdef1\n"),
                        ]), patch.object(smoke, "run") as run:
                    run.return_value = subprocess.CompletedProcess([], 0, f"InstaGene {reported}\n")
                    smoke.native(binary)

            with patch.dict(os.environ, {"RUNNER_TEMP": temp}), patch.object(smoke, "version", return_value="0.0.4"), \
                    patch.object(smoke, "git", side_effect=[
                        subprocess.CompletedProcess([], 0, ""),
                        subprocess.CompletedProcess([], 0, "abcdef1\n"),
                    ]), patch.object(smoke, "run", return_value=subprocess.CompletedProcess([], 0, "InstaGene 0.0.4\n")):
                with self.assertRaisesRegex(RuntimeError, r"expected 'InstaGene 0\.0\.4\+abcdef1', got 'InstaGene 0\.0\.4'"):
                    smoke.native(binary)

    def test_deb_desktop_check_ignores_jdk_directory(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "java.desktop").mkdir()
            with self.assertRaisesRegex(RuntimeError, "DEB has no desktop entry"):
                smoke.check_deb_desktop_entries(root, b"logo")
            (root / "logo.png").write_bytes(b"logo")
            (root / "InstaGene.desktop").write_text("Icon=/logo.png\n", encoding="utf-8")
            smoke.check_deb_desktop_entries(root, b"logo")

    def test_benchmark_parsing_and_summary_with_and_without_baseline(self):
        previous = Path.cwd()
        with tempfile.TemporaryDirectory() as temp:
            try:
                os.chdir(temp)
                Path("bench-results.txt").write_text("== Benchmark: synthetic (120 bp) ==\n--- Search ---\n  motif  12.5 ms\n")
                benchmarks.parse("abcdef123456")
                data = json.loads(Path("bench-results.json").read_text())
                self.assertEqual("abcdef1", data["commit"])
                self.assertEqual([{"label": "Search/motif", "ms": 12.5}], data["results"])
                with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": "summary.md"}):
                    benchmarks.summary()
                self.assertIn("first run", Path("summary.md").read_text())
                data.update(commit="previous", results=[{"label": "Search/motif", "ms": 10.0}])
                Path("baseline.json").write_text(json.dumps(data))
                benchmarks.summary("summary.md")
                self.assertIn("+25.0%", Path("summary.md").read_text())
            finally:
                os.chdir(previous)

    def test_publishing_rejects_path_escape_and_cleans_worktree(self):
        import publishing
        with patch.object(publishing, "fetch", return_value=True), patch.object(publishing, "git") as git:
            # A fake worktree still needs a directory for the path validation.
            def create(*args, **kwargs):
                if args[:2] == ("worktree", "add"):
                    Path(args[3]).mkdir()
                return subprocess.CompletedProcess([], 0, "")
            git.side_effect = create
            with self.assertRaisesRegex(RuntimeError, "Unsafe artifact path"):
                publishing.publish_branch("branch", {"../escape": b"data"}, "message")
            self.assertEqual(("worktree", "remove", "--force"), git.call_args.args[:3])

    def test_documentation_archive_preserves_history_and_deduplicates_manifest(self):
        module = load("publish-docs")
        with tempfile.TemporaryDirectory() as temp, patch.object(module, "ROOT", Path(temp)), patch.object(module, "fetch", return_value=True), patch.object(module, "git") as git:
            old = {"commit": "old1234", "timestamp": "2026-01-01", "sequence": "old"}
            new = {"commit": "new1234", "timestamp": "2026-02-01", "sequence": "new"}
            def response(*args, **kwargs):
                if args[0] == "ls-tree":
                    return subprocess.CompletedProcess([], 0, "benchmarks/archive/old1234.json\n")
                return subprocess.CompletedProcess([], 0, json.dumps(new if "benchmark-baseline" in args[1] else old))
            git.side_effect = response
            module.archive()
            module.archive()
            root = Path(temp) / "site/benchmarks"
            manifest = json.loads((root / "manifest.json").read_text())
            self.assertEqual(["old1234", "new1234"], [item["sha"] for item in manifest])
            self.assertEqual(old, json.loads((root / "archive/old1234.json").read_text()))

    def test_branch_fetch_distinguishes_missing_branch_from_network_failure(self):
        import publishing
        with patch.object(publishing, "git", return_value=subprocess.CompletedProcess(["git"], 2)):
            self.assertFalse(publishing.fetch("new-branch"))
        with patch.object(publishing, "git", return_value=subprocess.CompletedProcess(["git"], 128)), self.assertRaises(subprocess.CalledProcessError):
            publishing.fetch("existing-branch")

    def test_deb_repack_validates_paths_and_preserves_executable_launcher(self):
        module = load("repack-deb")
        with tempfile.TemporaryDirectory() as temp, patch.object(module, "ROOT", Path(temp)), patch.object(module, "run") as call:
            root = Path(temp)
            packages = root / "app-gui/build/packages"
            packages.mkdir(parents=True)
            (packages / "app.deb").write_bytes(b"deb")
            launcher = root / "launcher"
            launcher.write_text("native launcher")
            work = root / "app-gui/build/repack"
            def check_launcher(args):
                if args[1] == "-b":
                    path = args[3] / "usr/bin/instagene"
                    self.assertEqual("native launcher", path.read_text())
                    if os.name != "nt":
                        self.assertTrue(os.access(path, os.X_OK))
            call.side_effect = check_launcher
            module.repack(packages, launcher, work)
            self.assertEqual(3, call.call_count)
            for unsafe in [root, packages / "inside"]:
                with self.assertRaises(RuntimeError):
                    module.repack(packages, launcher, unsafe)


class RouterTests(unittest.TestCase):
    def test_endpoints_and_model_validation(self):
        module = load("setup-9router")
        self.assertEqual("https://router.example/v1", module.endpoint(" https://router.example/ "))
        self.assertEqual("https://router.example/v1", module.endpoint("https://router.example/v1"))
        for url in ["http://router.example", "https://key@router.example", "https://router.example/?secret=1", "https://router.example/#x", "https://router.example:bad"]:
            with self.subTest(url=url), self.assertRaises((ValueError, RuntimeError)):
                module.endpoint(url)
        self.assertEqual(["a", "b"], module.model_ids({"data": [{"id": "b"}, {"id": "a"}, {"id": "a"}]}))
        for response in [{}, {"data": []}, {"data": [{"id": "\nsecret"}]}, {"data": ["invalid"]}]:
            with self.assertRaises(RuntimeError):
                module.model_ids(response)

    def test_redirects_are_not_followed(self):
        self.assertIsNone(load("setup-9router").NoRedirect().redirect_request(None, None, 302, "", {}, "https://other"))
