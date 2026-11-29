package lwspe.benchmark;

import java.util.List;
import java.util.Map;

/**
 * LWSPE side of the comparison with Apache Flink and Spark Structured Streaming: the same
 * grid of parallelism x operator cost x offered rate that the adapters in
 * {@code comparison/} run, with a single NORMAL-priority producer and the fixed
 * multi-threaded configuration (no priority queue, no adaptive mechanisms), so that the
 * engines are compared on equal terms. Rate 0 means unthrottled.
 */
public final class ComparisonBenchmark extends Benchmark {

    /** @param exec executor */
    public ComparisonBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "comparison";
    }

    @Override
    public String csvFile() {
        return "comparison_lwspe.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        List<Integer> par = base.getIntList("bench.comparison.parallelism", List.of(1, 4));
        List<Integer> costs = base.getIntList("bench.comparison.costs", List.of(0, cost));
        List<Integer> rates = base.getIntList("bench.comparison.rates", List.of(0, 20_000));
        for (int c : costs) {
            for (int p : par) {
                for (int r : rates) {
                    Map<String, String> o = merge(EnginePresets.of("B_multithread", p), workload(r, c, "NORMAL:1.0"));
                    o.put("engine.metrics.latencySampleEvery", r == 0 ? "100" : "1");
                    runScenario("p" + p + "_cost" + c + "_rate" + r, o,
                            Map.of("system", "LWSPE", "parallelism", p, "latency_definition", "scheduled creation->operator chain end"));
                }
            }
        }
    }
}
