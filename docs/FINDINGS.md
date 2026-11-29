# Findings of the validation run

Interpretation of the measurements in [RESULTS.md](RESULTS.md) (generated from
`results/*.csv`). Every number below is copied from that file; mean ± sample std over 3
repetitions unless stated. Machine: AMD Ryzen 9 5900HX (8C/16T laptop), 15.4 GB RAM,
Windows 11, OpenJDK 17.0.17; 3 s warm-up, 10 s measurement, fresh JVM per run, N = 4
workers, synthetic operator cost 20 000 iterations ≈ 28 µs/event unless stated.
Results that do *not* favour the proposed engine are reported with the same prominence.

## Research question

> Can a lightweight single-process Java stream processing engine achieve low latency and
> high throughput for real-time edge/IoT workloads while maintaining predictable behaviour
> under overload through adaptive backpressure and adaptive execution?

**Answer supported by the data: yes for latency, throughput and bounded overload latency —
with explicit costs (dropped low-priority data, tail-latency transients after load steps,
throughput 2–17 % below the plain multi-threaded baseline under overload, depending on the scenario).**

## 1. Throughput and scalability

* Engine overhead (cost 0, unthrottled): 2.80 M ev/s with 1 worker (A) and 6.90 M ev/s
  with 4 workers (B); workers were busy only 73 % in B, i.e. the two producer threads, not
  the engine, limited the 4-worker run.
* CPU-bound pipeline (cost 20 000): 34 381 ev/s (1 thread) → 69 966 (2) → 140 648 (4) →
  274 975 (8) → 526 275 (16): speed-up 15.31× on 16 threads (efficiency 0.96). Scaling
  continues beyond the 8 physical cores because the xorshift work benefits from SMT.
* Overhead-bound pipeline (cost 0): peak at 4 threads (7.27 M ev/s, speed-up 3.11×);
  8 and 16 threads are *slower* (6.97 M, 6.75 M) with workers busy only 45 % / 24 % —
  shared-queue contention and the producer limit dominate. Near-linear scaling is
  therefore a property of CPU-bound operators, not of the engine in general.

## 2. Latency at sub-saturation load (B, cost 20 000, calibrated capacity 137 172 ev/s)

End-to-end P50 stays at 0.034–0.038 ms from 10 % to 90 % of capacity; P99 is 0.052–0.074 ms
up to 70 % load and 0.198 ± 0.046 ms at 90 % (123 455 ev/s). The full engine G behaves the
same up to 70 % (P99 0.051–0.078 ms) and is slightly worse at 90 % (P99 0.325 ± 0.104 ms),
attributable to scaling transients of the adaptive pool.

## 3. Stress test (offered 10 k … 200 k ev/s)

* Up to 125 k ev/s all presets keep up (throughput ≈ offered).
* Beyond capacity (150 k, 200 k) the baselines saturate at ≈ 138–141 k ev/s and latency
  explodes: B P99 1.79 s (150 k) / 6.61 s (200 k), with 121 k / 751 k events still unsent
  at the source; fixed watermarks (C) behave similarly (P99 1.64 s / 6.40 s).
* The full engine G bounds P99 to 102 ms (150 k) and 87 ms (200 k) and CRITICAL P99 to
  1.6 / 1.3 ms by shedding 143 k / 662 k LOW/NORMAL events; its throughput is 2–4 %
  lower (135.7 k / 133.8 k ev/s vs 138.2 k / 139.1 k).

## 4. Adaptive backpressure (transient overload 1.5 × c for 5 s)

| variant | e2e P99 | CRITICAL P99 | dropped | unsent at source |
|---|---|---|---|---|
| disabled, tail drop | 511 ms | 511 ms | 296 736 | 0 |
| disabled, block | 3 003 ms | 511 ms | 0 | 73 109 |
| fixed watermarks | 3 003 ms | 782 ms | 0 | 90 618 |
| adaptive, pacing | 3 026 ms | 490 ms | 0 | 85 491 |
| adaptive, shedding | **64 ms** | **65 ms** | 349 334 | 0 |

