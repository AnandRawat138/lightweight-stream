package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * A. Maximum sustainable throughput (unthrottled, closed-loop source) of representative
 * engine configurations, with and without synthetic per-event CPU cost. Latency is sampled
 * (1 in {@code bench.throughput.sampleEvery}) to keep instrumentation overhead low.
 */
public final class ThroughputBenchmark extends Benchmark {

    /** @param exec executor */
    public ThroughputBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "throughput";
    }

    @Override
    public String csvFile() {
        return "throughput.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        List<String> presets = base.getList("bench.throughput.presets", List.of("A_base", "B_multithread", "G_full"));
        List<Integer> costs = base.getIntList("bench.throughput.costs", List.of(0, cost));
        String sample = base.getString("bench.throughput.sampleEvery", "100");
        for (int c : costs) {
            for (String p : presets) {
                Map<String, String> o = merge(EnginePresets.of(p, workers), workload(0, c, "NORMAL:1.0"));
                o.put("engine.metrics.latencySampleEvery", sample);
                o.put("workload.sourceThreadsPerClass", base.getString("bench.throughput.sourceThreads", "2"));
                runScenario(p + "_cost" + c, o, Map.of("preset", p));
            }
        }
    }
}
