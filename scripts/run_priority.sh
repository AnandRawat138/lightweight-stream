#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench priority [extra --key=value overrides]
# G. per-priority latency, normal and overloaded -> results/priority_latency.csv
# Example: scripts/run_priority.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench priority "$@"
