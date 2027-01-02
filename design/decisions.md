# Architecture decisions

This log records the decisions that shape datacraft-lab. Each entry gives its status, the context
that forced a choice, the decision and its consequences. Entries are numbered by topic, not by
date. When a decision changes, add a new entry and mark the old one as superseded instead of
rewriting it.

## 1. One DataJob contract behind the CLI, HTTP and Airflow

**Status:** Accepted.

**Context.** Three kinds of caller (a shell, an HTTP client and Airflow) run three kinds of job
(built-in, plain-JVM and Spark). An entry point per caller and job kind would duplicate parameter
handling, failure handling and result formats, and the copies would drift apart.

**Decision.** Every runnable unit implements `engine.DataJob`. `Runner.registry()` builds one
catalog of the built-in, Spark and plain-JVM jobs. The CLI handles only `list-jobs` and
`serve-api` itself and dispatches every other command name as a job; `serve-api` hands the same
catalog to the HTTP server; Airflow tasks run the same jar (`cli_task` with `java -jar`,
`spark_task` with `spark-submit`) and read the result from `--result-file`. `JobExecutionEngine` is
the single failure boundary.

**Consequences.**

- One result shape (`jobName`, `status`, `message`, `metrics`) serves the CLI's JSON, the HTTP body
  and Airflow's XCom. A failure is a FAILED result with exit code 1 or HTTP 500, not a stack trace.
- Parameter validation belongs to the jobs, so every caller gets the same messages.
- Job names are URL path segments and CLI commands: no `/`, and never `list-jobs` or `serve-api`.
- HTTP runs are synchronous: a long Spark job holds its request, and a run still going 8 s after
  shutdown starts is cut off. The number of runs in progress is bounded (decision 11).
- `Lifecycle` travels with every request, but no job reads it yet.

See [The unified job model](architecture.md#the-unified-job-model) and
[data-contracts.md](data-contracts.md).

## 2. Spark is a provided dependency, run through spark-submit

**Status:** Accepted.

**Context.** Spark and its Hadoop client are large, and `spark-submit` or a cluster supplies them
at runtime anyway. Most of the platform (the API, the built-in and the plain-JVM jobs) needs no
Spark.

**Decision.** `spark-sql` and `spark-hive` use `${spark.scope}`, which is `provided`. The
`bundled-spark` profile switches it to `compile` for a self-contained jar meant only for laptop
experiments. Spark jobs run through `spark-submit`: Airflow's `spark_task` gives `spark-submit`
and the CLI the same `--master`, and the Airflow image ships pyspark 4.2.0 for it. Under plain
`java -jar` a Spark job returns FAILED with "Spark runtime is not on the classpath (missing
<class>); launch Spark jobs with spark-submit".

**Consequences.**

- The shaded jar stays at about 9 MB. The `datacraft/jvm` image that serves the API has no Spark,
  so a Spark job sent to it answers HTTP 500 with that hint (`cicd/images/smoke-images.sh`
  checks this).
- Under `spark-submit`, classes that Spark provides load from Spark's own jars first by default
  (`spark.driver.userClassPathFirst=false`), so a Spark run uses Spark's Jackson (2.21.2 in Spark
  4.2.0) rather than the one bundled in the jar.
- Test JVMs that embed Spark need the module options `spark-submit` normally adds
  (`spark.test.jvm.args`). CI fails when `SparkPipelineSpec`, which boots a real SparkSession, is
  canceled, and its `dags` job runs the packaged jar through pyspark 4.2.0's `spark-submit`.
- Only local mode is tested; a `spark://` cluster also needs shared data paths and reachable
  driver ports (see the [Airflow guide](../docs/guides/airflow.md)).

## 3. Plain-JVM small-file jobs in datacraft-jobs, confined by DATACRAFT_DATA_ROOT

**Status:** Accepted (added in the 2026-09-25 round). The API it mentions has required a bearer
token since decision 11 (2026-10-09); the confinement stays, because a token holder is still not
meant to read every file the process can.

**Context.** Profiling or checksumming a small file does not justify a Spark session, and the API
image has no Spark at all. The API is unauthenticated, so a file job reachable over HTTP could read
any path the process can read.

**Decision.** The module `datacraft-jobs` (it may depend on `common`, `engine` and `io`; Spark is
banned) holds `csv-profile` and `file-checksum`, registered through `JvmJobs`. When
`DATACRAFT_DATA_ROOT` is set (trimmed; unset or blank means unconfined), the input must lie
strictly inside it and is read only through a `LocalStorageService` rooted at the root's real
path, which refuses a symbolic link below the root and a junction below it whose target lies
outside; the root is never created. `csv-profile` loads a file only up to `maxBytes` (default
64 MiB) and within a quarter of the maximum heap, and otherwise points to the Spark `row-count`
job.

