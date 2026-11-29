package lwspe.engine.anomaly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import lwspe.engine.anomaly.ThresholdAnomalyDetector.Thresholds;

class AnomalyDetectorsTest {

    /** Minimal reading for tests: series key + value. */
    record R(String key, double value) {
    }

    private static ZScoreAnomalyDetector<R> zscore(int window, double warn, double crit, boolean exclude) {
        return new ZScoreAnomalyDetector<>("z", R::key, R::value, r -> 1e-6, window, 10, warn, crit, exclude);
    }

    @Test
    void thresholdBandsMapToSeverities() {
        ThresholdAnomalyDetector<R> d = new ThresholdAnomalyDetector<>("t", R::value,
                r -> new Thresholds(-10, 0, 50, 80));
        assertEquals(Severity.NORMAL, d.detect(new R("a", 25)).severity());
        assertEquals(Severity.WARNING, d.detect(new R("a", 60)).severity());
        assertEquals(Severity.CRITICAL, d.detect(new R("a", 81)).severity());
        assertEquals(Severity.WARNING, d.detect(new R("a", -5)).severity());
        assertEquals(Severity.CRITICAL, d.detect(new R("a", -11)).severity());
        assertEquals(1.0 / 3, d.detect(new R("a", 60)).score(), 1e-9);
        assertEquals(Severity.NORMAL, d.detect(new R("a", Double.NaN)).severity());
        ThresholdAnomalyDetector<R> none = new ThresholdAnomalyDetector<>("t", R::value, r -> null);
        assertEquals(Severity.NORMAL, none.detect(new R("a", 1e9)).severity());
        assertThrows(IllegalArgumentException.class, () -> new Thresholds(5, 1, 2, 3));
        assertTrue(Thresholds.upper(1, 2).warnLow() == Double.NEGATIVE_INFINITY);
    }

    @Test
    void zscoreFlagsSpikesAfterWarmupOnly() {
        ZScoreAnomalyDetector<R> d = zscore(50, 3, 6, false);
        SplittableRandom rnd = new SplittableRandom(1);
        // a spike during warm-up is not scored
        assertEquals(Severity.NORMAL, d.detect(new R("s", 1000)).severity());
        ZScoreAnomalyDetector<R> d2 = zscore(50, 3, 6, false);
        for (int i = 0; i < 100; i++) {
            Detection det = d2.detect(new R("s", 20 + rnd.nextGaussian()));
            if (i < 10) {
                assertEquals(Severity.NORMAL, det.severity(), "warm-up");
            }
        }
        Detection mild = d2.detect(new R("s", 20 + 4.5));
        assertTrue(mild.isAnomaly(), "4.5 sigma deviation, z = " + mild.score());
        Detection spike = d2.detect(new R("s", 20 + 10));
        assertEquals(Severity.CRITICAL, spike.severity());
        assertTrue(spike.score() > 6);
        assertEquals(1, d2.seriesCount());
    }

    @Test
    void zscoreSeriesAreIndependent() {
        ZScoreAnomalyDetector<R> d = zscore(30, 3, 6, false);
        for (int i = 0; i < 40; i++) {
            d.detect(new R("cold", 10 + (i % 2) * 0.1));
            d.detect(new R("hot", 100 + (i % 2) * 0.1));
        }
        assertFalse(d.detect(new R("hot", 100.05)).isAnomaly());
        assertTrue(d.detect(new R("cold", 100.05)).isAnomaly());
    }

    @Test
    void excludeAnomaliesKeepsBaselineClean() {
        ZScoreAnomalyDetector<R> incl = zscore(20, 3, 6, false);
        ZScoreAnomalyDetector<R> excl = zscore(20, 3, 6, true);
        SplittableRandom rnd = new SplittableRandom(3);
        for (int i = 0; i < 40; i++) {
            double v = 5 + 0.1 * rnd.nextGaussian();
            incl.detect(new R("k", v));
            excl.detect(new R("k", v));
        }
        // sustained burst of 6 high values
        int inclFlags = 0;
        int exclFlags = 0;
        for (int i = 0; i < 6; i++) {
            inclFlags += incl.detect(new R("k", 9)).isAnomaly() ? 1 : 0;
            exclFlags += excl.detect(new R("k", 9)).isAnomaly() ? 1 : 0;
        }
        assertEquals(6, exclFlags, "robust baseline flags the whole burst");
        assertTrue(inclFlags < 6, "textbook rolling z-score absorbs the burst into its baseline");
    }

    @Test
    void zscoreHandlesConstantSignalWithFloor() {
        ZScoreAnomalyDetector<R> d = new ZScoreAnomalyDetector<>("z", R::key, R::value, r -> 0.5, 20, 10, 3, 6, false);
        for (int i = 0; i < 30; i++) {
            assertFalse(d.detect(new R("c", 7.0)).isAnomaly());
        }
        assertFalse(d.detect(new R("c", 8.0)).isAnomaly(), "|1|/0.5 = 2 < 3");
        assertTrue(d.detect(new R("c", 9.0)).isAnomaly(), "|2|/0.5 = 4 > 3");
    }

    @Test
    void invalidZScoreParametersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> zscore(1, 3, 6, false));
        assertThrows(IllegalArgumentException.class,
                () -> new ZScoreAnomalyDetector<R>("z", R::key, R::value, r -> 0, 10, 20, 3, 6, false));
        assertThrows(IllegalArgumentException.class, () -> zscore(10, 5, 4, false));
    }

    @Test
    void compositeReturnsMostSevereAndFeedsAllDetectors() {
        AtomicInteger calls = new AtomicInteger();
        AnomalyDetector<R> warn = new AnomalyDetector<>() {
            public String name() {
                return "w";
            }

            public Detection detect(R r) {
                calls.incrementAndGet();
                return new Detection(Severity.WARNING, 1, "w", "x");
            }
        };
        AnomalyDetector<R> crit = new AnomalyDetector<>() {
            public String name() {
                return "c";
            }

            public Detection detect(R r) {
                calls.incrementAndGet();
                return new Detection(Severity.CRITICAL, 0.5, "c", "y");
            }
        };
        CompositeAnomalyDetector<R> c = new CompositeAnomalyDetector<>("both", List.of(warn, crit));
        Detection d = c.detect(new R("k", 0));
        assertEquals(Severity.CRITICAL, d.severity());
        assertEquals("c", d.detector());
        assertEquals(2, calls.get());
        assertEquals(Severity.CRITICAL, Severity.WARNING.max(Severity.CRITICAL));
    }

    @Test
    void zscoreIsThreadSafeAcrossSeries() throws Exception {
        ZScoreAnomalyDetector<R> d = zscore(100, 4, 6, false);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger flagged = new AtomicInteger();
        for (int t = 0; t < 8; t++) {
            final int id = t;
            pool.submit(() -> {
                SplittableRandom r = new SplittableRandom(id);
                for (int i = 0; i < 20_000; i++) {
                    if (d.detect(new R("s" + (i % 16), 50 + r.nextGaussian())).isAnomaly()) {
                        flagged.incrementAndGet();
                    }
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(16, d.seriesCount());
        // Gaussian noise only: false alarms at z>4 must be very rare
        assertTrue(flagged.get() < 160_000 * 0.001, "flagged " + flagged.get());
    }
}
