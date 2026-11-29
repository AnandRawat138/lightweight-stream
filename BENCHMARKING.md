# Benchmarking LWSPE

All numbers produced by this repository come from executing the engine. Nothing is
hard-coded, interpolated or adjusted; plots are generated only from the CSV files.

## Quick reference

```bash
mvn -B package -DskipTests                       # builds target/lwspe.jar
java -jar target/lwspe.jar bench <name> [--key=value ...]
python scripts/plot_results.py                   # figures/ from results/*.csv
```

| Command | What it measures | Output |
|---|---|---|
| `bench throughput` | A. maximum throughput (unthrottled source) of presets A, B, G, with and without operator cost; latency sampled 1/100 | `throughput.csv` |
| `bench latency` | B. latency (mean/P50/P90/P95/P99/P99.9/max) at 10–90 % of calibrated capacity | `latency.csv` |
| `bench scalability` | C. throughput for 1, 2, 4, 8, 16 workers (counts above the logical CPU count are skipped) | `scalability.csv` |
| `bench stress` | D. stepwise offered load 10k…200k events/s until and beyond saturation | `stress_test.csv` |
| `bench backpressure` | E. disabled (tail drop / block) vs fixed vs adaptive (pacing / shedding) under a transient overload | `backpressure.csv`, `timeseries_backpressure.csv` |
| `bench scaling` | F. fixed vs adaptive worker pool under a load step | `worker_scaling.csv`, `timeseries_worker_scaling.csv`, `scaling_events_worker_scaling.csv` |
| `bench priority` | G. per-class latency (CRITICAL…LOW), normal and overloaded, FIFO vs priority vs full engine | `priority_latency.csv` |
| `bench ablation` | ablation A–G on one burst workload | `ablation.csv` |
| `bench accuracy` | IoT detection precision/recall/F1/FPR/FNR and alert latency on the labelled synthetic stream | `application_accuracy.csv` |
| `bench dataset` | detection on public labelled data (SKAB, NAB), 1 vs N workers | `dataset_accuracy.csv`, `dataset_accuracy_files.csv` |
| `bench comparison` | LWSPE side of the Flink/Spark comparison grid | `comparison_lwspe.csv` |
| `bench all` | all of the above except `comparison` | |

Every scenario also appends to `memory.csv` (heap baseline/avg/peak/committed, GC), and
calibration runs to `calibration.csv`. `environment.properties` records hardware, OS, JVM
and the effective configuration.

## Engine configurations (ablation presets)

| Preset | Workers | Queue | Backpressure | Role |
|---|---|---|---|---|
| `A_base` | 1 | FIFO | disabled (blocking queue) | Baseline 1: single-threaded |
| `B_multithread` | N fixed | FIFO | disabled | Baseline 2: fixed multi-threaded |
| `C_fixed_bp` | N fixed | FIFO | fixed watermarks | Baseline 3: + fixed backpressure |
| `D_adaptive_bp` | N fixed | FIFO | adaptive + shedding | + adaptive backpressure |
| `E_adaptive_scaling` | adaptive 1..N | FIFO | disabled | + adaptive worker scaling |
| `F_priority` | N fixed | priority + aging | disabled | + priority scheduling |
| `G_full` | adaptive 1..N | priority + aging | adaptive + shedding | proposed |

C–F each add exactly one mechanism to B. Adaptive scaling uses the same maximum N as the
fixed pool (resource-equivalent at peak). N = `bench.workers` (default 4).

## Workload

* **Pipeline**: the full IoT pipeline (validate → filter → transform → sliding window
  statistics → hybrid detection → priority assignment → alert sink) for every benchmark.
* **Operator cost**: `workload.operatorCostIterations` adds deterministic xorshift work in
  the transform stage to emulate heavier per-event processing (decoding, feature
  extraction). The default `bench.cost=20000` measured ≈ 28 µs/event on the reference
  machine (reported per run as `proc_p50_us`). Cost 0 measures pure engine overhead.
* **Load generator**: open loop, one producer thread per priority class with non-zero share
  (separate device populations ⇒ no head-of-line blocking at the source). Event *k* of a
  phase is scheduled at `start + k/rate`; its creation timestamp is the scheduled time, so
  queueing caused by a blocked producer is included in end-to-end latency (coordinated-
  omission correction). Sub-millisecond waits busy-spin (`workload.spinWait=true`) because
  OS timers are too coarse. Rate 0 = closed-loop "as fast as admitted".
