package lwspe.engine.scaling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.SystemSignals;
import lwspe.engine.queue.FifoEventQueue;

class AdaptiveScalingControllerTest {

    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);

    private static SystemSignals sig(long nowMs, int size, double util, int active) {
        return new SystemSignals(nowMs * MS, size, 1000, 0, 0, 0, util, active);
    }

    private static AdaptiveScalingController ctrl() {
        // min 1, max 8, up at 25% queue, down below 5%, target 0.75, cooldown 100ms, sustain 2, step 1
        return new AdaptiveScalingController(1, 8, 0.25, 0.05, 0.75, 100, 2, 1);
    }

    @Test
    void scalesUpProportionallyToUtilisationAfterSustainedPressure() {
        AdaptiveScalingController c = ctrl();
        assertEquals(2, c.decide(sig(1000, 0, 1.0, 2)), "first tick: not sustained yet");
        int n = c.decide(sig(1100, 0, 1.0, 2));
        assertEquals(3, n, "ceil(2 * 1.0 / 0.75) = 3");
        assertEquals(1, c.scaleUps());
    }

    @Test
    void rateBasedEstimateResizesSaturatedPoolInOneStep() {
        AdaptiveScalingController c = ctrl();
        // 1 worker saturated (rho 1) processing 35k/s while 105k/s arrive:
        // demand = 1 x 1 x 3 = 3 busy workers -> ceil(3 / 0.75) = 4
        SystemSignals s1 = new SystemSignals(1000 * MS, 0, 1000, 0, 105_000, 35_000, 1.0, 1, 8);
        SystemSignals s2 = new SystemSignals(1100 * MS, 0, 1000, 0, 105_000, 35_000, 1.0, 1, 8);
        c.decide(s1);
        assertEquals(4, c.decide(s2));
        // not saturated, arrivals == processing: falls back to utilisation tracking
        AdaptiveScalingController d = ctrl();
        SystemSignals idle = new SystemSignals(1000 * MS, 0, 1000, 0, 10_000, 10_000, 0.5, 4, 8);
        assertEquals(4, d.decide(idle));
    }

    @Test
    void queuePressureForcesScaleUpEvenWithModerateUtilisation() {
        AdaptiveScalingController c = ctrl();
        c.decide(sig(1000, 300, 0.7, 4));
        assertEquals(5, c.decide(sig(1100, 300, 0.7, 4)));
    }

    @Test
    void respectsCooldownAndMaximum() {
        AdaptiveScalingController c = ctrl();
        c.decide(sig(1000, 900, 1.0, 6));
        assertEquals(8, c.decide(sig(1010, 900, 1.0, 6)), "ceil(6/0.75)=8");
        c.decide(sig(1020, 900, 1.0, 8));
        assertEquals(8, c.decide(sig(1030, 900, 1.0, 8)), "already at max");
        AdaptiveScalingController d = ctrl();
        d.decide(sig(1000, 900, 1.0, 2));
        assertEquals(3, d.decide(sig(1010, 900, 1.0, 2)));
        d.decide(sig(1020, 900, 1.0, 3));
        assertEquals(3, d.decide(sig(1030, 900, 1.0, 3)), "within 100ms cooldown");
        assertEquals(4, d.decide(sig(1200, 900, 1.0, 3)));
    }

    @Test
    void scalesDownOneAtATimeOnlyWhenProjectedUtilisationIsLow() {
        AdaptiveScalingController c = ctrl();
        int n = 4;
        // util 0.3 with 4 workers -> projected 0.4 with 3 workers < 0.675: allowed after 6 ticks
        long t = 1000;
        for (int i = 0; i < 5; i++) {
            assertEquals(4, c.decide(sig(t += 10, 0, 0.3, n)));
        }
        assertEquals(3, c.decide(sig(t += 10, 0, 0.3, n)));
        assertEquals(1, c.scaleDowns());
        // util 0.6 with 3 workers -> projected 0.9 > target: must not scale down (no oscillation)
        AdaptiveScalingController d = ctrl();
        for (int i = 0; i < 20; i++) {
            assertEquals(3, d.decide(sig(t += 200, 0, 0.6, 3)));
        }
    }

    @Test
    void neverGoesBelowMinimum() {
        AdaptiveScalingController c = new AdaptiveScalingController(2, 4, 0.25, 0.05, 0.75, 0, 1, 1);
        long t = 0;
        for (int i = 0; i < 20; i++) {
            assertEquals(2, c.decide(sig(t += 100, 0, 0.0, 2)));
        }
    }

    @Test
    void recordsScalingEvents() {
        AdaptiveScalingController c = ctrl();
        c.decide(sig(1000, 0, 1.0, 1));
        c.decide(sig(1100, 0, 1.0, 1));
        List<ScalingEvent> ev = c.events();
        assertEquals(1, ev.size());
        assertTrue(ev.get(0).isScaleUp());
        assertEquals(1, ev.get(0).fromWorkers());
        assertEquals(2, ev.get(0).toWorkers());
    }

    @Test
    void workerManagerActivatesAndDeactivatesWithoutLosingEvents() throws Exception {
        FifoEventQueue q = new FifoEventQueue(100_000);
        AtomicLong processed = new AtomicLong();
        List<Integer> seenWorkers = java.util.Collections.synchronizedList(new ArrayList<>());
        WorkerManager wm = new WorkerManager("t", 4, 1, q, 16, 5, (batch, idx) -> {
            processed.addAndGet(batch.size());
            seenWorkers.add(idx);
        });
        wm.start();
        for (int i = 0; i < 1000; i++) {
            q.offer(Event.of(i, "k", i, EventPriority.NORMAL, i));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (processed.get() < 1000 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(1000, processed.get());
        assertTrue(seenWorkers.stream().allMatch(i -> i == 0), "only worker 0 active");
        assertEquals(4, wm.setActiveWorkers(10), "clamped to pool size");
        seenWorkers.clear();
        for (int i = 0; i < 50_000; i++) {
            q.offer(Event.of(i, "k", i, EventPriority.NORMAL, i));
        }
        while (processed.get() < 51_000 && System.nanoTime() < deadline + TimeUnit.SECONDS.toNanos(5)) {
            Thread.sleep(5);
        }
        assertEquals(51_000, processed.get());
        assertEquals(1, wm.setActiveWorkers(0), "clamped to 1");
        assertTrue(wm.stop(2000));
        assertTrue(wm.totalBusyNanos() > 0);
    }
}
