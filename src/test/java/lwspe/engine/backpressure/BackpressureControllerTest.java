package lwspe.engine.backpressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.SystemSignals;
import lwspe.engine.queue.FifoEventQueue;

class BackpressureControllerTest {

    private static final int CAP = 1000;

    private static SystemSignals sig(long now, int size, double growth, double arrival, double processing, double util) {
        return new SystemSignals(now, size, CAP, growth, arrival, processing, util, 2); // fixed pool, no headroom
    }

    private static AdaptiveBackpressureController adaptive(FifoEventQueue q, boolean shedding) {
        // low 0.5, high 0.8, critical 0.95, horizon 200 ms, target delay 50 ms, gain 1, min factor 0.25
        return new AdaptiveBackpressureController(q, 0.5, 0.8, 0.95, shedding, 200, 50, 1.0, 0.25, 3, 50);
    }

    private static Event<Integer> ev(EventPriority p) {
        return Event.of(1, "k", 1, p, 0);
    }

    @Test
    void classificationUsesAllSignals() {
        AdaptiveBackpressureController c = adaptive(new FifoEventQueue(CAP), false);
        assertEquals(BackpressureState.NORMAL, c.classify(sig(0, 100, 0, 1000, 1000, 0.5)));
        // occupancy above low watermark
        assertEquals(BackpressureState.WARNING, c.classify(sig(0, 600, 0, 1000, 1000, 0.5)));
        // above low and growing fast enough to hit high within 200 ms: predictive throttle
        assertEquals(BackpressureState.THROTTLED, c.classify(sig(0, 600, 2000, 3000, 1000, 1.0)));
        // above low, growing slowly, arrivals only slightly above service: warning
        assertEquals(BackpressureState.WARNING, c.classify(sig(0, 600, 10, 1020, 1000, 1.0)));
        // sustained overload with a standing queue above the delay target (T = 1000/s x 50 ms = 50)
        assertEquals(BackpressureState.THROTTLED, c.classify(sig(0, 200, 0, 1500, 1000, 1.0)));
        // ... but not while the pool can still scale: scale first, shed later
        assertEquals(BackpressureState.WARNING, c.classify(
                new SystemSignals(0, 200, CAP, 10, 1500, 1000, 1.0, 2, 8)));
        assertEquals(50.0, c.targetSize(sig(0, 0, 0, 0, 1000, 0)), 1e-9);
        assertEquals(500.0, c.targetSize(sig(0, 0, 0, 0, 1e6, 0)), 1e-9, "capped by low watermark");
        assertEquals(BackpressureState.THROTTLED, c.classify(sig(0, 850, 0, 1000, 1000, 1.0)));
        assertEquals(BackpressureState.CRITICAL, c.classify(sig(0, 960, 0, 1000, 1000, 1.0)));
        // empty queue but arrivals exceed service with saturated workers: early warning
        assertEquals(BackpressureState.WARNING, c.classify(sig(0, 10, 50, 2000, 1000, 0.95)));
        assertEquals(BackpressureState.NORMAL, c.classify(sig(0, 10, 50, 2000, 1000, 0.5)));
    }

    @Test
    void escalatesImmediatelyAndDeescalatesWithHysteresis() {
        AdaptiveBackpressureController c = adaptive(new FifoEventQueue(CAP), false);
        long t = 0;
        c.update(sig(t += 10, 960, 0, 1000, 1000, 1));
        assertEquals(BackpressureState.CRITICAL, c.state());
        assertTrue(c.throttleRate() > 0);
        // calm signals: needs 3 ticks per level
        c.update(sig(t += 10, 0, 0, 0, 1000, 0.1));
        c.update(sig(t += 10, 0, 0, 0, 1000, 0.1));
        assertEquals(BackpressureState.CRITICAL, c.state());
        c.update(sig(t += 10, 0, 0, 0, 1000, 0.1));
        assertEquals(BackpressureState.THROTTLED, c.state());
        for (int i = 0; i < 6; i++) {
            c.update(sig(t += 10, 0, 0, 0, 1000, 0.1));
        }
        assertEquals(BackpressureState.NORMAL, c.state());
        assertEquals(0.0, c.throttleRate());
        assertEquals(4, c.stats().transitions());
    }

    @Test
    void throttleRateDrainsExcessBacklogWithinHorizon() {
        AdaptiveBackpressureController c = adaptive(new FifoEventQueue(CAP), false);
        c.update(sig(10, 850, 0, 20_000, 10_000, 1));
        // T = min(500, 10000 x 0.05) = 500; factor = 1 - (850 - 500) / (10000 x 0.2) = 0.825
        assertEquals(8250.0, c.throttleRate(), 1.0);
        c.update(sig(20, 949, 0, 20_000, 10_000, 1));
        assertEquals(10_000 * (1 - 449.0 / 2000), c.throttleRate(), 1.0);
        c.update(sig(30, 949, 0, 20_000, 1_000, 1)); // slow service: factor clamped at 0.25
        assertEquals(250.0, c.throttleRate(), 1.0);
    }

