package lwspe.benchmark;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

import lwspe.engine.config.Config;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.workload.RateProfile;

/**
 * Base class of all benchmarks: repetitions, CSV output, memory rows and capacity
 * calibration.
 *
 * <p><b>Calibration.</b> Overload experiments are specified relative to the measured
 * capacity of a reference configuration (e.g. "1.4 × capacity of B"), so they remain
 * meaningful on different hardware. Capacity is measured by running the reference
 * configuration unthrottled; the measured value is written to {@code calibration.csv} and
 * repeated in every row that depends on it ({@code calibrated_capacity_eps}).</p>
 */
public abstract class Benchmark {

    private static final Logger LOG = Logger.getLogger(Benchmark.class.getName());
    private static final Map<String, Double> CAPACITY_CACHE = new HashMap<>();

    protected final ScenarioExecutor exec;
    protected final Config base;
    protected final int repetitions;
    protected final int workers;
    protected final int cost;
    protected final double warmupSec;
    protected final double durationSec;
    protected final String mix;
    private final List<BenchmarkResult> results = new ArrayList<>();

    /**
     * @param exec scenario executor
     */
    protected Benchmark(ScenarioExecutor exec) {
        this.exec = exec;
        this.base = exec.base();
        this.repetitions = base.getInt("bench.repetitions", 1);
        this.workers = base.getInt("bench.workers", 4);
        this.cost = base.getInt("bench.cost", 20_000);
        this.warmupSec = base.getDouble("bench.warmupSec", 3);
        this.durationSec = base.getDouble("bench.durationSec", 10);
        this.mix = base.getString("bench.priorityMix", "CRITICAL:0.05,HIGH:0.15,NORMAL:0.6,LOW:0.2");
    }

    /** @return benchmark name (used in file names and rows) */
    public abstract String name();

    /** @return CSV file name of the summary rows */
    public abstract String csvFile();

    /**
     * Defines and runs the scenarios (via {@link #runScenario}).
     *
     * @throws InterruptedException if interrupted
     */
    protected abstract void runScenarios() throws InterruptedException;

    /**
     * Runs the benchmark.
     *
     * @return all summary rows
     * @throws InterruptedException if interrupted
     */
    public final List<BenchmarkResult> run() throws InterruptedException {
        LOG.info(() -> "=== Benchmark " + name() + " -> " + exec.outputDir().resolve(csvFile()) + " ===");
        runScenarios();
        return List.copyOf(results);
    }

    /**
     * Runs a scenario {@code repetitions} times and records the rows.
     *
     * @param scenario  scenario name
     * @param overrides configuration overrides
     * @param extra     additional columns appended to each row
     * @return the rows
     * @throws InterruptedException if interrupted
     */
    protected List<BenchmarkResult> runScenario(String scenario, Map<String, String> overrides,
                                                Map<String, ?> extra) throws InterruptedException {
        List<BenchmarkResult> rows = new ArrayList<>();
        for (int rep = 0; rep < repetitions; rep++) {
            Map<String, String> o = new LinkedHashMap<>(overrides);
            if (base.getBoolean("bench.varySeed", true)) {
                o.put("workload.seed", Long.toString(base.getLong("workload.seed", 42) + rep));
            }
            BenchmarkResult r = exec.execute(name(), scenario, rep, o);
            r.putAll(extra);
            CsvWriter.append(exec.outputDir().resolve(csvFile()), r);
            CsvWriter.append(exec.outputDir().resolve("memory.csv"), memoryRow(r));
            rows.add(r);
            results.add(r);
        }
        return rows;
    }

    private static BenchmarkResult memoryRow(BenchmarkResult r) {
        BenchmarkResult m = new BenchmarkResult();
        for (String k : List.of("timestamp", "benchmark", "scenario", "run", "worker_mode", "workers_fixed",
                "workers_max", "queue_type", "queue_capacity", "bp_mode", "payload_bytes", "target_rate_eps",
                "throughput_eps", "workers_avg", "heap_idle_baseline_mb", "heap_used_avg_mb", "heap_used_peak_mb",
                "heap_committed_peak_mb", "heap_max_mb", "nonheap_used_mb", "gc_count", "gc_time_ms")) {
            m.put(k, r.get(k));
        }
        return m;
    }

