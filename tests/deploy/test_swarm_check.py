"""deploy/scripts/swarm-check.sh and the comparison behind it, with Docker's answers played back."""

import copy
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from typing import Any
import unittest

SCRIPTS = Path(__file__).resolve().parents[2] / "deploy" / "scripts"


def load_module():
    spec = importlib.util.spec_from_file_location("swarm_tasks", SCRIPTS / "swarm_tasks.py")
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


swarm_tasks = load_module()

WORKER, REDIS = "datacraft_airflow-worker", "datacraft_redis"
SPEC = {"Image": "reg/airflow:2@sha256:b", "Env": ["SECRET=never-shown"], "Healthcheck": {}, "DNSConfig": {}}


def task(number, state="running", desired="running", error="", **spec) -> dict[str, Any]:
    """A task as `docker inspect --type task` reports it; a later number is a newer task."""
    container = {**{key: value for key, value in SPEC.items() if value}, **spec}
    return {"ID": f"task-{number}", "CreatedAt": f"2026-12-31T08:00:{number:02}.5Z", "DesiredState": desired,
            "Spec": {"ContainerSpec": container}, "Status": {"State": state, **({"Err": error} if error else {})}}


def service(*tasks, name=WORKER, replicas=1, update="") -> dict[str, Any]:
    """A service as `docker service inspect` reports it, with its tasks under a key of these tests."""
    return {"ID": f"id-{name}", "UpdateStatus": {"State": update} if update else {},
            "Spec": {"Name": name, "Mode": {"Replicated": {"Replicas": replicas}},
                     "TaskTemplate": {"ContainerSpec": {**SPEC, "StopGracePeriod": 10}}},
            "tasks": [{**item, "ID": f"{name}-{item['ID']}", "ServiceID": f"id-{name}"} for item in tasks]}


STEADY = [service(task(1)), service(task(1), name=REDIS)]


def answer(services):
    return services, [item for each in services for item in each["tasks"]]


class DescribeTests(unittest.TestCase):
    def reason(self, *tasks, **options):
        one = service(*tasks, **options)
        return swarm_tasks.describe(one, one["tasks"])[1]

    def test_a_service_with_all_its_current_tasks_running_has_nothing_to_say(self):
        self.assertEqual("", self.reason(task(1)))
        self.assertEqual("", self.reason(task(1), task(2), replicas=2, update="completed"))
        old = task(1, "shutdown", "shutdown", Image="reg/airflow:1@sha256:a")
        self.assertEqual("", self.reason(old, task(2), update="completed"))

    def test_a_task_that_docker_refused_is_reported_with_the_reason(self):
        refused = task(1, "rejected", "shutdown", "No such image: reg/airflow:2")
        self.assertEqual("rejected: No such image: reg/airflow:2", self.reason(refused))
        # Between two attempts the newest task only waits for its turn.
        self.assertEqual("ready, rejected: No such image: reg/airflow:2", self.reason(refused, task(2, "ready", "ready")))

    def test_a_task_of_another_configuration_does_not_count(self):
        for other in (task(1, Image="reg/airflow:1@sha256:a"), task(1, Env=["SECRET=other"])):
            with self.subTest(spec=other["Spec"]):
                self.assertEqual("still on the previous configuration", self.reason(other))
        # An error of the configuration before says nothing about this one.
        failed = task(1, "failed", "shutdown", "task: non-zero exit (1)", Image="reg/airflow:1@sha256:a")
        self.assertEqual("starting", self.reason(failed, task(2, "starting")))

    def test_every_replica_has_to_run(self):
        self.assertEqual("1 of 2 tasks", self.reason(task(1), replicas=2))
        self.assertEqual("0 of 1 tasks", self.reason())
        self.assertEqual("scaled to 0 tasks", self.reason(replicas=0))

    def test_a_rollout_that_goes_on_or_stopped_is_not_the_end(self):
        self.assertEqual("update in progress", self.reason(task(1), update="updating"))
        self.assertEqual("still on the previous configuration, update paused",
                         self.reason(task(1, Env=["SECRET=other"]), update="paused"))
        self.assertEqual("rollback in progress", self.reason(task(1), update="rollback_started"))

    def test_a_rollout_that_stopped_over_a_task_that_runs_by_now_is_over(self):
        # An Airflow service exits until the migration is done. Docker then pauses the rollout, its
        # restart policy brings the task up all the same, and "paused" stays until the next update.
        for state in ("paused", "rollback_paused"):
            failed = task(1, "failed", "shutdown", "task: non-zero exit (1)")
            self.assertEqual("", self.reason(failed, task(2), update=state))
            self.assertEqual("starting, failed: task: non-zero exit (1), " + swarm_tasks.UNSETTLED[state],
                             self.reason(failed, task(2, "starting"), update=state))

    def test_no_value_of_the_configuration_is_reported(self):
        self.assertNotIn("never-shown", self.reason(task(1, "failed", "shutdown", "task: non-zero exit (1)")))


