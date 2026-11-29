package lwspe.benchmark;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Logger;

import lwspe.dataset.DatasetBenchmark;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;

/**
 * Entry point of the benchmark framework. Every benchmark writes machine-readable CSV files
 * into {@code bench.outputDir} (default {@code results/}); all values are measured, none
 * are derived from assumptions.
 */
public final class BenchmarkRunner {

    private static final Logger LOG = Logger.getLogger(BenchmarkRunner.class.getName());

    /** Benchmark factories by command name, in the order used by {@code all}. */
    public static final Map<String, Function<ScenarioExecutor, Benchmark>> BENCHMARKS = new LinkedHashMap<>();

    static {
        BENCHMARKS.put("throughput", ThroughputBenchmark::new);
        BENCHMARKS.put("latency", LatencyBenchmark::new);
        BENCHMARKS.put("scalability", ScalabilityBenchmark::new);
        BENCHMARKS.put("stress", StressTest::new);
        BENCHMARKS.put("backpressure", BackpressureBenchmark::new);
        BENCHMARKS.put("scaling", WorkerScalingBenchmark::new);
        BENCHMARKS.put("priority", PriorityBenchmark::new);
        BENCHMARKS.put("ablation", AblationBenchmark::new);
        BENCHMARKS.put("accuracy", AccuracyBenchmark::new);
        BENCHMARKS.put("dataset", DatasetBenchmark::new);
        BENCHMARKS.put("comparison", ComparisonBenchmark::new);
    }

    /** Benchmarks not included in {@code all} (run separately, see comparison/README.md). */
    private static final java.util.Set<String> NOT_IN_ALL = java.util.Set.of("comparison");

    private BenchmarkRunner() {
    }

    /**
     * Runs one benchmark or {@code all}.
     *
     * @param command benchmark name or {@code all}
     * @param config  configuration
     * @throws InterruptedException if interrupted
     */
    public static void run(String command, Config config) throws InterruptedException {
        ScenarioExecutor exec = new ScenarioExecutor(config);
        writeEnvironment(exec.outputDir(), config);
        List<String> names = new ArrayList<>();
        if (command.equals("all")) {
            for (String n : BENCHMARKS.keySet()) {
                if (!NOT_IN_ALL.contains(n)) {
                    names.add(n);
                }
            }
        } else if (BENCHMARKS.containsKey(command)) {
            names.add(command);
        } else {
            throw new ConfigurationException("Unknown benchmark '" + command + "'; known: " + BENCHMARKS.keySet() + ", all");
        }
        long t0 = System.nanoTime();
        for (String n : names) {
            BENCHMARKS.get(n).apply(exec).run();
        }
        LOG.info(() -> String.format("Benchmarks %s finished in %.1f s; results in %s", names,
                (System.nanoTime() - t0) / 1e9, exec.outputDir().toAbsolutePath()));
    }

    /**
     * Records the execution environment next to the results (hardware, JVM, configuration).
     *
     * @param dir    output directory
     * @param config configuration
     */
    static void writeEnvironment(Path dir, Config config) {
        try {
            Files.createDirectories(dir);
            Path f = dir.resolve("environment.properties");
            try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
                w.write("# Execution environment of the last benchmark invocation\n");
                w.write("timestamp=" + Instant.now() + "\n");
                w.write("os.name=" + System.getProperty("os.name") + "\n");
                w.write("os.version=" + System.getProperty("os.version") + "\n");
                w.write("os.arch=" + System.getProperty("os.arch") + "\n");
                w.write("cpu.logical=" + Runtime.getRuntime().availableProcessors() + "\n");
                w.write("cpu.model=" + cpuModel() + "\n");
                w.write("java.version=" + System.getProperty("java.version") + "\n");
                w.write("java.vm=" + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version") + "\n");
                w.write("jvm.args.parent=" + String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()) + "\n");
                w.write("heap.max.parent.mb=" + Runtime.getRuntime().maxMemory() / (1024 * 1024) + "\n");
                try {
                    var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
                    w.write("memory.physical.mb=" + os.getTotalMemorySize() / (1024 * 1024) + "\n");
                } catch (ClassCastException e) {
                    w.write("memory.physical.mb=unknown\n");
                }
                w.write("lwspe.version=" + version() + "\n");
                for (Map.Entry<String, String> e : config.asMap().entrySet()) {
                    if (e.getKey().startsWith("bench.") || e.getKey().startsWith("engine.")
                            || e.getKey().startsWith("workload.") || e.getKey().startsWith("anomaly.")
                            || e.getKey().startsWith("pipeline.")) {
                        w.write("config." + e.getKey() + "=" + e.getValue() + "\n");
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write environment description", e);
        }
    }

    private static String cpuModel() {
        String id = System.getenv("PROCESSOR_IDENTIFIER");
        Path cpuinfo = Path.of("/proc/cpuinfo");
        if (Files.isReadable(cpuinfo)) {
            try {
                for (String l : Files.readAllLines(cpuinfo)) {
                    if (l.startsWith("model name")) {
                        return l.substring(l.indexOf(':') + 1).trim();
                    }
                }
            } catch (IOException ignored) {
                // fall through to the environment variable
            }
        }
        return id == null ? "unknown" : id;
    }

    /** @return project version from the jar manifest or the VERSION file */
    public static String version() {
        String v = BenchmarkRunner.class.getPackage().getImplementationVersion();
        if (v != null) {
            return v;
        }
        try {
            return Files.readString(Path.of("VERSION")).trim();
        } catch (IOException e) {
            return "unknown";
        }
    }
}
