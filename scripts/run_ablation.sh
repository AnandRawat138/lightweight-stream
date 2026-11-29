#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench ablation [extra --key=value overrides]
# Ablation A..G on a common burst workload -> results/ablation.csv
# Example: scripts/run_ablation.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench ablation "$@"
