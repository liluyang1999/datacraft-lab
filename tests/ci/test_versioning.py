"""The product has one version, written once (docs/versioning.md), and every consumer reads it.

The root pom.xml `revision` is the only version literal: every module and the desktop inherit it
through `${revision}`, the CLI and the desktop read it from a filtered resource, the packaging,
the installer and the workflows read it through cicd/release/version.py. No consumer writes the
number again, and the changelog has an entry for it. Also: the release gate of the CI/CD entry
(cicd/release/deploy.py) and the installer job's outputs (cicd/desktop/release.py outputs).
"""

import contextlib
from functools import partial
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ElementTree

REPOSITORY = Path(__file__).resolve().parents[2]
NAMESPACE = "{http://maven.apache.org/POM/4.0.0}"


def load(name, relative):
    spec = importlib.util.spec_from_file_location(name, REPOSITORY / relative)
    assert spec is not None and spec.loader is not None, relative
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


version = load("version", "cicd/release/version.py")
deploy = load("deploy", "cicd/release/deploy.py")
release = load("release", "cicd/desktop/release.py")

# Files that consume the version and must never write it: build manifests, sources, scripts,
# workflows, the installer, the entry points and the tests. Documents may name the current version.
CONSUMERS = re.compile(
    r"^(?:\.github/|cicd/|deploy/|desktop/|modules/|tests/|orchestration/|design/ui/prototype\.js$|Makefile$|build\.bat$|"
    r"run\.bat$|pom\.xml$)")


def product_literal(current):
    return re.compile(
        rf"(?<![\w.])v?{re.escape(current)}(?![\w.])"
        r"|(?:\bdatacraft(?:-lab|-desktop)?[ /]+|数艺工坊\s*|版本\s*|\bversion\s*=\s*[\"'])"
        r"v?[0-9]+\.[0-9]+(?:\.[0-9]+)?(?![\w.])", re.IGNORECASE)


def tracked_files():
    listed = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                            cwd=REPOSITORY, capture_output=True, check=True, timeout=120).stdout
    return [name for name in listed.decode("utf-8", "surrogateescape").split("\0")
            if name and (REPOSITORY / name).is_file()]


