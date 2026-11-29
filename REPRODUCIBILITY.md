# Reproducibility

## Requirements

| Component | Version used for the reported results | Notes |
|---|---|---|
| JDK | OpenJDK 17.0.17 (Microsoft build) | any JDK ≥ 17 |
| Maven | 3.8.5 | any 3.6+ |
| Python | 3.14 with matplotlib 3.10, pandas 2.3, numpy | plotting only |
| OS | Windows 11 (10.0.26200) | Linux/macOS work identically (bash scripts) |
| CPU | AMD Ryzen 9 5900HX, 8 cores / 16 threads | laptop; frequency scaling enabled |
| RAM | 16 GB (15.4 GB visible) | |

`results/environment.properties` is rewritten by every benchmark invocation with the exact
hardware, OS, JVM and configuration of that run.

## Step by step

```bash
# 1. build and test (81 unit tests + 11 integration tests)
mvn -B verify

# 2. optional: public datasets (SKAB, NAB) at pinned commits
scripts/download_datasets.sh            # Windows: powershell -File scripts\download_datasets.ps1

# 3. everything (≈ 1.5 h with defaults: 3 repetitions, 3 s warm-up, 10 s measurement)
scripts/run_all.sh                      # Windows: scripts\run_benchmark.ps1 all

# 3'. or a quick end-to-end check (≈ 30 min, 1 repetition, shorter runs)
scripts/run_validation.sh               # Windows: scripts\run_validation.ps1

# 4. figures from the CSVs
python scripts/plot_results.py --results results --figures figures

# 5. optional: Flink / Spark comparison (downloads their dependencies via Maven)
scripts/run_comparison.sh
```

## Sources of randomness and how they are controlled

* **Synthetic data**: fully determined by `workload.seed` (default 42) and the device
  partitioning. Repetition *r* uses `seed + r` (`bench.varySeed=true`); set
  `bench.varySeed=false` to repeat the identical stream.
* **Thread scheduling, JIT, GC, CPU frequency**: not controllable; this is why every
  scenario runs in a fresh JVM, has a warm-up, is repeated, and plots show mean ± std.
* **Probabilistic load shedding** uses `ThreadLocalRandom` (not seeded): which individual
  events are shed varies, the shed fraction does not.
* **Public datasets**: downloaded from fixed commits (SKAB `b2c0d46c…`, NAB `ea702d75…`,
  recorded in `datasets/SOURCES.txt`).

## Recommendations for publication-grade runs

* Close other applications; plug in laptops and use a "high performance" power plan.
* Prefer Linux with a fixed CPU frequency governor (`performance`) if available.
* Use ≥ 5 repetitions and ≥ 30 s measurement (`--bench.repetitions=5 --bench.durationSec=30`)
  or the manuscript protocol (`--config=config/paper-protocol.properties`).
* Report mean ± std (or confidence intervals) from the CSVs, not single runs.
* Keep `results/environment.properties` with the results.

## Artifact layout

```
pom.xml, VERSION, LICENSE          build, version (0.1.0-research-prototype), licence
src/main/java/lwspe/...            engine, application, workload, benchmark, dataset
src/main/resources/application.properties   all configuration keys with defaults
src/test/java/...                  unit tests (*Test) and integration tests (*IT)
config/                            ready-made configuration profiles
scripts/                           build/run/plot/download scripts (bash + PowerShell)
comparison/                        Flink and Spark adapters (separate Maven projects)
results/                           CSV output (git-ignored; regenerate)
figures/                           plots (git-ignored; regenerate)
docs/                              paper-consistency notes and measured results summary
```