class SettleTests(unittest.TestCase):
    def settle(self, *answers, timeout=900, hold=60):
        """Plays one answer per look, the last one for ever; returns the seconds that passed."""
        played = [copy.deepcopy(each) for each in answers]
        now = [0]

        def examine():
            current = played.pop(0) if len(played) > 1 else played[0]
            if isinstance(current, Exception):
                raise current
            return answer(current)

        def sleep(seconds):
            now[0] += seconds

        swarm_tasks.settle(examine, timeout, 5, hold, clock=lambda: now[0], sleep=sleep)
        return now[0]

    def failure(self, *answers, **options):
        with self.assertRaises(swarm_tasks.Failure) as raised:
            self.settle(*answers, **options)
        return str(raised.exception)

    def test_the_same_tasks_have_to_run_for_a_while(self):
        self.assertEqual(60, self.settle(STEADY))

    def test_it_waits_for_what_is_still_starting(self):
        starting = [service(task(1, "starting")), STEADY[1]]
        self.assertEqual(10 + 60, self.settle(starting, starting, STEADY))

    def test_a_new_task_starts_the_wait_again(self):
        again = [service(task(1, "failed", "shutdown", "task: non-zero exit (1)"), task(2)), STEADY[1]]
        self.assertEqual(15 + 60, self.settle(STEADY, STEADY, STEADY, again))

    def test_a_docker_call_that_fails_once_is_asked_again(self):
        self.assertEqual(5 + 60, self.settle(swarm_tasks.Failure("docker service ps: timeout"), STEADY))
        self.assertIn("docker (docker service ps: timeout)",
                      self.failure(swarm_tasks.Failure("docker service ps: timeout"), timeout=10))

    def test_the_timeout_names_only_what_is_wrong(self):
        broken = [service(task(1, "rejected", "shutdown", "No such image: x")), STEADY[1]]
        message = self.failure(broken, timeout=20)
        self.assertIn("After 20s", message)
        self.assertIn(f"{WORKER} (rejected: No such image: x)", message)
        self.assertNotIn(REDIS, message)

    def test_a_service_that_starts_and_exits_again_and_again_ends_the_wait(self):
        # Without a health check each new task is running for a moment, so no single look is evidence.
        restarts = [[service(task(number)), STEADY[1]] for number in range(1, 60)]
        message = self.failure(*restarts, timeout=30)
        self.assertIn(f"{WORKER} (its tasks keep being replaced)", message)
        self.assertNotIn(REDIS, message)


# STATE holds the services of these tests, the tasks included. The stub answers the three questions
# the script asks, and nothing else.
DOCKER_STUB = r"""#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
with open(os.environ['CALLS'], 'a') as out: out.write(json.dumps(args) + '\n')
services = {each['Spec']['Name']: each for each in json.loads(os.environ['STATE'])}
if args == ['compose', 'version']:
    pass
elif args == ['stack', 'services', '--format', '{{.Name}}', 'datacraft']:
    print('\n'.join(services))
elif args[:2] == ['service', 'inspect']:
    print(json.dumps([services[name] for name in args[2:]]))
elif args[:4] == ['service', 'ps', '--no-trunc', '--quiet']:
    print('\n'.join(task['ID'] for name in args[4:] for task in services[name]['tasks']))
elif args[:3] == ['inspect', '--type', 'task']:
    print(json.dumps([task for each in services.values() for task in each['tasks'] if task['ID'] in args[3:]]))
else:
    sys.exit('unexpected docker call: ' + ' '.join(args))
"""


@unittest.skipUnless(os.name == "posix", "runs the script with a stub on PATH")
class ScriptTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        shutil.copytree(SCRIPTS, root / "deploy" / "scripts")
        self.script = root / "deploy" / "scripts" / "swarm-check.sh"
        stub = root / "bin" / "docker"
        stub.parent.mkdir()
        stub.write_text(DOCKER_STUB)
        stub.chmod(0o755)
        self.calls = root / "calls.jsonl"
        self.env = {**os.environ, "PATH": f"{stub.parent}{os.pathsep}{os.environ['PATH']}", "CALLS": str(self.calls),
                    "DATACRAFT_SETTLE_POLL_SECONDS": "0", "DATACRAFT_SETTLE_HOLD_SECONDS": "0"}

    def check(self, *services, **env):
        return subprocess.run(["bash", str(self.script)], env={**self.env, "STATE": json.dumps(services), **env},
                              stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)

    def test_a_running_stack_passes_and_the_one_shot_service_is_left_out(self):
        init = service(task(1, "complete", "shutdown"), name="datacraft_airflow-init")
        result = self.check(init, *STEADY)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("All 2 services", result.stdout)
        self.assertEqual("", result.stderr)
        self.assertNotIn("datacraft_airflow-init", self.calls.read_text())

    def test_a_service_that_does_not_run_fails_the_check(self):
        broken = service(task(1, "rejected", "shutdown", "No such image: x"))
        result = self.check(broken, STEADY[1], DATACRAFT_SETTLE_TIMEOUT="0")
        self.assertEqual(1, result.returncode, result.stdout)
        self.assertIn(f"{WORKER} (rejected: No such image: x)", result.stderr)
        self.assertIn("docker service logs", result.stderr)
        self.assertNotIn("Traceback", result.stderr)
        self.assertNotIn("never-shown", result.stdout + result.stderr)

    def test_a_service_that_was_rolled_back_by_hand_is_pointed_out(self):
        result = self.check(service(task(1), update="rollback_completed"), STEADY[1])
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(f"{WORKER} was rolled back", result.stderr)

    def test_it_needs_a_deployed_stack_and_whole_seconds(self):
        result = self.check()
        self.assertEqual(1, result.returncode)
        self.assertIn("swarm-deploy.sh", result.stderr)
        result = self.check(*STEADY, DATACRAFT_SETTLE_HOLD_SECONDS="1m")
        self.assertEqual(1, result.returncode)
        self.assertIn("DATACRAFT_SETTLE_HOLD_SECONDS must be whole seconds.", result.stderr)


if __name__ == "__main__":
    unittest.main()
