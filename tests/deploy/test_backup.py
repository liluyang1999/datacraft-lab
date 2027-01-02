"""deploy/scripts/backup.sh against a docker stub: only complete backups keep a final name."""

import gzip
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

DEPLOY = Path(__file__).resolve().parents[2] / "deploy"

# One engine: PostgreSQL runs where DEPLOYMENT says, and FAULT breaks one step. A call the stub does
# not know fails, so the script cannot grow a command these tests have not seen.
DOCKER_STUB = r"""#!/usr/bin/env python3
import gzip, json, os, sys
args = sys.argv[1:]
with open(os.environ['CALLS'], 'a') as out: out.write(json.dumps(args) + '\n')
deployment, fault = os.environ['DEPLOYMENT'], os.environ.get('FAULT', '')
status = 0
if args == ['compose', 'version']:
    pass
elif args[:2] == ['ps', '--quiet']:
    if deployment == 'swarm': print('swarm-postgres' + ('\nsecond' if fault == 'two' else ''))
elif args == ['compose', 'ps', '--quiet', 'postgres']:
    if deployment == 'compose': print('compose-postgres')
elif args[:2] == ['inspect', '--format']:
    print(deployment.replace('swarm', '') if 'Labels' in args[2] else 'sha256:postgres-image')
elif args[:2] == ['volume', 'inspect']:
    expected = {'swarm': 'datacraft', 'compose': 'compose'}[deployment] + '_datacraft-data'
    status = int(args[2] != expected or fault == 'volume')
elif args[:1] == ['exec'] and 'pg_database_size' in args[-1]:
    print('40')
elif args[:1] == ['exec'] and 'psql' in args[-1]:
    print('2' if fault == 'busy' else '0')
elif args[:1] == ['exec'] and 'pg_dump' in args[-1]:
    sys.stdout.write('PGDMP')
    if fault != 'dump': sys.stdout.write(' complete')
    status = int(fault == 'dump')
elif args[:2] == ['exec', '--interactive'] and args[3:] == ['pg_restore', '--file=/dev/null']:
    status = int(sys.stdin.read() != 'PGDMP complete' or fault == 'unreadable')
elif args[:2] == ['run', '--rm'] and 'du' in args:
    print(('999999999999' if fault == 'large' else '60') + '\t/data')
    status = int(fault == 'size')
elif args[:2] == ['run', '--rm']:
    archive = gzip.compress(b'files of the data volume')
    sys.stdout.buffer.write(archive[:-4] if fault == 'cut' else archive)
    status = int(fault == 'tar')
else:
    sys.exit('unexpected docker call: ' + ' '.join(args))
sys.exit(status)
"""


