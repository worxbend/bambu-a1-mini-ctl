#!/usr/bin/env bash
# Draws the pictures of the TUI anew, beside a simulated printer: docs/assets/*.svg and *.txt.
# Usage: scripts/capture-snapshots.sh [<directory>]
set -euo pipefail
cd "$(dirname "$0")/.."

target="$(realpath -m "${1:-docs/assets}")"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

./mill --ticker false tui.test.runMain io.worxbend.bambu.tui.SnapshotMain "${work}/assets"
mkdir -p "${target}"
# whatever is no longer drawn must go
rm -f "${target}"/*.svg "${target}"/*.txt
cp "${work}"/assets/* "${target}/"
echo "$(find "${target}" -name '*.svg' | wc -l) snapshots in ${target}"
