#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench latency [extra --key=value overrides]
# B. latency (avg/P50/P95/P99) at 10..90 % of calibrated capacity -> results/latency.csv
# Example: scripts/run_latency.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench latency "$@"
