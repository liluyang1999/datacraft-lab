#!/usr/bin/env bash
# Starts the complete Compose stack from the images smoke-images.sh built and exercises the real
# scheduler -> Execution API -> LocalExecutor path: fresh generated secrets, the admin login, the
# API token, the data volume's permissions, the three image-baked DAGs, one triggered run, the regular
# health check, and a metadata backup restored into a separate database, then the desktop against
# both services.
# Needs Docker, JDK 25 and the Linux desktop test prerequisites. Disposable CI runners only: it
# refuses to run unless CI=true and when deploy/compose/.env exists, and it removes the stack and
# its volumes.
set -euo pipefail
# shellcheck source=cicd/lib.sh
. "$(dirname "$0")/../lib.sh"
cd "$REPO_ROOT"

[[ "${CI:-}" == true ]] || fail "Run only on an isolated CI runner."
env_file="$PWD/deploy/compose/.env"
[[ ! -e "$env_file" && ! -L "$env_file" ]] || fail "Preserving existing .env; refusing smoke test."
export COMPOSE_PROJECT_NAME="datacraft-smoke-${GITHUB_RUN_ID:-$$}"
compose=(docker compose -f deploy/compose/docker-compose.yml)
dags=(datacraft_engine_jobs datacraft_spark_etl datacraft_sftp_ingest)
created_env=false
backup_dir=""
cleanup() {
  local status=$?
  trap - EXIT
  if [[ "$created_env" == true ]]; then
    if ((status != 0)); then
      # Each part becomes an annotation of the failed step (cicd/step.py keeps the last eight), so
      # the parts that most often explain a failure come last.
      local service
      for service in postgres airflow-triggerer datacraft-api airflow-init airflow-apiserver \
        airflow-dag-processor airflow-scheduler; do
        diagnose "Compose: log of $service" "${compose[@]}" logs --no-color --no-log-prefix --tail 30 "$service"
      done
      # Task output goes to the airflow-logs volume, which the teardown below removes.
      diagnose "Compose: Airflow task logs" "${compose[@]}" exec -T airflow-scheduler sh -c \
        'find /opt/airflow/logs -type f -name "*.log" -exec tail -n 25 {} +'
      diagnose "Compose: containers" "${compose[@]}" ps -a --format 'table {{.Service}}\t{{.State}}\t{{.Status}}'
    fi
    # Quiet: the removal of each container would otherwise be the last lines of a failed step.
    "${compose[@]}" down -v --remove-orphans >/dev/null 2>&1 || {
      echo "The Compose stack could not be removed." >&2
      status=1
    }
    rm -f -- "$env_file"
  fi
  [[ -z "$backup_dir" ]] || rm -rf -- "$backup_dir"
  exit "$status"
}
trap cleanup EXIT
python3 -B deploy/scripts/deployment_env.py init
created_env=true

# Resolved configuration: locally built images are never pulled (the datacraft/* names resolve to a
# third-party Docker Hub namespace), and the DAGs come from the image rather than a bind mount.
"${compose[@]}" config --format json | python3 -B -c '
import json, sys
services = json.load(sys.stdin)["services"]
pulled = sorted(name for name, service in services.items()
                if "build" in service and service.get("pull_policy") != "never")
mounted = sorted(name for name, service in services.items()
                 for volume in service.get("volumes", []) if volume.get("target") == "/opt/airflow/dags")
if pulled or mounted:
    sys.exit(f"Buildable services without pull_policy never: {pulled}; DAG bind mounts: {mounted}")
'
bash deploy/scripts/compose-up.sh

# The admin password reached `airflow users create` on stdin and is the one that signs in, and the
# generated API token is the one datacraft-api demands, each on the address Compose published.
airflow_address=$("${compose[@]}" port airflow-apiserver 8080)
engine_address=$("${compose[@]}" port datacraft-api 8080)
for address in "$airflow_address" "$engine_address"; do
  [[ "$address" =~ ^127\.0\.0\.1:[0-9]+$ ]] || fail "Expected a loopback port for the Compose probe."
done
revision=$(python3 -B cicd/release/version.py)
check_running_cli "$("${compose[@]}" ps -q datacraft-api)" datacraft/jvm:latest "$revision"
check_running_cli "$("${compose[@]}" ps -q airflow-scheduler)" datacraft/airflow:latest "$revision"
python3 -B cicd/images/check_access.py --monitor --expected-version "$revision" --env-file "$env_file" \
  --airflow "http://$airflow_address" --api "http://$engine_address"

# Airflow tasks can write the shared data volume even though the API may have mounted it first; the
# non-root API reads it through a read-only mount confined by DATACRAFT_DATA_ROOT.
"${compose[@]}" exec -T airflow-scheduler python -c \
  'import pathlib; pathlib.Path("/opt/datacraft/data/.compose-smoke").write_text("probe")'
