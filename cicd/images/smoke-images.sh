#!/usr/bin/env bash
# Builds the real images and verifies the runtime surfaces: the API image (no start without a
# token, health, 401 without the token, non-root user, read-only jar, no data directory, a Spark job
# answering 500 FAILED), the optional spark-submit image (a conversion inside its data directory,
# none outside it) and the Airflow image (dependency and security floors, the shared data volume's
# permissions, the initializer under an unknown UID, the three pipelines run inside the image).
# Needs Docker. Disposable CI runners only: it creates and removes the build
# context canaries .env and backups/ci-probe.dump, and refuses to run when either exists.
set -euo pipefail
# shellcheck source=cicd/lib.sh
. "$(dirname "$0")/../lib.sh"
cd "$REPO_ROOT"

container="datacraft-ci-api-${GITHUB_RUN_ID:-$$}"
probe_volume="datacraft-ci-data-${GITHUB_RUN_ID:-$$}"
spark_volume="datacraft-ci-spark-${GITHUB_RUN_ID:-$$}"
work=$(scratch_dir image-smoke)
# Build-context canaries: .dockerignore must keep database dumps and env files out of every image.
canaries=(.env backups/ci-probe.dump)
created=()
created_backups=false
cleanup() {
  local status=$?
  trap - EXIT
  docker rm -f "$container" "$container-unauthenticated" >/dev/null 2>&1 || true
  docker volume rm -f "$probe_volume" "$spark_volume" >/dev/null 2>&1 || true
  rm -rf -- "$work"
  if ((${#created[@]})); then rm -f -- "${created[@]}"; fi
  if [[ "$created_backups" == true ]]; then rmdir -- backups 2>/dev/null || true; fi
  exit "$status"
}
trap cleanup EXIT

for canary in "${canaries[@]}"; do
  [[ ! -e "$canary" && ! -L "$canary" ]] || fail "Refusing to overwrite existing $canary."
done
if [[ ! -d backups ]]; then
  created_backups=true
  mkdir backups
fi
for canary in "${canaries[@]}"; do
  created+=("$canary")
  : > "$canary"
done

# The optional Spark image too: no stack uses it, and it would otherwise never be built.
BUILD_SPARK_IMAGE=true bash deploy/scripts/build-images.sh

# What `COPY . .` of the jar build receives, as Docker itself sends it: written to a tar archive, so
# no image is left of it.
printf 'FROM scratch\nCOPY . /\n' | docker build --quiet --file - --output "type=tar,dest=$work/context.tar" . >/dev/null
tar -tf "$work/context.tar" > "$work/context.txt"
grep -qx 'pom.xml' "$work/context.txt" || fail "The build context could not be read."
if grep -E '^(\.env|backups(/|$))' "$work/context.txt"; then
  fail "The build context contains backups/ or .env, which the jar build would copy into a layer."
fi

# Only the images a deployment runs stay, with the public bases they are built on.
left=$(docker image ls --filter label=com.example.datacraft.project=datacraft-lab --format '{{.Repository}}' | sort -u | paste -sd ' ' -)
[[ "$left" == "datacraft/airflow datacraft/jvm datacraft/spark" ]] ||
  fail "The build leaves other images than the three that run: $left"

# Every image runs the Temurin release pinned in deploy/docker/Dockerfile.temurin, which is at or
# above the floor the Enforcer also requires (a test keeps the two floors equal).
java_floor=25.0.5
pinned=$(sed -n 's/^ARG TEMURIN_VERSION=//p' deploy/docker/Dockerfile.temurin)
[[ -n "$pinned" ]] || fail "deploy/docker/Dockerfile.temurin pins no TEMURIN_VERSION."
jre_release() { # <image> <key>: one value from the Java release file of the image
  docker run --rm --entrypoint sed "$1" -n "s/^$2=\"\\(.*\\)\"\$/\\1/p" /opt/java/openjdk/release
}
printf '%s\n' "$java_floor" "${pinned%%+*}" | sort -V -C ||
  fail "The pinned Temurin $pinned is below the Java floor $java_floor."
# Dockerfile.temurin holds the JDK that compiles the jar to the same pin while it is built.
for image in datacraft/jvm:latest datacraft/airflow:latest datacraft/spark:latest; do
  image_runtime=$(jre_release "$image" JAVA_RUNTIME_VERSION)
  [[ "$image_runtime" == "$pinned-LTS" ]] ||
    fail "$image runs Java '$image_runtime', not the pinned Temurin $pinned."
done

# The image serves on all interfaces, so without a token it must refuse to start at all. A server
# that started instead would never return, so the run is bounded: the job would otherwise end at
# its own time limit, with nothing that names the cause.
refused=0
refusal=$(timeout --kill-after=10 60 docker run --rm --name "$container-unauthenticated" \
  datacraft/jvm:latest 2>&1) || refused=$?
case "$refused" in
  2) ;;
  124 | 137) fail "datacraft/jvm kept running without DATACRAFT_API_TOKEN instead of refusing to start." ;;
  *) fail "datacraft/jvm without a token: expected exit status 2, got $refused: $refusal" ;;
