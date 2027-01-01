"""deploy/scripts/health-check.sh against a docker stub: what it reports, and that it only reads."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
import unittest

DEPLOY = Path(__file__).resolve().parents[2] / "deploy"

# One deployment on this host. STATES overrides the state of single services, "" takes one away. A
# call the stub does not know fails, so the script cannot grow a command these tests have not seen.
DOCKER_STUB = r"""#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
with open(os.environ['CALLS'], 'a') as out: out.write(json.dumps(args) + '\n')
deployment, states = os.environ['DEPLOYMENT'], json.loads(os.environ.get('STATES', '{}'))
if args[0] == os.environ.get('HANGS'):
    # As an engine does that accepts the connection and then never answers.
    import time
    time.sleep(600)
SERVICE = 'label=com.docker.swarm.service.name=datacraft_'
def running(service): return states.get(service, 'running healthy') != ''
if args == ['compose', 'version']:
    pass
elif args == ['info', '--format', '{{.DockerRootDir}}']:
    if os.environ.get('FAULT') == 'daemon': sys.exit('Cannot connect to the Docker daemon')
    print(os.environ['DOCKER_ROOT'])
elif args == ['ps', '--all', '--quiet', '--filter', 'label=com.docker.stack.namespace=datacraft']:
    if deployment == 'swarm': print('some-container')
elif args[:3] == ['ps', '--quiet', '--filter'] and args[3].startswith(SERVICE):
    service = args[3][len(SERVICE):]
    if deployment == 'swarm' and running(service):
        print(service + ('\n' + service if service == 'airflow-worker' else ''))
elif args[:3] == ['compose', 'ps', '--quiet']:
    if deployment == 'compose' and running(args[3]): print(args[3])
elif args[:2] == ['inspect', '--format']:
    print(states.get(args[3], 'running healthy'))
elif args[0] == 'exec' and args[3] == 'postgres' and 'psql' in args[6]:
    if os.environ.get('FAULT') == 'database': sys.exit('the database system is shutting down')
    print(os.environ.get('FINDINGS', ''))
else:
    sys.exit('unexpected docker call: ' + ' '.join(args))
