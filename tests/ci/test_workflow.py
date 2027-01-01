"""The workflow only orchestrates: every step's logic lives in cicd/, where it can run and be reviewed
outside GitHub Actions, and every file in cicd/ is used by the pipeline."""

from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

REPOSITORY = Path(__file__).resolve().parents[2]
WORKFLOWS = REPOSITORY / ".github" / "workflows"
CICD = REPOSITORY / "cicd"
PINNING_CHECK = CICD / "lint" / "check-actions-pinned.sh"
SPARK_SUITE_CHECK = CICD / "build" / "check-spark-suite.sh"

RUN = re.compile(r"^\s*(?:-\s+)?run:\s*(.*)$")
SHELL = re.compile(r"^(\s*)(?:-\s+)?shell:\s*(.*)$")
# The shell of every run step: cicd/step.py around the runner's own default, bash -e.
STEP_SHELL = "python3 -B cicd/step.py bash -e {0}"
# Repository paths a command names: a script under cicd/ or a test entry point under tests/.
REFERENCED_PATH = re.compile(r"(?<![\w./-])((?:cicd|tests)/[\w./-]+\.(?:sh|py|java|cjs))")
# Shell syntax that would make a run step more than one command.
COMPOUND = re.compile(r"&&|\|\||[;|`]|\$\(|(?<!\S)[{(](?!\S)")
MAKE_RECIPE = re.compile(r"^\t(.*)$", re.MULTILINE)


def workflow_files():
    return sorted(WORKFLOWS.glob("*.y*ml"))


def without_comments(text):
    """Drops whole-line `#` comments, and trailing ones in YAML: a mention there uses nothing."""
    lines = [line for line in text.splitlines() if not line.lstrip().startswith("#")]
    return "\n".join(re.sub(r"\s+#\s.*$", "", line) for line in lines)


def run_commands():
    """(workflow, line number, command) of every `run:` step."""
    commands = []
    for workflow in workflow_files():
        previous = ""
        for number, line in enumerate(workflow.read_text(encoding="utf-8").splitlines(), 1):
            match = RUN.match(line)
            # `defaults: run:` is the mapping that holds the default shell, not a step.
            if match and previous != "defaults:":
                commands.append((workflow.name, number, match.group(1).strip()))
            if line.strip() and not line.lstrip().startswith("#"):
                previous = line.strip()
    return commands


def cicd_files():
    return sorted(path for path in CICD.rglob("*")
                  if path.is_file() and "__pycache__" not in path.parts)


def git_lines(*arguments):
    """Output lines of a git command in the repository, or None when git is not available."""
    try:
        result = subprocess.run(["git", *arguments], cwd=REPOSITORY, capture_output=True,
                                text=True, timeout=60)
    except OSError:
        return None
    return result.stdout.splitlines() if result.returncode == 0 else None


