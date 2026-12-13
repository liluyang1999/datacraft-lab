"""The Maven gates retry only confirmed Maven Central download throttling."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[2]
WRAPPER = REPO / "deploy" / "scripts" / "retry-central-429.sh"
THROTTLED = (
    "[ERROR] org.example:artifact could not be resolved: Could not transfer artifact "
    "org.example:artifact:pom:1 from/to central (https://repo.maven.apache.org/maven2): "
    "HTTP Status: 429"
)
FAKE = r"""
from pathlib import Path
import os
import sys

calls = Path(os.environ["RETRY_TEST_CALLS"])
with calls.open("a", encoding="utf-8") as stream:
    stream.write(" ".join(sys.argv[1:]) + "\n")
if "-U" in sys.argv[1:]:
    print("second invocation")
    sys.exit(int(os.environ["RETRY_TEST_SECOND"]))
print(os.environ["RETRY_TEST_OUTPUT"])
sys.exit(int(os.environ["RETRY_TEST_FIRST"]))
"""


@unittest.skipUnless(sys.platform.startswith("linux"), "Linux Maven desktop gate")
class MavenRateLimitTests(unittest.TestCase):
    def run_gate(self, output, first=1, second=0):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory)
            sleep = work / "sleep"
            sleep.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            sleep.chmod(0o700)
            calls = work / "calls"
            env = dict(os.environ, PATH=f"{work}{os.pathsep}{os.environ['PATH']}",
                       RETRY_TEST_CALLS=str(calls), RETRY_TEST_OUTPUT=output,
                       RETRY_TEST_FIRST=str(first), RETRY_TEST_SECOND=str(second))
            result = subprocess.run(["bash", str(WRAPPER), sys.executable, "-c", FAKE, "verify"],
                                    capture_output=True, text=True, env=env, timeout=10)
            self.assertTrue(calls.is_file(), result.stderr or result.stdout)
            return result, calls.read_text(encoding="utf-8").splitlines()

    def test_real_maven_throttle_retries_once_and_refreshes_missing_artifact(self):
        result, calls = self.run_gate(THROTTLED)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["verify", "verify -U"], calls)
        self.assertIn("retrying Maven once", result.stdout)

    def test_failed_retry_is_returned_with_no_third_attempt(self):
        result, calls = self.run_gate(THROTTLED, second=7)
        self.assertEqual(7, result.returncode)
        self.assertEqual(["verify", "verify -U"], calls)

    def test_application_429_other_repositories_and_other_errors_are_not_retried(self):
        for output in (
            "[ERROR] application test HTTP Status: 429",
            THROTTLED + "\n[ERROR] Tests run: 10, Failures: 1, Errors: 0, Skipped: 0",
            THROTTLED + "\n[ERROR] Checksum validation failed",
            THROTTLED.replace("429", "4290"),
            THROTTLED.replace("repo.maven.apache.org", "example.test"),
            THROTTLED.replace("HTTP Status: 429", "HTTP Status: 404"),
        ):
            with self.subTest(output=output):
                result, calls = self.run_gate(output, first=5)
                self.assertEqual(5, result.returncode)
                self.assertEqual(["verify"], calls)

    def test_package_builds_share_the_same_resolution_guard(self):
        build = (REPO / ".github/workflows/build.yml").read_text(encoding="utf-8")
        image = (REPO / "deploy/docker/Dockerfile.build").read_text(encoding="utf-8")
        self.assertIn("bash deploy/scripts/retry-central-429.sh ./mvnw ", build)
        self.assertIn("RUN bash deploy/scripts/retry-central-429.sh mvn ", image)
        self.assertLess(image.index("COPY .mvn/ .mvn/"), image.index("RUN bash deploy/scripts/"))
        self.assertLess(image.index("COPY . ."), image.index("RUN bash deploy/scripts/"))

    def test_the_packaging_error_has_a_location_after_the_status_code(self):
        result, calls = self.run_gate(THROTTLED + " @ com.example:pom, line 20")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["verify", "verify -U"], calls)

    def test_success_does_not_retry_even_if_the_message_is_printed(self):
        result, calls = self.run_gate(THROTTLED, first=0)
        self.assertEqual(0, result.returncode)
        self.assertEqual(["verify"], calls)
