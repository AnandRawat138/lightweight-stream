package lwspe.engine.backpressure;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.SystemSignals;
import lwspe.engine.metrics.RateEstimator;
import lwspe.engine.queue.EventQueue;

/**
 * Multi-signal adaptive backpressure controller (proposed mechanism).
 *
 * <h2>Signals</h2>
 * queue occupancy {@code u} (size {@code q}), queue growth rate {@code g}, arrival rate
 * {@code λ} (total and per priority class), processing rate {@code μ}, worker utilisation
 * {@code ρ}, scaling headroom, and the configured watermarks {@code L < H <= C}.
 *
 * <h2>Latency set-point</h2>
 * Instead of steering the queue towards a fixed occupancy, the controller targets a
 * queueing delay {@code D} (similar in spirit to CoDel's sojourn-time target): the target
 * queue size is {@code T = min(L·capacity, μ·D)}.
 *
 * <h2>State classification (every control tick)</h2>
 * <pre>
 *   u >= C                                                    → CRITICAL
 *   u >= H                                                    → THROTTLED
 *   q >= T and λ > 1.05·μ and ρ >= 0.9 and no scaling headroom → THROTTLED (sustained overload)
 *   u >= L and (H·cap − q)/g < horizon                         → THROTTLED (predictive)
 *   u >= L                                                    → WARNING
 *   λ > 1.05·μ and ρ >= 0.9 and g > 0                         → WARNING   (saturation, scale first)
 *   otherwise                                                 → NORMAL
 * </pre>
 * Escalation is immediate; de-escalation happens one level at a time after
 * {@code deescalateTicks} consecutive calmer classifications (hysteresis). The "no scaling
 * headroom" condition implements <em>scale first, shed later</em>: while the worker pool
 * can still grow, saturation only raises WARNING (the scaling controller's cue).
 *
 * <h2>Admission budget</h2>
 * In THROTTLED and CRITICAL the admission rate is limited to
 * {@code R = μ · clamp(1 − gain·(q − T)/(μ·horizon), minFactor, 1)}, i.e. slightly less than
 * the service rate so that the excess backlog above {@code T} drains within the horizon.
 *
 * <h2>Actions</h2>
 * <ul>
 *   <li><b>NORMAL / WARNING</b>: no regulation (one volatile read per event).</li>
 *   <li><b>THROTTLED</b>, shedding disabled (closed-loop sources that can wait): non-CRITICAL
 *       producers pass a shared pacer at rate {@code R}.</li>
 *   <li><b>THROTTLED</b>, shedding enabled (open-loop sources such as sensors, where
 *       delaying only moves the backlog to the device): the budget {@code R} is allocated
 *       by priority, CRITICAL first, using per-class arrival rates; the class at the margin is
 *       dropped probabilistically and all less important classes completely
 *       (priority-aware load shedding).</li>
 *   <li><b>CRITICAL</b>: NORMAL/LOW are dropped if shedding is enabled; HIGH events are
 *       paced and wait (signalled, not polled) until the queue is below {@code H};
 *       CRITICAL events are always admitted.</li>
 * </ul>
 */
public final class AdaptiveBackpressureController extends AbstractBackpressureController {

    private static final long WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final long MAX_PARK_NANOS = TimeUnit.MILLISECONDS.toNanos(20);
    /**
     * Slot debt older than this is forgiven. It must exceed the OS timer granularity (up to
     * ~15.6 ms on Windows by default): otherwise every oversleeping park would silently lower
     * the effective admission rate below the target.
     */
    private static final long MAX_BURST_NANOS = TimeUnit.MILLISECONDS.toNanos(20);
    private static final long MIN_PARK_NANOS = TimeUnit.MICROSECONDS.toNanos(50);
    private static final double SATURATION_UTILIZATION = 0.9;
    private static final double ARRIVAL_EXCESS = 1.05;
    private static final double[] NO_DROPS = new double[EventPriority.COUNT];

    private final EventQueue queue;
    private final double low;
    private final double high;
    private final double critical;
    private final int highLimit;
    private final boolean shedding;
    private final double horizonSeconds;
    private final double targetDelaySeconds;
    private final double gain;
    private final double minFactor;
    private final int deescalateTicks;

    private final AtomicLong nextSlotNanos = new AtomicLong();
    private final LongAdder[] offered = new LongAdder[EventPriority.COUNT];
    private volatile double throttleRate;
    private volatile double[] dropProbability = NO_DROPS;

