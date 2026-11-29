#!/usr/bin/env python3
"""Builds docs/RESULTS.md from results/*.csv (mean +/- sample std over repetitions).

Every value is computed from the CSV rows; the source file of each table is named.
Usage: python scripts/summarize_results.py [--results results] [--out docs/RESULTS.md]
"""
import argparse
import os
from datetime import datetime, timezone

import pandas as pd

PRESETS = ["A_base", "B_multithread", "C_fixed_bp", "D_adaptive_bp", "E_adaptive_scaling", "F_priority", "G_full"]


def ms(v):
    return f"{v / 1000:.2f}"


def pm(mean, std, fmt="{:.0f}"):
    if pd.isna(mean):
        return "n/a"
    if pd.isna(std) or std == 0:
        return fmt.format(mean)
    return f"{fmt.format(mean)} ± {fmt.format(std)}"


def agg(df, keys, cols):
    g = df.groupby(keys, sort=False)[cols]
    return g.mean(), g.std(ddof=1), g.size()


def table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    out += ["| " + " | ".join(str(c) for c in r) + " |" for r in rows]
    return "\n".join(out)


def order(index, ref):
    return [x for x in ref if x in index] + [x for x in index if x not in ref]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--results", default="results")
    ap.add_argument("--out", default="docs/RESULTS.md")
    a = ap.parse_args()
    R = a.results

    excluded = []

    def load(name):
        """Loads a CSV and drops runs whose measurement window is invalid.

        A run is invalid if its measured wall time deviates by more than 5 % from the
        configured measurement duration (e.g. the machine was suspended during the run).
        Excluded runs are listed in the report; the CSV itself is never modified."""
        p = os.path.join(R, name)
        if not os.path.exists(p):
            return None
        d = pd.read_csv(p)
        if "measured_wall_s" in d and "measured_s" in d:
            bad = (d["measured_wall_s"] / d["measured_s"] - 1).abs() > 0.05
        elif "measured_s" in d and "wall_s" not in d:
            ref = d["measured_s"].median()
            bad = (d["measured_s"] / ref - 1).abs() > 0.05
        else:
            bad = pd.Series(False, index=d.index)
        for _, r in d[bad].iterrows():
            label = r.get("scenario", r.get("label", "?"))
            excluded.append(f"`{name}` row {_ + 2} ({label}): measured window "
                            f"{r.get('measured_wall_s', r.get('measured_s')):.1f} s instead of "
                            f"{r['measured_s'] if 'measured_wall_s' in d else ref:.1f} s")
        return d[~bad]

    md = [f"# Measured results\n",
          f"Generated {datetime.now(timezone.utc).strftime('%Y-%m-%d %H:%M UTC')} by `scripts/summarize_results.py` "
          f"from `{R}/*.csv`. Values are mean ± sample standard deviation over repetitions (n per row given). "
          "Latencies in milliseconds unless stated. Nothing in this file is typed by hand.\n"]
    env = os.path.join(R, "environment.properties")
    if os.path.exists(env):
        props = dict(l.strip().split("=", 1) for l in open(env, encoding="utf-8") if "=" in l and not l.startswith("#"))
        md.append("## Environment\n")
        md.append(table(["key", "value"], [[k, props.get(k, "")] for k in
                                            ["cpu.model", "cpu.logical", "memory.physical.mb", "os.name", "os.version",
                                             "java.version", "java.vm", "lwspe.version", "config.bench.repetitions",
                                             "config.bench.warmupSec", "config.bench.durationSec", "config.bench.workers",
                                             "config.bench.cost"]]) + "\n")

    d = load("calibration.csv")
    if d is not None:
        md.append("## Calibration (`calibration.csv`)\n")
        md.append(table(["scenario", "throughput (ev/s)", "proc P50 (µs)"],
                        [[r.scenario, f"{r.throughput_eps:.0f}", f"{r.proc_p50_us:.1f}"] for r in d.itertuples()]) + "\n")

    d = load("throughput.csv")
    if d is not None:
        d["busy"] = d["worker_busy_cores"] / d["workers_avg"]
        m, s, n = agg(d, ["preset", "operator_cost_iter"], ["throughput_eps", "cpu_cores_used", "worker_cpu_cores", "busy",
                                                             "dropped_bp", "generator_cpu_cores"])
        rows = []
        for (p, c) in m.index:
            k = (p, c)
            rows.append([p, c, pm(m.loc[k, "throughput_eps"], s.loc[k, "throughput_eps"]),
                         f"{100 * m.loc[k, 'busy']:.0f}",
                         pm(m.loc[k, "worker_cpu_cores"], s.loc[k, "worker_cpu_cores"], "{:.2f}"),
                         pm(m.loc[k, "generator_cpu_cores"], s.loc[k, "generator_cpu_cores"], "{:.2f}"),
                         pm(m.loc[k, "cpu_cores_used"], s.loc[k, "cpu_cores_used"], "{:.2f}"),
                         f"{m.loc[k, 'dropped_bp']:.0f}", n.loc[k]])
        md.append("## A. Maximum throughput (`throughput.csv`)\n")
        md.append("Workers busy < 90 % means throughput was limited by the input (producers) or deliberately "
                  "regulated by the adaptive controller (see shed count), not by worker capacity.\n")
        md.append(table(["preset", "cost (iter)", "throughput (ev/s)", "workers busy (%)", "worker CPU (cores)",
                         "generator CPU (cores)", "process CPU (cores)", "shed", "n"], rows) + "\n")

    d = load("scalability.csv")
    if d is not None:
        d["busy"] = d["worker_busy_cores"] / d["workers_avg"]
        m, s, n = agg(d, ["operator_cost_iter", "threads"], ["throughput_eps", "worker_cpu_cores", "queue_util_avg", "busy"])
        rows = []
        for c in sorted(set(d.operator_cost_iter)):
            base = m.loc[(c, min(d[d.operator_cost_iter == c].threads)), "throughput_eps"]
            for t in sorted(set(d[d.operator_cost_iter == c].threads)):
                k = (c, t)
                rows.append([c, t, pm(m.loc[k, "throughput_eps"], s.loc[k, "throughput_eps"]),
                             f"{m.loc[k, 'throughput_eps'] / base:.2f}", f"{m.loc[k, 'throughput_eps'] / base / t:.2f}",
                             pm(m.loc[k, "worker_cpu_cores"], s.loc[k, "worker_cpu_cores"], "{:.2f}"),
                             f"{100 * m.loc[k, 'busy']:.0f}", n.loc[k]])
        md.append("## C. Thread scalability (`scalability.csv`)\n")
        md.append("Speed-up relative to 1 thread; efficiency = speed-up / threads.\n")
        md.append(table(["cost (iter)", "threads", "throughput (ev/s)", "speed-up", "efficiency", "worker CPU (cores)",
                         "workers busy (%)", "n"], rows) + "\n")

    d = load("latency.csv")
    if d is not None:
        m, s, n = agg(d, ["preset", "load_factor"], ["target_rate_eps", "throughput_eps", "e2e_mean_us", "e2e_p50_us", "e2e_p95_us", "e2e_p99_us", "e2e_max_us"])
        rows = [[p, f, f"{m.loc[(p, f), 'target_rate_eps']:.0f}", pm(m.loc[(p, f), "e2e_mean_us"] / 1e3, s.loc[(p, f), "e2e_mean_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[(p, f), "e2e_p50_us"] / 1e3, s.loc[(p, f), "e2e_p50_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[(p, f), "e2e_p95_us"] / 1e3, s.loc[(p, f), "e2e_p95_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[(p, f), "e2e_p99_us"] / 1e3, s.loc[(p, f), "e2e_p99_us"] / 1e3, "{:.3f}"), n.loc[(p, f)]]
                for (p, f) in m.index]
        md.append("## B. Latency at sub-saturation load (`latency.csv`)\n")
        md.append(table(["preset", "load (×c)", "offered (ev/s)", "mean (ms)", "P50 (ms)", "P95 (ms)", "P99 (ms)", "n"], rows) + "\n")

    d = load("stress_test.csv")
    if d is not None:
        m, s, n = agg(d, ["preset", "offered_level_eps"], ["throughput_eps", "e2e_p95_us", "e2e_p99_us", "critical_e2e_p99_us",
                                                         "queue_util_avg", "dropped_bp", "source_backlog"])
        rows = [[p, r, pm(m.loc[(p, r), "throughput_eps"], s.loc[(p, r), "throughput_eps"]),
                 pm(m.loc[(p, r), "e2e_p95_us"] / 1e3, s.loc[(p, r), "e2e_p95_us"] / 1e3, "{:.2f}"),
                 pm(m.loc[(p, r), "e2e_p99_us"] / 1e3, s.loc[(p, r), "e2e_p99_us"] / 1e3, "{:.2f}"),
                 pm(m.loc[(p, r), "critical_e2e_p99_us"] / 1e3, s.loc[(p, r), "critical_e2e_p99_us"] / 1e3, "{:.2f}"),
                 f"{100 * m.loc[(p, r), 'queue_util_avg']:.1f}", f"{m.loc[(p, r), 'dropped_bp']:.0f}",
                 f"{m.loc[(p, r), 'source_backlog']:.0f}", n.loc[(p, r)]] for (p, r) in m.index]
        md.append("## D. Stress test (`stress_test.csv`)\n")
        md.append(table(["preset", "offered (ev/s)", "throughput (ev/s)", "P95 (ms)", "P99 (ms)", "CRITICAL P99 (ms)",
                         "queue util (%)", "shed", "source backlog", "n"], rows) + "\n")

    d = load("backpressure.csv")
    if d is not None:
        m, s, n = agg(d, ["variant"], ["throughput_eps", "e2e_p50_us", "e2e_p99_us", "in_engine_p99_us", "critical_e2e_p99_us",
                                       "dropped_bp", "dropped_overflow", "source_backlog", "queue_util_avg", "queue_util_max"])
        rows = [[v, pm(m.loc[v, "throughput_eps"], s.loc[v, "throughput_eps"]),
                 pm(m.loc[v, "e2e_p50_us"] / 1e3, s.loc[v, "e2e_p50_us"] / 1e3, "{:.1f}"),
                 pm(m.loc[v, "e2e_p99_us"] / 1e3, s.loc[v, "e2e_p99_us"] / 1e3, "{:.1f}"),
                 pm(m.loc[v, "in_engine_p99_us"] / 1e3, s.loc[v, "in_engine_p99_us"] / 1e3, "{:.1f}"),
                 pm(m.loc[v, "critical_e2e_p99_us"] / 1e3, s.loc[v, "critical_e2e_p99_us"] / 1e3, "{:.1f}"),
                 f"{m.loc[v, 'dropped_bp'] + m.loc[v, 'dropped_overflow']:.0f}", f"{m.loc[v, 'source_backlog']:.0f}",
                 f"{100 * m.loc[v, 'queue_util_avg']:.1f} / {100 * m.loc[v, 'queue_util_max']:.1f}", n.loc[v]]
                for v in order(list(m.index), ["disabled_drop", "disabled_block", "fixed", "adaptive", "adaptive_shed"])]
        md.append("## E. Backpressure under transient overload (`backpressure.csv`)\n")
        md.append(table(["variant", "throughput (ev/s)", "e2e P50 (ms)", "e2e P99 (ms)", "in-engine P99 (ms)", "CRITICAL P99 (ms)",
                         "dropped", "source backlog", "queue util avg/max (%)", "n"], rows) + "\n")

    d = load("worker_scaling.csv")
    if d is not None:
        m, s, n = agg(d, ["scenario"], ["throughput_eps", "e2e_p50_us", "e2e_p95_us", "e2e_p99_us", "workers_avg", "worker_cpu_cores",
                                        "scale_ups", "scale_downs"])
        rows = [[v, pm(m.loc[v, "throughput_eps"], s.loc[v, "throughput_eps"]),
                 pm(m.loc[v, "e2e_p50_us"] / 1e3, s.loc[v, "e2e_p50_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[v, "e2e_p95_us"] / 1e3, s.loc[v, "e2e_p95_us"] / 1e3, "{:.2f}"),
                 pm(m.loc[v, "e2e_p99_us"] / 1e3, s.loc[v, "e2e_p99_us"] / 1e3, "{:.2f}"),
                 pm(m.loc[v, "workers_avg"], s.loc[v, "workers_avg"], "{:.2f}"),
                 pm(m.loc[v, "worker_cpu_cores"], s.loc[v, "worker_cpu_cores"], "{:.2f}"),
                 f"{m.loc[v, 'scale_ups']:.1f} / {m.loc[v, 'scale_downs']:.1f}", n.loc[v]] for v in m.index]
        md.append("## F. Fixed vs adaptive worker pool (`worker_scaling.csv`)\n")
        md.append(table(["variant", "throughput (ev/s)", "P50 (ms)", "P95 (ms)", "P99 (ms)", "avg workers", "worker CPU (cores)",
                         "scale ups/downs", "n"], rows) + "\n")

    d = load("priority_latency.csv")
    if d is not None:
        cls = ["critical", "high", "normal", "low"]
        m, s, n = agg(d, ["load_level", "preset"], [f"{c}_e2e_p99_us" for c in cls] + [f"{c}_e2e_p50_us" for c in cls] + ["dropped_bp", "source_backlog"])
        rows = []
        for k in m.index:
            rows.append([k[0], k[1]] + [pm(m.loc[k, f"{c}_e2e_p50_us"] / 1e3, s.loc[k, f"{c}_e2e_p50_us"] / 1e3, "{:.2f}") + " / "
                                        + pm(m.loc[k, f"{c}_e2e_p99_us"] / 1e3, s.loc[k, f"{c}_e2e_p99_us"] / 1e3, "{:.2f}") for c in cls]
                        + [f"{m.loc[k, 'dropped_bp']:.0f}", f"{m.loc[k, 'source_backlog']:.0f}", n.loc[k]])
        md.append("## G. Per-priority latency, P50 / P99 in ms (`priority_latency.csv`)\n")
        md.append(table(["load", "preset", "CRITICAL", "HIGH", "NORMAL", "LOW", "shed", "source backlog", "n"], rows) + "\n")

    d = load("ablation.csv")
    if d is not None:
        m, s, n = agg(d, ["preset"], ["throughput_eps", "e2e_p95_us", "e2e_p99_us", "critical_e2e_p99_us", "heap_used_peak_mb",
                                      "queue_util_avg", "dropped_bp", "source_backlog", "workers_avg", "worker_cpu_cores"])
        rows = [[p, pm(m.loc[p, "throughput_eps"], s.loc[p, "throughput_eps"]),
                 pm(m.loc[p, "e2e_p95_us"] / 1e3, s.loc[p, "e2e_p95_us"] / 1e3, "{:.1f}"),
                 pm(m.loc[p, "e2e_p99_us"] / 1e3, s.loc[p, "e2e_p99_us"] / 1e3, "{:.1f}"),
                 pm(m.loc[p, "critical_e2e_p99_us"] / 1e3, s.loc[p, "critical_e2e_p99_us"] / 1e3, "{:.2f}"),
                 pm(m.loc[p, "heap_used_peak_mb"], s.loc[p, "heap_used_peak_mb"]),
                 f"{100 * m.loc[p, 'queue_util_avg']:.1f}", f"{m.loc[p, 'dropped_bp']:.0f}", f"{m.loc[p, 'source_backlog']:.0f}",
                 f"{m.loc[p, 'workers_avg']:.2f}", n.loc[p]] for p in order(list(m.index), PRESETS)]
        md.append("## Ablation A–G (`ablation.csv`)\n")
        md.append(table(["preset", "throughput (ev/s)", "P95 (ms)", "P99 (ms)", "CRITICAL P99 (ms)", "peak used heap (MB)",
                         "queue util (%)", "shed", "source backlog", "avg workers", "n"], rows) + "\n")

    d = load("memory.csv")
    if d is not None:
        e = d[d.benchmark == "ablation"]
        if len(e):
            m, s, n = agg(e, ["scenario"], ["heap_idle_baseline_mb", "heap_used_avg_mb", "heap_used_peak_mb", "heap_committed_peak_mb", "gc_count", "gc_time_ms"])
            rows = [[p, pm(m.loc[p, "heap_idle_baseline_mb"], s.loc[p, "heap_idle_baseline_mb"], "{:.1f}"),
                     pm(m.loc[p, "heap_used_avg_mb"], s.loc[p, "heap_used_avg_mb"]), pm(m.loc[p, "heap_used_peak_mb"], s.loc[p, "heap_used_peak_mb"]),
                     pm(m.loc[p, "heap_committed_peak_mb"], s.loc[p, "heap_committed_peak_mb"]),
                     f"{m.loc[p, 'gc_count']:.1f}", f"{m.loc[p, 'gc_time_ms']:.0f}", n.loc[p]] for p in order(list(m.index), PRESETS)]
            md.append("## Memory during the ablation workload (`memory.csv`)\n")
            md.append("Used heap includes uncollected garbage; committed heap is memory reserved by the JVM (`-Xms512m` floor).\n")
            md.append(table(["preset", "idle baseline (MB)", "used avg (MB)", "used peak (MB)", "committed peak (MB)", "GCs", "GC time (ms)", "n"], rows) + "\n")

    d = load("application_accuracy.csv")
    if d is not None:
        m, s, n = agg(d, ["detector_variant"], ["precision", "recall", "f1", "fpr", "fnr", "throughput_eps", "alert_latency_p50_us", "alert_latency_p99_us"])
        rows = [[v, pm(m.loc[v, "precision"], s.loc[v, "precision"], "{:.3f}"), pm(m.loc[v, "recall"], s.loc[v, "recall"], "{:.3f}"),
                 pm(m.loc[v, "f1"], s.loc[v, "f1"], "{:.3f}"), pm(m.loc[v, "fpr"], s.loc[v, "fpr"], "{:.5f}"),
                 pm(m.loc[v, "fnr"], s.loc[v, "fnr"], "{:.3f}"),
                 pm(m.loc[v, "alert_latency_p50_us"], s.loc[v, "alert_latency_p50_us"], "{:.0f}"),
                 pm(m.loc[v, "alert_latency_p99_us"], s.loc[v, "alert_latency_p99_us"], "{:.0f}"), n.loc[v]] for v in m.index]
        md.append("## IoT anomaly detection, synthetic labelled stream (`application_accuracy.csv`)\n")
        md.append(table(["detector", "precision", "recall", "F1", "FPR", "FNR", "alert latency P50 (µs)", "alert latency P99 (µs)", "n"], rows) + "\n")

    d = load("dataset_accuracy.csv")
    if d is not None:
        rows = [[r.dataset, r.detector, "" if pd.isna(r.z_warn) else f"{r.z_warn:g}", int(r.workers),
                 f"{r.precision:.3f}", f"{r.recall:.3f}", f"{r.f1:.3f}", f"{r.far:.4f}" if not pd.isna(r.far) else "n/a",
                 f"{r.segment_recall:.3f}", int(r.false_alarm_runs) if not pd.isna(r.false_alarm_runs) else ""]
                for r in d.itertuples()]
        md.append("## Public datasets SKAB / NAB (`dataset_accuracy.csv`)\n")
        md.append("Point-wise metrics over evaluation rows (training part excluded); FAR = false-alarm rate (FPR), "
                  "segment recall = fraction of labelled segments with ≥ 1 alert. `all_anomalous_reference` = flag every row.\n")
        md.append(table(["dataset", "detector", "z", "workers", "precision", "recall", "F1", "FAR", "segment recall", "false-alarm runs"], rows) + "\n")

    for name, title in [("comparison_lwspe.csv", "LWSPE"), ("comparison_flink.csv", "Apache Flink"), ("comparison_spark.csv", "Spark Structured Streaming")]:
        d = load(name)
        if d is None:
            continue
        key = "scenario" if "scenario" in d.columns else "label"
        m, s, n = agg(d, [key], ["throughput_eps", "e2e_p50_us", "e2e_p99_us", "cpu_cores_used"])
        rows = [[k, pm(m.loc[k, "throughput_eps"], s.loc[k, "throughput_eps"]),
                 pm(m.loc[k, "e2e_p50_us"] / 1e3, s.loc[k, "e2e_p50_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[k, "e2e_p99_us"] / 1e3, s.loc[k, "e2e_p99_us"] / 1e3, "{:.3f}"),
                 pm(m.loc[k, "cpu_cores_used"], s.loc[k, "cpu_cores_used"], "{:.2f}"), n.loc[k]] for k in m.index]
        md.append(f"## Comparison: {title} (`{name}`)\n")
        md.append(f"Latency definition: {d['latency_definition'].iloc[0]}.\n")
        md.append(table(["config (p=parallelism)", "throughput (ev/s)", "P50 (ms)", "P99 (ms)", "process CPU (cores)", "n"], rows) + "\n")

    md.append("## Excluded runs\n")
    md.append("\n".join(f"* {e}" for e in excluded) + "\n" if excluded else "None: every run had a valid measurement window.\n")

    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    with open(a.out, "w", encoding="utf-8") as f:
        f.write("\n".join(md))
    print(f"wrote {a.out}")


if __name__ == "__main__":
    main()
