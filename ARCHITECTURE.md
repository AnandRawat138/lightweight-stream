# Architecture of LWSPE

LWSPE (Lightweight Stream Processing Engine) is a single-process, in-memory stream
processor written in plain Java 17 with **no runtime dependencies**. This document
describes the design as implemented in version `0.1.0-research-prototype`.

## 1. Overview

```
 producers (sources)                                   control loop (every 10 ms)
   │ submit(Event)                                     measure → SystemSignals ─┐
   ▼                                                                            │
 ┌──────────────────────┐   ADMIT / DROP / delay        ┌──────────────────────┴───┐
 │ BackpressureController│◀─────────────────────────────│ update(): state machine,  │
 │ DISABLED|FIXED|ADAPTIVE│                              │ admission budget, drops   │
 └─────────┬────────────┘                               └──────────────────────────┘
           ▼ offer()                                    ┌──────────────────────────┐
 ┌──────────────────────┐                               │ AdaptiveScalingController │
 │ EventQueue           │  pollBatch()   ┌───────────┐  │ decide(): active workers  │
 │ FIFO | PRIORITY+aging│──────────────▶ │WorkerManager│◀─┘                         │
 └──────────────────────┘                │ N threads,  │
                                         │ k active    │
                                         └─────┬───────┘
                                               ▼ (each worker runs the fused chain)
              validate → filter → transform → window(tap) → detect → prioritise → sink
                                               │
                                     MetricsCollector (striped histograms, counters,
                                     gauges, time series, CPU/memory/GC sampling)
```

Package layout (`src/main/java/lwspe/…`):

| Package | Responsibility |
|---|---|
| `engine` | `Event`, `EventPriority`, `Operator`, `Collector`, `Sink`, `Pipeline`, `StreamProcessor`, `SystemSignals`, `ErrorPolicy` |
| `engine.queue` | `EventQueue`, `FifoEventQueue`, `PriorityEventQueue` (shared base `AbstractEventQueue`) |
| `engine.backpressure` | `BackpressureController` + `NoBackpressureController`, `FixedBackpressureController`, `AdaptiveBackpressureController`, `BackpressureState` |
| `engine.scaling` | `WorkerManager`, `AdaptiveScalingController`, `ScalingEvent` |
| `engine.operators` | `FilterOperator`, `MapOperator`, `AggregateOperator`, `WindowOperator`, `TapOperator`, `AnomalyDetectionOperator`, `PriorityAssignmentOperator` |
| `engine.anomaly` | `AnomalyDetector`, `ThresholdAnomalyDetector`, `ZScoreAnomalyDetector`, `CompositeAnomalyDetector` |
| `engine.metrics` | `LatencyHistogram`, `LatencyTracker`, `ThroughputTracker`, `RateEstimator`, `ResourceSampler`, `MetricsCollector`, `TimeSeriesRecorder`, `BenchmarkResult` |
| `engine.config` | `Config` (layered properties), `EngineConfig` (validated), `ConfigurationException` |
| `application` | IoT edge anomaly-detection application (`IoTEvent`, `IoTEventGenerator`, `IoTPipeline`, `IoTAnomalyDetector`, `AlertSink`, `AccuracyEvaluator`, `IoTApplication`) |
| `workload` | `WorkloadConfig`, `RateProfile`, open-loop `LoadDriver`, `SyntheticWork` |
| `benchmark` | benchmark framework (scenario runner, forked execution, CSV output, all benchmarks) |
| `dataset` | loaders and replay benchmark for the public SKAB and NAB datasets |

## 2. Events and operators

`Event<T>` carries an immutable key, payload, priority and event time (epoch ms), plus
four engine-written `System.nanoTime()` stamps: **created**, **ingested** (admitted to the
queue), **dequeued** and **completed**. From them the engine derives ingestion, queueing,
processing, in-engine and end-to-end latency. Load generators set *created* to the
**scheduled** emission time, so a blocked source does not hide delay (coordinated-omission
correction).

