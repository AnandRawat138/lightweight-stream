package lwspe.engine.operators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

class BasicOperatorsTest {

    private static Event<Integer> ev(int v, String key) {
        return Event.of(v, key, v, EventPriority.NORMAL, v);
    }

    @Test
    void filterForwardsOnlyMatchingEvents() {
        List<Event<Integer>> out = new ArrayList<>();
        FilterOperator<Integer> f = new FilterOperator<>("pos", x -> x > 0);
        f.process(ev(-1, "a"), out::add);
        Event<Integer> keep = ev(5, "a");
        f.process(keep, out::add);
        assertEquals(1, out.size());
        assertSame(keep, out.get(0), "filter must not copy events");
        assertEquals("pos", f.name());
    }

    @Test
    void mapTransformsAndPreservesMetadata() {
        List<Event<String>> out = new ArrayList<>();
        MapOperator<Integer, String> m = new MapOperator<>("fmt", x -> "#" + x);
        Event<Integer> in = Event.of(9, "key", 9, EventPriority.HIGH, 99L);
        m.process(in, out::add);
        assertEquals("#9", out.get(0).payload());
        assertEquals(EventPriority.HIGH, out.get(0).priority());
        assertEquals(99L, out.get(0).eventTimeMillis());
        assertEquals("key", out.get(0).key());
    }

    @Test
    void aggregateComputesPerKeyStatistics() {
        AggregateOperator<Integer> agg = new AggregateOperator<>("agg", null, x -> x);
        List<Event<Integer>> out = new ArrayList<>();
        for (int v : new int[] {4, 1, 7}) {
            agg.process(ev(v, "a"), out::add);
        }
        agg.process(ev(10, "b"), out::add);
        assertEquals(4, out.size(), "aggregate is pass-through");
        AggregateOperator.AggregateSnapshot a = agg.snapshot("a");
        assertEquals(3, a.count());
        assertEquals(12.0, a.sum(), 1e-9);
        assertEquals(4.0, a.average(), 1e-9);
        assertEquals(1.0, a.min(), 1e-9);
        assertEquals(7.0, a.max(), 1e-9);
        assertEquals(1, agg.snapshot("b").count());
        assertNull(agg.snapshot("zzz"));
        assertEquals(2, agg.snapshots().size());
    }

    @Test
    void aggregateIsExactUnderConcurrentUpdates() throws Exception {
        AggregateOperator<Integer> agg = new AggregateOperator<>("agg", null, x -> x);
        int threads = 8;
        int perThread = 50_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                start.await();
                for (int i = 1; i <= perThread; i++) {
                    agg.process(ev(i, "hot"), e -> { });
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        AggregateOperator.AggregateSnapshot s = agg.snapshot("hot");
        assertEquals((long) threads * perThread, s.count());
        assertEquals(threads * (perThread * (perThread + 1.0) / 2.0), s.sum(), 1e-3);
        assertEquals(1.0, s.min(), 0);
        assertEquals(perThread, s.max(), 0);
    }

    @Test
    void tapForwardsInputAndSendsInnerOutputToSideSink() throws Exception {
        List<String> side = new ArrayList<>();
        List<Event<Integer>> main = new ArrayList<>();
        TapOperator<Integer, String> tap = new TapOperator<>("tap",
                new MapOperator<>("inner", x -> "s" + x), e -> side.add(e.payload()));
        tap.process(ev(3, "k"), main::add);
        assertEquals(1, main.size());
        assertEquals(3, main.get(0).payload());
        assertEquals(List.of("s3"), side);
    }
}