* **Priority mix** (`bench.priorityMix`): CRITICAL 5 %, HIGH 15 %, NORMAL 60 %, LOW 20 %.
* **Calibration**: overload experiments are defined relative to the measured capacity *c*
  of preset B (unthrottled run), recorded as `calibrated_capacity_eps`, so they remain
  meaningful on other hardware.

## Measurement protocol (per scenario)

1. Fresh JVM (`bench.fork=true`, default JVM args `-Xms512m -Xmx2g -XX:+UseG1GC`).
2. Start engine; one explicit GC to record the idle heap baseline (never during measuring).
3. Start the load; after `bench.warmupSec` (default 3 s) reset histograms and gauges and
   snapshot counters.
4. After `bench.durationSec` (default 10 s) snapshot throughput, CPU, memory and controller
   statistics of the interval.
5. Graceful shutdown with drain. **Latency percentiles are taken after draining**, so events
   still queued at the end are included (excluding them would hide the worst latencies).
6. Repeat `bench.repetitions` times (default 3) with seeds `seed, seed+1, …`; plots show
   mean ± sample standard deviation.

## Column glossary (main CSVs)

| Column | Meaning |
|---|---|
| `target_rate_eps` | mean offered rate of the profile in the measured interval |
| `offered_rate_eps` | events actually handed to the engine per second |
| `throughput_eps` | events that completed the operator chain in the interval / interval length |
| `scheduled`, `submitted`, `source_backlog` | events due by schedule, handed over, and due but never sent because producers were blocked |
| `dropped_bp`, `dropped_overflow` | shed by the adaptive controller / tail-dropped on a full queue |
| `e2e_*_us` | scheduled creation → end of operator chain |
| `in_engine_*_us` | queue admission → end of operator chain |
| `ingest_*`, `queue_*`, `proc_*` | latency components |
| `<class>_e2e_p*_us` | end-to-end latency per priority class |
| `queue_util_avg/max` | time-averaged / maximum sampled queue occupancy |
| `workers_avg/max`, `scale_ups/downs` | worker scaling |
| `cpu_util` | process CPU / (wall × logical CPUs) |
| `cpu_cores_used` | process CPU / wall (incl. generator) |
| `worker_cpu_cores`, `worker_busy_cores` | CPU of worker threads; time inside the operator chain |
| `generator_cpu_cores` | CPU of producer threads (part of the same process) |
| `worker_busy_fraction`, `bottleneck` | fraction of time active workers spent in the operator chain; `engine` if ≥ 0.9, otherwise `input` (producers too slow, or load deliberately throttled/shed) |
| `heap_*_mb` | idle baseline (after GC), used avg/peak, committed peak (JVM-allocated), max |
| `bp_ms_<state>` | time spent in each backpressure state |
| `tp, fp, tn, fn, precision, recall, f1, fpr, fnr` | detection accuracy vs ground truth |

## Interpreting results correctly

* **Throughput in overload experiments** counts events processed *during* the interval;
  backlog carried over from warm-up can make it exceed the offered rate. Compare it with
  `offered_rate_eps`, drops and `source_backlog`.
* **Unthrottled throughput with cost 0** may be limited by the producers, not the engine:
  check `worker_busy_fraction` (results of the first validation run lack this column; use
  `worker_busy_cores / workers_avg`). Use `bench.throughput.sourceThreads` to add producers.
* **Unthrottled runs of presets with shedding (D, G)**: the closed-loop producers offer far
  more than capacity and the controller sheds the excess (`dropped_bp`); compare throughput,
  not offered rate.
* **The load generator runs in the same JVM** and busy-spins; its CPU
  (`generator_cpu_cores`) competes with the workers. Results are therefore conservative for
  the engine; `worker_cpu_cores` isolates the engine's own CPU.
* **Latency definitions differ between systems** in the Flink/Spark comparison; see
  `comparison/README.md`.
* Percentiles carry ≤ 1.6 % relative error (histogram resolution); min/max/mean are exact.

## Overriding parameters

```bash
# 5 repetitions, 30 s measurement, 8 workers, heavier operators
java -jar target/lwspe.jar bench ablation --bench.repetitions=5 --bench.durationSec=30 \
     --bench.workers=8 --bench.cost=40000
# the manuscript's protocol (5 min runs, 60 s warm-up, 5 s/1 s windows)
java -jar target/lwspe.jar bench scalability --config=config/paper-protocol.properties
```
All keys and defaults: `src/main/resources/application.properties`.
