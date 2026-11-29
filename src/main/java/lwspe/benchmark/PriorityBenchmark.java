package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * G. Per-priority latency under normal load ({@code bench.priority.normalFactor}, default
 * 0.5c) and sustained overload ({@code bench.priority.overloadFactor}, default 1.3c), where
 * c is the calibrated capacity of N fixed workers. Variants: FIFO queue (B), priority queue
 * (F) and the full engine (G). Per-class latency columns are {@code <class>_e2e_p*_us}.
 */
public final class PriorityBenchmark extends Benchmark {

    /** @param exec executor */
    public PriorityBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "priority";
    }

    @Override
    public String csvFile() {
        return "priority_latency.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        double cap = capacity("B_multithread", cost, workers);
        double normal = base.getDouble("bench.priority.normalFactor", 0.5);
        double overload = base.getDouble("bench.priority.overloadFactor", 1.3);
        List<String> presets = base.getList("bench.priority.presets", List.of("B_multithread", "F_priority", "G_full"));
        for (double f : List.of(normal, overload)) {
            String level = f <= 1.0 ? "normal" : "overload";
            for (String p : presets) {
                Map<String, String> o = merge(EnginePresets.of(p, workers), workload(Math.round(f * cap), cost, mix));
                runScenario(p + "_" + level, o,
                        Map.of("preset", p, "load_level", level, "load_factor", f, "calibrated_capacity_eps", cap));
            }
        }
    }
}
