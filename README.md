# LWSPE — Lightweight Stream Processing Engine (research prototype)

[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.24644412.svg)](https://doi.org/10.5281/zenodo.24644412)

> Version `0.1.0-research-prototype` · Java 17 · **zero runtime dependencies** · MIT licence
> **Not production-ready.** This is the implementation artifact of the manuscript
> *"A Lightweight Single-Process Stream Processing Engine with Coordinated Adaptive Backpressure, Elastic Execution, and Priority-Aware Scheduling for Edge IoT Workloads"* (A. Rawat, M. M. Shukla, R. Singh, R. S. Suryavanshi, B. K. Chaurasia).
> The exact version used in the manuscript is the tag
> [`v0.1.0-research-prototype`](https://github.com/AnandRawat138/lightweight-stream/tree/v0.1.0-research-prototype), archived on Zenodo as
> [doi:10.5281/zenodo.24644412](https://doi.org/10.5281/zenodo.24644412).

LWSPE is a single-process, in-memory, event-driven stream processing engine for edge and
resource-constrained environments. It combines a fused operator pipeline and a
multi-threaded worker pool with four research mechanisms — **adaptive backpressure**,
**adaptive worker scaling**, **priority-aware scheduling** and **stateful windowed
processing** — and ships with a complete **real-time IoT edge anomaly-detection
application**, a reproducible **benchmark framework** (CSV output, ablation study,
forked-JVM isolation), plotting scripts and validation on **public labelled datasets**
(SKAB, NAB).

## Research motivation

Distributed stream processors (Flink, Spark, Kafka Streams, Storm) offer scalability and
fault tolerance at the price of cluster management, serialisation and memory overhead.
Many edge/IoT deployments need neither: one machine, moderate rates, low latency and
predictable behaviour under overload. The hypothesis tested here:

> *A lightweight single-process stream processing engine can provide efficient real-time
> event processing for edge and resource-constrained workloads when adaptive execution,
> adaptive backpressure, modular operators, and state-aware processing are integrated into
> one architecture.*

## Key results (from [docs/RESULTS.md](docs/RESULTS.md))

Measured on one laptop (AMD Ryzen 9 5900HX, 8 cores / 16 threads, Windows 11, OpenJDK 17);
10 s runs, 3 repetitions. Presets A–G are defined in [BENCHMARKING.md](BENCHMARKING.md).

| Question | Result |
|---|---|
| Parallel scalability, CPU-bound pipeline | 15.31× speed-up on 16 hardware threads (efficiency 0.96) |
| Parallel scalability, overhead-bound pipeline | peaks at 4 threads (7.27 M events/s); the shared queue and producers become the bottleneck |
| Tail latency below saturation (90 % of capacity) | P99 0.20 ms with a fixed pool, 0.33 ms with the complete design (G) |
| Tail latency under sustained overload | P99 81–102 ms for G versus 1.6–6.6 s for the multi-threaded baselines |
| Critical events under overload | P99 ≈ 1.3 ms with priority scheduling versus ≈ 490 ms with FIFO |
| Cost of the overload control | shed low-priority events and 2–11 % lower throughput |
| Apache Flink 1.20, same machine | 7–20× higher LWSPE throughput for lightweight operators; with backpressure disabled and unthrottled input, LWSPE has *higher* latency (P99 477 ms vs 36 ms) |

Unfavourable results are reported alongside favourable ones in [docs/FINDINGS.md](docs/FINDINGS.md).

## Architecture (summary — details in [ARCHITECTURE.md](ARCHITECTURE.md))

```
producers ─submit─▶ BackpressureController ─▶ EventQueue (FIFO | priority+aging)
                     (DISABLED|FIXED|ADAPTIVE)        │ batch poll
                                         WorkerManager: N pre-started threads, k active
                                                      │ fused chain
      validate → filter → transform → window (side output) → detect → prioritise → alert
control loop (10 ms): rates/utilisation → backpressure state, admission budget, worker count, metrics
```

## Novel contributions (each implemented, measured, with baseline and ablation)

| Mechanism | Idea | Baseline |
|---|---|---|
| **Adaptive backpressure** | four states (NORMAL/WARNING/THROTTLED/CRITICAL) driven by occupancy, growth, arrival/processing rates, utilisation and scaling headroom; queueing-delay set-point `T = min(L·cap, μ·D)`; admission budget `R = μ(1 − (q−T)/(μh))`; pacing for closed-loop sources or **priority-aware probabilistic shedding** for open-loop sources; *scale first, shed later* | disabled (block / tail-drop), fixed watermarks |
| **Adaptive worker scaling** | pre-started threads activated/deactivated; rate-based demand `⌈n·ρ·(λ/μ)/ρ*⌉` (DS2-style), projected-utilisation scale-down, cooldowns | fixed pool |
| **Priority-aware scheduling** | 4 classes, strict priority with *bounded* aging (aged events get ≤ 1/k of service, no starvation) and capacity reserved for CRITICAL/HIGH | FIFO |
| **Stateful windows** | keyed event-time tumbling/sliding windows with pane-based incremental aggregation (count, sum, avg, min, max), per-key watermarks, lateness | — |
| **Latency instrumentation** | five latency components per event, per-class latency, bounded striped log-linear histograms (≤ 1.6 % error), coordinated-omission-corrected load generation | — |

## Installation and build

Requirements: JDK 17+, Maven 3.6+, (optional) Python 3 with matplotlib + pandas.

```bash
git clone https://github.com/AnandRawat138/lightweight-stream.git && cd lightweight-stream
mvn -B verify                       # compile + 81 unit tests + 11 integration tests
# produces target/lwspe.jar (no dependencies; run with plain java -jar)
```

## Running

```bash
java -jar target/lwspe.jar help
java -jar target/lwspe.jar iot-demo                          # IoT application (2 s warm-up + 10 s)
java -jar target/lwspe.jar iot-demo --workload.rate=50000 --workload.durationSec=60
java -jar target/lwspe.jar iot-demo --config=config/edge-device.properties
```

Configuration: `src/main/resources/application.properties` documents every key; override
with `--config=file.properties` and/or `--key=value`. Invalid values fail fast with a
message naming the key. Ctrl+C triggers a graceful shutdown.

### Using the engine as a library

```java
Pipeline<Reading> p = Pipeline.<Reading>builder("demo")
        .filter("valid", r -> !Double.isNaN(r.value()))
        .map("celsius", r -> r.toCelsius())
        .then(new WindowOperator<>("stats", WindowSpec.sliding(1000, 500), Reading::sensor, Reading::value, 200))
        .sink("out", e -> System.out.println(e.payload()));
StreamProcessor<Reading> engine = StreamProcessor.create(EngineConfig.builder()
        .workerMode(WorkerMode.ADAPTIVE).maxWorkers(4).queueType(QueueType.PRIORITY)
        .backpressureMode(BackpressureMode.ADAPTIVE).build(), p).start();
engine.submit("sensor-1", reading, EventPriority.HIGH, System.currentTimeMillis());
engine.shutdown();     // drains, flushes windows, stops threads
```

## IoT edge anomaly detection

Simulated devices (temperature, pressure, vibration, humidity; deterministic seed) emit
readings with injected, labelled anomalies (spikes, threshold breaches, vibration bursts,
abrupt level shifts) and malformed messages. The pipeline performs ingestion, validation,
filtering, unit transformation, sliding-window statistics, anomaly detection
(**static thresholds** baseline, **rolling z-score**, or **hybrid**), priority assignment
and alert generation (NORMAL/WARNING/CRITICAL). Precision, recall, F1, FPR, FNR and alert
latency are computed against the ground truth. No machine learning is used.

Outputs: `results/iot_alerts.csv`, `results/iot_demo_summary.csv`, `results/iot_window_stats.csv`.

### Public datasets

`scripts/download_datasets.sh` (or `.ps1`) fetches **SKAB** (Skoltech Anomaly Benchmark,
industrial IoT testbed with vibration/pressure/temperature/current/voltage/flow sensors,
point labels; GPL-3.0) and **NAB** temperature series (machine and ambient temperature with
labelled anomaly windows; AGPL-3.0) at pinned commits; `bench dataset` replays them through
the engine. Thresholds are calibrated on the training part only (SKAB: first 400 rows per
experiment; NAB: 15 % probationary period); a trivial "flag every row" reference is reported
alongside because SKAB's anomaly rate is high.

## Benchmarks

```bash
java -jar target/lwspe.jar bench <throughput|latency|scalability|stress|backpressure|scaling|priority|ablation|accuracy|dataset|all>
scripts/run_all.sh          # everything + plots (≈1.5 h)   | Windows: scripts\run_benchmark.ps1 all
scripts/run_validation.sh   # reduced version (≈30 min)     | Windows: scripts\run_validation.ps1
python scripts/plot_results.py         # figures/*.pdf|png|csv from results/*.csv
python scripts/summarize_results.py    # docs/RESULTS.md tables from results/*.csv
scripts/run_comparison.sh   # Flink 1.20 / Spark 3.5 on the same machine (comparison/README.md;
                            #   Spark was not executed in the reported run)
```

Methodology, presets A–G and every CSV column are documented in
[BENCHMARKING.md](BENCHMARKING.md); environment and step-by-step reproduction in
[REPRODUCIBILITY.md](REPRODUCIBILITY.md).

## Results

All measured values of the validation run, with their source CSV, are in
[docs/RESULTS.md](docs/RESULTS.md) (generated from the CSVs, not typed); their interpretation,
including results that do not favour the proposed engine, is in [docs/FINDINGS.md](docs/FINDINGS.md). The raw
measurements are in `results/*.csv` and the figures (PDF, PNG and the CSV behind each plot)
in `figures/`; both can be regenerated with the scripts above. **No performance claim in
this repository is made without a corresponding CSV row.**

## Example output (IoT demo)

Verbatim excerpt of `java -jar target/lwspe.jar iot-demo --workload.durationSec=20 --workload.devices=200`
from the validation run (AMD Ryzen 9 5900HX, Windows 11; your numbers will differ):

```
IoTApplication - IoT demo: 200 devices x 4 sensors, profile 20000x22.0s, detector HYBRID, engine {worker_mode=ADAPTIVE, ...}
IoTApplication - t=  1.0s processed=20,220 (20,062 ev/s) alerts=55 [crit 28] queue=0.0% workers=1 bp=NORMAL
...
IoTApplication - t= 22.0s processed=440,000 (19,804 ev/s) alerts=3,504 [crit 1,885] queue=0.0% workers=1 bp=NORMAL
StreamProcessor - Engine 'lwspe' stopped: ShutdownReport[drained=true, unprocessedEvents=0, shutdownMillis=50, workersStoppedCleanly=true]
IoTApplication - Done: 440,000 events processed, 234 invalid dropped, 3,504 alerts (3504 written to results\iot_alerts.csv)
IoTApplication - Detection vs ground truth: TP=2714 FP=790 TN=435678 FN=584 precision=0.7745 recall=0.8229 F1=0.7980 FPR=0.00181 FNR=0.1771
IoTApplication -   recall SPIKE                352 labelled,    267 detected, recall 0.759
IoTApplication -   recall THRESHOLD_BREACH     395 labelled,    395 detected, recall 1.000
IoTApplication -   recall VIBRATION_BURST      968 labelled,    866 detected, recall 0.895
IoTApplication -   recall RAPID_CHANGE        1583 labelled,   1186 detected, recall 0.749
IoTApplication - End-to-end latency: n=440000 mean=20.9us p50=7.7us p90=10.6us p95=14.7us p99=34.6us p99.9=2867.2us min=1.2us max=26115.6us
IoTApplication - Alert generation latency: n=3504 mean=23.7us p50=15.6us p90=35.1us p95=49.9us p99=106.0us p99.9=337.9us min=9.2us max=7015.1us
IoTApplication -   example alert: CRITICAL dev-00070 VIBRATION value=10.20 [zscore: z=7.03 (value 10.201, mean 2.616, std 1.079)]
IoTApplication -   example alert: WARNING dev-00105 HUMIDITY value=66.52 [zscore: z=4.86 (value 66.524, mean 47.997, std 3.814)]
```
(The adaptive pool stayed at one worker because 20k events/s did not saturate it.)

## Project structure

```
src/main/java/lwspe/
  engine/            Event, EventPriority, Operator, Collector, Sink, Pipeline, StreamProcessor
  engine/queue/      FIFO and priority queues (lock-free Michael–Scott queue per priority level)
  engine/backpressure/  disabled / fixed / adaptive controllers, states, stats
  engine/scaling/    WorkerManager, AdaptiveScalingController
  engine/operators/  Filter, Map, Aggregate, Window, Tap, AnomalyDetection, PriorityAssignment
  engine/anomaly/    AnomalyDetector, Threshold, ZScore, Composite
  engine/metrics/    histograms, trackers, rate estimator, resource sampler, BenchmarkResult
  engine/config/     Config, EngineConfig
  application/       IoT edge anomaly-detection application
  workload/          open-loop load driver, rate profiles, synthetic work
  benchmark/         benchmark framework and all benchmarks
  dataset/           SKAB / NAB loaders and replay benchmark
src/test/java/       unit (*Test) and integration (*IT) tests
config/              configuration profiles (paper protocol, quick validation, edge device)
scripts/             run / plot / summarise / download scripts (bash + PowerShell)
comparison/          Apache Flink and Spark Structured Streaming adapters
docs/                RESULTS.md (all measured values), FINDINGS.md (interpretation)
results/             raw CSV measurements of the reported run
figures/             plots and the CSV data behind each plot
```

## Limitations

* Single process: no distribution, replication, checkpointing or exactly-once semantics;
  state is lost on a crash.
* With more than one worker, per-key processing order is not guaranteed (event-time windows
  tolerate it within the allowed lateness; the rolling z-score can be affected — quantified
  in the dataset benchmark).
* The load generator runs in the same JVM and busy-spins for timing accuracy, consuming CPU
  that the engine could otherwise use (reported separately as `generator_cpu_cores`).
* Adaptive scaling reacts within ~100–300 ms; load steps still produce tail-latency
  transients compared with an over-provisioned fixed pool.
* Shedding trades data loss of low-priority events for bounded latency; pacing avoids loss
  but moves an unbounded backlog to open-loop sources.
* Results were obtained on one laptop (AMD Ryzen 9 5900HX, Windows 11); absolute numbers
  depend on hardware, OS timer resolution and power management.
* Synthetic workloads; the public datasets are small and their labels are coarse.

## Repository history

The commits before `63a12e2` contain an earlier, minimal prototype (released under CC0);
it was replaced by LWSPE, which is released under the MIT licence (see [LICENSE](LICENSE)).

## Citation

If you use LWSPE, please cite the manuscript (bibliographic details will be updated after
publication):

```bibtex
@misc{rawat_lwspe,
  title  = {A Lightweight Single-Process Stream Processing Engine with Coordinated Adaptive Backpressure, Elastic Execution, and Priority-Aware Scheduling for Edge IoT Workloads},
  author = {Rawat, Anand and Shukla, Man Mohan and Singh, Raghvendra and Suryavanshi, Raghuraj Singh and Chaurasia, Brijesh Kumar},
  year   = {2026},
  note   = {Manuscript. Software: https://github.com/AnandRawat138/lightweight-stream, version 0.1.0-research-prototype}
}
```

To cite the software itself:

```bibtex
@software{rawat_lwspe_software,
  author    = {Rawat, Anand},
  title     = {{AnandRawat138/lightweight-stream: v0.1.0}},
  version   = {0.1.0-research-prototype},
  publisher = {Zenodo},
  year      = {2026},
  doi       = {10.5281/zenodo.24644412},
  url       = {https://doi.org/10.5281/zenodo.24644412}
}
```
