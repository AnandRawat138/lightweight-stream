#!/usr/bin/env python3
"""Publication figures for LWSPE, generated ONLY from benchmark CSV files.

Usage:  python scripts/plot_results.py [--results results] [--figures figures]

Every figure is written as PDF (vector, for the manuscript) and PNG (preview), and the
aggregated values actually plotted are written next to it as <figure>.csv (the
"table view"), so every plotted number can be traced back to measured rows.
Repetitions are aggregated as mean +/- sample standard deviation (error bars).
Missing CSV files are skipped with a message; nothing is ever synthesised.

Design rules: one y-axis per panel (measures of different scale go to separate
panels), fixed colour per configuration across all figures, markers as a second
encoding (print / colour-vision deficiency), recessive grid, Elsevier column widths.
"""
import argparse
import os
import sys

try:
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    import numpy as np
    import pandas as pd
except ImportError as exc:  # pragma: no cover
    sys.exit(f"plot_results.py needs matplotlib, numpy and pandas: {exc}")

# Elsevier: single column 90 mm, 1.5 column 140 mm, double column 190 mm
SINGLE, ONE_HALF, DOUBLE = 3.54, 5.51, 7.48

# Validated categorical palette (fixed order, never cycled) - see dataviz reference palette
SLOTS = ["#2a78d6", "#eb6834", "#1baf7a", "#eda100", "#e87ba4", "#008300", "#4a3aa7", "#e34948"]
MARKERS = ["o", "s", "^", "D", "v", "P", "X", "*"]
INK, INK2, GRID = "#0b0b0b", "#52514e", "#d9d8d4"

# Fixed identity -> slot mapping so a configuration has the same colour everywhere.
PRESET_ORDER = ["A_base", "B_multithread", "C_fixed_bp", "D_adaptive_bp", "E_adaptive_scaling", "F_priority", "G_full"]
PRESET_LABEL = {"A_base": "A base (1 thread)", "B_multithread": "B multi-thread", "C_fixed_bp": "C + fixed BP",
                "D_adaptive_bp": "D + adaptive BP", "E_adaptive_scaling": "E + adaptive scaling",
                "F_priority": "F + priority", "G_full": "G full (proposed)"}
PRESET_SHORT = {k: k.split("_")[0] for k in PRESET_ORDER}
PRIORITIES = ["critical", "high", "normal", "low"]
BP_VARIANTS = ["disabled_drop", "disabled_block", "fixed", "adaptive", "adaptive_shed"]
BP_LABEL = {"disabled_drop": "disabled (tail drop)", "disabled_block": "disabled (block)",
            "fixed": "fixed watermarks", "adaptive": "adaptive (pacing)", "adaptive_shed": "adaptive (shedding)"}
STATES = ["NORMAL", "WARNING", "THROTTLED", "CRITICAL"]


def style(i):
    return dict(color=SLOTS[i % len(SLOTS)], marker=MARKERS[i % len(MARKERS)])


def setup():
    plt.rcParams.update({
        "font.family": "serif", "font.serif": ["Times New Roman", "Times", "DejaVu Serif"],
        "font.size": 8, "axes.titlesize": 8, "axes.labelsize": 8, "legend.fontsize": 7,
        "xtick.labelsize": 7, "ytick.labelsize": 7, "axes.linewidth": 0.6,
        "axes.edgecolor": INK2, "axes.labelcolor": INK, "xtick.color": INK2, "ytick.color": INK2,
        "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.5, "axes.axisbelow": True,
        "axes.spines.top": False, "axes.spines.right": False, "lines.linewidth": 1.4,
        "lines.markersize": 4, "legend.frameon": False, "savefig.dpi": 300,
        "savefig.bbox": "tight", "pdf.fonttype": 42, "ps.fonttype": 42,
    })