"""


def stack_services(path):
    """The names below `services:` of a stack file, without the one-shot initializer."""
    block = re.search(r"(?ms)^services:\n(.*?)(?=^\S)", path.read_text(encoding="utf-8"))
    assert block is not None, f"{path} has no services"
    return set(re.findall(r"(?m)^  ([a-z-]+):", block.group(1))) - {"airflow-init"}


@unittest.skipUnless(os.name == "posix", "runs the script with a stub on PATH")
class HealthCheckTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        shutil.copytree(DEPLOY / "scripts", self.root / "deploy" / "scripts")
        (self.root / "deploy" / "compose").mkdir()
        (self.root / "deploy" / "compose" / ".env").write_text("# secrets\n")
        stub = self.root / "bin" / "docker"
        stub.parent.mkdir()
        stub.write_text(DOCKER_STUB)
        stub.chmod(0o755)
        self.calls = self.root / "calls.jsonl"
        self.backups = self.root / "backups"
        self.backups.mkdir()
        self.newest = self.backups / "backup-20261231T021500Z.sha256"
        self.newest.write_text("sums")
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("DATACRAFT_")}
        self.env.update(PATH=f"{stub.parent}{os.pathsep}{os.environ['PATH']}", CALLS=str(self.calls),
                        DOCKER_ROOT=str(self.root), DATACRAFT_HEALTH_MIN_FREE_PERCENT="1")

    def check(self, *args, deployment="compose", states=None, **env):
        self.calls.write_text("")
        result = subprocess.run(["bash", str(self.root / "deploy" / "scripts" / "health-check.sh"), *args],
                                env={**self.env, "DEPLOYMENT": deployment, "STATES": json.dumps(states or {}), **env},
                                cwd=self.root, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)
        return result, [json.loads(line) for line in self.calls.read_text().splitlines()]

    def assert_reports(self, result, *expected):
        self.assertEqual(1, result.returncode, result.stderr)
        lines = [line for line in result.stderr.splitlines() if line]
        self.assertEqual(len(expected), len(lines), result.stderr)
        for text, line in zip(expected, lines):
            self.assertIn(text, line)

    def test_a_healthy_deployment_passes_and_every_service_of_its_stack_is_looked_at(self):
        for deployment, stack in (("compose", "compose/docker-compose.yml"), ("swarm", "swarm/docker-stack.yml")):
            with self.subTest(deployment=deployment):
                result, calls = self.check(deployment=deployment)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual("", result.stderr)
                self.assertEqual(stack_services(DEPLOY / stack),
                                 {call[3] for call in calls if call[:1] == ["inspect"]})

    def test_it_changes_nothing(self):
        _, calls = self.check()
        self.assertEqual({"compose", "info", "ps", "inspect", "exec"}, {call[0] for call in calls})
        query = next(call for call in calls if call[0] == "exec")[-1]
        self.assertTrue(query.startswith("SELECT "), query)
        self.assertIsNone(re.search(r"\b(UPDATE|DELETE|INSERT|DROP|ALTER)\b", query))

    def test_a_service_that_is_missing_or_not_healthy_is_named(self):
        result, _ = self.check(states={"airflow-scheduler": "running unhealthy", "datacraft-api": "",
                                       "airflow-triggerer": "restarting -", "postgres": "running -"})
        self.assert_reports(result, "airflow-scheduler: running unhealthy", "airflow-triggerer: restarting",
                            "datacraft-api: no running container")

    def test_every_replica_of_a_service_counts(self):
        result, _ = self.check(deployment="swarm", states={"airflow-worker": "paused -"})
        self.assert_reports(result, "airflow-worker: paused", "airflow-worker: paused")

    def test_little_free_space_is_reported_once_for_a_file_system(self):
        result, _ = self.check(DATACRAFT_HEALTH_MIN_FREE_PERCENT="100")
        self.assert_reports(result, "% free")

    def test_an_old_or_missing_backup_is_reported(self):
        written = time.time() - 27 * 3600
        os.utime(self.newest, (written, written))
        self.assert_reports(self.check()[0], "No complete backup of the last 26 hours")
        self.assertEqual(0, self.check(DATACRAFT_HEALTH_BACKUP_HOURS="48")[0].returncode)
        other = self.root / "elsewhere"
        self.assert_reports(self.check(str(other))[0], f"No complete backup of the last 26 hours in {other}")
        other.mkdir()
        (other / "backup-20270101T021500Z.sha256").write_text("sums")
        self.assertEqual(0, self.check(str(other))[0].returncode)

    def test_what_the_metadata_database_knows_is_passed_on(self):
        findings = "DAG datacraft_spark_etl: its latest run failed\nDAG file broken.py cannot be loaded"
        self.assert_reports(self.check(FINDINGS=findings)[0], *findings.splitlines())
        self.assert_reports(self.check(FAULT="database")[0], "metadata database cannot be read")
        # Without the container there is nothing to ask, and its absence is already the report.
        self.assert_reports(self.check(states={"postgres": ""})[0], "postgres: no running container")

    def test_an_engine_that_does_not_answer_is_a_failure_of_its_own(self):
        result, calls = self.check(FAULT="daemon")
        self.assertEqual(1, result.returncode)
        self.assertIn("Docker does not answer", result.stderr)
        self.assertFalse([call for call in calls if call[0] == "ps"])

    def test_an_engine_that_hangs_is_reported_instead_of_waited_for(self):
        for question, expected in (("info", "Docker does not answer"), ("inspect", "airflow-scheduler: gone"),
                                   ("exec", "The metadata database cannot be read")):
            with self.subTest(question=question):
                started = time.monotonic()
                result, _ = self.check(HANGS=question, DATACRAFT_HEALTH_ANSWER_SECONDS="1")
                self.assertEqual(1, result.returncode, result.stderr)
                self.assertIn(expected, result.stderr)
                self.assertLess(time.monotonic() - started, 40)
        self.assertIn("docker info: no answer within 1 s",
                      self.check(HANGS="info", DATACRAFT_HEALTH_ANSWER_SECONDS="1")[0].stderr)

    def test_the_database_gives_up_as_well(self):
        # Ending the client leaves the query running in the container, one more with every check.
        _, calls = self.check(DATACRAFT_HEALTH_ANSWER_SECONDS="7")
        query = next(call for call in calls if call[0] == "exec")
        self.assertEqual(["--env", "PGOPTIONS=-c statement_timeout=7s"], query[1:3])

    def test_the_cron_line_of_the_guide_sends_what_was_found(self):
        guide = (DEPLOY.parent / "docs" / "guides" / "deployment.md").read_text(encoding="utf-8")
        line = re.search(r"(?m)^\*/15 \* \* \* \* (.*health-check\.sh.*)$", guide)
        assert line is not None, "the guide has no cron line for health-check.sh"
        # cron ends the command at a percent sign.
        self.assertNotIn("%", line[1])
        sent = self.root / "sent"
        curl = self.root / "bin" / "curl"
        curl.write_text(f"""#!/usr/bin/env python3
import sys
source = sys.argv[sys.argv.index('--data-binary') + 1]
text = sys.stdin.read() if source == '@-' else open(source[1:]).read()
open({str(sent)!r}, 'a').write(text)
""")
        curl.chmod(0o755)
        command = line[1].replace("/srv/datacraft-lab", str(self.root))
        self.assertNotEqual(command, line[1])
        env = {**self.env, "DEPLOYMENT": "compose"}

        def run():
            subprocess.run(["sh", "-c", command], env=env, cwd="/", stdin=subprocess.DEVNULL, check=True, timeout=60)

        run()
        self.assertFalse(sent.exists(), "a healthy deployment sends nothing")
        # Before the first backup there is no directory either, and that is what has to be told.
        shutil.rmtree(self.backups)
        run()
        self.assertIn("No complete backup", sent.read_text())

    def test_wrong_settings_are_refused(self):
        for args, env in ((("one", "two"), {}), ((), {"DATACRAFT_HEALTH_MIN_FREE_PERCENT": "0"}),
                          ((), {"DATACRAFT_HEALTH_MIN_FREE_PERCENT": "101"}), ((), {"DATACRAFT_HEALTH_BACKUP_HOURS": "1d"}),
                          ((), {"DATACRAFT_HEALTH_FAILED_HOURS": "-1"}), ((), {"DATACRAFT_HEALTH_ANSWER_SECONDS": "0"})):
            with self.subTest(args=args, env=env):
                result, calls = self.check(*args, **env)
                self.assertEqual(1, result.returncode)
                self.assertRegex(result.stderr, "usage:|whole number")
                self.assertEqual([], calls)


if __name__ == "__main__":
    unittest.main()
