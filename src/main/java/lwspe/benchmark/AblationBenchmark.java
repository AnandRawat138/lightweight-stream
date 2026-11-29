package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * Ablation study (configurations A-G of {@link EnginePresets}) on one common workload: with
 * c the calibrated capacity of the multi-threaded baseline B, warm-up at 0.6c, then 0.6c
 * (25 %), {@code bench.ablation.burstFactor} x c (default 1.4c, 50 %), 0.6c (25 %), using
 * the configured priority mix.
 */
public final class AblationBenchmark extends Benchmark {

    /** @param exec executor */
    public AblationBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "ablation";
    }

    @Override
    public String csvFile() {
        return "ablation.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        double cap = capacity("B_multithread", cost, workers);
        double burst = base.getDouble("bench.ablation.burstFactor", 1.4);
        double baseLoad = base.getDouble("bench.ablation.baseFactor", 0.6);
        double[][] phases = {{0.25, baseLoad * cap}, {0.5, burst * cap}, {0.25, baseLoad * cap}};
        List<String> presets = base.getList("bench.ablation.presets", EnginePresets.ALL);
        for (String p : presets) {
            Map<String, String> o = merge(EnginePresets.of(p, workers), phased(baseLoad * cap, phases, cost, mix));
            runScenario(p, o, Map.of("preset", p, "burst_factor", burst, "calibrated_capacity_eps", cap));
        }
    }
}