**2026-11-05 extension.** `csv-quality` is registered through the same module and entry points.
It shares bounded UTF-8 snapshot loading, shape validation and a JVM-wide memory lock with
`csv-profile`; exact duplicate-row indexing has an additional memory allowance within the
existing heap budget. Quality gates return aggregate metrics on failure without exposing cell
contents or writing to the source. The original confinement decision and existing Airflow DAGs
are unchanged; see the [quality contract](data-contracts.md#plain-jvm-small-file-jobs).

**Consequences.**

- Both jobs run under plain `java -jar`, in the `datacraft/jvm` image and through the API.
- The image sets `DATACRAFT_DATA_ROOT=/opt/datacraft/data`, both stacks mount the data volume there
  read-only for the API, and `serve-api` refuses a non-loopback host without a root (decision 5).
- Confinement is an application guard, not an OS sandbox: hard links, Windows device names and
  concurrent hostile changes are not detected, so the root still needs file-system permissions.
- `row-count`, `spark-version`, `echo` and `noop` are not confined.

## 4. JDK 25 baseline with Spark 4.2.0 and Scala 2.13.18 pinned, Jackson kept on 2.x

**Status:** Accepted.

**Context.** Java 25 is the current LTS release. Spark 4.1 supports only Java 17 and 21; Spark
4.2.0 supports 17, 21 and 25, and its build uses Scala 2.13.18 and Jackson 2.21.2 (the
`scala.version` and `fasterxml.jackson.version` properties of the Spark 4.2.0 parent POM).
Jackson 3 exists as a new major line with new packages, while Spark stays on Jackson 2.

**Decision.** Build and run on JDK 25: `java.version` 25 drives javac's `release` and scalac's
`-release`, the Enforcer requires `[25.0.5,)` (the October 2026 security fixes; Spark 4.2.0
deprecates Java 25 releases older than 25.0.3), and every image runs one Temurin 25 release, pinned
by version and SHA-256 in `deploy/docker/Dockerfile.temurin`. Pin
`spark.version` 4.2.0 and `scala.version` 2.13.18 together. Stay on Jackson 2 (`jackson.version`
2.22.4 through the BOM), and fail the build if a `jackson-core` older than 2.22.3 or a
`jackson-databind` older than 2.22.4, the releases that fix the published advisories, enters it.

**Consequences.**

- Builders and runtimes need JDK 25: the builder image starts from `maven:3.10.0-eclipse-temurin-25`,
  the optional Spark image is the `java25` variant, and every image has its Java replaced by the
  pinned Temurin release. `cicd/images/smoke-images.sh` requires the builder and the three runtime
  images to run exactly that release, at least the floor.
- The images do not take Java from the official images. Those images lag a security release:
  Temurin 25.0.5+8 came out on 2026-10-22, and on 2026-10-27 `eclipse-temurin:25-jre` and the Maven
  image still shipped 25.0.4.1+1, waiting for other architectures. A pinned release with its four
  checksums (JRE and JDK, amd64 and arm64) does not wait, and BuildKit refuses an archive whose
  SHA-256 differs. The cost is a pin to bump: `cicd/security/check_temurin.py` fails the weekly
  advisory run while Adoptium has a newer Temurin 25 release.
- A JDK older than 25.0.5 fails the build instead of warning. The floor rises with each security
  update once the workstation and CI's `setup-java` resolve to it and the Temurin pin carries it; a
  test keeps the Enforcer's floor and the image floor of `smoke-images.sh` equal and at most the pin.
- Scala and Spark move together: a Spark upgrade that changes its Scala version changes
  `scala.version` with it.
- Moving the API's JSON writer to Jackson 3 would not remove Jackson 2, which Spark needs and
  which `spark-submit` loads first anyway (decision 2); it would only add a second JSON library.
  Jackson 3 waits until Spark moves.
- The Jackson 2 line still receives fixes: 2.22.3 (`jackson-core`) and 2.22.4 (`jackson-databind`,
  CVE-2026-110879) are the fixed releases the Enforcer requires.

## 5. The unauthenticated API stays safe through binding, Origin check and data confinement

**Status:** Superseded in part by decision 11 (2026-10-09): the API now requires a bearer token
wherever it listens off loopback, and by decision 14: the overlay network is encrypted between
nodes. The binding, `Origin` and confinement rules below still apply.

**Context.** The HTTP API has no authentication, and its file jobs read paths given as
parameters. Binding to loopback keeps other hosts out, but not a browser on the same machine: a
page can POST to `127.0.0.1`, including through DNS rebinding.

**Decision.**

- `serve-api` binds `127.0.0.1` by default and refuses (exit 2) a non-loopback `--host` unless
  `DATACRAFT_DATA_ROOT` is set.
- A run request that carries any `Origin` header gets 403 `cross_origin_forbidden`. Browsers send
  `Origin` with a POST; curl, `java.net.http`, Airflow and the healthchecks do not.
- The `datacraft/jvm` image runs as uid 10001 with a root-owned jar and sets
  `DATACRAFT_DATA_ROOT`; both stacks mount the data volume read-only for the API.
- Compose publishes the API on `127.0.0.1` only. `deployment_env.py check`, which `compose-up.sh`
  and `swarm-deploy.sh` run on the effective Compose configuration, rejects any other host address
  and any API volume that is not read-only. The Swarm stack publishes no API port.

**Consequences.**

- Browsers cannot trigger runs; command-line clients and Airflow are unaffected.
- Anything that reaches the port, such as a local process or an SSH tunnel, can still run jobs and
  read, but not change, files under the data root. Put an authenticated gateway in front before
  exposing the API beyond the host.
- In Swarm the API sits on the overlay network `datacraft-net`, which is attachable and
  unencrypted, so only trusted nodes may join the swarm.

## 6. Single-host Docker Compose first; the Swarm template stays pinned to one data node

**Status:** Accepted. Superseded in part by decision 14 (2026-10-09): CI now deploys the Swarm
template on a swarm of one node, so it is no longer only validated. The rest still applies.

**Context.** The workload is personal and small, and cost matters (decision 7). Airflow tasks hand
CSV and Parquet data to each other through a local volume, so tasks on different hosts would not
see each other's files without shared storage. Swarm stacks can neither build images nor read
`.env`.

**Decision.** The supported deployment is one host with Docker Compose: PostgreSQL 18, Airflow
3.4.1 with LocalExecutor (API server, scheduler, DAG processor, triggerer and a one-shot
initializer) and `datacraft-api`, with conservative defaults (Airflow parallelism 1, one DAG
parsing process, one API server worker, Spark `local[2]`). The Swarm stack (CeleryExecutor and
Redis) is a template for later growth: every service is pinned to `DATACRAFT_DATA_NODE` because
the volumes are node-local, images come from a registry under an exact tag (`swarm-deploy.sh`
rejects an empty tag and `latest`), and `airflow-init` runs as a one-shot service.

**Consequences.**

- There is no high availability. Spreading services across nodes first needs shared storage for
  data and logs, a highly available database, secret management and authenticated networking;
  adding worker replicas alone does not scale out.
- CI runs the Compose path for real (`cicd/images/smoke-compose.sh`: the full stack, a DAG run
  and a restored metadata backup). The Swarm template is only validated (`docker stack config` and
  static tests) and has not run on a real multi-node swarm.
- Every secret must be set: both stack files fail interpolation without one, and
  `deployment_env.py init` generates them.

Steps: [deployment guide](../docs/guides/deployment.md) (Chinese).

## 7. Cloud platform: Tencent Cloud Lighthouse always-on, Oracle OCI A1 for occasional runs

**Status:** Accepted as the plan for the first deployment. Nothing has been purchased, and no cloud
or ARM host has run the stack yet.

**Context.** The target regions are Tokyo and Singapore. The stack (decision 6) needs one Linux
host; the planning baseline is 8 GB of memory and at least 64 GB of SSD, a starting point rather
than a measured requirement. Two usage patterns matter: always on (730 hours a month on average)
and about 60 hours a month. Prices are public list prices in USD before tax, verified against the
providers' official sources on 2026-09-19, without new-customer credits, promotions or commitment
discounts. Scenario totals keep the host and its disk for the whole month, assume at most 100 GB
of egress a month including backup uploads, and add an example backup of 20 GB-months on
Cloudflare R2 Standard: $0.15 after R2's free 10 GB-months, assuming no other project uses them.

**Decision.**

| Use | Platform | Monthly cost |
| --- | --- | --- |
| Always on | Tencent Cloud Lighthouse (international site), 2 vCPU / 8 GB / 80 GB SSD; same list price in Tokyo and Singapore | $10 plan + $0.15 backup = $10.15 |
| About 60 hours a month | Oracle OCI A1 (ARM), 2 OCPU / 8 GB, no free tier assumed | $1.92 compute + $2.72 for a 64 GB Balanced volume kept all month + $0.15 backup = $4.79 |
| Alternative for an existing AWS habit | AWS Lightsail 8 GB (IPv4, 160 GB SSD, 5 TB transfer) | $44 plan + $0.15 backup = $44.15 |

OCI A1 compute costs $0.032 an hour (2 x $0.01 per OCPU-hour plus 8 x $0.0015 per GB-hour), so
always-on OCI costs $26.23 and the two recommendations break even at about 227.5 hours a month.
Lighthouse's 120 GB plan lists at $14.50 if 80 GB is too small. An OCI free tier could lower the
on-demand cost further, but capacity, the home region, the remaining allowance and an ARM test must
be confirmed first.

EC2, GCP and Azure were compared on compute alone, because their disks, public addresses, egress
and backups depend on choices not made yet. These are subtotals, not totals:

| Machine | Tokyo: 60 h / 730 h | Singapore: 60 h / 730 h | Still to add |
| --- | --- | --- | --- |
| EC2 t4g.large | $5.18 / $63.07 | $5.09 / $61.90 | EBS, public IPv4, egress, backups, possible Unlimited CPU credits |
| GCP e2-standard-2 | $5.16 / $62.75 | $4.96 / $60.35 | persistent disk, external IP, egress, backups |
| Azure B2as v2 (Linux) | $5.88 / $71.54 | $5.66 / $68.91 | 64 GiB E6 LRS disk ($4.80 a month), disk operations, public IP, egress, backups |

Not chosen:

- **Managed Airflow.** AWS MWAA environments and Google's managed Airflow bill a control plane,
  workers, a database and networking. MWAA Serverless bills per task, but its managed task model
  is not directly compatible with the current JVM and `spark-submit` commands. At this scale no
  saving justifies the migration and the maintenance.
- **Cloudflare Workers and Containers.** Workers and Pages cannot run the JVM, PostgreSQL and
  Airflow stack. Containers run Linux containers, but their lifecycle and storage model would need
  the stack redesigned, so they are no drop-in low-cost home for a stateful deployment.
- **R2 beyond backups.** R2 is only a backup target. The project has no S3A connector, so `s3://`
  and `s3a://` paths are not supported Spark data paths, and the Airflow path parameters reject
  them.
- **Commitments.** No Savings Plans, Reserved Instances or committed-use discounts before stable
  utilization is observed.

**Consequences.**

- The deployment scripts are ready, but the purchase must re-check region, SKU, stock, account
  eligibility and taxes: the figures are a price snapshot for comparison, not a quote.
- CI runs the images on Linux amd64 only. OCI A1 is ARM, so it needs its own acceptance run.
- Shutting a machine down does not stop the monthly charge of a retained Lighthouse or Lightsail
  instance; a stopped OCI instance stops compute billing, but its disk is still billed.
- Prices, sources and formulas are maintained in one place: the
  [evaluation report](../docs/reports/evaluation-report.html) (Chinese, with the cost calculator)
  and the [pricing evidence](../docs/reports/pricing-evidence.md) (Chinese).

## 8. All tests under tests/, platform differences as tags instead of skips

**Status:** Accepted (2026-09-26 restructure).

**Context.** Tests used to be scattered across each module's `src/test` tree, the deployment
folder, the Airflow folder and the CI scripts folder; the exact moves are recorded in the
[changelog](../docs/CHANGELOG.md). On Windows, tests whose preconditions were missing reported as
skipped, aborted or canceled (symbolic links need privilege, Hadoop writes need winutils), and the
junction tests ran only on Windows. That noise hid real skips, and the CI floor check counts only
executed tests.

**Decision.** Every test lives under `tests/`, grouped by kind: `tests/jvm/<artifactId>` for each
module's JVM tests (wired through `testSourceDirectory`, so they still run in that module's build),
then `tests/orchestration`, `tests/smoke`, `tests/deploy`, `tests/ci` and `tests/docs`. A check
that only a pipeline job runs is pipeline logic and lives in `cicd/` (decision 10).
Platform-specific tests carry a `posix-only` or `windows-only` tag, and the OS-activated profiles
`windows-host` and `posix-host` exclude the other platform's tag.

