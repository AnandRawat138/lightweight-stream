package lwspe.engine.operators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

class WindowOperatorTest {

    private static Event<Double> ev(String key, long t, double v) {
        return Event.of(t, key, v, EventPriority.NORMAL, t);
    }

    private static WindowOperator<Double> op(WindowSpec spec, long lateness) {
        return new WindowOperator<>("w", spec, null, x -> x, lateness);
    }

    @Test
    void specValidationAndAlignment() {
        assertThrows(IllegalArgumentException.class, () -> new WindowSpec(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new WindowSpec(5, 10));
        WindowSpec s = WindowSpec.sliding(10, 4);
        assertEquals(2, s.paneMillis());
        assertEquals(-5, WindowSpec.sliding(10, 5).firstWindowStart(0));
        assertEquals(0, WindowSpec.tumbling(10).firstWindowStart(9));
        assertEquals(10, WindowSpec.tumbling(10).firstWindowStart(10));
        assertEquals(-10, WindowSpec.tumbling(10).firstWindowStart(-1));
        assertTrue(WindowSpec.tumbling(3).isTumbling());
    }

    @Test
    void tumblingWindowComputesAllAggregates() {
        WindowOperator<Double> w = op(WindowSpec.tumbling(10), 0);
        List<WindowResult> out = new ArrayList<>();
        for (int t = 0; t < 25; t++) {
            w.process(ev("a", t, t), e -> out.add(e.payload()));
        }
        assertEquals(2, out.size());
        WindowResult first = out.get(0);
        assertEquals(0, first.windowStart());
        assertEquals(10, first.windowEnd());
        assertEquals(10, first.count());
        assertEquals(45.0, first.sum(), 1e-9);
        assertEquals(4.5, first.average(), 1e-9);
        assertEquals(0.0, first.min(), 1e-9);
        assertEquals(9.0, first.max(), 1e-9);
        assertEquals(out.get(1), w.latestResult("a"), "latest result API returns the newest window");
        w.flush(e -> out.add(e.payload()));
        assertEquals(3, out.size());
        assertEquals(new WindowResult("a", 20, 30, 5, 20 + 21 + 22 + 23 + 24, 20, 24), out.get(2));
        assertEquals(out.get(2), w.latestResult("a"));
        assertEquals(3, w.emittedWindows());
    }

    @Test
    void slidingWindowAssignsEachEventToOverlappingWindows() {
        WindowOperator<Double> w = op(WindowSpec.sliding(10, 5), 0);
        List<WindowResult> out = new ArrayList<>();
        for (int t = 0; t < 20; t++) {
            w.process(ev("a", t, 1.0), e -> out.add(e.payload()));
        }
        w.flush(e -> out.add(e.payload()));
        List<Long> starts = new ArrayList<>();
        long total = 0;
        for (WindowResult r : out) {
            starts.add(r.windowStart());
            total += r.count();
        }
        assertEquals(List.of(-5L, 0L, 5L, 10L, 15L), starts);
        assertEquals(List.of(5L, 10L, 10L, 10L, 5L), out.stream().map(WindowResult::count).toList());
        assertEquals(40, total, "every event belongs to size/slide = 2 windows");
    }

    @Test
    void keysAreIndependent() {
        WindowOperator<Double> w = op(WindowSpec.tumbling(10), 0);
        List<WindowResult> out = new ArrayList<>();
        w.process(ev("a", 1, 1), e -> out.add(e.payload()));
        w.process(ev("b", 2, 100), e -> out.add(e.payload()));
        w.process(ev("a", 15, 3), e -> out.add(e.payload())); // closes a's [0,10)
        assertEquals(1, out.size());
        assertEquals("a", out.get(0).key());
        assertEquals(1.0, out.get(0).sum(), 1e-9);
        assertEquals(2, w.keyCount());
    }

    @Test
    void lateEventsAreCountedAndDiscarded() {
        WindowOperator<Double> w = op(WindowSpec.tumbling(10), 0);
        List<WindowResult> out = new ArrayList<>();
        w.process(ev("a", 1, 1), e -> out.add(e.payload()));
        w.process(ev("a", 12, 1), e -> out.add(e.payload()));
        w.process(ev("a", 5, 1), e -> out.add(e.payload())); // window [0,10) already emitted
        assertEquals(1, w.lateEvents());
        assertEquals(1, out.get(0).count());
    }

    @Test
    void allowedLatenessIncludesOutOfOrderEvents() {
        WindowOperator<Double> w = op(WindowSpec.tumbling(10), 5);
        List<WindowResult> out = new ArrayList<>();
        w.process(ev("a", 1, 1), e -> out.add(e.payload()));
        w.process(ev("a", 12, 1), e -> out.add(e.payload()));
        w.process(ev("a", 8, 1), e -> out.add(e.payload())); // out of order but within lateness
        assertTrue(out.isEmpty());
        w.process(ev("a", 16, 1), e -> out.add(e.payload())); // watermark 11 >= 10
        assertEquals(1, out.size());
        assertEquals(2, out.get(0).count());
        assertEquals(0, w.lateEvents());
    }

    @Test
    void gapsDoNotEmitEmptyWindows() {
        WindowOperator<Double> w = op(WindowSpec.tumbling(10), 0);
        List<WindowResult> out = new ArrayList<>();
        w.process(ev("a", 1, 1), e -> out.add(e.payload()));
        w.process(ev("a", 1_000_005, 1), e -> out.add(e.payload()));
        assertEquals(1, out.size());
        w.flush(e -> out.add(e.payload()));
        assertEquals(2, out.size());
        assertEquals(1_000_000, out.get(1).windowStart());
    }

    @Test
    void concurrentUpdatesConserveEventCounts() throws Exception {
        WindowOperator<Double> w = op(WindowSpec.sliding(100, 50), 1_000_000);
        List<WindowResult> out = Collections.synchronizedList(new ArrayList<>());
        int threads = 8;
        int perThread = 20_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int th = 0; th < threads; th++) {
            final int id = th;
            pool.submit(() -> {
                for (int i = 0; i < perThread; i++) {
                    String key = "k" + (i % 4);
                    w.process(ev(key, i + id, 1.0), e -> out.add(e.payload()));
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
        w.flush(e -> out.add(e.payload()));
        long total = 0;
        for (WindowResult r : out) {
            total += r.count();
        }
        assertEquals(0, w.lateEvents());
        assertEquals(2L * threads * perThread, total, "each event is in exactly two sliding windows");
    }
}
