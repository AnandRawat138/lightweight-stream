#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench backpressure [extra --key=value overrides]
# E. backpressure disabled / fixed / adaptive under transient overload -> results/backpressure.csv, timeseries_backpressure.csv
# Example: scripts/run_backpressure.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench backpressure "$@"
