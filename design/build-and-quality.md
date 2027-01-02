# Build and quality

The JVM code is one Maven reactor driven by the root [`pom.xml`](../pom.xml). `./mvnw verify` is
the single local gate; GitHub Actions is the authoritative one, through its single entry
[`cicd.yml`](../.github/workflows/cicd.yml) and the stages it calls. This document explains how the build is organised and why. Day-to-day commands
are in the [development guide](../docs/guides/development.md).

## Principles

- The root POM is the only place that manages versions, plugin configuration and quality gates.
  Module POMs declare their coordinates, their dependencies (third-party ones without versions),
  their `enforce-module-boundaries` rule and only the plugins specific to the module: Scala
  compilation and ScalaTest in `datacraft-spark` and `datacraft-cli` (which also switch Surefire
  off, having no JUnit classes) and shading in `datacraft-cli`.
- Convention over configuration: Maven's default lifecycle stays in charge; the POM pins versions
  and declares only what a mixed Java/Scala/Spark project needs beyond the defaults.
- Every check that can fail does so in `verify`, and every warning is fixed at its cause, turned
  into a failure or, when a third-party tool emits it, removed by configuration (see
  [Zero-warning policy](#zero-warning-policy)).

## Reactor and modules

The root project `com.example.datacraft:datacraft-lab:${revision}` (packaging `pom`) aggregates
eight modules, nine reactor projects in all. They are declared in an order that already satisfies
the dependency graph; Maven sorts the reactor by dependencies anyway.

| Order | Module | Directory | Sources | Tests |
| --- | --- | --- | --- | --- |
| 1 | `datacraft-common` | `modules/core/datacraft-common` | Java | JUnit |
| 2 | `datacraft-config` | `modules/core/datacraft-config` | Java | JUnit |
| 3 | `datacraft-io` | `modules/io/datacraft-io` | Java | JUnit |
| 4 | `datacraft-engine` | `modules/core/datacraft-engine` | Java | JUnit |
| 5 | `datacraft-jobs` | `modules/processing/datacraft-jobs` | Java | JUnit |
| 6 | `datacraft-spark` | `modules/processing/datacraft-spark` | Scala | ScalaTest |
| 7 | `datacraft-api` | `modules/interfaces/datacraft-api` | Java | JUnit |
| 8 | `datacraft-cli` | `modules/interfaces/datacraft-cli` | Scala | ScalaTest |

Each module POM names the root as its parent with `<relativePath>../../../pom.xml</relativePath>`.
Directories are grouped by responsibility, so select modules by artifactId:
`./mvnw -pl :datacraft-cli -am package`. What each module owns and may depend on is in
[Module responsibilities](architecture.md#module-responsibilities).

## Source and test layout

Production sources stay in the Maven default places, `src/main/java` or `src/main/scala`. Tests
live outside the modules, in one tree per artifactId, and still run in their module's build:

| Content | Location | Wiring in the root POM |
| --- | --- | --- |
| Java tests | `tests/jvm/<artifactId>/java` | `<testSourceDirectory>${datacraft.tests.dir}/java</testSourceDirectory>` |
| Scala tests | `tests/jvm/<artifactId>/scala` | scala-maven-plugin derives `${project.build.testSourceDirectory}/../scala` |
| Module test resources | `tests/jvm/<artifactId>/resources` (optional; none today) | first `<testResource>` |
| Shared test resources | `tests/jvm/resources` | second `<testResource>` |

The properties behind the table are `datacraft.root`, set to
`${maven.multiModuleProjectDirectory}` (the directory that holds `.mvn`), and
`datacraft.tests.dir`, set to `${datacraft.root}/tests/jvm/${project.artifactId}`, so every module
resolves the same tree wherever the build starts. The shared resources are
`logging.properties` and `log4j2-test.properties` (see [Test JVM options](#test-jvm-options)).

Consequences elsewhere in the build:

- Checkstyle reads `src/main/java` and `${project.build.testSourceDirectory}`, so it covers the
  moved Java tests. Spotless checks module sources in each module and `tests/**` from the root
  project (see [Formatting](#formatting)).
- `.dockerignore` excludes `tests/`, `docs/`, `design/` and `cicd/`, so the builder image packages
  with `-Dmaven.test.skip=true`, which skips compiling the tests as well as running them. Tests
  run locally and in CI, and CI's `backend` job runs the builder's Maven command in a copy of that
  build context (see [Skipping tests](#skipping-tests) and [CI gates](#ci-gates)).

## Version management

- The product version is the root POM's `revision` property, the repository's only version
  literal: the root's `<version>` and every module's and the desktop's `<parent><version>` are
  `${revision}` (Maven's CI-friendly version placeholder). The value is `MAJOR.MINOR.PATCH` with no
  suffix; `datacraft-common` and the desktop filter it into a `version.properties` that the CLI
  header, the engine's `GET /status` and the desktop read, and `cicd/release/version.py` gives it to
  packaging, the installer and CI. Nothing installs or deploys these artifacts to a repository, so
  no flattened POM is needed. [Versioning](../docs/versioning.md) lists every consumer and the
  change procedure; `tests/ci/test_versioning.py` fails on a second literal.
- `properties` in the root POM are the single version matrix of the dependencies. `dependencyManagement` pins every
  third-party dependency; modules refer to project modules at `${project.version}`.
- Jackson is imported as a BOM (`jackson-bom` at `${jackson.version}`), which aligns every Jackson
  artifact, including transitive ones.
- `pluginManagement` and the root `build/plugins` pin every plugin, and the Enforcer rejects a
  plugin without a version (see [Enforcer](#enforcer)).
- `project.build.outputTimestamp` is fixed (`2026-01-01T00:00:00Z`), so archive entries get
  reproducible timestamps; sources and reports are UTF-8.

| Component | Property or place | Version |
| --- | --- | --- |
| Java release | `java.version`, used as `maven.compiler.release` | 25 |
| Scala | `scala.version` (`scala.binary.version` 2.13) | 2.13.18 |
| Spark (`provided` by default) | `spark.version`, `spark.scope` | 4.2.0 |
| Jackson BOM | `jackson.version` | 2.22.4 |
| JSch (mwiede fork) | `jsch.version` | 2.28.8 |
| scopt | `scopt.version` | 4.2.0 |
| JUnit Jupiter (test) | `junit.jupiter.version` | 6.1.3 |
| ScalaTest (test) | `scalatest.version` | 3.2.20 |
| Apache MINA SSHD `sshd-sftp`, `sshd-mina` (test) | `sshd.version` | 2.20.0 |
| SLF4J API and `slf4j-nop` (test) | `slf4j.version` | 2.0.20 |
| google-java-format | `google.java.format.version` | 1.36.1 |
| scalafmt | Spotless configuration and `.scalafmt.conf` | 3.11.5 |
| Checkstyle engine | `checkstyle.version` | 14.3.0 |
| Maven | `.mvn/wrapper/maven-wrapper.properties` | 3.10.0 |
| Maven Wrapper | `.mvn/wrapper/maven-wrapper.properties` | 3.3.4 |

| Plugin | Version |
| --- | --- |
| maven-clean-plugin | 3.5.0 |
| maven-resources-plugin | 3.5.0 |
| maven-compiler-plugin | 3.16.0 |
| scala-maven-plugin | 4.10.0 |
| maven-surefire-plugin | 3.6.1 |
| scalatest-maven-plugin | 2.2.0 |
| maven-jar-plugin | 3.5.1 |
| maven-shade-plugin | 3.6.2 |
| maven-install-plugin | 3.2.0 |
| maven-deploy-plugin | 3.2.0 |
| maven-site-plugin | 3.22.0 |
| maven-dependency-plugin | 3.11.0 |
| maven-enforcer-plugin | 3.6.3 |
| spotless-maven-plugin | 3.10.4 |
| maven-checkstyle-plugin | 3.6.0 |

The install, deploy and site plugins are pinned because the Enforcer checks plugins up to the
`deploy` and `site` phases; maven-dependency-plugin serves the builder image's
`dependency:go-offline` step. Spark constrains two choices: `scala.version` is the Scala version
Spark 4.2.0 is built with (2.13.18), and Jackson stays on the 2.x line that Spark uses (decision 4
in [decisions.md](decisions.md)). One component is deliberately one release behind:
google-java-format 1.37.0 does not run under Spotless 3.10.4, the newest release, whose formatter
step fails on the first Java file (checked on 2026-10-09 and again on 2026-10-26), so it stays at
1.36.1 until a Spotless release runs it.

## Compiler settings

- **javac** (maven-compiler-plugin): `release` 25 through `maven.compiler.release`, `parameters`
  (method parameter names in class files), `showWarnings`, `-Xlint:all` and `failOnWarning`. Every
  lint category is on and any warning fails compilation.
- **scalac** (scala-maven-plugin, `compile` and `testCompile`): `-release:25` from the same
  property, `-deprecation`, `-feature`, `-unchecked`, `-Xlint` and `-Werror`, so any Scala warning
  fails too; `recompileMode` is `incremental`.

Code that would warn is written differently rather than suppressed: for example,
`DataCraftException` declares an `@Serial` `serialVersionUID`, and `SftpClient` hands the password
to JSch as bytes and wipes its copy. The only suppression in the JVM code is an
`@SuppressWarnings("unchecked")` on a test helper in `JobExecutionEngineTest` that throws a checked
exception the way Scala code can.

## Formatting

Spotless (`spotless-maven-plugin`, goal `check`, bound to `verify`) runs in every reactor project
with UTF-8 encoding and UNIX line endings:

- **Java**: google-java-format 1.36.1 with `removeUnusedImports`, on `src/main/java/**/*.java`,
  `tests/**/*.java` and `cicd/**/*.java`.
- **Scala**: scalafmt 3.11.5 with [`.scalafmt.conf`](../.scalafmt.conf) (dialect `scala213`,
  `maxColumn` 100, `align.preset = more`, rewrite rules `RedundantBraces`, `RedundantParens` and
  `SortImports`, asterisk docstrings), on `src/main/scala/**/*.scala` and `tests/**/*.scala`.
- **Other files**: trailing whitespace removed and a final newline required for `.gitattributes`,
  `*.md`, `*.xml`, `*.yml`, `*.yaml` and `*.properties` in the project directory, and for
  `config/**/*.xml`, `docs/**/*.css`, `docs/**/*.html`, `docs/**/*.md`, `design/**/*.md`,
  `orchestration/**/*.py`, `tests/**/*.py`, `tests/**/*.properties`, `cicd/**/*.py` and
  `cicd/**/*.sh`.

The patterns are relative to each project's base directory. A module therefore checks its own
sources and POM, and the root project checks the root files, `config/`, `docs/`, `design/`,
`orchestration/`, `tests/` and `cicd/`. Files no pattern matches, such as those under `deploy/`
and `.github/` and the JavaScript test under `tests/`, rely on
[`.editorconfig`](../.editorconfig): UTF-8, LF, a final newline, no trailing whitespace, 4-space
indents, 2-space indents for Java and Scala (as Spotless formats them), tab-indented Makefile
recipes and CRLF for `*.cmd` and `*.bat`, which [`.gitattributes`](../.gitattributes) also checks
out with CRLF (everything else is LF).

`./mvnw spotless:apply` (or `make format`) rewrites the files instead of checking them.

## Checkstyle

maven-checkstyle-plugin 3.6.0 runs the Checkstyle engine pinned through `checkstyle.version`
(14.3.0) as a plugin dependency. The plugin's default engine (9.3) cannot parse Java 21 and 25
syntax such as record patterns, guarded `case ... when` labels and flexible constructor bodies.
`ModernSyntaxFixtureTest` (`tests/jvm/datacraft-common`) keeps that syntax in the build, so an
engine that falls behind fails `verify` on the fixture instead of on the first production class
that uses the syntax.

The rules in [`config/checkstyle/checkstyle.xml`](../config/checkstyle/checkstyle.xml) are
`NewlineAtEndOfFile`, `AvoidStarImport` and `UnusedImports`, plus twelve naming checks:
`PackageName`, `TypeName`, `MethodName`, `MemberName`, `StaticVariableName`, `ConstantName`,
`ParameterName`, `LocalVariableName`, `LocalFinalVariableName`, `CatchParameterName`,
`LambdaParameterName` and `RecordComponentName`. Catch and lambda parameter names explicitly use
`^[a-z][a-zA-Z0-9]*$`; the other checks use Checkstyle's defaults. These rules enforce the existing
Java conventions without moving packages or renaming public contracts.

The `check` goal runs at `verify` over `src/main/java` and the module's test source directory,
including the optional desktop module, prints to the console and fails the build on a violation.
Scala sources are covered by scalac (`-Xlint`, `-Werror`) and scalafmt instead.

## Enforcer

maven-enforcer-plugin runs two executions, both at `validate`:

1. **`enforce-build-environment`** (root, inherited by every module):
   - `requireJavaVersion [25.0.5,)`: "datacraft-lab builds with JDK 25.0.5 or newer and targets
     Java 25 bytecode: 25.0.5 carries the October 2026 security fixes, and Spark 4.2.0 deprecates
     Java 25 releases older than 25.0.3." 25.0.5 is the release of Oracle's Critical Patch Update
     of 2026-10-20; CI's `setup-java` resolves to it or newer, and the builder image runs the
     Temurin release pinned in `deploy/docker/Dockerfile.temurin`. The rule compares a fourth
     version component (`[25.0.4.2,)` rejects 25.0.4.1) and accepts Oracle's five-part versions
     such as 25.0.5.0.3.
   - `requireMavenVersion [3.9.0,)`.
   - `requirePluginVersions` for every plugin up to the `clean`, `deploy` and `site` phases, with
     `LATEST`, `RELEASE` and SNAPSHOT versions banned.
   - `banDuplicatePomDependencyVersions` and `requireNoRepositories` (no POM may declare its own
     repositories).
   - `bannedDependencies`: `jackson-core` older than 2.22.3, which GHSA-p6pp-m3f8-5c89
     (CVE-2026-89407) and GHSA-7hhh-6rmp-j9qf (CVE-2026-89425) affect, and `jackson-databind`
     older than 2.22.4, which GHSA-wv8q-qhhj-9h54 (CVE-2026-91776), GHSA-cxp5-3px4-pw24
     (CVE-2026-91777) and CVE-2026-110879 affect. The last one is named in jackson-databind's
     2.22.4 release notes (#6287, type parameters of polymorphic type ids bypassed the
     `PolymorphicTypeValidator`) and had no GitHub or OSV advisory yet on 2026-10-26, so the
     advisory check could not have reported it. The two artifacts are named explicitly because
     `jackson-annotations` is versioned 2.22, without a patch number, which sorts below 2.22.3
     and would fall under a group-wide ban.
2. **`enforce-module-boundaries`** (each module POM except `datacraft-cli`): the allow-list of
   project modules and the Spark ban described in
   [Module responsibilities](architecture.md#module-responsibilities).

## Testing

### Frameworks and wiring

| Modules | Framework | Runner |
| --- | --- | --- |
| common, config, io, engine, jobs, api | JUnit Jupiter 6.1.3 | maven-surefire-plugin 3.6.1 |
| spark, cli | ScalaTest 3.2.20 | scalatest-maven-plugin 2.2.0; Surefire skipped in the module POM |

- **Surefire** uses `argLine ${test.jvm.args}`, `excludedGroups ${test.excluded.tags}`,
  `failIfNoTests ${surefire.failIfNoTests}` (true), full stack traces (`trimStackTrace` false)
  and the class path (`useModulePath` false).
- **ScalaTest** uses the same `argLine` (`datacraft-spark` prepends `${spark.test.jvm.args}`) and
  `tagsToExclude ${test.excluded.tags}`, writes JUnit XML to `target/surefire-reports` like
  Surefire, and a text report `target/surefire-reports/<artifactId>-scalatest.txt`.
- A module whose JUnit tests all vanish, through a renamed class or a provider mismatch, fails
  instead of passing green (`failIfNoTests`). The ScalaTest modules skip Surefire: they have no
  JUnit classes, and Surefire cannot filter tags without a JUnit engine. An ad-hoc multi-module
  `-Dtest=...` run therefore needs `-Dsurefire.failIfNoTests=false` and
  `-Dsurefire.failIfNoSpecifiedTests=false` for the modules without a matching test.
- scalatest-maven-plugin passes when it finds no suites, and `failIfNoTests` only catches a module
  with zero tests, so CI also enforces per-module floors (see
  [Test inventory and floors](#test-inventory-and-floors)).

### Skipping tests

Two Maven flags skip tests, and both must keep working:

| Flag | Effect | Used by |
| --- | --- | --- |
| `-DskipTests` | compiles the tests, does not run them | `make package`, `build-jar.sh`, `build.ps1` |
| `-Dmaven.test.skip=true` | neither compiles nor runs them | `Dockerfile.build`, whose build context has no `tests/` |

- Surefire follows both flags through the defaults of its own `skip` and `skipTests` parameters,
  so the root configuration sets no `<skip>`. An explicit value there, even one that resolves to
  `false`, replaces the default `${maven.test.skip}`: Surefire then runs in a tree without tests
  and fails the build with "No tests to run!" (`failIfNoTests`). That is how the builder image
  broke on 2026-09-26. The ScalaTest-only modules set a literal `<skip>true</skip>`, which can
  only skip.
- scalatest-maven-plugin reads only `skipTests`. The `maven-test-skip` profile, activated by
  `maven.test.skip=true`, sets that property, so the plugin does not start and warn about a
  missing `target/test-classes`.

### Platform tags instead of skipped tests

Some tests need one platform: symbolic links without privilege, `?` in file names and Hadoop local
writes (which need winutils on Windows) need POSIX; NTFS junctions need Windows. They are tagged
rather than skipped:

- JUnit: `@Tag("posix-only")` and `@Tag("windows-only")`; ScalaTest: the `PosixOnly` tag
  (`posix-only`, defined in `tests/jvm/datacraft-spark/.../FileFixtures.scala`).
- The profiles `windows-host` (activated on the OS family `windows`) and `posix-host` (any other
  family) set `test.excluded.tags` to the other platform's tag, which Surefire (`excludedGroups`)
  and ScalaTest (`tagsToExclude`) exclude. Excluded tests are not reported, so a normal build shows
  no skipped, aborted or canceled tests on either OS, and Linux CI runs every `posix-only` test.
- Each tagged test keeps its own guard, an OS condition (`@EnabledOnOs`, `@DisabledOnOs`) or a
  helper that aborts or cancels on Windows when the precondition is missing, so running it
  directly, for example from an IDE without the profile, still reports why instead of failing.
- `SparkPipelineSpec` also cancels on a host whose JVM cannot open NIO selectors; CI treats a
  canceled Spark suite as a failure (see [CI gates](#ci-gates)).

### Test JVM options

`test.jvm.args` applies to every test JVM:

- `-Djdk.net.unixdomain.tmpdir=${project.build.directory}`: NIO selectors create an AF_UNIX wakeup
  socket in that directory. Some Windows profile TEMP trees cannot host one, which broke the
  `HttpServer` and Spark tests, so the module's build directory is used on every OS.
- `-Djava.util.logging.config.file=${datacraft.root}/tests/jvm/resources/logging.properties`: a
  java.util.logging configuration without handlers. Tests assert the failures they provoke, so the
  expected `ERROR` records are not printed.
- `-Ddatacraft.test.log.level=${datacraft.test.log.level}` (default `off`): the root level of
  `tests/jvm/resources/log4j2-test.properties`, the Log4j 2 configuration of the test JVMs that
  carry Spark. `./mvnw test -Ddatacraft.test.log.level=info` brings Spark's log output back.

`spark.test.jvm.args` (added in `datacraft-spark`) holds the options a JVM that embeds Spark needs:
the `--add-opens` set plus `--sun-misc-unsafe-memory-access=allow`,
`--enable-native-access=ALL-UNNAMED`, `-Dio.netty.tryReflectionSetAccessible=true` and
`-XX:+IgnoreUnrecognizedVMOptions`. They are a subset of the options Spark 4.2's launcher
(`org.apache.spark.launcher.JavaModuleOptions`) applies under `spark-submit`, without
`--add-opens` for `sun.security.action`, which JDK 25 no longer has.

`SftpClientTest` runs against an embedded Apache MINA SSHD server (`sshd-sftp`) on the
selector-based `sshd-mina` transport: the default NIO2 transport raced its executor shutdown
against Windows IOCP completions and printed uncaught errors. SSHD logs through SLF4J, which the
tests bind to `slf4j-nop`.

### Test inventory and floors

Backend floors total 400 on Linux and 379 on Windows. The desktop console has its own platform
floors and a separate set of 12 end-to-end cases that require running backends.
[`cicd/build/check_test_counts.py`](../cicd/build/check_test_counts.py) reads each module's
`target/surefire-reports/TEST-*.xml`, counts executed tests (skipped, aborted and canceled ones do
not count) and fails when a module is below its floor. Floors are minimums: adding tests needs no
change, removing tests needs a lower floor in the same commit. A test in `tests/ci` checks that
the script's module map matches the POM's `<modules>`. The desktop console, outside the default reactor,
is checked with `--project desktop` against floors of 392 on Linux and 398 on Windows; Windows
additionally exercises three real native accessibility lifecycle and property contracts, the
colour of the title bar and the clean-up of test folders whose files another process has open.
The Compose rehearsal restores the single scheduled run first. It then runs a clean desktop
`e2e` suite under D-Bus and Xvfb against the deployed services. `--project desktop-compose` requires
at least twelve executed tests and rejects skips. The scheduler stages the test resources on the
disposable volume. The API keeps its read-only mount. Both CSV cases check the source digest.

The same disposable PostgreSQL 18 instance hosts a separate UTF-8 `datacraft` test database.
The Compose rehearsal installs V002, rolls back, seeds V001, checks upgrade, replay and downgrade
with that row and migrates again. It runs `tests/smoke/postgres_contract.sql` inside a rollback
and requires an empty snapshot table afterwards. Only then does it import a real observation
from the HTTP engine following the desktop run and require a positive success count.

| Module | Linux executes (CI floor) | Windows executes (Windows floor) | Tagged for the other OS |
| --- | --- | --- | --- |
| `datacraft-common` | 10 | 10 | none |
| `datacraft-config` | 14 | 14 | none |
| `datacraft-io` | 65 | 67 | 7 `windows-only`, 5 `posix-only` |
| `datacraft-engine` | 34 | 34 | none |
| `datacraft-jobs` | 91 | 89 | 2 `posix-only` |
| `datacraft-spark` | 111 | 90 | 21 `posix-only` |
| `datacraft-api` | 42 | 42 | none |
| `datacraft-cli` | 33 | 33 | none |
| Total | 400 | 379 | |

The script keeps a set of floors per platform, because each platform excludes the other's tagged
tests: `--platform` names the platform that ran the tests and defaults to the one the script runs
on. CI therefore checks the Linux floors, and the same command on a Windows workstation checks
the Windows ones, where it used to report two modules below their Linux floors. On a runner a
passing check also records the counts as a notice annotation (see [CI gates](#ci-gates)).

### Python and Node suites

The inventory is 307 cases: 71 deployment, 176 CI/CD, 7 design, 16 documentation, 31 DAG/path and
six calculator cases. Platform requirements determine which cases execute; an inventory is not a
record of a passing run.

| Suite | Location | Needs | Runs in |
| --- | --- | --- | --- |
| DAG contracts | `tests/orchestration` | Airflow 3.4.1 and providers | CI test `airflow`; `make dags` |
| Real pipelines | `tests/smoke/airflow_runtime_smoke.py` | Airflow 3.4.1, pyspark 4.2.0, the jar | CI test `airflow` and build `images` |
| Images and stacks | `cicd/images/smoke-images.sh`, `cicd/images/smoke-compose.sh`, `cicd/images/smoke-swarm.sh` (pipeline steps, not test suites) | Docker; `smoke-compose.sh` and `smoke-swarm.sh` refuse to run outside CI | CI build `images` |
| Deployment scripts and templates | `tests/deploy` | Python standard library | CI `scripts`; `make test-scripts` |
| CI/CD scripts, workflow structure and build settings | `tests/ci` | Python standard library; Bash for the tests that run a `cicd/` shell script (skipped on Windows) | CI `scripts`; `make test-scripts` |
| Documentation consistency | `tests/docs/test_docs_consistency.py` | Python standard library | CI `scripts`; `make test-scripts` |
| Cost calculator | `tests/docs/cloud-costs.test.cjs` | Node | CI `scripts`; `make test-scripts` |
| Desktop console | `tests/jvm/datacraft-desktop` (run by `desktop/pom.xml`), `cicd/desktop/package_desktop.py` (a pipeline step) | JDK 25 and a display (Xvfb on Linux) | CI test `desktop`, build `app-image` and `installer` |
| Design tokens | `tests/design` (`design/ui/build.py`: generated themes current, base.css on the scales, readable state pairs) | Python 3.12+, standard library | CI check `lint` (`--check`) and test `scripts`; `make design` |
| Installer and release | `tests/ci/test_installer.py`, `tests/ci/test_versioning.py` (installer source, fixture layout, version source, deploy gate) | Python 3.12+; the lifecycle itself needs Windows and Inno Setup | CI test `scripts`; build `installer` runs `verify_install.py` |

## Packaging

Every module jar gets the default Implementation and Specification manifest entries from
maven-jar-plugin. `datacraft-cli` also runs maven-shade-plugin at `package` and produces the
executable fat jar `modules/interfaces/datacraft-cli/target/datacraft-cli.jar` (`finalName`
`datacraft-cli`, no dependency-reduced POM):

- **Manifest**: each dependency's `META-INF/MANIFEST.MF` is filtered out, so the manifest is the
  module's own plus the entries the `ManifestResourceTransformer` sets: `Main-Class`
  (`com.example.datacraft.cli.Runner`), `Multi-Release: true`, `Implementation-Title`,
  `Implementation-Version` and `Build-Jdk-Spec`. `Multi-Release` keeps the `META-INF/versions`
  classes of multi-release dependencies (JSch's Ed25519, X25519 and ML-KEM support, Jackson)
  active.
- **Module descriptors and signatures**: `module-info.class` and
  `META-INF/versions/*/module-info.class` are excluded, because a dependency's module descriptor
  must not describe the fat jar; so are signature files (`META-INF/*.SF`, `*.DSA`, `*.RSA`).
- **Notices and licenses**: the `ApacheNoticeResourceTransformer` merges the dependencies'
  `META-INF/NOTICE` files (jackson-core's adds third-party notices), and the byte-identical Apache
  License 2.0 texts of `jackson-core` and `jackson-databind` are excluded so that
  `jackson-annotations`' copy is the one `META-INF/LICENSE`.
- **Service files** are merged by the `ServicesResourceTransformer`, and `reference.conf` files are
  appended.

Spark is `provided`, so the jar is about 9 MB. The `bundled-spark` profile sets `spark.scope` to
`compile` and produces a large self-contained jar with the same shade configuration, meant for
laptop experiments without `spark-submit`. CI checks the shaded jar in the `build` job (see
[CI gates](#ci-gates)).

## Maven Wrapper and entry points

- The Apache Maven Wrapper 3.3.4 is script-only (`distributionType=only-script`): the repository
  commits `mvnw`, `mvnw.cmd` and `.mvn/wrapper/maven-wrapper.properties`, and no
  `maven-wrapper.jar`. The scripts download Maven 3.10.0 (`bin.zip`) and verify it against
  `distributionSha256Sum`; a mismatch stops with "Failed to validate Maven distribution SHA-256".
  The pinned value was computed from a download whose SHA-512 matched the one published on both
  Maven Central and downloads.apache.org.
- The wrapper gate caches the original ZIP on hosted CI with
  [actions/cache v6.1.0](https://github.com/actions/cache/releases/tag/v6.1.0) keyed on the
  Wrapper properties. On a miss it fetches the pinned HTTPS Central URL with bounded transport
  retries. Only a confirmed HTTP 429 after those retries permits the same ZIP from the
  [Apache archive](https://archive.apache.org/dist/maven/maven-3/). Every source, including
  a cache hit, must pass the pinned SHA-256 before serving just that file over loopback to
  two unmodified Wrapper runs with separate empty homes. A wrong pin must fail on the Wrapper
  diagnostic. The correct pin must launch the expected Maven version. The ordinary build
  continues to use the repository URL and the normal Maven cache.
- The check runs only when the distribution is downloaded, that is when `MAVEN_USER_HOME`
  (default `~/.m2`) has no matching `wrapper/dists` entry; an existing one is reused. On Linux and
  macOS the script needs `unzip`: without it the script downloads the `.tar.gz`, whose checksum
  does not match the pinned zip, and stops with the same error. `mvnw.cmd` runs its download and
  checksum logic in `powershell.exe`.
- [`.mvn/jvm.config`](../.mvn/jvm.config) passes `--enable-native-access=ALL-UNNAMED` and
  `--sun-misc-unsafe-memory-access=allow` to the JVM that runs Maven. Without them, JDK 25 prints a
  warning when code calls restricted native methods or the memory-access methods of
  `sun.misc.Unsafe`, and code running inside the Maven JVM does so (Spotless and the zinc compiler
  of scala-maven-plugin use `sun.misc.Unsafe`). Forked test JVMs do not read this file; they get
  their options from the test properties above.
- [`.mvn/maven.config`](../.mvn/maven.config) holds one option for every Maven run of this build,
  `-Daether.remoteRepositoryFilter.prefixes.resolvePrefixFiles=false`. Maven 3.10 brings Resolver
  2, which by default asks every remote repository it meets for a prefix file, including the
  repositories that only a dependency's POM names. On this build that meant requests to half a
  dozen third-party hosts on each online build, and a `[WARNING]` whenever one of them was
  unreachable or, like `maven.java.net`, served an expired certificate, so a clean build depended
  on servers the project does not use. With the option Maven resolves as 3.9 did. Both versions
  compute the same class path, in the same order, for every module.
- The builder image `deploy/docker/Dockerfile.build` starts from `datacraft/maven`: the official
  `maven:3.10.0-eclipse-temurin-25` image (the wrapper's Maven version) with the pinned Temurin JDK
  of `deploy/docker/Dockerfile.temurin`. `build-images.sh` names the official image, and a test in
  `tests/deploy` keeps its Maven version equal to the wrapper's, and another one requires
  the image to copy `.mvn/` before its first Maven run, so the option above applies there too. The
  dependencies live in a cache mount of BuildKit (`datacraft-maven`) and in no layer. It
  builds from the Docker build context, not from the checkout:
  `cicd/build/check-image-build.sh` runs its Maven command in a copy of that context.
- The [`Makefile`](../Makefile) targets call `./mvnw` (`make MVN=mvn ...` switches to a Maven on
  `PATH`), and `deploy/scripts/build-jar.sh` and `build.ps1` prefer the wrapper over a Maven on
  `PATH`.

## Python type checking

[`pyrightconfig.json`](../pyrightconfig.json) type-checks the Python in `orchestration/`, `deploy/`,
`tests/` and `cicd/` (excluding `__pycache__` and `target`) in pyright's `standard` mode, as Python
3.12 on Linux as the shared-script baseline; this does not replace Windows runtime tests.
Airflow, its providers, paramiko, pyspark and
packaging exist only in the Airflow environment, so the execution environments for
`orchestration/airflow/dags`, `tests/orchestration`, `tests/smoke` (which see the DAG helpers
through `extraPaths`) and `cicd/airflow` do not report missing imports; CI's test-stage `airflow` job exercises
those imports with Airflow installed.

CI's `scripts` job runs `npx --yes pyright@1.1.414 --warnings`, and `make typecheck` runs the same
command (the `PYRIGHT` variable). Without `--warnings` pyright exits 0 when it reports only
warnings; with it, any error or warning fails the gate, so the Python code is held at zero
diagnostics.

## CI gates

The pipeline is one entry, [`cicd.yml`](../.github/workflows/cicd.yml), that calls four reusable
stage workflows in order: [`check.yml`](../.github/workflows/check.yml) (pins, advisories, the
Temurin pin, shell scripts, Python types, the design tokens, the version source, the stack files),
[`test.yml`](../.github/workflows/test.yml) (backend, airflow, scripts, desktop),
[`build.yml`](../.github/workflows/build.yml) (images, the Linux app image, the Windows installer
and its lifecycle) and [`deploy.yml`](../.github/workflows/deploy.yml) (a publication placeholder,
only on a manual run of `main` with the version entered). The stages have no triggers of their own;
`needs` stops the run at the first stage that fails, and the Monday schedule runs the check stage
alone. GitHub reads workflows only from `.github/workflows`, so the files stay there, but they only
orchestrate: triggers, permissions, runners, toolchain setup (the pinned actions) and job order.
Every step runs one command: a script in `cicd/`, grouped by the stage and job that run it
(`release/`, `build/`, `airflow/`, `lint/`, `stacks/`, `security/`, `images/`, `desktop/`, with
shared helpers in `cicd/lib.sh`), a test entry point in `tests/`, the root `build.bat`, or a single
tool (`./mvnw -B -ntp verify`, pyright, a clean-up `rm`). The
scripts therefore run and can be reviewed outside GitHub Actions. The shell scripts report through
`fail` in `cicd/lib.sh`: an `::error::` annotation on a runner, standard error elsewhere; the
Python checks print `::error::` lines on standard output everywhere.

A job log can be read only with access to the repository, whereas the annotations of a run are
public (`GET /repos/{owner}/{repo}/check-runs/{job id}/annotations`). The pipeline therefore puts
what a reader needs into annotations:

- **Failures.** The workflow sets `defaults.run.shell` to `python3 -B cicd/step.py bash -e {0}`, so
  every `run:` step goes through [`cicd/step.py`](../cicd/step.py). It runs the step with
  `bash -e`, the shell the runner would use anyway, passes the output through unchanged and keeps
  the exit status. After the command exits, the wrapper drains output for two seconds at most,
  even if a background process keeps the pipe open. POSIX waits for readable descriptors; Windows
  uses nonblocking pipes, which require Python 3.12 or newer. It does not terminate background
  processes or leave a reader thread behind. The Windows jobs (the desktop matrix and the installer)
  select Python 3.13 after checkout and before their first wrapped command. No step may set a
  `working-directory`, because the wrapper is named relative to the checkout.
  When the step fails on a runner it adds one `::error` annotation: the job and
  the step's command in the title, and in the message the first lines that name a failure (Maven
  and Docker errors, failed JUnit, ScalaTest and unittest tests, exception headers) followed by
  the last 30 lines of output, within the 4096 characters the runner keeps. Without it, a failed
  step left only "Process completed with exit code 1.", which is all the two failed runs of
  2026-09-26 showed. The script is part of the checkout, so the checkout is the first step of
  every job; `tests/ci/test_workflow.py` requires both.
- **The state behind a failure.** A stack that failed is removed before the step ends, so the smoke
  scripts first collect what explains it: `diagnose TITLE COMMAND...` in `cicd/lib.sh` prints a
  command's output as a named group of the log (`::group::` and `::endgroup::`, which the runner
  folds), and `cicd/step.py` repeats the last eight groups of a failed step as annotations of
  their own, each under its title and within its own 4096 characters. `smoke-compose.sh` reports
  the log of each service, the Airflow task logs and the container states this way, and
  `smoke-swarm.sh` the log of each service, the tasks and the services. The lines of
  a group stay out of the step's own annotation, which therefore shows what the step printed
  before it failed; the teardown itself prints nothing. Eight groups, the step's annotation and
  the one from `fail` are the ten error annotations a runner keeps for a step.
- **Messages that span lines.** `fail` escapes `%`, CR and LF, so a message with a line break stays
  one annotation instead of ending at the first line.
- **Evidence of a passing run.** `notice` in `cicd/lib.sh` records what a check established:
  `check_test_counts.py` the number of tests each module executed (the desktop console's in its own job), `smoke-images.sh` the Java
  runtime of the images and what was verified, `smoke-compose.sh` the stack checks,
  `smoke-swarm.sh` what the rehearsal covered and how long the upgrade took. Outside a
  runner the same text is ordinary output.
[`tests/ci/test_workflow.py`](../tests/ci/test_workflow.py) keeps the split: a `run:` step must be
a single command (no block scalar and no shell operator such as `&&`, `||`, `;` or `|`), the
scripts the workflow and the Makefile name must exist, every file in `cicd/` must be used by the
workflow or by another `cicd/` script (a mention in a comment does not count), tests stay out of
`cicd/`, and a shell script outside `cicd/` and `deploy/scripts/` fails the test.

`cicd/` holds what a pipeline job runs, `tests/` the suites a test runner or a developer runs, and
`deploy/scripts/` what an operator runs on the host; the image smoke test in `cicd/images` calls
the operator's `build-images.sh`, and nothing under `deploy/` depends on `cicd/`.

The workflow runs on pushes and pull requests to `main` and on demand, with read-only repository
permissions; a newer run on the same ref cancels the older one. Jobs run on `ubuntu-24.04`, with
an additional `windows-2025` desktop matrix leg. All 20 action references are pinned to a full commit SHA with
the release in a comment: `checkout` v7.0.1,
`setup-java` v6.1.0, `setup-python` v7.1.0, `setup-node` v7.1.0, `upload-artifact` v7.0.2 and
`download-artifact` v8.0.2. The `scripts` job fails on any `uses` that is not written as
`uses: owner/repo@<40-character SHA> # vX.Y.Z` or does not name a local `./` action
(`cicd/lint/check-actions-pinned.sh`). The check reads lines, not YAML, so it also fails on
anything it could misread: another spelling of the key (flow style, a quoted or explicit key, the
value on the next line), a `uses:` in a comment, which may be the continuation of a quoted scalar,
and a key it cannot read (an escape in a quoted key, an alias as a key).

`setup-java` sets `check-latest: true` wherever the build runs: the build enforces a JDK patch
floor, and without it the action would use the Temurin 25 preinstalled on the runner image even when
a newer release exists. The longest jobs, the images and the Windows installer, are in the build
stage, which starts only once the check and test stages have passed.

| Job | What it gates |
| --- | --- |
| test `backend`: JDK 25 verify and jar checks | Temurin 25; `cicd/build/check-maven-wrapper.sh`: the wrapper must refuse a Maven download with a wrong SHA-256 (a copy with a zeroed `distributionSha256Sum` and an empty `MAVEN_USER_HOME`), and no `maven-wrapper.jar` may be committed; `./mvnw -B -ntp verify`; the test floors (`cicd/build/check_test_counts.py`); `cicd/build/check-spark-suite.sh`: the Spark suite must have run `SparkPipelineSpec` with `canceled 0`; the jar and exit-code checks and the build-context check below. |
| test `airflow`: contracts and real pipelines (3.4.1) | Python 3.13, the version the `apache/airflow:slim-3.4.1` image runs; `cicd/airflow/install-airflow.sh`: `apache-airflow==3.4.1` and the providers under the official `constraints-3.4.1` file for the running Python (the script derives the version, as `Dockerfile.airflow` does, and a test in `tests/docs` keeps it from being fixed), `pip check`, then pyspark 4.2.0, then the fixed releases of `orchestration/airflow/security-overrides.txt` over the constrained ones and `pip check` again; `cicd/airflow/check_security_floor.py`: apache-airflow and core 3.4.1, FAB provider 3.12.0 and every release of the overrides file at least; `tests/orchestration`; `tests/smoke/airflow_runtime_smoke.py` against the jar built by `build`, with pyspark 4.2.0's `spark-submit`. |
| check `security` and `lint`, test `scripts` | `cicd/lint/check-actions-pinned.sh`; Python 3.13 and Node 24; `cicd/lint/install-shellcheck.sh`: ShellCheck 0.11.0 from the PyPI package `shellcheck-py`, so the result does not depend on the runner image; `cicd/lint/check-shell-scripts.sh`: `bash -n` and ShellCheck on every `*.sh` git knows (tracked or not yet ignored), with sourced files followed and every finding fatal; `tests/deploy`, `tests/ci` and `tests/docs`; `node --test tests/docs/cloud-costs.test.cjs`; pyright 1.1.414 with `--warnings`. |
| test `desktop` and build `app-image`: Desktop console (JavaFX 25) | A Windows 2025 / Ubuntu 24.04 matrix with Temurin 25 and explicitly selected Python 3.13 (Linux uses a private D-Bus session and Xvfb). `./mvnw -B -ntp -Pdesktop -pl :datacraft-desktop -am verify` runs the parent and desktop gates, including external test formatting, both UI themes and a window that never freezes. A version/hash-locked JavaFX accessibility patch is shared by tests, development launch and jlink; Windows also checks real retained UIA text ranges. `cicd/build/check_test_counts.py --project desktop` requires the executed tests of its floors above; the packaging below runs in the build stage's `app-image` job on Linux and inside `build.bat` on Windows. `cicd/desktop/package_desktop.py` trains AOT on all views/themes, then checks actual cache use and clean diagnostics on all 24 fresh/reused starts and times them (decision 26). UI snapshots and every startup sample are retained as separate platform artifacts. |
| check `lint`: Compose / Swarm file validation | `cicd/stacks/check-stack-files.sh`: `docker compose config` and `docker stack config` with test-only secrets; for each required secret, the API token and for the stack the Redis password included, interpolation must fail when it is missing (for the Compose file's database password, whose placeholder the copied `.env` carries, from a copy of that file without the line). Nothing is built or deployed; the script refuses to run while `deploy/compose/.env` exists, because it writes that file from `.env.example`. |
| build `images`: Build and smoke-test runtime images | Runs after the check and test stages. `cicd/images/smoke-images.sh`: builds the images, the optional `datacraft/spark` among them; the build context must exclude `.env` and `backups/`; no image of this project may be left but the three runtime ones, and these run the Temurin release pinned in `Dockerfile.temurin`, at least 25.0.5; the Spark image converts and counts a file inside its data directory as its non-root user and refuses an output outside it; the API image refuses to start without `DATACRAFT_API_TOKEN`, and with one its own health check passes and it answers 401 to a `/jobs` request without or with a wrong token; it runs as non-root, cannot modify its jar and answers `spark-version` with HTTP 500 FAILED; `pip check` and `cicd/airflow/check_security_floor.py` inside the Airflow image; a fresh data volume is writable by an Airflow task and read-only for the API; the one-shot initializer, started as both stacks start it, migrates a database and creates the admin under `AIRFLOW_UID=1000`; the real pipelines inside the image, a GBK file converted with `encoding=GBK` among them, and SFTP refusal with checks disabled or a mismatched key followed by recovery with the correct pin. `cicd/images/smoke-compose.sh`: the full Compose stack with generated secrets, the generated API token opening `datacraft-api` on its loopback port, all three image-baked DAGs registered, a triggered `datacraft_engine_jobs` run through the scheduler and LocalExecutor, `deploy/scripts/health-check.sh` naming only the missing backup before one and nothing after it, and the backup that `deploy/scripts/backup.sh` writes, its dump restored into a separate database that must contain the successful run; a failure reports the service logs, the task logs and the container states before the stack is removed. `cicd/images/smoke-swarm.sh`: the Swarm stack on a swarm of one node, deployed from a loopback registry by `swarm-deploy.sh`, `airflow-init.sh` and `swarm-check.sh`; every long-running service running its current tasks (healthy where it has a health check); `datacraft-api` without a published port, answering its token only on the overlay network; the generated admin signing in through the routing mesh; the data volume writable for a worker and read-only for the API; a `datacraft_engine_jobs` run through Redis and a Celery worker; then an upgrade to a second tag, which must run the initializer again, replace every Airflow task, keep the earlier run and run the DAG again. When it ends it leaves the swarm and removes the stack, its volumes, the registry and the image names it created, and it fails when a volume stays behind. It does not cover more than one node; two nodes were tried once by hand (decision 14). |
| build `installer`: Windows Setup.exe lifecycle | Windows 2025 with Temurin 25 and Python 3.13. `cicd/desktop/prepare_inno.py` unpacks Inno Setup 6.7.4 after checking its SHA-256. `build.bat` (the developer's entry point) runs a clean desktop package, `package_desktop.py` with its 24 timed starts and `build_installer.py`, which compiles `deploy/windows/installer.iss` with the version source's version, the app image, its icon and the reviewed Chinese messages into `dist/Setup.exe`. `cicd/desktop/verify_install.py` then installs it silently into the default folder (uninstall key, Start menu shortcut, launcher, jar and runtime), starts the installed app, requires Setup to refuse while the app holds its mutex, repairs, rejects malformed and simulated higher registrations, uninstalls (folder, shortcut and key gone, the data folder kept), installs into a chosen folder with a desktop shortcut and uninstalls again. The hosted runner rebuilds a pinned historical rehearsal with its own entry point, which only measures its start-up. It tests a numeric upgrade, downgrade refusal and, after uninstalling the higher build, reinstallation of the candidate with the retained marker. A second home is created in the retired settings UI and restored from a verified copy. Windows UI Automation checks the active connection, dark theme and Activity in the candidate. SQLite must preserve the original profile and save event with no credentials. `cicd/desktop/release.py outputs` rehashes the installer, checks its sidecar and lifecycle evidence and names the artifact and its SHA-256, which are uploaded with the lifecycle report. |
| deploy `publish` | Only on a manual run of `main` whose `deploy-version` passed `cicd/release/deploy.py request` (branch, version source, free tag). `cicd/release/deploy.py publish` validates the branch, the installer version and release metadata and writes the run summary; the publication target is not decided, so it publishes and tags nothing. |

Checks of the shaded jar in the test stage's `backend` job:

- `cicd/build/smoke-cli-jar.sh`: `list-jobs`, `echo` and `noop` run under plain `java -jar`, which
  proves the jar is runnable and that these commands need no Spark; `csv-profile` with
  `expectedRows=2` and `file-checksum` with the file's `sha256sum` succeed on a sample CSV, and
  `csv-profile` with `expectedRows=3` exits 1. The `csv-quality` checks cover a passing file,
  a threshold failure that exits 1, and explicit tolerances that accept the same input.
- `cicd/build/check-jar-contents.sh`: the manifest contains `Multi-Release: true`, no entry is a
  `module-info.class`, and [`JschAlgorithmsProbe.java`](../cicd/build/JschAlgorithmsProbe.java),
  run from the jar, signs and verifies with Ed25519 and initialises X25519 key agreement; the
  bundled `jackson-core` and `jackson-databind` versions equal `jackson.version` in `pom.xml`.
- `cicd/build/check-cli-exit-codes.sh`: `spark-version` under plain `java -jar` exits 1 and still
  writes a FAILED `--result-file`; an unknown command, a malformed `--param` and a missing
  `--config` exit 2; none of them may end with an uncaught exception.

The build-context check, also in the `backend` job:

- `docker build` sends only the build context, the checkout minus what `.dockerignore` excludes,
  so the builder image compiles a tree that `./mvnw verify` never sees: no `tests/`, `docs/`,
  `design/` or `cicd/`.
- `cicd/build/check-image-build.sh` copies that context with
  [`docker_context.py`](../cicd/build/docker_context.py), which applies `.dockerignore` with the
  rules of Docker's pattern matcher, reads the Maven arguments from `Dockerfile.build` itself,
  runs them in the copy (offline, from the local Maven repository that `verify` filled) and
  requires the jar.
- A build that only works with the full checkout therefore fails in `backend`, with Maven's own
  error, instead of inside the image build of the build stage's `images` job. It needs no Docker, so it
  also runs on a workstation without one.
- [`tests/deploy/test_dockerignore.py`](../tests/deploy/test_dockerignore.py) uses the same
  matcher and requires every path a Dockerfile copies from the context to exist in it;
  [`tests/ci/test_docker_context.py`](../tests/ci/test_docker_context.py) tests the copy and
  the argument parsing.

On failure the job uploads the test reports; on success it shares the verified jar with the
`airflow` job for one day.

### Advisory check

Pinning every version keeps the build reproducible, and also keeps a version in place after an
advisory is published for it. The check stage therefore runs
[`cicd/security/check_advisories.py`](../cicd/security/check_advisories.py) on every push and pull
request and every Monday, so a changed pin is checked at once and a new advisory for an untouched pin
within a week:

- It reads the pins from the files that hold them: the dependencies the root POM manages (the
  Jackson BOM stands for `jackson-core` and `jackson-databind`), the ones the desktop console's
  `desktop/pom.xml` pins itself (`javafx-controls`, with the `javafx-base` and `javafx-graphics`
  modules it brings at its version, and `sqlite-jdbc`; its versionless dependencies are the root
  POM's), `apache-airflow` and `pyspark`
  from `install-airflow.sh`, the FAB provider floor from `check_security_floor.py`, the fixed
  releases of `orchestration/airflow/security-overrides.txt`, `shellcheck-py`,
  `pyright` from the Makefile, and every action at the release its pinned commit is commented
  with. `apache-airflow` is a meta-package that installs `apache-airflow-core` at its own version,
  and advisories are filed against either, so the core is asked about as well. A file in which
  no pin is found is an error, so a reworded pin cannot drop out unnoticed.
- It asks [OSV](https://osv.dev) about each pin and reads an answer that comes in pages to its
  last page. OSV matches versions itself for Maven, PyPI and npm; for GitHub Actions it only
  lists advisories, under the repository's name in lower case, so the script asks by that name
  and evaluates the version ranges the way the OSV schema describes. That needs the release the
  commit belongs to, which is why `check-actions-pinned.sh` and this check both reject a comment
  such as `# v7`: a major tag moves.
- Exit status 0 means no pin has an advisory, 1 that one has (one `::error::` line per pin, with
  links), and 2 that OSV could not be asked, so a check that did not run never counts as a pass.

It does not see transitive dependencies, which Spark and the Airflow constraints file pin, or the
base images. The Java of the images is not taken from a base image but pinned in
`deploy/docker/Dockerfile.temurin`, and a second step of the same workflow,
[`cicd/security/check_temurin.py`](../cicd/security/check_temurin.py), asks Adoptium about it: a
newer Temurin 25 GA release fails the run, and so does a pinned checksum that differs from the
one Adoptium publishes for the archive (BuildKit would refuse that archive anyway). It exits 2
when Adoptium could not be asked, and runs even when the OSV step failed. No bot opens pull
requests: a failed scheduled run is the signal, and the fix is an ordinary commit that raises the
pin (decision 13 in [decisions.md](decisions.md)).

### Build inputs and evidence

The backend test and hosted image jobs key the Maven cache on the same backend inputs,
separate from the desktop. Only an opted-in hosted worker supplies the dependency repository
to the builder. The ordinary build starts with an empty seed. The builder still packages the
current source, and no local Maven settings are copied. A completed Windows lifecycle report,
UTF-8 log output and a successful upload are separate pieces of evidence. Verify the downloaded
installer against both the accompanying digest and the lifecycle report for the same attempt.

## Zero-warning policy

A warning is fixed at its cause, made fatal or, when a third-party tool emits it, removed by
configuration, so a new one stands out. What produces warnings, and how each source is kept at
zero:

| Source | Handling | Enforced by |
| --- | --- | --- |
| javac | `-Xlint:all`, `failOnWarning` | the build fails |
| scalac | `-deprecation -feature -unchecked -Xlint -Werror` | the build fails |
| Formatting and imports | Spotless `check`, Checkstyle | the build fails |
| Build environment, plugin versions, dependencies | Enforcer rules | the build fails, including on a JDK older than 25.0.5 |
| Shading | manifests filtered, NOTICE merged, one LICENSE, services merged, no `module-info.class` | configuration; CI checks the manifest and `module-info.class` |
| JVM warnings in the Maven JVM | `.mvn/jvm.config` | configuration |
| Resolver warnings about third-party repositories | prefix discovery switched off in `.mvn/maven.config` | configuration; a test in `tests/deploy` keeps the option and the builder image's copy of `.mvn/` |
| JVM warnings in Spark test JVMs | `spark.test.jvm.args` | configuration |
| Log noise from provoked failures | handler-less java.util.logging, Log4j 2 level `off`, `slf4j-nop`, the MINA transport for the SFTP test server | configuration |
| Skipped and canceled tests | platform tags and host profiles | CI counts executed tests only and fails a canceled Spark suite |
| Python | pyright configuration | CI and `make typecheck` fail on any pyright error or warning (`--warnings`) |
| Shell | ShellCheck 0.11.0 over every shell script git knows, following sourced files; every finding fails, style notes included | CI (`cicd/lint/install-shellcheck.sh` installs that release); `make lint` |
| Pipeline logic | a `run:` step is one command; logic lives in `cicd/`; every step runs through `cicd/step.py` | `tests/ci/test_workflow.py` |

A clean `./mvnw verify` on JDK 25.0.5 prints no Maven or JVM warning at all.

## Related documents

- [architecture.md](architecture.md): modules, boundaries and the runtime model.
- [decisions.md](decisions.md): why the build baseline and the test layout look like this.
- [Development guide](../docs/guides/development.md): building and testing day to day.
