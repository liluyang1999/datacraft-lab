#!/usr/bin/env bash
# Deletes what a running deployment, Compose or Swarm, piles up and never removes itself: records of
# the Airflow metadata database and task log files older than DAYS. Airflow keeps the last scheduled
# run of a DAG whatever its age, not one started by hand. Connections, variables and the data volume
# are not touched. What is deleted is gone, so run it after a backup (backup.sh) and on the host that
# holds the volumes.
#
# usage: clean-history.sh DAYS
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

# Without a default: how long a history has to last is a decision, not a guess.
[[ $# == 1 && "$1" =~ ^[1-9][0-9]{0,3}$ ]] || die "usage: clean-history.sh DAYS (a whole number, 1 to 9999)"
days="$1"
require_docker
before="$(date -u -d "${days} days ago" +%Y-%m-%dT%H:%M:%S+00:00)"
scheduler="$(service_container airflow-scheduler)"

log "Deleting runs, task records and logs from before ${before}..."
# Without --skip-archive every run would leave a copy of the deleted rows in new tables.
docker exec "${scheduler}" airflow db clean --clean-before-timestamp "${before}" --skip-archive --yes \
  --error-on-cleanup-failure
docker exec "${scheduler}" find /opt/airflow/logs -type f -mtime "+${days}" -delete
# A directory emptied just now is as new as its last change, so it goes the next time around; one
# that a starting task has made for its log is never old enough.
docker exec "${scheduler}" find /opt/airflow/logs -mindepth 1 -type d -empty -mtime "+${days}" -delete
log "History from before ${before} is deleted."
