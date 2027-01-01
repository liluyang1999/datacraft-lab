#!/usr/bin/env bash
# Backs up what a running deployment, Compose or Swarm, cannot rebuild: the Airflow metadata
# database and the files of the data volume. Run it on the host that holds the volumes. Every file
# is read back before it gets its final name, so a file with a final name is a complete backup;
# whatever a failed run leaves behind is removed.
#
# usage: backup.sh [DIRECTORY]   (default: backups/ in the repository, which Git ignores)
# Env: DATACRAFT_BACKUP_KEEP_DAYS (after a successful backup, delete the ones in DIRECTORY that are
# older; not set: keep everything).
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

keep="${DATACRAFT_BACKUP_KEEP_DAYS:-}"
[[ -z "${keep}" || "${keep}" =~ ^[1-9][0-9]*$ ]] || die "DATACRAFT_BACKUP_KEEP_DAYS must be a whole number of days."
(($# <= 1)) || die "usage: backup.sh [DIRECTORY]"
require_docker

postgres="$(service_container postgres)"
# Compose puts its project's name before the volumes, Swarm the stack's.
project="$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' "${postgres}")"
# Mounting a name that does not exist would create an empty volume and back that up.
volume="${project:-datacraft}_datacraft-data"
docker volume inspect "${volume}" >/dev/null 2>&1 || die "No data volume ${volume} on this host."

# The single quotes leave the variables to the shell inside the container.
# shellcheck disable=SC2016
active="$(docker exec "${postgres}" sh -c \
  'psql -X -A -t -w -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT count(*) FROM dag_run WHERE state = '\''running'\''"')"
[[ "${active}" == 0 ]] ||
  warn "DAG runs in progress: ${active}. Database and files may be from different moments; pause the DAGs for one common moment."

umask 077
directory="${1:-${REPO_ROOT}/backups}"
mkdir -p -- "${directory}"
cd -- "${directory}"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
metadata="metadata-${stamp}.dump" data="data-${stamp}.tar.gz" sums="backup-${stamp}.sha256"
partial="$(mktemp -d "${PWD}/.partial-XXXXXX")"
trap 'rm -rf -- "${partial}"' EXIT

# shellcheck disable=SC2016
docker exec "${postgres}" sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' >"${partial}/${metadata}"
# Reads every table of the archive, not only its table of contents.
docker exec --interactive "${postgres}" pg_restore --file=/dev/null <"${partial}/${metadata}" ||
  die "The database dump cannot be read back; nothing was kept."
# tar fails when a file changes while it is read. The image is there: PostgreSQL runs on it.
docker run --rm --network none --volume "${volume}:/data:ro" --entrypoint tar \
  "$(docker inspect --format '{{.Image}}' "${postgres}")" --numeric-owner -C /data -czf - . >"${partial}/${data}" ||
  die "The data volume was not read completely; nothing was kept. Pause the DAGs that write to it and try again."
gzip -t -- "${partial}/${data}" || die "The archive of the data volume cannot be read back; nothing was kept."
(cd -- "${partial}" && sha256sum -- "${metadata}" "${data}" >"${sums}")
mv -- "${partial}"/* .

if [[ -n "${keep}" ]]; then
  find . -maxdepth 1 -type f \( -name 'metadata-*Z.dump' -o -name 'data-*Z.tar.gz' -o -name 'backup-*Z.sha256' \) \
    -mtime "+${keep}" -delete
fi
log "Backup complete: ${PWD}/${metadata} and ${data}, checksums in ${sums}."
log "Copy them to another machine, and keep .env apart from them: its Fernet key decrypts the stored connections."