# shellcheck disable=SC2016
"${compose[@]}" exec -T datacraft-api sh -c '
test "$(id -u)" != 0 &&
test "$DATACRAFT_DATA_ROOT" = /opt/datacraft/data &&
test "$(cat /opt/datacraft/data/.compose-smoke)" = probe &&
awk '\''$5 == "/opt/datacraft/data" { split($6, options, ","); ro = options[1] == "ro" } END { exit !ro }'\'' /proc/self/mountinfo' ||
  fail "datacraft-api must run non-root with a read-only data mount at DATACRAFT_DATA_ROOT."

# The DAG processor serializes newly discovered DAGs asynchronously. All three must appear: a DAG
# that fails to import inside the image would otherwise go unnoticed, since only one is triggered.
registered() {
  local dag
  for dag in "${dags[@]}"; do
    "${compose[@]}" exec -T airflow-scheduler airflow dags details --output json "$dag" >/dev/null 2>&1 ||
      return 1
  done
}
ready=false
for ((attempt=0; attempt<36; attempt++)); do
  if registered; then
    ready=true
    break
  fi
  sleep 5
done
[[ "$ready" == true ]] || fail "Not every DAG was registered: ${dags[*]}."
# The registered DAGs are the ones baked into the image next to the jar, not a host checkout.
if ! "${compose[@]}" exec -T airflow-scheduler python -c '
import sys
sys.exit(any(line.split()[4] == "/opt/airflow/dags" for line in open("/proc/self/mountinfo")))'; then
  fail "DAGs are mounted into the scheduler; expected the image-baked DAGs."
fi
"${compose[@]}" exec -T airflow-scheduler airflow dags unpause datacraft_engine_jobs
"${compose[@]}" exec -T airflow-scheduler airflow dags trigger --run-id cloud-smoke datacraft_engine_jobs
success=false
for ((attempt=0; attempt<60; attempt++)); do
  state=$("${compose[@]}" exec -T airflow-scheduler airflow dags state datacraft_engine_jobs cloud-smoke)
  if grep -qx success <<< "$state"; then
    success=true
    break
  fi
  if grep -qx failed <<< "$state"; then
    fail "Scheduled engine DAG failed."
  fi
  sleep 5
done
[[ "$success" == true ]] || fail "Scheduled engine DAG timed out."

# Prove that what the documented backup script writes is restorable, into a separate database.
backup_dir=$(mktemp -d)
# The regular check has to see that a backup is missing, and nothing else once there is one. How full
# the disk of a runner is says nothing about it.
export DATACRAFT_HEALTH_MIN_FREE_PERCENT=1
findings=$(bash deploy/scripts/health-check.sh "$backup_dir" 2>&1) &&
  fail "The health check passed without a backup."
[[ "$(grep -c . <<< "$findings")" == 1 && "$findings" == *"No complete backup"* ]] ||
  fail "The health check should report the missing backup alone, but says: $findings"