    /**
     * Common overrides: warm-up/duration, operator cost and priority mix.
     *
     * @param rate     constant offered rate (0 = unthrottled)
     * @param opCost   operator cost iterations
     * @param priority priority mix
     * @return overrides
     */
    protected Map<String, String> workload(double rate, int opCost, String priority) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("workload.rateProfile", "");
        m.put("workload.rate", fmt(rate));
        m.put("workload.warmupSec", fmt(warmupSec));
        m.put("workload.durationSec", fmt(durationSec));
        m.put("workload.operatorCostIterations", Integer.toString(opCost));
        m.put("workload.priorityDistribution", priority);
        return m;
    }

    /**
     * Overrides for a phased profile: the warm-up phase runs at {@code warmupRate}, followed
     * by the measured phases given as (fraction of duration, rate) pairs.
     *
     * @param warmupRate rate during warm-up
     * @param phases     pairs {fraction, rate}
     * @param opCost     operator cost
     * @param priority   priority mix
     * @return overrides
     */
    protected Map<String, String> phased(double warmupRate, double[][] phases, int opCost, String priority) {
        List<RateProfile.Phase> list = new ArrayList<>();
        list.add(new RateProfile.Phase(warmupRate, Math.round(warmupSec * 1000)));
        for (double[] p : phases) {
            list.add(new RateProfile.Phase(p[1], Math.max(1, Math.round(p[0] * durationSec * 1000))));
        }
        Map<String, String> m = new LinkedHashMap<>();
        m.put("workload.rateProfile", new RateProfile(list).toString());
        m.put("workload.warmupSec", fmt(warmupSec));
        m.put("workload.operatorCostIterations", Integer.toString(opCost));
        m.put("workload.priorityDistribution", priority);
        return m;
    }

    /**
     * Measures the unthrottled throughput of a preset (cached per preset/cost/workers).
     *
     * @param preset preset id
     * @param opCost operator cost
     * @param n      worker count
     * @return events/s
     * @throws InterruptedException if interrupted
     */
    protected double capacity(String preset, int opCost, int n) throws InterruptedException {
        String key = preset + "/" + opCost + "/" + n;
        Double cached = CAPACITY_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, String> o = new LinkedHashMap<>(EnginePresets.of(preset, n));
        o.put("workload.rateProfile", "");
        o.put("workload.rate", "0");
        o.put("workload.warmupSec", fmt(base.getDouble("bench.calibration.warmupSec", 2)));
        o.put("workload.durationSec", fmt(base.getDouble("bench.calibration.durationSec", 4)));
        o.put("workload.operatorCostIterations", Integer.toString(opCost));
        o.put("workload.priorityDistribution", "NORMAL:1.0");
        o.put("engine.metrics.latencySampleEvery", "100");
        BenchmarkResult r = exec.execute("calibration", preset + "_cost" + opCost + "_w" + n, 0, o);
        r.put("calibrated_for", name());
        CsvWriter.append(exec.outputDir().resolve("calibration.csv"), r);
        double cap = r.getDouble("throughput_eps");
        if (!(cap > 0)) {
            throw new IllegalStateException("Calibration of " + preset + " measured no throughput");
        }
        LOG.info(() -> String.format(Locale.ROOT, "Calibrated capacity of %s (cost %d, %d workers): %.0f events/s",
                preset, opCost, n, cap));
        CAPACITY_CACHE.put(key, cap);
        return cap;
    }

    /**
     * @param a first map
     * @param b second map (wins on conflicts)
     * @return merged copy
     */
    protected static Map<String, String> merge(Map<String, String> a, Map<String, String> b) {
        Map<String, String> m = new LinkedHashMap<>(a);
        m.putAll(b);
        return m;
    }

    /**
     * @param v number
     * @return locale-independent text
     */
    protected static String fmt(double v) {
        return BenchmarkResult.format(v);
    }

    /** @return output directory */
    protected Path outputDir() {
        return exec.outputDir();
    }
}
