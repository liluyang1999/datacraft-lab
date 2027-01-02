"""Image builds must refresh public bases without ever resolving the local-only builder remotely."""

from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import threading
import unittest

DEPLOY = Path(__file__).resolve().parents[2] / "deploy"
DOCKERFILES = DEPLOY / "docker"
RUNTIME_DOCKERFILES = ("Dockerfile.jvm", "Dockerfile.airflow", "Dockerfile.spark")

# Records every docker invocation; `compose version` must succeed for require_docker. With FAILING
# set, the first FAILURES pulls or builds with that argument fail, as they do when a registry drops
# the connection.
DOCKER_STUB = """#!/usr/bin/env python3
import json, os, sys
with open(os.environ['CALLS'], 'a') as out: out.write(json.dumps(sys.argv[1:]) + '\\n')
def fails(call): return call[0] in ('pull', 'build') and os.environ.get('FAILING') in call
if sys.argv[1:] == ['buildx', 'version'] and os.environ.get('NO_BUILDX'):
    sys.exit("docker: 'buildx' is not a docker command.")
if fails(sys.argv[1:]):
    with open(os.environ['CALLS']) as calls:
        tries = sum(1 for line in calls if fails(json.loads(line)))
    sys.exit(1 if tries <= int(os.environ['FAILURES']) else 0)
if sys.argv[1:3] in (['image', 'rm'], ['image', 'prune']) and os.environ.get('CLEANUP_FAILS'):
    sys.exit(1)
"""
# The retry waits are real sleeps in the script; the tests do not wait for them.
SLEEP_STUB = "#!/bin/sh\nexit 0\n"


def arg_defaults(name):
    text = (DOCKERFILES / name).read_text(encoding="utf-8")
    return dict(re.findall(r"^ARG (\w+)=(\S+)$", text, re.MULTILINE))


def build_args(call):
    return dict(call[index + 1].split("=", 1) for index, arg in enumerate(call) if arg == "--build-arg")


def dockerfile(call):
    return Path(call[call.index("-f") + 1]).name


def target(call):
    return call[call.index("--target") + 1] if "--target" in call else None


def temurin_args():
    return arg_defaults("Dockerfile.temurin")


# The images this project builds itself: never pulled, never looked up on docker.io.
LOCAL = ("datacraft/",)
# Those of them that only feed the other builds.
BUILD_ONLY = ["datacraft/jar-builder:latest", "datacraft/maven:latest", "datacraft/jre:latest"]
BUILD_ORDER = [("Dockerfile.temurin", "jdk"), ("Dockerfile.temurin", "jre"), ("Dockerfile.build", None),
               *((name, None) for name in RUNTIME_DOCKERFILES)]


