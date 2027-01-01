#!/usr/bin/env python3
"""Compares the tasks of a Swarm stack with what their services specify, on a swarm manager.

usage: swarm_tasks.py settle STACK
       swarm_tasks.py same

settle waits until every long-running service of the stack runs the tasks of its current
specification and keeps running them; see swarm-check.sh. same reads the container specification of
a service and of a task from two lines of stdin and exits 0 when the task was created from it.

Container specifications hold the values of .env, so they are read from Docker or stdin, never
passed as arguments, and never printed.
"""

import json
import os
import re
import subprocess
import sys
import time

# Completes instead of running; airflow-init.sh waits for it.
ONE_SHOT = "airflow-init"

# The states of a service update in which its tasks may still change or its rollout has stopped.
UNSETTLED = {
    "updating": "update in progress",
    "paused": "update paused",
    "rollback_started": "rollback in progress",
    "rollback_paused": "rollback paused",
}


class Failure(Exception):
    """A sentence for the operator."""


def bare(value):
    """A container specification without what differs between a service and its own tasks.

    The service carries the stop grace period the CLI fills in and empty fields (an empty DNSConfig
    after `docker stack deploy`), which the task's copy leaves out.
    """
    if isinstance(value, dict):
        kept = {key: bare(item) for key, item in value.items() if key != "StopGracePeriod"}
        return {key: item for key, item in kept.items() if item not in (None, {}, [], "", False, 0)}
    if isinstance(value, list):
        return [bare(item) for item in value]
    return value


def docker(*args):
    """The output of a Docker command; its last line of explanation when it fails."""
    command = "docker " + " ".join(args[:2])
    try:
        result = subprocess.run(["docker", *args], capture_output=True, text=True, encoding="utf-8",
                                errors="replace", timeout=60, stdin=subprocess.DEVNULL)
    except subprocess.TimeoutExpired:
        raise Failure(f"{command}: no answer within 60s") from None
    if result.returncode != 0:
        explanation = result.stderr.strip().splitlines() or [f"exit code {result.returncode}"]
        raise Failure(f"{command}: {explanation[-1]}")
    return result.stdout


def look(names):
    """The services with these names and every task Docker still knows of them."""
    services = json.loads(docker("service", "inspect", *names))
    # Not only the tasks that should run: a rejected or failed one says why its service does not.
    ids = docker("service", "ps", "--no-trunc", "--quiet", *names).split()
    return services, json.loads(docker("inspect", "--type", "task", *ids)) if ids else []


def created(task):
    # Fractions of a second have as many digits as they need; without the Z they compare as text.
    return task["CreatedAt"].rstrip("Z")


def describe(service, tasks):
    """The running tasks of a service, and why it does not run what it should ("" when it does)."""
    specified = bare(service["Spec"]["TaskTemplate"]["ContainerSpec"])
    wanted = service["Spec"]["Mode"].get("Replicated", {}).get("Replicas")
    own = sorted((task for task in tasks if task["ServiceID"] == service["ID"]), key=created)
    current = [task for task in own if bare(task["Spec"]["ContainerSpec"]) == specified]
    live = [task for task in own if task["DesiredState"] == "running"]
    running = [task for task in current if task in live and task["Status"]["State"] == "running"]
    reasons = []
    if not wanted:
        reasons.append("scaled to 0 tasks")
    elif not len(running) == len(live) == wanted:
        newest = own[-1] if own else None
        # Between two attempts the newest task only waits; the one before says what is wrong.
        failed = next((task for task in reversed(current) if task["Status"].get("Err")), None)
        if newest is None or newest["Status"]["State"] == "running":
            stale = any(task not in current for task in live)
            reasons.append("still on the previous configuration" if stale else f"{len(running)} of {wanted} tasks")
        elif newest is not failed:
            reasons.append(newest["Status"]["State"])
        if failed:
            reasons.append(f"{failed['Status']['State']}: {failed['Status']['Err']}")
    update = (service.get("UpdateStatus") or {}).get("State")
    # A rollout stops at a task that fails at first, as they do until the database is migrated, and
    # Docker keeps calling it paused after the restarted task runs and nothing is left to do.
    if update in UNSETTLED and (reasons or "paused" not in update):
        reasons.append(UNSETTLED[update])
    return frozenset(task["ID"] for task in running), ", ".join(reasons)


