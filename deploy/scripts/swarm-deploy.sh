#!/usr/bin/env bash
# Deploys the multi-host stack to Docker Swarm. Images must already be pushed to ${DATACRAFT_REGISTRY}
# with the exact ${DATACRAFT_TAG} (not latest); run `docker login` for a private registry first.
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

require_docker
ensure_env_file
cd "${REPO_ROOT}"

# The shell reads .env below, Compose reads it for the check further down, and Docker's env_file
# parser reads it for the services. Only lines all three read alike may pass: anything else would
# run as a command here, or reach the containers as another value than the one that was checked.
require_cmd python3 || die "Python 3 is required to validate deployment secrets."
python3 -B "${DEPLOY_SCRIPTS_DIR}/deployment_env.py" plain deploy/compose/.env ||
  die "deploy/compose/.env must be plain KEY=value text; nothing was read from it or deployed."

# Export .env so the stack file's ${VARS} interpolate (stack deploy does not read .env).
set -a
# shellcheck disable=SC1091
source deploy/compose/.env
set +a

# localhost:5000 is valid: a registry:2 service published through the routing mesh serves every node.
: "${DATACRAFT_REGISTRY:?Set DATACRAFT_REGISTRY (e.g. registry.example.com:5000) in deploy/compose/.env}"
# A moving tag lets nodes resolve different images and makes rollbacks ambiguous.
: "${DATACRAFT_TAG:?Set DATACRAFT_TAG to the exact version pushed to ${DATACRAFT_REGISTRY} in deploy/compose/.env}"
[[ "${DATACRAFT_TAG}" != latest ]] || die "Set DATACRAFT_TAG to the exact version pushed to ${DATACRAFT_REGISTRY}, not latest."
validate_compose_env
# Redis demands this password, and the stack puts it into the broker URL. The Compose file has no
# Redis, so the check of its configuration above does not cover it.
[[ "${REDIS_PASSWORD:-}" =~ ^[A-Za-z0-9_-]{32,}$ ]] ||
  die "Set REDIS_PASSWORD in deploy/compose/.env to at least 32 URL-safe letters, digits, _ or - (generate one with: openssl rand -hex 32)."
for other in POSTGRES_PASSWORD AIRFLOW_ADMIN_PASSWORD AIRFLOW_API_SECRET_KEY AIRFLOW_JWT_SECRET \
  AIRFLOW_FERNET_KEY DATACRAFT_API_TOKEN; do
  [[ "${REDIS_PASSWORD}" != "${!other:-}" ]] || die "REDIS_PASSWORD must be independent of ${other}."
done

places=$((${AIRFLOW_WORKER_REPLICAS:-1} * ${AIRFLOW_WORKER_CONCURRENCY:-1}))
[[ "${AIRFLOW_PARALLELISM:-1}" == "${places}" ]] ||
  warn "AIRFLOW_PARALLELISM is ${AIRFLOW_PARALLELISM:-1}, but the workers have places for ${places} tasks (AIRFLOW_WORKER_REPLICAS x AIRFLOW_WORKER_CONCURRENCY). With more, a task may wait for a worker until Airflow fails it; with fewer, workers stay idle."

if ! docker node ls >/dev/null 2>&1; then
  die "This host is not a swarm manager. Initialise one with:  docker swarm init --advertise-addr <its private address>"
fi
# The routing mesh knows no address to bind to, and host firewalls (ufw, firewalld) do not filter the
# ports Docker publishes.
warn "The Airflow UI will listen, as plain HTTP, on port ${AIRFLOW_WEB_PORT:-8080} of every node; AIRFLOW_WEB_BIND applies to Compose only. Limit the port in the cloud firewall."

log "Deploying datacraft stack to swarm..."
# Forwards this manager's registry login (docker login) so every node can pull private images.
docker stack deploy --with-registry-auth -c deploy/swarm/docker-stack.yml datacraft

log "The manager has accepted the stack; its services are only starting now. Next, in this order:"
log "  bash deploy/scripts/airflow-init.sh   # DB migration and admin user"
log "  bash deploy/scripts/swarm-check.sh    # every service runs and keeps running"
