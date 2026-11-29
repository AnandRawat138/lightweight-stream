package lwspe.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.engine.backpressure.AdaptiveBackpressureController;
import lwspe.engine.backpressure.BackpressureController;
import lwspe.engine.backpressure.FixedBackpressureController;
import lwspe.engine.backpressure.NoBackpressureController;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.MetricsCollector;
import lwspe.engine.metrics.RateEstimator;
import lwspe.engine.metrics.ThroughputTracker;
import lwspe.engine.metrics.TimeSeriesSample;
import lwspe.engine.queue.EventQueue;
import lwspe.engine.queue.FifoEventQueue;
import lwspe.engine.queue.OverflowPolicy;
import lwspe.engine.queue.PriorityEventQueue;
import lwspe.engine.scaling.AdaptiveScalingController;
import lwspe.engine.scaling.ScalingEvent;
import lwspe.engine.scaling.WorkerManager;
import lwspe.engine.scaling.WorkerMode;

/**
 * The lightweight single-process stream processing engine.
 *
 * <h2>Architecture</h2>
 * <pre>
 *  producers ──submit()──▶ [BackpressureController] ──▶ [EventQueue (FIFO | PRIORITY)]
 *                                                              │ pollBatch
 *                                       WorkerManager: N pre-started workers, k active
 *                                                              │
 *                                         fused Pipeline (filter → map → window → … → sink)
 *  control loop (every engine.control.intervalMs): measure → SystemSignals
 *        ├─▶ BackpressureController.update()   (state machine, throttle rate)
 *        ├─▶ AdaptiveScalingController.decide() (active worker count)
 *        └─▶ MetricsCollector / time series
 * </pre>
 *
 * <h2>Thread safety</h2>
 * {@link #submit(Event)} may be called concurrently by any number of producer threads.
 * Operators are invoked concurrently by workers (see {@link Operator}).
 *
 * <h2>Ordering</h2>
 * With more than one worker, events are processed in parallel, so per-key processing order
 * is not guaranteed (windows use event time and tolerate this; see the documentation).
 *
 * @param <I> payload type accepted by the pipeline
 */