    // control-thread state
    private final long[] lastOffered = new long[EventPriority.COUNT];
    private final RateEstimator[] classArrival = new RateEstimator[EventPriority.COUNT];
    private long lastUpdateNanos = Long.MIN_VALUE;
    private int calmTicks;

    /**
     * @param queue           regulated queue
     * @param low             low watermark (fraction)
     * @param high            high watermark (fraction)
     * @param critical        critical watermark (fraction)
     * @param shedding        whether events may be dropped (priority-aware)
     * @param horizonMillis   look-ahead for predictive throttling and backlog draining
     * @param targetDelayMillis queueing-delay set-point
     * @param gain            gain of the backlog-draining correction
     * @param minFactor       lower bound of the admission budget as a fraction of μ
     * @param deescalateTicks calm ticks required per de-escalation step
     * @param smoothingMillis time constant of the per-class arrival-rate estimators
     */
    public AdaptiveBackpressureController(EventQueue queue, double low, double high, double critical,
                                          boolean shedding, long horizonMillis, long targetDelayMillis,
                                          double gain, double minFactor, int deescalateTicks,
                                          long smoothingMillis) {
        this.queue = queue;
        this.low = low;
        this.high = high;
        this.critical = critical;
        this.highLimit = Math.max(1, (int) (queue.capacity() * high));
        this.shedding = shedding;
        this.horizonSeconds = Math.max(1, horizonMillis) / 1000.0;
        this.targetDelaySeconds = Math.max(1, targetDelayMillis) / 1000.0;
        this.gain = gain;
        this.minFactor = minFactor;
        this.deescalateTicks = deescalateTicks;
        for (int i = 0; i < offered.length; i++) {
            offered[i] = new LongAdder();
            classArrival[i] = new RateEstimator(Math.max(1, smoothingMillis) / 1000.0);
        }
    }

    @Override
    public BackpressureMode mode() {
        return BackpressureMode.ADAPTIVE;
    }

    @Override
    public Admission beforeOffer(Event<?> event) throws InterruptedException {
        int p = event.priority().ordinal();
        offered[p].increment();
        BackpressureState s = state;
        if (s == BackpressureState.NORMAL || s == BackpressureState.WARNING || released) {
            return Admission.ADMIT; // fast path: healthy system, no regulation
        }
        if (p == EventPriority.CRITICAL.ordinal()) {
            return Admission.ADMIT;
        }
        if (shedding) {
            if (s == BackpressureState.CRITICAL && p >= EventPriority.NORMAL.ordinal()) {
                shedEvents.increment();
                return Admission.DROP;
            }
            double d = dropProbability[p];
            if (d > 0 && (d >= 1.0 || ThreadLocalRandom.current().nextDouble() < d)) {
                shedEvents.increment();
                return Admission.DROP;
            }
            if (s != BackpressureState.CRITICAL) {
                return Admission.ADMIT; // within the budget allocated to this class
            }
        }
        long start = System.nanoTime();
        boolean delayed = pace(start);
        if (state == BackpressureState.CRITICAL) {
            delayed = true;
            while (!released && state == BackpressureState.CRITICAL
                    && !queue.awaitSizeBelow(highLimit, WAIT_SLICE_NANOS)) {
                // wait in bounded slices so that state changes and shutdown are observed
            }
        }
        if (delayed) {
            throttledEvents.increment();
            throttledNanos.add(System.nanoTime() - start);
        }
        return Admission.ADMIT;
    }

    /**
     * Reserves the next admission slot of the shared pacer and parks until it is due.
     *
     * @return whether the caller was delayed
     */
    private boolean pace(long now) throws InterruptedException {
        double rate = throttleRate;
        if (rate <= 0) {
            return false;
        }
        long interval = Math.max(1L, (long) (1e9 / rate));
        long slot;
        for (;;) {
            long prev = nextSlotNanos.get();
            long base = Math.max(prev, now - MAX_BURST_NANOS);
            if (nextSlotNanos.compareAndSet(prev, base + interval)) {
                slot = base;
                break;
            }
        }
        long wait = slot - now;
        if (wait < MIN_PARK_NANOS) {
            return false; // slot debt is carried by nextSlotNanos; average rate is preserved
        }
        long remaining = wait;
        while (remaining > 0 && !released && state.ordinal() >= BackpressureState.THROTTLED.ordinal()) {
            LockSupport.parkNanos(this, Math.min(remaining, MAX_PARK_NANOS));
            if (Thread.interrupted()) {
                throw new InterruptedException("interrupted while throttled");
            }
            remaining = slot - System.nanoTime();
        }
        return true;
    }

