#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench accuracy [extra --key=value overrides]
# IoT anomaly-detection precision/recall/F1 on the labelled synthetic stream -> results/application_accuracy.csv
# Example: scripts/run_accuracy.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench accuracy "$@"