**Consequences.**

- Modules contain only production code. The Docker build context excludes `tests/`, so the
  builder image skips test compilation.
- No module reports skipped or canceled tests on either OS. Linux CI executes 310 of the 317 JVM
  tests and a Windows build 300.
- The test-count floors exist per platform, so the floor check works on a Windows workstation as
  well as in CI on Linux.

Details: [Testing](build-and-quality.md#testing).

## 9. Repository layout by responsibility

**Status:** Accepted (2026-09-26 restructure).

**Context.** The eight modules sat side by side at the root next to the documentation, deployment
and orchestration folders. Documentation was spread over root files, `docs/`, a Chinese engineering
report in HTML and two root HTML reports, and tests were scattered (decision 8). Module boundaries
were documented, but only the engine's was enforced.

**Decision.** Group the modules by responsibility under `modules/` (`core`, `io`, `processing`,
`interfaces`) without changing artifactIds or packages. Move the user documentation to `docs/`
(`README.md`, `CHANGELOG.md`, `guides/`, `reports/`), the English design documents to `design/` and
every test to `tests/`, and keep only build entry points and tool configuration at the root. The
files were moved with `git mv`. Give every module except the CLI an Enforcer rule for its allowed
dependencies.

**Consequences.**

- Build commands select modules by artifactId (`-pl :datacraft-cli`), module POMs reach the parent
  through `../../../pom.xml`, and the CLI jar is
  `modules/interfaces/datacraft-cli/target/datacraft-cli.jar`; CI, the scripts,
  `Dockerfile.build` and the documents use these paths.
- The root has no README; GitHub shows `docs/README.md` on the repository page instead.
- `.dockerignore` excludes `docs/`, `design/`, `tests/` and `cicd/`, keeping them out of the image
  build context.
- The per-module Enforcer rules back the grouping: a dependency that crosses responsibilities
  fails the build instead of only contradicting the documentation.

Layout and rules: [Repository layout](architecture.md#repository-layout) and
[Module responsibilities](architecture.md#module-responsibilities).

## 10. CI/CD logic lives in cicd/; the workflow only orchestrates

**Status:** Accepted (2026-09-26 restructure); the workflow files changed with decision 16 (one entry
and four stages), the rule did not. Amended 2026-10-07, when the image and Compose smoke
scripts moved from `tests/smoke` to `cicd/images` and the ShellCheck install left the workflow.

**Context.** The workflow carried most of the pipeline as inline shell: the Maven Wrapper checksum
check, the Spark-suite, jar and exit-code checks, the pinned-action check and the stack-file
validation. That logic ran only on a GitHub runner, ShellCheck never saw it, and it could not be
reproduced on a workstation. GitHub reads workflows only from `.github/workflows`, so the workflow
file itself cannot move.

**Decision.** `.github/workflows/ci.yml` keeps the triggers, permissions, runners, toolchain setup
(SHA-pinned actions) and job order, and each step runs one command: a script in `cicd/`, a test
entry point in `tests/`, or a single tool (the Maven Wrapper, pyright, a clean-up `rm`). `cicd/`
groups the scripts by the job that runs them: `build/` (wrapper checksum, test-count floors, Spark
suite, CLI jar checks and the JSch probe, the builder image's Maven command in the Docker build
context), `airflow/` (the constrained Airflow install and the security floor), `lint/` (the pinned
ShellCheck, shell syntax and ShellCheck, pinned actions), `stacks/` (Compose and Swarm validation)
and `images/` (image build and smoke test, Compose stack smoke test), with shared helpers in
`cicd/lib.sh`. The tests of these scripts stay in `tests/ci`. Later rounds added to this layout
without changing the rule: `cicd/step.py`, the shell every step runs through (decision 12),
`cicd/security/` and a second workflow, `advisories.yml` (decision 13), and the Swarm rehearsal in
`images/` (decision 14).

The rule for what goes where: `cicd/` holds what a pipeline job runs; `tests/` holds the suites a
test runner or a developer runs; `deploy/scripts` holds what an operator runs on the host. A
pipeline script may call an operator script (the image smoke test builds with `build-images.sh`),
but nothing under `deploy/` depends on `cicd/`, which the Docker build context excludes.

**Consequences.**

- The checks run outside GitHub Actions (Linux, WSL or Git Bash for the build checks, Docker for
  the stack and image checks). The shell scripts report through `fail`: an `::error::` annotation
  on a runner, standard error elsewhere. The Python checks print `::error::` lines everywhere.
- ShellCheck, pinned to one release, covers every shell script git knows and fails on any finding,
  the pipeline scripts included.
- `tests/ci/test_workflow.py` fails when a `run:` step is more than one command, names a script
  that does not exist, when a file in `cicd/` is used by nothing, or when a shell script appears
  outside `cicd/` and `deploy/scripts`.
- A check that needs Docker gets a Docker-free counterpart where one is possible, so a failure
  shows before the `containers` job and on a workstation without Docker:
  `cicd/build/check-image-build.sh` runs the builder image's Maven command in a copy of the Docker
  build context. The `containers` job, the longest, starts only after `build`, `scripts` and
  `compose` have passed.
- `cicd/airflow/install-airflow.sh` derives the constraints file from the running Python, as the
  Airflow image does, so the CI Python version and the constraints file cannot disagree.
- `cicd/stacks/check-stack-files.sh` refuses to run while `deploy/compose/.env` exists, because the
  Compose file reads that path and the check must never overwrite real secrets.

Details: [CI gates](build-and-quality.md#ci-gates) and the
[development guide](../docs/guides/development.md#ci).

## 11. The API requires a bearer token off loopback and bounds its concurrent runs

**Status:** Accepted (2026-10-09). Supersedes the "no authentication" part of decision 5.

**Context.** Decision 5 kept the API unauthenticated and relied on where it listens. That left one
mistake away from open access: a port published on another address, a container attached to the
Swarm overlay network, or a tunnel left open would let anyone run jobs and read files under the
data root. The API also ran every request it was sent at once, each on its own virtual thread, so
nothing bounded the work a caller could start.

**Decision.**

- `serve-api` reads a bearer token from `DATACRAFT_API_TOKEN`. With one, every request under
  `/jobs` must carry `Authorization: Bearer <token>` and gets 401 otherwise, before anything else
  about it is examined; `/health` stays open for health checks. The token is 32 to 512 characters
  of the RFC 6750 token syntax; the server keeps and compares a SHA-256 digest, not the token.
- Off loopback, `serve-api` refuses to start (exit 2) without both the token and
  `DATACRAFT_DATA_ROOT`. The `datacraft/jvm` image listens on all interfaces, so it starts only
  with a token; both stacks require `DATACRAFT_API_TOKEN` like every other secret,
  `deployment_env.py init` generates it and `check` rejects a weak, placeholder or reused one.
- On loopback without the variable the API stays open: local use of the jar needs no setup.
- At most `--max-concurrent-runs` runs (default 4) are in progress. A further run request gets 503
  with `Retry-After` at once instead of waiting; reads and rejected requests take no place.

**Consequences.**

- Reaching the port is no longer enough to run a job or list the catalog. **Breaking** for a
  deployment created before this change: its `.env` needs a `DATACRAFT_API_TOKEN` (the stacks fail
  interpolation without it, naming the variable), and callers must send the header.
- The token is a shared secret over plain HTTP. It protects against a caller who can reach the
  port, not against one who can read the traffic, so the API still stays on loopback or the
  overlay network, and exposure beyond the host still needs a gateway that terminates TLS.
- The Airflow containers read the same `.env` and can see the token. They already hold the
  database and Airflow secrets and are trusted code.
- Waiting runs are bounded: a Spark job waiting for the session or a `csv-profile` waiting for its
  turn holds one of the places, so at most the limit minus one can queue behind a running job.
- The token rule exists twice, in `EngineHttpServerConfig` and in `deployment_env.py`; a test in
  `tests/deploy` fails when the two differ.

See [HTTP status contract](data-contracts.md#http-status-contract).

## 12. A pipeline failure must be diagnosable from public annotations

**Status:** Accepted (2026-10-09). Extends decision 10.

**Context.** The image and Compose steps run only in CI, because the workstation has no Docker, and
a job log can be read only with access to the repository. The two failed runs of 2026-09-26 showed
one annotation, "Process completed with exit code 1.", so the cause had to be reconstructed
outside CI eleven days later. Annotations, unlike logs, are public
(`GET /repos/{owner}/{repo}/check-runs/{job id}/annotations`).

**Decision.** Every `run:` step goes through `cicd/step.py`, set once as the workflow's default
shell (`python3 -B cicd/step.py bash -e {0}`). It runs the step unchanged and, when the step fails
on a runner, adds an error annotation holding the step's command, the first lines that name a
failure and the last 30 lines of output. A script that is about to remove a failed stack prints
its state first through `diagnose` (the log of each service, the container states), and the
wrapper repeats the last eight such groups as annotations of their own. `fail` escapes line breaks
so a message stays one annotation, and `notice` records what a passing check established (the
tests each module executed, the Java runtime of the images, the stack checks).

**Consequences.**

- The cause of a failed step, and the evidence of a passing run, can be read without credentials
  through the API, and both are also listed on the run's summary page.
- The wrapper is a file of the repository, so the checkout must be the first step of every job, and
  a job or step that set its own `shell` would lose the annotations; `tests/ci/test_workflow.py`
  fails on either.
- The runner keeps 4096 characters of an annotation message and ten error annotations per step, so
  the wrapper selects lines rather than copying the log; the full log is still the place for
  everything else.
- Annotations repeat log lines, so anything a step prints can be read by anyone. The only secrets
  a step handles are the throw-away values the smoke tests generate for one run on a disposable
  runner.

Details: [CI gates](build-and-quality.md#ci-gates).

## 13. Pinned versions are checked for advisories on a schedule, without a bot

**Status:** Accepted (2026-10-09). Amended by decision 16: the check runs in the check stage on
every push and on the Monday schedule, not in a workflow of its own.

**Context.** Every dependency, plugin, action and tool is pinned, which makes builds reproducible
and means that nothing changes, or warns, when a pinned version becomes vulnerable. The usual
remedy, an update bot, opens pull requests under its own name, and this repository keeps a single
contributor. The gap has been listed among the residual risks of the evaluation report.

**Decision.** `cicd/security/check_advisories.py` reads the pins from the files that hold them and
asks OSV about each; `.github/workflows/advisories.yml` runs it every Monday, on demand and when a
pinning file changes. An advisory fails the run (exit 1), and so does an OSV that cannot be asked
(exit 2).

**Consequences.**

- A new advisory for a pinned version surfaces within a week as a failed run; GitHub notifies the
  user who last changed the workflow's schedule, when their notification settings allow it. The
  fix stays a deliberate commit.
- The check covers what this repository pins directly. Spark's and Airflow's own dependency trees
  and the base images are not covered: Spark 4.2.0 still bundles Jackson 2.21.2, for which
  advisories exist, and only a Spark release can change that.
- The check depends on a public service. When OSV is unreachable the run fails rather than passes,
  so an outage costs a failed run, not a blind spot.
- GitHub disables scheduled workflows in a repository without activity for 60 days; the push
  trigger and a manual dispatch still work.

Details: [Advisory check](build-and-quality.md#advisory-check).

## 14. The Swarm template is rehearsed on one node, authenticates Redis and encrypts its network

**Status:** Accepted (2026-10-09). Supersedes the "only validated" part of decision 6 and the
"unencrypted" part of decision 5.

**Context.** The Swarm stack had been parsed (`docker stack config`) and its scripts tested against
a Docker stub, but it had never been deployed. The evaluation report listed that first among its
residual risks, with an overlay network that was not encrypted and a Redis that asked for no
password. The workstation has no Docker and there is no second host, so a real swarm of several
nodes is out of reach. A GitHub runner, however, can be a swarm of one node.

**Decision.**

- `cicd/images/smoke-swarm.sh`, a step of the `containers` job, follows the deployment guide on a
  swarm of one node: a registry, both images under an exact tag, `swarm-deploy.sh` and
  `airflow-init.sh`. It requires every long-running service to run its current tasks, the engine
  API to answer its token only and only on the overlay network, the generated admin to sign in
  through the routing mesh, Redis to refuse a client without its password, and a DAG run to pass
  through Redis and a Celery worker. It then deploys a second tag and requires the initializer to
  run again, the idle worker to stop, the earlier run to survive and the DAG to run again.
- Redis demands `REDIS_PASSWORD`, which the Airflow services present in the broker URL.
  `deployment_env.py init` generates it; `swarm-deploy.sh` rejects a missing, weak or reused one.
- The overlay network `datacraft-net` is created with `encrypted: "true"`.

**Consequences.**

- The stack file, both scripts and the images are known to work together, through a deployment and
  an upgrade, on every push.
- **Breaking** for a Swarm deployment created before this change: its `.env` needs a
  `REDIS_PASSWORD` line, and `swarm-deploy.sh` stops before it deploys without one. Docker does not
  change an existing network, so the stack must be removed and deployed again to get the encrypted
  one (`docker stack rm datacraft` keeps the volumes).
- One node proves nothing about placement, failover or traffic between nodes. Encryption between
  nodes needs ESP (IP protocol 50) to pass, which only a second node can show; while every service
  is pinned to `DATACRAFT_DATA_NODE`, no traffic between services crosses nodes. A request to the
  published UI port of another node does: the routing mesh forwards it over Docker's `ingress`
  network, which is not encrypted by default, so the gateway belongs in front of the data node. A second node was
  tried once by hand on 2026-10-11, with two nested Docker engines on one machine: deployed from a
  manager, every task ran on the other node, the routing mesh answered on the node without tasks,
  and calls from a container on the manager to the API on the data node travelled in ESP (the
  kernel's counters of the security associations rose from 0). That is not part of the pipeline,
  and says nothing about firewalls between real hosts or about a node that fails.
- The Redis password is part of the service specification and of the Redis command line, as the
  other secrets are environment values of their services: whoever may inspect the services on a
  manager can read it. Docker secrets remain future work.
- The network stays attachable, which the rehearsal uses for its own check, so a container started
  on any node of the swarm can join it. It then meets an API that demands its token and a Redis
  that demands its password, but only trusted nodes may join the swarm.
- Since 2026-12-31 the wait for current tasks is a script of its own, `deploy/scripts/swarm-check.sh`,
  so an operator applies the rehearsal's rule to a real deployment: every long-running service runs
  the tasks of its current specification, the same ones for a minute. `docker stack deploy` returns
  before that, and `docker service ls` shows a service that runs its previous configuration as
  healthy. `deploy/scripts/swarm_tasks.py` compares whole container specifications, for this script
  and for `airflow-init.sh`, because a changed `.env` may keep the image. It looks at every task, not
  only at those that should run: the one Docker rejected holds the reason. It prints states and
  Docker's errors, never a specification, which holds the secrets.
- Since the same day backups are a script too, `deploy/scripts/backup.sh`, for Compose and Swarm. A
  copied command left half a file under a final name when it failed, and pruning old files was left to
  the reader. The Compose rehearsal restores what the script writes. Going back after an upgrade of
  Airflow or its FAB provider means restoring the metadata database, since migrations do not undo
  themselves; the deployment guide has the steps.
- Since 2027-01-01 the stack limits Airflow's parallelism to the places its workers have. Without the
  limit the scheduler handed every ready task to Redis, and one behind a long task was failed by
  `task_queued_timeout`. Within the limit it waits in the scheduler, which has no such deadline. The
  two numbers are set apart in `.env`; `swarm-deploy.sh` warns when they differ, since too low a
  value only leaves workers idle.
- Since the same day `deploy/scripts/clean-history.sh` deletes old run records and task logs. It has
  no default age, because what it deletes is gone, and it is no service of the stack: the operator
  decides when, after a backup.

Steps: [deployment guide](../docs/guides/deployment.md) (Chinese).

## 15. One product version, written once as the root POM's revision

**Status:** Accepted (2026-11-20).

**Context.** The version `0.1.0-SNAPSHOT` was written in the root POM, again in each of the eight
module POMs and the desktop POM, and once more in the CLI's usage header, which a documentation test
compared with the POM. The packaging dropped `-SNAPSHOT` from the jar name to get a number Windows
accepts. Nothing tied an installer, a CI artifact or a release to the source of the number.

**Decision.** The root POM's `revision` property is the only version literal, `MAJOR.MINOR.PATCH`
with every part at most 65535 and no suffix. The root's `<version>` and every `<parent><version>` are
`${revision}`; `datacraft-common` and the desktop filter it into `version.properties` for the CLI
header, the engine's `GET /status` and the desktop; `cicd/release/version.py` prints and checks it
for packaging, the installer and CI. `tests/ci/test_versioning.py` fails on a second literal in a
build manifest, source, script, workflow, installer or test, and on a changelog without the version.
The changelog groups unreleased work under the current candidate and preserves earlier engineering notes.

**Consequences.** A release changes one line and moves the changelog's entries. Because nothing is
installed into or deployed to a Maven repository, the unresolved `${revision}` in installed POMs does
not matter and no flatten plugin is needed; publishing artifacts would need one. Like datachain-ark,
the version is the product's; schemas and pinned dependencies keep their own identities.

## 16. One CI/CD entry calling check, test, build and deploy stages

**Status:** Accepted (2026-11-20). Replaces `ci.yml` and `advisories.yml`; keeps decisions 10 and 12.

**Context.** `ci.yml` ran seven jobs side by side with a few `needs`, and `advisories.yml` ran the
advisory check weekly and on pushes that touched a pin. The desktop package and the jar checks were
tests and builds at once, nothing built an installer, and there was no release path.

**Decision.** `cicd.yml` is the only workflow with triggers. It calls the reusable workflows
`check.yml` (pins, advisories, the Temurin pin, ShellCheck, pyright, the design tokens, the version
source, the stack files), `test.yml` (backend, airflow, scripts, desktop) and `build.yml` (images with
Compose and Swarm, the Linux app image, the Windows installer through `build.bat` and its lifecycle),
each only after the previous one passed, on every push and pull request to `main` and `develop`. The
Monday schedule runs the check stage alone. A manual run on `main` with `deploy-version` first checks
branch, version and tag (`cicd/release/deploy.py request`), runs the three stages on that commit and
then `deploy.yml`, which checks the built version again and, until a publication target is chosen,
publishes nothing. Checkouts drop the token; every workflow reads only.

**Consequences.** A failure stops the run where it is cheapest, at the cost of a longer wall-clock
time for a full pass than parallel jobs. `workflow_run` chains were not used: they run the default
branch's file on its latest commit and report away from the commit under test. A new advisory now
fails every push until the pin is raised, which is the intent. The structure matches datachain-ark's
pipeline; the steps keep this repository's step wrapper and single-command rule.

## 17. A machine-wide Inno Setup installer built by build.bat and verified through its lifecycle

**Status:** Accepted (2026-11-20).

**Context.** The desktop was delivered as a jpackage app image to copy by hand: no Start menu entry,
no uninstall, no protection against replacing a newer version or a running app.

**Decision.** `build.bat` (through `cicd/desktop/release.py`) runs a clean desktop package,
`package_desktop.py` and `build_installer.py`, which compiles `deploy/windows/installer.iss` with Inno
Setup 6 into `dist/Setup.exe` and prints its SHA-256. The installer installs for the machine under
one identity (`com.datacraft.lab`), into `C:\Program Files\DatacraftLab` or a chosen empty folder,
with a Chinese wizard and the name 数艺工坊; running the same version repairs, a lower version refuses,
a folder holding other files is refused, and setup and uninstall refuse while the app holds its mutex.
Uninstalling removes only the folder, the shortcuts and the key; `~/.datacraft` stays. CI builds it
from `build.bat` with a SHA-256-pinned Inno Setup and walks it through install, start, refusal while
running, repair, refused downgrade, uninstall, install to a chosen folder and uninstall
(`verify_install.py`); a per-user fixture variant lets a workstation run the same journey.

**Consequences.** jpackage's own installers (WiX or MSI) were not used, to keep the behaviour and the
checks of datachain-ark's installer. The installer is not code-signed yet; SmartScreen warns until a
certificate is provided. The app holds a session mutex (`SingleInstance`), its second native call.

## 18. The UI is designed in one token file and a prototype; the themes are generated

**Status:** Accepted (2026-11-20).

**Context.** The colours lived in two JavaFX theme files and again, as tables, in the UI design
document; font sizes, radii and spacing were literals in `base.css` that had drifted off the
documented scale (14, 17 and 22 px, odd paddings).

**Decision.** `design/ui/tokens.json` is the only place a colour, type size, radius, spacing or
duration is decided. `design/ui/build.py` writes the desktop's `light.css` and `dark.css` and the
prototype's `tokens.css` from it; with `--check` (CI's check stage) it fails when a generated file is
stale, a used `-dc-*` colour is undefined, a token is unused, or `base.css` leaves the type, radius or
2 px spacing grid. `design/ui/index.html` shows every view, state and theme; `design/ui/SPEC.md`
describes them. The desktop follows the baseline, not the other way round.

**Consequences.** A colour change is one edit and one generator run; the specification names tokens
instead of copying values. The prototype is static HTML drawn from sample data: it shows the target,
and the desktop's UI tests and snapshots show what the code does.

## 19. The console's views are tabs in a flat window; ink marks one thing

**Status:** Accepted (2026-12-31). Keeps decision 18; replaces the look its tokens described.

**Context.** The console had a side panel with the icon and the name at its top, although the window's
title bar shows both. The panel held 208 px for six words, its connection card and buttons used
gradients, reflections and double borders, and similar controls differed in height and corners from
page to page.

**Decision.** The six views are tabs in one 56 px bar at the top; the connection and refresh stand at
its right end. The icon and the name exist once, in the system title bar, which `WindowFrame` paints
in the page's colour (Windows 11; elsewhere the system's own frame stays). Tabs at the bottom were
rejected: they suit a thumb on a touch screen, but on a desktop they lie farthest from the title bar
and the start of the content. Four rules bind every page: one page with one layer of sheets; controls
are flat fills 34 px high, and only an input has a line; ink marks the current view and the one main
action; only floating layers cast a shadow. `Page` is the only layout a view may use, and
`build.py --check` also verifies heights and spacing.

**Consequences.** Every page gets the full width, and a new control has one place to take its style
from. A seventh or eighth view still fits the 960 px minimum window; more would need groups. The
title bar's colour is the app's third native call (`DwmSetWindowAttribute`); when it is missing or
fails, the frame keeps the system's look and nothing else changes.

## 20. Runs of the engine API have platform threads of their own

**Status:** Accepted (2026-12-31). Extends decision 11.

**Context.** `serve-api` answers each request on a virtual thread and ran the job on it. A job that
computes or reads files never yields its carrier thread, and there are only as many carriers as
processors, so on a host with few processors a full set of runs kept `/health` from answering; an
orchestrator would restart a container that was only busy.

**Decision.** A run executes on a platform thread of its own; the request's virtual thread waits for
it and interrupts it when the server stops. `--max-concurrent-runs` already bounds their number.

**Consequences.** Health checks and `/status` answer while every place is taken, which
`RunThreadsTest` shows with a scheduler of one carrier. The cost is one thread per run in progress,
at most the configured limit.

## 21. The text of a CSV is checked before Spark parses it

**Status:** Accepted (2027-01-01).

**Context.** Spark's CSV reader repairs what it does not understand. An open quote ends with the file,
text behind a closing quote is read on, a line break inside a quoted header becomes the line ending of
the file, and files in subdirectories are left out. The job succeeds each time, and the dataset is
wrong. `expectedRows` finds some of it, but only for someone who knows the number.

**Decision.** `CsvText` reads the bytes of every file once before Spark does: strict decoding, text at
all, no byte order mark of another encoding, closed quotes, and the line ending outside quotes, which it
names to Spark. `CsvQuotes` is a small state machine that follows quotes as Spark's parser (univocity)
does; `CsvQuotesSpec` compares the two on every text of a small alphabet, so an update of Spark that
changes the rules fails a test. `DataFrames.requireDataFiles` refuses files that Spark would leave out.

**Consequences.** A damaged file fails with its name instead of an output with fewer rows. The check
reads a file that holds quotes twice; for 188 MiB it took 2.7 s, beside the 8.2 s of the parse. Left
to Spark were the modes `PERMISSIVE` with `_corrupt_record` and `DROPMALFORMED`: the first does not
see any of these cases, and the second hides them. A session in the zone of the host was the same kind
of silent difference; the jobs take UTC unless the launcher names another zone.

## 22. A deployment is watched by one script that cron runs

**Status:** Accepted (2027-01-01).

**Context.** A single host with Compose, or a few with Swarm, had health checks that restart nothing
and tell nobody, a backup that could stop unnoticed, and a disk that could fill up. Prometheus,
Grafana and an alert manager would be more services than the platform itself and need memory the
smallest host does not have.

**Decision.** `deploy/scripts/health-check.sh` asks Docker, the file system, the backup directory and
the metadata database, writes one line for each reason and answers with its exit status. It changes
nothing and sends nothing: where a message goes belongs to the operator's cron line. `backup.sh`
refuses to begin when it would leave less than a reserve on the disk, which PostgreSQL usually shares.

**Consequences.** There is no history and no curve; the console's monitor shows the present, and the
cloud's own alarm has to watch the host, since a script on it is silent when it is down. More hosts or
a team on call are the point to reconsider this.

## 23. An image names its commit, and a tag is used once

**Status:** Accepted (2027-01-01). Extends decision 15.

**Context.** The version stays the same between releases, so an image tagged with it alone could be
pushed twice, and setting `DATACRAFT_TAG` back would not bring the old program back. Nothing in an
image said which commit it came from; the label of the official base named a commit of its own project.

**Decision.** `build-images.sh` labels every image with the commit, and with `-modified` when the
checkout differs from it. The guide tags registry images with the version and the commit.

**Consequences.** A running container can be traced to its source, and a rollback is a tag. The label
is part of the image's configuration only; no layer is built again for it.

## 24. The image of the engine API installs no packages

**Status:** Accepted (2027-01-01).

**Context.** The image took `curl` from the package mirror for its health check alone, with nineteen
packages that came along. On 2027-01-01 a mirror that kept answering 502 failed the build of every
image, and each package is one more to patch on a host that faces a network.

**Decision.** The health check is a line of `bash`, which the base image has: it opens `/health` through
`/dev/tcp` and reads the status line. A probe in Java would start a JVM every 30 seconds.

**Consequences.** Only the Temurin archives and the jar enter this image. Who wants `curl` inside it has
to join its network from another container, as `smoke-images.sh` does.

## 25. A build leaves the images that run, and its caches have a bound

**Status:** Accepted (2027-01-01).

**Context.** Docker held tens of gigabytes on the developer's disk. This project added to it with every
build: the images of the build before stayed without a name; the builder, Maven and JRE images kept
their layers under names, where Docker's own limit for the cache does not reach; a layer of 900 MB held
the Maven dependencies and was built anew with every change of a POM; archives of Java were copied into
a layer and deleted in the next one; and the full Airflow image brought some eighty providers for the
five in use.

**Decision.** `build-images.sh` labels what it builds with `com.example.datacraft.project`, removes the
three images that only feed the others, and prunes the unnamed images that carry its label and nothing
else: other projects use the same engine. The dependencies are in a cache mount, the archives are
mounted, the JRE image is one layer, and Airflow starts from the slim official image. The script never
prunes the build cache or touches Docker's settings; both belong to the machine, and the guide says how
to bound them.

**Consequences.** A rebuild costs the disk what has changed. Docker may drop the cache mount when its
cache is at the limit, as it may drop a layer; the next build then downloads the dependencies again. A
DAG that needs another provider names it in `requirements.txt`, which it had to do before as well to
have its version fixed. The layers of the JRE are no longer shared with the official image, which no
deployment runs. A virtual disk of Docker Desktop does not shrink when Docker frees space; that step
stays with the owner of the machine.

## 26. Time has targets that are reported and limits that are generous

**Status:** Accepted (2027-01-02).

**Context.** The packaging check failed when one of 24 starts took longer than 1500 ms, and the window
tests failed on one pause of 50 ms. Three of seven hosted runs failed on a start, twice on the retired
build that nobody gets; the same commits passed when they ran again. Load on a machine only ever adds
time, so the slowest of many samples measures the machine, and a check of it fails more often the more
samples it takes.

**Decision.** What is correct stays strict: every start must use the AOT cache, print no diagnostics and
end by itself, and every line of a log must be there. Times have two levels. A target (1500 ms for a
start; 50, 100 and 200 ms for a pause) is measured and recorded, and missing it gives a warning. A limit
fails, but it is generous and looks at what load cannot move alone: the median of all starts (5000 ms),
and a freeze of more than a second that comes back in each of three rounds. A timeout that only guards
against waiting for ever is at least 30 seconds.

**Consequences.** A slow runner no longer stops a good commit. A small slowdown of the app fails nothing
either: it shows in the warnings and in `startup.json`, and somebody has to look at them.