class Plotter:
    def __init__(self, results, figures):
        self.results, self.figures = results, figures
        os.makedirs(figures, exist_ok=True)
        self.made = []

    def load(self, name):
        path = os.path.join(self.results, name)
        if not os.path.exists(path):
            print(f"  skip: {path} not found")
            return None
        df = pd.read_csv(path)
        # Drop runs with an invalid measurement window (> 5 % off, e.g. system suspend).
        if "measured_wall_s" in df and "measured_s" in df:
            bad = (df["measured_wall_s"] / df["measured_s"] - 1).abs() > 0.05
            if bad.any():
                print(f"  excluded {int(bad.sum())} run(s) of {name} with an invalid measurement window")
            df = df[~bad]
        return df if len(df) else None

    def save(self, fig, name, table):
        for ext in ("pdf", "png"):
            fig.savefig(os.path.join(self.figures, f"{name}.{ext}"))
        plt.close(fig)
        if table is not None:
            table.to_csv(os.path.join(self.figures, f"{name}.csv"), index=False)
        self.made.append(name)
        print(f"  wrote figures/{name}.pdf/.png/.csv")


def agg(df, keys, cols):
    """Mean and sample std over repetitions."""
    g = df.groupby(keys, sort=False)[cols]
    m = g.mean().add_suffix("_mean")
    s = g.std(ddof=1).fillna(0).add_suffix("_std")
    n = g.size().rename("runs")
    return pd.concat([m, s, n], axis=1).reset_index()


def presets_in(df, col="preset"):
    return [p for p in PRESET_ORDER if p in set(df[col])]


# ---------------------------------------------------------------------------------- figures

def fig_scalability(p):
    df = p.load("scalability.csv")
    if df is None:
        return
    df["cost"] = df["operator_cost_iter"]
    a = agg(df, ["cost", "threads"], ["throughput_eps", "proc_p50_us"])
    costs = sorted(a["cost"].unique())
    fig, axes = plt.subplots(1, len(costs), figsize=(DOUBLE if len(costs) > 1 else SINGLE, 2.3))
    axes = np.atleast_1d(axes)
    for ax, c in zip(axes, costs):
        d = a[a["cost"] == c].sort_values("threads")
        ax.errorbar(d["threads"], d["throughput_eps_mean"] / 1e3, yerr=d["throughput_eps_std"] / 1e3,
                    capsize=2, **style(0), label="measured")
        base = d["throughput_eps_mean"].iloc[0] / d["threads"].iloc[0]
        ax.plot(d["threads"], base * d["threads"] / 1e3, ls="--", lw=0.8, color=INK2, label="linear from 1 thread")
        ax.set_xscale("log", base=2)
        ax.set_xticks(d["threads"])
        ax.set_xticklabels(d["threads"])
        per = d["proc_p50_us_mean"].median()
        ax.set_title(f"operator cost {c} iterations (~{per:.1f} µs/event)" if c else "no operator cost (engine overhead)")
        ax.set_xlabel("worker threads")
        ax.set_ylabel("throughput (k events/s)")
        ax.legend(loc="upper left")
    p.save(fig, "fig01_throughput_vs_threads", a)


def fig_latency_vs_rate(p):
    df = p.load("latency.csv")
    if df is None:
        return
    a = agg(df, ["preset", "load_factor"], ["target_rate_eps", "e2e_p50_us", "e2e_p95_us", "e2e_p99_us", "e2e_mean_us"])
    fig, axes = plt.subplots(1, 3, figsize=(DOUBLE, 2.2), sharey=True)
    for ax, (col, title) in zip(axes, [("e2e_p50_us", "P50"), ("e2e_p95_us", "P95"), ("e2e_p99_us", "P99")]):
        for pr in presets_in(a):
            d = a[a["preset"] == pr].sort_values("target_rate_eps_mean")
            ax.errorbar(d["target_rate_eps_mean"] / 1e3, d[col + "_mean"], yerr=d[col + "_std"], capsize=2,
                        label=PRESET_LABEL[pr], **style(PRESET_ORDER.index(pr)))
        ax.set_yscale("log")
        ax.set_title(f"end-to-end latency {title}")
        ax.set_xlabel("offered load (k events/s)")
    axes[0].set_ylabel("latency (µs, log scale)")
    axes[0].legend(loc="upper left")
    p.save(fig, "fig02_latency_vs_event_rate", a)


