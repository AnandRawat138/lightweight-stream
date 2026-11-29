#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench scaling [extra --key=value overrides]
# F. fixed vs adaptive worker pool under varying load -> results/worker_scaling.csv, timeseries_worker_scaling.csv
# Example: scripts/run_worker_scaling.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench scaling "$@"
