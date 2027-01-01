# datacraft-lab

[![CI/CD](https://github.com/liluyang1999/datacraft-lab/actions/workflows/cicd.yml/badge.svg)](https://github.com/liluyang1999/datacraft-lab/actions/workflows/cicd.yml)

`datacraft-lab` is a personal data-processing factory: a Maven multi-module JVM project written in
Java and Scala. Every job implements one `DataJob` contract and runs through one execution engine,
whether it is started from the command line, through the JSON HTTP API, or by an Apache Airflow
3.4.1 DAG, because the DAGs launch the same CLI jar.

- **Processing**: Apache Spark 4.2.0 jobs (`spark-version`, `csv-to-parquet`, `row-count`) for heavy
  work, launched with `spark-submit`, and plain-JVM jobs (`csv-profile`, `csv-quality`, `file-checksum`) for small
  files, which need no Spark. CSV input is read in the encoding it names and fails when its bytes
  are not valid in it.
- **One artifact**: the shaded `datacraft-cli.jar` runs jobs and also serves the HTTP API
  (`serve-api`), which requires a bearer token wherever it listens off loopback.
- **Deployment**: Docker Compose when there is one host (Airflow LocalExecutor), and a Docker Swarm
  stack for two or more hosts (CeleryExecutor and Redis) that pins every service to one node,
  `DATACRAFT_DATA_NODE`, because its volumes are node-local.
- **Build**: Java 25 bytecode, a pinned Maven Wrapper, and one `verify` gate covering formatting,
  Checkstyle, dependency rules, tests and packaging; any javac or scalac warning fails the build.
- **Desktop**: 数艺工坊, a JavaFX 25 control panel and live monitor for the engine API and
  Airflow: overview, jobs, pipelines, a 监控 view of alerts, load, latency, running tasks, pools and
  DAG import errors, activity and settings. It keeps only its settings and caches, in SQLite under
  `~/.datacraft`. `build.bat` builds its Windows installer `dist/Setup.exe`; see
  [the desktop documents](desktop/README.md). Its interface follows the
  [UI design baseline](../design/ui/README.md).
- **One version**: written once as the root `pom.xml` `revision` and read by every module,
  the CLI, the engine API, the desktop, its installer and CI ([versioning](versioning.md),
  [changelog](CHANGELOG.md)). One CI/CD entry runs check, test and build on every push, and a
  deploy stage only by hand on `main`.

GitHub shows this file as the repository page because the repository root has no README. Links
below are relative to `docs/`.

## Repository layout

最新工程复核见 [2027-01-01 磁盘占用与各模块复查：镜像瘦身、数值不变、半个文件不入库](reports/review-2027-01-01-docker.md)。

```text
datacraft-lab/
├── pom.xml, mvnw, mvnw.cmd, .mvn/   Maven build, pinned wrapper, Maven JVM options
├── Makefile                         shortcuts for the wrapper, test suites and deploy scripts
├── build.bat, run.bat               Windows: build the desktop installer dist\Setup.exe; start the
│                                    desktop from the sources
├── .editorconfig, .gitattributes, .gitignore, .dockerignore, .scalafmt.conf   tool settings
├── pyrightconfig.json               Python type checking
├── config/checkstyle/checkstyle.xml Checkstyle rules
├── .github/workflows/               cicd.yml, the only entry, and its stages check.yml, test.yml,
│                                    build.yml, deploy.yml (triggers, runners and job order only)
├── cicd/                            the scripts the CI jobs run: release (the version source and the
│                                    deploy gate), build, airflow, lint, stacks, security, images,
│                                    desktop (app image, installer), and step.py, the shell of every step
├── modules/                         JVM source modules, grouped by responsibility
│   ├── core/          datacraft-common, datacraft-config, datacraft-engine
│   ├── io/            datacraft-io
│   ├── processing/    datacraft-jobs (plain JVM), datacraft-spark (Spark)
│   └── interfaces/    datacraft-api (HTTP), datacraft-cli (process entry point)
├── orchestration/airflow/           dags/ (with .airflowignore), requirements.txt,
│                                    security-overrides.txt
├── deploy/                          docker/, compose/, swarm/, scripts/, postgres/ (optional), windows/
├── desktop/                         数艺工坊, the JavaFX desktop console (opt-in Maven desktop profile)
├── design/                          architecture and design documents (English); ui/, the UI
│                                    design baseline: tokens, generated themes, spec, prototype
├── docs/                            this page, guides/, reports/, desktop/, CHANGELOG.md,
│                                    versioning.md
└── tests/                           all tests, kept outside the modules
    ├── jvm/<artifactId>/{java,scala}   JVM tests, compiled and run by that module's build
    │                                   (jvm/datacraft-desktop/ by the desktop project's)
    ├── jvm/resources/                  shared JVM test resources (logging configuration)
    ├── orchestration/                  Airflow DAG contract tests (need Airflow)
    ├── smoke/                          the Airflow runtime smoke test
    ├── deploy/                         deployment script and template tests
    ├── ci/                             tests of the cicd/ scripts, the workflow structure, the
    │                                   version source and the installer sources
    ├── design/                         tests of the design tokens and the theme generator
    └── docs/                           documentation consistency and cost calculator tests
```

## Modules

Build a single module by its artifactId, for example `./mvnw -pl :datacraft-jobs -am verify`.

| Path | artifactId | Package | Responsibility | May depend on |
| --- | --- | --- | --- | --- |
| `modules/core/datacraft-common` | `datacraft-common` | `com.example.datacraft.common` | Shared constants, the `Lifecycle` label, the base `DataCraftException` | no project module |
| `modules/core/datacraft-config` | `datacraft-config` | `com.example.datacraft.config` | UTF-8 `java.util.Properties` loading (BOM optional), typed access, prefix slicing | common |
| `modules/io/datacraft-io` | `datacraft-io` | `com.example.datacraft.io` | Root-bound local storage, file helpers, a small CSV reader/writer, SFTP transfers | common |
| `modules/core/datacraft-engine` | `datacraft-engine` | `com.example.datacraft.engine` | The `DataJob` contract, job registry, execution engine, result model, shared parameter keys, built-in `echo` and `noop` | common |
| `modules/processing/datacraft-jobs` | `datacraft-jobs` | `com.example.datacraft.jobs` | Plain-JVM jobs for small files: `csv-profile`, `csv-quality`, `file-checksum` | common, engine, io |
| `modules/processing/datacraft-spark` | `datacraft-spark` | `com.example.datacraft.spark` | Spark jobs `spark-version`, `csv-to-parquet`, `row-count`, with session handling and path guards (Scala; Spark is `provided`) | common, engine |
| `modules/interfaces/datacraft-api` | `datacraft-api` | `com.example.datacraft.api` | JSON HTTP API on the JDK HTTP server | common, engine |
| `modules/interfaces/datacraft-cli` | `datacraft-cli` | `com.example.datacraft.cli` | Process entry point (Scala): control commands and job dispatch; builds the shaded jar | any module (composition root) |

Every module except `datacraft-cli` has an Enforcer rule, `enforce-module-boundaries`, that fails
the build when the module depends on a project module outside this list. Every module except
`datacraft-spark` and `datacraft-cli` is also barred from depending on Spark. The reasons are in
[Module responsibilities](../design/architecture.md#module-responsibilities).

## Quick start

You need JDK 25.0.5 or newer, which the build enforces; the Maven Wrapper downloads Maven 3.10.0
on first use. The [development guide](guides/development.md) lists every prerequisite.

Run the full gate, then run jobs from the shaded jar:

```bash
./mvnw -B -ntp verify        # on Windows: .\mvnw.cmd -B -ntp verify
JAR=modules/interfaces/datacraft-cli/target/datacraft-cli.jar
java -jar "$JAR" --command list-jobs
java -jar "$JAR" --command echo --param message=hello
printf 'id,note\n1,"a, b"\n2,c\n' > sample.csv
java -jar "$JAR" --command csv-profile --param input=sample.csv --param expectedRows=2 --json
java -jar "$JAR" --command csv-quality --param input=sample.csv --json
```

To build only the jar, without tests, run `make package`, `bash deploy/scripts/build-jar.sh`, or
`deploy/scripts/build.ps1` on Windows. Spark jobs run through `spark-submit`; see
[the usage guide](guides/usage.md).

Deploy the single-host stack with Docker Compose:

```bash
python3 deploy/scripts/deployment_env.py init   # private secrets in deploy/compose/.env
bash deploy/scripts/build-images.sh             # builds the images; the jar compiles in a container
bash deploy/scripts/compose-up.sh               # Postgres, Airflow and the engine API
```

Compose publishes the engine API on `127.0.0.1` and the Airflow UI on `AIRFLOW_WEB_BIND` (default
`127.0.0.1`); reach them through SSH port forwarding. Requests to the engine API's `/jobs` carry
`Authorization: Bearer <DATACRAFT_API_TOKEN from .env>`. The deployment tutorial, which also covers
Swarm, is in Chinese: [guides/deployment.md](guides/deployment.md).

## Documentation map

| Document | Language | Contents |
| --- | --- | --- |
| [design/README.md](../design/README.md) | English | Index of the design documents and the design principles |
| [design/architecture.md](../design/architecture.md) | English | Repository layout, module responsibilities, the job model, packaging, the online engine, deployment topology, extension points |
| [design/data-contracts.md](../design/data-contracts.md) | English | Results and failures, job parameters, write modes, data root, IO boundaries, HTTP status contract |
| [design/build-and-quality.md](../design/build-and-quality.md) | English | Reactor, versions, compiler and formatting settings, Enforcer rules, tests, packaging, CI gates, zero-warning policy |
| [design/decisions.md](../design/decisions.md) | English | Architecture decision log, including the cloud platform choice |
| [design/ui/README.md](../design/ui/README.md) | Chinese | 数艺工坊's UI design baseline: tokens, generated themes, the interface [spec](../design/ui/SPEC.md) and the browsable [prototype](../design/ui/index.html) |
| [versioning.md](versioning.md) | Chinese | The single product version: its source, its consumers, the format and the change and release procedure |
| [guides/usage.md](guides/usage.md) | English | Running jobs: CLI options, exit codes, `spark-submit`, `serve-api`, HTTP API |
| [guides/csv-quality.md](guides/csv-quality.md) | Chinese | Checking small CSV files before conversion: blank values, duplicate rows, thresholds, results and desktop workflow |
| [guides/development.md](guides/development.md) | English | Prerequisites, build and test commands, test layout, CI and the `cicd/` scripts |
| [guides/airflow.md](guides/airflow.md) | English | DAGs, Airflow configuration, SFTP connection, Airflow tests |
| [guides/deployment.md](guides/deployment.md) | Chinese | Compose and Swarm deployment tutorial and operations |
| [guides/postgresql.md](guides/postgresql.md) | Chinese | PostgreSQL 18 snapshots, core/meta migration, local and production variables, checks and rollback |
| [desktop/README.md](desktop/README.md) | Chinese | 数艺工坊 desktop console: scope, architecture, UI design, backend integration, performance, tests, loop plan and log |
| [reports/evaluation-report.html](reports/evaluation-report.html) | Chinese | Consolidated evaluation report: architecture, quality evidence, security, the cloud platform decision with its cost model and calculator, scores and risks |
| [reports/review-2026-10-29.md](reports/review-2026-10-29.md) | Chinese | Cross-module review: API authentication boundary, transaction atomicity, asynchronous UI ownership, current validation and cleanup evidence |
| [reports/review-2026-11-06.md](reports/review-2026-11-06.md) | Chinese | Naming gates, shared parameter editing, cache synchronization, resource cancellation, SFTP and redirect boundaries, current validation and delivery evidence |
| [reports/review-2027-01-01-cloud.md](reports/review-2027-01-01-cloud.md) | Chinese | Checks before the move to a cloud host: CSV files that Spark reads wrongly without a word, the health check, a lost host restored, key rotation and a TLS gateway in real containers, one set of columns in the console |
| [reports/review-2027-01-01.md](reports/review-2027-01-01.md) | Chinese | Decimal commas and other silent changes of data, misspelt trigger parameters, Swarm queueing, the clean-up of old history, dialogs and notifications, and a start-up comparison. |
| [reports/review-2026-12-31-interface.md](reports/review-2026-12-31-interface.md) | Chinese | The console's new layout and component style, logic and boundary review of every module, engine run threads, Spark input checks, the Swarm check, Docker disk use |
| [reports/review-2026-12-31.md](reports/review-2026-12-31.md) | Chinese | API request limits, form and keyboard behaviour, uncertain outcomes, PostgreSQL shutdown, start-up samples |
| [reports/review-2026-12-28.md](reports/review-2026-12-28.md) | Chinese | Focus in compact windows, recovery across versions, hosted acceptance matrix |
| [reports/review-2026-12-27.md](reports/review-2026-12-27.md) | Chinese | Airflow receipts, mapped log identity, time and build evidence, platform and deployment boundaries |
| [reports/review-2026-12-17.md](reports/review-2026-12-17.md) | Chinese | Selected-run pagination, human waits, log scope, version alignment, Windows lifecycle and backend verification |
| [reports/review-2026-12-14.md](reports/review-2026-12-14.md) | Chinese | Historical development build, Wrapper verification, Airflow coverage and Windows upgrade evidence |
| [reports/review-2026-11-20.md](reports/review-2026-11-20.md) | Chinese | The single version, the Windows installer and its lifecycle, the staged CI/CD, the UI design baseline, the live monitor and `GET /status`, with the verification evidence |
| [reports/pricing-evidence.md](reports/pricing-evidence.md) | Chinese | Sources and calculations behind the cloud prices |
| [CHANGELOG.md](CHANGELOG.md) | English | Changes by version and earlier development history |
