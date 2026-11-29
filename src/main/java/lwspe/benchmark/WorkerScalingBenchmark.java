package lwspe.benchmark;

import java.util.Map;

/**
 * F. Fixed versus adaptive worker pool under a time-varying load. With {@code c} the
 * calibrated capacity of N fixed workers: warm-up at 0.1c, then 0.1c (20 %), 0.75c (40 %),
 * 0.1c (40 %). Variants: N fixed workers, adaptive 1..N, and a single fixed worker
 * (under-provisioned reference). The time series records the active worker count.
 */
public final class WorkerScalingBenchmark extends Benchmark {

    /** @param exec executor */
    public WorkerScalingBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "worker_scaling";
    }

    @Override
    public String csvFile() {
        return "worker_scaling.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        double cap = capacity("B_multithread", cost, workers);
        double low = base.getDouble("bench.scaling.lowFactor", 0.1);
        double high = base.getDouble("bench.scaling.highFactor", 0.75);
        double[][] phases = {{0.2, low * cap}, {0.4, high * cap}, {0.4, low * cap}};
        Map<String, String> load = phased(low * cap, phases, cost, "NORMAL:1.0");
        runScenario("fixed_" + workers, merge(EnginePresets.of("B_multithread", workers), load),
                Map.of("variant", "fixed", "calibrated_capacity_eps", cap));
        runScenario("adaptive_1_" + workers, merge(EnginePresets.of("E_adaptive_scaling", workers), load),
                Map.of("variant", "adaptive", "calibrated_capacity_eps", cap));
        runScenario("fixed_1", merge(EnginePresets.of("A_base", workers), load),
                Map.of("variant", "fixed_min", "calibrated_capacity_eps", cap));
    }
}
