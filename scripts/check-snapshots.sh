#!/usr/bin/env bash
# Fails when docs/assets shows something else than the TUI does now.
set -euo pipefail
cd "$(dirname "$0")/.."

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

scripts/capture-snapshots.sh "${work}/now" >"${work}/log" 2>&1 || { cat "${work}/log" >&2; exit 1; }
if ! diff -r docs/assets "${work}/now" >"${work}/diff"; then
  # an SVG has long lines; the text beside it tells what is different
  grep -v '<' "${work}/diff" | head -n 100 >&2 || true
  diff -rq docs/assets "${work}/now" >&2 || true
  echo "docs/assets is out of date: run scripts/capture-snapshots.sh, look at the pictures and commit them" >&2
  exit 1
fi
echo "snapshots ok ($(find docs/assets -name '*.svg' | wc -l) pictures)"
