#!/usr/bin/env bash
# Comparison with Apache Flink 1.20 and Spark Structured Streaming 3.5 on the SAME machine,
# workload grid and pipeline logic (see comparison/README.md for methodology and caveats).
#
# Executes:
#   1. mvn install (root)                               -> installs the lwspe jar locally
#   2. java -jar target/lwspe.jar bench comparison      -> results/comparison_lwspe.csv
#   3. mvn package in comparison/flink-benchmark; runs the grid -> results/comparison_flink.csv
#   4. mvn package in comparison/spark-benchmark; runs the grid -> results/comparison_spark.csv
#      (Spark on Windows needs HADOOP_HOME/winutils; failures are reported, never hidden)
# Grid: parallelism {1,4} x cost {0,20000} x rate {unthrottled, 20000 ev/s} (override via env).
source "$(dirname "$0")/common.sh"
PAR="${PAR:-1 4}"; COSTS="${COSTS:-0 20000}"; RATES="${RATES:-0 20000}"
WARMUP="${WARMUP:-3}"; DURATION="${DURATION:-10}"
OPENS="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED \
--add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED \
--add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED \
--add-opens=java.base/java.io=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED \
--add-opens=java.base/sun.util.calendar=ALL-UNNAMED --add-opens=java.base/java.text=ALL-UNNAMED \
--add-opens=java.base/java.time=ALL-UNNAMED --add-opens=java.base/sun.security.action=ALL-UNNAMED"
SEP=":"; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";";; esac

"$MVN" -q -B install -DskipTests
"$JAVA" -jar "$JAR" bench comparison --bench.repetitions="${REPS:-3}" --bench.warmupSec="$WARMUP" --bench.durationSec="$DURATION" \
  --bench.comparison.parallelism="$(echo $PAR | tr ' ' ,)" --bench.comparison.costs="$(echo $COSTS | tr ' ' ,)" \
  --bench.comparison.rates="$(echo $RATES | tr ' ' ,)"

run_adapter() { # dir mainclass outfile
  local dir="$1" main="$2" out="$3"
  if ! "$MVN" -q -B -f "$dir/pom.xml" package; then echo "!! build of $dir failed"; return 1; fi
  local cp="$dir/target/classes${SEP}$dir/target/lib/*"
  for rep in $(seq 1 "${REPS:-3}"); do
    for c in $COSTS; do for p in $PAR; do for r in $RATES; do
      echo ">> $main parallelism=$p cost=$c rate=$r rep=$rep"
      for bt in $BUFFER; do
        "$JAVA" -Xmx2g $OPENS -cp "$cp" "$main" parallelism=$p cost=$c rate=$r warmupSec="$WARMUP" \
          durationSec="$DURATION" out="$out" bufferTimeoutMs=$bt label="p${p}_cost${c}_rate${r}_bt${bt}" \
          || echo "!! run failed (exit $?)"
      done
    done; done; done
  done
}
# Flink: default buffer timeout (-1 -> 100 ms) and the low-latency setting 0 (flush every record)
BUFFER="${FLINK_BUFFER_TIMEOUTS:--1 0}" run_adapter comparison/flink-benchmark lwspe.comparison.flink.FlinkIoTBenchmark results/comparison_flink.csv
# Spark on Windows requires HADOOP_HOME/winutils.exe; set SKIP_SPARK=1 to skip it
[ -n "${SKIP_SPARK:-}" ] || BUFFER="-1" run_adapter comparison/spark-benchmark lwspe.comparison.spark.SparkIoTBenchmark results/comparison_spark.csv || true