esac
[[ "$refusal" == *"without DATACRAFT_API_TOKEN"* ]] ||
  fail "datacraft/jvm without a token stopped for another reason: $refusal"

# A test-only token for this run. The container receives it through its environment; the checks
# below also put it on the command line of curl in a container of its own, which ends with the runner.
DATACRAFT_API_TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
export DATACRAFT_API_TOKEN
docker run -d --name "$container" -e DATACRAFT_API_TOKEN datacraft/jvm:latest >/dev/null
# The health check of the image itself decides: Compose and Swarm act on nothing else.
health=starting
for ((attempt=0; attempt<30; attempt++)); do
  health=$(docker inspect --format '{{.State.Health.Status}}' "$container")
  [[ "$health" == starting ]] || break
  sleep 2
done
if [[ "$health" != healthy ]]; then
  docker logs "$container"
  docker inspect --format '{{json .State.Health.Log}}' "$container"
  fail "The health check of datacraft/jvm says '$health' instead of healthy."
fi
[[ "$(docker exec "$container" id -u)" != 0 ]] || fail "datacraft/jvm must not run as root."
if docker exec "$container" test -w /opt/datacraft/datacraft-cli.jar; then
  fail "The datacraft/jvm runtime user can modify the CLI jar."
fi
# Docker seeds an empty named volume from the first image that mounts it. Compose may start the API
# first, so its image must not ship the data directory (see the next probe).
if docker exec "$container" test -e /opt/datacraft/data; then
  fail "datacraft/jvm must not contain /opt/datacraft/data."
