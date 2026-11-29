package lwspe.benchmark;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.TimeSeriesSample;
import lwspe.engine.scaling.ScalingEvent;
import lwspe.workload.WorkloadConfig;

/**
 * Runs scenarios either in the current JVM or — by default — each in a fresh child JVM
 * ({@code bench.fork=true}). Forking isolates scenarios from each other's JIT profile, heap
 * state and lingering threads, which matters for memory and latency measurements.
 *
 * <p>Besides the summary row returned to the caller, each scenario appends its time series
 * to {@code timeseries_<benchmark>.csv} and its scaling actions to
 * {@code scaling_events_<benchmark>.csv} in the output directory.</p>
 */
public final class ScenarioExecutor {

    private static final Logger LOG = Logger.getLogger(ScenarioExecutor.class.getName());

    private final Config base;
    private final Path outputDir;
    private final boolean fork;
    private final List<String> jvmArgs;

    /**
     * @param base base configuration (defaults + user overrides)
     */
    public ScenarioExecutor(Config base) {
        this.base = base;
        this.outputDir = Path.of(base.getString("bench.outputDir", "results"));
        this.fork = base.getBoolean("bench.fork", true);
        this.jvmArgs = List.of(base.getString("bench.jvmArgs", "-Xmx2g -XX:+UseG1GC").trim().split("\\s+"));
    }

    /** @return the output directory */
    public Path outputDir() {
        return outputDir;
    }

    /** @return the base configuration */
    public Config base() {
        return base;
    }

    /**
     * Runs one scenario.
     *
     * @param benchmark benchmark name
     * @param scenario  scenario name
     * @param run       repetition index
     * @param overrides configuration overrides of this scenario
     * @return the summary row
     * @throws InterruptedException if interrupted
     */
    public BenchmarkResult execute(String benchmark, String scenario, int run, Map<String, String> overrides)
            throws InterruptedException {
        Config c = base.with(overrides);
        WorkloadConfig.fromConfig(c); // validate early, in the parent
        LOG.info(() -> String.format("[%s] scenario '%s' run %d (%s)", benchmark, scenario, run,
                fork ? "forked JVM" : "in-process"));
        BenchmarkResult r = fork ? runForked(c, benchmark, scenario, run) : runInProcess(c, benchmark, scenario, run);
        LOG.info(() -> String.format("[%s] %s run %d: throughput %.0f ev/s, e2e p50 %s us, p99 %s us, processed %s, dropped %s",
                benchmark, scenario, run, r.getDouble("throughput_eps"), r.get("e2e_p50_us"), r.get("e2e_p99_us"),
                r.get("processed"), sum(r, "dropped_bp", "dropped_overflow")));
        return r;
    }

    private static String sum(BenchmarkResult r, String a, String b) {
        return BenchmarkResult.format(r.getDouble(a) + r.getDouble(b));
    }

    private BenchmarkResult runInProcess(Config c, String benchmark, String scenario, int run)
            throws InterruptedException {
        ScenarioRunner.Outcome o = ScenarioRunner.run(c, benchmark, scenario, run);
        writeSideOutputs(outputDir, benchmark, scenario, run, o);
        return o.result();
    }

