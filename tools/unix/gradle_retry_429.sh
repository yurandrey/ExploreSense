#!/usr/bin/env bash
# Run from android/. Retry only dependency-server HTTP 429 errors.
set -euo pipefail
log=$(mktemp)
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3 4; do
  set +e
  ./gradlew "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  set -e
  if [[ "$status" -eq 0 ]]; then
    exit 0
  fi
  if [[ "$attempt" -eq 4 ]] || ! grep -Eq 'Received status code 429 from server|HTTP (Error )?429|429 Too Many Requests' "$log"; then
    exit "$status"
  fi
  delay=$((30 * (2 ** (attempt - 1))))
  echo "::warning::Dependency download was rate limited; retrying Gradle in ${delay}s (attempt $((attempt+1))/4)"
  sleep "$delay"
done
