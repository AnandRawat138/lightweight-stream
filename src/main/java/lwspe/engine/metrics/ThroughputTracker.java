package lwspe.engine.metrics;

import java.util.concurrent.atomic.LongAdder;

/**
 * Contention-free event counters ({@link LongAdder}) for the ingestion and processing path.
 * Rates are derived from the difference of two {@link Counts} snapshots.
 */
public final class ThroughputTracker {

    private final LongAdder offered = new LongAdder();
    private final LongAdder accepted = new LongAdder();
    private final LongAdder processed = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder droppedBackpressure = new LongAdder();
    private final LongAdder droppedOverflow = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAdder blockedEvents = new LongAdder();
    private final LongAdder blockedNanos = new LongAdder();

    /** An event was presented to {@code submit}. */
    public void onOffered() {
        offered.increment();
    }

    /** An event entered the queue. */
    public void onAccepted() {
        accepted.increment();
    }

    /**
     * Events left the operator chain (successfully or not).
     *
     * @param n number of events
     */
    public void onProcessed(int n) {
        processed.add(n);
    }

    /** An operator failed on an event (the event also counts as processed). */
    public void onFailed() {
        failed.increment();
    }

    /** The backpressure controller shed an event. */
    public void onDroppedByBackpressure() {
        droppedBackpressure.increment();
    }

    /** The queue was full and the overflow policy is DROP. */
    public void onDroppedByOverflow() {
        droppedOverflow.increment();
    }

    /** The engine was not running. */
    public void onRejected() {
        rejected.increment();
    }

    /**
     * A producer waited for queue space because the queue was full (overflow policy BLOCK).
     *
     * @param nanos time waited
     */
    public void onBlocked(long nanos) {
        blockedEvents.increment();
        blockedNanos.add(nanos);
    }

    /** @return a consistent-enough snapshot of all counters */
    public Counts snapshot() {
        return new Counts(offered.sum(), accepted.sum(), processed.sum(), failed.sum(),
                droppedBackpressure.sum(), droppedOverflow.sum(), rejected.sum(),
                blockedEvents.sum(), blockedNanos.sum());
    }

    /**
     * Counter values at one instant.
     *
     * @param offered             events presented to submit
     * @param accepted            events admitted to the queue
     * @param processed           events that left the operator chain (incl. failures)
     * @param failed              events on which an operator failed
     * @param droppedBackpressure events shed by the backpressure controller
     * @param droppedOverflow     events dropped because the queue was full
     * @param rejected            events rejected because the engine was not running
     * @param blockedEvents       submissions that waited for queue space
     * @param blockedNanos        total waiting time for queue space
     */
    public record Counts(long offered, long accepted, long processed, long failed,
                         long droppedBackpressure, long droppedOverflow, long rejected,
                         long blockedEvents, long blockedNanos) {

        /** All-zero counts. */
        public static final Counts ZERO = new Counts(0, 0, 0, 0, 0, 0, 0, 0, 0);

        /**
         * @param base earlier snapshot
         * @return element-wise difference {@code this - base}
         */
        public Counts minus(Counts base) {
            return new Counts(offered - base.offered, accepted - base.accepted,
                    processed - base.processed, failed - base.failed,
                    droppedBackpressure - base.droppedBackpressure,
                    droppedOverflow - base.droppedOverflow, rejected - base.rejected,
                    blockedEvents - base.blockedEvents, blockedNanos - base.blockedNanos);
        }

        /** @return total dropped events */
        public long dropped() {
            return droppedBackpressure + droppedOverflow;
        }
    }
}
