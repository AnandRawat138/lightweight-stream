package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * D. Stress test: offered rate is increased step by step through
 * {@code bench.stress.rates} (absolute events/s, default 10k … 200k) until and beyond
 * saturation. Achieved throughput, latency, queue utilisation and drops are recorded; no
 * level is assumed to be achievable.
 */
public final class StressTest extends Benchmark {

    /** @param exec executor */
    public StressTest(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "stress";
    }

    @Override
    public String csvFile() {
        return "stress_test.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        List<Integer> rates = base.getIntList("bench.stress.rates",
                List.of(10_000, 25_000, 50_000, 75_000, 100_000, 125_000, 150_000, 200_000));
        List<String> presets = base.getList("bench.stress.presets", List.of("B_multithread", "C_fixed_bp", "G_full"));
        for (String p : presets) {
            for (int rate : rates) {
                Map<String, String> o = merge(EnginePresets.of(p, workers), workload(rate, cost, mix));
                runScenario(p + "_rate" + rate, o, Map.of("preset", p, "offered_level_eps", rate));
            }
        }
    }
}