    private BenchmarkResult runForked(Config c, String benchmark, String scenario, int run)
            throws InterruptedException {
        try {
            Path tmpDir = Files.createDirectories(outputDir.resolve(".tmp"));
            Path cfg = Files.createTempFile(tmpDir, "scenario-", ".properties");
            Path result = Files.createTempFile(tmpDir, "result-", ".csv");
            Files.deleteIfExists(result);
            try (BufferedWriter w = Files.newBufferedWriter(cfg, StandardCharsets.UTF_8)) {
                for (Map.Entry<String, String> e : c.asMap().entrySet()) {
                    w.write(escapeKey(e.getKey()) + "=" + escapeValue(e.getValue()));
                    w.newLine();
                }
            }
            List<String> cmd = new ArrayList<>();
            cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            cmd.addAll(jvmArgs);
            String logLevel = System.getProperty("lwspe.log.level");
            if (logLevel != null) {
                cmd.add("-Dlwspe.log.level=" + logLevel);
            }
            cmd.add("-cp");
            cmd.add(System.getProperty("java.class.path"));
            cmd.add("lwspe.benchmark.ScenarioMain");
            cmd.add("--config=" + cfg.toAbsolutePath());
            cmd.add("--bench.benchmark=" + benchmark);
            cmd.add("--bench.scenario=" + scenario);
            cmd.add("--bench.run=" + run);
            cmd.add("--bench.resultFile=" + result.toAbsolutePath());
            Process p = new ProcessBuilder(cmd).inheritIO().start();
            long timeoutMs = WorkloadConfig.fromConfig(c).profile().totalMillis() + 180_000;
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("Scenario '" + scenario + "' timed out after " + timeoutMs + " ms");
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("Scenario '" + scenario + "' failed in child JVM (exit " + p.exitValue() + ")");
            }
            List<BenchmarkResult> rows = CsvWriter.read(result);
            Files.deleteIfExists(cfg);
            Files.deleteIfExists(result);
            if (rows.size() != 1) {
                throw new IllegalStateException("Scenario '" + scenario + "' produced no result");
            }
            return rows.get(0);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot run forked scenario " + scenario, e);
        }
    }

    private static String escapeKey(String k) {
        return k.replace("\\", "\\\\").replace("=", "\\=").replace(":", "\\:").replace(" ", "\\ ");
    }

    private static String escapeValue(String v) {
        return v.replace("\\", "\\\\");
    }

    /**
     * Appends time series and scaling events of a scenario to the per-benchmark CSV files.
     *
     * @param dir       output directory
     * @param benchmark benchmark
     * @param scenario  scenario
     * @param run       repetition
     * @param o         outcome
     */
    static void writeSideOutputs(Path dir, String benchmark, String scenario, int run, ScenarioRunner.Outcome o) {
        List<String> header = List.of("benchmark", "scenario", "run", "t_ms", "queue_size", "queue_util",
                "bp_state", "workers", "arrival_rate", "processing_rate", "worker_util", "processed", "dropped",
                "throttle_rate", "cpu_util", "heap_used_mb", "heap_committed_mb");
        List<List<String>> rows = new ArrayList<>();
        for (TimeSeriesSample s : o.series()) {
            long t = s.elapsedMillis() - o.seriesOffsetMillis();
            rows.add(List.of(benchmark, scenario, Integer.toString(run), Long.toString(t),
                    Integer.toString(s.queueSize()), f(s.queueUtilization()), s.backpressureState().name(),
                    Integer.toString(s.activeWorkers()), f(s.arrivalRate()), f(s.processingRate()),
                    f(s.workerUtilization()), Long.toString(s.processed()), Long.toString(s.dropped()),
                    f(s.throttleRate()), f(s.cpuUtilization()), f(s.heapUsedBytes() / 1048576.0),
                    f(s.heapCommittedBytes() / 1048576.0)));
        }
        if (!rows.isEmpty()) {
            CsvWriter.appendRows(dir.resolve("timeseries_" + benchmark + ".csv"), header, rows);
        }
        List<List<String>> ev = new ArrayList<>();
        for (ScalingEvent e : o.scalingEvents()) {
            long t = TimeUnit.NANOSECONDS.toMillis(e.nanoTime() - o.engineStartNanos()) - o.seriesOffsetMillis();
            ev.add(List.of(benchmark, scenario, Integer.toString(run), Long.toString(t),
                    Integer.toString(e.fromWorkers()), Integer.toString(e.toWorkers()),
                    f(e.queueUtilization()), f(e.workerUtilization()), e.reason()));
        }
        if (!ev.isEmpty()) {
            CsvWriter.appendRows(dir.resolve("scaling_events_" + benchmark + ".csv"),
                    List.of("benchmark", "scenario", "run", "t_ms", "from", "to", "queue_util", "worker_util", "reason"), ev);
        }
    }

    private static String f(double d) {
        return BenchmarkResult.format(d);
    }

    /**
     * Fails fast on a misconfigured benchmark list.
     *
     * @param name  key
     * @param value parsed list
     */
    static void requireNonEmpty(String name, List<?> value) {
        if (value == null || value.isEmpty()) {
            throw new ConfigurationException(name + " must not be empty");
        }
    }
}
