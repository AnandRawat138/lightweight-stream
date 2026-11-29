package lwspe.engine.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

class EventQueueTest {

    private static Event<Integer> ev(long seq, EventPriority p, long ingestNanos) {
        Event<Integer> e = Event.of(seq, "k", (int) seq, p, seq, ingestNanos);
        e.markIngested(ingestNanos);
        return e;
    }

    private static List<Long> drain(EventQueue q) throws InterruptedException {
        List<Event<?>> out = new ArrayList<>();
        while (q.pollBatch(out, 1, 0) > 0) {
            // keep draining one at a time
        }
        List<Long> seqs = new ArrayList<>();
        for (Event<?> e : out) {
            seqs.add(e.sequence());
        }
        return seqs;
    }

    @Test
    void fifoPreservesOrderAndEnforcesCapacity() throws Exception {
        FifoEventQueue q = new FifoEventQueue(3);
        assertTrue(q.offer(ev(1, EventPriority.LOW, 0)));
        assertTrue(q.offer(ev(2, EventPriority.CRITICAL, 0)));
        assertTrue(q.offer(ev(3, EventPriority.NORMAL, 0)));
        assertFalse(q.offer(ev(4, EventPriority.CRITICAL, 0)), "FIFO has no reservation");
        assertEquals(1.0, q.utilization(), 1e-9);
        assertEquals(List.of(1L, 2L, 3L), drain(q));
        assertEquals(0, q.size());
    }

    @Test
    void pollBatchReturnsUpToMaxAndTimesOutWhenEmpty() throws Exception {
        FifoEventQueue q = new FifoEventQueue(100);
        for (int i = 0; i < 10; i++) {
            q.offer(ev(i, EventPriority.NORMAL, 0));
        }
        List<Event<?>> out = new ArrayList<>();
        assertEquals(4, q.pollBatch(out, 4, 0));
        assertEquals(6, q.pollBatch(out, 64, 0));
        long t0 = System.nanoTime();
        assertEquals(0, q.pollBatch(out, 64, TimeUnit.MILLISECONDS.toNanos(20)));
        assertTrue(System.nanoTime() - t0 >= TimeUnit.MILLISECONDS.toNanos(15));
    }

    @Test
    void priorityQueueServesMostUrgentFirst() throws Exception {
        PriorityEventQueue q = new PriorityEventQueue(100, 0.0, 0, 4);
        q.offer(ev(1, EventPriority.LOW, 0));
        q.offer(ev(2, EventPriority.NORMAL, 0));
        q.offer(ev(3, EventPriority.CRITICAL, 0));
        q.offer(ev(4, EventPriority.HIGH, 0));
        q.offer(ev(5, EventPriority.CRITICAL, 0));
        assertEquals(List.of(3L, 5L, 4L, 2L, 1L), drain(q));
    }

    @Test
    void reservedCapacityKeepsRoomForCriticalEvents() {
        PriorityEventQueue q = new PriorityEventQueue(10, 0.2, 0, 4);
        assertEquals(8, q.admissionLimit(EventPriority.LOW));
        assertEquals(10, q.admissionLimit(EventPriority.CRITICAL));
        for (int i = 0; i < 8; i++) {
            assertTrue(q.offer(ev(i, EventPriority.LOW, 0)));
        }
        assertFalse(q.offer(ev(100, EventPriority.NORMAL, 0)), "low classes blocked at 80%");
        assertTrue(q.offer(ev(101, EventPriority.CRITICAL, 0)));
        assertTrue(q.offer(ev(102, EventPriority.HIGH, 0)));
        assertFalse(q.offer(ev(103, EventPriority.CRITICAL, 0)), "physically full");
    }