@unittest.skipUnless(os.name == "posix", "runs the script with a stub on PATH")
class BackupTests(unittest.TestCase):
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
        self.env = {**os.environ, "PATH": f"{stub.parent}{os.pathsep}{os.environ['PATH']}", "CALLS": str(self.calls)}
        self.env.pop("DATACRAFT_BACKUP_KEEP_DAYS", None)
        # Whatever is free where the tests run is enough, unless a test says otherwise.
        self.env["DATACRAFT_BACKUP_RESERVE_MB"] = "0"

    def backup(self, *args, deployment="compose", **env):
        return subprocess.run(["bash", str(self.root / "deploy" / "scripts" / "backup.sh"), *args],
                              env={**self.env, "DEPLOYMENT": deployment, **env}, cwd=self.root,
                              stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)

    def kept(self, directory=None):
        return sorted(path.name for path in (directory or self.backups).iterdir())

    def test_a_backup_holds_the_database_the_files_and_their_checksums(self):
        for deployment in ("compose", "swarm"):
            with self.subTest(deployment=deployment):
                target = self.root / deployment
                result = self.backup(str(target), deployment=deployment)
                self.assertEqual(0, result.returncode, result.stderr)
                sums, data, metadata = (target / name for name in self.kept(target))
                self.assertEqual("PGDMP complete", metadata.read_text())
                self.assertEqual(b"files of the data volume", gzip.decompress(data.read_bytes()))
                listed = {(line.split()[1], line.split()[0]) for line in sums.read_text().splitlines()}
                self.assertEqual({(path.name, hashlib.sha256(path.read_bytes()).hexdigest()) for path in (metadata, data)},
                                 listed)
                self.assertEqual({0o600}, {path.stat().st_mode & 0o777 for path in (metadata, data, sums)})
        run = next(call for call in map(json.loads, self.calls.read_text().splitlines())
                   if call[:1] == ["run"] and "tar" in call)
        self.assertIn("compose_datacraft-data:/data:ro", run)

    def test_a_step_that_fails_leaves_nothing_that_looks_like_a_backup(self):
        for fault in ("dump", "unreadable", "tar", "cut"):
            with self.subTest(fault=fault):
                result = self.backup(FAULT=fault, DATACRAFT_BACKUP_KEEP_DAYS="1")
                self.assertNotEqual(0, result.returncode)
                self.assertNotIn("Backup complete", result.stdout)
                self.assertEqual([], self.kept())

    def test_a_backup_that_may_fill_the_disk_is_not_begun(self):
        # Under /var/lib/docker, often the same disk, PostgreSQL stops once it cannot write its log.
        for options in ({"FAULT": "large"}, {"DATACRAFT_BACKUP_RESERVE_MB": "999999999"}):
            with self.subTest(options=options):
                self.calls.write_text("")
                result = self.backup(**options)
                self.assertEqual(1, result.returncode)
                self.assertRegex(result.stderr, r"Not enough space in \S+/backups: [0-9]+ MB free")
                self.assertEqual([], self.kept())
                self.assertNotIn("pg_dump", self.calls.read_text())

    def test_a_size_that_cannot_be_read_stops_the_backup(self):
        result = self.backup(FAULT="size")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual([], self.kept())
        self.assertNotIn("pg_dump", self.calls.read_text())

    def test_it_needs_one_running_database_and_its_data_volume(self):
        for options, message in (({"deployment": "none"}, "No running postgres container"),
                                 ({"deployment": "swarm", "FAULT": "two"}, "Two postgres containers"),
                                 ({"FAULT": "volume"}, "No data volume compose_datacraft-data")):
            with self.subTest(message=message):
                result = self.backup(**options)
                self.assertEqual(1, result.returncode)
                self.assertIn(message, result.stderr)
                self.assertFalse(self.backups.exists())

    def test_runs_in_progress_are_pointed_out(self):
        self.assertIn("DAG runs in progress: 2.", self.backup(FAULT="busy").stderr)

    def test_only_a_successful_backup_removes_the_ones_beyond_the_kept_days(self):
        self.backups.mkdir()
        old = time.time() - 20 * 86400
        for name in ("metadata-20261201T021500Z.dump", "data-20261201T021500Z.tar.gz", "backup-20261201T021500Z.sha256",
                     "airflow-20261201T021500Z.dump", "notes.txt"):
            (self.backups / name).write_text("old")
            os.utime(self.backups / name, (old, old))
        self.assertNotEqual(0, self.backup(FAULT="dump", DATACRAFT_BACKUP_KEEP_DAYS="14").returncode)
        self.assertEqual(5, len(self.kept()))
        self.assertEqual(0, self.backup().returncode)
        self.assertEqual(8, len(self.kept()), "without the setting everything stays")
        time.sleep(1.1)  # names have a resolution of one second
        self.assertEqual(0, self.backup(DATACRAFT_BACKUP_KEEP_DAYS="14").returncode)
        kept = self.kept()
        self.assertIn("airflow-20261201T021500Z.dump", kept, "only its own files")
        self.assertIn("notes.txt", kept)
        self.assertNotIn("metadata-20261201T021500Z.dump", kept)
        self.assertEqual(2 + 2 * 3, len(kept))

    def test_what_a_killed_backup_left_goes_with_the_next_one(self):
        # SIGKILL or a power cut runs no trap. The one of today may belong to a backup in progress.
        for name, age in ((".partial-Ab12Cd", 2), (".partial-Ef34Gh", 0), (".partial-of-mine", 2)):
            (self.backups / name).mkdir(parents=True)
            (self.backups / name / "data.tar.gz").write_text("half")
            when = time.time() - age * 86400
            os.utime(self.backups / name, (when, when))
        result = self.backup()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([".partial-Ef34Gh", ".partial-of-mine"], [name for name in self.kept() if name.startswith(".")])

    def test_wrong_arguments_change_nothing(self):
        for args, env in ((("one", "two"), {}), ((), {"DATACRAFT_BACKUP_KEEP_DAYS": "0"}),
                          ((), {"DATACRAFT_BACKUP_RESERVE_MB": "2G"})):
            result = self.backup(*args, **env)
            self.assertEqual(1, result.returncode)
            self.assertFalse(self.backups.exists())


if __name__ == "__main__":
    unittest.main()