bash deploy/scripts/backup.sh "$backup_dir"
bash deploy/scripts/health-check.sh "$backup_dir"
(cd "$backup_dir" && sha256sum --check backup-*.sha256)
# shellcheck disable=SC2016
"${compose[@]}" exec -T postgres sh -c 'createdb -U "$POSTGRES_USER" datacraft_restore_check'
# shellcheck disable=SC2016
"${compose[@]}" exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d datacraft_restore_check --exit-on-error' < "$backup_dir"/metadata-*.dump
# shellcheck disable=SC2016
restored=$("${compose[@]}" exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d datacraft_restore_check -Atc "SELECT count(*) FROM dag_run WHERE dag_id = '\''datacraft_engine_jobs'\'' AND state = '\''success'\''"')
[[ "$restored" == 1 ]] || fail "Restored metadata does not contain the successful run."
# shellcheck disable=SC2016
"${compose[@]}" exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" datacraft_restore_check'
# The clean-up of old history has to work with this Airflow, and must not take what is new.
bash deploy/scripts/clean-history.sh 30
state=$("${compose[@]}" exec -T airflow-scheduler airflow dags state datacraft_engine_jobs cloud-smoke)
grep -qx success <<< "$state" || fail "The clean-up of old history deleted a new run."
notice "Compose stack verified" "Generated secrets, the admin login and the API token work;" \
  "${#dags[@]} DAGs are registered from the image; datacraft_engine_jobs ran through the scheduler," \
  "the Execution API and LocalExecutor; the metadata backup restores into a separate database;" \
  "the health check misses only the backup before it and nothing after it;" \
  "the clean-up of old history keeps the new run."

# Keep the optional aggregate database separate from Airflow metadata, even on this disposable server.
# shellcheck disable=SC2016
"${compose[@]}" exec -T postgres sh -c 'createdb -U "$POSTGRES_USER" -T template0 -E UTF8 datacraft'
snapshot_sql() {
  # shellcheck disable=SC2016
  "${compose[@]}" exec -T postgres sh -c 'psql -X -w -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d datacraft "$@"' sh "$@"
}
for script in migrate.sql V001__engine_snapshots.sql V002__core_and_meta.sql schema_v2.sql check.sql rollback.sql record.sql; do
  "${compose[@]}" cp "deploy/postgres/$script" "postgres:/tmp/$script"
done
snapshot_sql -f /tmp/migrate.sql
snapshot_sql -f /tmp/rollback.sql
snapshot_sql -c "INSERT INTO datacraft.engine_snapshots VALUES ('upgrade', now(), now(), 1, 1, 0, 1, 1, 0, 0)"
snapshot_sql -f /tmp/migrate.sql
snapshot_sql -f /tmp/migrate.sql
[[ "$(snapshot_sql -f /tmp/check.sql)" == 'datacraft|UTF8|2|1' ]] || fail "Expected one migrated snapshot."
snapshot_sql -f /tmp/rollback.sql
[[ "$(snapshot_sql -c "SELECT succeeded FROM datacraft.engine_snapshots WHERE source_id = 'upgrade'")" == 1 ]] ||
  fail "Snapshot lost during downgrade."
snapshot_sql -f /tmp/migrate.sql
snapshot_sql -c "DELETE FROM core.engine_snapshot WHERE source_id = 'upgrade' AND succeeded = 1"
snapshot_sql < tests/smoke/postgres_contract.sql
[[ "$(snapshot_sql -c 'SELECT count(*) FROM core.engine_snapshot')" == 0 ]] || fail "Snapshot rollback failed."

# The desktop triggers additional runs. Keep the single-run restore assertion above independent.
# Read only the three generated values as data. Never source .env or put credentials on argv.
(
  unset DATACRAFT_E2E_DATA_DIR DATACRAFT_E2E_ENGINE_TOKEN DATACRAFT_E2E_AIRFLOW_USER DATACRAFT_E2E_AIRFLOW_PASSWORD
  # Stage the exact JUnit inputs through the existing writer. The engine stays read-only
  # and the isolated stack's named volume is removed by cleanup, even if the suite fails.
  export DATACRAFT_E2E_VOLUME_DIR=/opt/datacraft/data/desktop-e2e
  for csv in profile.csv quality.csv; do
    "${compose[@]}" exec -T airflow-scheduler python -c '
import pathlib, sys
path = pathlib.Path(sys.argv[1])
path.parent.mkdir(exist_ok=True)
with path.open("xb") as output:
    output.write(sys.stdin.buffer.read())
path.chmod(0o644)' "$DATACRAFT_E2E_VOLUME_DIR/$csv" < "tests/jvm/datacraft-desktop/resources/e2e/$csv"
  done
  while IFS='=' read -r key value; do
    case "$key" in
      DATACRAFT_API_TOKEN) export DATACRAFT_E2E_ENGINE_TOKEN="$value" ;;
      AIRFLOW_ADMIN_USERNAME) export DATACRAFT_E2E_AIRFLOW_USER="$value" ;;
      AIRFLOW_ADMIN_PASSWORD) export DATACRAFT_E2E_AIRFLOW_PASSWORD="$value" ;;
    esac
  done < "$env_file"
  : "${DATACRAFT_E2E_ENGINE_TOKEN:?}" "${DATACRAFT_E2E_AIRFLOW_USER:?}" "${DATACRAFT_E2E_AIRFLOW_PASSWORD:?}"
  export DATACRAFT_E2E_ENGINE_URL="http://$engine_address"
  export DATACRAFT_E2E_AIRFLOW_URL="http://$airflow_address"
  bash deploy/scripts/retry-central-429.sh dbus-run-session -- xvfb-run --auto-servernum ./mvnw -B -ntp -Dstyle.color=never -f desktop/pom.xml -Pe2e clean test
)
python3 -B cicd/build/check_test_counts.py --project desktop-compose

# Only the HTTP engine records the desktop's echo. The scheduled DAG uses its own CLI process.
# psql reads the script from a file and the JSON record from stdin.
python3 -B cicd/images/check_access.py --snapshot --env-file "$env_file" --api "http://$engine_address" \
  | snapshot_sql -v source=compose -f /tmp/record.sql
[[ "$(snapshot_sql -c 'SELECT count(*) FROM core.engine_snapshot WHERE succeeded > 0')" == 1 ]] ||
  fail "Expected the completed engine run in the snapshot."
notice "PostgreSQL snapshot verified" "Schema replay, rollback and authenticated aggregate import passed."
