#!/usr/bin/env bash
# Backs up what a running deployment, Compose or Swarm, cannot rebuild: the Airflow metadata
# database and the files of the data volume. Run it on the host that holds the volumes. Every file
# is read back before it gets its final name, so a file with a final name is a complete backup;
# whatever a failed run leaves behind is removed, by the next run if this one was killed.
#
# usage: backup.sh [DIRECTORY]   (default: backups/ in the repository, which Git ignores)
# Env: DATACRAFT_BACKUP_KEEP_DAYS (after a successful backup, delete the ones in DIRECTORY that are
# older; not set: keep everything), DATACRAFT_BACKUP_RESERVE_MB (what has to stay free on the disk of
# DIRECTORY once the backup is written, default 2048; otherwise it is not begun).
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

keep="${DATACRAFT_BACKUP_KEEP_DAYS:-}"
[[ -z "${keep}" || "${keep}" =~ ^[1-9][0-9]*$ ]] || die "DATACRAFT_BACKUP_KEEP_DAYS must be a whole number of days."
reserve="${DATACRAFT_BACKUP_RESERVE_MB:-2048}"
[[ "${reserve}" =~ ^(0|[1-9][0-9]{0,8})$ ]] || die "DATACRAFT_BACKUP_RESERVE_MB must be a whole number of megabytes."
(($# <= 1)) || die "usage: backup.sh [DIRECTORY]"
require_docker

postgres="$(service_container postgres)"
# Compose puts its project's name before the volumes, Swarm the stack's.
project="$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' "${postgres}")"
# Mounting a name that does not exist would create an empty volume and back that up.
volume="${project:-datacraft}_datacraft-data"
docker volume inspect "${volume}" >/dev/null 2>&1 || die "No data volume ${volume} on this host."
# The tools for the volume come from this image: it is there, PostgreSQL runs on it.
image="$(docker inspect --format '{{.Image}}' "${postgres}")"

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
# SIGKILL and a power cut run no trap. A day is longer than a backup that is still being written.
find . -maxdepth 1 -type d -name '.partial-??????' -mtime +0 -exec rm -rf -- {} +

# A full disk stops more than the backup: PostgreSQL, usually on the same one, stops once it cannot
# write its log, and as only a successful backup deletes old ones, no later run would make room. Both
# sizes are the ones before compression, so what is refused here might just have fitted.
# shellcheck disable=SC2016
database_kb="$(docker exec "${postgres}" sh -c \
  'psql -X -A -t -w -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT pg_database_size(current_database()) / 1024"')"
data_kb="$(docker run --rm --network none --volume "${volume}:/data:ro" --entrypoint du "${image}" -sk /data | cut -f 1)"
free_kb="$(df -k --output=avail -- . | tail -n 1)"
((free_kb - database_kb - data_kb >= reserve * 1024)) ||
  die "Not enough space in ${PWD}: $((free_kb / 1024)) MB free, up to $(((database_kb + data_kb) / 1024)) MB for this backup and ${reserve} MB to stay free (DATACRAFT_BACKUP_RESERVE_MB). Move older backups to another machine."

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
metadata="metadata-${stamp}.dump" data="data-${stamp}.tar.gz" sums="backup-${stamp}.sha256"
partial="$(mktemp -d "${PWD}/.partial-XXXXXX")"
trap 'rm -rf -- "${partial}"' EXIT

# shellcheck disable=SC2016
docker exec "${postgres}" sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' >"${partial}/${metadata}"
# Reads every table of the archive, not only its table of contents.
docker exec --interactive "${postgres}" pg_restore --file=/dev/null <"${partial}/${metadata}" ||
  die "The database dump cannot be read back; nothing was kept."
# tar fails when a file changes while it is read.
docker run --rm --network none --volume "${volume}:/data:ro" --entrypoint tar "${image}" --numeric-owner -C /data -czf - . >"${partial}/${data}" ||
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
