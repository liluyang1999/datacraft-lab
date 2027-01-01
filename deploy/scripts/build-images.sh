#!/usr/bin/env bash
# Builds all datacraft container images. The jar is compiled once and copied into each of them.
# What stays are the images a deployment runs: the ones that only feed the others, and the unused
# images of earlier builds, are removed at the end (docs/guides/deployment.md, section 1).
#
# Env toggles:
#   BUILD_SPARK_IMAGE=true   also build datacraft/spark (its base image is a 740 MB download)
#   MAVEN_IMAGE / JRE_IMAGE / AIRFLOW_IMAGE / SPARK_IMAGE   override a public base image
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

require_docker
# The legacy builder sets no TARGETARCH and knows no COPY --chmod, and fails on both without saying why.
docker buildx version >/dev/null 2>&1 ||
  die "Docker Buildx is required to build the images. Install the docker-buildx-plugin package (docker-buildx from the Ubuntu archive)."
cd "${REPO_ROOT}"

# The commit an image comes from: the version stays the same from one release to the next. It also
# replaces the label of the official bases, which name a commit of their own project.
revision="$(git rev-parse HEAD 2>/dev/null)" || revision=unknown
if [[ "${revision}" != unknown && -n "$(git status --porcelain)" ]]; then
  revision+="-modified"
fi
# The second label marks an image as one of this project, whatever its name.
PROJECT_LABEL="com.example.datacraft.project=datacraft-lab"
label=(--label "org.opencontainers.image.revision=${revision}" --label "${PROJECT_LABEL}")

JAR_IMAGE="datacraft/jar-builder:latest"
# The official bases with the pinned Temurin release of deploy/docker/Dockerfile.temurin on top:
# every image runs that release, not whatever Java the official images carry at the moment.
TEMURIN_JDK_IMAGE="datacraft/maven:latest"
TEMURIN_JRE_IMAGE="datacraft/jre:latest"
# Public bases; keep the Airflow and Spark defaults equal to the ARG defaults in deploy/docker.
MAVEN_IMAGE="${MAVEN_IMAGE:-maven:3.10.0-eclipse-temurin-25}"
JRE_IMAGE="${JRE_IMAGE:-eclipse-temurin:25-jre}"
AIRFLOW_IMAGE="${AIRFLOW_IMAGE:-apache/airflow:slim-3.4.1}"
SPARK_IMAGE="${SPARK_IMAGE:-apache/spark:4.2.0-scala2.13-java25-python3-ubuntu}"

# A registry drops a request now and then ("failed to fetch anonymous token ... EOF"); a second try
# usually succeeds, so one dropped connection during a download does not end the build.
retry() { # <command that downloads>
  local attempt
  for attempt in 1 2 3; do
    "$@" && return 0
    if ((attempt < 3)); then
      warn "$* failed (attempt ${attempt} of 3); trying again in $((attempt * 10)) s."
      sleep $((attempt * 10))
    fi
  done
  die "$* failed 3 times."
}

# Every build looks for the current release of its public base, so a host with stale cached images
# still gets current OS patches. Dockerfile.temurin starts from nothing but a public base and uses
# --pull, which leaves that base in the build cache only. The other builds also start FROM a local
# datacraft/* image, which --pull would look up on docker.io (a third-party namespace): their public
# bases are pulled by name.
log "Building datacraft/maven and datacraft/jre (the pinned Temurin release)..."
retry docker build --pull -f deploy/docker/Dockerfile.temurin "${label[@]}" --target jdk \
  --build-arg BASE_IMAGE="${MAVEN_IMAGE}" -t "${TEMURIN_JDK_IMAGE}" deploy/docker
retry docker build --pull -f deploy/docker/Dockerfile.temurin "${label[@]}" --target jre \
  --build-arg BASE_IMAGE="${JRE_IMAGE}" -t "${TEMURIN_JRE_IMAGE}" deploy/docker

log "Building datacraft/jar-builder (compiles the CLI jar)..."
seed=()
if [[ "${DATACRAFT_CI_MAVEN_SEED:-}" == true && "${GITHUB_ACTIONS:-}" == true &&
      "${RUNNER_ENVIRONMENT:-}" == github-hosted && -d "$HOME/.m2/repository" ]]; then
  seed=(--build-context "maven-seed=$HOME/.m2/repository")
  log "Reusing the hosted backend dependency cache for the builder."
fi
docker build -f deploy/docker/Dockerfile.build "${label[@]}" "${seed[@]}" \
  --build-arg MAVEN_IMAGE="${TEMURIN_JDK_IMAGE}" -t "${JAR_IMAGE}" .

log "Building datacraft/jvm (API + lightweight jobs)..."
docker build -f deploy/docker/Dockerfile.jvm "${label[@]}" --build-arg JAR_IMAGE="${JAR_IMAGE}" \
  --build-arg JRE_IMAGE="${TEMURIN_JRE_IMAGE}" -t datacraft/jvm:latest .

log "Building datacraft/airflow (orchestrator)..."
retry docker pull "${AIRFLOW_IMAGE}"
docker build -f deploy/docker/Dockerfile.airflow "${label[@]}" --build-arg JAR_IMAGE="${JAR_IMAGE}" \
  --build-arg JRE_IMAGE="${TEMURIN_JRE_IMAGE}" --build-arg AIRFLOW_IMAGE="${AIRFLOW_IMAGE}" -t datacraft/airflow:latest .

if [[ "${BUILD_SPARK_IMAGE:-false}" == "true" ]]; then
  log "Building datacraft/spark (Spark job runner)..."
  retry docker pull "${SPARK_IMAGE}"
  docker build -f deploy/docker/Dockerfile.spark "${label[@]}" --build-arg JAR_IMAGE="${JAR_IMAGE}" \
    --build-arg JRE_IMAGE="${TEMURIN_JRE_IMAGE}" --build-arg SPARK_IMAGE="${SPARK_IMAGE}" -t datacraft/spark:latest .
fi

# These three only feed the builds above. Their layers stay in the build cache, which Docker keeps
# within its own limit and which makes the next build quick; an image would hold them for good.
docker image rm "${JAR_IMAGE}" "${TEMURIN_JDK_IMAGE}" "${TEMURIN_JRE_IMAGE}" >/dev/null ||
  warn "Could not remove the images that only the build needs."
# Each build takes the name :latest from the images of the one before, which then stay without a
# name: up to several GB each time. Only images of this project go, and none that has a name or a
# container, so the running stack and every tag kept for a rollback are safe.
docker image prune --force --filter "label=${PROJECT_LABEL}" ||
  warn "Could not remove the unused images of earlier builds."

log "Done. Next: bash deploy/scripts/compose-up.sh"
