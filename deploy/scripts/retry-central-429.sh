#!/usr/bin/env bash
# Retry a Maven Central throttling response during dependency resolution, not a failed test.
# Shared by the operator's Docker build and CI. Maven must be the final command (possibly under Xvfb).
set -euo pipefail

output=$(mktemp)
trap 'rm -f -- "$output"' EXIT
if "$@" 2>&1 | tee "$output"; then
  exit 0
else
  statuses=("${PIPESTATUS[@]}")
fi
status=${statuses[0]}
if [ "$status" -eq 0 ]; then
  exit "${statuses[1]}"
fi
if [ "${statuses[1]}" -ne 0 ] || grep -Eiq '^\[ERROR\].*(Tests run:|Tests failed|test failures|Checksum validation failed|SHA-256)' "$output"; then
  exit "$status"
fi
# The observed response is from the pinned official repository, not an arbitrary HTTP 429
# printed by a test or service. Keep the original failure if nothing matches.
if ! grep -Eq '^\[ERROR\].*Could not transfer artifact.*from/to central \(https://repo\.maven\.apache\.org/maven2\):.*HTTP Status: 429([[:space:]]|$)' "$output"; then
  exit "$status"
fi
echo "Maven Central throttled dependency resolution (HTTP 429); retrying Maven once after 15 seconds."
sleep 15
# Bypass the negative cache for the missing artifact, without removing the cache or changing pins.
"$@" -U
