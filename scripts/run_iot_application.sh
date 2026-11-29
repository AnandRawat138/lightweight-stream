#!/usr/bin/env bash
# Executes: java -jar target/lwspe.jar iot-demo [--key=value ...]
# Runs the real-time IoT edge anomaly-detection application locally (Ctrl+C stops gracefully).
# Writes results/iot_alerts.csv, results/iot_demo_summary.csv, results/iot_window_stats.csv.
# Example: scripts/run_iot_application.sh --workload.rate=50000 --workload.durationSec=30
source "$(dirname "$0")/common.sh"
build_if_needed
"$JAVA" -jar "$JAR" iot-demo "$@"