Operators implement `process(Event<I>, Collector<O>)` and may emit zero or more events.
`Pipeline` fuses the operator chain (comparable to Flink's operator chaining): the worker
that dequeues an event runs the whole chain synchronously, with no intermediate queues or
serialisation. Operators are therefore invoked **concurrently by several workers** and
must be thread-safe. `flush()` at end-of-stream emits pending window results through the
remaining downstream operators. `TapOperator` turns the linear chain into a simple tree
(side outputs), e.g. window statistics beside per-event detection.

Operator exceptions are wrapped into `OperatorException` (naming the innermost failing
operator) and handled by the `ErrorPolicy`: `LOG_AND_CONTINUE` (count, log the first ten
with stack traces, keep the event in a bounded dead-letter buffer) or `FAIL_FAST` (stop
ingestion and shut down). Nothing is swallowed silently.

## 3. Ingress queues (priority-aware scheduling)

Both queues share `AbstractEventQueue`, so that comparing them isolates the scheduling
policy:

* storage: one lock-free `ConcurrentLinkedQueue` per level;
* capacity: a CAS-maintained size counter with **per-priority admission limits**;
* consumers block on a `Semaphore` whose permits equal the queued events, and drain in
  **batches** (default 64) to amortise synchronisation;
* producers that must wait for space block on a `Condition`; consumers touch the lock only
  when a producer is actually waiting (no polling, no `sleep`).

`PriorityEventQueue` serves the most urgent non-empty level (CRITICAL > HIGH > NORMAL >
LOW) with **bounded aging**: every `agingServiceInterval`-th dequeue (default 4th) serves
the lower-priority head that has waited longest, if it has waited more than `agingMs`.
Lower classes thus receive at least 1/interval of the service once they are aged (no
starvation), while CRITICAL keeps at least (1 − 1/interval) even under sustained overload
(pure aging would degrade into FIFO exactly when priorities matter). NORMAL/LOW may only
fill `1 − reservedFraction` of the capacity, reserving room for CRITICAL/HIGH.

## 4. Backpressure

| Mode | Behaviour |
|---|---|
| `DISABLED` | no regulation; a full queue blocks (`overflow=BLOCK`) or tail-drops (`overflow=DROP`) |
| `FIXED` | conventional baseline: when occupancy reaches the high watermark, *all* producers wait (on a condition) until it falls below the low watermark |
| `ADAPTIVE` | the proposed multi-signal controller described below |

### Adaptive controller

Signals (from the control loop): occupancy `u`, queue size `q`, growth rate `g`, arrival
rate `λ` (total and per class), processing rate `μ`, worker utilisation `ρ`, scaling
headroom, watermarks `L < H ≤ C`, prediction horizon `h`, delay set-point `D`.

* **Latency set-point** (CoDel-like): target queue size `T = min(L·capacity, μ·D)`.
* **Classification** each tick: `u ≥ C` → CRITICAL; `u ≥ H` → THROTTLED; `q ≥ T` and
  `λ > 1.05μ` and `ρ ≥ 0.9` and *no scaling headroom* → THROTTLED (sustained overload);
  `u ≥ L` and time-to-reach-`H` `< h` → THROTTLED (predictive); `u ≥ L` → WARNING;
  `λ > 1.05μ`, `ρ ≥ 0.9`, `g > 0` → WARNING; otherwise NORMAL. Escalation is immediate;
  de-escalation is one level per `deescalateTicks` calm ticks (hysteresis).
* **Admission budget** in THROTTLED/CRITICAL:
  `R = μ · clamp(1 − gain·(q − T)/(μ·h), minFactor, 1)` — slightly below the service rate so
  the backlog above `T` drains within the horizon.
* **Actions**: NORMAL/WARNING never regulate (one volatile read per event). In THROTTLED,
  if shedding is *disabled* (closed-loop sources that can wait) non-CRITICAL producers pass
  a shared pacer at rate `R`; if shedding is *enabled* (open-loop sources such as sensors,
  where delaying only moves the backlog to the device) the budget `R` is **allocated by
  priority**, CRITICAL first, using per-class arrival rates; the marginal class is dropped
  probabilistically and all less important classes completely. In CRITICAL, NORMAL/LOW
  are dropped (shedding) and HIGH waits for space; CRITICAL events are always admitted.
* **Scale first, shed later**: the sustained-overload rule only fires when the worker pool
  cannot grow any more; before that, saturation raises WARNING, which is the scaling
  controller's cue.

Implementation notes: the pacer forgives slot debt older than 20 ms, which must exceed the
OS timer granularity (≈15.6 ms on Windows) or oversleeping parks would silently lower the
admission rate. All rates are estimated with `RateEstimator`, a time-weighted ratio
estimator (`Σw·Δcount / Σw·Δt`, weights `e^{−age/τ}`), because a per-tick EWMA of
`Δcount/Δt` is badly biased when coarse timers make ticks irregular.

## 5. Worker management and adaptive scaling

`WorkerManager` pre-starts `maxWorkers` threads once; it never creates or destroys threads
while running. Worker `i` is active iff `i < activeTarget`; inactive workers wait on a
condition and are woken when the target grows; a worker that becomes inactive finishes its
current batch first (no loss or duplication). Per-worker busy-time counters are padded
against false sharing.

`AdaptiveScalingController` (pure decision logic, unit-tested with synthetic signals):

* **Rate-based demand** (in the spirit of DS2, Kalavri et al., OSDI 2018): per-worker
  capacity `c = μ/(n·ρ)`; needed workers `⌈λ/(c·ρ*)⌉ = ⌈n·ρ·(λ/μ)/ρ*⌉` with target
  utilisation `ρ*`. Unlike pure utilisation tracking (`⌈n·ρ/ρ*⌉`, as in the Kubernetes HPA)
  this does not saturate at `ρ = 1`, so an overloaded pool is resized in one step.
* **Queue pressure**: if `u ≥ upQueueThreshold`, add at least `upStep` workers.
* **Scale-down**: one worker at a time, only if the queue is nearly empty and the projected
  utilisation `n·ρ·(λ/μ)/(n−1)` stays below `ρ*(1−tolerance)` (prevents oscillation);
  three times the sustain ticks of scale-up; cooldown between actions.
* A FIXED mode with a constant worker count serves as baseline.

## 6. Stateful windowed processing

`WindowOperator` (keyed, event time, tumbling or sliding) computes count, sum, average,
minimum and maximum. Events are aggregated into non-overlapping **panes** of length
`gcd(size, slide)`, so each event updates exactly one pane regardless of window overlap;
a window result merges its panes. Each key has its own watermark (max event time − allowed
lateness); windows ending before the watermark are emitted and their panes evicted, so state
per key is bounded. Late events are counted and discarded; `flush()` emits the remaining
windows. Per-key state lives in a `ConcurrentHashMap` and updates lock only that key's state
object; results are emitted outside the lock. `latestResult(key)` / `latestResults()` expose
results to applications.

`AggregateOperator` keeps unwindowed running aggregates per key with lock-free striped
cells (`LongAdder`, `DoubleAdder`, `DoubleAccumulator`).

**Ordering caveat.** With more than one worker, events of one key may be processed out of
order (they are dequeued by different workers). Event-time windows tolerate this within
the allowed lateness; order-sensitive operators (e.g. the rolling z-score) can be affected.
The dataset benchmark quantifies this by running with 1 and N workers. Key-partitioned
execution would remove the caveat at the cost of rescaling flexibility (future work).

## 7. Metrics and instrumentation

* `LatencyHistogram`: fixed-memory log-linear histogram (≈19 KB, values ≤ 2^42 ns,
  relative error ≤ 1/64 ≈ 1.6 %), so unbounded sample storage is never needed.
  `LatencyTracker` stripes histograms per worker (no contention), merged on snapshot.
* Recorded per event: ingestion, queueing, processing, in-engine and end-to-end latency,
  end-to-end and in-engine latency per priority class. `latencySampleEvery=n` records
  every n-th event (`0` disables latency stamping entirely for overhead-free throughput).
* Counters (`LongAdder`): offered, accepted, processed, failed, dropped (backpressure /
  overflow), rejected, blocked time.
* Gauges sampled by the control loop: queue utilisation, active workers, used/committed
  heap; time series every 100 ms (bounded); process CPU time, GC count/time.
* Memory terminology is kept separate: *used heap* (objects incl. uncollected garbage),
  *committed heap* (memory the JVM reserved from the OS), *max heap*.

## 8. Lifecycle and shutdown

`start()` opens operators, starts workers and the control loop. `shutdown()` (idempotent,
also via a JVM shutdown hook for Ctrl+C/SIGTERM): stop accepting events, release waiting
producers, wait for in-progress submissions, drain accepted events (configurable, with a
timeout), stop workers (interrupting stragglers), flush stateful operators, close
operators, stop the control loop and take a final sample. The returned `ShutdownReport`
states whether the drain completed and how many events were left.

## 9. IoT edge anomaly-detection application

Pipeline stages: (1) ingestion via `submit`, (2) validation of malformed messages (missing
ids, NaN, unknown units, physically implausible values), (3) region/sensor filter,
(4) transformation (°F → °C normalisation, optional synthetic CPU cost), (5) keyed sliding
window statistics as a side output, (6) anomaly detection (threshold, rolling z-score or
hybrid), (7) priority assignment (CRITICAL alert → CRITICAL, WARNING → HIGH),
(8) alert generation with alert latency and point-wise accuracy against ground truth.

The synthetic generator models each device × sensor series as baseline + slow periodic
component + AR(1) noise and injects labelled anomalies (spikes, threshold breaches,
vibration bursts, abrupt level shifts) plus malformed messages; everything derives from a
seed. Detectors never read the labels. No machine learning is used.

## 10. What the design deliberately does not provide

No distribution, replication, checkpointing or exactly-once guarantees (state is lost on
crash); no per-key ordering with multiple workers; no persistent storage. These are the
explicit trade-offs of a single-process, lightweight design.
