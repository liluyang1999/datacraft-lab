"""Exercise the real Unix Wrapper without requiring a live Central request."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
GATE = Path("cicd/build/check-maven-wrapper.sh")
PROPS = Path(".mvn/wrapper/maven-wrapper.properties")


@unittest.skipUnless(sys.platform.startswith("linux"), "Unix Wrapper gate")
class WrapperTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.work = Path(temporary.name)
        for item in (GATE, Path("cicd/lib.sh"), Path("mvnw"), PROPS, Path("cicd/build/probe_wrapper.py")):
            if (ROOT / item).is_file():
                (self.work / item.parent).mkdir(parents=True, exist_ok=True)
                shutil.copy2(ROOT / item, self.work / item)
        (self.work / "mvnw").chmod(0o700)
        self.archive = self.work / "input.zip"
        props = (ROOT / PROPS).read_text(encoding="utf-8")
        url = next(line.split("=", 1)[1] for line in props.splitlines() if line.startswith("distributionUrl="))
        version = url.split("/")[-2]
        with zipfile.ZipFile(self.archive, "w") as package:
            info = zipfile.ZipInfo(f"apache-maven-{version}/bin/mvn")
            info.external_attr = 0o100755 << 16
            package.writestr(info, f"#!/bin/sh\necho 'Apache Maven {version}'\necho invoked >> \"$TRACE\"\n")
        digest = hashlib.sha256(self.archive.read_bytes()).hexdigest()
        (self.work / PROPS).write_text(
            f"distributionUrl={url}\ndistributionSha256Sum={digest}\n", encoding="utf-8")
        self.trace = self.work / "calls"
        # Only the initial Central transfer is substituted. Loopback requests use real clients.
        self.tool("curl", f"""case "$*" in
  *127.0.0.1*) exec /usr/bin/curl "$@" ;;
esac
case "$*" in
  *https://archive.apache.org/dist/maven/maven-3/{version}/binaries/apache-maven-{version}-bin.zip*)
    echo archive >> "$TRACE"
    if [ "$MODE" = double ]; then echo 503; exit 22; fi
    ;;
  *https://repo.maven.apache.org/*)
    echo fetched >> "$TRACE"
    case "$MODE" in
      failed) echo 403; exit 22 ;;
      throttled|double) echo 429; exit 22 ;;
    esac
    ;;
  *) exit 7 ;;
esac
while [ "$1" != --output ] && [ "$#" -gt 0 ]; do shift; done
if [ "$#" -gt 1 ]; then cp "$ZIP_INPUT" "$2"; echo 200; else cat "$ZIP_INPUT"; fi
""")
        self.tool("wget", """case "$*" in
  *127.0.0.1*) exec /usr/bin/wget "$@" ;;
  *) echo 'wget: Failed to fetch distribution' >&2; exit 8 ;;
esac
""")
        if not shutil.which("unzip"):
            self.tool("unzip", """python3 -m zipfile -e "$2" "$4"
chmod +x "$4"/apache-maven-*/bin/mvn
""")

    def tool(self, name, source):
        path = self.work / name
        path.write_text("#!/bin/sh\n" + source, encoding="utf-8")
        path.chmod(0o700)

    def run_gate(self, mode="ok", cache=False):
        env = dict(os.environ, RUNNER_TEMP=str(self.work), TRACE=str(self.trace),
                   ZIP_INPUT=str(self.archive), MODE=mode, PATH=f"{self.work}:{os.environ['PATH']}")
        for name in ("MVNW_USERNAME", "MVNW_PASSWORD", "MVNW_REPOURL"):
            env.pop(name, None)
        env["DATACRAFT_CI_CACHE_WRAPPER"] = str(cache).lower()
        return subprocess.run(["bash", str(GATE)], cwd=self.work, env=env, capture_output=True,
                              text=True, timeout=25)

    def test_one_fetch_and_two_fresh_downloads_execute_only_the_valid_pin(self):
        result = self.run_gate()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(["fetched", "invoked"], self.trace.read_text().splitlines())
        self.assertIn("Failed to validate Maven distribution SHA-256", result.stdout)
        self.assertIn("Apache Maven", result.stdout)

    def test_transfer_failure_cannot_pass_as_a_digest_rejection(self):
        result = self.run_gate("failed")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("distribution download failed", result.stdout + result.stderr)
        self.assertNotIn("Failed to validate Maven distribution SHA-256", result.stdout)
        self.assertEqual(["fetched"], self.trace.read_text().splitlines())

    def test_only_throttling_uses_the_exact_apache_archive_and_rechecks_both_pins(self):
        result = self.run_gate("throttled")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(["fetched", "archive", "invoked"], self.trace.read_text().splitlines())
        self.assertIn("429", result.stdout + result.stderr)
        self.assertIn("Failed to validate Maven distribution SHA-256", result.stdout)

    def test_throttling_then_archive_failure_or_wrong_digest_is_fatal(self):
        for mode in ("double", "throttled"):
            with self.subTest(mode=mode):
                self.trace.write_text("")
                self.archive.write_bytes(b"wrong ZIP")
                result = self.run_gate(mode, cache=True)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(["fetched", "archive"], self.trace.read_text().splitlines())
                self.assertFalse((self.work / "datacraft-wrapper/distribution.zip").exists())

    def test_cache_hit_rechecks_digest_and_runs_both_probes_without_network(self):
        cold = self.run_gate(cache=True)
        self.assertEqual(0, cold.returncode, cold.stdout + cold.stderr)
        warm = self.run_gate("failed", cache=True)
        self.assertEqual(0, warm.returncode, warm.stdout + warm.stderr)
        self.assertIn("Failed to validate Maven distribution SHA-256", warm.stdout)
        self.assertEqual(["fetched", "invoked", "invoked"], self.trace.read_text().splitlines())
        saved = self.work / "datacraft-wrapper/distribution.zip"
        saved.write_bytes(b"corrupt")
        invalid = self.run_gate(cache=True)
        self.assertNotEqual(0, invalid.returncode)
        self.assertIn("does not match the pinned SHA-256", invalid.stdout + invalid.stderr)
        self.assertEqual(b"corrupt", saved.read_bytes())
        self.assertEqual(["fetched", "invoked", "invoked"], self.trace.read_text().splitlines())

    def test_bad_artifact_never_reaches_the_wrapper(self):
        self.archive.write_bytes(b"not the pinned archive")
        result = self.run_gate()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("does not match the pinned SHA-256", result.stdout + result.stderr)
        self.assertEqual(["fetched"], self.trace.read_text().splitlines())

    def test_duplicate_pin_is_rejected_before_network_access(self):
        with (self.work / PROPS).open("a", encoding="utf-8") as props:
            props.write("distributionSha256Sum=" + "a" * 64 + "\n")
        result = self.run_gate()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("exactly one", result.stdout + result.stderr)
        self.assertFalse(self.trace.exists())
