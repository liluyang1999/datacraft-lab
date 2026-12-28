"""Checks that a deployed stack answers its own credentials, and only those.

  --airflow URL  the Airflow API server: the admin user gets an access token for its password
                 (HTTP 201) and none for another password (401)
  --api URL      the engine API: /health answers without a token (200); /jobs is refused without
                 the token and with another token (401), and listed with the token (200)
  --monitor      probe the desktop's filtered Airflow lists and authenticated engine snapshot
  --expected-version REVISION  require this exact version from authenticated /status
  --snapshot     emit one validated aggregate from /status on stdout for an explicit import

The credentials are AIRFLOW_ADMIN_USERNAME, AIRFLOW_ADMIN_PASSWORD and DATACRAFT_API_TOKEN. They come
from --env-file (KEY=value lines, as deployment_env.py writes them) or, without it, from the
environment, which is how the check runs inside a container that received the stack's .env.
Nothing this script prints holds a credential.

Usage: python3 -B cicd/images/check_access.py [--env-file FILE] [--airflow URL] [--api URL] [--expected-version REVISION] [--monitor | --snapshot]
Exit status: 0 when every check holds; 1 with one line per check that does not; 2 when nothing was
asked for, the env file cannot be read or a credential the checks need is missing.
"""

import argparse
from datetime import datetime, timezone
import json
import os
import re
import sys
import urllib.error
import urllib.request

TIMEOUT_SECONDS = 30


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """Check the requested endpoint itself; never forward its credentials to a redirect target."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


# The stack is addressed directly: neither a proxy nor a redirect can stand in for its response.
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def credentials(path):
    """The KEY=value pairs of an env file, or the environment without one."""
    if path is None:
        return dict(os.environ)
    with open(path, encoding="utf-8") as source:
        return dict(line.split("=", 1) for line in source.read().splitlines()
                    if "=" in line and not line.lstrip().startswith("#"))


def request_json(url, token=None, body=None, *, read=False):
    """Return status and a bounded object. Never echo the response body, including on failure."""
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=data, headers=headers, method="GET" if data is None else "POST")
    try:
        with OPENER.open(request, timeout=TIMEOUT_SECONDS) as response:
            if not read or response.status not in (200, 201):
                return response.status, {}
            data = json.loads(response.read(4 * 1024 * 1024))
            return response.status, data if isinstance(data, dict) else {}
    except urllib.error.HTTPError as error:
        error.close()
        return error.code, {}
    except (OSError, ValueError) as error:
        # The type only: a message could repeat a URL, which must not hold a credential but may.
        return f"no answer ({type(error).__name__})", {}


def answer(url, token=None, body=None):
    return request_json(url, token, body)[0]


def engine_snapshot(api, values, expected_version=None):
    """Keep only aggregate fields from a single authenticated engine observation."""
    observed = datetime.now(timezone.utc).isoformat()
    status, snapshot = request_json(api + "/status", token=values["DATACRAFT_API_TOKEN"], read=True)
    if expected_version is not None and snapshot.get("version") != expected_version:
        return None, f"engine /status did not report the expected build (HTTP {status})"
    runs, active = snapshot.get("runs"), snapshot.get("activeRuns")
    started = snapshot.get("startedAt")
    counters = ("started", "succeeded", "failed", "active", "rejected")
    if (status != 200 or not isinstance(runs, dict) or not isinstance(active, list)
            or not all(type(runs.get(key)) is int and 0 <= runs[key] < 2**63 for key in counters)
            or not all(type(snapshot.get(key)) is int and 0 <= snapshot[key] < 2**31
                       for key in ("jobs", "maxConcurrentRuns"))
            or snapshot["maxConcurrentRuns"] == 0 or len(active) > snapshot["maxConcurrentRuns"]
            or len(active) != runs["active"] or runs["started"] != len(active) + runs["succeeded"] + runs["failed"]
            or not isinstance(started, str)
            or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z", started)):
        return None, f"engine /status returned an incomplete or inconsistent snapshot (HTTP {status})"
    try:
        datetime.fromisoformat(started.replace("Z", "+00:00"))
    except ValueError:
        return None, "engine /status returned an invalid start time"
    return {
        "observedAt": observed, "startedAt": started, "jobs": snapshot["jobs"],
        "maxConcurrentRuns": snapshot["maxConcurrentRuns"], **{key: runs[key] for key in counters},
    }, None


def status_failures(api, values, expected_version):
    """Compare the identity and counters from the same protected response."""
    failures = []
    if answer(api + "/status") != 401:
        failures.append("engine /status did not reject anonymous access")
    _, failure = engine_snapshot(api, values, expected_version)
    if failure:
        failures.append(failure)
    return failures


def monitor_failures(airflow, values):
    """Use the desktop's exact queries, including the repeated task state filter."""
    failures = []
    status, login = request_json(airflow + "/auth/token", read=True, body={
        "username": values["AIRFLOW_ADMIN_USERNAME"], "password": values["AIRFLOW_ADMIN_PASSWORD"]})
    token = login.get("access_token")
    if status != 201 or not isinstance(token, str) or not token.strip():
        return failures + ["Airflow returned no access token for the monitor"]
    tasks = ("dags/~/dagRuns/~/taskInstances?limit=50&order_by=-start_date"
             "&state=running&state=queued&state=scheduled&state=deferred"
             "&state=up_for_retry&state=up_for_reschedule&state=restarting&state=awaiting_input")
    for query, key in ((tasks, "task_instances"), ("pools?limit=50&order_by=name", "pools"),
                       ("importErrors?limit=50&order_by=-timestamp", "import_errors")):
        status, result = request_json(f"{airflow}/api/v2/{query}", token=token, read=True)
        if status != 200 or not isinstance(result.get(key), list):
            failures.append(f"Airflow {query.split('?')[0]} returned no {key} list (HTTP {status})")
    return failures


