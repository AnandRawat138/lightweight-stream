package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * B. Latency at sub-saturation load: offered rate = factor × calibrated capacity of the
 * multi-threaded baseline, for factors {@code bench.latency.loadFactors}. Every event's
 * latency is recorded.
 */
public final class LatencyBenchmark extends Benchmark {

    /** @param exec executor */
    public LatencyBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "latency";
    }

    @Override
    public String csvFile() {
        return "latency.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        List<Double> factors = base.getDoubleList("bench.latency.loadFactors", List.of(0.1, 0.3, 0.5, 0.7, 0.9));
        List<String> presets = base.getList("bench.latency.presets", List.of("B_multithread", "G_full"));
        double cap = capacity("B_multithread", cost, workers);
        for (String p : presets) {
            for (double f : factors) {
                double rate = Math.round(f * cap);
                Map<String, String> o = merge(EnginePresets.of(p, workers), workload(rate, cost, "NORMAL:1.0"));
                o.put("engine.metrics.latencySampleEvery", "1");
                runScenario(p + "_load" + fmt(f), o, Map.of("preset", p, "load_factor", f, "calibrated_capacity_eps", cap));
            }
        }
    }
}
