#!/usr/bin/env bash
# Regenerates the JPEG frames of the simulated camera. They are drawn by the simulator itself and encoded by ImageMagick,
# because neither the simulator nor its tests may use javax.imageio.
set -euo pipefail
cd "$(dirname "$0")/.."

out=sim/resources/io/worxbend/bambu/sim/camera
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

./mill sim.test.runMain io.worxbend.bambu.sim.SimCameraFrames "${work}"
mkdir -p "${out}"
for frame in "${work}"/frame-*.png; do
  magick "${frame}" -strip -sampling-factor 4:2:0 -quality 80 "${out}/$(basename "${frame}" .png).jpg"
done
ls -l "${out}"
