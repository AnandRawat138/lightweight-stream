# Comparison with Apache Flink and Spark Structured Streaming

**No comparison number in this repository is invented.** Comparison results exist only
as CSV files produced by actually running the adapters below on the same machine
(`results/comparison_*.csv`). If an adapter cannot run in a given environment, its CSV is
simply absent and the reason is reported.

## Systems and versions

| System | Version | Mode | Adapter |
|---|---|---|---|
| LWSPE | 0.1.0-research-prototype | single process, preset `B_multithread` (no adaptive mechanisms) | `java -jar target/lwspe.jar bench comparison` |
| Apache Flink | 1.20.0 | local MiniCluster (`createLocalEnvironment(p)`), one JVM, object reuse on, checkpointing off | `flink-benchmark/` |
| Spark Structured Streaming | 3.5.3 (Scala 2.12) | `local[p]`, micro-batch, default trigger | `spark-benchmark/` |

Kafka Streams (used in the original manuscript draft) is **not** implemented here; it
would require a Kafka broker. Adding an adapter is possible along the same lines.

## Workload grid (identical for all systems)

parallelism ∈ {1, 4} × operator cost ∈ {0, 20000 iterations} × offered rate ∈ {unthrottled,
20 000 events/s}; 3 s warm-up, 10 s measurement, 3 repetitions; 1000 devices × 4 sensors.

## Pipeline equivalence

All three run the same Java code for the per-event work, taken from the LWSPE jar:
the seeded `IoTEventGenerator`, `IoTPipeline.isValid` (validation),
`IoTPipeline.toReading` (unit normalisation + `SyntheticWork` cost) and the HYBRID detector
(static thresholds + rolling z-score per series).

| Aspect | LWSPE | Flink | Spark |
|---|---|---|---|
| Source | open-loop driver, scheduled timestamps | `DataGeneratorSource` + `RateLimiterStrategy` | built-in `rate` source |
| Per-series state | shared detector, per-key locks | `keyBy(series)` → per-subtask detector | per-partition detector in JVM-static map (local mode only) |
| Window statistics | sliding 1 s / 0.5 s side output, event time | `SlidingEventTimeWindows(1 s, 0.5 s)` on a second `keyBy` branch | **not reproduced** (would change the execution model) |
| Data exchange | fused chain, no serialisation | network shuffle for each `keyBy` (serialisation even in local mode) | micro-batches |
| Latency measured | scheduled creation → end of chain (ns) | generator creation → sink (ns) | rate-source timestamp (ms resolution) → sink |

## Threats to validity (state them in the paper)

1. **Different latency definitions** (table above). LWSPE's scheduled-time definition is
   the strictest (it includes source-side blocking). Compare latencies primarily at the
   fixed sub-saturation rate, where the definitions coincide closely; at unthrottled rates
   compare throughput only.
2. **Flink's `keyBy` shuffles** are required for keyed state but add serialisation that
   LWSPE's fused chain avoids; this is a genuine architectural difference, not a tuning
   artefact, yet a Flink expert might restructure the job (e.g. a single `keyBy`).
3. **Spark micro-batching** imposes batch-interval latency by design; the window branch is
   missing, so Spark does slightly less work.
4. **Single machine, single JVM** for all systems; frameworks are designed for clusters,
   and their fault-tolerance features (checkpointing) are disabled here.
5. **Default framework configurations** apart from parallelism/slots/object reuse; no
   framework-specific tuning was performed.
6. **Memory**: reported as sampled used heap of the whole process; Flink/Spark start
   additional services in the same JVM.

## Running

```bash
scripts/run_comparison.sh             # builds, installs lwspe, runs all three systems
# env overrides: PAR="1 4" COSTS="0 20000" RATES="0 20000" REPS=3 WARMUP=3 DURATION=10
```

Flink and Spark on Java 17 need `--add-opens` JVM flags (set by the script). Spark on
Windows additionally needs `HADOOP_HOME` with `winutils.exe`; without it the Spark run may
fail, which the script reports instead of hiding (`SKIP_SPARK=1` skips it).

## Status in the reference environment (Windows 11, no WSL distribution)

* **Flink: executed.** Results in `results/comparison_flink.csv`, both with Flink's default
  network buffer timeout (100 ms) and with `bufferTimeout=0` (Flink's low-latency setting),
  so that Flink is not penalised by a throughput-oriented default.
* **Spark: built but NOT executed.** Spark 3.5 aborted at start-up with
  `HADOOP_HOME and hadoop.home.dir are unset` (Windows requires Hadoop's `winutils.exe`,
  which is not distributed by Apache and was deliberately not downloaded). Run
  `scripts/run_comparison.sh` on Linux/macOS/WSL to obtain Spark numbers. **No Spark
  numbers are reported anywhere in this repository.**