def fig_stress(p):
    df = p.load("stress_test.csv")
    if df is None:
        return
    a = agg(df, ["preset", "offered_level_eps"], ["throughput_eps", "e2e_p95_us", "e2e_p99_us", "queue_util_avg",
                                                  "dropped_bp", "source_backlog", "critical_e2e_p99_us"])
    order = presets_in(a)

    def lines(ax, col, scale=1.0):
        for pr in order:
            d = a[a["preset"] == pr].sort_values("offered_level_eps")
            ax.errorbar(d["offered_level_eps"] / 1e3, d[col + "_mean"] * scale, yerr=d[col + "_std"] * scale,
                        capsize=2, label=PRESET_LABEL[pr], **style(PRESET_ORDER.index(pr)))
        ax.set_xlabel("offered load (k events/s)")

    # Fig 3: P95 / P99 under load
    fig, axes = plt.subplots(1, 2, figsize=(DOUBLE * 0.75, 2.3), sharey=True)
    for ax, (col, t) in zip(axes, [("e2e_p95_us", "P95"), ("e2e_p99_us", "P99")]):
        lines(ax, col, 1e-3)
        ax.set_yscale("log")
        ax.set_title(f"end-to-end latency {t} under increasing load")
    axes[0].set_ylabel("latency (ms, log scale)")
    axes[0].legend(loc="upper left")
    p.save(fig, "fig03_p95_p99_under_load", a)

    # Fig 4: throughput under stress
    fig, ax = plt.subplots(figsize=(SINGLE, 2.4))
    lines(ax, "throughput_eps", 1e-3)
    lim = a["offered_level_eps"].max() / 1e3
    ax.plot([0, lim], [0, lim], ls="--", lw=0.8, color=INK2, label="throughput = offered")
    ax.set_ylabel("achieved throughput (k events/s)")
    ax.set_title("throughput under stress")
    ax.legend(loc="upper left")
    p.save(fig, "fig04_throughput_under_stress", a)

    # Fig 5: queue utilisation under stress
    fig, ax = plt.subplots(figsize=(SINGLE, 2.4))
    lines(ax, "queue_util_avg", 100)
    ax.set_ylabel("mean queue utilisation (%)")
    ax.set_title("queue utilisation under stress")
    ax.legend(loc="upper left")
    p.save(fig, "fig05_queue_utilisation_under_stress", a)


def fig_worker_scaling(p):
    ts = p.load("timeseries_worker_scaling.csv")
    sm = p.load("worker_scaling.csv")
    if ts is None:
        return
    ts = ts[ts["run"] == 0]
    scen = list(dict.fromkeys(ts["scenario"]))
    fig, axes = plt.subplots(2, 1, figsize=(SINGLE * 1.5, 3.4), sharex=True,
                             gridspec_kw={"height_ratios": [1, 1.2]})
    for i, s in enumerate(scen):
        d = ts[ts["scenario"] == s]
        st = style(i)
        axes[0].plot(d["t_ms"] / 1e3, d["arrival_rate"] / 1e3, color=st["color"], lw=1.0, label=s)
        axes[1].step(d["t_ms"] / 1e3, d["workers"], where="post", color=st["color"], lw=1.4, label=s)
    axes[0].set_ylabel("offered load\n(k events/s)")
    axes[0].set_title("load profile (measured arrival rate)")
    axes[1].set_ylabel("active workers")
    axes[1].set_xlabel("time since load start (s)")
    axes[1].set_title("active worker count over time")
    axes[1].legend(loc="center right")
    axes[1].yaxis.get_major_locator().set_params(integer=True)
    p.save(fig, "fig06_worker_count_over_time",
           ts[["scenario", "t_ms", "arrival_rate", "workers", "worker_util", "queue_util"]])
    if sm is not None:
        a = agg(sm, ["scenario"], ["throughput_eps", "e2e_p50_us", "e2e_p99_us", "workers_avg", "worker_cpu_cores", "cpu_cores_used"])
        a.to_csv(os.path.join(p.figures, "tab_worker_scaling_summary.csv"), index=False)