fi
docker exec "$container" java -jar /opt/datacraft/datacraft-cli.jar --command noop --json
# The API image has no HTTP client; the Airflow image has curl and joins the network of the API.
api() { # <curl arguments>: the response body, then the status code on a line of its own
  docker run --rm --network "container:$container" --entrypoint curl datacraft/airflow:latest \
    -sS -m 10 -w '\n%{http_code}' "$@"
}
bearer="Authorization: Bearer $DATACRAFT_API_TOKEN"
# /health is open for the health check; everything under /jobs needs exactly this token.
anonymous=$(api http://127.0.0.1:8080/jobs) || true
[[ "${anonymous##*$'\n'}" == 401 ]] || fail "GET /jobs without a token: expected HTTP 401, got: $anonymous"
mistaken=$(api -H "${bearer}0" -X POST http://127.0.0.1:8080/jobs/noop/runs) || true
[[ "${mistaken##*$'\n'}" == 401 ]] ||
  fail "POST /jobs/noop/runs with a wrong token: expected HTTP 401, got: $mistaken"
listed=$(api -H "$bearer" http://127.0.0.1:8080/jobs) || true
[[ "${listed##*$'\n'}" == 200 && "$listed" == *'"name":"csv-profile"'* ]] ||
  fail "GET /jobs with the token: expected HTTP 200 and the job list, got: $listed"
# A Spark job on the Spark-less image answers with a FAILED result instead of hanging the request.
spark_response=$(api -H "$bearer" -X POST http://127.0.0.1:8080/jobs/spark-version/runs) || true
[[ "${spark_response##*$'\n'}" == 500 && "$spark_response" == *'"status":"FAILED"'* ]] ||
  fail "POST /jobs/spark-version/runs on datacraft/jvm: expected HTTP 500 FAILED, got: $spark_response"

# The floors are the ones the dags job enforces; the checkout is mounted read-only to run them.
docker run --rm --entrypoint bash -v "$PWD:/workspace:ro" datacraft/airflow:latest -c '
set -euo pipefail
python -m pip check
python -B /workspace/cicd/airflow/check_security_floor.py
airflow version
java -version
spark-submit --version'

# Fresh named volume, mounted in the order Compose may use: API (read-only) first, then an Airflow
# task under a non-default AIRFLOW_UID through the real entrypoint. The task must be able to write,
# and the non-root API must read the result through a read-only mount. Its user cannot write the
# directory anyway (airflow:0, mode 0775), so only the mount options show that it is read-only.
docker volume create "$probe_volume" >/dev/null
docker run --rm --entrypoint sh -v "$probe_volume:/opt/datacraft/data:ro" datacraft/jvm:latest -c \
  'test -d /opt/datacraft/data'
docker run --rm --user 1000:0 -v "$probe_volume:/opt/datacraft/data" datacraft/airflow:latest bash -c \
  'mkdir -p /opt/datacraft/data/ingest && echo probe > /opt/datacraft/data/ingest/probe && touch /opt/datacraft/data/probe' ||
  fail "An Airflow task with AIRFLOW_UID=1000 cannot write the fresh datacraft-data volume."
docker run --rm --entrypoint sh -v "$probe_volume:/opt/datacraft/data:ro" datacraft/jvm:latest -c \
  'test "$(cat /opt/datacraft/data/ingest/probe)" = probe &&
  awk '\''$5 == "/opt/datacraft/data" { split($6, options, ","); ro = options[1] == "ro" } END { exit !ro }'\'' /proc/self/mountinfo' ||
  fail "datacraft/jvm cannot read Airflow output, or its data mount is not read-only."

# The optional spark-submit image, through its entry point and as its non-root user: a conversion
# and a count inside the data directory, and no output outside it. The last line a job prints is
# its JSON result; what Spark logs goes to a file that is shown when a check fails.
spark_job() { # <CLI arguments>: the JSON result of one job
  docker run --rm -v "$spark_volume:/opt/datacraft/data" datacraft/spark:latest --master 'local[1]' \
    /opt/datacraft/datacraft-cli.jar --master 'local[1]' --json "$@" 2> "$work/spark-job.log" | tail -n 1
}
spark_failed() { # <message>
  tail -n 30 "$work/spark-job.log"
  fail "$1"
}
docker volume create "$spark_volume" >/dev/null
# shellcheck disable=SC2016
docker run --rm --entrypoint sh -v "$spark_volume:/opt/datacraft/data" datacraft/spark:latest -c \
  'test "$(id -u)" != 0 && printf "id,note\n1,a\n2,b\n" > /opt/datacraft/data/in.csv' ||
  fail "datacraft/spark runs as root, or its user cannot write a fresh data volume."
converted=$(spark_job --command csv-to-parquet --param input=/opt/datacraft/data/in.csv \
  --param output=/opt/datacraft/data/out.parquet) || true
[[ "$converted" == *'"status":"SUCCEEDED"'* && "$converted" == *'"rows":"2"'* ]] ||
  spark_failed "datacraft/spark did not convert a CSV file inside its data directory: $converted"
counted=$(spark_job --command row-count --param input=/opt/datacraft/data/out.parquet \
  --param expectedRows=2) || true
[[ "$counted" == *'"status":"SUCCEEDED"'* ]] ||
  spark_failed "datacraft/spark did not count the rows it had written: $counted"
escaped=$(spark_job --command csv-to-parquet --param input=/opt/datacraft/data/in.csv \
  --param output=/tmp/out.parquet) || true
[[ "$escaped" == *'"status":"FAILED"'* && "$escaped" == *'must be inside the configured data root'* ]] ||
  spark_failed "datacraft/spark accepted an output outside its data directory: $escaped"

# The one-shot initializer as both stacks start it, under an AIRFLOW_UID the image does not know:
# Airflow refuses to run as a user without a name, and only the image's entrypoint gives this UID
# one. The database is SQLite inside the container, which is removed with it.
if ! initialized=$(docker run --rm --user 1000:0 \
  -e AIRFLOW__CORE__AUTH_MANAGER=airflow.providers.fab.auth_manager.fab_auth_manager.FabAuthManager \
  -e AIRFLOW__CORE__LOAD_EXAMPLES=false \
  -e AIRFLOW_ADMIN_USERNAME=uid-probe -e AIRFLOW_ADMIN_EMAIL=uid-probe@example.invalid \
  -e AIRFLOW_ADMIN_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')" \
  datacraft/airflow:latest bash /opt/datacraft/airflow-bootstrap.sh 2>&1); then
  printf '%s\n' "$initialized" | tail -n 40
  fail "The initializer cannot migrate the database and create the admin under AIRFLOW_UID=1000."
fi
[[ "$initialized" == *'User "uid-probe" created with role "Admin"'* ]] ||
  fail "The initializer under AIRFLOW_UID=1000 ended without creating the admin."

docker run --rm --entrypoint python \
  -v "$PWD:/workspace:ro" datacraft/airflow:latest \
  -B /workspace/tests/smoke/airflow_runtime_smoke.py --jar /opt/datacraft/datacraft-cli.jar
notice "Runtime images verified" "datacraft/jvm, datacraft/airflow and datacraft/spark were built" \
  "from this commit and are all the build leaves; they run Java $pinned;" \
  "the API starts only with a token and answers 401 without it; the Spark image converted and" \
  "counted a file inside its data directory; the initializer ran under UID 1000; the three" \
  "pipelines ran inside the Airflow image. SFTP refused disabled checks and a wrong pin," \
  "then recovered with the original pin."