class VersionSourceTests(unittest.TestCase):
    def test_the_root_pom_revision_is_a_three_number_release(self):
        current = version.product_version(REPOSITORY)
        self.assertRegex(current, r"^\d+\.\d+\.\d+$")
        root = ElementTree.parse(REPOSITORY / "pom.xml").getroot()
        self.assertEqual("${revision}", root.findtext(f"{NAMESPACE}version"))

    def test_malformed_versions_are_refused(self):
        for value in ("2.4", "2.4.1-SNAPSHOT", "02.4.1", "2.4.1.0", "2.4.1２", "65536.0.0", " 2.4.1", "v2.4.1"):
            with self.subTest(value=value), self.assertRaises(version.InvalidVersion):
                version.check(value)
        self.assertEqual("65535.0.9", version.check("65535.0.9"))

    def test_every_module_and_the_desktop_inherit_the_revision(self):
        poms = sorted(REPOSITORY.glob("modules/*/*/pom.xml")) + [REPOSITORY / "desktop/pom.xml"]
        self.assertGreaterEqual(len(poms), 9)
        for pom in poms:
            with self.subTest(pom=pom.relative_to(REPOSITORY).as_posix()):
                project = ElementTree.parse(pom).getroot()
                self.assertEqual("${revision}", project.findtext(f"{NAMESPACE}parent/{NAMESPACE}version"))
                self.assertIsNone(project.find(f"{NAMESPACE}version"), "a module sets no version")

    def test_stale_product_captions_are_not_dependency_versions(self):
        current = version.product_version(REPOSITORY)
        literal = product_literal(current)
        for line in ("v" + current, "datacraft-lab 9.8.7", "DataCraft-Desktop/9.8", "版本 9.8.7",
                     "数艺工坊 v9.8.7", 'String VERSION = "9.8.7";'):
            self.assertRegex(line, literal)
        for line in ("<sqlite.jdbc.version>3.53.4.0</sqlite.jdbc.version>", "127.0.0.1", "Airflow 3.3.2"):
            self.assertNotRegex(line, literal)

    def test_no_consumer_writes_the_version_again(self):
        current = version.product_version(REPOSITORY)
        literal = product_literal(current)
        exact = re.compile(rf"(?<![\w.])v?{re.escape(current)}(?![\w.])", re.IGNORECASE)
        offenders = []
        for name in tracked_files():
            if not CONSUMERS.match(name) or name.endswith((".jar", ".ttf", ".png", ".ico")):
                continue
            text = (REPOSITORY / name).read_text(encoding="utf-8", errors="replace")
            for number, line in enumerate(text.splitlines(), 1):
                if name == "pom.xml" and "<revision>" in line:
                    continue
                # Historic test installs and third-party metadata own independent version numbers.
                production = ("/src/main/" in name and name.endswith((".java", ".scala"))) or name == "design/ui/prototype.js"
                if (literal if production else exact).search(line):
                    offenders.append(f"{name}:{number}: {line.strip()}")
        self.assertEqual([], offenders, "read the version from the root pom.xml revision instead")

    def test_the_changelog_has_an_entry_for_the_version(self):
        current = version.product_version(REPOSITORY)
        changelog = (REPOSITORY / "docs/CHANGELOG.md").read_text(encoding="utf-8")
        self.assertRegex(changelog, r"(?m)^## \[Unreleased\]$")
        self.assertRegex(changelog, rf"(?m)^## \[{re.escape(current)}\] - ")
        self.assertLess(changelog.index("## [Unreleased]"), changelog.index(f"## [{current}]"))

    def test_the_cli_and_the_desktop_read_the_build_version(self):
        parser = (REPOSITORY / "modules/interfaces/datacraft-cli/src/main/scala/com/example/"
                  "datacraft/cli/CliParser.scala").read_text(encoding="utf-8")
        self.assertIn("head(AppInfo.DEFAULT_APP_NAME, AppInfo.version())", parser)
        for resource in ("modules/core/datacraft-common/src/main/resources/com/example/datacraft/"
                         "common/version.properties",
                         "desktop/src/main/resources/com/example/datacraft/desktop/version.properties"):
            with self.subTest(resource=resource):
                self.assertIn("version=${project.version}\n",
                              (REPOSITORY / resource).read_text(encoding="utf-8"))


class DeployGateTests(unittest.TestCase):
    CURRENT = version.product_version(REPOSITORY)

    def environment(self, **values):
        base = {"REF": "refs/heads/main", "SHA": "a" * 40, "REQUESTED": self.CURRENT}
        base.update(values)
        return base

    def test_a_request_is_accepted_only_on_main_with_the_source_version_and_a_free_tag(self):
        free = lambda tag, root: None  # noqa: E731
        self.assertEqual(self.CURRENT, deploy.request(self.environment(), REPOSITORY, free))
        same = lambda tag, root: "a" * 40  # noqa: E731
        self.assertEqual(self.CURRENT, deploy.request(self.environment(), REPOSITORY, same))
        refusals = [
            (self.environment(REF="refs/heads/develop"), free, "main only"),
            (self.environment(REQUESTED="0.0.1"), free, "differs from the version source"),
            (self.environment(REQUESTED=""), free, "differs from the version source"),
            (self.environment(), lambda tag, root: "b" * 40, "already names"),
        ]
        for environment, lookup, reason in refusals:
            with self.subTest(reason=reason), self.assertRaisesRegex(deploy.Refused, reason):
                deploy.request(environment, REPOSITORY, lookup)

    def test_tag_lookup_distinguishes_missing_tags_from_invalid_repositories_and_blob_tags(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            # TMP may itself be in the checkout. Git must not discover a parent repository.
            git = partial(subprocess.run, env={**os.environ, "GIT_CEILING_DIRECTORIES": str(root.parent.resolve())})
            with patch.object(deploy.subprocess, "run", git), \
                    self.assertRaises(deploy.Refused):
                deploy.tagged_commit("product", root)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True, timeout=30)
            self.assertIsNone(deploy.tagged_commit("product", root))
            blob = subprocess.run(["git", "hash-object", "-w", "--stdin"], input=b"data", cwd=root,
                                  capture_output=True, check=True, timeout=30).stdout.decode().strip()
            subprocess.run(["git", "update-ref", "refs/tags/product", blob], cwd=root, check=True, timeout=30)
            with self.assertRaises(deploy.Refused):
                deploy.tagged_commit("product", root)

    def test_publishing_checks_the_built_version_and_publishes_nothing(self):
        artifact = f"release-DatacraftLab-{self.CURRENT}-windows-x64-run12-attempt2"
        environment = self.environment(PACKAGED=self.CURRENT, ARTIFACT=artifact, SHA256="c" * 64)
        summary = deploy.publish(environment)
        self.assertIn(f"Deploy {self.CURRENT}", summary)
        self.assertIn("nothing was published", summary)
        self.assertIn("c" * 64, summary)
        for invalid in ({"ARTIFACT": ""}, {"ARTIFACT": artifact.replace("release-", "build-")},
                        {"SHA256": "x" * 64}, {"SHA": ""}):
            with self.subTest(invalid=invalid), self.assertRaises(deploy.Refused):
                deploy.publish(environment | invalid)
        with self.assertRaisesRegex(deploy.Refused, "the build produced"):
            deploy.publish(self.environment(PACKAGED="9.9.9"))
        with self.assertRaisesRegex(deploy.Refused, "main only"):
            deploy.publish(self.environment(REF="refs/heads/develop", PACKAGED=self.CURRENT))


class InstallerOutputsTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "pom.xml").write_bytes((REPOSITORY / "pom.xml").read_bytes())
        (self.root / "dist").mkdir()
        self.installer = self.root / "dist/Setup.exe"
        self.checksum = self.root / "dist/Setup.exe.sha256"
        self.digest = hashlib.sha256(b"installer").hexdigest()
        self.report = self.root / "desktop/target/installer/lifecycle.json"
        self.report.parent.mkdir(parents=True)
        self.proof = {"installer": "Setup.exe", "version": version.product_version(self.root),
                      "fixture": None, "sha256": self.digest}
        self.transition = {"from": self.proof["version"], "to": "3.0.1", "older_setup_exit": 1,
                           "profile_preserved": True, "reinstalled_version": self.proof["version"],
                           "retired_settings_and_activity_restored": True}
        self.proof.update(retired_transition=self.transition, retired_sha256="b" * 64, retired_commit="a" * 40)
        self.output, self.summary = self.root / "out.txt", self.root / "summary.md"
        self.environment = {"ARTIFACT_PREFIX": "release", "GITHUB_RUN_NUMBER": "12",
                            "GITHUB_RUN_ATTEMPT": "2", "GITHUB_OUTPUT": str(self.output),
                            "GITHUB_STEP_SUMMARY": str(self.summary)}

    def test_invalid_installers_never_produce_build_outputs(self):
        valid = f"{self.digest}  Setup.exe\n".encode()
        for payload, checksum, problem in (
            (None, valid, "is missing or empty"),
            (b"", valid, "is missing or empty"),
            (b"changed installer", valid, "differs from its recorded SHA-256"),
            (b"installer", b"not a checksum\n", "holds no SHA-256"),
            (b"installer", None, "cannot read dist/Setup.exe.sha256"),
            (b"installer", b"\xff", "cannot read dist/Setup.exe.sha256"),
        ):
            with self.subTest(payload=payload, checksum=checksum):
                self.installer.unlink(missing_ok=True)
                self.checksum.unlink(missing_ok=True)
                if payload is not None:
                    self.installer.write_bytes(payload)
                if checksum is not None:
                    self.checksum.write_bytes(checksum)
                # A runner would otherwise turn the expected diagnostics into failed checks.
                with contextlib.redirect_stdout(io.StringIO()) as messages:
                    self.assertEqual(1, release.outputs(self.environment, self.root))
                self.assertTrue(messages.getvalue().startswith("::error::"))
                self.assertIn(problem, messages.getvalue())
                self.assertFalse(self.output.exists())
                self.assertFalse(self.summary.exists())

    def test_installer_read_failure_stops_the_handoff(self):
        self.installer.write_bytes(b"installer")
        self.checksum.write_text(f"{self.digest}  Setup.exe\n", encoding="utf-8")
        with patch.object(hashlib, "file_digest", side_effect=OSError("read failed")), \
                contextlib.redirect_stdout(io.StringIO()) as messages:
            self.assertEqual(1, release.outputs(self.environment, self.root))
        self.assertIn("::error::cannot read dist/Setup.exe", messages.getvalue())
        self.assertFalse(self.output.exists())
        self.assertFalse(self.summary.exists())

    def test_a_matching_sidecar_cannot_relabel_an_unverified_or_stale_installer(self):
        self.installer.write_bytes(b"installer")
        self.checksum.write_text(f"{self.digest}  Setup.exe\n", encoding="utf-8")
        for change in (None, {"version": "9.8.7"}, {"sha256": "a" * 64},
                       {"fixture": "test"}, {"installer": "other.exe"}):
            with self.subTest(change=change), contextlib.redirect_stdout(io.StringIO()):
                if change:
                    self.report.write_text(json.dumps({**self.proof, **change}), encoding="utf-8")
                self.assertEqual(1, release.outputs(self.environment, self.root))
                self.assertFalse(self.output.exists())
                self.assertFalse(self.summary.exists())

    def test_handoff_requires_both_packages_and_the_complete_transition(self):
        self.installer.write_bytes(b"installer")
        self.checksum.write_text(f"{self.digest}  Setup.exe\n", encoding="utf-8")
        for change in ({"retired_transition": None}, {"retired_commit": ""}, {"retired_sha256": self.digest},
                       {"retired_transition": {**self.transition, "older_setup_exit": 0}},
                       {"retired_transition": {**self.transition, "reinstalled_version": "0.0.0"}},
                       {"retired_transition": {**self.transition, "profile_preserved": False}},
                       {"retired_transition": {**self.transition, "retired_settings_and_activity_restored": False}},
                       {"retired_transition": {**self.transition, "to": self.proof["version"]}},
                       {"retired_transition": {**self.transition, "from": "0.0.0"}},
                       {"upgrade": self.transition}):
            with self.subTest(change=change), contextlib.redirect_stdout(io.StringIO()):
                self.report.write_text(json.dumps({**self.proof, **change}), encoding="utf-8")
                self.assertEqual(1, release.outputs(self.environment, self.root))
                self.assertFalse(self.output.exists())
                self.assertFalse(self.summary.exists())

    def test_a_genuine_previous_version_still_uses_its_own_handoff(self):
        self.installer.write_bytes(b"installer")
        self.checksum.write_text(f"{self.digest}  Setup.exe\n", encoding="utf-8")
        upgrade = {"from": "0.0.0", "to": self.proof["version"], "older_setup_exit": 1, "profile_preserved": True}
        proof = {key: value for key, value in self.proof.items() if not key.startswith("retired_")}
        proof.update(upgrade=upgrade, previous_commit="d" * 40, previous_sha256="c" * 64)
        self.report.write_text(json.dumps(proof), encoding="utf-8")
        self.assertEqual(0, release.outputs(self.environment, self.root))

    def test_the_outputs_name_the_version_the_run_and_the_checksum(self):
        self.report.write_text(json.dumps(self.proof), encoding="utf-8")
        self.installer.write_bytes(b"installer")
        self.checksum.write_text(f"{self.digest}  Setup.exe\n", encoding="utf-8")
        self.assertEqual(0, release.outputs(self.environment, self.root))
        current = version.product_version(REPOSITORY)
        self.assertEqual(
            f"version={current}\n"
            f"artifact=release-DatacraftLab-{current}-windows-x64-run12-attempt2\n"
            f"sha256={self.digest}\n", self.output.read_text(encoding="utf-8"))
        self.assertIn(self.digest, self.summary.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