def fig_backpressure_timeline(p):
    ts = p.load("timeseries_backpressure.csv")
    if ts is None:
        return
    ts = ts[ts["run"] == 0]
    variants = [v for v in BP_VARIANTS if v in set(ts["scenario"])]
    fig, axes = plt.subplots(2, 1, figsize=(DOUBLE * 0.75, 3.6), sharex=True, gridspec_kw={"height_ratios": [1.3, 1]})
    for i, v in enumerate(variants):
        d = ts[ts["scenario"] == v]
        axes[0].plot(d["t_ms"] / 1e3, d["queue_util"] * 100, color=SLOTS[i], lw=1.1, label=BP_LABEL[v])
    axes[0].set_ylabel("queue utilisation (%)")
    axes[0].set_title("queue occupancy during a transient overload")
    axes[0].legend(loc="upper left", bbox_to_anchor=(1.01, 1.0))
    ad = [v for v in variants if v.startswith("adaptive") or v == "fixed"]
    for j, v in enumerate(ad):
        d = ts[ts["scenario"] == v]
        code = d["bp_state"].map({s: k for k, s in enumerate(STATES)})
        axes[1].step(d["t_ms"] / 1e3, code + 0.06 * (j - 1), where="post", lw=1.3,
                     color=SLOTS[variants.index(v)], label=BP_LABEL[v])
    axes[1].set_yticks(range(len(STATES)))
    axes[1].set_yticklabels(STATES)
    axes[1].set_ylim(-0.4, len(STATES) - 0.6)
    axes[1].set_xlabel("time since load start (s)")
    axes[1].set_title("backpressure controller state")
    axes[1].legend(loc="upper left", bbox_to_anchor=(1.01, 1.0))
    p.save(fig, "fig07_backpressure_state_over_time", ts[["scenario", "t_ms", "queue_util", "bp_state", "dropped", "throttle_rate"]])

    bp = p.load("backpressure.csv")
    if bp is not None:
        a = agg(bp, ["variant"], ["throughput_eps", "e2e_p50_us", "e2e_p99_us", "in_engine_p99_us", "critical_e2e_p99_us",
                                  "dropped_bp", "dropped_overflow", "source_backlog", "queue_util_avg", "queue_util_max"])
        a.to_csv(os.path.join(p.figures, "tab_backpressure_summary.csv"), index=False)
        a["variant"] = pd.Categorical(a["variant"], [v for v in BP_VARIANTS if v in set(a["variant"])], ordered=True)
        a = a.sort_values("variant")
        fig, axes = plt.subplots(1, 3, figsize=(DOUBLE, 2.2))
        x = np.arange(len(a))
        cols = [SLOTS[BP_VARIANTS.index(v)] for v in a["variant"]]
        for ax, (col, t, sc) in zip(axes, [("e2e_p99_us", "end-to-end P99 (ms)", 1e-3),
                                           ("throughput_eps", "throughput (k events/s)", 1e-3),
                                           ("dropped", "dropped + unsent (k events)", 1e-3)]):
            if col == "dropped":
                vals = (a["dropped_bp_mean"] + a["dropped_overflow_mean"] + a["source_backlog_mean"]) * sc
                err = None
            else:
                vals, err = a[col + "_mean"] * sc, a[col + "_std"] * sc
            ax.bar(x, vals, yerr=err, color=cols, width=0.7, capsize=2, edgecolor="white", linewidth=0.8)
            ax.set_xticks(x)
            ax.set_xticklabels([BP_LABEL[v].replace(" (", "\n(") for v in a["variant"]], fontsize=6)
            ax.set_title(t)
        p.save(fig, "fig07b_backpressure_comparison", a)


