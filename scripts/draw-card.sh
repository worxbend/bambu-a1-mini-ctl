#!/usr/bin/env bash
# Draws the picture that link previews show, site/card.png, from site/card.html. Needs Firefox. Run it when the dashboard
# looks different; look at the result.
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT
mkdir "${work}/profile"
firefox --headless --no-remote --profile "${work}/profile" --window-size=1200,630 \
  --screenshot "${work}/card.png" "file://${PWD}/site/card.html"
mv "${work}/card.png" site/card.png
echo "site/card.png ($(stat -c %s site/card.png) bytes)"
