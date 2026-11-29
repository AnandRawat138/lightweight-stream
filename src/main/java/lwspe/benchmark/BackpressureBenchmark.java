package lwspe.benchmark;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * E. Backpressure evaluation under a transient overload. Load relative to the calibrated
 * capacity {@code c} of the fixed multi-threaded engine: warm-up at 0.5c, then 0.5c for
 * 20 % of the measured interval, {@code bench.backpressure.overload} x c (default 1.5c)
 * for 50 %, and 0.5c for the last 30 % (recovery).
 *
 * <p>Variants (same workers, FIFO queue): backpressure disabled with tail-drop, disabled
 * with blocking on a full queue, fixed watermarks, adaptive without shedding and adaptive
 * with priority-aware shedding.</p>
 */
public final class BackpressureBenchmark extends Benchmark {

    /** @param exec executor */
    public BackpressureBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "backpressure";
    }

    @Override
    public String csvFile() {
        return "backpressure.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        double cap = capacity("B_multithread", cost, workers);
        double over = base.getDouble("bench.backpressure.overload", 1.5);
        double[][] phases = {{0.2, 0.5 * cap}, {0.5, over * cap}, {0.3, 0.5 * cap}};
        Map<String, Map<String, String>> variants = new LinkedHashMap<>();
        variants.put("disabled_drop", Map.of("engine.backpressure.mode", "DISABLED", "engine.queue.overflow", "DROP"));
        variants.put("disabled_block", Map.of("engine.backpressure.mode", "DISABLED", "engine.queue.overflow", "BLOCK"));
        variants.put("fixed", Map.of("engine.backpressure.mode", "FIXED"));
        variants.put("adaptive", Map.of("engine.backpressure.mode", "ADAPTIVE", "engine.backpressure.shedding", "false"));
        variants.put("adaptive_shed", Map.of("engine.backpressure.mode", "ADAPTIVE", "engine.backpressure.shedding", "true"));
        for (Map.Entry<String, Map<String, String>> v : variants.entrySet()) {
            Map<String, String> o = merge(EnginePresets.of("B_multithread", workers), phased(0.5 * cap, phases, cost, mix));
            o.putAll(v.getValue());
            runScenario(v.getKey(), o, Map.of("variant", v.getKey(), "overload_factor", over, "calibrated_capacity_eps", cap));
        }
    }
}