def fig_ablation(p):
    df = p.load("ablation.csv")
    if df is None:
        return
    a = agg(df, ["preset"], ["throughput_eps", "e2e_p95_us", "e2e_p99_us", "critical_e2e_p99_us", "heap_used_peak_mb",
                             "queue_util_avg", "dropped_bp", "workers_avg", "worker_cpu_cores"])
    order = presets_in(a)
    a["preset"] = pd.Categorical(a["preset"], order, ordered=True)
    a = a.sort_values("preset")
    panels = [("throughput_eps", "throughput (k events/s)", 1e-3, False),
              ("e2e_p95_us", "end-to-end P95 (ms, log)", 1e-3, True),
              ("e2e_p99_us", "end-to-end P99 (ms, log)", 1e-3, True),
              ("critical_e2e_p99_us", "CRITICAL-class P99 (ms, log)", 1e-3, True),
              ("heap_used_peak_mb", "peak used heap (MB)", 1, False),
              ("queue_util_avg", "mean queue utilisation (%)", 100, False)]
    fig, axes = plt.subplots(2, 3, figsize=(DOUBLE, 3.9))
    x = np.arange(len(a))
    cols = [SLOTS[PRESET_ORDER.index(pr)] for pr in a["preset"]]
    for ax, (col, t, sc, log) in zip(axes.flat, panels):
        ax.bar(x, a[col + "_mean"] * sc, yerr=a[col + "_std"] * sc, color=cols, width=0.72, capsize=2,
               edgecolor="white", linewidth=0.8)
        if log:
            ax.set_yscale("log")
        ax.set_xticks(x)
        ax.set_xticklabels([PRESET_SHORT[pr] for pr in a["preset"]])
        ax.set_title(t)
    handles = [plt.Rectangle((0, 0), 1, 1, color=SLOTS[PRESET_ORDER.index(pr)]) for pr in a["preset"]]
    fig.legend(handles, [PRESET_LABEL[pr] for pr in a["preset"]], loc="lower center", ncol=4, bbox_to_anchor=(0.5, -0.06))
    fig.tight_layout()
    p.save(fig, "fig08_ablation_comparison", a)


def fig_accuracy(p):
    df = p.load("application_accuracy.csv")
    if df is not None:
        a = agg(df, ["detector_variant"], ["precision", "recall", "f1", "fpr", "alert_latency_p50_us", "alert_latency_p99_us"])
        fig, ax = plt.subplots(figsize=(DOUBLE * 0.75, 2.4))
        x = np.arange(len(a))
        w = 0.26
        for k, (col, lab) in enumerate([("precision", "precision"), ("recall", "recall"), ("f1", "F1")]):
            ax.bar(x + (k - 1) * w, a[col + "_mean"], yerr=a[col + "_std"], width=w, color=SLOTS[k], capsize=1.5,
                   label=lab, edgecolor="white", linewidth=0.6)
        ax.set_xticks(x)
        ax.set_xticklabels([v.replace("_", "\n", 1) for v in a["detector_variant"]], fontsize=6.5)
        ax.set_ylim(0, 1.05)
        ax.set_ylabel("score")
        ax.set_title("IoT anomaly detection on the labelled synthetic stream (point-wise)")
        ax.legend(loc="upper left", ncol=3)
        p.save(fig, "fig09_iot_precision_recall_f1", a)

    ds = p.load("dataset_accuracy.csv")
    if ds is not None:
        ref = ds[ds["detector"] == "all_anomalous_reference"]
        d = ds[(ds["detector"] != "all_anomalous_reference") & (ds["workers"] == ds[ds["workers"] > 0]["workers"].min())].copy()
        d["label"] = d.apply(lambda r: r["detector"] + ("" if pd.isna(r["z_warn"]) else f"\nz={r['z_warn']:g}"), axis=1)
        groups = list(dict.fromkeys(d["dataset"]))
        fig, axes = plt.subplots(1, len(groups), figsize=(DOUBLE, 2.4), sharey=True)
        axes = np.atleast_1d(axes)
        for ax, g in zip(axes, groups):
            e = d[d["dataset"] == g]
            x = np.arange(len(e))
            w = 0.2
            for k, col in enumerate(["precision", "recall", "f1", "segment_recall"]):
                ax.bar(x + (k - 1.5) * w, e[col], width=w, color=SLOTS[k], edgecolor="white", linewidth=0.5,
                       label={"f1": "F1", "segment_recall": "segment recall"}.get(col, col))
            r = ref[ref["dataset"] == g]
            if len(r):
                ax.axhline(float(r["f1"].iloc[0]), ls="--", lw=0.8, color=INK2,
                           label="F1 of 'flag every row'")
            ax.set_xticks(x)
            ax.set_xticklabels(e["label"], fontsize=6)
            ax.set_ylim(0, 1.05)
            ax.set_title(f"{g} (public labelled data, single worker)")
        axes[0].set_ylabel("score")
        h, l = axes[0].get_legend_handles_labels()
        fig.legend(h, l, loc="lower center", ncol=5, bbox_to_anchor=(0.5, -0.08))
        p.save(fig, "fig09b_public_dataset_accuracy", ds)