def airflow_failures(url, values):
    """What is wrong with the sign-in at url; nothing when only the admin password gets a token."""
    name, password = values["AIRFLOW_ADMIN_USERNAME"], values["AIRFLOW_ADMIN_PASSWORD"]
    failures = []
    for attempt, secret, expected in (("the admin password", password, 201),
                                      ("another password", password + "-wrong", 401)):
        found = answer(f"{url}/auth/token", body={"username": name, "password": secret})
        if found != expected:
            failures.append(f"Airflow at {url}: signing in with {attempt} got {found}, expected {expected}")
    return failures


def api_failures(url, values):
    """What is wrong with the engine API at url; nothing when only its token opens /jobs."""
    token = values["DATACRAFT_API_TOKEN"]
    failures = []
    for request, path, presented, expected in (("/health without a token", "/health", None, 200),
                                               ("/jobs without a token", "/jobs", None, 401),
                                               ("/jobs with another token", "/jobs", token + "0", 401),
                                               ("/jobs with the token", "/jobs", token, 200)):
        found = answer(url + path, token=presented)
        if found != expected:
            failures.append(f"engine API at {url}: {request} got {found}, expected {expected}")
    return failures


def main(argv=None):
    parser = argparse.ArgumentParser(description="Checks that a deployed stack answers its own credentials only.")
    parser.add_argument("--env-file", metavar="FILE", help="read the credentials from FILE, not the environment")
    parser.add_argument("--airflow", metavar="URL", help="base URL of the Airflow API server")
    parser.add_argument("--api", metavar="URL", help="base URL of the engine API")
    parser.add_argument("--expected-version", help="require this engine build on authenticated /status")
    parser.add_argument("--monitor", action="store_true", help="also verify the desktop monitor routes")
    parser.add_argument("--snapshot", action="store_true", help="emit only the engine aggregate JSON on stdout")
    args = parser.parse_args(argv)
    if args.expected_version is not None and (not args.api or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", args.expected_version)):
        parser.error("--expected-version requires --api and MAJOR.MINOR.PATCH")
    if args.snapshot and (not args.api or args.airflow or args.monitor):
        parser.error("--snapshot requires --api alone")
    if args.monitor and not (args.airflow and args.api):
        parser.error("--monitor requires --airflow and --api")
    checks = [(args.airflow, airflow_failures, ("AIRFLOW_ADMIN_USERNAME", "AIRFLOW_ADMIN_PASSWORD")),
              (args.api, api_failures, ("DATACRAFT_API_TOKEN",))]
    checks = [(url.rstrip("/"), check, keys) for url, check, keys in checks if url]
    if not checks:
        parser.error("name at least one of --airflow and --api")
    try:
        values = credentials(args.env_file)
    except (OSError, ValueError) as error:
        print(f"cannot read the env file: {type(error).__name__}", file=sys.stderr)
        return 2
    missing = sorted(key for _, _, keys in checks for key in keys if not values.get(key))
    if missing:
        print(f"no value for {', '.join(missing)}", file=sys.stderr)
        return 2
    if args.snapshot:
        record, failure = engine_snapshot(args.api.rstrip("/"), values, args.expected_version)
        if failure:
            print(failure, file=sys.stderr)
            return 1
        print(json.dumps(record, separators=(",", ":")))
        return 0
    failures = [failure for url, check, _ in checks for failure in check(url, values)]
    if (args.monitor or args.expected_version) and not failures:
        failures.extend(status_failures(args.api.rstrip("/"), values, args.expected_version))
        if args.monitor:
            failures.extend(monitor_failures(args.airflow.rstrip("/"), values))
    for failure in failures:
        print(failure, file=sys.stderr)
    if failures:
        return 1
    if args.airflow:
        print(f"Airflow at {args.airflow.rstrip('/')} gives a token for the admin password only")
    if args.api:
        print(f"the engine API at {args.api.rstrip('/')} lists its jobs for its token only")
    if args.monitor:
        print("Desktop monitor verified: engine counts, live task filters, pools and DAG import errors")
    return 0


if __name__ == "__main__":
    sys.exit(main())