class ImageBuildContractTests(unittest.TestCase):
    def run_build(self, status=0, prepare=lambda root: None, **env):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            prepare(root)
            shutil.copytree(DEPLOY / "scripts", root / "deploy" / "scripts")
            stub = root / "bin" / "docker"
            stub.parent.mkdir()
            stub.write_text(DOCKER_STUB)
            stub.chmod(0o755)
            sleep = stub.parent / "sleep"
            sleep.write_text(SLEEP_STUB)
            sleep.chmod(0o755)
            calls = root / "calls.jsonl"
            environment = {key: value for key, value in os.environ.items()
                           if key not in ("MAVEN_IMAGE", "JRE_IMAGE", "AIRFLOW_IMAGE", "SPARK_IMAGE",
                                          "BUILD_SPARK_IMAGE", "DATACRAFT_CI_MAVEN_SEED",
                                          "GITHUB_ACTIONS", "RUNNER_ENVIRONMENT")}
            environment.update(PATH=f"{stub.parent}{os.pathsep}{os.environ['PATH']}", CALLS=str(calls), **env)
            result = subprocess.run(["bash", str(root / "deploy/scripts/build-images.sh")], env=environment,
                                    stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)
            self.assertEqual(status, result.returncode, result.stderr)
            self.stderr = result.stderr
            return [json.loads(line) for line in calls.read_text().splitlines()]

    def test_every_image_names_the_commit_it_was_built_from(self):
        label = "org.opencontainers.image.revision="
        commits = []

        def repository(root):
            git = ["git", "-C", str(root), "-c", "user.name=test", "-c", "user.email=test@example.com"]
            subprocess.run(["git", "init", "--quiet", str(root)], check=True)
            # What run_build puts there itself is no part of the checkout.
            (root / ".git" / "info" / "exclude").write_text("/deploy/\n/bin/\n/calls.jsonl\n")
            (root / "tracked").write_text("committed")
            subprocess.run([*git, "add", "tracked"], check=True)
            subprocess.run([*git, "commit", "--quiet", "--message", "test"], check=True)
            commits.append(subprocess.run([*git, "rev-parse", "HEAD"], check=True, capture_output=True,
                                          text=True).stdout.strip())

        def changed(root):
            repository(root)
            (root / "tracked").write_text("changed since")

        # The images copy whole directories, so a file that was never added is in them as well.
        def added(root):
            repository(root)
            (root / "new").write_text("not added yet")

        # Without a commit the label still has to replace the one of the official base image, which
        # names a commit of that project.
        for prepare, suffix in ((repository, ""), (changed, "-modified"), (added, "-modified"),
                                (lambda root: commits.append("unknown"), "")):
            builds = [call for call in self.run_build(prepare=prepare, BUILD_SPARK_IMAGE="true", GIT_CEILING_DIRECTORIES="/")
                      if call[:1] == ["build"]]
            self.assertEqual(len(BUILD_ORDER), len(builds))
            for call in builds:
                self.assertIn(label + commits[-1] + suffix, call, dockerfile(call))

    def test_without_buildx_nothing_is_pulled_or_built(self):
        # The legacy builder sets no TARGETARCH and knows no COPY --chmod.
        calls = self.run_build(status=1, NO_BUILDX="1")
        self.assertIn("docker-buildx", self.stderr)
        self.assertFalse([call for call in calls if call[:1] in (["pull"], ["build"])])

    def test_runtime_dockerfiles_have_no_registry_resolvable_builder_default(self):
        for name in RUNTIME_DOCKERFILES:
            text = (DOCKERFILES / name).read_text(encoding="utf-8")
            self.assertIsNone(re.search(r"^ARG JAR_IMAGE=", text, re.MULTILINE), name)
            self.assertRegex(text, r"(?m)^ARG JAR_IMAGE$", name)
            self.assertRegex(text, r"(?m)^FROM \$\{JAR_IMAGE\} AS jar$", name)

    def test_a_base_without_a_default_is_declared_so_the_build_prints_no_warning(self):
        # A base image ARG has no default on purpose (a bare name would resolve to docker.io/datacraft/*,
        # a namespace this project does not own). BuildKit's InvalidDefaultArgInFrom check warns about
        # every such FROM; the directive below says the empty default is intended, so the image build
        # prints no warning.
        for path in sorted(DOCKERFILES.glob("Dockerfile.*")):
            text = path.read_text(encoding="utf-8")
            lines = text.splitlines()
            directives = []
            for line in lines:
                match = re.match(r"#\s*([a-z]+)\s*=\s*(\S+)\s*$", line)
                if not match:
                    break
                directives.append((match.group(1), match.group(2)))
            no_default = set(re.findall(r"(?m)^ARG ([A-Z_]+)$", text))
            unset_bases = sorted(name for name in no_default if re.search(r"(?m)^FROM \$\{" + name + r"\}", text))
            with self.subTest(dockerfile=path.name):
                self.assertEqual(("syntax", "docker/dockerfile:1"), directives[0] if directives else None)
                if unset_bases:
                    self.assertIn(("check", "skip=InvalidDefaultArgInFrom"), directives, unset_bases)
                else:
                    self.assertNotIn(("check", "skip=InvalidDefaultArgInFrom"), directives)

    def test_only_the_ci_builder_gets_a_repository_context(self):
        self.assertFalse(any("--build-context" in call for call in self.run_build()))
        with tempfile.TemporaryDirectory(prefix="ci seed ") as temp:
            cache = Path(temp) / ".m2/repository"
            cache.mkdir(parents=True)
            local = self.run_build(HOME=temp, DATACRAFT_CI_MAVEN_SEED="true")
            self.assertFalse(any("--build-context" in call for call in local))
            calls = self.run_build(HOME=temp, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted",
                                   DATACRAFT_CI_MAVEN_SEED="true")
            seeded = [call for call in calls if "--build-context" in call]
            self.assertEqual(1, len(seeded))
            self.assertEqual("Dockerfile.build", dockerfile(seeded[0]))
            self.assertEqual("maven-seed=" + str(cache), seeded[0][seeded[0].index("--build-context") + 1])
        docker = (DOCKERFILES / "Dockerfile.build").read_text(encoding="utf-8")
        self.assertIn("FROM scratch AS maven-seed", docker)
        seed = docker.index("cp -a --update=none /maven-seed/. /root/.m2/repository/")
        self.assertIn("--mount=type=bind,from=maven-seed,target=/maven-seed", docker)
        self.assertLess(seed, docker.index("bash deploy/scripts/retry-central-429.sh mvn "))

    def test_maven_dependencies_are_kept_in_a_cache_and_not_in_a_layer(self):
        # A layer with the dependencies, close to 1 GB, was built anew by every change of a pom.xml,
        # and the copy before it stayed in the build cache.
        text = (DOCKERFILES / "Dockerfile.build").read_text(encoding="utf-8")
        instructions = re.sub(r"(?m)^#.*\n", "", text).replace("\\\n", " ")
        runs = re.findall(r"(?m)^RUN .*$", instructions)
        self.assertEqual(1, len(runs), runs)
        self.assertIn("--mount=type=cache,id=datacraft-maven,target=/root/.m2/repository,sharing=locked", runs[0])
        self.assertEqual("FROM scratch", re.findall(r"(?m)^FROM .*$", instructions)[-1])
        self.assertEqual("COPY --from=build /dist/ /dist/", instructions.strip().splitlines()[-1])

    def test_only_builds_from_nothing_but_a_public_base_pull_it_and_the_others_have_it_pulled(self):
        calls = self.run_build(BUILD_SPARK_IMAGE="true")
        builds = [call for call in calls if call[:1] == ["build"]]
        self.assertEqual(BUILD_ORDER, [(dockerfile(call), target(call)) for call in builds])
        for call in builds:
            # --pull would look a local base up on docker.io, a namespace this project does not own.
            # Where there is none, it leaves the public base in the build cache and no image behind.
            local = [value for value in build_args(call).values() if value.startswith(LOCAL)]
            self.assertEqual(not local, "--pull" in call, dockerfile(call))
            pulled = {c[1] for c in calls[:calls.index(call)] if c[:1] == ["pull"]}
            for key, value in build_args(call).items():
                if local and not value.startswith(LOCAL):
                    self.assertIn(value, pulled, f"{dockerfile(call)} {key}")
        self.assertFalse([call for call in calls if call[:1] == ["pull"] and call[1].startswith(LOCAL)])
        for call in builds[3:]:
            self.assertEqual("datacraft/jar-builder:latest", build_args(call)["JAR_IMAGE"])

    def test_a_build_leaves_only_the_images_a_deployment_runs(self):
        # Without this every build left its predecessor's images, several GB, and the ones that only
        # other builds start from kept layers that Docker's own limit for the cache cannot reach.
        calls = self.run_build(BUILD_SPARK_IMAGE="true")
        builds = [call for call in calls if call[:1] == ["build"]]
        last = calls.index(builds[-1])
        self.assertEqual([["image", "rm", *BUILD_ONLY],
                          ["image", "prune", "--force", "--filter", "label=com.example.datacraft.project=datacraft-lab"]],
                         calls[last + 1:])
        # Another project on the same engine has images without a name, too: the label tells ours.
        for call in builds:
            self.assertIn("com.example.datacraft.project=datacraft-lab", call, dockerfile(call))
        self.assertFalse([call for call in calls if "--all" in call or "-a" in call])
        # The images are there; what could not be removed does not make the build a failure.
        self.run_build(CLEANUP_FAILS="1")
        self.assertIn("Could not remove the images that only the build needs.", self.stderr)
        self.assertIn("Could not remove the unused images of earlier builds.", self.stderr)

    def test_script_defaults_equal_the_dockerfile_defaults(self):
        calls = self.run_build(BUILD_SPARK_IMAGE="true")
        for call in calls:
            if call[:1] == ["build"] and dockerfile(call) != "Dockerfile.temurin":
                defaults = arg_defaults(dockerfile(call))
                for key, value in build_args(call).items():
                    if not value.startswith(LOCAL):
                        self.assertEqual(defaults[key], value, f"{dockerfile(call)} {key}")

    def test_overridden_bases_are_used(self):
        calls = self.run_build(MAVEN_IMAGE="maven:test", JRE_IMAGE="jre:test", AIRFLOW_IMAGE="airflow:test")
        builds = {(dockerfile(call), target(call)): build_args(call) for call in calls if call[:1] == ["build"]}
        # The overrides name the official bases; the pinned Temurin release goes on top of them.
        self.assertEqual("maven:test", builds[("Dockerfile.temurin", "jdk")]["BASE_IMAGE"])
        self.assertEqual("jre:test", builds[("Dockerfile.temurin", "jre")]["BASE_IMAGE"])
        self.assertEqual("airflow:test", builds[("Dockerfile.airflow", None)]["AIRFLOW_IMAGE"])
        self.assertNotIn(("Dockerfile.spark", None), builds)
        self.assertIn(["pull", "airflow:test"], calls)

    def test_the_temurin_pin_names_one_release_with_a_checksum_for_each_archive(self):
        text = (DOCKERFILES / "Dockerfile.temurin").read_text(encoding="utf-8")
        args = temurin_args()
        version = args["TEMURIN_VERSION"]
        self.assertRegex(version, r"^25\.\d+\.\d+(\.\d+)?\+\d+$")
        self.assertEqual(version.replace("+", "_"), args["TEMURIN_FILE"])
        checksums = {key: value for key, value in args.items() if key.endswith("_SHA256")}
        self.assertEqual({f"TEMURIN_{kind}_{arch}_SHA256" for kind in ("JRE", "JDK") for arch in ("AMD64", "ARM64")},
                         set(checksums))
        for key, value in checksums.items():
            self.assertRegex(value, r"^[0-9a-f]{64}$", key)
        self.assertEqual(4, len(set(checksums.values())))
        self.assertNotIn("BASE_IMAGE", args)
        for kind, arch, platform in (("jre", "amd64", "x64"), ("jre", "arm64", "aarch64"),
                                     ("jdk", "amd64", "x64"), ("jdk", "arm64", "aarch64")):
            with self.subTest(archive=f"{kind}-{arch}"):
                stage = re.search(rf"(?ms)^FROM scratch AS {kind}-{arch}$(.*?)(?=^FROM )", text)
                assert stage is not None, f"no stage {kind}-{arch}"
                self.assertIn(f"ADD --checksum=sha256:${{TEMURIN_{kind.upper()}_{arch.upper()}_SHA256}} "
                              "https://github.com/adoptium/temurin25-binaries/releases/download/"
                              f"jdk-${{TEMURIN_VERSION}}/OpenJDK25U-{kind}_{platform}_linux_hotspot_"
                              "${TEMURIN_FILE}.tar.gz /temurin.tar.gz", stage.group(1))
        for kind in ("jre", "jdk"):
            with self.subTest(target=kind):
                name = {"jre": "jre-files", "jdk": "jdk"}[kind]
                stage = re.search(rf"(?ms)^FROM \$\{{BASE_IMAGE\}} AS {name}$(.*?)(?=^FROM |\Z)", text)
                assert stage is not None, f"no stage {name}"
                body = stage.group(1)
                # Mounted: a copy would stay in the image as a layer, also after its removal.
                self.assertIn(f"RUN --mount=type=bind,from={kind}-archive,source=/temurin.tar.gz,"
                              "target=/mnt/temurin.tar.gz", body)
                self.assertNotIn("COPY", body)
                # The base's own Java goes first, so that no file of the old release stays among the new.
                self.assertLess(body.index("rm -rf /opt/java/openjdk"), body.index("tar -xzf /mnt/temurin.tar.gz"))
                target_stage = text[text.index(f" AS {kind}\n"):]
                self.assertRegex(target_stage, r"JAVA_VERSION=\"?jdk-\$\{TEMURIN_VERSION\}")

    def test_the_java_floors_are_one_release_the_pin_meets(self):
        pom = (DEPLOY.parent / "pom.xml").read_text(encoding="utf-8")
        smoke = (DEPLOY.parent / "cicd" / "images" / "smoke-images.sh").read_text(encoding="utf-8")
        enforcer = re.search(r"<requireJavaVersion>\s*<version>\[([0-9.]+),\)</version>", pom)
        image = re.search(r"(?m)^java_floor=([0-9.]+)$", smoke)
        assert enforcer is not None and image is not None, "a Java floor is missing"
        self.assertEqual(enforcer.group(1), image.group(1))

        def release(value):
            return tuple(int(part) for part in re.findall(r"\d+", value.split("+")[0]))

        self.assertGreaterEqual(release(temurin_args()["TEMURIN_VERSION"]), release(enforcer.group(1)))

    def test_a_failed_pull_is_retried_before_the_build_goes_on(self):
        # Docker Hub drops a token request now and then ("failed to fetch anonymous token ... EOF"),
        # which once stopped a local build that a plain rerun then finished.
        calls = self.run_build(FAILING="apache/airflow:slim-3.4.1", FAILURES="2")
        self.assertEqual(3, calls.count(["pull", "apache/airflow:slim-3.4.1"]))
        built = [(dockerfile(call), target(call)) for call in calls if call[:1] == ["build"]]
        self.assertEqual(BUILD_ORDER[:5], built)
        self.assertIn("apache/airflow:slim-3.4.1", self.stderr)

    def test_a_pull_that_keeps_failing_stops_the_build(self):
        calls = self.run_build(status=1, FAILING="apache/airflow:slim-3.4.1", FAILURES="99")
        self.assertEqual(3, calls.count(["pull", "apache/airflow:slim-3.4.1"]))
        built = [(dockerfile(call), target(call)) for call in calls if call[:1] == ["build"]]
        self.assertEqual(BUILD_ORDER[:4], built)
        self.assertIn("apache/airflow:slim-3.4.1", self.stderr)

    def test_a_build_that_pulls_its_base_is_retried_like_a_pull(self):
        base = "BASE_IMAGE=maven:3.10.0-eclipse-temurin-25"
        calls = self.run_build(FAILING=base, FAILURES="2")
        self.assertEqual(3, len([call for call in calls if base in call]))
        calls = self.run_build(status=1, FAILING=base, FAILURES="99")
        self.assertEqual(3, len([call for call in calls if call[:1] == ["build"]]), "and nothing after it")
        self.assertIn("failed 3 times", self.stderr)

    def test_the_jre_image_holds_one_java(self):
        # On top of the official JRE image the old release would stay below the new one, in all
        # images that start from it. ENV is not among the files, so the stage sets it again.
        text = (DOCKERFILES / "Dockerfile.temurin").read_text(encoding="utf-8")
        stage = text[text.index("\nFROM scratch AS jre\n"):]
        self.assertIn("COPY --from=jre-files / /", stage)
        for name in ("JAVA_HOME", "PATH", "LANG", "LC_ALL", "JAVA_VERSION"):
            self.assertRegex(stage, rf"(?m)^(ENV |    ){name}=")

    def test_airflow_base_is_the_slim_image_with_the_fab_security_fixes(self):
        # The full image has some eighty providers that no DAG and no service here uses.
        tag = arg_defaults("Dockerfile.airflow")["AIRFLOW_IMAGE"].rsplit(":", 1)[1]
        self.assertTrue(tag.startswith("slim-"), tag)
        tag = tag.removeprefix("slim-")
        self.assertGreaterEqual(tuple(int(part) for part in tag.split(".")), (3, 3, 2))

    def test_runtime_images_keep_their_user_and_data_directory_contracts(self):
        jvm = (DOCKERFILES / "Dockerfile.jvm").read_text(encoding="utf-8")
        instructions = [line for line in jvm.splitlines() if line and not line.startswith("#")]
        users = [line.split()[1] for line in instructions if line.startswith("USER ")]
        self.assertTrue(users and re.fullmatch(r"[1-9]\d*:[1-9]\d*", users[-1]), "numeric non-root USER")
        self.assertLess(instructions.index(f"USER {users[-1]}"),
                        next(i for i, line in enumerate(instructions) if line.startswith("ENTRYPOINT")))
        # Compose may mount the shared volume on the API first; the Airflow image must seed it. An ENV
        # naming the directory creates nothing, and the file jobs need it to stay confined.
        self.assertFalse([line for line in instructions if not line.startswith("ENV ")
                          and re.search(r"/opt/datacraft/data(?![\w.-])", line)])
        self.assertIn("ENV DATACRAFT_DATA_ROOT=/opt/datacraft/data", instructions)
        # The API must not limp on after an OutOfMemoryError; the JVM option precedes -jar.
        entrypoint = json.loads(next(line for line in instructions
                                     if line.startswith("ENTRYPOINT "))[len("ENTRYPOINT "):])
        self.assertEqual(["java", "-XX:+ExitOnOutOfMemoryError", "-jar",
                          "/opt/datacraft/datacraft-cli.jar"], entrypoint)
        airflow = (DOCKERFILES / "Dockerfile.airflow").read_text(encoding="utf-8")
        self.assertRegex(airflow, r"(?m)^RUN mkdir -p /opt/datacraft/data .*chmod -R g\+rwX /opt/datacraft/data$")
        # The Spark image creates the same directory, and its jobs stay inside it in the same way.
        spark = (DOCKERFILES / "Dockerfile.spark").read_text(encoding="utf-8")
        self.assertRegex(spark, r"(?m)^RUN mkdir -p /opt/datacraft/data ")
        self.assertRegex(spark, r"(?m)^\s+DATACRAFT_DATA_ROOT=/opt/datacraft/data$")

    def test_the_api_image_installs_nothing(self):
        # Its one package, curl for the health check, brought nineteen more with it, and on 2027-01-01
        # a mirror that kept answering 502 failed the whole build in spite of five retries.
        jvm = (DOCKERFILES / "Dockerfile.jvm").read_text(encoding="utf-8")
        self.assertNotRegex(jvm, r"apt(-get)? |curl")

    def test_the_health_check_of_the_api_image_reads_the_status(self):
        jvm = (DOCKERFILES / "Dockerfile.jvm").read_text(encoding="utf-8")
        line = re.search(r'(?m)^HEALTHCHECK .*\\\n\s+CMD (\[.*\])$', jvm)
        assert line is not None, "no HEALTHCHECK in the exec form"
        command = json.loads(line.group(1))

        def exit_code(port):
            bound = [part.replace("/8080", f"/{port}") for part in command]
            return subprocess.run(bound, stderr=subprocess.DEVNULL, timeout=60, check=False).returncode

        requests = []
        for status, healthy in ((200, True), (503, False), (404, False)):
            class Answer(BaseHTTPRequestHandler):
                def do_GET(self):
                    requests.append(self.path)
                    # The code and the phrase must not be mixed up: only the first is the status.
                    self.send_response(status, "200 of 200")
                    self.end_headers()

                def log_message(self, format, *args):
                    pass

            with self.subTest(status=status), HTTPServer(("127.0.0.1", 0), Answer) as server:
                thread = threading.Thread(target=server.serve_forever)
                thread.start()
                try:
                    self.assertEqual(healthy, exit_code(server.server_port) == 0)
                finally:
                    server.shutdown()
                    thread.join()
        self.assertEqual(["/health"] * 3, requests)
        self.assertNotEqual(0, exit_code(server.server_port), "nothing listens any more")

    def test_every_image_takes_its_java_from_the_pinned_temurin_release(self):
        # The official images lag security releases (25.0.5 on 2026-10-27, five days after its
        # release), and the Spark base image lags further (25.0.3 on 2026-10-11). Every image
        # therefore runs the pinned release that Dockerfile.temurin puts on top of the official base.
        calls = self.run_build(BUILD_SPARK_IMAGE="true", JRE_IMAGE="jre:test")
        builds = {dockerfile(call): build_args(call) for call in calls if call[:1] == ["build"]}
        self.assertEqual("datacraft/maven:latest", builds["Dockerfile.build"]["MAVEN_IMAGE"])
        self.assertRegex((DOCKERFILES / "Dockerfile.build").read_text(encoding="utf-8"), r"(?m)^ARG MAVEN_IMAGE$")
        for name in RUNTIME_DOCKERFILES:
            with self.subTest(dockerfile=name):
                self.assertEqual("datacraft/jre:latest", builds[name]["JRE_IMAGE"])
                text = (DOCKERFILES / name).read_text(encoding="utf-8")
                self.assertNotIn("JRE_IMAGE", arg_defaults(name))
                self.assertRegex(text, r"(?m)^ARG JRE_IMAGE$")
                self.assertRegex(text, r"(?m)^FROM \$\{JRE_IMAGE\}( AS jre)?$")
        spark = (DOCKERFILES / "Dockerfile.spark").read_text(encoding="utf-8").splitlines()
        # Removed before the copy: a COPY onto the old runtime would leave its other files in place.
        removal, copy = spark.index("RUN rm -rf /opt/java/openjdk"), spark.index(
            "COPY --from=jre /opt/java/openjdk /opt/java/openjdk")
        self.assertLess(removal, copy)
        self.assertIn("ENV JAVA_HOME=/opt/java/openjdk", spark[copy:])

    def test_one_failed_package_download_does_not_fail_an_image_build(self):
        # A mirror answering one request with 502 failed a build on 2026-10-11. apt gives up at
        # once unless told to retry; pip retries by default.
        for name in RUNTIME_DOCKERFILES + ("Dockerfile.build",):
            text = (DOCKERFILES / name).read_text(encoding="utf-8")
            for call in re.findall(r"apt-get [^\n]*", re.sub(r"(?m)^#.*$", "", text)):
                with self.subTest(dockerfile=name, call=call):
                    self.assertRegex(call, r"^apt-get -o Acquire::Retries=[3-9] ")

    def test_the_image_and_the_dag_tests_install_the_security_overrides_last(self):
        # Reassert the TLS pins after pyspark, even when they match the constraints.
        # pip check must run on the final resolution.
        dockerfile = (DOCKERFILES / "Dockerfile.airflow").read_text(encoding="utf-8")
        self.assertIn("COPY orchestration/airflow/security-overrides.txt /tmp/security-overrides.txt",
                      dockerfile)
        match = re.search(r"(?m)^RUN pip install (?:.*\\\n)*.*$", dockerfile)
        assert match is not None, "Dockerfile.airflow has no RUN pip install"
        install = match.group(0)
        script = (DEPLOY.parent / "cicd" / "airflow" / "install-airflow.sh").read_text(encoding="utf-8")
        for name, text, overrides in (
                ("Dockerfile.airflow", install, "-r /tmp/security-overrides.txt"),
                ("install-airflow.sh", script, "-r orchestration/airflow/security-overrides.txt")):
            with self.subTest(name):
                self.assertIn(overrides, text)
                position = text.index(overrides)
                self.assertLess(text.rindex("pyspark=="), position)
                self.assertLess(text.rindex("--constraint"), position)
                self.assertIn("pip check", text[position:])

    def test_a_code_change_does_not_download_the_python_packages_again(self):
        # Docker rebuilds every layer after the first one whose input changed. The jar and the DAGs
        # change with the code, the Python packages (pyspark alone is about 450 MB) do not.
        lines = (DOCKERFILES / "Dockerfile.airflow").read_text(encoding="utf-8").splitlines()
        install = next(i for i, line in enumerate(lines) if line.startswith("RUN pip install "))
        for copied in ("COPY --from=jar ", "COPY orchestration/airflow/dags/ ",
                       "COPY --chmod=755 deploy/scripts/airflow-bootstrap.sh "):
            position = next(i for i, line in enumerate(lines) if line.startswith(copied))
            self.assertLess(install, position, copied.strip())


if __name__ == "__main__":
    unittest.main()
