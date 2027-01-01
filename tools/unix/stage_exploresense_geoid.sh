#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Explicit build-host acquisition, not invoked by Gradle or application.
set -euo pipefail
[[ $# == 1 ]] || { echo "Usage: stage_exploresense_geoid.sh fresh-assets-dir" >&2; exit 2; }
dest="$1"
[[ ! -e "$dest" ]] || { echo "Output already exists" >&2; exit 1; }
here="$(cd "$(dirname "$0")" && pwd)"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
archive="$scratch/egm2008-5.zip"
expected=408f05e0c04a9f2e17b9ea2d27123f936e9dea60128bb3411a272f8ddbe318dd
for url in \
  'https://downloads.sourceforge.net/project/geographiclib/geoids-distrib/egm2008-5.zip' \
  'https://sourceforge.net/projects/geographiclib/files/geoids-distrib/egm2008-5.zip/download'; do
  rm -f "$archive"
  if curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
      --max-redirs 5 --connect-timeout 15 --max-time 120 --max-filesize 33554432 \
      "$url" -o "$archive" && echo "$expected  $archive" | sha256sum --check; then
    python3 "$here/prepare_exploresense_geoid.py" "$archive" "$dest/geoid"
    exit 0
  fi
done
echo "Pinned geoid archive unavailable or digest mismatch" >&2
exit 1