Only priority-aware shedding bounds latency for open-loop sources; it keeps the queue at
the delay set-point (mean occupancy 5.4 %, max 12.5 %) but drops more events than tail drop
and processes 17 % fewer (102 k vs 123 k ev/s). Pacing (adaptive without shedding) is
latency-equivalent to blocking here because an open-loop source cannot slow down — pacing
is only useful for closed-loop sources. Fixed watermarks reduce mean queue occupancy (49 %
vs 75 %) but not end-to-end latency.

## 5. Adaptive worker scaling (load step 0.1c → 0.75c → 0.1c)

The adaptive pool used 2.39 workers on average instead of 4, with identical throughput
(49 383 vs 49 356 ev/s) and identical worker CPU (1.59 vs 1.60 cores: idle workers block and
consume no CPU). The cost is a tail-latency transient when the load steps up: P95 20.2 ms
and P99 62.5 ms versus 0.04 / 0.06 ms for the fixed pool. A single fixed worker cannot carry
the load (P99 6.4 s). **Conclusion:** adaptive scaling saves *reserved* threads, not CPU
time, and trades tail latency at load steps for that; on a dedicated edge box a fixed pool
is preferable for latency, while the adaptive pool frees cores for co-located work.

## 6. Priority-aware scheduling

Under normal load priorities barely matter (all classes P99 ≤ 0.13 ms). Under sustained
overload (1.3 c):

| preset | CRITICAL P99 | HIGH P99 | NORMAL P99 | LOW P99 |
|---|---|---|---|---|
| B (FIFO) | 487 ms | 489 ms | 4 664 ms | 494 ms |
| F (priority queue) | 1.20 ms | 1.91 ms | 4 770 ms | 1 005 ms |
| G (full) | 1.34 ms | 1.89 ms | 75.7 ms | 103 ms |

The priority queue alone protects CRITICAL/HIGH (≈ 400× lower P99) at the expense of LOW
(doubled); combined with shedding (G) every class stays bounded. NORMAL's very high P99 in B
and F is a source effect: the NORMAL producer carries 60 % of the load and falls furthest
behind its schedule while blocked.

## 7. Ablation (burst 1.4 c for 5 s, priority mix 5/15/60/20 %)

| preset | throughput | P99 | CRITICAL P99 | shed |
|---|---|---|---|---|
| A base | 35 381 | 10 491 ms | 7 035 ms | 0 |
| B + threads | 122 727 | 2 545 ms | 527 ms | 0 |
| C + fixed BP | 124 289 | 2 433 ms | 1 040 ms | 0 |
| D + adaptive BP | 109 288 | 57 ms | 57 ms | 278 643 |
| E + adaptive scaling | 124 074 | 2 431 ms | 496 ms | 0 |
| F + priority | 122 052 | 2 675 ms | 1.41 ms | 0 |
| G full | 108 752 | 81 ms | 1.30 ms | 283 486 |

Each mechanism contributes something different: multithreading gives the throughput (3.5×),
adaptive backpressure bounds overall tail latency, the priority queue protects the critical
class, and only their combination (G) achieves both a bounded P99 and a ~1 ms CRITICAL P99.
Fixed backpressure and adaptive scaling alone do not improve latency under overload
(E scaled to the maximum of 4 workers for the whole burst). G's price is 11 % lower
throughput than B and 283 k shed events.

## 8. Memory

Idle heap after GC: 2.6 MB (A) / 3.3 MB (others). Under load the sampled used heap averaged
107 MB (A) and 156–170 MB (others), peaking at 202 MB and 315 MB; committed heap stayed at the
512 MB `-Xms` floor. These figures reflect G1's young-generation sizing for the allocation
rate rather than engine state; they are not a measure of the engine's minimal footprint
(see PAPER_CONSISTENCY.md §4).

## 9. IoT anomaly detection

Synthetic labelled stream (20 k ev/s, 100 devices, 20 s): the rolling z-score dominates the
static thresholds — F1 0.826 ± 0.004 at z = 5 (precision 0.996, recall 0.706) and 0.805 at
z = 4, versus 0.426 for thresholds (recall 0.315). The hybrid detector raises recall
(0.777–0.858) but loses precision. Excluding anomalies from the baseline ("robust") is the
worst variant (F1 0.191): level shifts are never absorbed. Alert-generation latency P50
15–32 µs, P99 34–193 µs.