class WorkflowTests(unittest.TestCase):
    def test_workflows_exist_and_run_commands(self):
        self.assertTrue(workflow_files(), "no workflow under .github/workflows")
        self.assertTrue(run_commands(), "no run steps found")

    def test_run_steps_are_single_commands(self):
        # A block scalar (`run: |` or `run: >`) or shell operators would put logic back into the YAML.
        offenders = [f"{name}:{number}: run: {command}" for name, number, command in run_commands()
                     if not command or command[0] in "|>" or COMPOUND.search(command)]
        self.assertEqual([], offenders, "move step logic into a script under cicd/")

    def test_every_run_step_goes_through_the_step_wrapper(self):
        # A platform-specific Python executable is allowed, but every override must retain the
        # wrapper and its failure annotations.
        for workflow in workflow_files():
            lines = workflow.read_text(encoding="utf-8").splitlines()
            shells = [(index, match.group(1), match.group(2).strip())
                      for index, line in enumerate(lines) if (match := SHELL.match(line))]
            with self.subTest(workflow=workflow.name):
                self.assertTrue(shells)
                self.assertEqual(STEP_SHELL, shells[0][2])
                for _, _, value in shells:
                    self.assertRegex(value, r"^python3? -B cicd/step\.py bash -e \{0\}$")
                index, indent, _ = shells[0]
                self.assertEqual("    ", indent)
                self.assertEqual(["defaults:", "  run:"], lines[index - 2:index])
                # The wrapper is named relative to the checkout, so a step that ran in another
                # directory could not start.
                self.assertEqual([], [line for line in lines if re.match(r"\s*(- )?working-directory\s*:", line)])
        self.assertTrue((REPOSITORY / "cicd" / "step.py").is_file())

    def test_every_job_checks_out_before_its_first_run_step(self):
        # The step wrapper is a file of the repository: a run step before the checkout cannot start.
        for workflow in workflow_files():
            jobs, steps, inside_jobs = {}, None, False
            for line in workflow.read_text(encoding="utf-8").splitlines():
                job = re.match(r"^  ([\w-]+):\s*$", line)
                if re.match(r"^jobs:\s*$", line):
                    inside_jobs = True
                elif inside_jobs and job:
                    steps = jobs.setdefault(job.group(1), [])
                elif steps is not None and re.match(r"^\s*(?:-\s+)?uses:\s*actions/checkout@", line):
                    steps.append("checkout")
                elif steps is not None and (match := RUN.match(line)) and match.group(1).strip():
                    steps.append("run")
            self.assertTrue(jobs, workflow.name)
            for job_name, order in jobs.items():
                with self.subTest(workflow=workflow.name, job=job_name):
                    if "run" in order:
                        self.assertEqual("checkout", order[0])

    def test_desktop_uses_the_native_wrapper_on_each_runner(self):
        workflow = without_comments((WORKFLOWS / "test.yml").read_text(encoding="utf-8"))
        for platform, wrapper in (("Windows", "./mvnw.cmd"), ("Linux", "./mvnw")):
            with self.subTest(platform=platform):
                commands = re.findall(rf"if: runner\.os == '{platform}'\s+run: ([^\n]*mvnw[^\n]*)", workflow)
                self.assertEqual(1, len(commands))
                self.assertIn(wrapper, commands[0].split())
                self.assertIn("verify", commands[0].split())

    def test_backend_caches_only_the_distribution_and_always_runs_the_gate(self):
        workflow = without_comments((WORKFLOWS / "test.yml").read_text(encoding="utf-8"))
        backend = workflow.split("  backend:\n")[1].split("  airflow:\n")[0]
        probe = backend.split("run: bash cicd/build/check-maven-wrapper.sh")[0]
        self.assertIn("uses: actions/cache@", probe)
        self.assertIn("path: ${{ runner.temp }}/datacraft-wrapper/distribution.zip", probe)
        self.assertIn("hashFiles('.mvn/wrapper/maven-wrapper.properties')", probe)
        self.assertIn('DATACRAFT_CI_CACHE_WRAPPER: "true"', probe)
        self.assertNotIn("if:", probe.split("uses: actions/cache@")[1])

    def test_backend_and_image_builder_share_a_separate_maven_key(self):
        tests = without_comments((WORKFLOWS / "test.yml").read_text(encoding="utf-8"))
        build = without_comments((WORKFLOWS / "build.yml").read_text(encoding="utf-8"))
        backend = tests.split("  backend:\n")[1].split("  airflow:\n")[0]
        images = build.split("  images:\n")[1].split("  app-image:\n")[0]
        paths = "cache-dependency-path: |\n            pom.xml\n            modules/**/pom.xml\n            .mvn/**"
        self.assertIn(paths, backend)
        self.assertIn(paths, images.split("run: bash cicd/images/smoke-images.sh")[0])
        self.assertNotIn(paths, tests.split("  desktop:\n")[1])

    def test_compose_runs_the_native_desktop_before_teardown(self):
        build = without_comments((WORKFLOWS / "build.yml").read_text(encoding="utf-8"))
        images = build.split("  images:\n", 1)[1].split("  app-image:\n", 1)[0]
        setup = images.split("run: bash cicd/images/smoke-compose.sh", 1)[0]
        self.assertIn("uses: actions/setup-java@", setup)
        self.assertIn("run: bash cicd/desktop/prepare-linux.sh", setup)
        script = without_comments((CICD / "images/smoke-compose.sh").read_text(encoding="utf-8"))
        self.assertIn("dbus-run-session -- xvfb-run --auto-servernum ./mvnw", script)
        self.assertIn("-Pe2e clean test", script)
        self.assertIn("check_test_counts.py --project desktop-compose", script)
        self.assertLess(script.index("bash deploy/scripts/backup.sh"), script.index("pg_restore"))
        self.assertNotIn("pg_dump", script, "the rehearsal restores what operators' backups hold")
        self.assertLess(script.index("pg_restore"), script.index("bash deploy/scripts/clean-history.sh"))
        self.assertLess(script.index("dropdb"), script.index("-Pe2e clean test"))
        self.assertIn("unset DATACRAFT_E2E_DATA_DIR", script)
        self.assertIn("export DATACRAFT_E2E_VOLUME_DIR=", script)
        self.assertLess(script.index("export DATACRAFT_E2E_VOLUME_DIR="), script.index("-Pe2e clean test"))
        self.assertIn("exec -T airflow-scheduler", script.split("export DATACRAFT_E2E_VOLUME_DIR=")[1])
        self.assertIn("tests/jvm/datacraft-desktop/resources/e2e/", script)
        self.assertIn('ro = options[1] == "ro"', script)

    def test_compose_imports_the_api_run_after_the_desktop_has_exercised_it(self):
        # The scheduled DAG invokes the CLI. Only the desktop exercises the HTTP run counters.
        script = without_comments((CICD / "images/smoke-compose.sh").read_text(encoding="utf-8"))
        self.assertGreaterEqual(script.count("snapshot_sql -f /tmp/migrate.sql"), 2)
        self.assertLess(script.index("snapshot_sql -f /tmp/rollback.sql"), script.index("postgres_contract.sql"))
        self.assertIn("FROM core.engine_snapshot", script)
        self.assertLess(script.index("postgres_contract.sql"), script.index("check_access.py --snapshot"))
        self.assertLess(script.index("--project desktop-compose"), script.index("check_access.py --snapshot"))
        self.assertIn("snapshot_sql -v source=compose -f /tmp/record.sql", script)
        self.assertIn("WHERE succeeded > 0", script)

    def test_windows_jobs_set_up_python_before_any_wrapped_command(self):
        # Windows nonblocking pipe descriptors require Python 3.12+. Use the same explicit
        # Python 3.13 line as the other CI jobs, rather than the hosted runner's default PATH.
        for name, job in (("test.yml", "desktop"), ("build.yml", "installer")):
            with self.subTest(workflow=name, job=job):
                self.python_comes_first(name, job)

    def python_comes_first(self, name, job):
        workflow = without_comments((WORKFLOWS / name).read_text(encoding="utf-8"))
        found = re.search(rf"(?ms)^  {job}:\n(.*?)(?=^  [\w-]+:\n|\Z)", workflow)
        self.assertIsNotNone(found, f"{name} must have the {job} job")
        assert found is not None
        steps = re.split(r"(?m)^      - ", found.group(1))[1:]
        setup = [index for index, step in enumerate(steps)
                 if re.search(r"(?m)^\s*uses:\s*actions/setup-python@", step)]
        self.assertEqual(1, len(setup), f"{job} must select its Python runtime explicitly")
        index = setup[0]
        self.assertRegex(steps[index], r'''(?m)^\s+python-version:\s*["']3\.13["']\s*$''')
        self.assertNotRegex(steps[index], r"(?m)^\s*if:", f"every {job} platform needs Python")
        checkout = next(i for i, step in enumerate(steps)
                        if re.search(r"(?m)^\s*uses:\s*actions/checkout@", step))
        first_run = next(i for i, step in enumerate(steps)
                         if re.search(r"(?m)^\s*run:\s*\S", step))
        self.assertLess(checkout, index)
        self.assertLess(index, first_run, "the wrapper itself needs the selected interpreter")

    def test_compound_commands_are_recognised(self):
        for command in ("a && b", "a || b", "a; b", "a | b", "echo `date`", "echo $(date)",
                        "command -v x || { apt-get install x; }", "( cd x && y )"):
            self.assertTrue(COMPOUND.search(command), command)
        for command in ("bash cicd/build/check-jar-contents.sh", "./mvnw -B -ntp verify",
                        'rm -rf -- "$AIRFLOW_HOME"', "npx --yes pyright@1.1.414 --warnings",
                        "python3 -B tests/smoke/airflow_runtime_smoke.py --jar target/a.jar"):
            self.assertIsNone(COMPOUND.search(command), command)

    def test_scripts_named_by_the_workflow_and_the_makefile_exist(self):
        commands = run_commands()
        makefile = (REPOSITORY / "Makefile").read_text(encoding="utf-8")
        commands += [("Makefile", 0, recipe) for recipe in MAKE_RECIPE.findall(makefile)]
        missing = [f"{name}:{number}: {path}" for name, number, command in commands
                   for path in REFERENCED_PATH.findall(command)
                   if not (REPOSITORY / path).is_file()]
        self.assertEqual([], missing)

    def test_every_cicd_file_is_used_by_the_pipeline(self):
        # Maven's lifecycle invokes build tools too, including the JavaFX class-file patch.
        manifests = list(REPOSITORY.glob("*/pom.xml")) + [REPOSITORY / "pom.xml"]
        sources = {path: without_comments(path.read_text(encoding="utf-8"))
                   for path in workflow_files() + cicd_files() + manifests}
        unused = []
        for path in cicd_files():
            relative = path.relative_to(REPOSITORY).as_posix()
            # lib.sh is sourced as "$(dirname "$0")/../lib.sh"; everything else by its path.
            names = (relative, "/../lib.sh") if path.name == "lib.sh" else (relative,)
            if not any(any(name in text for name in names)
                       for user, text in sources.items() if user != path):
                unused.append(relative)
        self.assertEqual([], unused, "files in cicd/ that no workflow, build manifest or cicd script uses")

    def test_a_mention_in_a_comment_is_not_a_use(self):
        text = "# bash cicd/a.sh\n  run: bash cicd/b.sh # not cicd/c.sh\n  - uses: x/y@abc # v1\n"
        stripped = without_comments(text)
        self.assertIn("cicd/b.sh", stripped)
        for mention in ("cicd/a.sh", "cicd/c.sh", "v1"):
            self.assertNotIn(mention, stripped)

    def test_cicd_files_are_not_git_ignored(self):
        # An unanchored ignore pattern such as `build/` once hid cicd/build/ from git.
        paths = [path.relative_to(REPOSITORY).as_posix() for path in cicd_files()]
        try:
            # NUL-separated bytes: text mode on Windows would append a carriage return to each path.
            result = subprocess.run(["git", "check-ignore", "--no-index", "-z", "--stdin"],
                                    input="\0".join(paths).encode(), cwd=REPOSITORY,
                                    capture_output=True, timeout=60)
        except OSError:
            self.skipTest("git is not available")
        self.assertIn(result.returncode, (0, 1), result.stderr.decode(errors="replace"))
        ignored = [name for name in result.stdout.decode().split("\0") if name]
        self.assertEqual([], ignored, "a .gitignore rule hides these cicd/ files")

    def test_cicd_holds_only_pipeline_logic(self):
        # Tests of the pipeline logic live in tests/ci; cicd/ holds the logic itself.
        tests = [path.relative_to(REPOSITORY).as_posix() for path in cicd_files()
                 if re.fullmatch(r"test_.*\.py|.*_test\.py|.*\.test\.[cm]?js", path.name)]
        self.assertEqual([], tests)

    def test_pipeline_only_shell_scripts_live_in_cicd(self):
        # deploy/scripts is what an operator runs on the host; every other shell script in the
        # repository is a pipeline step and belongs in cicd/.
        scripts = git_lines("ls-files", "--cached", "--others", "--exclude-standard", "--", "*.sh")
        if scripts is None:
            self.skipTest("git is not available")
        elsewhere = [name for name in scripts if (REPOSITORY / name).is_file()
                     and not name.startswith(("cicd/", "deploy/scripts/"))]
        self.assertEqual([], elsewhere)