    @Test
    void agingPreventsStarvationButBoundsItsShare() throws Exception {
        long aging = TimeUnit.MILLISECONDS.toNanos(10);
        PriorityEventQueue q = new PriorityEventQueue(1000, 0.0, aging, 4);
        long now = System.nanoTime();
        // An old LOW event and many fresh CRITICAL events.
        q.offer(ev(0, EventPriority.LOW, now - TimeUnit.SECONDS.toNanos(1)));
        for (int i = 1; i <= 20; i++) {
            q.offer(ev(i, EventPriority.CRITICAL, now));
        }
        List<Long> order = drain(q);
        assertEquals(0L, order.get(0), "slot 0 is an aging slot: the aged LOW event is served first");
        assertEquals(21, order.size());
        assertEquals(1, q.agedDequeues());

        // Many aged LOW events must not take more than 1/interval of the service.
        PriorityEventQueue q2 = new PriorityEventQueue(1000, 0.0, aging, 4);
        long old = System.nanoTime() - TimeUnit.SECONDS.toNanos(1);
        for (int i = 0; i < 100; i++) {
            q2.offer(ev(1000 + i, EventPriority.LOW, old));
        }
        for (int i = 0; i < 100; i++) {
            q2.offer(ev(i, EventPriority.CRITICAL, System.nanoTime()));
        }
        List<Long> o2 = drain(q2);
        long lowAmongFirst40 = o2.subList(0, 40).stream().filter(s -> s >= 1000).count();
        assertEquals(10, lowAmongFirst40, "exactly every 4th dequeue may serve an aged event");
    }

    @Test
    void awaitSizeBelowIsSignalledByConsumers() throws Exception {
        FifoEventQueue q = new FifoEventQueue(4);
        for (int i = 0; i < 4; i++) {
            q.offer(ev(i, EventPriority.NORMAL, 0));
        }
        AtomicBoolean done = new AtomicBoolean();
        Thread waiter = new Thread(() -> {
            try {
                done.set(q.awaitSizeBelow(2, TimeUnit.SECONDS.toNanos(5)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        waiter.start();
        Thread.sleep(50); // test only: let the waiter block
        assertFalse(done.get());
        q.pollBatch(new ArrayList<>(), 3, 0);
        waiter.join(2000);
        assertTrue(done.get());
        assertFalse(q.awaitSizeBelow(1, TimeUnit.MILLISECONDS.toNanos(10)), "times out while size >= 1");
    }

    @Test
    void concurrentProducersAndConsumersLoseAndDuplicateNothing() throws Exception {
        for (EventQueue q : List.of(new FifoEventQueue(256), new PriorityEventQueue(256, 0.1, 1_000_000, 4))) {
            int producers = 4;
            int perProducer = 50_000;
            int consumers = 4;
            Set<Long> seen = ConcurrentHashMap.newKeySet();
            ExecutorService pool = Executors.newFixedThreadPool(producers + consumers);
            CountDownLatch producersDone = new CountDownLatch(producers);
            AtomicBoolean duplicate = new AtomicBoolean();
            for (int p = 0; p < producers; p++) {
                final int pid = p;
                pool.submit(() -> {
                    for (int i = 0; i < perProducer; i++) {
                        long seq = (long) pid * perProducer + i;
                        Event<Integer> e = ev(seq, EventPriority.ofLevel((int) (seq % 4)), System.nanoTime());
                        while (!q.offer(e)) {
                            q.awaitSizeBelow(q.admissionLimit(e.priority()), TimeUnit.MILLISECONDS.toNanos(5));
                            e.markIngested(System.nanoTime());
                        }
                    }
                    producersDone.countDown();
                    return null;
                });
            }
            List<Future<?>> cs = new ArrayList<>();
            for (int c = 0; c < consumers; c++) {
                cs.add(pool.submit(() -> {
                    List<Event<?>> batch = new ArrayList<>();
                    while (producersDone.getCount() > 0 || q.size() > 0) {
                        batch.clear();
                        q.pollBatch(batch, 32, TimeUnit.MILLISECONDS.toNanos(5));
                        for (Event<?> e : batch) {
                            if (!seen.add(e.sequence())) {
                                duplicate.set(true);
                            }
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : cs) {
                f.get(60, TimeUnit.SECONDS);
            }
            pool.shutdown();
            assertFalse(duplicate.get(), q.type() + ": duplicate delivery");
            assertEquals(producers * perProducer, seen.size(), q.type() + ": lost events");
            Set<Long> expected = new HashSet<>();
            for (long i = 0; i < (long) producers * perProducer; i++) {
                expected.add(i);
            }
            assertEquals(expected, seen);
            assertEquals(0, q.size());
        }
    }
}
