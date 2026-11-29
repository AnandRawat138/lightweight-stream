#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench throughput [extra --key=value overrides]
# A. maximum throughput (events/s) of A_base, B_multithread, G_full with and without operator cost -> results/throughput.csv
# Example: scripts/run_throughput.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench throughput "$@"
