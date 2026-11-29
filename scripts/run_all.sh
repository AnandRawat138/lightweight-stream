#!/usr/bin/env bash
# Executes every benchmark (java -jar target/lwspe.jar bench all) and then plots the figures.
# Full defaults (3 repetitions, 10 s measurement) take roughly 1.5-2 hours.
source "$(dirname "$0")/common.sh"
run_bench all "$@"
python3 scripts/plot_results.py --results results --figures figures || python scripts/plot_results.py --results results --figures figures
