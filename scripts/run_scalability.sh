#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar bench scalability [extra --key=value overrides]
# C. thread scalability 1,2,4,8,16 workers -> results/scalability.csv
# Example: scripts/run_scalability.sh --bench.repetitions=1 --bench.durationSec=5
source "$(dirname "$0")/common.sh"
run_bench scalability "$@"