def fig_memory(p):
    df = p.load("memory.csv")
    if df is None:
        return
    d = df[df["benchmark"] == "ablation"].copy()
    if d.empty:
        d = df.copy()
    d["preset"] = d["scenario"]
    a = agg(d, ["preset"], ["heap_idle_baseline_mb", "heap_used_avg_mb", "heap_used_peak_mb", "heap_committed_peak_mb"])
    order = [x for x in PRESET_ORDER if x in set(a["preset"])] or list(a["preset"])
    a["preset"] = pd.Categorical(a["preset"], order, ordered=True)
    a = a.sort_values("preset")
    fig, ax = plt.subplots(figsize=(DOUBLE * 0.75, 2.4))
    x = np.arange(len(a))
    w = 0.2
    for k, (col, lab) in enumerate([("heap_idle_baseline_mb", "idle baseline (after GC)"),
                                    ("heap_used_avg_mb", "used heap, mean"),
                                    ("heap_used_peak_mb", "used heap, peak"),
                                    ("heap_committed_peak_mb", "committed heap (JVM-allocated), peak")]):
        ax.bar(x + (k - 1.5) * w, a[col + "_mean"], yerr=a[col + "_std"], width=w, color=SLOTS[k], capsize=1.5,
               label=lab, edgecolor="white", linewidth=0.5)
    ax.set_xticks(x)
    ax.set_xticklabels([PRESET_SHORT.get(v, v) for v in a["preset"]])
    ax.set_ylabel("MB")
    ax.set_title("JVM heap during the ablation workload")
    ax.legend(loc="upper left", ncol=2)
    p.save(fig, "fig10_memory_comparison", a)


def fig_priority(p):
    df = p.load("priority_latency.csv")
    if df is None:
        return
    cols = [f"{c}_e2e_p99_us" for c in PRIORITIES] + [f"{c}_e2e_p50_us" for c in PRIORITIES]
    a = agg(df, ["load_level", "preset"], cols + ["dropped_bp", "throughput_eps"])
    levels = [l for l in ["normal", "overload"] if l in set(a["load_level"])]
    fig, axes = plt.subplots(1, len(levels), figsize=(DOUBLE * 0.8, 2.4), sharey=True)
    axes = np.atleast_1d(axes)
    for ax, lvl in zip(axes, levels):
        e = a[a["load_level"] == lvl]
        order = presets_in(e)
        x = np.arange(len(PRIORITIES))
        w = 0.8 / max(1, len(order))
        for k, pr in enumerate(order):
            row = e[e["preset"] == pr].iloc[0]
            ax.bar(x + (k - (len(order) - 1) / 2) * w, [row[f"{c}_e2e_p99_us_mean"] / 1e3 for c in PRIORITIES],
                   yerr=[row[f"{c}_e2e_p99_us_std"] / 1e3 for c in PRIORITIES], width=w, capsize=1.5,
                   color=SLOTS[PRESET_ORDER.index(pr)], label=PRESET_LABEL[pr], edgecolor="white", linewidth=0.5)
        ax.set_yscale("log")
        ax.set_xticks(x)
        ax.set_xticklabels([c.upper() for c in PRIORITIES])
        ax.set_title(f"P99 end-to-end latency per class, {lvl} load")
    axes[0].set_ylabel("latency (ms, log scale)")
    axes[0].legend(loc="upper left")
    p.save(fig, "fig11_priority_latency", a)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--results", default="results")
    ap.add_argument("--figures", default="figures")
    args = ap.parse_args()
    setup()
    p = Plotter(args.results, args.figures)
    for f in (fig_scalability, fig_latency_vs_rate, fig_stress, fig_worker_scaling, fig_backpressure_timeline,
              fig_ablation, fig_accuracy, fig_memory, fig_priority):
        print(f"{f.__name__}:")
        try:
            f(p)
        except Exception as exc:  # keep going; report clearly
            print(f"  FAILED: {type(exc).__name__}: {exc}")
    print(f"{len(p.made)} figures written to {args.figures}/")


if __name__ == "__main__":
    main()
