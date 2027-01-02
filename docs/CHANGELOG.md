# Changelog

The changes to datacraft-lab and its desktop console 数艺工坊 that matter to the people who use
them, per product version. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/);
versions are the three numbers MAJOR.MINOR.PATCH of [Semantic Versioning](https://semver.org/spec/v2.0.0.html)
without a pre-release suffix. The version has one source, the `revision` of the root `pom.xml`; how
it changes and who reads it is in [Versioning](versioning.md). Round-by-round engineering evidence
stays in the [desktop loop log](desktop/loop/log.md) and the dated review reports.

## [Unreleased]

## [0.1.3] - Unreleased

Development candidate aligned with DataChain Ark. No tag or public release. Higher-numbered
rehearsals were not releases. Windows blocks in-place downgrades; see the
[migration procedure](versioning.md) before switching an existing installation.

### Added

- One job contract for the CLI, the HTTP API and Airflow: Spark jobs (`spark-version`,
  `csv-to-parquet`, `row-count`), plain-JVM jobs for small files (`csv-profile`, `csv-quality`,
  `file-checksum`) and the built-in `echo` and `noop`, all in the shaded `datacraft-cli.jar`, whose
  usage header names this version.
- The engine API (`serve-api`): `GET /health`, the job catalogue and synchronous runs behind a bearer
  token, and `GET /status` with the engine's version, uptime, runs in progress and run counters.
- Three Airflow 3.4.1 DAGs that run the same jar, Docker Compose for one host and a Docker Swarm stack
  for two or more hosts, with backups and upgrades.
- 数艺工坊, the desktop console: overview, jobs, pipelines, the new 监控 view (alerts, the engine's
  load and counters, Airflow's components, latency and availability of both backends, running tasks,
  pools, DAG import errors) with an alert count beside its name, activity, and settings with the
  versions in use. One running copy per data folder: a second start brings the window forward. Settings and
  caches stay in `~/.datacraft`.
- A Windows installer, `Setup.exe` from `build.bat`: a machine-wide install with a Chinese wizard into
  `C:\Program Files\DatacraftLab` or a chosen folder, the name 数艺工坊 in the Start menu and in
  Installed apps, repair by running it again, refusal to downgrade and to run while 数艺工坊 is open,
  and an uninstall that keeps `~/.datacraft`. `run.bat` starts the console from the sources.
- The UI design baseline in `design/ui`: one token file from which the desktop themes are generated,
  a browsable prototype of every view, and the screen and component specifications.
- One CI/CD entry, `cicd.yml`, running check, test and build on every push and pull request, and a
  deploy stage only when an operator runs it on `main` with this version (publication not configured
  yet).
- Desktop action controls now have short, paint-only press feedback. Reduced motion keeps the
  immediate state change without animation and leaves keyboard focus and hit areas unchanged.
- The Airflow image and CI now require Airflow and core 3.4.1 with FAB 3.12.0 for connection
  redaction. See the [security and migration notes](guides/airflow.md#security-fixes-over-the-constraints).
  Desktop tests retain 3.3.2 REST fixtures, including the human-input state.
- A clock correction can make the diagnostic process age negative. The packager still detects
  the first frame and times every launch with the parent's monotonic clock.

- The optional [PostgreSQL snapshot service](guides/postgresql.md) separates `core.engine_snapshot`
  and `meta.schema_history` in the `datacraft` database. V002 preserves V001 rows and includes
  rollback. Upgrade SQL clients together. Local and production connections use separate settings.
  The desktop keeps its local SQLite store and requires no database connection.
- Settings displays separate run and activity counts. Ctrl+R refreshes them without changing
  connection drafts. Usage covers managed files only. Empty or unreadable caches cannot be cleared.
  The directory preview reveals the full path on focus or hover.
- `deploy/scripts/swarm-check.sh` waits until every long-running service of the Swarm stack has run
  the tasks of its current configuration for a minute, and names the services that do not with
  Docker's reason.
- `deploy/scripts/backup.sh` backs up the metadata database and the data volume of a Compose or Swarm
  deployment. Only a backup that was read back gets its final name, and
  `DATACRAFT_BACKUP_KEEP_DAYS` removes old ones after a success. The deployment guide has the steps
  to restore one and to go back after an upgrade.
- `deploy/scripts/clean-history.sh DAYS` deletes the run records and task logs of a deployment that
  are older than DAYS; neither was ever removed before, so both grew without end.
- `deploy/scripts/health-check.sh` says whether a running Compose or Swarm deployment needs attention,
  and why: a service that is down, little free space, no recent backup, a DAG whose latest run failed
  or one that cannot be loaded. The deployment guide shows how cron sends the answer to an alert
  address; nothing did so before.
- Every image names the commit it was built from in `org.opencontainers.image.revision`.
- The deployment guide shows how to put Airflow behind a TLS gateway, rotate every secret, move files
  into and out of the data volume and reach the engine API of a Swarm. The recovery of a lost host was
  rehearsed on a whole Compose deployment.

### Changed

- 数艺工坊 has a new look and a new way around. The six views are tabs at the top of the window
  (click, Ctrl+1 to Ctrl+6 or the arrow keys) instead of a side panel; the icon and the name appear
  once, in the window's title bar, which takes the colour of the page. The connection with the state
  of both backends sits at the top right. Every control was redrawn to one flat style: quiet fills,
  one height, one set of corners, ink for the current view and the one main action.
- Texts are shorter and say one thing one way: 还没有运行 for nothing yet, 读取失败 for a failed read,
  未更新 for old data, 仅部分 for an incomplete list.
- The design prototype takes the same product version as the desktop from the root POM.
- The Windows gate checks both a retained profile and a separate backup created by the
  historical desktop. Installer handoff requires the matching two-package evidence and checksum.
- Focusing a pipeline task brings the card and log target into view on compact screens.
  Background polling leaves the scroll position alone.

- The console says why a form cannot be sent on the page itself, marks the field, and asks before
  an edited connection is left. Recent runs open their pipeline or job by mouse or keyboard.
- Lanes and the overview tell an unread run history (运行未知) from an empty one, and say when only
  part of the pipelines is listed. The latency row, pools and the log drawer show less text; the
  rest is one hover or click away.
- The keyboard stays inside an open drawer, also when a control in it is disabled, and closing it
  returns the focus to where it was opened.
- Compose and Swarm give PostgreSQL 90 seconds to stop, enough for its closing checkpoint.
- `csv-to-parquet` and `row-count` fail on a CSV without any text, also with `header=false`, where
  zero bytes used to count as zero rows. A pipeline whose batch may be empty should not start the
  job for it. A file of blanks or NUL characters is such a file as well.
- With inferred types, months (`2026-01`), part numbers that look like one (`1234-5`) and numbers
  with a type suffix (`12D`) stay text in `csv-to-parquet`; they used to become a date or a number.
  Without inference the value of a partition directory is text too: `store=001` stays `001` unless
  the schema declares another type for it.
- The two data DAGs fail on a trigger parameter they do not know. Airflow ignores it, so a misspelt
  `output` used to overwrite the default dataset.
- Swarm runs at most `AIRFLOW_PARALLELISM` tasks at once, like Compose; the value has to equal the
  places of the workers, and `swarm-deploy.sh` says when it does not.
- Dialogs are as high as their text, and an action that cannot be undone is coloured as one. A
  parameter still to be filled in is a neutral hint instead of a red error.
- The pages of 数艺工坊 share one set of columns: icons, names, figures and states start on the same
  lines from block to block, and the overview and the pipelines page draw a pipeline with the same row.
  Counts below a million are written in full, sizes in KiB, MiB and GiB, and 结果详情 is the one name
  for everything a run returned.
- A Spark job reads a timestamp without a zone in UTC instead of the zone of the machine, so a file
  gives the same result on a workstation and on a server. `spark-submit --conf
  spark.sql.session.timeZone=<zone>` names another.
- `csv-to-parquet` and `row-count` fail on an input with files in subdirectories, or beside partition
  directories, that Spark leaves out without a word.
- With inferred types, a column of fractions keeps its text when it holds a whole number of 16 digits
  or more, which a `DOUBLE` may round, and a column of timestamps when one is finer than microseconds.
- `mode=ignore` fails on a destination that an interrupted run left incomplete, instead of skipping it
  as if it were a dataset.
- `backup.sh` does not begin when the disk would be left with less than 2 GB
  (`DATACRAFT_BACKUP_RESERVE_MB`): a full disk stops PostgreSQL too.
- Images take less room. `datacraft/airflow` starts from the slim official image and brings the five
  providers in use; an `AIRFLOW_IMAGE=apache/airflow:3.4.1` brings the full one back. The images that only
  the build needs, and the unnamed ones of earlier builds, are removed at the end of
  `build-images.sh`; Maven's dependencies stay in a cache instead of a layer that every POM change
  built again. The guide says how to bound Docker's disk use and get freed space back on Windows.
- `csv-to-parquet` with `mode=append` refuses rows whose columns or types differ from the output's, and
  an output that holds the rest of an interrupted write.
- The image of the engine API installs no package any more; its health check needs only `bash`. A build
  no longer depends on a package mirror there, and the image has twenty packages less to patch.
- `swarm-deploy.sh` says that the Airflow port opens on every node, whatever `AIRFLOW_WEB_BIND` holds.
- Times are targets now: a slow start of the packaged console or a short pause of its window is
  measured and reported, and only a slow median or a freeze that comes back fails the build. Checks of
  what is correct are as strict as before.
- A column declared `NOT NULL` needs a value in every row; `csv-to-parquet` and `row-count` ignored the
  words. `mode=append` refuses an output in partition directories, where no reader would find the rows.
- Selecting a run in 最近运行 by mouse or arrow keys writes its result, time and message beside the
  heading. Saving a preset under a name in use asks first.

### Fixed

- A column declared `DATE` or `TIMESTAMP` refuses a month, a year and the day number of a spreadsheet,
  which became the first day of a month or of the year 45296; `TIMESTAMP` also refuses a time alone,
  which got the day of the run.
- A CSV with one column whose lines end in different ways fails; several of its lines became one value,
  and the job reported success with fewer rows.
- The SFTP pipeline refuses a remote directory. It was copied in place file by file, and every later run
  then failed.
- The Swarm upgrade guide removes the stopped tasks of the old version first; Docker kept its images
  otherwise. `backup.sh` removes what an interrupted backup left after a day.
- `build.bat` finds Python when Windows only offers the Store placeholder under that name.
- The overview says from when its old data is, instead of when the first refresh failed, and the monitor
  no longer shows the uptime of the engine used before.
- 刷新 after a refused token or password tries it again even while another check is under way.
- A log line of a megabyte no longer stops the window; the line is cut on screen and whole in the copy.
- On Linux and macOS a full disk no longer leaves an empty key file with which no secret could be saved.
- An SFTP download that fails no longer leaves half a file under the name the next step reads, and a
  file that is still being uploaded is no longer taken for a whole one.
- A column declared `DATE` no longer drops a time or a remark behind the date; such a file fails now.
- Inferred numbers keep their value: `12e4567` became infinity, `1E-400` zero, and a number with more
  digits than a double holds was rounded. Such a column stays text.
- `row-count` no longer misses JSON records that share a line.
- `health-check.sh` ends and says so when Docker or the database does not answer, instead of waiting
  for ever and piling up under cron.
- Triggering a paused pipeline says that the run waits for the schedule and offers to resume it; the
  console only said that the run was confirmed. Two quick clicks on a schedule switch reach Airflow in
  their order. Runs started by another pipeline or by an asset have a name of their own, a field that
  is still wrong gets the focus at every press of the button, and a screen reader hears which
  pipeline a row's switch and run button belong to.
- A CSV with a quote that is never closed, or text behind a closing one, fails with the file named.
  Spark read the rest of such a file as one value, and the job reported success with a fraction of the
  rows.
- A line break inside a quoted header no longer decides the line ending of the whole file, which left a
  carriage return at the end of every record or joined records.
- A `delimiter` such as `\r` or `\"` is refused like the character Spark takes it for.
- A record that Spark cannot parse is reported without the data it holds or a stack trace; the log of
  the process has both.
- A comma in a column declared `DECIMAL` no longer changes the amount: `19,99` was stored as 1999 and
  the job succeeded. Such a file fails now, unless the comma can only separate thousands.
- A file that Spark cannot read is reported with the reason (the header's first difference, or a
  record that does not fit) instead of an error code, and without quoting the data.
- A Swarm task that waited behind a long one was failed by Airflow after half an hour.
- `swarm-check.sh` no longer waits for an update that Docker calls paused although every task runs.
- The schema field of the trigger form in Airflow's web pages may stay empty.
- The console says so when the last connection cannot be restored, when its data folder cannot be
  written, and when a pipeline run is refused after the panel was closed. A request that never left
  the machine is a plain refusal and leaves nothing to confirm.
- A new run of a job no longer shows the result of the one before while it waits. A double click on
  the run button runs the job once. Closing the console records the runs it was waiting for.
- A wait limit that is no number falls back to the last one. A window closed while minimised comes
  back where it was. Log messages of several lines are shown, counted and paged as such; the newest
  20,000 lines are kept, since millions of blank ones would otherwise fill the memory.
- An engine that runs as many jobs as it has processors still answers `/health` and `/status`: every
  run has a thread of its own, which is interrupted when the server stops.
- A Spark job refuses an empty CSV file and one that mixes line endings, with the reason, instead of
  reporting a success without columns or values that end in an invisible character. With inferred
  types, a column that holds a time without a date stays text instead of getting the date of the run.
- A log answer over 16 MiB is refused instead of exhausting the console's memory, and an open log
  keeps its last million characters and says how many lines it left out.
- A blank or tab delimiter reaches the job (a tab is typed as `\t`), and presets keep it.
- When the local data cannot be opened, the console says why and stops, instead of an empty window.
- Availability on the monitor counts every answered check, also one that reports a problem or a
  refused sign-in; only an unreachable backend counts as down. A deployment without a triggerer no
  longer shows it as a fault.
- The engine API closes a connection whose request has not arrived in full after 30 seconds, reads
  and ignores at most 64 KiB of a run request's body (413 `request_too_large` beyond that), and
  frees a run's place only after `/status` stopped listing it.
- A connection lost during a run is recorded as an unknown outcome instead of a failure. Parallel
  requests share one Airflow sign-in, and a refused password is not retried on every poll.
- A focused task card is scrolled to where the page puts it even when new data moves it at that
  moment.
- The connection menu opens on the first click. A success message no longer pushes
  an unread failure off the screen, also when three of them are open. Hover texts wrap.
- When one stored secret cannot be opened, only that one is asked for and the other is kept;
  saving no longer erases the one left blank.
- An https address that leads to a plain http port is reported as a wrong address, not as an
  interrupted request. A refresh by hand also ends the back-off after failures, and an address
  with an invalid host name or a query says so.
- An active run stays selected and up to date when more than 25 newer runs exist, and a run that was
  deleted gives way to the newest. Before, its tasks kept the last state for ever.
- Refreshing, or choosing the active connection again, retries an Airflow sign-in that was refused,
  and choosing it again keeps an edited connection form.
- A finished run whose answer is too large to read is recorded as an unknown outcome, not a failure.
- Names with an underscore are shown as they are on buttons and in the connection menu.
- A pipeline opened from the overview comes into view although the list arrives after it. After a
  switch of connections the remaining runs of the old list are no longer requested.
- After a lost Airflow trigger response the console checks the original run ID, including after
  restart. A conflict or an unreadable run stays pending. Starting over requires an explicit choice.
- Pipeline cards show the mapped instance and attempt that Enter will open. Stale or inaccessible
  tasks cannot reopen logs. The time control separates actual start from earliest scheduling and
  exposes both local timestamps and UTC.
- Desktop requests identify their Maven build. The stack rehearsals compare the running images,
  CLI usage header and protected engine status with the expected build.

- The selected Airflow run now reads a second page when needed. The graph marks partial
  or stale reads, shows mixed mapped outcomes and opens the representative instance's exact log.
  Switching runs or losing access clears the previous log.
- The live monitor includes tasks awaiting human input, separately from retries. It displays
  the account scope and last check alongside alerts as well as on a healthy page.
- The selected pipeline, connection indicators and task cards have distinct outlines and
  keyboard focus. Partial successes are no longer displayed as a successful group.
- Windows installation checks retain Chinese paths when their output goes to a CI log.
- Hosted image builds can reuse dependencies from the backend checks while rebuilding the CLI.
- The Windows launcher requests UTF-8 for its own process to support Chinese installation
  folders on machines using a different system code page. Setup explains unsupported paths
  before writing the application. The installer gate checks both running-app refusals.
- Quiet actions keep visible press feedback under the pointer and in high contrast.
- Window icons keep their transparent edges and now use a pixel format the native JavaFX
  window accepts. The Windows package check reads both icon handles from the running window.
- Keyboard focus stays visible on quiet actions and switches. System motion preferences pause
  live indicators without changing the saved option. Windows high contrast uses solid actions.
- Job forms show the exact default size in MiB when possible and keep the byte value in help.
- Long checksums and folder names keep both ends in compact previews. Details and copy
  actions retain the original values.
- CLI smoke checks accept Windows paths containing backslashes and now exercise repeated
  arguments, exact job parameter names and precedence against the packaged JAR.
- The monitor identifies partial or unknown coverage of pools, active tasks and import errors.
  Each section preserves its last valid rows during a failed refresh, with stale data marked.
  A missing total can no longer show a successful empty-state message.
- An Airflow component reporting healthy with missing or implausible heartbeat data now displays
  a warning. Its actual status and the connection remain available.
- Linux packaging retries one confirmed Maven Central HTTP 429 during artifact resolution.
- The Maven Wrapper gate distinguishes a failed Central transfer from an actual checksum
  rejection and verifies that a fresh download with the right digest starts Maven.
- The Windows installer gate checks the logged refusal reason, the newly launched application,
  and a real two-package numeric upgrade followed by a rejected downgrade.
- Light and dark text palettes keep placeholders and secondary labels legible. Disabled actions
  retain readable text, and primary buttons retain contrast on hover and press.

- Windows Setup rejects relocation during repair or upgrade, refuses redirected paths, and no
  longer deletes entire program/runtime directories before copying. Repair can restore a missing
  launcher without removing untracked files. The executable, shortcuts and Windows taskbar grouping
  use the same application identity. Existing application data remains outside uninstall scope.

- Airflow's active-task monitor now distinguishes the visible total from the capped first page.
  The summary warns when it cannot verify full task coverage, rather than treating no visible
  retries as an all-clear.
- Clearing the local cache commits both tables together, preserves both on rollback and refreshes
  open views only after commit. Concurrent requests share one operation. The monitor rejects
  inconsistent engine totals and active counts above capacity.
- Engine activity and counters now describe one instant. Desktop alerts follow the same health
  sample as the badges, warn on partial data and stay paused during minimised profile switches.
- Monitor cards keep large counts compact. Keyboard-accessible details expose exact figures,
  active jobs and pool slot breakdowns. Health rows keep their identity across refreshes.
- Updated the pinned Temurin image inputs and all four checksums. The Compose rehearsal exercises
  the desktop window and monitor against both services. Packaging checks all six saved pages in
  both themes. Installer outputs require readable files and a matching digest. Release checks
  reject ambiguous tags or invalid metadata.

## Early development history

The entries below were recorded while the project carried the placeholder version 0.1.0-SNAPSHOT,
before its first release. They are kept unchanged as the engineering history; names and paths in them
are those of their time.

### Compact interactions and reliable boundaries (2026-11-09)

- Keep long names, diagnostics and result values out of the main layout; offer keyboard-accessible
  details with complete text, scrolling and exact copying. Bound metric cards and task labels.
- Clear previous job history immediately on selection; retain known overview history on read
  failure and distinguish loading, failure and empty states. Handle extreme durations without overflow.
- Reject malformed UTF-8 job paths without dispatching to a replacement-character job, retaining
  literal plus and single-decoding semantics.
- Bound Windows CI output draining when background children inherit a command's pipe.
- Verified local backend 329 and desktop 183 tests, native interactions, and all eight remote jobs
  for `09ce38b` (remote backend 339, Windows/Linux desktop 183/180). Keep the default renderer after
  WPR/JFR diagnosis and an inconclusive software-rendering experiment; local startup variability
  and six native timing warnings remain explicit. Evidence, UI review and scoped cleanup are in the
  [2026-11-09 review](reports/review-2026-11-09.md).

### Cross-module contracts and interface refinement (2026-11-06)

- Enforce twelve Java naming rules without changing public job names, protocol fields or schemas.
  Share parameter rows and validation between jobs and pipelines; preserve JSON edits and exact
  numbers, and reject duplicate keys or conversions that would discard configuration values.
- Invalidate connection test results when their input draft changes; synchronize committed cache
  deletion across activity, jobs and overview, while retaining subsequent records and remote history.
- Associate settings fields with visible labels and improve light-theme prompt/warning contrast.
  Both themes have fifteen tested text/background pairs; this is not a full accessibility certification.
- Make Spark session waiting interruptible and close raw input even when a decompressor fails to
  initialize. Reject HTTP redirects in credentialed probes and resolve SFTP destination boundaries
  before the provider writes, retaining SSH host verification and trusted-local-directory requirements.
- Added 24 JVM and 11 Python regressions. Local Windows full gates execute backend 327 and desktop
  160 tests; the strict twenty-start package gate passed at 920–1378 ms. Historical startup spikes
  and one native first-settings-display watchdog warning remain explicit in the
  [current review](reports/review-2026-11-06.md); remote and cleanup evidence are recorded separately.
- The first remote run of `a8b7558` passed both desktop platforms but exposed a Python 3.13.18
  symlink-loop guard failure in the Airflow suite (one failure among 28 tests). Resolve the path
  and then `stat` it, permitting only `FileNotFoundError` for a missing destination tail; loops,
  non-directory parents and other access errors are rejected. The expanded nine-test path suite
  failed at four assertions before the fix and passed locally on Python 3.12 afterward.
- In `201f51b` / CI `42158577159`, all 31 Airflow/path tests passed on Python 3.13.18, followed by
  real engine, ETL, retry, GBK and SFTP runs with output and host-key checks. Windows desktop passed
  160 tests and all twenty starts (median 704 ms, maximum 785 ms). Linux failed one of 157 tests:
  an unfinished graph callback made an isolated task-reply queue contain two callbacks instead of one.
  Wait for the initial and exact ETL graphs in test setup before triggering task polling; retain all
  queue-size and stale-run assertions, with no product or inventory change. Windows full verification
  then passed 160 tests with no failures, errors or skips, plus formatting and Checkstyle, in 49.794 s.
  Final code `55764ee` passed all seven CI jobs and advisories, including both desktop packages,
  real pipelines, backup recovery and a 43-second single-node upgrade. The superseded container
  job for `201f51b` was cancelled, not counted as a pass. Both failures and performance history remain.
- Checked the evaluation report at 1440, 768 and 390 px without page overflow, plus 17 anchors,
  43 local links and calculator interaction. Synchronize its current inventory and desktop gate
  counts against source and the gate script while preserving historical tables.

### CSV quality gates and job discovery (2026-11-05)

#### Added
- Added the plain-JVM `csv-quality` job with minimum-row, blank-cell and duplicate-row gates.
  It returns aggregate metrics and the input checksum even when a quality gate fails, without
  returning cell contents or modifying the source. Exact parsed-row comparison, bounded UTF-8
  input and the shared CSV memory budget keep its small-file scope explicit.
- Added job-name and Chinese-summary search, combinable JVM/Spark/built-in/other filters,
  clear empty states and Chinese metric labels to the desktop console. Filtering preserves
  the current job, parameter draft and running result; clearing filters restores its highlight.

#### Fixed
- Reject duplicate parameter names after stripping surrounding whitespace and values without a
  name before running or saving a preset. Presets may still omit required values as templates.
- Preserve parameter drafts row by row across job selection, including unfinished and duplicate
  rows. A preset belonging to a different job cannot replace the current form.
- Share bounded CSV loading and validation between `csv-profile` and `csv-quality`, retaining
  the existing profiling contract and serializing their memory-intensive work together.

#### Verification and documentation
- Added 20 backend and 9 desktop regressions, including one real-backend test. Current default
  test floors are backend Linux/Windows 332/322 and desktop 138/141; platform and end-to-end
  suites remain separate. Windows full backend and desktop verification passed locally.
- The local package completed all 20 startup samples, with two above the unchanged 1500 ms
  budget (1579 ms and 1503 ms). Native-library provenance and AOT checks passed, but startup
  acceptance did not. Windows rejected a new WPR session with `0xc5585011`; these boundaries
  are tracked in the [current review](reports/review-2026-11-05.md). Code commit `8bfd17b` passed
  all seven CI jobs and the advisory check, including both desktop platforms, real pipelines,
  Compose backup recovery and a single-node Swarm upgrade. Remote success does not erase the
  two local startup failures.
- Added the [CSV quality guide](guides/csv-quality.md) and synchronized usage, architecture,
  desktop interactions and test contracts. No dependency, database migration or new HTTP
  endpoint is required; existing Airflow DAG definitions are unchanged.

### Cross-module boundary and asynchronous-state review (2026-10-29)

#### Fixed
- Direct Java API callers must supply a token when binding outside loopback, matching the HTTP
  boundary already enforced by the CLI. The address is resolved once before validation and binding.
- SQLite transactions roll back on `Error` as well as ordinary exceptions. Rollback and cleanup
  failures preserve the original cause, and a connection with an uncertain outcome is closed.
- Connection selection follows the order of user choices. Earlier decryption, save-and-activate
  and delete completions cannot override a later choice.
- Settings callbacks preserve the current draft and newly typed credentials; overlapping operations
  keep the busy state until all have completed. Job history, presets and their errors cannot cross
  selection generations, including identically named jobs on different connections.
- Parameter controls use label associations, preserving their edited text and selected option for
  accessibility readers instead of replacing those values with the parameter name.

#### Verification and documentation
- Added 15 behavior regressions, reproduced against the previous behavior before repair. Current
  test floors are backend Linux/Windows 312/302 and desktop 130/133; budgets remain unchanged.
- Synchronized architecture contracts, development/testing guides and the
  [cross-module review evidence](reports/review-2026-10-29.md). No database migration, dependency
  change or public JSON contract change is required.

### Desktop startup and native accessibility (2026-10-28)

#### Fixed
- Retained Windows UIA text ranges can outlive their JavaFX accessible. A narrowly scoped,
  hash-checked build patch guards disposed callbacks without hiding live-handler failures or
  disabling accessibility. Tests, development launch and packaging share the patched modules;
  [provenance and removal conditions](desktop/javafx-patch.md) are documented.
- Unsupported Windows UIA properties return an empty variant from live peers, as required by
  `GetPropertyValue`, instead of triggering native provider-error diagnostics. Disposed peers and
  live callback exceptions retain their failure behavior; packaging verifies the Windows patch.
- First-frame timing now waits for the first CSS/layout pulse to finish. Icons and connection
  restoration follow that pulse, and AOT training covers all five views in both themes.
- HTTP/TLS initialization runs in the background only when the first request needs it. Concurrent
  first requests share initialization; cancellation, request deadlines and shutdown also cover an
  unfinished client, and expired requests cannot be sent later.
- Packaging verifies actual AOT use on every start, fails on runtime diagnostics even with exit
  code zero, and enforces the 1500 ms budget across ten fresh and ten reused profiles. Reused
  profiles cannot reuse an earlier log entry; every restored view and theme is explicit, and
  benchmark database connections close explicitly.
- Startup budgets use the parent's monotonic clock from before launcher invocation until the first
  completed-frame log is observed, including launcher, JVM and observation overhead. Linux's
  `ProcessHandle.startInstant` uses a whole-second boot-time estimate and is retained only for
  diagnostics. The 1500 ms budget is unchanged; all historical results retain their timing basis.
- Theme stylesheets are precompiled with the same JavaFX version and validated on load, reducing
  parsing on startup while preserving the source CSS and existing visual checks.
- Theme changes use a root pseudo-class state instead of changing style-class membership, avoiding
  a full base-selector rematch. The existing 100 ms theme budget remains enforced after a Windows
  CI run exposed a 106 ms font-layout stall.
- The drawer caches its static shadow surface; log scrolling reuses the blurred bitmap, while
  size and theme changes invalidate it normally.
- Logs expose at most 100 lines per page to bound native accessibility traversal as well as visual
  rendering. All retained lines remain reachable; new lines follow the last page without resetting
  an earlier page's selection. Closing the drawer detaches its source listener.
- On Windows, the CI step wrapper resolves Bash from the installed Git distribution, avoiding
  an accidental launch of the system WSL entry point while preserving exit codes and annotations.
- jpackage receives UTF-8 argument files, preserving Chinese metadata and paths when the Windows
  native launcher would otherwise turn unrepresentable characters into wildcard arguments.
- JavaFX native libraries are installed from the resolved platform jars into the JRT loader's
  runtime directory. Packaging verifies every copied hash and rejects native-cache fallback,
  avoiding repeated resource decompression/checksums and dependence on a writable user cache.
  CI retains the library provenance beside all startup samples.
- Initial outer window dimensions fit the scaled work area, with a 1280 × 800 cap; saved windows
  are clamped to the best matching monitor, and maximizing preserves the normal window bounds.
  Narrow windows collapse the sidebar automatically so key actions remain readable.
- Fast repeated view changes cancel the previous fade and restore its original cache policy;
  hidden views stop fading, and the first view is immediately opaque.
- The Windows desktop client uses first-tier JIT compilation after an alternating startup comparison;
  tests, development launch and packaging share it. Linux retains default tiered compilation for
  software rendering throughput. Server and Spark compilation is unchanged,
  and existing UI latency budgets still apply; CPU-heavy client additions require reevaluation.

#### Verification
- Desktop CI now runs on Windows and Linux, with execution floors of 120 and 117 respectively,
  native Windows lifecycle regressions, and an artifact containing every startup sample.
- Startup diagnostics include early launcher phases and cumulative process CPU time. Historical
  shared-runner spikes remain documented; added diagnostics do not establish that their cause is fixed.
- UI latency tests wait for actual rendering before measuring warmed navigation, while a separate
  first-render gate covers the initial visit to every view; existing warmed budgets are unchanged.
- AOT training recognizes incomplete virtual-thread event diagnostics only when the same output
  confirms that exact class is a JFR exclusion. All diagnostics remain visible, unconfirmed or
  erroneous classes still fail, and normal cached starts retain strict warning checks.
- Reproduction, measurements, native checks and delivery evidence are recorded in
  [desktop round L8](desktop/loop/log.md#l8-启动与原生无障碍专项2026-10-28).

### Quality review and desktop boundaries (2026-10-28)

#### Fixed
- The latest remote build failed because four desktop test files did not meet the parent's
  formatting gate. The opt-in `desktop` Maven profile now lets CI and `make desktop-verify` run
  the parent and desktop together, so this gate also covers tests under `tests/jvm/`.
- Polling now checks its generation when the queued result is applied. Old results and failures
  cannot overwrite a pause, a restarted poller or a changed connection; switching connections
  clears the log and its continuation token and ignores old pause/trigger completions.
- Successful reads must return JSON objects. Empty, null, array and scalar bodies are protocol
  errors; HTTP errors retain their status, and pause acknowledgements can still omit a body.
- Pipeline name columns shrink at the minimum window width and show full names in tooltips,
  keeping actions visible without a page-wide horizontal scrollbar.
- AOT training quotes each `JAVA_TOOL_OPTIONS` argument, including cache paths containing spaces.
- The FX watchdog rechecks the answer after waking; UI snapshots wait for actual rendering pulses.
- Every window test also fails on uncaught FX-thread exceptions, including native callbacks that
  previously only appeared on stderr while JUnit reported success.
- The drawer casts its shadow from a separate static surface. Scrolling a log no longer blurs the
  panel's entire changing contents on every frame in JavaFX's software renderer.
- Reopening the drawer cancels its previous exit animation and releases the old content once.
  A late trigger response cannot close a newer panel; changing connections closes the old form.
- The packaged console starts with a 32 MiB heap and caps it at 256 MiB; desktop tests use the same
  limits. Its initial heap no longer grows with the workstation's RAM.
- The real-backend window test prepares its own successful DAG run and restores the pause state;
  it no longer depends on another test running first. Pause checks also restore state on failure.
- Cancelling a job wait records the terminal event exactly once before notifying result observers;
  the record no longer depends on a completion stage that cancellation itself can skip.
- Linux CI installs Chinese fonts and the accessibility bus, then runs each desktop command in a
  private D-Bus session. The previous runner produced missing glyphs and an AT-SPI service warning.

#### Verification
- Regression coverage and the desktop execution floor are now 98 tests per platform. The review
  evidence, platform results and remaining external gates are recorded in
  [desktop round L7](desktop/loop/log.md#l7-全面复核与边界打磨2026-10-28).
- Development, architecture, UI, performance, testing and CI documentation use the same complete
  desktop gate and distinguish historical evidence from the current review.

### 数艺工坊: a visual-first interface (2026-10-28)

The desktop console's second design: concise and fresh, with graphics and their motion as the main
way to read and to act, and no long text on screen. Names and figures stay; every explanation
moved into a hover tip. The design is in `docs/desktop/ui-design.md` (second edition) and the round
in `docs/desktop/loop/` (L6). Nothing changes for the backends or their deployment.

#### Changed
- **Overview:** a status ring per backend with its latency, a donut of how the recent runs went
  with the success share, one lane per pipeline (schedule glyph, duration bars, last state, a play
  button that opens its trigger panel), and the recent runs as dots on a time line (pipelines above,
  jobs below; a click opens the run's pipeline or job). Only the newest four are listed by name.
- **Run bars** replace the run ribbon: the colour is the outcome, the height the duration (relative
  to the longest shown, square-root scale), a running run stands at full height. In the pipelines
  view they are the way to pick a run: a click, or the arrow keys.
- **Pipelines:** the DAG table, the run table and the task table gave way to lanes, run bars and
  the selected run drawn as its DAG: one card per task placed by its upstream tasks, curved edges,
  the card's ring and border in the task's state, edges flowing into a running task. A click on a
  card opens its log. The shape comes from `GET /api/v2/dags/{dag_id}/tasks`, read once per DAG and
  connection; without it the tasks stand in a row by start time.
- **Jobs:** each job carries the glyph of where it runs (JVM, Spark, built in; `kind` in
  `job-catalog.json`); the run button turns into a turning ring while a run is awaited; the outcome
  is a tick or cross that draws itself, the metrics are figures, long values (a checksum) one line
  with a copy button, and the recent runs are bars.
- **Activity, settings, notifications:** the source of an entry is its glyph in the entry's tone;
  the theme is picked from three preview windows; switches replace check boxes; the sentences under
  controls became ⓘ tips; notifications carry a tick, cross or i.
- **Keyboard:** lanes, task cards and the run bars take the focus like buttons (Enter or Space;
  the arrow keys move between runs) and show a focus ring.
- Motion only answers a change (rings 420 ms, donut 520 ms, bars 240 ms, marks 320 ms); the two
  loops are bounded: the waiting ring turns only while a run is awaited and the view is shown, the
  edges flow only while a task runs and the pipelines view is shown. "减少动效" stops all of it.

#### Fixed
- The window tests that check for stalls with animations on did not have them on: any preference
  write (the last view, saved on every navigation) re-applied the reduced-motion setting, so
  setting `Motion` directly lasted one step. They now switch motion on through the preference, and
  pass with it on.

#### Tests
- Desktop tests: the DAG shape from Airflow, the shape read once per DAG and not shown under another
  DAG, the overview's run mix and success share, the graph layout, the job kinds, and window tests
  for the play button, picking a run by click and by key, Enter on a lane, and the waiting ring
  stopping while its view is hidden. The end-to-end suite checks the three DAG shapes against the
  real Airflow 3.3.2. The CI floor of executed desktop tests rises to 86.

### 数艺工坊: a JavaFX 25 desktop console for the engine API and Airflow (2026-10-27)

A desktop control panel and monitor in `desktop/`, a Maven project of its own whose parent is the
root POM (its conventions apply: Java floor, Enforcer, Spotless, Checkstyle, zero warnings) but
which is not a reactor module, so the backend build, its jar and its images are unchanged. It is a
client only: it adds no backend endpoint and keeps no business data. The documents, in Chinese,
are in `docs/desktop/` (scope, architecture, UI design, backend integration, performance, tests,
and the plan and log of its build loops). CI passed on `a38579a` (run 40481873297, the desktop
job's first run in 54 s) and on `8a1fbc8`, which added the test-count floor and the advisory
check of its pins (run 40484775949: 76 desktop tests and 310 JVM tests executed on Linux, the
images on Java 25.0.5+8; advisory run 40484775916); what the runs verified was read back from their
annotations. The evaluation report is at v4.5, with this round as its appendix A.

#### Added
- **The app** (JavaFX 25.0.5 on Java 25): an overview of both backends with every DAG's run ribbon
  and the newest runs; the engine's jobs with a parameter form for the known parameters of every
  built-in job (`job-catalog.json`), presets, running and stopping the wait, results and metrics;
  the DAGs with pause and resume, runs, task instances, triggering with a form or JSON, and task
  logs read in parts; an activity record; connection profiles, light, dark or system theme,
  reduced motion and refresh settings. Keyboard: Ctrl+1 to Ctrl+5, Ctrl+R, Esc.
- **Local data** only under `~/.datacraft` (`DATACRAFT_DESKTOP_HOME` moves it): SQLite through
  sqlite-jdbc 3.53.4.0 with versioned migrations (settings, profiles, presets, and bounded caches
  of recent runs and activity), logs, and a folder for the JDK's pipe sockets. The engine token and
  the Airflow password are sealed with Windows DPAPI for the current user, elsewhere with AES-GCM and
  a key file only the user can read, or kept in memory for one run only.
- **Backend integration**: the engine API's status contract (results on 200 and 500, 401, 403, 404,
  503 busy, 400) with the token sent on `/jobs` only and no `Origin` header; Airflow 3.3.2's REST
  API v2 with a JWT from `POST /auth/token`, renewed before it expires and once more after a 401.
  Polling only for what is on screen, one request in flight per kind, back-off to 30 s, results
  applied in place so tables keep their selection and scroll position.
- **Packaging**: `cicd/desktop/package_desktop.py` builds a self-contained app image (jdeps, jlink,
  jpackage) and trains a JDK 25 AOT cache with one `--smoke` start; the image reaches its first
  frame in about 1.1–1.3 s on the development machine (1.7 s without the cache).
- **CI**: a `desktop` job verifies the project under `xvfb-run`, checks that at least 76 desktop
  tests ran (`cicd/build/check_test_counts.py --project desktop`, recorded as a notice like the
  backend's counts), packages and starts the app image, and keeps the UI snapshots as an artifact.
- **Tests** (`tests/jvm/datacraft-desktop`, 76): clients against an in-process stub server, the
  store and the vaults, services with a manual clock, view models with a test-driven UI queue, and
  the whole window against scripted backends in both themes (no JavaFX warning, no FX-thread stall
  over 50 ms once warm, theme switches within 100 ms, a 1500-line log scrolling smoothly, the
  window restored after a restart). End-to-end tests (`-Pe2e`) against a real `serve-api` and a
  local Compose deployment passed: jobs run, a triggered `datacraft_engine_jobs` followed to
  success with its tasks and logs, pause and resume confirmed by Airflow. The packaging script's
  own logic is tested in `tests/ci/test_package_desktop.py`.

#### Changed
- `.dockerignore` excludes `desktop/`; `.gitattributes` marks `*.ttf` binary (the bundled Barlow
  fonts, SIL OFL).
- The weekly advisory check also asks OSV about the versions `desktop/pom.xml` pins itself
  (JavaFX 25.0.5 with the base and graphics modules that `javafx-controls` brings, sqlite-jdbc
  3.53.4.0), and a change to that file runs it: 32 pins, none with a known advisory on 2026-10-27.

### Java 25.0.5 everywhere: a pinned Temurin release (2026-10-27)

The last version defect of the previous round: the October 2026 security update of Java was in the
build but not in the images, because the official `eclipse-temurin` and `maven` images still
shipped 25.0.4.1+1 five days after Temurin 25.0.5+8 came out (their update waits for other
architectures; on 2026-10-27 `eclipse-temurin:25-jre` was re-pushed with a new Ubuntu layer and the
same Java). The images no longer wait for them. The push, `d0f90ae`, passed every CI job (run
40445373779: the builder image and the three runtime images on Java 25.0.5+8-LTS) and the advisory
workflow with its new Temurin step (40445373737). Items marked **BREAKING** need action.

#### Security
- **BREAKING:** the build requires JDK 25.0.5 or newer (`requireJavaVersion [25.0.5,)`), the release
  of Oracle's Critical Patch Update of 2026-10-20 (39 fixes that list 25.0.4.1 as affected, among
  them CVE-2026-91453 in the JDK HTTP server the API uses). A build on 25.0.4.1 now stops at
  `validate` with "datacraft-lab builds with JDK 25.0.5 or newer ...". Oracle's five-part versions
  such as 25.0.5.0.3 pass.
- Every image runs Temurin 25.0.5+8, pinned in the new `deploy/docker/Dockerfile.temurin` by version
  and by the SHA-256 of its four archives (JRE and JDK, amd64 and arm64, checked against Adoptium's
  API and release page). BuildKit downloads the archive from Adoptium's release page and refuses
  it when the checksum differs (`ADD --checksum`; a wrong checksum ends the build with "digest
  mismatch", tried locally). `build-images.sh` first builds `datacraft/maven` (the official Maven
  image with the pinned JDK) and `datacraft/jre` (the official JRE image with the pinned JRE); the
  builder starts from the first, the three runtime images take their Java from the second. The
  new release also drops `emSign ECC Root CA - G3`, whose intermediate CAs have compromised keys,
  from the Java trust store; 25.0.4.1 still trusted it.
- `cicd/security/check_temurin.py`, a second step of the advisory workflow, fails while Adoptium has
  a newer Temurin 25 release than the pin, and when a pinned checksum differs from the one Adoptium
  publishes. It runs even when the OSV step failed, and on a push that changes the pin.

#### Changed
- `build-images.sh` pulls every public base explicitly, with its retries, the Maven image included,
  and no build uses `--pull` any more: each one starts from a local `datacraft/*` image, which
  `--pull` would look up on docker.io. `MAVEN_IMAGE` and `JRE_IMAGE` now name the official bases
  under the pinned Java; `Dockerfile.build` and the runtime Dockerfiles have no default for their
  base, like `JAR_IMAGE`.
- `smoke-images.sh` requires the builder and the three runtime images to run exactly the pinned
  release, and that release to be at least 25.0.5; a test keeps that floor equal to the
  Enforcer's and at most the pin.
- Two more images are left after a build, `datacraft/maven` and `datacraft/jre`; the deployment
  guide's table and cleanup commands list them.

#### Added
- Tests: the pin names one release with a checksum for each archive, each target removes the base's
  Java before it unpacks the new one and sets `JAVA_VERSION`, no build uses `--pull` and every
  public base is pulled first, the Java floors agree (`tests/deploy`); the Temurin check against a
  stubbed Adoptium: current, newer release, wrong checksum, unreachable, unreadable pin
  (`tests/ci/test_check_temurin.py`).

### Version defects, the October Java update and a third review of every module (2026-10-26)

The workstation moved to Oracle JDK 25.0.5.0.3 and Docker Desktop 4.96.3 (Engine 29.9.2, Compose
v5.6.1). This round follows up the version defects that the readiness review of 2026-10-21 left
open, checks every pin against upstream again, and has three independent reviews read the JVM
modules, the Airflow, deployment and CI code, and every document against the code. The reviews
reported 16 findings; each was checked against the code or reproduced before anything changed,
and every defect was fixed behind a test that failed first. Two findings are recorded instead of
changed, with the reason below. The JVM suite ran on Windows (Oracle JDK 25.0.5.0.3, 300 tests)
and on Linux (WSL, Temurin 25.0.5+8, 310 tests), the three DAGs ran for real on Linux and inside
the Airflow image, the container stage ran on the local engine, and the push of the round,
`00562d8`, passed every job of CI (run 40308165416: 310 JVM tests on Linux, the four images built
and used on Java 25.0.4.1+1, the Compose stack, the Swarm rehearsal with its upgrade) and the
advisory workflow (40308165410); what the run verified was read back from its annotations.
Items marked **BREAKING** need action from operators.

#### Security
- Jackson 2.22.3 -> 2.22.4. jackson-databind 2.22.4 fixes CVE-2026-110879 (#6287 in its release
  notes: type parameters of polymorphic type ids bypassed the `PolymorphicTypeValidator`). The API
  only serializes, so the flaw could not be reached. The Enforcer now bans jackson-databind older
  than 2.22.4; jackson-core keeps its floor of 2.22.3. On 2026-10-26 neither GitHub nor OSV had an
  advisory for this CVE, so the weekly advisory check could not have reported it; it was found in
  Jackson's own release notes.
- The Airflow image installs certifi 2026.10.23 and urllib3 2.8.0 over the Airflow 3.3.2
  constraints. Advisories published after the constraints (2026-09-17) affect 18 of the 440 Python
  packages of `apache/airflow:3.3.2`. Two of them can be reached here and have a compatible fix:
  - certifi 2026.7.22 trusts `emSign ECC Root CA - G3`, below which eight intermediate CAs have
    compromised keys (GHSA-6q48-6c7w-9gw2, critical);
  - urllib3 2.7.0 can ignore the TLS settings of an HTTPS proxy and buffers an unbounded
    chunk-size line (GHSA-8988-9cw3-xx77, GHSA-vxq7-64xx-v4gw, high).
  `orchestration/airflow/security-overrides.txt` holds the two pins. `Dockerfile.airflow` and
  `cicd/airflow/install-airflow.sh` install them after the constrained install and run
  `pip check`; `check_security_floor.py` requires them in the dags job and inside the image; the
  advisory check asks OSV about them, and a change to the file runs it. The Airflow guide lists
  the other 16 and why this deployment does not reach them.
- The Swarm rehearsal (`smoke-swarm.sh`) refuses an engine that holds volumes of a `datacraft`
  stack. An engine that once ran the real stack keeps its volumes after `docker stack rm`; the
  rehearsal deployed onto that database and data, and its teardown then deleted them.
- A job parameter whose name differs from a known one only by surrounding whitespace was ignored:
  `--param 'expectedRows =3'` (and `?expectedRows+=3` over HTTP) let a two-row file pass a
  three-row gate, because the guard caught case variants only. The plain-JVM and the Spark jobs now
  reject it with "Unknown parameter expectedRows ; did you mean expectedRows?".

#### Fixed
- `airflow-init.sh` reported success for a Swarm redeploy that changed only `.env` (a new
  password, the same tag): it recognised the current task by its image, and the previous task,
  complete and with the same image, was still the newest one for a moment. It now compares each
  task's container spec (image, environment, mounts) with the service's, which also needs Python 3
  on the manager. The service's spec carries the stop grace period and empty fields that the
  task's copy leaves out, so both are ignored on both sides. The first comparison ignored only the
  stop grace period; a service created with `docker service create` showed nothing else, but the
  local Swarm rehearsal of the real stack timed out on an empty `DNSConfig`, before anything was
  pushed. On a throwaway stack the deployed task matches, the previous task stops matching after an
  env-only update, and the new task matches again.
- The checks that the API's data mount is read-only could not fail. The API runs as uid 10001 and
  the volume's directory belongs to airflow:0 with mode 0775, so `touch` fails on a writable mount
  too; on the local engine `! touch` passed for a writable mount. `smoke-images.sh` and
  `smoke-swarm.sh` now read the mount options from `/proc/self/mountinfo`, as `smoke-compose.sh`
  already did.
- `RemoteFileTransfer.download` could not store a file whose name is longer than 212 characters:
  the partial file added 43 characters to the whole name and broke the 255-character limit of ext4
  and NTFS. It keeps at most 32 characters of the name.
- Documentation that was wrong: decision 8 still gave the test counts of 2026-10-09; the report
  gave engine, API and Swarm stub counts of an older round; the deployment guide said all four
  local container scripts need `CI=true` (two do, the other two refuse when their files exist) and
  that the Compose smoke test prints the task logs first (it prints the service logs, the task logs
  and the container states); the development guide's advisory section and test tree missed the new
  files.

#### Changed
- `actions/setup-java` v6.0.1 -> v6.1.0, `actions/setup-python` v7.0.0 -> v7.1.0,
  maven-surefire-plugin 3.6.0 -> 3.6.1.
- `build-images.sh` tries each explicit base image pull three times, 10 and 20 seconds apart: a
  dropped token request ("failed to fetch anonymous token ... EOF") once ended a local build that a
  plain rerun then finished. The builder's `docker build --pull` is not retried, because a retry
  there would also repeat a failed compilation.
- The advisory check reads an indented override line too, as pip and the floor check do.
- Test floors: `datacraft-io` 64 on Linux and 66 on Windows, `datacraft-jobs` 72 and 70.

#### Added
- Tests. JVM: 3 new test cases, 317 in all (Linux runs 310, Windows 300), and two more parameter
  variants in an existing Spark suite. Python: the pull retry (2), the overrides in the image and
  the dags job (1), the init wait after an `.env`-only redeploy (1), the security floor
  (`tests/orchestration/test_security_floor.py`, 4), the push paths of the advisory workflow and an
  indented override (2), the rehearsal and earlier volumes (1), the read-only probes
  (`tests/ci/test_image_probes.py`, 1) and one Spark version for every pin (1).

#### Not changed
- The JDK floor stays 25.0.4.1. Oracle's Critical Patch Update of 2026-10-20 fixes 39
  vulnerabilities that list 25.0.4.1 as affected, among them CVE-2026-91453 in the JDK's HTTP
  server (5.3), which the API uses. Temurin 25.0.5+8 followed on 2026-10-22; its trust store also
  drops `emSign ECC Root CA - G3`, which Temurin 25.0.4.1 still trusts. CI's `setup-java` and the
  workstation build on 25.0.5, but the official `eclipse-temurin:25-jre` and
  `maven:3.10.0-eclipse-temurin-25` images still carry 25.0.4.1+1: their update
  (adoptium/containers#1092) waits for other architectures. Decision 4 raises the floor once the
  workstation, CI and the builder image all resolve to the new release. Until then a rebuild picks
  up 25.0.5 as soon as the official images carry it, without a code change. The project's own JVM
  code opens no outbound TLS connection.
- The JDK HTTP server behind the API has no limit on how long a request may take to arrive: a
  request whose headers never end held its connection for as long as the client wanted (measured:
  still open after 20 s; with `sun.net.httpserver.maxReqTime=2` closed after 3 s). Setting that
  limit is not enough on its own: for a request with a body the handler does not read, the JDK
  keeps the timer running until the response is written, so a long job run would be cut off. Only
  loopback, the Swarm overlay network or a tunnel reach the port. Recorded as a residual risk.
- google-java-format 1.37.0 still fails under Spotless 3.10.4, the newest release (checked again).
- The Airflow providers newer than the constraints of 3.3.2 (FAB 3.10.2, SFTP 7.0.0, SSH 7.0.1,
  standard 1.21.0) are not installed: the constraints pin the tested set, and OSV has no advisory
  for the pinned versions. Spark 4.2.1 and a newer Airflow 3.3 release do not exist yet.

### Which image is for what, and which deployment for how many hosts (2026-10-12)

#### Changed
- The deployment guide states the rule the two stacks were built for: one host runs the Compose
  stack, two or more hosts run the Swarm stack. The README and the architecture document use the
  same wording.
- The deployment guide lists every image a build or a rehearsal leaves on a Docker engine, with
  what it is for and whether it may be removed afterwards: four official images are worth keeping
  (`apache/airflow`, `postgres`, `redis`, `apache/spark`), `datacraft/airflow` and `datacraft/jvm`
  are what a deployment runs, and the Maven and JRE images, `datacraft/jar-builder`, the optional
  `datacraft/spark` and `registry` are leftovers of building and rehearsing. It gives the two
  commands that remove them and the build cache. Against the image list of the official Airflow
  Helm chart the project uses Airflow, PostgreSQL and Redis; it has no Helm or Kubernetes
  deployment.

### Local container runs, a review of every module and what both found (2026-10-10)

Docker became available on the development machine, so the container stage of the pipeline, which
had only ever run in CI, was run locally for the first time: the stack file check, the image build
and its smoke test, the Compose stack and the Swarm rehearsal. Alongside it three independent
reviews read the current state of the repository: the core, IO and job modules, the Airflow and
deployment code, and every document against the code. They reported 33 findings; each was checked
against the code or reproduced before anything was changed. Defects were fixed behind a test that
failed first, behaviour the documents did not describe was written down, and what was left as it
is says so below. Each fix was then undone on purpose, 42 times, and a test had to notice every
one. The local runs found two defects of their own. One failed on a package mirror that answered
502, which exercised the error annotations of the pipeline against a real failure for the first
time. And when the Compose and Swarm steps were made to fail on purpose, to see their diagnostics
on a real engine, the Swarm rehearsal turned out to leave its volumes behind. The JVM suite ran
on Windows and on Linux (WSL, Temurin 25.0.4.1), the three DAGs ran for real on Linux and inside
the Airflow image, and the push of the round, `e989fc4`, passed every job of CI (run 38067189382:
307 JVM tests on Linux, the four images built and used, the Compose stack, the Swarm rehearsal
with its upgrade) and the advisory workflow (38067189346); what the run verified was read back
from its annotations through the public API. Items marked **BREAKING** need action from
operators.

#### Security
- **BREAKING for Swarm deployments:** `swarm-deploy.sh` reads `deploy/compose/.env` with the
  shell's `source`, and a line of that file with shell syntax in it ran as a command: a value of
  `$(...)`, or anything after a `;`. The same file reaches the containers through Docker's
  `env_file` parser and the checks through Compose, and the three read quotes, spaces, `$`, `#` and
  backslashes differently, so the admin password that was checked could differ from the one the
  services received. The script now refuses the file before it reads it unless every line is
  blank, a comment, or `KEY=value` with a value made of letters, digits and
  `_ @ % + = : , . / [ ] * ~ ^ -` (`~` not at the start and not after a colon). The message names
  the line and the key, never the value. `python3 deploy/scripts/deployment_env.py plain FILE` is
  the same check; the file `init` generates passes it. A value written in quotes must lose them.
- `compose-up.sh` checked the configuration of `docker-compose.yml` alone and then started whatever
  Compose resolved in `deploy/compose`: a `docker-compose.override.yml` there, or `COMPOSE_FILE`,
  took effect unchecked, so an override that published `datacraft-api` beyond loopback started
  after "Deployment secrets validated." The check, the start and `compose-down.sh` now make the
  same Compose call, in that directory and without `-f`, and such an override is refused.
- `deployment_env.py check` accepted a database password of 32 characters that began with
  `change-me`, which it refuses for every other secret.
- JSch 2.28.7 to 2.28.8, released on 2026-10-10 with bounds checks in its SFTP packet handling.
  OSV lists no advisory for any of the 26 pinned versions.

#### Fixed
- The one-shot initializer of both stacks replaced the entrypoint of the Airflow image, which is
  what gives a UID the image does not know a user name. With `AIRFLOW_UID` set to anything but
  50000, Airflow refused to run (`No username set in the environment`), the initializer failed and
  no Airflow service started, although the deployment guide described other UIDs as supported.
  The initializer now runs through the image's entrypoint
  (`command: ["bash", "/opt/datacraft/airflow-bootstrap.sh"]`); `smoke-images.sh` runs it under
  UID 1000 in every pipeline run.
- `SftpClient` (no shipped job uses it yet):
  - After a download or an upload that failed halfway, the same client answered later calls with
    the leftover answers of the failed transfer: an existing file was reported missing, `size`
    failed. JSch requests the blocks of a transfer ahead of reading the answers. The next call
    after a failed transfer now opens a new channel on the same session.
  - `list` of a path that is a file returned that file's name; it now fails with "SFTP path is not
    a directory: <path>". `list("")` ended in a `StringIndexOutOfBoundsException` inside JSch; it
    lists the directory the session starts in. A listing in which the server reports an empty
    name or one with `/` or NUL in it fails instead of handing the name to the caller.
  - `makeDirectories` returned normally when the path, or a parent of it, was a regular file; it
    fails with "SFTP path exists and is not a directory: <path>".
- `csv-profile` estimated the heap a file needs by counting a record for every CR and every LF,
  so the same data cost about a third more with CRLF line endings and was refused at a smaller
  size than with LF. CRLF counts once, as it does for the parser.
- `JobExecutionEngine.execute` could throw instead of returning a FAILED result: for a request
  whose start time lay more than 292 million years from now, the duration of the failure result
  overflowed inside the catch block. The duration is capped. A request with a null parameter
  value, which no interface of the project can send, reached a job and came back as the JVM's
  message (`Cannot invoke "String.length()" because ...`); the request now refuses null names and
  values with a message of its own.
- `DataCraftConfig`: two keys of a `--config` file that are equal once trimmed (`mode\ ` and
  `mode`) overwrote each other, and which value survived depended on their spelling, not on their
  order. The file is refused: "Configuration key is defined more than once: mode". `getInt`
  chained the JDK's `NumberFormatException`, whose message quotes the value the class otherwise
  never reports.
- The Swarm stack fell back to `local[*]` when `.env` had no `DATACRAFT_SPARK_MASTER` line, the
  Compose stack to `local[2]`, which is also what the guide names. Both fall back to `local[2]`.
- `Dockerfile.jvm`: one failed download from the package mirror failed the image build (a 502 on
  2026-10-11). `apt-get` retries five times.
- `Dockerfile.spark` did not set `DATACRAFT_DATA_ROOT`, so a conversion in that image could write
  anywhere its user could; it is `/opt/datacraft/data`, as in the other images. The image ran the
  Java of its base image, 25.0.3 where the build requires 25.0.4.1; it now carries the freshly
  pulled Temurin JRE the other images run, with the old runtime removed first.
- `smoke-swarm.sh` left the named volumes of its stack behind without a word, on the passing
  path too. It waited for the running containers of the removed stack only, and the stopped ones,
  which the engine deletes a moment later, still held the volumes; the failed removal was
  ignored. A CI runner is thrown away, so nothing showed. On a machine that is kept, the next
  rehearsal started from the database of the last one. The script now waits until every container
  of the stack is deleted, retries the removal and fails when a volume remains. It also left the
  registry names it gives the two images, four more with every run; it takes them away again.
- `check-stack-files.sh` did not show that the Compose file refuses a missing
  `POSTGRES_PASSWORD`: the `.env` it copies carries a placeholder for it. It now interpolates
  from a copy without that line.
- Documentation that was wrong: the `curl` example of the HTTP contract sent no token and got 401;
  the test floors in the development guide were those of two rounds ago; the deployment guide
  pointed to a section 8 that does not exist; the Airflow guide said the runtime smoke test runs
  the ETL twice (it runs three times, once on a GBK file); the layout tree of the architecture
  document missed `advisories.yml`, `cicd/security/`, `cicd/step.py`, `cicd/lib.sh` and
  `.mvn/maven.config`.

#### Added
- `smoke-images.sh` builds the optional `datacraft/spark` image, which no pipeline run had ever
  built, requires it to run the same Java as the other images, and runs a conversion and a count
  in it as its non-root user, plus a conversion whose output lies outside the data directory,
  which must fail.
- The Airflow runtime smoke test runs `datacraft_sftp_ingest` a second time through a connection
  that verifies no host key and requires the run to fail before anything is downloaded. The guard
  is a hook the task runner calls; until now only a unit test called it, directly, so a runner
  that stopped calling it would have gone unnoticed.
- `deployment_env.py plain FILE` (see Security).
- Tests. JVM: 10 new test cases, 314 in all (Linux runs 307, Windows 297): a transfer that fails
  halfway and the client's next calls, a connection that goes silent (it fails the call after two
  timeout intervals), `list` and `makeDirectories` on a file, the login directory, entry names,
  colliding configuration keys, null parameters, the capped duration, the HTTP query rules and a
  path that merely begins with `/jobs`. `csv-profile`'s test of the default size limit now uses a
  file of 2^31 bytes, which cannot be read into one array at all, so it proves the limit is
  checked before the read; with 64 MiB + 1 it passed whichever came first. Python: `tests/deploy`
  64 (was 54): the Compose scripts against a recording Docker stub, the plain-file rule, a line of
  `.env` that must never run, the initializer's command in both stacks, the Spark fallback, the
  layer order, retries and Java runtime of the images; `tests/ci` 101 (was 99): the volumes of the
  rehearsed stack; `tests/docs` 15 (was 14): the floors table of two documents against the script.
- Forty-two deliberate breakages of the fixes above, 18 in the JVM modules, 18 in the deployment
  code and 6 in the rehearsal's teardown, each noticed by a test.

- A swarm of two nodes, tried once by hand (it is not part of the pipeline): two nested Docker
  engines on the development machine, a manager and a worker as the data node, the stack deployed
  from the manager with `swarm-deploy.sh` and `airflow-init.sh`. Every task ran on the data node
  and none on the manager; the generated admin signed in through the manager's port, which the
  routing mesh forwards to the other node; a container on the manager attached to the overlay
  network reached the API on the data node with its token and got 401 without it; the kernel's
  security associations between the two nodes carried those calls (0 packets before, 78 one way
  and 52 the other after), so the traffic between nodes was ESP; and a DAG ran through Redis and
  the Celery worker. Docker keeps that IPsec state only while both nodes have a container on the
  network, which is why a first look, taken after the probe had exited, found none. Firewalls
  between real hosts, a node that fails and shared storage remain untried.

#### Changed
- `Dockerfile.airflow` installs the Python packages before it copies the jar, the bootstrap script
  and the DAGs. Docker rebuilds every layer after the first one whose input changed, so a rebuild
  after a code change used to download the packages again, pyspark's 450 MB among them; it now
  reuses that layer.
- `compose-up.sh` and `compose-down.sh` call Compose in `deploy/compose` without `-f` (see
  Security). An override file in that directory, which used to apply to the start but not to the
  check, now applies to both.
- Documented behaviour that was not written down: the metrics and messages of the Spark jobs and
  the defaults of `spark.enableHive` and `spark.warehouseDir`; the query rules of the HTTP API (a
  repeated key keeps its last value, a blank key is ignored, `lifecycle` is not a job parameter);
  that the CLI has no `--help` and prints its options with every usage error; `AIRFLOW_WEB_PORT`;
  that `datacraft/spark` is built only on request; that neither stack sets memory or CPU limits;
  that the Compose project is named `compose` after its directory, so a second checkout on the
  same host shares its containers and volumes; that re-running `compose-up.sh` after any edit of
  `.env` recreates every Airflow container and gives running tasks ten seconds; that an upload
  writes in place and a failed one leaves a partial remote file; what the SFTP timeout does and
  does not bound; the units of the CSV and UTF-8 offsets; and what `csv-profile`'s size limit and
  heap estimate do not cover.
- The upgrade steps of the deployment guide gained the step they were missing for the first
  versions of the project, whose database volume was mounted at `/var/lib/postgresql/data`:
  `postgres:18` refuses to start on such a volume, and the guide now says how to restore the dump
  of step 1 into a new one. Both halves were tried with `postgres:18` on this machine; an upgrade
  from a real PostgreSQL 16 deployment was not.

#### Not changed
- `SftpClient` has no timeout that covers a server which keeps the SSH connection alive but never
  answers a request; the contract no longer says it has one. A failed upload still leaves a
  partial remote file. Neither has a caller yet.
- `csv-profile` reads a file that is replaced by a larger one between the size check and the read
  in full before it refuses it.
- The Compose project keeps its name: giving it one of its own would detach an existing
  deployment from its volumes.
- `file-checksum` streams, but no test would notice if it stopped: a file larger than the heap is
  too expensive for the unit suite.

### API token, CSV encoding, diagnosable CI, an advisory check and a Swarm rehearsal (2026-10-09)

This round works through what the 2026-10-07 round left open and the residual risks its report
listed. The HTTP API gets authentication and a bound on concurrent runs, the Spark CSV jobs get an
`encoding` parameter and stop converting undecodable input into damaged text, every pipeline step
reports the cause of a failure as a public annotation, a scheduled workflow checks every pinned
version for advisories, and the build moves to Maven 3.10.0. The Swarm stack, which had only been
parsed, is now deployed and upgraded for real in CI on a swarm of one node, with a Redis that
demands a password and an encrypted overlay network. The JVM suite
was run on Windows and on Linux (WSL, Temurin 25.0.4.1), the three DAGs ran for real on Linux, and
each new rule was checked by breaking it on purpose and requiring a test to fail. Four pushes ran
CI and passed every job: `ff71f21` (run 37890414173), `6fe217a` (37891411817, the first with the
Swarm rehearsal), `2d97f9a` (37894167389) and `287c1b2` (37898567994); the advisory workflow passed
on the three of them that changed a file it watches. What each run verified was read back from its
annotations through the public API. Items marked **BREAKING** need action from callers, operators
or scripts.

#### Security
- **BREAKING:** the HTTP API authenticates its callers. `serve-api` reads a bearer token from
  `DATACRAFT_API_TOKEN` (32 to 512 characters of the RFC 6750 token syntax); with one, every
  request under `/jobs` must carry `Authorization: Bearer <token>` and gets 401 `unauthorized`
  otherwise, before anything else about the request is checked. `/health` stays open. The server
  keeps a SHA-256 digest of the token, compares digests and never logs the token. Off loopback
  `serve-api` now refuses to start without the token as well as `DATACRAFT_DATA_ROOT`, so the
  `datacraft/jvm` image starts only with `-e DATACRAFT_API_TOKEN`. Both stack files require the
  variable like every other secret: an existing `deploy/compose/.env` needs a
  `DATACRAFT_API_TOKEN` line (`openssl rand -hex 32`), and callers of the API must send the
  header. `deployment_env.py init` generates the token, and `check` rejects a missing, weak,
  placeholder or reused one.
- The API runs at most `--max-concurrent-runs` jobs at one time (default 4). A further run request
  gets 503 `busy` with `Retry-After: 1` at once instead of starting another job; reads and
  requests that fail before they run take no place. A run requested while the server is closing
  gets the same 503: the JDK server still reads requests from the connections it already has
  during its grace period, and a run started then was cut off when the period ended.
- `cicd/security/check_advisories.py` asks OSV about every version the repository pins: the
  dependencies the root POM manages, Airflow (with `apache-airflow-core`, which the meta-package
  installs at its own version and against which advisories are filed separately), pyspark, the
  FAB provider floor, shellcheck-py, pyright and the actions of the workflows, each by its
  repository in lower case and at the full release its commit is commented with.
  `.github/workflows/advisories.yml` runs it every Monday, on demand and when a pinning file
  changes. An advisory fails the run (exit 1), and so does an OSV that cannot be asked or an
  answer whose pages do not end (exit 2). On 2026-10-09 none of the 26 pins had an advisory.
- **BREAKING for Swarm deployments:** the Redis of the Swarm stack demands a password. The stack
  starts it with `--requirepass` and puts the same `REDIS_PASSWORD` into the Celery broker URL of
  the Airflow services. `deployment_env.py init` generates the value, and `swarm-deploy.sh` stops
  before it deploys when the value is missing, shorter than 32 URL-safe characters or equal to
  another secret, without printing it. An `.env` written earlier needs a `REDIS_PASSWORD` line
  (`openssl rand -hex 32`). The Compose stack has no Redis and is not affected.
- The overlay network of the Swarm stack is created with `encrypted: "true"`, so what crosses from
  one node to another on it is encrypted; the nodes must allow ESP (IP protocol 50) between each
  other. Docker does not change an existing network: remove the stack and deploy it again
  (`docker stack rm datacraft` keeps the volumes). Both settings run in the one-node rehearsal
  below, which also requires Redis to refuse a client without the password; encrypted traffic
  between two nodes has not been exercised.

#### Fixed
- **BREAKING:** `csv-to-parquet`, and `row-count` on CSV, turned bytes that were not valid UTF-8
  into U+FFFD and reported SUCCEEDED, so a GBK or Latin-1 export became damaged text. Both jobs
  now decode the input strictly before reading it and fail with "requirement failed: input is not
  valid <charset>: <n> line(s) cannot be decoded, the first in <file>; set encoding to the charset
  the data was written in"; `csv-to-parquet` fails before it writes. Name the charset with the new
  `encoding` parameter to convert such a file. A conversion that used to succeed with damaged
  output now fails. A file that begins with the UTF-8 byte order mark is UTF-8: under any other
  encoding the job fails and says so, where the mark's three bytes used to be decoded in that
  charset and to end up in the first column's name.
- `fail` in `cicd/lib.sh` printed a message with a line break as an annotation that ended at its
  first line, the rest becoming ordinary log output (the HTTP check of the image smoke test builds
  such a message). The message is now escaped as a workflow command requires.
- `docs/README.md` still listed the container and Compose smoke tests under `tests/smoke`, and
  `design/architecture.md` said a storage adapter could be added without touching the plain-JVM
  jobs, although `InputFiles` builds a `LocalStorageService` itself. Both describe the code now.
- The evaluation report's label colour was below a 4.5:1 contrast on all three surfaces of its
  light theme (4.0:1 on the page ground, 4.4:1 on white, 3.7:1 on the sunken tone); it is now
  5.0, 5.5 and 4.6:1.

#### Added
- `encoding` for the Spark CSV jobs: the name or alias of any charset the JVM supports that
  encodes ASCII as ASCII (UTF-8 by default; GBK, GB18030, Big5, Shift_JIS, the ISO-8859 and Windows
  code pages). UTF-16, UTF-32, EBCDIC, an unknown name and a blank value fail before Spark starts.
  Spark 4 accepts only seven charsets by itself, so for any other the job sets
  `spark.sql.legacy.javaCharsets=true` on its own session. Both data DAGs take `encoding` in their
  trigger configuration.
- `cicd/step.py`, the shell of every `run:` step (`defaults.run.shell` in both workflows). It runs
  the step with `bash -e`, passes the output through and keeps the exit status; when the step
  fails on a runner it adds an error annotation with the step's command, the first lines that name
  a failure and the last 30 lines of output, within the 4096 characters the runner keeps. The
  step ends when its command does, also when the command left a process running that keeps the
  output open.
  Annotations are public, job logs are not, so a failure can be diagnosed without access to the
  repository.
- `diagnose TITLE COMMAND...` in `cicd/lib.sh` prints a command's output as a named group of the
  log, and `cicd/step.py` repeats the last eight groups of a failed step as annotations of their
  own. `smoke-compose.sh` reports the log of each service, the Airflow task logs and the container
  states this way before it removes a failed stack, and removes the stack silently, so the last
  lines of a failed step are no longer the removal of its containers.
- `cicd/images/smoke-swarm.sh`, a third step of the `containers` job: the Swarm deployment of the
  deployment guide, rehearsed on a swarm of one node. It starts a registry on loopback, pushes
  both images under an exact tag and runs `swarm-deploy.sh` and `airflow-init.sh` as an operator
  does. Every long-running service must run its current tasks (a service with a health check
  counts once it is healthy), `datacraft-api` must have no published port and answer its token
  only on the overlay network, the generated admin must sign in through the routing mesh, a worker
  must be able to write the data volume the API only reads, and `datacraft_engine_jobs` must run
  through Redis and a Celery worker. Then it deploys the same images under a second tag: the
  one-shot initializer must run again, the idle worker must stop for its replacement, the earlier
  run must still be there and the DAG must run again. One node says nothing about placement,
  failover or traffic between nodes. The script refuses to run outside CI, next to an existing
  `.env` and on a Docker engine that is already part of a swarm.
- `cicd/images/check_access.py`: the credential check of a deployed stack, used by both stack
  scripts in place of a script inside `smoke-compose.sh`. `--airflow URL` requires a token for the
  admin password and none for another one; `--api URL` requires `/jobs` to open for the API token
  only. It reads the credentials from the stack's `.env` or from the environment and prints none.
- `notice` in `cicd/lib.sh`, and notices from `check_test_counts.py` (tests executed per module),
  `smoke-images.sh` and `smoke-compose.sh` (what was verified), as evidence of a passing run that
  can be read through the same public API.
- `make checks`: the checks CI's `build` job runs on the test reports and the jar after `verify`.
- Tests. JVM: 21 new test cases, 304 in all (Linux runs 297, Windows 287): the token and its
  order among the checks, the run limit and its release on every path, a run requested while the
  server closes, the configuration's validation and redaction, the `serve-api` rules, the
  encoding parameter, strict decoding for UTF-8, GBK, Latin-1, gzip and directory input, a
  partition directory of any name, the byte order mark, a line longer than the decoding buffer,
  and a GBK conversion. Python: `tests/ci` 99
  (the step wrapper, the helpers of `cicd/lib.sh`, the advisory check, the credential check
  against a stand-in stack, the Swarm rehearsal against a recording Docker stub, two workflow
  rules, the count notice), `tests/deploy` 54 (the token and the Redis password in the stacks, in
  `deployment_env.py` and in `swarm-deploy.sh`, the encrypted network, the Resolver option),
  `tests/orchestration` 17 (the DAG parameter). The Airflow runtime smoke test converts a GBK
  file with `encoding=GBK`.
- Sixty-six deliberate breakages of the new rules, each of which a test must notice. One of
  them found a weak test: with the token ignored, a test that expects `serve-api` to refuse a
  malformed token blocked in the server it had started instead of failing. Every such call in
  `RunnerSpec` now has a 30 second limit.
- Two independent reviews of this round's first commit found defects in it, each reproduced by a
  test that failed before its fix. In the decoding check: a partition directory named `value`
  took the place of the line column, so its files were not checked, and a numeric one made a
  valid input fail; the byte order mark above; and a long line was held once more than needed,
  as decoded text, which the check now discards as it goes. In the HTTP API: the run accepted
  during shutdown. In `cicd/step.py`: a failure line among the last 30 vanished when those lines
  were cut for size, and a step did not end while a process it had left running kept its output
  open. In the advisory check: advisories filed against `apache-airflow-core` alone were never
  asked for, a paged answer was read as complete, an action in a subdirectory or written with
  capitals could not match, and a pin commented with a major tag only (`# v7`) was judged against
  version ranges it cannot be placed in; `check-actions-pinned.sh` now requires `vX.Y.Z` as its
  message always said. In `smoke-images.sh`: the check that the API image refuses to start
  without a token had no time limit, so an image that did start would have held the job until
  its timeout.

#### Changed
- Maven 3.9.16 -> 3.10.0, through the wrapper and in the builder image
  (`maven:3.10.0-eclipse-temurin-25`). The pinned SHA-256 was computed from a download whose
  SHA-512 matches the value published on Maven Central and on downloads.apache.org.
  `.mvn/maven.config` (new) sets `-Daether.remoteRepositoryFilter.prefixes.resolvePrefixFiles=false`:
  Maven 3.10's Resolver otherwise asks every repository a dependency's POM names for a prefix
  file on each online build and warns when one is unreachable or serves an expired certificate.
  `Dockerfile.build` copies `.mvn/` before its first Maven run. Both Maven versions compute the
  same class path, in the same order, for all eight modules (`dependency:build-classpath`, test
  scope); the note of 2026-10-07 about a changed order did not reproduce.
- `serve-api`'s refusal off loopback names what is missing, for example "serve-api refuses --host
  0.0.0.0 without DATACRAFT_API_TOKEN and DATACRAFT_DATA_ROOT: off loopback, callers must present
  a token and file jobs must be confined to a data root. Bind 127.0.0.1 or set them." The old
  text named only the data root.
- `deployment_env.py check` says "datacraft-api has no TLS and may only be published on loopback"
  and "datacraft-api may only mount volumes read-only"; both messages used to begin with "The
  unauthenticated datacraft-api".
- The run check order of the HTTP API is token (401), method (405), `Origin` (403), request syntax
  (400), job lookup (404), free capacity (503), then the run.
- Test-count floors on Linux: api 28 (was 17), cli 31 (was 28), spark 59 (was 52); on Windows
  spark 49 (was 44).
- Dependencies, rechecked on 2026-10-09: spotless-maven-plugin 3.10.3 -> 3.10.4,
  actions/upload-artifact v7.0.1 -> v7.0.2, actions/download-artifact v8.0.1 -> v8.0.2,
  actions/setup-node v7.0.0 -> v7.1.0. Still not adopted: google-java-format 1.37.0, whose
  formatter step fails on the first Java file under Spotless 3.10.4 as well. Spark 4.2.0, Airflow
  3.3.2 and the other pins are still the newest releases.
- The evaluation report is at v4.2. It maps every item the previous version listed as open to
  what was done about it, records the two reviews, the 66 deliberate breakages and the four CI
  runs, lowers the Swarm item from P1 to P2 (more than one node remains unverified) and puts the
  overall score at 4.4, from 4.2.

### CI repair, module review and pipeline layout (2026-10-07)

The `containers` job had failed on GitHub since the 2026-09-26 restructure: runs 36220947705 and
36247558847 passed `build`, `dags`, `scripts` and `compose` and failed in the image build. The
2026-09-26 round did not record this, because it assumed that pushes would not start a run and
never looked. This round fixes the cause, adds a check that reproduces it without Docker, moves the
remaining pipeline logic into `cicd/`, and fixes what a review of every module found. The JVM
suite was also run on Linux (WSL, Temurin 25.0.4.1) before the push, which is how the last item
under Fixed was found. The push passed all five jobs (commit `0e97d8b`, run 37619216939), the first
complete `containers` run since the restructure. Items marked **BREAKING** need action from
callers or scripts.

#### Fixed
- **The builder image could not package the jar.** The root POM gave Surefire
  `<skip>${surefire.skip}</skip>` (added on 2026-09-26). An explicit `skip`, even one that resolves
  to `false`, replaces the parameter's default `${maven.test.skip}`, and `Dockerfile.build`
  packages with `-Dmaven.test.skip=true` in a Docker build context that has no `tests/`. Surefire
  therefore ran, found nothing and failed with "No tests to run!". The `surefire.skip` property is
  removed: the root configuration sets no `skip`, `datacraft-spark` and `datacraft-cli` set a
  literal `<skip>true</skip>` in their own POM, and the new `maven-test-skip` profile maps
  `maven.test.skip=true` to `skipTests`, the only flag scalatest-maven-plugin reads.
- `csv-to-parquet` could replace an existing destination with an empty dataset and report
  SUCCEEDED. Spark's file listing skips names that start with `_` or `.`, so with a `schema` such
  an input file, a directory of such files and an empty directory all read as zero rows. Both
  Spark jobs now fail with "requirement failed: input contains no data files (Spark skips names
  starting with _ or .)", `csv-to-parquet` before it writes and `row-count` instead of counting 0.
- The `csv-profile` heap budget, a quarter of the heap, was per run, while the HTTP API runs
  requests concurrently, so a handful of simultaneous requests could exhaust the heap. A JVM now
  loads one file at a time and further runs wait their turn.
- `serve-api` ended in an uncaught `BindException` with a stack trace when its port was in use.
  It now prints one line, "serve-api cannot listen on <host>:<port>: <cause>", and exits 1.
- The HTTP API answered 400 `invalid_request`, without a log record, to any
  `IllegalArgumentException` raised after request parsing, for example by a job catalog. Only
  parsing the request answers 400 now; anything later is a logged 500.
- `LocalFiles.copy`, and so `LocalStorageService.copy`, turned a directory source into an empty
  directory that replaced the target file; it now fails with "Copy source is not a regular file:
  <source>". `LocalFiles.listRegularFilesRecursively` followed a Windows junction to an ancestor
  until the path grew too long; it no longer enters junctions.
- `DataCraftConfig.withPrefix` produced a blank key for an entry whose key equals the prefix; that
  entry is now left out.
- A rejected `expectedRows` or `maxBytes` reached the engine's ERROR log, line breaks included,
  through the chained `NumberFormatException`; the exception no longer has that cause.
- `cicd/lint/check-actions-pinned.sh` could be bypassed: a flow-style step
  (`- { uses: owner/repo@v1 }`), a quoted key or a value on the next line passed unseen, and the
  release comment its message demanded was never checked. It now accepts only
  `uses: owner/repo@<40-character SHA> # vX.Y.Z` and local `./` actions. As a line check it also
  fails on what it could misread: another spelling of the key (flow style, a quoted or explicit
  key), a `uses:` in a comment, an escape in a quoted key, an alias used as a key. It fails as
  well when the workflow directory has no workflow file or the default directory uses no action.
- `cicd/build/check-jar-contents.sh` passed its `module-info.class` check when `unzip` itself
  failed, and a jar without the Jackson `pom.properties` stopped it without a message.
  `check-spark-suite.sh` and `check-stack-files.sh` could exit non-zero without saying why.
- `EngineHttpServerTest.closeDrainsInFlightRunBeforeStopping` failed on Linux when a connection
  that reached the backlog was reset as the listener closed ("Connection reset by peer"); the
  test now retries until the connection is refused.

#### Changed
- **BREAKING:** the two image smoke scripts are pipeline steps and moved into `cicd/`:
  `tests/smoke/container_smoke.sh` is `cicd/images/smoke-images.sh`, and
  `tests/smoke/compose_smoke.sh` is `cicd/images/smoke-compose.sh`. They use `cicd/lib.sh`, the
  Airflow image runs `cicd/airflow/check_security_floor.py` instead of an inline copy of the
  floors, the Compose smoke test waits for all three image-baked DAGs (it used to check one), and
  a failed run prints the task logs before the stack is removed.
- **BREAKING:** `csv-profile` accepts `maxBytes` from 1 to 1073741819 (it was 2147483639). The
  decoded text of a larger file may not fit one String, so such a run ended in an
  `OutOfMemoryError` whatever the heap size.
- `.github/workflows/ci.yml`: every `run:` step is one command. The conditional
  `apt-get install shellcheck` is replaced by `cicd/lint/install-shellcheck.sh`, which installs
  ShellCheck 0.11.0 from the PyPI package `shellcheck-py` (the runner image ships 0.9.0), and the
  "Record toolchain versions" step is gone. The `containers` job needs `build`, `scripts` and
  `compose`. `setup-java` in `build` sets `check-latest: true`, because the build enforces a JDK
  patch floor. The `dags` job calls `python3` throughout.
- `cicd/lint/check-shell-scripts.sh` checks every `*.sh` git knows instead of four fixed globs,
  follows sourced files, and fails on any ShellCheck finding, style notes included (it was
  warning severity).
- `cicd/build/check_test_counts.py` keeps floors per platform (`--platform linux|windows`, default
  the host), so the gate also works on a Windows workstation, where it used to report two modules
  below their Linux floors. Linux floors: api 17, common 7, config 13, engine 32, io 57, jobs 70,
  cli 28, spark 52; on Windows io 59, jobs 68, spark 44.
- The `datacraft/jvm` image starts the JVM with `-XX:+ExitOnOutOfMemoryError`, so an API that runs
  out of memory exits and is restarted instead of staying up without answering.
- `.gitignore` and `.dockerignore` exclude copies of an env file (`**/.env.*`, keeping
  `deploy/compose/.env.example`), and `.dockerignore` excludes `*.log`, `*.iml`, `*.ipr` and
  `*.iws` at any depth; Docker anchors a pattern without `**/` at the context root.
- The ScalaTest text report is written without ANSI colour codes (`filereports` `W`).
- The CLI help for `--lifecycle` says that no job reads it. `ParameterKeys` and `EngineJson`
  document what they are used for today; the serialisation error message is "Failed to serialise
  JSON.".
- Dependencies, rechecked on 2026-10-07: scopt 4.1.0 -> 4.2.0, Apache MINA SSHD 2.19.0 -> 2.20.0
  (test), Checkstyle 14.1.0 -> 14.3.0, scala-maven-plugin 4.9.10 -> 4.10.0. Not adopted:
  google-java-format 1.37.0, with which Spotless 3.10.3, the newest release, fails on every Java
  file; and Maven 3.10.0 (released 2026-09-27), which builds this project and produces a jar
  with the same contents, but whose new Resolver adds a warning about an unreachable third-party
  repository to an online build and changes the class-path order. Maven stays at 3.9.16, the
  newest 3.9 release, until that is decided on its own.

#### Added
- `cicd/build/check-image-build.sh` runs the Maven command of `Dockerfile.build` in a copy of the
  Docker build context, which `cicd/build/docker_context.py` computes from `.dockerignore` with
  the rules of Docker's pattern matcher. It needs no Docker, so the `build` job, and any
  workstation, shows whether the builder image would still compile.
- `python_command` in `cicd/lib.sh` picks the first of `python3` and `python` that runs (a
  Windows Store alias named `python3` only exits non-zero); `PYTHON` overrides it.
- Tests. JVM: 21 new test cases, 283 in all (Linux runs 276, Windows 268), among them the
  occupied port, the complete seven-job catalog, the HTTP check order and decoding rules, the
  serialised `csv-profile` runs, inputs without data files, and the two limits of the Spark CSV
  reader that the contract now states (bytes that are not UTF-8 become U+FFFD; a quoted CRLF is
  stored as LF). `tests/ci` grew from 19 to 43: the build-context computation, a static guard on
  the three POM settings above, the pinned-action and Spark-suite checks run against fixtures, and
  stricter workflow rules (no shell operators in a `run:` step, a mention in a comment is not a
  use, no shell script outside `cicd/` and `deploy/scripts/`). `tests/deploy` checks that every
  path a Dockerfile copies is in the build context, that `Dockerfile.build` lists every module
  POM, the API image's entry point and the env-copy ignore rules.

#### Removed
- Unused members: `AppInfo.PROJECT_ID` and `DISPLAY_NAME`, `CommandLineArgs.appName`,
  `EngineHttpServerConfig.local` and `onAllInterfaces`.

### Repository restructure, warning cleanup and dependency currency (2026-09-26)

The repository is organised by responsibility: JVM source modules under `modules/`, every test
under `tests/`, the CI/CD pipeline logic under `cicd/`, the English design documents under
`design/` and all other documentation under `docs/`. Files were moved with `git mv`, so
`git log --follow` keeps their history. ArtifactIds, the groupId, the version, the Java and Scala
packages and the jar name are unchanged, and the CLI, the HTTP API and the DAGs behave as before:
the breaks are in paths, build commands and the JDK floor. Any compiler warning now fails the
build, and a local `./mvnw -o spotless:apply verify` on JDK 25.0.4.1 prints 623 lines instead of
6,715, with no warning instead of 32. Dependencies were checked on 2026-09-26 against Maven
Central, PyPI, npm, Docker Hub, GitHub and the OpenJDK vulnerability advisories. The current
evaluation, its evidence and the residual risks are in the
[evaluation report](reports/evaluation-report.html) (Chinese). Items marked **BREAKING** need
action from developers or from scripts that drive the build.

#### Changed
- **BREAKING:** the eight JVM modules moved under `modules/`, grouped by responsibility:
  `modules/core/` (`datacraft-common`, `datacraft-config`, `datacraft-engine`), `modules/io/`
  (`datacraft-io`), `modules/processing/` (`datacraft-jobs` for plain-JVM jobs, `datacraft-spark`
  for Spark) and `modules/interfaces/` (`datacraft-api` for HTTP, `datacraft-cli` as the process
  entry point). The root `pom.xml` lists them by path. The shaded jar is now
  `modules/interfaces/datacraft-cli/target/datacraft-cli.jar`.
- **BREAKING:** Maven selects a module by artifactId, for example
  `./mvnw -pl :datacraft-cli -am package`; a bare `-pl datacraft-cli` names a directory that no
  longer exists. The Makefile, `build-jar.sh`, `build.ps1` and `Dockerfile.build` use
  `:datacraft-cli`.
- **BREAKING:** all tests live under `tests/`. JVM tests moved from `<module>/src/test/{java,scala}`
  to `tests/jvm/<artifactId>/{java,scala}`: the root pom sets `testSourceDirectory` to
  `${datacraft.tests.dir}/java`, where `datacraft.root` is `${maven.multiModuleProjectDirectory}`
  and `datacraft.tests.dir` is `${datacraft.root}/tests/jvm/${project.artifactId}`;
  scala-maven-plugin derives `../scala` from it; test resources come from
  `tests/jvm/<artifactId>/resources` and the shared `tests/jvm/resources`. The other suites moved
  as follows: `orchestration/airflow/tests/test_dags.py` to `tests/orchestration/`;
  `orchestration/airflow/tests/runtime_smoke.py` to `tests/smoke/airflow_runtime_smoke.py`;
  `deploy/tests/container_smoke.sh` and `compose_smoke.sh` to `tests/smoke/`; the deployment script
  and template tests from `deploy/tests/` to `tests/deploy/`;
  `deploy/tests/test_check_test_counts.py` to `tests/ci/`; and
  `deploy/tests/test_docs_consistency.py` and `deploy/tests/cloud-costs.test.cjs` to
  `tests/docs/`. The CI tools themselves are not tests: `.github/scripts/check_test_counts.py`
  and `.github/scripts/JschAlgorithmsProbe.java` moved to `cicd/build/` (see Build and CI).
- **BREAKING:** the root pom property `test.nio.jvm.args` is renamed `test.jvm.args` and also
  quiets test logging. It is `-Djdk.net.unixdomain.tmpdir=${project.build.directory}
  -Djava.util.logging.config.file=${datacraft.root}/tests/jvm/resources/logging.properties
  -Ddatacraft.test.log.level=${datacraft.test.log.level}`, with `datacraft.test.log.level`
  defaulting to `off`. java.util.logging has no console handler in tests, which assert the
  failures they provoke; Log4j 2 in the Spark test JVMs
  (`tests/jvm/resources/log4j2-test.properties`) logs at `${sys:datacraft.test.log.level:-off}`, so
  `./mvnw test -Ddatacraft.test.log.level=info` brings Spark's output back.
- **BREAKING:** `README.md` and `CHANGELOG.md` moved to `docs/`; GitHub shows `docs/README.md` on
  the repository page when the root has none. `design/` holds the English architecture and design
  documents: `design/architecture.md` (formerly `docs/architecture.md`), `design/data-contracts.md`
  (formerly `docs/data-processing.md`) and the new `design/build-and-quality.md` and
  `design/decisions.md`. `docs/guides/` holds the English development, usage and Airflow guides
  (`airflow.md`, formerly `orchestration/airflow/README.md`) and the Chinese deployment guide
  (`deployment.md`, formerly `docs/deployment/cloud-and-deployment.md`). `docs/reports/` holds the
  evaluation report and `pricing-evidence.md` (Chinese), with the calculator at
  `docs/reports/assets/cloud-costs.js` (both formerly in `docs/deployment/`).
- The evaluation report moved from `PROJECT-REVIEW.html` to `docs/reports/evaluation-report.html`
  and was rewritten as version 4.0, the single Chinese report, which absorbs the cloud platform
  decision and the interactive cost calculator from `CLOUD-DEPLOYMENT-ANALYSIS.html`. It is
  organised as executive summary, scope and method, technical architecture (inline diagrams of
  the runtime view, the enforced module layers and the single-host deployment), quality and
  verification, security, the cloud platform analysis (constraints, candidate prices, a
  break-even chart with crossover hours, qualitative factors, sensitivity analysis, selection
  rules and pre-purchase acceptance checks), scores and risks; this round's details and the
  history are appendices.
- `docs/reports/assets/cloud-costs.js` is a pure calculation module (a browser global
  `CloudCosts` and a CommonJS export); the report page owns all DOM wiring.
- Dependency updates: spotless-maven-plugin 3.10.0 -> 3.10.3, maven-compiler-plugin 3.15.0 ->
  3.16.0, maven-surefire-plugin 3.5.6 -> 3.6.0, maven-install-plugin and maven-deploy-plugin
  3.1.4 -> 3.2.0, scalatest 3.2.19 -> 3.2.20. Already the latest stable releases and unchanged:
  Java 25 (target), Spark 4.2.0 and pyspark 4.2.0 (4.3.0 is only a release candidate), Scala
  2.13.18 (Spark's own patch), Jackson 2.22.3 (Jackson 3.2 exists, but Spark pins Jackson 2, so a
  migration is not advisable), JUnit 6.1.3, JSch 2.28.7, scopt 4.1.0, sshd 2.19.0, Checkstyle
  14.1.0, google-java-format 1.36.1, scalafmt 3.11.5, scala-maven-plugin 4.9.10,
  scalatest-maven-plugin 2.2.0, Maven 3.9.16 (Maven 4 is not GA), Maven Wrapper 3.3.4, Airflow
  3.3.2 with the providers fab 3.9.0, sftp 6.0.1, ssh 6.0.1 and standard 1.19.0, the six GitHub
  Actions (pinned to the SHAs of their newest tags), and the floating image tags
  `eclipse-temurin:25-jre` (now 25.0.4.1+1), `postgres:18` (18.6) and `redis:8` (8.10.2).
- **BREAKING:** the build requires JDK 25.0.4.1 or newer, the out-of-band update for the OpenJDK
  vulnerability advisory of 2026-08-18 (25.0.4 and earlier are affected). The Enforcer's
  `requireJavaVersion` is `[25.0.4.1,)` (it was `[25,)`, with a separate WARN-level rule below
  25.0.3, which is removed); CI's `setup-java`, the builder image and the workstation all resolve
  to 25.0.4.1. `container_smoke.sh` requires the JRE of both images to be at least 25.0.4.1.
- `spark.test.jvm.args` matches Spark 4.2's own launcher options (`JavaModuleOptions`):
  `--sun-misc-unsafe-memory-access=allow` and `--enable-native-access=ALL-UNNAMED` are added;
  `--add-opens=java.base/sun.security.action=ALL-UNNAMED` (the package is gone in JDK 25) and the
  obsolete `-Djdk.reflect.useDirectMethodHandle=false` are removed.
- Surefire is skipped (`surefire.skip=true`) in the ScalaTest-only modules `datacraft-spark` and
  `datacraft-cli`, replacing `surefire.failIfNoTests=false` there; scalatest-maven-plugin runs
  their tests as before.
- `build-jar.sh` and `build.ps1` prefer the pinned, checksum-verified Maven Wrapper and fall back
  to a Maven on `PATH` (the reverse of the previous order).
- The DAGs declare task order with `chain(...)` from `airflow.sdk` instead of bare `a >> b`
  expression statements, and the SFTP DAG imports its provider operator before the local helpers;
  the task dependencies are unchanged.
- The shaded jar's manifest is the CLI module's own: dependency manifests are filtered out, and the
  ManifestResourceTransformer adds `Main-Class`, `Multi-Release`, `Implementation-Title`,
  `Implementation-Version` and `Build-Jdk-Spec`.
- `.gitignore` is regrouped by purpose; the stray template negations (`!.mvn/` and the
  `src/main`/`src/test` `target`/`build` exceptions) and the duplicate `/target/` are removed, and
  the IDE template's `build/` is anchored to the root (`/build/`): unanchored, it hid `cicd/build/`
  from git. No tracked file changes its ignore status.

#### Added
- Module responsibilities are enforced. Every module except `datacraft-cli` runs an Enforcer
  `enforce-module-boundaries` rule (`bannedDependencies`) that fails `validate` when the module
  depends on a project module outside its allow-list; the message points at
  [`design/architecture.md`](../design/architecture.md), "Module responsibilities". Allowed:
  `datacraft-common` none; `datacraft-config`, `datacraft-io` and `datacraft-engine` only
  `datacraft-common`; `datacraft-jobs` `datacraft-common`, `datacraft-engine` and `datacraft-io`;
  `datacraft-spark` and `datacraft-api` `datacraft-common` and `datacraft-engine`. Every rule except
  `datacraft-spark`'s also bans Spark (`org.apache.spark`), which `datacraft-spark` uses as
  `provided`; `datacraft-cli` is the composition root and has no rule. A trial dependency of
  `datacraft-api` on `datacraft-io` fails `validate` with the rule's message.
- Platform tags replace skipped and canceled tests: JUnit `@Tag("posix-only")` (symbolic links,
  `?` in file names) and `@Tag("windows-only")` (NTFS junctions), and the ScalaTest tag `PosixOnly`
  (`posix-only`: symbolic links, and Hadoop local writes that need winutils on Windows). The
  `windows-host` and `posix-host` profiles, activated by OS family, set `test.excluded.tags`, which
  feeds Surefire `excludedGroups` and scalatest-maven-plugin `tagsToExclude`. No module reports
  skipped or canceled tests any more, and Linux CI runs every `posix-only` test.
- `.mvn/jvm.config` passes `--enable-native-access=ALL-UNNAMED` and
  `--sun-misc-unsafe-memory-access=allow` to the Maven JVM, so JDK 25 no longer warns about native
  access and `sun.misc.Unsafe` use by build plugins (Spotless and zinc use `sun.misc.Unsafe`).
- `pyrightconfig.json`: pyright checks `orchestration/`, `deploy/`, `tests/` and `cicd/` as Linux
  code with Python 3.12 semantics in `standard` mode. Missing Airflow, provider, paramiko, pyspark
  and packaging imports are not reported in `orchestration/airflow/dags`, `tests/orchestration`,
  `tests/smoke` and `cicd/airflow`, which need the Airflow environment. pyright 1.1.414 reports 0
  errors, 0 warnings and 0 informations.
- `cicd/`, the CI/CD pipeline logic, grouped by the job that runs it: `cicd/build/`
  (`check-maven-wrapper.sh`, `check_test_counts.py`, `check-spark-suite.sh`, `smoke-cli-jar.sh`,
  `check-jar-contents.sh` with `JschAlgorithmsProbe.java`, `check-cli-exit-codes.sh`),
  `cicd/airflow/` (`install-airflow.sh`, `check_security_floor.py`), `cicd/lint/`
  (`check-shell-scripts.sh`, `check-actions-pinned.sh`) and `cicd/stacks/`
  (`check-stack-files.sh`), with shared helpers in `cicd/lib.sh`. The scripts run outside GitHub
  Actions and report `::error::` annotations only on a runner.
- `tests/ci/test_workflow.py`: every `run:` step is a single command, the scripts it names exist,
  every file in `cicd/` is used by the workflow or another `cicd/` script and is not git-ignored,
  and no test lives in `cicd/`; with a POSIX bash it also runs the pinned-action check against
  pinned and unpinned samples.
- `CloudCosts.lowerBound()` adds only the known charges for plans with unverified extras, where
  `total()` refuses to give a figure; for complete plans it equals `total()`.
- Test dependencies of `datacraft-io`: `org.apache.sshd:sshd-mina` 2.19.0 and
  `org.slf4j:slf4j-nop` 2.0.20 (`slf4j-api` 2.0.20 is managed in the root pom).

#### Removed
- Unused build configuration: maven-failsafe-plugin (there were no `*IT` tests; Surefire's `*IT`
  excludes went with it), the `release-artifacts` profile with the maven-source-plugin and
  maven-javadoc-plugin versions, and the `dependency-audit` profile.
- `CLOUD-DEPLOYMENT-ANALYSIS.html`, merged into the evaluation report, and
  `docs/engineering-report/`: the content of `index.html` and `maven-build.html` moved into
  `design/architecture.md`, `design/build-and-quality.md` and `design/decisions.md`, and their
  stylesheet `assets/report.css` is gone with them; the dated records `2026-09-19-review.md` and
  `2026-09-25-review.md` are superseded by the evaluation report, and their history stays in this
  changelog and in git.

#### Fixed
- The three warnings the stricter compilers found: `DataCraftException` declares an `@Serial`
  `serialVersionUID`; `SftpClient` passes the password to JSch's `setPassword(byte[])` (UTF-8, as
  the deprecated `String` overload did) and zeroes its copy; `CliParser` splits `--param` at the
  first `=` without a non-exhaustive pattern match, with the same result.
- The shaded jar kept only the first dependency `NOTICE`, dropping jackson-core's additional
  third-party notices; the ApacheNoticeResourceTransformer now merges them. The byte-identical
  Apache-2.0 `META-INF/LICENSE` of jackson-core and jackson-databind is filtered so that
  jackson-annotations' copy remains, and maven-shade reports no overlapping resources.
- On Windows the embedded SFTP test server printed uncaught "Executor has been shut down" traces,
  because sshd's default NIO2 transport shut its executor down before IOCP delivered a pending
  accept's failure. The server now uses the selector-based MINA transport (`sshd-mina`).
- SLF4J's no-provider warning from the embedded SSH server, now bound to `slf4j-nop` in tests.
- The cost calculator attached its hour-preset click handler to every `[data-hours]` element,
  including the price cells, so clicking a price changed the hours input.
- pyright findings: Optional handling in tests, typed test helpers, paramiko constants imported
  from `paramiko.common` and `paramiko.sftp` and the interfaces' parameter names in the runtime
  smoke test, and the DAGs' unused `a >> b` expression statements (now `chain(...)`).

#### Build and CI
- **BREAKING:** javac runs with `-Xlint:all` and `failOnWarning=true`, and scalac with `-Werror` in
  addition to `-deprecation -feature -unchecked -Xlint`, so any compiler warning fails the build.
  A local build on JDK 25.0.4.1 prints no warning at all.
- **BREAKING:** the `dags` and `scripts` jobs run Python 3.13 (was 3.12), the Python of the
  `apache/airflow:3.3.2` image. Reproduce CI with Python 3.13. The `scripts` job runs Node 24, the
  active LTS (was 22).
- The workflow only orchestrates: `.github/workflows/ci.yml` keeps the triggers, permissions,
  runners, pinned toolchain actions and job order, and every step runs one command, a `cicd/`
  script or a test entry point in `tests/`. The inline shell it used to carry (wrapper checksum,
  Spark suite, jar smoke, manifest and Jackson checks, exit codes, pinned actions, shell lint,
  stack-file validation) moved into `cicd/` unchanged in behaviour, except that
  `cicd/stacks/check-stack-files.sh` refuses to run while `deploy/compose/.env` exists instead of
  overwriting it, and the scratch directories are removed afterwards.
- Build job: `CLI_JAR` names the jar for the `cicd/build` checks and the artifact upload; the
  test-count gate is `cicd/build/check_test_counts.py`, whose `MODULE_DIRS` maps each module to its
  directory (a test in `tests/ci` checks it against the pom's `<modules>`); the Spark report is read
  from `modules/processing/datacraft-spark/target/surefire-reports/`.
- `dags` job: `cicd/airflow/install-airflow.sh` installs `apache-airflow==3.3.2` and the providers
  under the official `constraints-3.3.2` file for the running Python (the script derives the
  version, as `Dockerfile.airflow` does), then `pyspark==4.2.0`;
  `cicd/airflow/check_security_floor.py` enforces Airflow 3.3.2 and FAB provider 3.9.0. It then
  runs `tests/orchestration` and `tests/smoke/airflow_runtime_smoke.py`; the `containers` job runs
  `tests/smoke/container_smoke.sh` and `tests/smoke/compose_smoke.sh`.
- `scripts` job, renamed "Script, documentation and type checks" (was "Deployment script lint"):
  `cicd/lint/check-actions-pinned.sh`; `cicd/lint/check-shell-scripts.sh`, which runs `bash -n`
  and ShellCheck at warning severity (was error) over every script in `cicd/`, `deploy/scripts/`
  and `tests/smoke/`; the `tests/deploy`, `tests/ci` and `tests/docs` suites;
  `node --test tests/docs/cloud-costs.test.cjs`; and `npx --yes pyright@1.1.414 --warnings`, a
  type-check gate that fails on errors and warnings.
- `compose` job: `cicd/stacks/check-stack-files.sh` holds the test-only secrets and the
  missing-secret rejections that the job's environment and inline steps held.
- `tests/docs/test_docs_consistency.py` checks the new layout: relative links in `docs/` and
  `design/` resolve and every page there is reachable from `docs/README.md`; Markdown and HTML
  documents live only in `docs/` and `design/`, and tests only in `tests/`; no file other than this
  changelog names a moved path or renamed property, a module path outside `modules/` or a module
  selected by directory name. The Java release, JDK path, `serve-api`, Airflow pin, stale wording
  and loopback-port checks remain; the Airflow pins are read from `cicd/airflow/install-airflow.sh`,
  whose constraints file must follow the running Python instead of naming a fixed version.
- Spotless formats `tests/**/*.java`, `tests/**/*.scala` and `cicd/**/*.java` from the root
  project (each module formats its own `src/main`), its whitespace rules also cover `design/`,
  `tests/` and `cicd/` text files, and Checkstyle reads each module's tests from
  `${project.build.testSourceDirectory}`.
- `Dockerfile.build` copies the module poms from their new paths, resolves dependencies with
  `-pl :datacraft-cli -am dependency:go-offline`, builds with
  `-pl :datacraft-cli -am package -Dmaven.test.skip=true` (the tests are not in the Docker context)
  and copies the jar from its new path. `.dockerignore` excludes `docs/`, `design/`, `tests/` and
  `cicd/` (it excluded only `docs/engineering-report/` of these before).
- Makefile: `PYTHON ?= python3`; `package` uses `-pl :datacraft-cli`; `dags` runs
  `tests/orchestration` with `$(PYTHON)`; `test-scripts` runs the `tests/deploy`, `tests/ci` and
  `tests/docs` suites and the calculator tests; `typecheck` runs pyright
  (`PYRIGHT ?= npx --yes pyright@1.1.414 --warnings`); `lint` runs the two `cicd/lint` checks.
- Test inventory: 262 JVM test cases, as before (`datacraft-common` 7, `datacraft-config` 12,
  `datacraft-io` 62, `datacraft-engine` 31, `datacraft-jobs` 67, `datacraft-spark` 48,
  `datacraft-api` 12, `datacraft-cli` 23). `datacraft-io` runs 56 of them on Linux (six
  `windows-only` excluded) and 57 on Windows (five `posix-only` excluded); on Windows
  `datacraft-jobs` runs 65 and `datacraft-spark` 41. The CI floors are unchanged. Python:
  `tests/deploy` 45, `tests/ci` 19 (two need a POSIX bash), `tests/docs` 13 and
  `tests/orchestration` 16 (needs Airflow), plus three smoke scripts; Node: 6 calculator tests.

### Review and hardening round (2026-09-25)

A reviewed round across the engine, API, CLI, IO, Spark, Airflow, images, build and CI. The JVM
suites now have 262 test cases (73 before this round). Dated record:
[`docs/engineering-report/2026-09-25-review.md`][review-2026-09-25].
Items that need action from callers or operators are listed under **Breaking**.

[review-2026-09-25]: https://github.com/liluyang1999/datacraft-lab/blob/41111897e665673c3097da71e5adfc95781e0a5a/docs/engineering-report/2026-09-25-review.md

#### Added
- **`datacraft-jobs`** module (`com.example.datacraft.jobs`; depends only on `datacraft-common`,
  `datacraft-engine` and `datacraft-io`). `JvmJobs.register` adds two plain-JVM data jobs to the
  CLI catalog, so `list-jobs`, the API and Airflow's `cli_task` see seven jobs. Both run under
  plain `java -jar` and in the `datacraft/jvm` image, reject case variants of their parameter names,
  and return FAILED with metrics when a quality gate does not match.
  - `csv-profile` profiles a small UTF-8 CSV file in memory with `CsvFiles`. Parameters: `input`,
    `header` (default `true`), `delimiter` (exactly one character, default `,`), `expectedRows` and
    `maxBytes` (1 to 2147483639, default 64 MiB). Metrics: `rows`, `columns`, `bytes`, `sha256`. A
    ragged record fails naming its 1-based record number, and the job refuses a file whose heap
    estimate exceeds a quarter of the maximum heap, before reading and again before parsing.
  - `file-checksum` streams any regular file through SHA-256, with an optional `expectedSha256`
    gate. Metrics: `bytes`, `sha256`.
- **`DATACRAFT_DATA_ROOT`** (trimmed; unset or blank means unconfined). When set, the `input` of
  `csv-profile` and `file-checksum` and the `input`/`output` of `csv-to-parquet` must lie strictly
  inside it. The JVM jobs read through `LocalStorageService`, refuse links below the root and never
  create a missing root. The `datacraft/jvm` image sets `DATACRAFT_DATA_ROOT=/opt/datacraft/data`,
  and in both stacks `datacraft-api` mounts the `datacraft-data` volume read-only there.
- HTTP API: `HEAD /health` and `HEAD /jobs` (`Allow: GET, HEAD`); a JSON 404
  `{"error":"not_found"}` for every unknown route; a 500 `{"error":"internal_error"}` backstop so
  every request is answered and closed; on close or SIGTERM a drain of up to 8 s for in-flight
  requests (longer runs are cut off).
- Engine: a failure the engine catches (anything a job throws, and an unknown job name) is logged
  once at `ERROR` ("Job <name> failed" with the stack trace) through `System.Logger`; a FAILED
  result that a job returns itself, such as a quality-gate mismatch, is not logged. stdout JSON and
  `--result-file` are unchanged.
- Swarm: a one-shot `airflow-init` service (bootstrap entrypoint, restart on failure after 10 s,
  pinned to the data node); bounded `json-file` logs (10 MB x 3) and the Compose healthchecks for
  the API server, scheduler, DAG processor and triggerer; warm Celery worker shutdown
  (`DUMB_INIT_SETSID=0`, `stop_grace_period` of `DATACRAFT_TASK_TIMEOUT_MINUTES`, default 60, plus
  30 s).
- `deployment_env.py check` also rejects publishing `datacraft-api` on anything other than
  `127.0.0.1` or `::1`, and any `datacraft-api` volume or bind mount that is not read-only (tmpfs is
  allowed).
- Build: an Enforcer rule `enforce-module-boundaries` fails `validate` if `datacraft-engine` depends
  on a project module other than `datacraft-common` or on Spark; a WARN-level Enforcer rule for JDK
  releases older than 25.0.3; surefire fails a module whose JUnit scan runs no tests
  (`surefire.failIfNoTests`, default `true`, `false` in `datacraft-cli` and `datacraft-spark`).
- Tests: SFTP integration tests against an embedded Apache MINA SSHD server (test-scoped
  `org.apache.sshd:sshd-sftp` 2.19.0); Windows-only junction tests; a Checkstyle modern-syntax
  fixture; deploy tests for the build entry points, `.dockerignore`, `.editorconfig`, the image
  build contract, the Swarm template, `swarm-deploy.sh`/`airflow-init.sh`, the test-count script
  and documentation consistency (relative links, stale claims, Java release and Airflow pins).
- CI gates: the Maven Wrapper must refuse a distribution with a wrong SHA-256 and no
  `maven-wrapper.jar` may be committed; per-module test-count floors after `./mvnw verify`
  (`.github/scripts/check_test_counts.py`; skipped, aborted and canceled tests do not count); the
  shaded jar must be Multi-Release, contain no `module-info.class`, pass a JSch Ed25519/X25519 probe
  and bundle Jackson at `jackson.version`; CLI exit codes on the real jar (`spark-version` exits 1
  and writes a FAILED result file; an unknown command, a malformed `--param` and a missing
  `--config` exit 2); a `csv-profile`/`file-checksum` smoke test including a failing `expectedRows`
  gate; an Airflow security floor (apache-airflow >= 3.3.2, FAB provider >= 3.9.0); missing-secret
  interpolation checks for both stack files.
- `container_smoke.sh` checks that the build context excludes `.env` and `backups/`, both images'
  JRE equals the freshly pulled Temurin and is at least 25.0.3, the API runs non-root and cannot
  modify its jar, `spark-version` on the JVM image answers HTTP 500 FAILED, `pip check` and the
  Airflow/FAB floors pass, and a fresh data volume is writable by an Airflow task with UID 1000.
  `compose_smoke.sh` checks `pull_policy: never` and the absence of a DAG bind mount, that the
  admin password from `.env` authenticates, and that `datacraft-api` runs non-root with a
  read-only data mount at `DATACRAFT_DATA_ROOT`.

#### Changed
- CLI: `--json` writes exactly one UTF-8 JSON line ending in LF on every platform, byte-identical
  to `--result-file`; stdout is written first, and a result file that cannot be written gives exit
  1 with `Failed to write --result-file <path>: <cause>`. The CLI refuses to start when a job name
  equals a control command. `Runner.run` returns the exit code, and only `main` exits. Help texts
  describe the new `--config`, `--master` and `--lifecycle` semantics.
- `DataCraftConfig`: skips one leading BOM; `getInt`/`getBoolean` tolerate surrounding whitespace;
  a malformed `\u` escape or a blank key fails with `Invalid configuration file: <file>: <reason>`,
  never echoing property values.
- Engine failure messages: an exception with a null or blank message reports its fully qualified
  class name (was the simple name); an `Error` reports `SimpleClassName: message`, or only the
  simple name when the message is blank.
- Spark jobs validate their parameters before a SparkSession starts. `expectedRows`,
  `spark.shufflePartitions` and a launcher `spark.sql.shuffle.partitions` get named range messages
  that never echo the value. Shuffle partitions fall back to spark-submit's
  `spark.sql.shuffle.partitions`, then 8. `spark.master`, `spark.appName` and `spark.warehouseDir`
  are trimmed, and a blank `spark.master` falls back to the launcher or `local[*]`. `mode=ignore` on
  an existing output reports `Skipped: <output> already exists (mode=ignore)`. The overlap guard
  canonicalises HDFS authorities and resolves scheme-less paths against `fs.defaultFS`. On a JVM
  without Spark, Spark jobs return FAILED with "Spark runtime is not on the classpath (missing
  <class>); launch Spark jobs with spark-submit".
- IO: `RemoteFileTransfer.download(String, Path)` is an atomic default method (a dot-prefixed
  `.part` sibling moved onto the target); `SftpClient.upload(Path, ...)` streams the file;
  `SftpClient.list` returns the sorted names of regular files, following links to files;
  `SftpConfig.fromProperties` trims `host` and `username` and keeps the password verbatim.
- Airflow: non-integer `DATACRAFT_TASK_RETRIES` or `DATACRAFT_TASK_TIMEOUT_MINUTES` import errors
  name the variable; `retry_exponential_backoff` is the float `2.0` (Airflow registers a new DAG
  version once); `cli_task`/`spark_task` values ending in `.sh` or `.bash` stay literal arguments;
  the Airflow 2.x fallback imports and the stale `orchestration/airflow/.airflowignore` are removed;
  the runtime smoke test pins the row counts and `note` values of both Parquet outputs.
- Images: `datacraft/jvm` runs as uid/gid 10001 with a root-owned, read-only jar. The Airflow
  image's `/opt/datacraft/data` is group-writable for GID 0. `build-images.sh` builds the builder
  with `--pull`, pulls each public base image before building on it, and accepts `MAVEN_IMAGE`,
  `JRE_IMAGE`, `AIRFLOW_IMAGE` and `SPARK_IMAGE` overrides. `.dockerignore` also excludes
  `backups/`, `warehouse/`, `spark-warehouse/`, `.airflow/`, `**/.env` and `.claude/`.
- Compose: datacraft images use `pull_policy: never`, and `compose-up.sh` stops early with "run
  bash deploy/scripts/build-images.sh first" when they are missing. Both stacks set
  `DATACRAFT_DATA_ROOT=/opt/datacraft/data` under `environment:` for every Airflow container and
  `datacraft-api`, overriding any `.env` value. Swarm pins `datacraft-api` to `DATACRAFT_DATA_NODE`
  and keeps it off published ports.
- `airflow-bootstrap.sh` passes the admin password to `airflow users create` on stdin under
  `setsid -w` (it no longer appears in argv or `ps`), and looks users up with
  `airflow users export`, whose file output is not corrupted by warnings Airflow 3.3.2 prints on
  stdout.
- `.env.example`: `DATACRAFT_TAG=` is empty, `AIRFLOW_WORKER_REPLICAS=1`, `AIRFLOW_UID=50000` is
  now recommended on Linux too (no host directory is bind-mounted), and commented optional
  `DATACRAFT_TASK_RETRIES`, `DATACRAFT_TASK_TIMEOUT_MINUTES` and `DATACRAFT_JAVA_BIN` entries.
- Build and toolchain: Apache Maven Wrapper 3.3.4 (script-only; `.mvn/wrapper/maven-wrapper.jar`
  removed) replaces the Takari wrapper and verifies the Maven 3.9.16 download with
  `distributionSha256Sum`; on Linux/macOS it needs `unzip`. Checkstyle engine 9.3 -> 14.1.0
  (`checkstyle.version`), maven-surefire-plugin and maven-failsafe-plugin 3.5.3 -> 3.5.6. Tests
  run with `-Djdk.net.unixdomain.tmpdir=${project.build.directory}` (`test.nio.jvm.args`). `make`
  defaults to `./mvnw` (`make MVN=mvn` overrides). `Dockerfile.build` defaults to
  `maven:3.9.16-eclipse-temurin-25`. `build.ps1` falls back to `mvnw.cmd` when `mvn` is not on
  `PATH`. `.editorconfig` sets 2-space Java/Scala indents, tab-indented Makefile recipes and CRLF
  for `*.cmd`/`*.bat`.
- CI: the actions moved from their Node 20 majors (checkout, setup-java and upload-artifact v4,
  setup-python v5, download-artifact v4) to node24 majors pinned to full commit SHAs (checkout
  v7.0.1, setup-java v6.0.1, setup-python v7.0.0, upload-artifact v7.0.1, download-artifact
  v8.0.1), and the new setup-node step uses v7.0.0; the scripts job fails on any unpinned `uses:`.
  Every job runs on `ubuntu-24.04` (was `ubuntu-latest`). The dags job is renamed "Airflow
  contracts and real pipelines (3.3.2)" and installs Airflow 3.3.2 with constraints-3.3.2. The
  scripts job sets up Python 3.12 and Node 22.

#### Fixed
- Engine: an `Error` other than a `VirtualMachineError` (for example `NoClassDefFoundError` for a
  Spark job under plain `java -jar`) escaped the engine, so the CLI printed an uncaught stack trace
  with no structured output and an HTTP request hung. It now becomes a FAILED result (CLI exit 1
  with `--json`/`--result-file`; HTTP 500 with the result body).
- HTTP: raw non-ASCII query bytes were silently double-decoded; the handler now answers 400
  `invalid_request`. Unknown routes such as `/` returned the JDK's HTML 404.
- CLI: `--json` stdout used the platform line separator and console charset, so it could differ
  from `--result-file`. A `--config` file with a BOM lost its first key.
- IO: `LocalStorageService` refuses paths through symbolic links and any existing component whose
  real path leaves the root, including Windows junctions; the root itself is valid only as a listing
  directory; listings omit symbolic links, and recursive listings skip reparse points.
  `LocalFiles.deleteRecursively` removes links and junctions (dangling ones included) without
  deleting their targets.
- `CsvFiles` writer: records end with LF on every OS; a record of one empty field is written as
  `""` instead of a blank line; a field starting with U+FEFF is quoted; a row with no fields is
  rejected.
- SFTP: a failed download no longer truncates the existing local file or leaves a partial file.
- Spark `row-count` reads JSON in FAILFAST mode and counts CSV and JSON over complete records, so
  malformed JSON lines fail the job instead of being counted.
- The shaded `datacraft-cli.jar` (and the `bundled-spark` jar) declares `Multi-Release: true`, so
  JSch's X25519, mlkem768x25519 and ssh-ed25519 support and Jackson's versioned classes are active;
  dependency `module-info.class` files are no longer copied into it.
- Checkstyle 9.3 could not parse record patterns, `case ... when` guards or JEP 513 constructor
  bodies.
- Windows hosts: symbolic-link tests abort (JUnit) or cancel (ScalaTest) and Parquet-writing Spark
  tests cancel when their preconditions are missing, instead of failing; the HTTP and Spark tests
  no longer depend on the profile TEMP directory for NIO selectors.

#### Security
- Airflow 3.3.1 -> 3.3.2 in the image and CI, with constraints-3.3.2: FAB provider 3.8.0 -> 3.9.0,
  sqlparse 0.5.5 -> 0.6.0. Fixes CVE-2026-86473 and CVE-2026-82355 (Airflow core) and
  CVE-2026-82311, CVE-2026-86462, CVE-2026-82310 and CVE-2026-86466 (FAB provider 3.9.0).
- Jackson 2.22.2 -> 2.22.3 (jackson-annotations stays 2.22): GHSA-wv8q-qhhj-9h54 /
  CVE-2026-91776, GHSA-cxp5-3px4-pw24 / CVE-2026-91777, GHSA-p6pp-m3f8-5c89 / CVE-2026-89407 and
  GHSA-7hhh-6rmp-j9qf / CVE-2026-89425. None is reachable from the serialize-only API. The Enforcer
  fails `validate` if jackson-core or jackson-databind older than 2.22.3 enters the build.
- The runtime Dockerfiles no longer default `JAR_IMAGE`, so a build cannot fall back to the
  third-party Docker Hub name `datacraft/jar-builder`; `pull_policy: never` keeps Compose from
  pulling `datacraft/*` names; database dumps and env files stay out of the build context.
- Also security-relevant, listed under Breaking: the `Origin` 403, the `serve-api` loopback rule,
  required secrets, the SFTP host-key guard and the Airflow data-path confinement.

#### Breaking
- Engine/API: `ParameterKeys.OUTPUT_FORMAT` is removed (source-incompatible for external code).
  `JobRegistry.register` rejects job names containing `/`. A run request carrying any `Origin`
  header gets 403 `{"error":"cross_origin_forbidden"}`, so browsers can no longer trigger runs.
- CLI: `list-jobs` and `serve-api` reject `--config`, `--master`, `--lifecycle`, `--param`, `--json`
  and `--result-file` with exit 2. An unreadable or malformed `--config` exits 2 (was an uncaught
  exception with exit 1) with one stderr line and no stack trace. `--config` values are passed
  verbatim: trailing whitespace is kept and escapes such as `\t` survive (values were trimmed
  before). The CLI no longer injects `spark.master=local[*]`, so a Spark job without
  `--param spark.master`, `--master` or a config `spark.master` runs on spark-submit's `--master`;
  runs that silently ran locally may now run on that cluster. `serve-api` on a non-loopback
  `--host` exits 2 unless `DATACRAFT_DATA_ROOT` is set and not blank.
- Spark: `csv-to-parquet` rejects glob inputs (`{ } [ ] * ?` or a backslash); a key that differs
  from a Spark job parameter only by case fails instead of being ignored; with
  `DATACRAFT_DATA_ROOT` set (as in both stacks), `csv-to-parquet` paths outside the root fail.
- SFTP: remote paths are literal (`*`, `?` and `\` are no longer interpreted by JSch). Uploading
  onto an existing remote directory, or downloading onto an existing local directory, now fails. A
  download replaces the target file, so it gets default permissions and hard links keep the old
  content.
- Airflow: `datacraft_sftp_ingest.download` fails without retry unless the `datacraft_sftp`
  connection verifies the host key (a `host_key` extra, or `"no_host_key_check": false` with a
  `known_hosts` file); add the key before upgrading. The trigger-conf data paths of
  `datacraft_spark_etl` and `datacraft_sftp_ingest` must be absolute paths inside
  `DATACRAFT_DATA_ROOT` (default `$DATACRAFT_HOME/data`) without `.`/`..` segments, `{}[]*?\`,
  NUL/CR/LF or trailing whitespace; an invalid root is an import error.
- Deployment: the DAG bind mount is removed, so DAGs and the CLI jar come from the image; run
  `build-images.sh` after `git pull`. `POSTGRES_PASSWORD`, `AIRFLOW_FERNET_KEY`,
  `AIRFLOW_API_SECRET_KEY` and `AIRFLOW_JWT_SECRET` are required at interpolation (`${VAR:?}`) in
  both stack files, with no weak fallback. `docker build` of the runtime Dockerfiles needs
  `--build-arg JAR_IMAGE`; use `build-images.sh`, which now needs registry access to pull the base
  images. An existing `datacraft-data` volume used with an `AIRFLOW_UID` other than 50000 needs the
  one-off `chmod g+rwx` repair from the deployment guide.
- Swarm: `swarm-deploy.sh` requires `DATACRAFT_TAG` set to the exact pushed version (empty and
  `latest` are rejected) and deploys with `--with-registry-auth` (run `docker login` first).
  `airflow-init.sh` only waits for the `airflow-init` service and must run on a manager
  (`DATACRAFT_INIT_TIMEOUT`, default 600 s; `DATACRAFT_INIT_POLL_SECONDS`, default 5 s).
  `AIRFLOW_WORKER_REPLICAS` defaults to 1 (was 2).

### Economical cloud deployment and cost estimates (2026-09-19)
- **Breaking:** `compose-up.sh` and `swarm-deploy.sh` stop when `deploy/compose/.env` is missing
  instead of copying `.env.example`. Run `python3 deploy/scripts/deployment_env.py init`: it fills
  the template with generated secrets (including a Fernet key, without extra Python packages),
  creates the file with mode 0600 and never overwrites an existing file.
- **Breaking:** both scripts first pipe the effective Compose configuration (`docker compose config
  --format json`, including shell overrides) into `deployment_env.py check`. It rejects a
  `POSTGRES_PASSWORD` that is not at least 32 URL-safe characters (letters, digits, `_`, `-`),
  Airflow API, JWT and Fernet secrets or an admin password shorter than 32 characters or starting
  with `change-me`/`please-change`, secrets that differ between Airflow components or repeat one
  another, a Fernet key that does not decode to 32 bytes, and a `POSTGRES_USER` or `POSTGRES_DB`
  that is not a simple SQL identifier.
- **Breaking:** the Compose Airflow UI binds `AIRFLOW_WEB_BIND` (default `127.0.0.1`) instead of
  every interface; reach it through SSH forwarding. `compose-up.sh` waits for healthy services
  (`docker compose up -d --wait`, `DATACRAFT_START_TIMEOUT`, default 300 s) instead of printing
  URLs.
- Conservative single-host defaults: `AIRFLOW_PARALLELISM=1`, `AIRFLOW_PARSING_PROCESSES=1`, one
  API server worker, and `DATACRAFT_SPARK_MASTER=local[2]` (was `local[*]`).
- Every Compose service logs through `json-file`, capped at 10 MB x 3 files; the scheduler, DAG
  processor and triggerer gained `airflow jobs check` healthchecks.
- `CLOUD-DEPLOYMENT-ANALYSIS.html` became a Tokyo/Singapore cost comparison with an interactive
  calculator (`docs/deployment/cloud-costs.js`), backed by `docs/deployment/pricing-evidence.md`;
  the deployment guide was rewritten (Chinese) around SSH forwarding, resource limits, backup and
  restore. `node --test deploy/tests/cloud-costs.test.cjs` checks the calculator in CI.
- CI runs `deploy/tests/compose_smoke.sh`: the full Compose stack with generated secrets, a
  scheduled `datacraft_engine_jobs` run through the Execution API and LocalExecutor (after the DAG
  is registered), and a `pg_dump -Fc` backup restored into a separate database that must contain
  the successful run.
- `/backups/` is gitignored; `airflow-bootstrap.sh` calls `python3`.

### Data processing and orchestration review (2026-09-19)
- CSV parsing now preserves quoted empty records and UTF-8 BOM input and rejects malformed quoting.
- Spark CSV conversion supports explicit DDL schemas, strict parsing, RFC quoting and multiline
  records. It validates/cache-materializes input before writing, rejects overlapping paths, and
  reports accurate ignore/append metrics. Row counting supports `expectedRows` as a failing quality
  gate. Managed sessions cannot stop another owner, and checked Scala exceptions become failed jobs.
- Airflow uses literal argument environments, task deadlines, bounded retries and one active DAG
  run; missing SFTP providers fail visibly. Structured CLI result files carry counts through XCom
  and are cleaned after tasks. Added real provider, shell, initializer and full DAG smoke coverage.
- HTTP invalid requests return JSON errors rather than disconnecting; job paths decode once. CLI
  validates arguments, honors explicit master precedence and exports JSON results.
- Local storage rejects symlink traversal, hashing uses bounded memory, and SFTP validates timeout
  limits, supports known-hosts files, closes failed connections and redacts config passwords.
- Deployment shares the Airflow execution API/JWT configuration, uses constrained providers, fails
  visibly on initialization errors and uses the PostgreSQL 18 volume layout. Local-volume Swarm
  services require a fixed data node; the unauthenticated engine API is no longer published remotely.
- Existing deployments must review the volume-layout and network-access notes before applying the
  updated definitions. No automatic database migration or production deployment is performed.

### Added
- **IO ports & helpers**: `RemoteFileTransfer` port with a full-featured `SftpClient`
  (streams, `list`/`exists`/`size`/`mkdirs`/`delete`/`rename`), `SftpConfig.fromProperties`,
  richer `LocalFiles`/`StorageService` (`move`/`delete`/`deleteRecursively`/`exists`/`size`/lines),
  and `CsvFiles`, a dependency-free CSV reader/writer using RFC 4180 quoting (it writes LF record
  terminators; the reader accepts CRLF, LF or CR and a leading BOM).
- **Engine↔Spark bridge**: `AbstractSparkDataJob` adapts Spark computations to the universal
  `DataJob`; reusable `DataFrames` read/write; Spark jobs `spark-version`, `csv-to-parquet`,
  `row-count`; metric-aware `JobExecutionResult.succeeded/failed`; shared `engine.ParameterKeys`.
- **Spark integration test** (`SparkPipelineSpec`): boots a real SparkSession and runs
  csv-to-parquet then row-count end to end, so CI proves Spark actually runs on the target JDK.
  It cancels on hosts whose JVM cannot open NIO selectors, and its Parquet-writing tests cancel on
  Windows without winutils; CI fails when any Spark test is canceled.
- **Airflow 3.x orchestration**: reusable `datacraft_common` helpers and three DAGs
  (`datacraft_engine_jobs`, `datacraft_spark_etl`, `datacraft_sftp_ingest`).
- **Deployment**: Dockerfiles (build/jvm/spark/airflow), single-host Compose (LocalExecutor),
  multi-host Swarm stack (CeleryExecutor + Redis), guarded build/up/down/swarm scripts, `Makefile`,
  `.dockerignore`.
- **Docs**: a tutorial-grade deployment guide; refreshed README and architecture; a consolidated
  standalone review report at `PROJECT-REVIEW.html`; and a cloud cost report at
  `CLOUD-DEPLOYMENT-ANALYSIS.html`, now a Tokyo/Singapore cost comparison with an interactive
  calculator (ARM hosts are priced but not run-verified). The deployment guide links to it instead
  of keeping a second copy of the numbers.
- **CI**: GitHub Actions running `./mvnw verify` on JDK 25, a runnable-jar smoke test, Airflow DAG
  checks, deployment-script linting (`bash -n` + ShellCheck), and Compose/Swarm topology validation.
  No deployment is automated.

### Changed
- **Upgraded to JDK 25.** The build and all runtimes now target Java 25 bytecode. This required a
  coordinated uplift, because the previous stack does not support Java 25:
  **Spark 4.1.2 -> 4.2.0** (Spark 4.1 supports only Java 17/21; 4.2.0 supports 17/21/25) and
  **Scala 2.13.16 -> 2.13.18** (JDK 25 support landed in 2.13.17, and 2.13.18 is exactly the
  version Spark 4.2.0 is compiled against). Enforcer now requires `[25,)`; the images move to a
  Maven + Temurin 25 builder (`maven:3.9.16-eclipse-temurin-25` since 2026-09-25),
  `eclipse-temurin:25-jre`, and `apache/spark:4.2.0-scala2.13-java25-python3-ubuntu`; the Airflow
  image pins `pyspark==4.2.0`. Use JDK **25.0.3+** — Spark 4.2.0 deprecates older Java 25 releases.
- CI now runs the full gate on JDK 25; the separate JDK 25 canary is gone because 25 is the target.
- **Upgraded the remaining frameworks for the JDK 25 baseline** (stable releases available at the
  time; release-candidate / milestone / beta offers were deliberately rejected): Jackson 2.18.2 ->
  2.22.2 (2.22.3 since 2026-09-25), JUnit 5.13.1 -> 6.1.3, jsch 0.2.25 -> 2.28.7,
  scala-maven-plugin 4.9.2 -> 4.9.10, Spotless 2.46.1 -> 3.10.0, google-java-format 1.28.0 ->
  1.36.1, scalafmt 3.8.4 -> 3.11.5, maven-jar 3.4.2 -> 3.5.1, maven-resources 3.3.1 -> 3.5.0,
  maven-shade 3.6.0 -> 3.6.2, Maven 3.9.9 -> 3.9.16 (via the wrapper), Airflow image 3.0.2 ->
  3.3.1 (3.3.2 since 2026-09-25), Postgres 16 -> 18, Redis 7 -> 8. Deliberately kept: Scala
  2.13.18 and Spark 4.2.0 (the newer offers were a Scala 3 RC and a Spark preview), scalatest
  3.2.19, scopt 4.1.0, and the Maven plugins whose only newer builds are 4.0.0 betas or milestones.
- Spark dependencies are now **`provided`** (`${spark.scope}`); the CLI jar shrinks to ~9 MB and
  Spark jobs run via `spark-submit`. A `bundled-spark` profile restores a self-contained local jar.
- The CLI is now a **generic engine dispatcher** (control commands `list-jobs`/`serve-api`, all
  other names dispatched as jobs) with `--config`, `--host`, and meaningful exit codes.
- The HTTP API serializes responses with **Jackson** (correct escaping) and can bind all interfaces
  (since 2026-09-25 only with `DATACRAFT_DATA_ROOT` set).

- `mvnw` and the deployment scripts are marked executable in git, so `./mvnw` works on Linux CI
  runners (this was the cause of the first failing CI run).
- `deploy/compose/.env.example` now documents the Swarm-only variables `DATACRAFT_REGISTRY`,
  `DATACRAFT_TAG`, and `AIRFLOW_WORKER_REPLICAS`.

- `airflow fab-db migrate` now runs during initialisation. The FAB auth manager keeps its
  user/role tables in a separate schema, so without it `airflow users create` fails and no admin
  account exists to log in with.
- The Airflow image resolves `SPARK_HOME` from the installed pyspark package instead of hardcoding
  a `python3.12` site-packages path, so it survives a Python bump in the Airflow base image.

### Removed
- The unused `SparkJob` trait (superseded by `AbstractSparkDataJob`).
