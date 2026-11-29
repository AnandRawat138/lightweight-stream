#!/usr/bin/env bash
# Quick end-to-end validation (~25-35 min): build + all tests, short IoT demo, and a reduced
# version of every benchmark (1 repetition, 2 s warm-up, 6 s measurement), then plots.
# Results go to results/ ; figures to figures/.
source "$(dirname "$0")/common.sh"
"$MVN" -B -q verify
"$JAVA" -jar "$JAR" iot-demo --workload.durationSec=10 --workload.devices=200
Q="--bench.repetitions=1 --bench.warmupSec=2 --bench.durationSec=6"
for b in throughput scalability latency stress backpressure scaling priority ablation; do
  "$JAVA" -jar "$JAR" bench "$b" $Q "$@"
done
"$JAVA" -jar "$JAR" bench accuracy --bench.repetitions=1 --bench.accuracy.durationSec=20 "$@"
if [ -d datasets/skab ] || [ -d datasets/nab ]; then "$JAVA" -jar "$JAR" bench dataset "$@"; fi
python3 scripts/plot_results.py --results results --figures figures || python scripts/plot_results.py --results results --figures figures
