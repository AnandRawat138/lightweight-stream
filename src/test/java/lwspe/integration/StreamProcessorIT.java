package lwspe.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import lwspe.engine.ErrorPolicy;
import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.Pipeline;
import lwspe.engine.StreamProcessor;
import lwspe.engine.backpressure.BackpressureMode;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.MetricsCollector;
import lwspe.engine.operators.WindowOperator;
import lwspe.engine.operators.WindowResult;
import lwspe.engine.operators.WindowSpec;
import lwspe.engine.queue.OverflowPolicy;
import lwspe.engine.queue.QueueType;
import lwspe.engine.scaling.WorkerMode;
import lwspe.workload.SyntheticWork;

/** End-to-end tests of the engine: ingestion → processing → output. */
class StreamProcessorIT {

    private static EngineConfig.Builder cfg() {
        return EngineConfig.builder().workers(4).queueCapacity(4096).controlIntervalMs(5);
    }

    @Test
    void everyEventIsProcessedExactlyOnceUnderConcurrentProducers() throws Exception {
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        AtomicBoolean dup = new AtomicBoolean();
        Pipeline<Long> p = Pipeline.<Long>builder("it")
                .filter("all", x -> true)
                .map("id", x -> x)
                .sink("collect", e -> {
                    if (!seen.add(e.payload())) {
                        dup.set(true);
                    }
                });
        for (QueueType qt : QueueType.values()) {
            seen.clear();
            StreamProcessor<Long> engine = StreamProcessor.create(cfg().queueType(qt).build(), p).start();
            int producers = 4;
            int per = 25_000;
            ExecutorService pool = Executors.newFixedThreadPool(producers);
            List<Future<?>> fs = new ArrayList<>();
            for (int t = 0; t < producers; t++) {
                final long base = (long) t * per;
                fs.add(pool.submit(() -> {
                    for (long i = 0; i < per; i++) {
                        EventPriority pr = EventPriority.ofLevel((int) (i % 4));
                        assertEquals(StreamProcessor.SubmitResult.ACCEPTED,
                                engine.submit(Event.of(base + i, "k", base + i, pr, i)));
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                f.get(60, TimeUnit.SECONDS);
            }
            pool.shutdown();
            StreamProcessor.ShutdownReport r = engine.shutdown();
            assertTrue(r.drained());
            assertFalse(dup.get(), "duplicate delivery");
            assertEquals(producers * per, seen.size(), qt + ": lost events");
            MetricsCollector.Measurement m = engine.metrics().measurement();
            assertEquals(producers * per, m.counts().processed());
            assertEquals(producers * per, m.counts().accepted());
            LatencyStats e2e = m.endToEnd();
            assertEquals(producers * per, e2e.count(), "latency recorded for every event");
            assertTrue(e2e.p99() >= e2e.p50() && e2e.max() >= e2e.p99());
            assertEquals(StreamProcessor.State.STOPPED, engine.state());
            assertEquals(StreamProcessor.SubmitResult.REJECTED,
                    engine.submit(Event.of(0, "k", 0L, EventPriority.NORMAL, 0)));
        }
    }

    @Test
    void operatorFailuresAreCountedLoggedAndKeptAsDeadLetters() throws Exception {
        Pipeline<Integer> p = Pipeline.<Integer>builder("err")
                .map("fragile", x -> {
                    if (x % 10 == 0) {
                        throw new IllegalArgumentException("bad " + x);
                    }
                    return x;
                })
                .sink("s", e -> { });
        StreamProcessor<Integer> engine = StreamProcessor.create(cfg().deadLetterCapacity(5).build(), p).start();
        for (int i = 0; i < 1000; i++) {
            engine.submit("k", i, EventPriority.NORMAL, i);
        }
        engine.shutdown();
        assertEquals(100, engine.errorCount());
        assertEquals(100, engine.metrics().measurement().counts().failed());
        assertEquals(1000, engine.metrics().measurement().counts().processed());
        assertEquals(5, engine.deadLetters().size(), "bounded dead-letter buffer");
        assertEquals("fragile", engine.deadLetters().get(0).operator());
        assertTrue(engine.deadLetters().get(0).error() instanceof IllegalArgumentException);
    }

    @Test
    void failFastPolicyStopsTheEngine() throws Exception {
        Pipeline<Integer> p = Pipeline.<Integer>builder("ff")
                .sink("boom", e -> {
                    throw new IllegalStateException("fatal");
                });
        StreamProcessor<Integer> engine = StreamProcessor.create(cfg().errorPolicy(ErrorPolicy.FAIL_FAST).build(), p).start();
        engine.submit("k", 1, EventPriority.NORMAL, 0);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (engine.state() != StreamProcessor.State.FAILED && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(StreamProcessor.State.FAILED, engine.state());
        assertEquals(StreamProcessor.SubmitResult.REJECTED, engine.submit("k", 2, EventPriority.NORMAL, 0));
        engine.shutdown();
    }

    @Test
    void dropOverflowPolicyCountsDroppedEvents() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Pipeline<Integer> p = Pipeline.<Integer>builder("slow")
                .sink("blocked", e -> release.await());
        StreamProcessor<Integer> engine = StreamProcessor.create(cfg().workers(1).queueCapacity(10).batchSize(1)
                .overflowPolicy(OverflowPolicy.DROP).build(), p).start();
        int dropped = 0;
        for (int i = 0; i < 100; i++) {
            if (engine.submit("k", i, EventPriority.NORMAL, 0) == StreamProcessor.SubmitResult.DROPPED) {
                dropped++;
            }
        }
        assertTrue(dropped >= 89, "queue of 10 + 1 in flight: dropped " + dropped);
        assertEquals(dropped, engine.metrics().measurement().counts().droppedOverflow());
        release.countDown();
        engine.shutdown();
    }

    @Test
    void shutdownWithoutDrainReportsUnprocessedEvents() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Pipeline<Integer> p = Pipeline.<Integer>builder("nodrain").sink("wait", e -> release.await(200, TimeUnit.MILLISECONDS));
        StreamProcessor<Integer> engine = StreamProcessor.create(cfg().workers(1).batchSize(1).drainOnShutdown(false)
                .build(), p).start();
        for (int i = 0; i < 50; i++) {
            engine.submit("k", i, EventPriority.NORMAL, 0);
        }
        StreamProcessor.ShutdownReport r = engine.shutdown();
        assertFalse(r.drained());
        assertTrue(r.unprocessedEvents() > 0);
        release.countDown();
    }

    @Test
    void windowResultsAreFlushedAtShutdown() throws Exception {
        List<WindowResult> out = java.util.Collections.synchronizedList(new ArrayList<>());
        WindowOperator<Double> w = new WindowOperator<>("w", WindowSpec.tumbling(100), null, x -> x, 0);
        Pipeline<Double> p = Pipeline.<Double>builder("win").then(w).sink("out", e -> out.add(e.payload()));
        StreamProcessor<Double> engine = StreamProcessor.create(cfg().workers(1).build(), p).start();
        for (int t = 0; t < 250; t++) {
            engine.submit("sensor", 1.0, EventPriority.NORMAL, t);
        }
        engine.shutdown();
        assertEquals(3, out.size());
        assertEquals(250, out.stream().mapToLong(WindowResult::count).sum());
    }

    @Test
    void adaptiveScalingAddsWorkersUnderLoadAndRemovesThemWhenIdle() throws Exception {
        Pipeline<Integer> p = Pipeline.<Integer>builder("cpu")
                .map("burn", x -> (int) SyntheticWork.burn(20_000, x))
                .sink("s", e -> { });
        EngineConfig c = cfg().workerMode(WorkerMode.ADAPTIVE).minWorkers(1).maxWorkers(4)
                .scalingIntervalMs(20).scalingCooldownMs(40).scalingSustainTicks(2).queueCapacity(100_000).build();
        StreamProcessor<Integer> engine = StreamProcessor.create(c, p).start();
        assertEquals(1, engine.activeWorkers());
        AtomicLong submitted = new AtomicLong();
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        while (System.nanoTime() < end) {
            engine.submit("k", (int) submitted.incrementAndGet(), EventPriority.NORMAL, 0);
        }
        int peak = engine.activeWorkers();
        assertTrue(engine.scaleUps() > 0, "expected scale-ups under saturation");
        assertTrue(peak > 1, "active workers " + peak);
        assertTrue(engine.awaitIdle(30_000));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (engine.activeWorkers() > 1 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(1, engine.activeWorkers(), "scaled back down when idle");
        assertTrue(engine.scaleDowns() > 0);
        assertFalse(engine.scalingEvents().isEmpty());
        engine.shutdown();
        assertEquals(submitted.get(), engine.metrics().measurement().counts().processed());
    }

    @Test
    void adaptiveBackpressureShedsLowPriorityEventsWhenOverloaded() throws Exception {
        Pipeline<Integer> p = Pipeline.<Integer>builder("slow")
                .map("burn", x -> (int) SyntheticWork.burn(50_000, x))
                .sink("s", e -> { });
        EngineConfig c = cfg().workers(1).queueCapacity(2000).backpressureMode(BackpressureMode.ADAPTIVE)
                .sheddingEnabled(true).deescalateTicks(2).build();
        StreamProcessor<Integer> engine = StreamProcessor.create(c, p).start();
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        int i = 0;
        while (System.nanoTime() < end) {
            engine.submit("k", i, i % 2 == 0 ? EventPriority.LOW : EventPriority.CRITICAL, 0);
            i++;
        }
        engine.shutdown();
        var bp = engine.backpressure().stats();
        assertTrue(bp.shedEvents() > 0, "LOW events must be shed in CRITICAL state");
        assertTrue(bp.transitions() > 0);
        assertEquals(bp.shedEvents(), engine.metrics().measurement().counts().droppedBackpressure());
        assertTrue(engine.metrics().measurement().queueUtilizationMax() <= 1.0);
    }

    @Test
    void engineRejectsDoubleStart() {
        StreamProcessor<Integer> engine = StreamProcessor.create(cfg().build(),
                Pipeline.<Integer>builder("x").build()).start();
        assertThrows(IllegalStateException.class, engine::start);
        engine.shutdown();
        assertEquals(engine.shutdown(), engine.shutdown(), "idempotent shutdown");
    }
}
