package lwspe.benchmark;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * IoT application accuracy on the synthetic stream with ground-truth labels: static
 * thresholds, rolling z-score and hybrid detection for several z thresholds, measured
 * end-to-end through the engine at a fixed rate ({@code bench.accuracy.rate}). Each
 * repetition uses a different seed.
 */
public final class AccuracyBenchmark extends Benchmark {

    /** @param exec executor */
    public AccuracyBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "accuracy";
    }

    @Override
    public String csvFile() {
        return "application_accuracy.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        double rate = base.getDouble("bench.accuracy.rate", 20_000);
        List<Double> zs = base.getDoubleList("bench.accuracy.zThresholds", List.of(3.0, 4.0, 5.0));
        int accCost = base.getInt("bench.accuracy.cost", 0);
        double critical = base.getDouble("anomaly.zscore.critical", 6.0);
        List<String[]> variants = new ArrayList<>();
        variants.add(new String[] {"THRESHOLD", "4", "false"});
        for (double z : zs) {
            variants.add(new String[] {"ZSCORE", fmt(z), "false"});
        }
        for (double z : zs) {
            variants.add(new String[] {"HYBRID", fmt(z), "false"});
        }
        variants.add(new String[] {"ZSCORE", "4", "true"});
        for (String[] v : variants) {
            Map<String, String> o = merge(EnginePresets.of("B_multithread", workers), workload(rate, accCost, mix));
            o.put("workload.durationSec", fmt(base.getDouble("bench.accuracy.durationSec", durationSec)));
            // fewer devices -> more samples per series within the run (z-score needs history)
            o.put("workload.devices", base.getString("bench.accuracy.devices", "100"));
            o.put("anomaly.detector", v[0]);
            o.put("anomaly.zscore.warn", v[1]);
            o.put("anomaly.zscore.critical", fmt(Math.max(Double.parseDouble(v[1]), critical)));
            o.put("anomaly.zscore.excludeAnomalies", v[2]);
            boolean threshold = v[0].equals("THRESHOLD");
            String name = v[0].toLowerCase(Locale.ROOT) + (threshold ? "" : "_z" + v[1])
                    + (v[2].equals("true") ? "_robust" : "");
            runScenario(name, o, Map.of("detector_variant", name, "z_warn", threshold ? "" : v[1],
                    "exclude_anomalies", v[2]));
        }
    }
}
