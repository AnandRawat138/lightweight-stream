#!/usr/bin/env bash
# Downloads the public labelled datasets used for validation into datasets/ (git-ignored).
#
#   SKAB - Skoltech Anomaly Benchmark (industrial IoT testbed: vibration, pressure,
#          temperature, current, voltage, flow; point-wise labels). GPL-3.0.
#          https://github.com/waico/SKAB  (pinned commit below)
#   NAB  - Numenta Anomaly Benchmark, temperature-sensor series with labelled anomaly
#          windows. AGPL-3.0.  https://github.com/numenta/NAB  (pinned commit below)
#
# The datasets are NOT redistributed with this repository; respect their licences.
# Usage: scripts/download_datasets.sh
set -euo pipefail
cd "$(dirname "$0")/.."

SKAB_COMMIT=b2c0d46c2971dcbfe71e26087b6d231998bb91c2
NAB_COMMIT=ea702d75cc2258d9d7dd35ca8e5e2539d71f3140
SKAB_RAW="https://raw.githubusercontent.com/waico/SKAB/${SKAB_COMMIT}/data"
NAB_RAW="https://raw.githubusercontent.com/numenta/NAB/${NAB_COMMIT}"

fetch() { # url target
  if [ -s "$2" ]; then echo "  exists  $2"; return; fi
  mkdir -p "$(dirname "$2")"
  curl -fsSL --retry 3 "$1" -o "$2.part" && mv "$2.part" "$2"
  echo "  fetched $2"
}

echo "SKAB @ ${SKAB_COMMIT}"
for i in $(seq 0 15); do fetch "${SKAB_RAW}/valve1/${i}.csv" "datasets/skab/data/valve1/${i}.csv"; done
for i in $(seq 0 3);  do fetch "${SKAB_RAW}/valve2/${i}.csv" "datasets/skab/data/valve2/${i}.csv"; done
for i in $(seq 1 14); do fetch "${SKAB_RAW}/other/${i}.csv"  "datasets/skab/data/other/${i}.csv"; done
fetch "${SKAB_RAW}/anomaly-free/anomaly-free.csv" "datasets/skab/data/anomaly-free/anomaly-free.csv"

echo "NAB @ ${NAB_COMMIT}"
fetch "${NAB_RAW}/labels/combined_windows.json" "datasets/nab/labels/combined_windows.json"
for f in machine_temperature_system_failure ambient_temperature_system_failure; do
  fetch "${NAB_RAW}/data/realKnownCause/${f}.csv" "datasets/nab/realKnownCause/${f}.csv"
done
printf 'SKAB_COMMIT=%s\nNAB_COMMIT=%s\n' "$SKAB_COMMIT" "$NAB_COMMIT" > datasets/SOURCES.txt
echo "Done. Datasets in datasets/ (see datasets/SOURCES.txt)."
