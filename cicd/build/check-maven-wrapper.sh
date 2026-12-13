#!/usr/bin/env bash
# Both Wrapper probes require fresh downloads. Never change a user's wrapper cache.
set -euo pipefail
# shellcheck source=cicd/lib.sh
. "$(dirname "$0")/../lib.sh"
cd "$REPO_ROOT"

python=$(python_command) || fail "Python is required"
command -v unzip >/dev/null || fail "unzip is required for the pinned ZIP"
exec "$python" -B cicd/build/probe_wrapper.py
