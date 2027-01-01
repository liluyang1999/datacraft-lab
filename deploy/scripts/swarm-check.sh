#!/usr/bin/env bash
# Waits on a swarm manager until every long-running service of the SWARM stack runs, and keeps
# running, the tasks of its current specification. `docker stack deploy` returns as soon as the
# manager has stored the services, so a service that cannot start is not visible there; this script
# fails, names it and says why. A service with a health check counts once it is healthy.
#
# Env: DATACRAFT_SETTLE_TIMEOUT (seconds, default 900; a worker that is still finishing a task holds
# its replacement for up to DATACRAFT_TASK_TIMEOUT_MINUTES), DATACRAFT_SETTLE_HOLD_SECONDS (how long
# the same tasks have to run, default 60), DATACRAFT_SETTLE_POLL_SECONDS (default 5).
set -euo pipefail
# shellcheck source=lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

require_docker
require_cmd python3 || die "Python 3 is required to compare the services with their tasks."
exec python3 -B "${DEPLOY_SCRIPTS_DIR}/swarm_tasks.py" settle datacraft
