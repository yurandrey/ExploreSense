#!/usr/bin/env bash
# Check Android version ordering across a UTC day boundary and count widths.
set -euo pipefail
version_script="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/version.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
git init -q
git config user.name "Version test"
git config user.email "version-test@example.invalid"
commit() {
  GIT_AUTHOR_DATE="$1" GIT_COMMITTER_DATE="$1" git commit -q --allow-empty -m "fixture"
}
for (( i=1; i<=119; ++i )); do
  commit "2026-12-25T12:00:00Z"
done
old="$(bash "$version_script" android_code)"
[[ "$old" == 261225119 ]]
commit "2026-12-26T00:00:00Z"
new="$(bash "$version_script" android_code)"
[[ "$new" == 261226001 && "$new" -gt "$old" ]]
for (( i=2; i<=100; ++i )); do
  commit "2026-12-26T00:00:00Z"
done
hundred="$(bash "$version_script" android_code)"
[[ "$hundred" == 261226100 && "$hundred" -gt "$new" ]]
commit "2026-12-27T00:00:00Z"
next="$(bash "$version_script" android_code)"
[[ "$next" == 261227001 && "$next" -gt "$hundred" ]]
printf 'Android version ordering OK: %s < %s < %s < %s\n' "$old" "$new" "$hundred" "$next"
