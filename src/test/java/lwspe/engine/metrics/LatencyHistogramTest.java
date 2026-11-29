package lwspe.engine.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

class LatencyHistogramTest {

    @Test
    void bucketsAreMonotonicAndBounded() {
        int prev = -1;
        for (long v = 0; v < 5_000_000; v += 37) {
            int idx = LatencyHistogram.indexOf(v);
            assertTrue(idx >= prev);
            assertTrue(LatencyHistogram.lowerBound(idx) <= v);
            prev = idx;
        }
        assertTrue(LatencyHistogram.indexOf(Long.MAX_VALUE) < LatencyHistogram.BUCKETS);
        assertEquals(63, LatencyHistogram.indexOf(63));
    }

    @Test
    void percentilesAreWithinRelativeErrorBound() {
        LatencyHistogram h = new LatencyHistogram();
        SplittableRandom r = new SplittableRandom(42);
        int n = 200_000;
        long[] values = new long[n];
        for (int i = 0; i < n; i++) {
            // log-normal-ish latencies between ~1us and ~10ms
            values[i] = (long) Math.exp(7 + 3 * r.nextDouble() * r.nextDouble() * 3);
            h.record(values[i]);
        }
        Arrays.sort(values);
        LatencyStats s = h.stats();
        assertEquals(n, s.count());
        assertEquals(values[0], s.min());
        assertEquals(values[n - 1], s.max());
        double exactMean = Arrays.stream(values).average().orElse(0);
        assertEquals(exactMean, s.mean(), exactMean * 1e-9);
        for (double p : new double[] {50, 90, 95, 99, 99.9}) {
            long exact = values[(int) Math.ceil(p / 100 * n) - 1];
            long approx = switch ((int) (p * 10)) {
                case 500 -> s.p50();
                case 900 -> s.p90();
                case 950 -> s.p95();
                case 990 -> s.p99();
                default -> s.p999();
            };
            double relErr = Math.abs(approx - exact) / (double) exact;
            assertTrue(relErr <= 1.0 / 64 + 1e-9, "p" + p + ": exact " + exact + " approx " + approx);
        }
    }

    @Test
    void emptyAndResetAndNegativeValues() {
        LatencyHistogram h = new LatencyHistogram();
        assertEquals(LatencyStats.EMPTY, h.stats());
        h.record(-5);
        assertEquals(0, h.stats().max());
        h.reset();
        assertEquals(0, h.count());
        assertEquals(LatencyStats.EMPTY, h.stats());
    }

    @Test
    void stripedTrackerMergesStripes() {
        LatencyTracker t = new LatencyTracker("x", 4);
        for (int i = 1; i <= 100; i++) {
            t.record(i % 4, i * 1000L);
        }
        LatencyStats s = t.snapshot();
        assertEquals(100, s.count());
        assertEquals(1000, s.min());
        assertEquals(100_000, s.max());
        assertEquals(50_500, s.mean(), 1e-6);
        assertTrue(Math.abs(s.p50() - 50_000) <= 50_000 / 64.0 + 1);
        t.reset();
        assertEquals(0, t.snapshot().count());
    }
}