def rolled_back(service):
    return (service.get("UpdateStatus") or {}).get("State") == "rollback_completed"


def settle(examine, timeout, interval, hold, clock=time.monotonic, sleep=time.sleep):
    """Repeats examine() until the same tasks have run for `hold` seconds; returns its services.

    A service without a health check is running from its first moment, also when it exits a second
    later, so one look is no evidence. A look that finds something wrong at or after the timeout
    ends the wait, and so does a service whose tasks never stay the same.
    """
    deadline = clock() + timeout
    seen, since = {}, None
    while True:
        services, tasks, wrong = [], [], {}
        try:
            services, tasks = examine()
        except Failure as failure:
            wrong["docker"] = str(failure)
        described = {service["Spec"]["Name"]: describe(service, tasks) for service in services}
        wrong.update({name: reason for name, (_, reason) in described.items() if reason})
        running = {name: ids for name, (ids, _) in described.items()}
        now = clock()
        if wrong:
            since = None
        else:
            changed = [name for name in running if running[name] != seen.get(name)]
            if since is None or changed:
                since = now
            if now - since >= hold:
                return services
            if now >= deadline + hold:
                wrong = {name: "its tasks keep being replaced" for name in changed or running}
        seen = running
        if wrong and now >= deadline:
            raise Failure("\n".join([f"After {timeout}s these services do not run the tasks of their current "
                                     "specification:", *(f"  {name} ({reason})" for name, reason in wrong.items())]))
        sleep(interval)


def seconds(name, default):
    value = os.environ.get(name) or default
    if not re.fullmatch("[0-9]+", value):
        raise Failure(f"{name} must be whole seconds.")
    return int(value)


def log(text):
    print(f"\033[1;34m[datacraft]\033[0m {text}", flush=True)


def warn(text):
    print(f"\033[1;33m[datacraft]\033[0m {text}", file=sys.stderr, flush=True)


def check(stack):
    timeout = seconds("DATACRAFT_SETTLE_TIMEOUT", "900")
    interval = seconds("DATACRAFT_SETTLE_POLL_SECONDS", "5")
    hold = seconds("DATACRAFT_SETTLE_HOLD_SECONDS", "60")
    names = sorted(name for name in docker("stack", "services", "--format", "{{.Name}}", stack).split()
                   if name != f"{stack}_{ONE_SHOT}")
    if not names:
        raise Failure(f"No services of the stack {stack}. Run this on a swarm manager after: "
                      "bash deploy/scripts/swarm-deploy.sh")
    log(f"Waiting up to {timeout}s for {len(names)} services of {stack}, which then have to run for {hold}s...")
    try:
        services = settle(lambda: look(names), timeout, interval, hold)
    except Failure as failure:
        raise Failure(f"{failure}\nInspect one with: docker service ps --no-trunc SERVICE and docker service logs "
                      "SERVICE. To go back, see section 6 of docs/guides/deployment.md.") from None
    for service in filter(rolled_back, services):
        warn(f"{service['Spec']['Name']} was rolled back: it runs its previous configuration, not the one of .env.")
    log(f"All {len(names)} services run their current tasks.")


def main(args):
    if len(args) == 2 and args[0] == "settle":
        try:
            check(args[1])
        except Failure as failure:
            for line in str(failure).splitlines():
                warn(line)
            return 1
        return 0
    if args == ["same"]:
        service, task = (json.loads(line) for line in sys.stdin.read().splitlines()[:2])
        return int(bare(service) != bare(task))
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
