#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench stress [extra --key=value overrides]
# D. stress test 10k..200k events/s until saturation -> results/stress_test.csv
# Example: scripts/run_stress.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench stress "$@"