@unittest.skipIf(sys.platform == "win32", "runs the check with a POSIX bash")
class ActionsPinningCheckTests(unittest.TestCase):
    SHA = "3d3c42e5aac5ba805825da76410c181273ba90b1"

    def check(self, workflow_text, name="ci.yml"):
        with tempfile.TemporaryDirectory() as directory:
            (Path(directory) / name).write_text(workflow_text, encoding="utf-8")
            return subprocess.run(["bash", str(PINNING_CHECK), directory], capture_output=True,
                                  text=True, timeout=60, env={"PATH": "/usr/bin:/bin"})

    def test_actions_pinned_to_commit_shas_with_their_release_and_local_actions_pass(self):
        result = self.check("steps:\n"
                            f"  - uses: actions/checkout@{self.SHA} # v7.0.1\n"
                            f"  - name: x\n    uses: actions/setup-java@{self.SHA}   #v6.0.1\n"
                            "  - uses: ./.github/actions/local\n"
                            "  # A comment that names no action key.\n"
                            "  - name: reuses: nothing\n    run: bash cicd/x.sh\n")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("3 uses", result.stdout)

    def test_every_other_reference_or_spelling_fails_and_is_listed(self):
        pinned = f"actions/checkout@{self.SHA}"
        # reason: (workflow text, number of the line that must be listed)
        offenders = {
            "a tag": ("steps:\n  - uses: actions/checkout@v7 # v7.0.1\n", 2),
            "a branch": ("steps:\n  - uses: actions/checkout@main\n", 2),
            "a short SHA": (f"steps:\n  - uses: actions/checkout@{self.SHA[:12]} # v7.0.1\n", 2),
            "no release comment": (f"steps:\n  - uses: {pinned}\n", 2),
            # A major tag moves; the advisory check needs the release the commit belongs to.
            "a release without its patch number": (f"steps:\n  - uses: {pinned} # v7.0\n", 2),
            "a release without its minor number": (f"steps:\n  - uses: {pinned} # v7\n", 2),
            "a flow mapping": ("steps:\n  - { uses: actions/checkout@v7 }\n", 2),
            "a flow mapping after a key": ("steps:\n  - { name: x, uses: actions/checkout@v7 }\n", 2),
            "a flow mapping with a SHA": (f"steps:\n  - {{ uses: {pinned} }} # v7.0.1\n", 2),
            "a flow sequence": ("steps: [uses: actions/checkout@v7]\n", 1),
            "a quoted key": ('steps:\n  - "uses": actions/checkout@v7\n', 2),
            "an escape in a quoted key": ('steps:\n  - "u\\x73es": actions/checkout@v7\n', 2),
            "an explicit key": ("steps:\n  - ? uses\n    : actions/checkout@v7\n", 2),
            "an alias as the key": ("x-key: &k uses\nsteps:\n  - *k : actions/checkout@v7\n", 3),
            "the value on the next line": ("steps:\n  - uses:\n      actions/checkout@v7\n", 2),
            # To a line reader, the second line of this quoted scalar looks like a comment.
            "a quoted scalar continued on a comment-like line":
                ('steps:\n  - { name: "x\n  # y", uses: actions/checkout@v7 }\n', 3),
            "a commented-out step": ("steps:\n  # - uses: actions/checkout@v7\n", 2),
        }
        for reason, (workflow, line) in offenders.items():
            with self.subTest(reason=reason):
                result = self.check(workflow)
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn(f"ci.yml:{line}:", result.stdout)
                self.assertIn("full commit SHA", result.stderr)

    def test_a_directory_without_workflow_files_fails(self):
        result = self.check("steps: []\n", name="notes.txt")
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn("no workflow files", result.stderr)

    def test_the_repository_workflows_pass_and_use_actions(self):
        result = subprocess.run(["bash", str(PINNING_CHECK)], capture_output=True, text=True,
                                timeout=60, env={"PATH": "/usr/bin:/bin"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertRegex(result.stdout, r"^[1-9]\d* uses in \.github/workflows")


@unittest.skipIf(sys.platform == "win32", "runs the check with a POSIX bash")
class SparkSuiteCheckTests(unittest.TestCase):
    SUMMARY = ("Run completed in 20 seconds.\nSuites: completed 5, aborted 0\n"
               "Tests: succeeded 51, failed 0, canceled {canceled}, ignored 0, pending 0\n"
               "All tests passed.\n")

    def check(self, report_text):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "datacraft-spark-scalatest.txt"
            if report_text is not None:
                report.write_text(report_text, encoding="utf-8")
            return subprocess.run(["bash", str(SPARK_SUITE_CHECK), str(report)],
                                  capture_output=True, text=True, timeout=60,
                                  env={"PATH": "/usr/bin:/bin"})

    def test_a_report_with_the_spark_suite_and_no_canceled_test_passes(self):
        result = self.check("SparkPipelineSpec:\n- spark-version job reports the runtime\n"
                            + self.SUMMARY.format(canceled=0))
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("Tests: succeeded 51", result.stdout)

    def test_a_missing_report_a_missing_suite_and_canceled_tests_fail(self):
        cases = {
            "scalatest report not found": None,
            "SparkPipelineSpec never ran": "SparkJobsSpec:\n" + self.SUMMARY.format(canceled=0),
            "the Spark suite was canceled": "SparkPipelineSpec:\n" + self.SUMMARY.format(canceled=7),
            "no test summary": "SparkPipelineSpec:\ncanceled 0, but the run stopped here\n",
        }
        for message, report in cases.items():
            with self.subTest(message=message):
                result = self.check(report)
                self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                self.assertIn(message, result.stderr)


if __name__ == "__main__":
    unittest.main()