Public data (single worker):

* **SKAB**: static 3σ thresholds calibrated on the first 400 rows reach F1 0.760 but with a
  44 % false-alarm rate; the trivial "flag every row" reference already scores F1 0.698
  because 54 % of evaluation rows are anomalous. The rolling z-score detects the onset of
  almost every anomaly segment (segment recall 0.91–1.0 at z ≤ 4) but very few anomalous
  points (recall ≤ 0.077), because SKAB anomalies are long and the window adapts.
* **NAB** (machine and ambient temperature): thresholds F1 0.367 (precision 0.915), hybrid
  z = 5 F1 0.370 with segment recall 1.0, versus 0.174 for the reference.
* Running with 4 workers leaves the stateless threshold results identical and changes the
  order-sensitive z-score results slightly (e.g. NAB z = 3 F1 0.058 → 0.025), confirming the
  per-key ordering caveat.

These lightweight detectors are not competitive with state-of-the-art methods on SKAB/NAB;
the application demonstrates the engine, not a new detector.

## 10. Comparison with Apache Flink 1.20 (local MiniCluster, same machine and pipeline logic)

| config | LWSPE | Flink (default buffers) | Flink (bufferTimeout 0) |
|---|---|---|---|
| p=1, cost 0, unthrottled | 2 489 083 ev/s | 350 797 ev/s | 350 800 ev/s |
| p=4, cost 0, unthrottled | 8 246 057 ev/s | 414 607 ev/s | 424 246 ev/s |
| p=1, cost 20 000, unthrottled | 35 331 ev/s | 34 886 ev/s | 30 176 ev/s |
| p=4, cost 20 000, unthrottled | 141 837 ev/s | 127 526 ev/s | 111 282 ev/s |
| p=4, cost 0, 20 k ev/s: P50 / P99 | 0.010 / 0.031 ms | 34.3 / 104.7 ms | 0.018 / 0.072 ms |
| p=4, cost 20 000, 20 k ev/s: P50 / P99 | 0.037 / 0.056 ms | 34.6 / 103.3 ms | 0.047 / 0.088 ms |

* With cheap operators LWSPE's fused, serialisation-free chain has 7–20× higher throughput
  than Flink, whose job pays for two keyed shuffles (detection and window branch).
* With CPU-bound operators the difference shrinks to equality at p = 1 and +11 % at p = 4
  (default Flink) — the per-event work dominates.
* At a fixed 20 k ev/s, LWSPE's latency is in the same range as Flink tuned for latency
  (`bufferTimeout=0`), 1.6–2.3× lower at P99; Flink's throughput-oriented default
  (100 ms buffer timeout) costs two to three orders of magnitude in latency.
* **Unthrottled latency is worse in LWSPE** (e.g. p = 4, cost 20 000: P99 477 ms vs 36 ms
  for Flink): LWSPE's deep queue (65 536 events, backpressure disabled in this comparison)
  fills up, whereas Flink's credit-based flow control keeps in-flight data small. The
  adaptive backpressure of the full engine addresses exactly this (§3, §4).
* Latency definitions differ (LWSPE: scheduled creation time; Flink: creation in the source),
  Flink runs its own source/rate limiter, and no Flink-specific tuning beyond the buffer
  timeout was done — see `comparison/README.md` for all threats to validity.
* **Spark Structured Streaming was not executed** (Windows without Hadoop `winutils.exe`);
  no Spark numbers exist.

## 11. Threats to validity

Single laptop with dynamic frequency scaling; load generator in the same JVM (it consumed up
to 4 cores spinning, `generator_cpu_cores`); short runs (10 s × 3) — use
`config/paper-protocol.properties` for publication runs; synthetic workload and cost model;
percentiles have ≤ 1.6 % histogram error; one Flink run (probably a system suspend) was
excluded and re-run (listed in RESULTS.md).