    @Test
    void sheddingAllocatesBudgetByPriority() throws Exception {
        FifoEventQueue q = new FifoEventQueue(CAP);
        AdaptiveBackpressureController c = adaptive(q, true);
        long t0 = System.nanoTime();
        c.update(sig(t0, 0, 0, 0, 0, 0)); // establishes the rate baseline
        int[] mix = {50, 150, 600, 200}; // CRITICAL, HIGH, NORMAL, LOW offered in 100 ms
        for (int p = 0; p < 4; p++) {
            for (int i = 0; i < mix[p]; i++) {
                assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.ofLevel(p))));
            }
        }
        // 100 ms later: 85 % full, offered 10k/s, service 5k/s
        c.update(sig(t0 + 100_000_000L, 850, 0, 10_000, 5_000, 1));
        assertEquals(BackpressureState.THROTTLED, c.state());
        // T = min(500, 250) = 250; factor = 1 - 600/1000 = 0.4; budget 2000/s:
        // CRITICAL 500 + HIGH 1500 fit exactly; NORMAL and LOW are shed
        double[] d = c.dropProbabilities();
        assertEquals(0.0, d[0], 1e-9);
        assertEquals(0.0, d[1], 1e-9);
        assertEquals(1.0, d[2], 1e-9);
        assertEquals(1.0, d[3], 1e-9);
        assertEquals(BackpressureController.Admission.DROP, c.beforeOffer(ev(EventPriority.NORMAL)));
        assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.HIGH)));
        assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.CRITICAL)));
        // a larger budget admits part of the marginal class
        double[] partial = c.allocate(5000);
        assertEquals(0.0, partial[1], 1e-9);
        assertEquals(1.0 - 3000.0 / 6000.0, partial[2], 1e-9);
        assertEquals(1.0, partial[3], 1e-9);
    }

    @Test
    void healthyStatesNeverDelayProducers() throws Exception {
        AdaptiveBackpressureController c = adaptive(new FifoEventQueue(CAP), true);
        c.update(sig(10, 600, 0, 1000, 1000, 0.5));
        assertEquals(BackpressureState.WARNING, c.state());
        long t0 = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.LOW)));
        }
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(1));
        assertEquals(0, c.stats().throttledEvents());
    }

    @Test
    void criticalStateShedsLowPriorityButAdmitsCriticalEvents() throws Exception {
        FifoEventQueue q = new FifoEventQueue(CAP);
        AdaptiveBackpressureController c = adaptive(q, true);
        c.update(sig(10, 990, 0, 1000, 1000, 1));
        assertEquals(BackpressureState.CRITICAL, c.state());
        assertEquals(BackpressureController.Admission.DROP, c.beforeOffer(ev(EventPriority.LOW)));
        assertEquals(BackpressureController.Admission.DROP, c.beforeOffer(ev(EventPriority.NORMAL)));
        assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.CRITICAL)));
        assertEquals(2, c.stats().shedEvents());
    }

    @Test
    void throttledStatePacesNonCriticalProducersAtTargetRate() throws Exception {
        FifoEventQueue q = new FifoEventQueue(CAP);
        AdaptiveBackpressureController c = adaptive(q, false);
        // processing 4000/s at 85% occupancy: T = min(500, 200) = 200,
        // factor = 1 - 650 / (4000 x 0.2) = 0.1875 -> clamped to 0.25 -> 1000/s
        c.update(sig(System.nanoTime(), 850, 0, 5000, 4000, 1));
        assertEquals(BackpressureState.THROTTLED, c.state());
        assertEquals(1000.0, c.throttleRate(), 1e-6);
        int n = 200;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            c.beforeOffer(ev(EventPriority.NORMAL));
        }
        double seconds = (System.nanoTime() - t0) / 1e9;
        double achieved = n / seconds;
        assertTrue(achieved < 1000 * 1.5, "paced rate " + achieved + " should be close to 1000/s");
        assertTrue(achieved > 1000 * 0.5, "paced rate " + achieved + " should be close to 1000/s");
        assertTrue(c.stats().throttledEvents() > 0);
        // CRITICAL events bypass the pacer
        long t1 = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            c.beforeOffer(ev(EventPriority.CRITICAL));
        }
        assertTrue(System.nanoTime() - t1 < TimeUnit.MILLISECONDS.toNanos(200));
    }

    @Test
    void fixedControllerBlocksAboveHighUntilBelowLow() throws Exception {
        FifoEventQueue q = new FifoEventQueue(10);
        FixedBackpressureController c = new FixedBackpressureController(q, 0.5, 0.8);
        for (int i = 0; i < 8; i++) {
            q.offer(ev(EventPriority.NORMAL));
        }
        AtomicBoolean admitted = new AtomicBoolean();
        Thread producer = new Thread(() -> {
            try {
                c.beforeOffer(ev(EventPriority.CRITICAL)); // fixed policy ignores priority
                admitted.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        Thread.sleep(60); // test only
        assertTrue(!admitted.get(), "must wait while above high watermark");
        q.pollBatch(new ArrayList<>(), 2, 0); // size 6, still >= low (5)
        Thread.sleep(60);
        assertTrue(!admitted.get(), "hysteresis: must wait until below low watermark");
        q.pollBatch(new ArrayList<>(), 2, 0); // size 4 < 5
        producer.join(2000);
        assertTrue(admitted.get());
        assertEquals(1, c.stats().throttledEvents());
    }

    @Test
    void disabledControllerAlwaysAdmits() throws Exception {
        NoBackpressureController c = new NoBackpressureController();
        c.update(sig(10, 1000, 1e6, 1e6, 1, 1));
        assertEquals(BackpressureState.NORMAL, c.state());
        assertEquals(BackpressureController.Admission.ADMIT, c.beforeOffer(ev(EventPriority.LOW)));
    }

    @Test
    void releaseUnblocksThrottledProducers() throws Exception {
        FifoEventQueue q = new FifoEventQueue(CAP);
        for (int i = 0; i < 990; i++) {
            q.offer(ev(EventPriority.NORMAL));
        }
        AdaptiveBackpressureController c = adaptive(q, false);
        c.update(sig(System.nanoTime(), 990, 0, 1000, 1, 1));
        AtomicLong done = new AtomicLong();
        Thread producer = new Thread(() -> {
            try {
                c.beforeOffer(ev(EventPriority.HIGH));
                done.set(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        Thread.sleep(50);
        c.release();
        producer.join(2000);
        assertEquals(1, done.get());
    }
}
