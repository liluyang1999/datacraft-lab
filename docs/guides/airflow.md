# datacraft-lab Airflow Orchestration

Airflow is the **orchestrator only** — it schedules and sequences the JVM artifacts (the
`datacraft-cli` jar) and never re-implements business logic. DAGs target **Apache Airflow 3.x** and
are tested against **3.4.1** with its matching provider constraints.

## Layout

The DAGs and their extra Python requirements live in `orchestration/airflow/`; their tests live
under `tests/`. Paths below are relative to the repository root.

| File | Role |
| --- | --- |
| `orchestration/airflow/dags/datacraft_common.py` | Reusable helpers: env-driven config + `cli_task` / `spark_task` builders. Not a DAG; excluded from discovery by `orchestration/airflow/dags/.airflowignore` (Airflow 3 glob syntax). |
| `orchestration/airflow/dags/datacraft_paths.py` | Worker-local SFTP destination checks without importing Airflow; also excluded from DAG discovery by `.airflowignore`. |
| `orchestration/airflow/dags/datacraft_engine_jobs.py` | Smoke test — runs `noop` then `echo` via the plain CLI jar. |
| `orchestration/airflow/dags/datacraft_spark_etl.py` | `csv-to-parquet` then `row-count` via `spark-submit`; parameterised paths. |
| `orchestration/airflow/dags/datacraft_sftp_ingest.py` | SFTP download → `csv-to-parquet` → `row-count`. |
| `orchestration/airflow/requirements.txt` | Extra providers layered on the Airflow image. |
| `orchestration/airflow/security-overrides.txt` | Fixed releases installed over the Airflow constraints (see [below](#security-fixes-over-the-constraints)). |
| `tests/orchestration/test_dags.py` | DAG contract tests: real parsing, template rendering and Bash execution (needs Airflow). |
| `tests/orchestration/test_security_floor.py` | The security floor covers every override and fails below one. |
| `tests/smoke/airflow_runtime_smoke.py` | Real DAG runs with the packaged CLI jar, Spark and a temporary local SFTP server. |

Each DAG declares its task order with `chain(...)` from `airflow.sdk`, for example
`chain(download, convert, count)`, rather than with a bare `a >> b` expression.

## Configuration (environment variables)

`datacraft_common.py` reads these when a DAG is parsed. The Airflow image sets `DATACRAFT_HOME`,
`DATACRAFT_CLI_JAR`, `DATACRAFT_SPARK_SUBMIT` and `DATACRAFT_SPARK_MASTER`; the others use the
defaults below. To override one of the others, add it to `deploy/compose/.env`, which the Compose
and Swarm stacks pass to every Airflow container through `env_file`; both stacks also read
`DATACRAFT_SPARK_MASTER` from that file. The exception is `DATACRAFT_DATA_ROOT`: both stacks set it
to `/opt/datacraft/data`, where the `datacraft-data` volume is mounted, under `environment:`, which
takes precedence over `env_file`. To change it, edit the stack files and move the volume mount with
it. An invalid `DATACRAFT_DATA_ROOT`, or a non-integer or
too-small `DATACRAFT_TASK_RETRIES` or `DATACRAFT_TASK_TIMEOUT_MINUTES`, makes every DAG an import
error that names the variable. The launcher and jar paths are not checked until a task runs.

| Variable | Default | Meaning |
| --- | --- | --- |
| `DATACRAFT_HOME` | `/opt/datacraft` | Base directory inside the Airflow image. |
| `DATACRAFT_CLI_JAR` | `$DATACRAFT_HOME/datacraft-cli.jar` | Path to the built CLI jar. |
| `DATACRAFT_DATA_ROOT` | `$DATACRAFT_HOME/data` | Absolute directory other than `/` that confines the DAGs' data path parameters (see below). It must not start with `//` (Hadoop reads that as a host) or carry surrounding whitespace; other duplicate and trailing slashes are dropped. |
| `DATACRAFT_JAVA_BIN` | `java` | Java launcher for non-Spark jobs. |
| `DATACRAFT_SPARK_SUBMIT` | `spark-submit` | spark-submit launcher for Spark jobs. |
| `DATACRAFT_SPARK_MASTER` | `local[*]` | Spark master. Only local mode is tested; a `spark://…` master also needs the prerequisites below. |
| `DATACRAFT_TASK_RETRIES` | `1` | Default task retry count (integer, 0 or more). |
| `DATACRAFT_TASK_TIMEOUT_MINUTES` | `60` | Positive per-task execution timeout. |

## Data paths

The trigger-conf paths `input`/`output` (`datacraft_spark_etl`) and `local_path`/`output`
(`datacraft_sftp_ingest`) must be absolute paths inside `DATACRAFT_DATA_ROOT`: at least one segment
below the root, no `.` or `..` segments, no NUL, CR or LF characters, no trailing whitespace or
control character (the JVM jobs trim values, so they would read another file), and none of the Hadoop glob
characters `{ } [ ] * ? \`. Anything else is rejected when the run is triggered. Spark would expand
glob characters when it reads a path (`{../..}` becomes `../..`), so refusing them keeps each path
exactly as written; the root must not contain them either. Relative paths could never work here,
because each task runs in its own temporary working directory that is deleted when the task ends.
`remote_path` names one file and is bounded by the SFTP account instead. Spark overwrite deletes its target before
writing, so permission to trigger these DAGs means permission to replace or delete data inside the
root as the Airflow user.

Before an SFTP download connects or creates directories, its worker-side `pre_execute` hook
checks the rendered `local_filepath` again. The data root must exist as a directory; existing
parent links and an existing destination link must resolve strictly beneath its real path.
Missing destination directories are allowed and are created by the SFTP provider only after
the guard and host-key checks succeed. The provider receives the resolved destination, so it
does not follow the original link again. An unsafe or unresolvable path fails the task without
retrying, before it writes a file.

Non-strict resolution alone is insufficient on Python 3.13, where a loop can remain unresolved.
The guard also calls `stat` on the resolved destination and permits only `FileNotFoundError` for
a missing tail. A loop, a regular file used as a parent, a permission error or an I/O error fails
closed; dangling links are accepted only when their resolved target remains beneath the root.

This protects against existing links that escape the root. The data directory and its parents
must remain controlled by trusted local users: a pathname check cannot prevent a hostile process
from replacing directories between validation and the provider opening the destination.

## Running a Spark job on a real cluster

`spark_task` passes the same `--master` to both `spark-submit` and the CLI, so set
`DATACRAFT_SPARK_MASTER` (or pass `master=` to `spark_task` in DAG code) to your cluster URL. The jar
is built with Spark as a **provided** dependency, so `spark-submit` supplies Spark at runtime.

Only local mode is tested. A remote `spark://…` master runs the driver in client mode inside the
Airflow worker and requires:

- data paths that the driver and every executor see at the same location: a shared mount at the
  same `DATACRAFT_DATA_ROOT` path on every host (the path parameters accept only local paths under
  the root; S3A is not configured);
- executors that can reach the driver: set `spark.driver.host`, `spark.driver.port` and
  `spark.blockManager.port` through `extra_conf` or `spark-defaults.conf`, and open those ports;
- Java 25 and Spark 4.2.0 on the executors.

See section 6 of the [deployment guide](deployment.md) (in Chinese).

## SFTP connection

`datacraft_sftp_ingest` needs an Airflow connection `datacraft_sftp` (Admin → Connections, SSH/SFTP
type). The SFTP provider is required: a missing provider is a visible DAG import error. Downloads
create parent directories after the [data-path guard](#data-paths), and a failed download blocks conversion.

A download replaces `local_path` only once it is whole: until then it is called `.<name>.part`, which
Spark does not read, and a failed one leaves the earlier file as it was. When the remote file grows or
is written anew during the download, the task fails and its retry reads the file again. SFTP has no
sign for a finished upload, though, so a sender that stops for longer than the download takes is not
noticed. Let senders upload under another name and rename the file when it is complete.

The download requires an explicit trust choice even when the SSH provider defaults to checking
known hosts. Pin the server key in the connection
extra, for example `{"host_key": "ssh-ed25519 AAAA..."}`, or set `"no_host_key_check": false` and
provide a `known_hosts` file for the Airflow user. Never set `no_host_key_check: true` or
`allow_host_key_change: true`. The download task checks the connection before connecting and fails
without retrying otherwise, or when the provider rejects the settings (for example a malformed or
`ssh-dss` `host_key`), so add the key to existing connections before upgrading.

All DAGs use UTC start dates, one active run per DAG, bounded task execution, and exponential retry
backoff. The default output paths belong to each DAG. When overriding paths, do not have different
DAGs write the same output concurrently. `overwrite` retries replace the dataset; `append` is not
retry-idempotent and is not used by these DAGs.

Runs of `datacraft_sftp_ingest` share one `local_path` unless the trigger names another. To repeat an
older run, clear it from `download` on: clearing only `csv_to_parquet` converts whatever the latest run
downloaded. Give a run whose file must be kept a `local_path` and an `output` of its own.

`cli_task` and `spark_task` render argument values in `env`, then reference each value as one quoted
shell argument. Shell syntax inside a parameter is data. `extra_args` / `extra_conf` accept argument
lists; legacy strings are split with `shlex.split` and are never shell programs. Values ending in
`.sh` or `.bash` are passed literally too; they are never loaded as Jinja template files.

Spark tasks exchange only small result dictionaries through XCom. The CLI writes JSON into a
task-owned temporary file; the wrapper reads it after Spark exits and removes it on success or
failure. This avoids treating Spark shutdown logs as results. `row_count` receives the conversion's
`metrics.rows` as `expectedRows` and fails when the persisted dataset count differs.

A key of the trigger conf that the DAG does not know, such as a misspelt `output`, fails the first
task before anything is read or written; Airflow alone would ignore it and use the default path.

Both data DAGs accept `schema` (Spark DDL, empty means infer), `inferSchema`, `multiLine`, `header`,
`delimiter` and `encoding` (default `UTF-8`; name the file's charset, for example `GBK`) in trigger
configuration. A file that is not valid text in its encoding fails the conversion instead of being
converted with damaged characters. Use explicit STRING/DECIMAL types for identifiers and financial
precision; see the [data processing contracts](../../design/data-contracts.md).

The local CSV/Parquet handoff requires shared storage across task instances. The supplied Swarm
configuration pins workers to `DATACRAFT_DATA_NODE` while using local volumes. Configure and verify
networked storage before removing that placement constraint.

## Security fixes over the constraints

Use the [Airflow 3.4.1 constraints](https://raw.githubusercontent.com/apache/airflow/constraints-3.4.1/constraints-3.13.txt)
and the matching FAB provider 3.12.0. The connections API in older versions can disclose
provider-specific configuration. See [CVE-2026-107474](https://airflow.apache.org/security/cve-2026-107474/)
and [CVE-2026-101030](https://airflow.apache.org/security/cve-2026-101030/).
The security check requires 3.4.1 or later for both the meta-package and core.
The image and CI reassert certifi 2026.11.20 and urllib3 2.8.0 after installing pyspark.
These versions match the constraints. Both remain in the installed-package and OSV checks.

Before an upgrade, rehearse with an isolated metadata backup, the matching encryption key,
DAGs and provider list. Verify FAB permissions, the API and all three DAGs before switching.
See the [3.4 release notes](https://airflow.apache.org/docs/apache-airflow/3.4.1/release_notes.html)
for connection updates, retention and role changes. To recover, restore the pre-upgrade database
and matching runtime together in isolation. Do not start the old runtime on a migrated database.

## Tests (Linux / WSL)

Run these commands from the repository root. Install Airflow with the constraints file for your
environment's own Python minor version; the install script derives it the same way
`deploy/docker/Dockerfile.airflow` does. CI does the same with `cicd/airflow/install-airflow.sh`
on Python 3.13, the Python of the `apache/airflow:slim-3.4.1` base image; inside an activated virtual
environment the script installs the providers, pyspark and the security overrides in one step.

```bash
python -m venv .venv
source .venv/bin/activate
bash cicd/airflow/install-airflow.sh
python -B cicd/airflow/check_security_floor.py
PYTHONDONTWRITEBYTECODE=1 python -B -m unittest discover -s tests/orchestration -v

# Real DAG execution, packaged CLI, Spark, and a temporary local SFTP server:
python -B tests/smoke/airflow_runtime_smoke.py \
  --jar modules/interfaces/datacraft-cli/target/datacraft-cli.jar
```

Build the JAR with `./mvnw verify` first (it writes
`modules/interfaces/datacraft-cli/target/datacraft-cli.jar`) with JDK 25.0.5 or newer, which the
build requires, and run it with a Java 25 runtime. The runtime smoke initializes an isolated metadata database twice, runs all three
DAGs (the ETL three times: twice on the same UTF-8 file, to show a retry does not duplicate rows,
and once on a GBK copy with `encoding=GBK`) with `DATACRAFT_DATA_ROOT` set to its temporary data
directory. It checks the bytes and exact Parquet rows before and after the two SFTP refusals.
Disabled verification must stop before a connection. A different valid key must stop before
password authentication. Neither attempt may leave a download or output. Restoring the original
pin must produce new files with the expected contents. The temporary server and all run state
are isolated from real SFTP accounts.
