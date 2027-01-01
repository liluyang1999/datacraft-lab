#!/usr/bin/env bash
# Says whether a running deployment, Compose or Swarm, needs attention, and why: a service that does
# not run or is not healthy, little free space, no recent backup, a DAG whose latest run failed or a
# DAG file Airflow cannot load. It reads only. For cron, on the host that holds the volumes: the exit
# status is 0 when nothing needs attention and 1 otherwise, with one line for each reason.
#
# usage: health-check.sh [BACKUP_DIRECTORY]   (default: backups/ in the repository, as backup.sh)
# Env: DATACRAFT_HEALTH_MIN_FREE_PERCENT (default 15), DATACRAFT_HEALTH_BACKUP_HOURS (the age the newest
# backup may have, default 26: one a day, with time to run), DATACRAFT_HEALTH_FAILED_HOURS (how long a
# failed run counts unless the DAG succeeds again, default 24), DATACRAFT_HEALTH_ANSWER_SECONDS (how
# long Docker may take to answer one question, default 20).
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

(($# <= 1)) || die "usage: health-check.sh [BACKUP_DIRECTORY]"
backups="${1:-${REPO_ROOT}/backups}"
min_free="${DATACRAFT_HEALTH_MIN_FREE_PERCENT:-15}"
backup_hours="${DATACRAFT_HEALTH_BACKUP_HOURS:-26}"
failed_hours="${DATACRAFT_HEALTH_FAILED_HOURS:-24}"
answer_seconds="${DATACRAFT_HEALTH_ANSWER_SECONDS:-20}"
[[ "${min_free}" =~ ^([1-9][0-9]?|100)$ ]] || die "DATACRAFT_HEALTH_MIN_FREE_PERCENT must be a whole number from 1 to 100."
[[ "${backup_hours}" =~ ^[1-9][0-9]{0,4}$ ]] || die "DATACRAFT_HEALTH_BACKUP_HOURS must be a whole number of hours."
[[ "${failed_hours}" =~ ^[1-9][0-9]{0,4}$ ]] || die "DATACRAFT_HEALTH_FAILED_HOURS must be a whole number of hours."
[[ "${answer_seconds}" =~ ^[1-9][0-9]{0,2}$ ]] || die "DATACRAFT_HEALTH_ANSWER_SECONDS must be a whole number of seconds."
require_docker

# An engine that hangs takes the question and never answers. Without a limit this check would hang
# with it and report nothing, when there is most to report. Every docker call from here on, the ones
# in lib.sh included, goes through this function.
docker() {
  local status=0
  timeout --kill-after=5 "${answer_seconds}" docker "$@" || status=$?
  case "${status}" in 124 | 137) warn "docker $1: no answer within ${answer_seconds} s" ;; esac
  return "${status}"
}
docker_root="$(docker info --format '{{.DockerRootDir}}')" || die "Docker does not answer."

problems=0
problem() {
  warn "$*"
  problems=$((problems + 1))
}

services=(postgres airflow-apiserver airflow-scheduler airflow-dag-processor airflow-triggerer datacraft-api)
# With --all: a stack none of whose containers runs is still a stack.
stack="$(docker ps --all --quiet --filter label=com.docker.stack.namespace=datacraft)"
[[ -z "${stack}" ]] || services+=(redis airflow-worker)
postgres=""
for service in "${services[@]}"; do
  containers="$(service_containers "${service}")"
  [[ -n "${containers}" ]] || problem "${service}: no running container on this host"
  for container in ${containers}; do
    [[ "${service}" != postgres ]] || postgres="${container}"
    state="$(docker inspect --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}-{{end}}' "${container}")" ||
      state="gone -" # it stopped between the two questions
    case "${state}" in
      "running healthy" | "running -") ;;
      *) problem "${service}: ${state% -}" ;;
    esac
  done
done

# The volumes and the backups are often on one file system: report it once.
declare -A looked_at=()
for path in "${docker_root}" "${backups}"; do
  [[ -d "${path}" ]] || continue # Docker Desktop keeps its directory in a virtual machine
  read -r used mount < <(df --output=pcent,target -- "${path}" | tail -n 1)
  [[ -z "${looked_at[${mount}]:-}" ]] || continue
  looked_at[${mount}]=1
  free=$((100 - ${used%\%}))
  ((free >= min_free)) || problem "${mount}: ${free}% free, less than ${min_free}%"
done

newest=""
if [[ -d "${backups}" ]]; then
  # backup.sh gives a file this name only once the whole backup has been read back.
  newest="$(find "${backups}" -maxdepth 1 -type f -name 'backup-*Z.sha256' -mmin "-$((backup_hours * 60))" -print -quit)"
fi
[[ -n "${newest}" ]] || problem "No complete backup of the last ${backup_hours} hours in ${backups}"

if [[ -n "${postgres}" ]]; then
  # A failure counts until the DAG succeeds again, at most the given hours: one started by hand may
  # never run a second time.
  query="SELECT 'DAG ' || dag_id || ': its latest run failed' FROM (
      SELECT DISTINCT ON (dag_id) dag_id, state, end_date FROM dag_run
      WHERE state IN ('success', 'failed') ORDER BY dag_id, end_date DESC NULLS LAST) AS latest
    WHERE state = 'failed' AND end_date > now() - interval '${failed_hours} hours'
    UNION ALL SELECT 'DAG file ' || filename || ' cannot be loaded' FROM import_error ORDER BY 1"
  # The limit above ends only the client: the server has to give up by itself, on a lock for example.
  # The single quotes leave the variables to the shell inside the container.
  # shellcheck disable=SC2016
  if findings="$(docker exec --env "PGOPTIONS=-c statement_timeout=${answer_seconds}s" "${postgres}" sh -c \
    'exec psql -X -A -t -w -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"' sh "${query}" 2>/dev/null)"; then
    while IFS= read -r finding; do
      [[ -z "${finding}" ]] || problem "${finding}"
    done <<<"${findings}"
  else
    problem "The metadata database cannot be read"
  fi
fi

((problems == 0)) || exit 1
log "Nothing needs attention: ${#services[@]} services, free space, the newest backup and the latest DAG runs."
