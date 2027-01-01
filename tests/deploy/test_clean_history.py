"""deploy/scripts/clean-history.sh against a docker stub: what it deletes, and what stops it."""

from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

DEPLOY = Path(__file__).resolve().parents[2] / "deploy"

# A call the stub does not know fails, so the script cannot grow a command these tests have not seen.
DOCKER_STUB = r"""#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
with open(os.environ['CALLS'], 'a') as out: out.write(json.dumps(args) + '\n')
deployment = os.environ['DEPLOYMENT']
status = 0
if args == ['compose', 'version']:
    pass
elif args == ['ps', '--quiet', '--filter', 'label=com.docker.swarm.service.name=datacraft_airflow-scheduler']:
    if deployment == 'swarm': print('swarm-scheduler')
    if deployment == 'two': print('first\nsecond')
elif args == ['compose', 'ps', '--quiet', 'airflow-scheduler']:
    if deployment == 'compose': print('compose-scheduler')
elif args[:1] == ['exec'] and args[2:4] == ['airflow', 'db']:
    status = int(os.environ.get('FAULT') == 'database')
elif args[:1] == ['exec'] and args[2] == 'find':
    pass
else:
    sys.exit('unexpected docker call: ' + ' '.join(args))
sys.exit(status)
"""


@unittest.skipUnless(os.name == "posix", "runs the script with a stub on PATH")
class CleanHistoryTests(unittest.TestCase):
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
        self.env = {**os.environ, "PATH": f"{stub.parent}{os.pathsep}{os.environ['PATH']}", "CALLS": str(self.calls)}

    def clean(self, *args, deployment="compose", **env):
        self.calls.write_text("")
        result = subprocess.run(["bash", str(self.root / "deploy" / "scripts" / "clean-history.sh"), *args],
                                env={**self.env, "DEPLOYMENT": deployment, **env}, cwd=self.root,
                                stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()]
        return result, [call[1:] for call in calls if call[0] == "exec"]

    def test_it_deletes_the_records_and_the_logs_before_the_kept_days(self):
        for deployment in ("compose", "swarm"):
            with self.subTest(deployment=deployment):
                result, done = self.clean("90", deployment=deployment)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual({f"{deployment}-scheduler"}, {call[0] for call in done})
                database, files, directories = (call[1:] for call in done)
                before = datetime.fromisoformat(database[database.index("--clean-before-timestamp") + 1])
                self.assertLess(abs(datetime.now(timezone.utc) - timedelta(days=90) - before), timedelta(minutes=5))
                for option in ("--yes", "--skip-archive", "--error-on-cleanup-failure"):
                    self.assertIn(option, database)
                for call in (files, directories):
                    self.assertEqual(["find", "/opt/airflow/logs"], call[:2])
                    self.assertEqual(["-mtime", "+90", "-delete"], call[-3:])

    def test_without_a_plain_number_of_days_nothing_is_deleted(self):
        for args in ((), ("",), ("0",), ("-5",), ("1.5",), ("all",), ("90", "30")):
            with self.subTest(args=args):
                result, done = self.clean(*args)
                self.assertEqual(1, result.returncode)
                self.assertIn("usage: clean-history.sh DAYS", result.stderr)
                self.assertEqual([], done)

    def test_it_needs_one_running_scheduler(self):
        for deployment, message in (("none", "No running airflow-scheduler"), ("two", "Two airflow-scheduler")):
            with self.subTest(deployment=deployment):
                result, done = self.clean("90", deployment=deployment)
                self.assertEqual(1, result.returncode)
                self.assertIn(message, result.stderr)
                self.assertEqual([], done)

    def test_logs_stay_when_the_database_could_not_be_cleaned(self):
        result, done = self.clean("90", FAULT="database")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(done))
        self.assertNotIn("is deleted", result.stdout)


if __name__ == "__main__":
    unittest.main()