    @Override
    protected BackpressureState evaluate(SystemSignals s) {
        updateClassArrivalRates(s.nowNanos());
        double mu = Math.max(1.0, s.processingRate());
        double target = targetSize(s);
        BackpressureState raw = classify(s);
        BackpressureState current = state;
        BackpressureState next;
        if (raw.ordinal() > current.ordinal()) {
            next = raw;
            calmTicks = 0;
        } else if (raw.ordinal() < current.ordinal()) {
            calmTicks++;
            if (calmTicks >= deescalateTicks) {
                next = BackpressureState.ofOrdinal(current.ordinal() - 1);
                calmTicks = 0;
            } else {
                next = current;
            }
        } else {
            next = current;
            calmTicks = 0;
        }
        if (next.ordinal() >= BackpressureState.THROTTLED.ordinal()) {
            double excess = s.queueSize() - target;
            double factor = Math.max(minFactor, Math.min(1.0, 1.0 - gain * excess / (mu * horizonSeconds)));
            double budget = mu * factor;
            if (current.ordinal() < BackpressureState.THROTTLED.ordinal()) {
                nextSlotNanos.set(s.nowNanos()); // forget stale slots when (re-)entering
            }
            throttleRate = budget;
            dropProbability = shedding ? allocate(budget) : NO_DROPS;
        } else {
            throttleRate = 0;
            dropProbability = NO_DROPS;
        }
        return next;
    }

    /**
     * Allocates an admission budget to priority classes, most urgent first. CRITICAL is
     * never dropped (even if it alone exceeds the budget).
     *
     * @param budget admissible events/s
     * @return drop probability per class
     */
    double[] allocate(double budget) {
        double[] drop = new double[EventPriority.COUNT];
        double remaining = budget;
        for (int p = 0; p < EventPriority.COUNT; p++) {
            double lambda = classArrival[p].value();
            if (p == EventPriority.CRITICAL.ordinal()) {
                remaining -= lambda;
                continue;
            }
            if (lambda <= 0) {
                continue;
            }
            double admit = Math.max(0.0, Math.min(1.0, remaining / lambda));
            drop[p] = 1.0 - admit;
            remaining -= admit * lambda;
        }
        return drop;
    }

    private void updateClassArrivalRates(long now) {
        if (lastUpdateNanos == Long.MIN_VALUE) {
            for (int p = 0; p < offered.length; p++) {
                lastOffered[p] = offered[p].sum();
            }
            lastUpdateNanos = now;
            return;
        }
        double dt = (now - lastUpdateNanos) / 1e9;
        if (dt <= 0) {
            return;
        }
        for (int p = 0; p < offered.length; p++) {
            long c = offered[p].sum();
            classArrival[p].add(c - lastOffered[p], dt, dt);
            lastOffered[p] = c;
        }
        lastUpdateNanos = now;
    }

    /**
     * @param s measurements
     * @return target queue size {@code min(L·capacity, μ·D)} (at least 1)
     */
    double targetSize(SystemSignals s) {
        double mu = Math.max(1.0, s.processingRate());
        return Math.max(1.0, Math.min(low * s.queueCapacity(), mu * targetDelaySeconds));
    }

    /**
     * Stateless classification of one measurement (exposed for testing).
     *
     * @param s measurements
     * @return the raw state suggested by the measurements
     */
    BackpressureState classify(SystemSignals s) {
        double u = s.queueUtilization();
        if (u >= critical) {
            return BackpressureState.CRITICAL;
        }
        if (u >= high) {
            return BackpressureState.THROTTLED;
        }
        boolean saturated = s.arrivalRate() > ARRIVAL_EXCESS * s.processingRate()
                && s.workerUtilization() >= SATURATION_UTILIZATION;
        if (saturated && !s.hasScalingHeadroom() && s.queueSize() >= targetSize(s)) {
            return BackpressureState.THROTTLED;
        }
        if (u >= low) {
            double g = s.queueGrowthRate();
            if (g > 0) {
                double secondsToHigh = (high * s.queueCapacity() - s.queueSize()) / g;
                if (secondsToHigh < horizonSeconds) {
                    return BackpressureState.THROTTLED;
                }
            }
            return BackpressureState.WARNING;
        }
        if (saturated && s.queueGrowthRate() > 0) {
            return BackpressureState.WARNING;
        }
        return BackpressureState.NORMAL;
    }

    @Override
    public double throttleRate() {
        return throttleRate;
    }

    /** @return current drop probability per priority class (copy) */
    public double[] dropProbabilities() {
        return dropProbability.clone();
    }
}