public final class StreamProcessor<I> implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(StreamProcessor.class.getName());
    private static final int LOGGED_ERRORS_WITH_STACK = 10;
    private static final long SUBMIT_WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final int COUNTER_STRIDE = 16; // longs per worker slot (cache-line padding)

    /** Lifecycle state. */
    public enum State {
        /** Constructed, not started. */
        CREATED,
        /** Accepting and processing events. */
        RUNNING,
        /** Shutdown in progress: no new events accepted. */
        DRAINING,
        /** Terminated. */
        STOPPED,
        /** An operator failed under {@link ErrorPolicy#FAIL_FAST}; shutting down. */
        FAILED
    }

    /** Outcome of {@link #submit(Event)}. */
    public enum SubmitResult {
        /** The event was queued. */
        ACCEPTED,
        /** The event was dropped by load shedding or the DROP overflow policy. */
        DROPPED,
        /** The engine is not running. */
        REJECTED
    }

    /**
     * An event on which an operator failed.
     *
     * @param event    the input event
     * @param operator name of the failing operator
     * @param error    the failure
     */
    public record FailedEvent(Event<?> event, String operator, Throwable error) {
    }

    /**
     * Result of a shutdown.
     *
     * @param drained             whether all accepted events were processed
     * @param unprocessedEvents   events still queued when the workers stopped
     * @param shutdownMillis      duration of the shutdown
     * @param workersStoppedCleanly whether all workers terminated within the timeout
     */
    public record ShutdownReport(boolean drained, long unprocessedEvents, long shutdownMillis,
                                 boolean workersStoppedCleanly) {
    }

    private final EngineConfig config;
    private final Pipeline<I> pipeline;
    private final EventQueue queue;
    private final BackpressureController backpressure;
    private final AdaptiveScalingController scaler;
    private final WorkerManager workers;
    private final MetricsCollector metrics;
    private final ScheduledExecutorService control;
    private final AtomicReference<State> state = new AtomicReference<>(State.CREATED);
    private final AtomicInteger activeSubmitters = new AtomicInteger();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    private final AtomicBoolean failureShutdownStarted = new AtomicBoolean();
    private final ArrayDeque<FailedEvent> deadLetters = new ArrayDeque<>();
    private final long[] sampleCounters;
    private final boolean latencyEnabled;
    private final int sampleEvery;
    private volatile ShutdownReport shutdownReport;

    // control-loop state (control thread only)
    private long startNanos;
    private long lastTickNanos;
    private long lastScaleNanos;
    private long lastSampleNanos;
    private long lastSampleCpu;
    private ThroughputTracker.Counts lastCounts = ThroughputTracker.Counts.ZERO;
    private long lastBusyNanos;
    private int lastQueueSize;
    private final RateEstimator arrivalEst;
    private final RateEstimator processingEst;
    private final RateEstimator growthEst;
    private final RateEstimator utilizationEst;
    private volatile SystemSignals lastSignals;

    private StreamProcessor(EngineConfig config, Pipeline<I> pipeline) {
        this.config = Objects.requireNonNull(config, "config");
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
        this.queue = switch (config.queueType()) {
            case FIFO -> new FifoEventQueue(config.queueCapacity());
            case PRIORITY -> new PriorityEventQueue(config.queueCapacity(), config.reservedFraction(),
                    TimeUnit.MILLISECONDS.toNanos(config.agingMs()), config.agingServiceInterval());
        };
        this.backpressure = switch (config.backpressureMode()) {
            case DISABLED -> new NoBackpressureController();
            case FIXED -> new FixedBackpressureController(queue, config.lowWatermark(), config.highWatermark());
            case ADAPTIVE -> new AdaptiveBackpressureController(queue, config.lowWatermark(),
                    config.highWatermark(), config.criticalWatermark(), config.sheddingEnabled(),
                    config.predictionHorizonMs(), config.targetDelayMs(), config.throttleGain(),
                    config.minThrottleFactor(), config.deescalateTicks(), config.smoothingMs());
        };
        this.scaler = config.workerMode() == WorkerMode.ADAPTIVE
                ? new AdaptiveScalingController(config.minWorkers(), config.maxWorkers(),
                        config.scaleUpQueueThreshold(), config.scaleDownQueueThreshold(),
                        config.targetUtilization(), config.scalingCooldownMs(),
                        config.scalingSustainTicks(), config.scaleUpStep())
                : null;
        int pool = config.threadPoolSize();
        this.metrics = new MetricsCollector(pool + 1, config.latencySampleEvery(), config.timeSeriesMaxSamples());
        this.sampleEvery = config.latencySampleEvery();
        this.latencyEnabled = sampleEvery > 0;
        this.sampleCounters = new long[(pool + 1) * COUNTER_STRIDE];
        this.workers = new WorkerManager(config.name(), pool, config.initialWorkers(), queue,
                config.batchSize(), config.pollTimeoutMs(), this::handleBatch);
        double tau = config.smoothingMs() / 1000.0;
        this.arrivalEst = new RateEstimator(tau);
        this.processingEst = new RateEstimator(tau);
        this.growthEst = new RateEstimator(tau);
        this.utilizationEst = new RateEstimator(tau);
        this.control = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, config.name() + "-control");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Creates an engine (not yet started).
     *
     * @param config   validated configuration
     * @param pipeline the processing pipeline
     * @param <I>      input payload type
     * @return the engine
     */
    public static <I> StreamProcessor<I> create(EngineConfig config, Pipeline<I> pipeline) {
        return new StreamProcessor<>(config, pipeline);
    }

    /**
     * Opens the pipeline, starts workers and the control loop.
     *
     * @return this engine
     * @throws IllegalStateException if already started
     * @throws OperatorException     if an operator fails to open
     */
    public StreamProcessor<I> start() {
        if (!state.compareAndSet(State.CREATED, State.RUNNING)) {
            throw new IllegalStateException("Engine can only be started once (state " + state.get() + ")");
        }
        try {
            pipeline.open();
        } catch (RuntimeException e) {
            state.set(State.STOPPED);
            throw e;
        }
        startNanos = System.nanoTime();
        lastTickNanos = startNanos;
        lastScaleNanos = startNanos;
        lastSampleNanos = startNanos;
        lastSampleCpu = metrics.resources().processCpuNanos();
        metrics.startMeasurement(false);
        workers.start();
        control.scheduleAtFixedRate(this::controlTick, config.controlIntervalMs(),
                config.controlIntervalMs(), TimeUnit.MILLISECONDS);
        LOG.info(() -> "Engine '" + config.name() + "' started: " + config.describe());
        return this;
    }

    /**
     * Submits an event. May block according to the backpressure mode and overflow policy.
     *
     * @param event the event (its creation timestamp must already be set)
     * @return the outcome
     * @throws InterruptedException if interrupted while regulated or waiting for space
     */
    @SuppressWarnings("unchecked")
    public SubmitResult submit(Event<I> event) throws InterruptedException {
        activeSubmitters.incrementAndGet();
        try {
            ThroughputTracker t = metrics.throughput();
            if (state.get() != State.RUNNING) {
                t.onRejected();
                return SubmitResult.REJECTED;
            }
            t.onOffered();
            if (backpressure.beforeOffer(event) == BackpressureController.Admission.DROP) {
                t.onDroppedByBackpressure();
                return SubmitResult.DROPPED;
            }
            event.markIngested(System.nanoTime());
            if (queue.offer(event)) {
                t.onAccepted();
                return SubmitResult.ACCEPTED;
            }
            if (config.overflowPolicy() == OverflowPolicy.DROP) {
                t.onDroppedByOverflow();
                return SubmitResult.DROPPED;
            }
            long blockStart = System.nanoTime();
            int limit = queue.admissionLimit(event.priority());
            for (;;) {
                if (state.get() != State.RUNNING) {
                    t.onRejected();
                    return SubmitResult.REJECTED;
                }
                queue.awaitSizeBelow(limit, SUBMIT_WAIT_SLICE_NANOS);
                event.markIngested(System.nanoTime());
                if (queue.offer(event)) {
                    t.onBlocked(System.nanoTime() - blockStart);
                    t.onAccepted();
                    return SubmitResult.ACCEPTED;
                }
            }
        } finally {
            activeSubmitters.decrementAndGet();
        }
    }

    /**
     * Convenience: wraps a payload into an event created now and submits it.
     *
     * @param key             grouping key
     * @param payload         payload
     * @param priority        priority
     * @param eventTimeMillis event time
     * @return the outcome
     * @throws InterruptedException if interrupted
     */
    public SubmitResult submit(String key, I payload, EventPriority priority, long eventTimeMillis)
            throws InterruptedException {
        return submit(Event.of(sequence.getAndIncrement(), key, payload, priority, eventTimeMillis));
    }

    /** Worker callback: runs every event of a batch through the fused pipeline. */
    @SuppressWarnings("unchecked")
    private void handleBatch(List<Event<?>> batch, int workerIndex) {
        int slot = workerIndex * COUNTER_STRIDE;
        long t = latencyEnabled ? System.nanoTime() : 0L;
        for (int i = 0, n = batch.size(); i < n; i++) {
            Event<I> e = (Event<I>) batch.get(i);
            if (latencyEnabled) {
                e.markDequeued(t);
            }
            try {
                pipeline.process(e);
            } catch (OperatorException ex) {
                onOperatorError(e, ex);
            } catch (RuntimeException ex) {
                onOperatorError(e, new OperatorException(pipeline.name(), ex));
            }
            if (latencyEnabled) {
                long t2 = System.nanoTime();
                e.markCompleted(t2);
                if (++sampleCounters[slot] % sampleEvery == 0) {
                    metrics.recordCompletion(e, workerIndex);
                }
                t = t2;
            }
        }
        metrics.throughput().onProcessed(batch.size());
    }

    private void onOperatorError(Event<?> event, OperatorException ex) {
        metrics.throughput().onFailed();
        long n = errorCount.incrementAndGet();
        if (config.deadLetterCapacity() > 0) {
            synchronized (deadLetters) {
                if (deadLetters.size() >= config.deadLetterCapacity()) {
                    deadLetters.pollFirst();
                }
                deadLetters.addLast(new FailedEvent(event, ex.operatorName(), ex.getCause()));
            }
        }
        if (n <= LOGGED_ERRORS_WITH_STACK) {
            LOG.log(Level.WARNING, "Operator '" + ex.operatorName() + "' failed on " + event
                    + " (error #" + n + ")", ex.getCause());
        } else if (n % 10_000 == 0) {
            LOG.warning("Operator failures so far: " + n + " (latest in '" + ex.operatorName() + "': "
                    + ex.getCause() + ")");
        }
        if (config.errorPolicy() == ErrorPolicy.FAIL_FAST
                && failureShutdownStarted.compareAndSet(false, true)) {
            state.set(State.FAILED);
            LOG.severe("FAIL_FAST error policy: shutting down engine after failure in '" + ex.operatorName() + "'");
            Thread t = new Thread(this::shutdown, config.name() + "-failfast-shutdown");
            t.setDaemon(true);
            t.start();
        }
    }

    /** One control-loop iteration: measure, regulate, scale, sample. Never throws. */
    private void controlTick() {
        try {
            long now = System.nanoTime();
            double dt = (now - lastTickNanos) / 1e9;
            if (dt <= 0) {
                return;
            }
            ThroughputTracker.Counts c = metrics.throughput().snapshot();
            int size = queue.size();
            int active = workers.activeWorkers();
            long busy = workers.totalBusyNanos();
            // Time-weighted ratio estimators: robust to irregular tick spacing (timer granularity).
            arrivalEst.add(c.offered() - lastCounts.offered(), dt, dt);
            processingEst.add(c.processed() - lastCounts.processed(), dt, dt);
            growthEst.add(size - lastQueueSize, dt, dt);
            utilizationEst.add((busy - lastBusyNanos) / 1e9, dt * active, dt);
            double arrivalEwma = arrivalEst.value();
            double processingEwma = processingEst.value();
            double growthEwma = growthEst.value();
            double utilizationEwma = Math.min(1.0, Math.max(0.0, utilizationEst.value()));
            lastCounts = c;
            lastQueueSize = size;
            lastBusyNanos = busy;
            lastTickNanos = now;

            SystemSignals s = new SystemSignals(now, size, queue.capacity(), growthEwma, arrivalEwma,
                    processingEwma, utilizationEwma, active, scaler == null ? active : config.maxWorkers());
            lastSignals = s;
            backpressure.update(s);

            if (scaler != null && now - lastScaleNanos >= TimeUnit.MILLISECONDS.toNanos(config.scalingIntervalMs())) {
                lastScaleNanos = now;
                int desired = scaler.decide(s);
                if (desired != active) {
                    workers.setActiveWorkers(desired);
                    LOG.fine(() -> "Scaled workers " + active + " -> " + desired);
                }
            }

            long heapUsed = metrics.resources().heapUsed();
            long heapCommitted = metrics.resources().heapCommitted();
            metrics.onControlSample(s.queueUtilization(), workers.activeWorkers(), heapUsed, heapCommitted);

            if (now - lastSampleNanos >= TimeUnit.MILLISECONDS.toNanos(config.timeSeriesIntervalMs())) {
                long cpu = metrics.resources().processCpuNanos();
                double cpuUtil = metrics.resources().cpuUtilization(
                        lastSampleCpu < 0 ? -1 : cpu - lastSampleCpu, now - lastSampleNanos);
                lastSampleCpu = cpu;
                lastSampleNanos = now;
                metrics.timeSeries().add(new TimeSeriesSample(
                        TimeUnit.NANOSECONDS.toMillis(now - startNanos), size, s.queueUtilization(),
                        backpressure.state(), workers.activeWorkers(), arrivalEwma, processingEwma,
                        utilizationEwma, c.processed(), c.dropped(), backpressure.throttleRate(),
                        cpuUtil, heapUsed, heapCommitted));
            }
        } catch (Throwable t) { // a dying scheduled task would silently stop all control
            LOG.log(Level.SEVERE, "Control loop iteration failed", t);
        }
    }

    /**
     * Waits until every accepted event has been processed.
     *
     * @param timeoutMillis maximum wait
     * @return {@code true} if the engine is idle
     */
    public boolean awaitIdle(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (;;) {
            ThroughputTracker.Counts c = metrics.throughput().snapshot();
            if (c.processed() >= c.accepted() && queue.size() == 0) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            // Cold path (shutdown / tests only): a short timed park is acceptable here.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    /**
     * Graceful shutdown: stop ingestion, optionally drain in-flight events, stop workers,
     * flush stateful operators (end-of-stream), close operators and stop the control loop.
     * Idempotent; concurrent callers receive the same report.
     *
     * @return the shutdown report
     */
    public synchronized ShutdownReport shutdown() {
        if (shutdownReport != null) {
            return shutdownReport;
        }
        long t0 = System.nanoTime();
        State prev = state.get();
        if (prev == State.CREATED) {
            state.set(State.STOPPED);
            control.shutdownNow();
            shutdownReport = new ShutdownReport(true, 0, 0, true);
            return shutdownReport;
        }
        if (prev == State.RUNNING) {
            state.set(State.DRAINING);
        }
        LOG.info(() -> "Engine '" + config.name() + "' shutting down (drain=" + config.drainOnShutdown() + ")");
        backpressure.release();

        long deadline = t0 + TimeUnit.MILLISECONDS.toNanos(config.shutdownTimeoutMs());
        while (activeSubmitters.get() > 0 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        boolean drained = !config.drainOnShutdown()
                || awaitIdle(Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
        boolean clean = workers.stop(Math.max(1000, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
        long unprocessed = queue.size();
        if (!drained || unprocessed > 0) {
            LOG.warning("Shutdown left " + unprocessed + " unprocessed events in the queue (drained=" + drained + ")");
        }
        try {
            pipeline.flush();
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Pipeline flush failed during shutdown", e);
        }
        try {
            pipeline.close();
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Pipeline close failed during shutdown", e);
        }
        control.shutdownNow();
        try {
            control.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        controlTick(); // final sample, after the control thread has stopped
        if (state.get() != State.FAILED) {
            state.set(State.STOPPED);
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        shutdownReport = new ShutdownReport(drained && unprocessed == 0, unprocessed, ms, clean);
        LOG.info(() -> "Engine '" + config.name() + "' stopped: " + shutdownReport);
        return shutdownReport;
    }

    /** Equivalent to {@link #shutdown()}. */
    @Override
    public void close() {
        shutdown();
    }

    /**
     * Registers a JVM shutdown hook (Ctrl+C / SIGINT / SIGTERM) that shuts the engine down
     * gracefully.
     *
     * @param onShutdown optional extra action run after the engine stopped (may be null)
     * @return the hook thread
     */
    public Thread registerShutdownHook(Runnable onShutdown) {
        Thread hook = new Thread(() -> {
            shutdown();
            if (onShutdown != null) {
                onShutdown.run();
            }
        }, config.name() + "-shutdown-hook");
        Runtime.getRuntime().addShutdownHook(hook);
        return hook;
    }

    // ---------------------------------------------------------------------------- accessors

    /** @return lifecycle state */
    public State state() {
        return state.get();
    }

    /** @return configuration */
    public EngineConfig config() {
        return config;
    }

    /** @return the pipeline */
    public Pipeline<I> pipeline() {
        return pipeline;
    }

    /** @return metrics registry */
    public MetricsCollector metrics() {
        return metrics;
    }

    /** @return the ingress queue */
    public EventQueue queue() {
        return queue;
    }

    /** @return the backpressure controller */
    public BackpressureController backpressure() {
        return backpressure;
    }

    /** @return current number of active workers */
    public int activeWorkers() {
        return workers.activeWorkers();
    }

    /** @return cumulative time workers spent inside the operator chain, in ns */
    public long workerBusyNanos() {
        return workers.totalBusyNanos();
    }

    /** @return cumulative CPU time of all worker threads in ns (-1 if unsupported) */
    public long workerCpuNanos() {
        return workers.totalCpuNanos();
    }

    /** @return number of unexpected worker interrupts (logged and ignored) */
    public long unexpectedWorkerInterrupts() {
        return workers.unexpectedInterrupts();
    }

    /** @return scaling actions so far (empty in FIXED mode) */
    public List<ScalingEvent> scalingEvents() {
        return scaler == null ? List.of() : scaler.events();
    }

    /** @return number of scale-ups (0 in FIXED mode) */
    public long scaleUps() {
        return scaler == null ? 0 : scaler.scaleUps();
    }

    /** @return number of scale-downs (0 in FIXED mode) */
    public long scaleDowns() {
        return scaler == null ? 0 : scaler.scaleDowns();
    }

    /** @return the last control-loop measurement, or {@code null} before the first tick */
    public SystemSignals lastSignals() {
        return lastSignals;
    }

    /** @return total operator failures */
    public long errorCount() {
        return errorCount.get();
    }

    /** @return a copy of the most recent failed events (bounded) */
    public List<FailedEvent> deadLetters() {
        synchronized (deadLetters) {
            return new ArrayList<>(deadLetters);
        }
    }

    /** @return engine start time on the {@link System#nanoTime()} clock */
    public long startNanos() {
        return startNanos;
    }
}
