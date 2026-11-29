#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench dataset [extra --key=value overrides]
# Validation on public labelled datasets SKAB and NAB (run download_datasets.sh first) -> results/dataset_accuracy*.csv
# Example: scripts/run_dataset_validation.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench dataset "$@"
