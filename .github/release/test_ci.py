"""CI may narrow the Minecraft matrix only for known, isolated inputs."""

from contextlib import chdir
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import ci


BASE = "a" * 40
HEAD = "b" * 40
TREE = "c" * 40
VERSION = "platform/modern/versions/1.20.1-forge/gradle.properties"
CATALOG = {
    "1.16.5-forge": dict(controller="legacy", source="forge"),
    "1.20.1-forge": dict(controller="modern", source="forge"),
    "1.20.1-neoforge": dict(controller="modern", source="forge"),
    "1.21.1-neoforge": dict(controller="modern", source="neoforge"),
    "1.21.1-fabric": dict(controller="modern", source="fabric"),
}


class Selection(unittest.TestCase):
    def test_push_includes_earlier_changes_and_both_sides_of_renames(self):
        def git(*args):
            return subprocess.check_output(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                            "-c", "commit.gpgSign=false", *args], text=True).strip()

        with tempfile.TemporaryDirectory() as tmp, chdir(tmp):
            git("init")
            source = Path("platform/modern/src/forge/java/Main.java")
            source.parent.mkdir(parents=True)
            source.write_text("example")
            git("add", ".")
            git("commit", "-m", "start")
            base = git("rev-parse", "HEAD")
            dest = Path("platform/modern/src/fabric/java/Main.java")
            dest.parent.mkdir(parents=True)
            source.rename(dest)
            git("add", "-A")
            git("commit", "-m", "move loader source")
            Path("README.md").touch()
            git("add", ".")
            git("commit", "-m", "update docs")
            paths = ci.changes(base)
            self.assertEqual(set(paths), {source.as_posix(), dest.as_posix(), "README.md"})
            self.assertEqual(ci.plan("push", base, paths, TREE)[0], "targeted")
            self.assertEqual(ci.targets(paths, CATALOG), ["1.20.1-forge", "1.20.1-neoforge", "1.21.1-fabric"])

    def test_docs_and_shared_assets(self):
        docs = ["README.zh-CN.md", "docs/architecture.md", "docs/benchmarks/netem.svg"]
        self.assertEqual(ci.plan("pull_request", BASE, docs, TREE)[0], "docs")
        for path in ["docs/keel.svg", "platform/modern/src/main/resources/assets/keel/lang/en_us.json",
                     "platform/modern/src/test/java/Check.java", "java/core/src/test/java/Test.java",
                     "native/crates/keel-tools/tests/trace.rs", "build.gradle.kts", "unknown"]:
            with self.subTest(path=path):
                self.assertEqual(ci.plan("pull_request", BASE, docs + [path], TREE)[0], "full")
        for event in ["workflow_dispatch", "schedule"]:
            self.assertEqual(ci.plan(event, BASE, docs, TREE)[0], "full")

    def test_unavailable_range_never_skips_checks(self):
        for base in ["", "0" * 40, "bad", BASE]:
            with patch("ci.git", side_effect=subprocess.CalledProcessError(128, "git")):
                self.assertEqual(ci.plan("push", base, ci.changes(base), TREE)[0], "full")

    def test_versions_and_loader_source_sets(self):
        self.assertEqual(ci.targets([VERSION, "CHANGELOG.md"], CATALOG), ["1.20.1-forge"])
        paths = ["platform/modern/src/forge/java/Main.java", "platform/modern/src/fabric/test/Test.java"]
        self.assertEqual(ci.plan("pull_request", BASE, paths, TREE)[0], "targeted")
        self.assertEqual(ci.targets(paths, CATALOG), ["1.20.1-forge", "1.20.1-neoforge", "1.21.1-fabric"])
        for unknown in [VERSION.replace("1.20.1", "9.99"), VERSION.replace("modern", "legacy"),
                        "platform/legacy/src/neoforge/java/Main.java", "settings.gradle.kts"]:
            self.assertEqual(ci.targets([VERSION, unknown], CATALOG), [])

    def test_unresolved_target_runs_full_build(self):
        with patch.dict(os.environ, MODE="targeted"), patch("ci.changes", return_value=[VERSION]), \
                patch("ci.OUTPUT") as output, patch("ci.subprocess.run") as run, patch("ci.summary"):
            (output / "catalog.json").read_text.return_value = "{}"
            ci.build(BASE)
            self.assertEqual(run.call_args.args[0][1:], ["build", ":releaseTargets"])


class Merge(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(id=42, event="pull_request", head_sha=HEAD, conclusion="success",
                             html_url="https://github.com/example/project/actions/runs/42")
        self.marker = dict(name=f"Build tree {TREE} from {BASE}", conclusion="success")
        self.jobs = [dict(name=name, conclusion="success") for name in
                     ["release-tests", "Rust (ubuntu-latest)", "Rust (windows-latest)", "Rust (macos-latest)"]]
        self.jobs.append(dict(name="Gradle build", conclusion="success", steps=[self.marker]))

    def decision(self, parents=f"{BASE} {HEAD}", tree=TREE):
        with patch("ci.git", return_value=parents), \
                patch("ci.api", side_effect=[{"workflow_runs": [self.run_info]}, {"jobs": self.jobs}]):
            return ci.plan("push", BASE, ["java/core/Shared.java"], tree)[0]

    def test_match_requires_base_head_tree_and_checks(self):
        self.assertEqual(self.decision(), "reuse")
        for parents in [BASE, f"{TREE} {HEAD}", f"{BASE} {TREE}", f"{BASE} {HEAD} {TREE}"]:
            self.assertEqual(self.decision(parents), "full")
        self.assertEqual(self.decision(tree=BASE), "full")
        self.marker["conclusion"] = "skipped"
        self.assertEqual(self.decision(), "full")
        self.marker["conclusion"] = "success"
        self.jobs[3]["conclusion"] = "cancelled"
        self.assertEqual(self.decision(), "full")

    def test_unverified_runs_are_not_reused(self):
        for key, value in [("event", "push"), ("conclusion", "failure")]:
            with patch.dict(self.run_info, {key: value}):
                self.assertEqual(self.decision(), "full")
        with patch("ci.git", return_value=f"{BASE} {HEAD}"), patch("ci.api", side_effect=TimeoutError):
            self.assertIsNone(ci.verified_merge(BASE, TREE))
        with patch("ci.verified_merge") as verify:
            self.assertEqual(ci.plan("push", BASE, [".github/workflows/ci.yml"], TREE)[0], "full")
            verify.assert_not_called()
