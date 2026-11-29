package lwspe.engine.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RateEstimatorTest {

    @Test
    void exactForConstantRateRegardlessOfIntervalSplitting() {
        RateEstimator regular = new RateEstimator(0.05);
        RateEstimator irregular = new RateEstimator(0.05);
        double rate = 100_000;
        for (int i = 0; i < 100; i++) {
            regular.add(rate * 0.010, 0.010, 0.010);
            // timer-granularity pattern: one late 15.6 ms tick followed by a 0.1 ms catch-up tick
            irregular.add(rate * 0.0156, 0.0156, 0.0156);
            irregular.add(rate * 0.0001, 0.0001, 0.0001);
        }
        assertEquals(rate, regular.value(), 1e-6);
        assertEquals(rate, irregular.value(), 1e-6);
    }

    @Test
    void naivePerIntervalAveragingWouldBeBiasedButThisIsNot() {
        // Counts arrive in lumps (e.g. per finished batch): 0 in short intervals, 2x in long ones.
        RateEstimator e = new RateEstimator(0.1);
        double naive = 0;
        for (int i = 0; i < 1000; i++) {
            double dtShort = 0.001;
            double dtLong = 0.019;
            e.add(0, dtShort, dtShort);
            e.add(2000, dtLong, dtLong);
            naive += 0.25 * ((0 / dtShort) - naive);
            naive += 0.25 * ((2000 / dtLong) - naive);
        }
        // residual bias comes only from decaying the two sub-intervals at different ages
        assertEquals(100_000, e.value(), 100_000 * 0.02, "true rate = 2000 events / 20 ms");
        assertTrue(Math.abs(naive - 100_000) > 10_000, "per-interval EWMA is biased: " + naive);
    }

    @Test
    void tracksChangesWithTimeConstant() {
        RateEstimator e = new RateEstimator(0.05);
        for (int i = 0; i < 100; i++) {
            e.add(10, 0.01, 0.01); // 1000/s
        }
        for (int i = 0; i < 30; i++) {
            e.add(50, 0.01, 0.01); // 5000/s for 300 ms = 6 time constants
        }
        assertEquals(5000, e.value(), 5000 * 0.01);
        assertEquals(0, new RateEstimator(1).value());
        assertThrows(IllegalArgumentException.class, () -> new RateEstimator(0));
    }
}
