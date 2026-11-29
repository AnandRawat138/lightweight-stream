package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * C. Thread scalability: unthrottled throughput of the fixed multi-threaded engine for
 * {@code bench.scalability.threads} workers (default 1, 2, 4, 8, 16; counts above the
 * number of logical CPUs are skipped), for a cheap (engine-overhead-bound) and an
 * expensive (CPU-bound) operator chain.
 */
public final class ScalabilityBenchmark extends Benchmark {

    /** @param exec executor */
    public ScalabilityBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "scalability";
    }

    @Override
    public String csvFile() {
        return "scalability.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        List<Integer> threads = base.getIntList("bench.scalability.threads", List.of(1, 2, 4, 8, 16));
        List<Integer> costs = base.getIntList("bench.scalability.costs", List.of(0, cost));
        int cpus = Runtime.getRuntime().availableProcessors();
        String sample = base.getString("bench.throughput.sampleEvery", "100");
        for (int c : costs) {
            for (int t : threads) {
                if (t > cpus) {
                    java.util.logging.Logger.getLogger(getClass().getName())
                            .warning("Skipping " + t + " threads: only " + cpus + " logical CPUs");
                    continue;
                }
                Map<String, String> o = merge(EnginePresets.of("B_multithread", t), workload(0, c, "NORMAL:1.0"));
                o.put("engine.metrics.latencySampleEvery", sample);
                o.put("workload.sourceThreadsPerClass", base.getString("bench.throughput.sourceThreads", "2"));
                runScenario("threads" + t + "_cost" + c, o, Map.of("threads", t));
            }
        }
    }
}
