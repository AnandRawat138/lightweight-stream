package lwspe.engine.queue;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

/**
 * Bounded multi-level priority queue with strict priority, bounded aging and capacity
 * reservation.
 *
 * <h2>Scheduling</h2>
 * <p>Each dequeue serves the head of the most urgent non-empty level, except on
 * <em>aging slots</em>: every {@code agingServiceInterval}-th dequeue serves the
 * lower-priority head event that has waited longest, provided it has waited more than
 * {@code agingNanos}. Consequently:</p>
 * <ul>
 *   <li>lower classes cannot be starved: once their head is older than the aging bound they
 *       receive at least {@code 1/agingServiceInterval} of the service capacity;</li>
 *   <li>the most urgent class keeps at least {@code 1 - 1/agingServiceInterval} of the
 *       capacity even under sustained overload (pure aging, where every aged event jumps the
 *       queue, would degrade into FIFO exactly when priorities matter most).</li>
 * </ul>
 *
 * <h2>Admission</h2>
 * <p>{@code CRITICAL} and {@code HIGH} events may fill the whole capacity, whereas
 * {@code NORMAL} and {@code LOW} events are only admitted while the size is below
 * {@code capacity * (1 - reservedFraction)}, so a flood of low-priority traffic cannot lock
 * critical events out of the queue.</p>
 */
public final class PriorityEventQueue extends AbstractEventQueue {

    private final long agingNanos;
    private final int agingServiceInterval;
    private final AtomicLong slotCounter = new AtomicLong();
    private final LongAdder aged = new LongAdder();

    /**
     * @param capacity             maximum number of queued events
     * @param reservedFraction     capacity fraction reserved for CRITICAL/HIGH, in [0,1)
     * @param agingNanos           waiting time after which a lower-priority head may be
     *                             promoted on an aging slot ({@code 0} disables aging)
     * @param agingServiceInterval every n-th dequeue is an aging slot ({@code >= 1})
     */
    public PriorityEventQueue(int capacity, double reservedFraction, long agingNanos, int agingServiceInterval) {
        super(EventPriority.COUNT, capacity, limits(capacity, reservedFraction));
        if (agingServiceInterval < 1) {
            throw new IllegalArgumentException("agingServiceInterval must be >= 1");
        }
        this.agingNanos = agingNanos;
        this.agingServiceInterval = agingServiceInterval;
    }

    private static int[] limits(int capacity, double reservedFraction) {
        if (reservedFraction < 0 || reservedFraction >= 1) {
            throw new IllegalArgumentException("reservedFraction must be in [0,1)");
        }
        int reducedLimit = Math.max(1, (int) Math.floor(capacity * (1.0 - reservedFraction)));
        int[] l = new int[EventPriority.COUNT];
        l[EventPriority.CRITICAL.ordinal()] = capacity;
        l[EventPriority.HIGH.ordinal()] = capacity;
        l[EventPriority.NORMAL.ordinal()] = reducedLimit;
        l[EventPriority.LOW.ordinal()] = reducedLimit;
        return l;
    }

    @Override
    protected int levelOf(Event<?> event) {
        return event.priority().ordinal();
    }

    @Override
    protected boolean needsClock() {
        return agingNanos > 0;
    }

    @Override
    protected long reserveSlots(int batchSize) {
        return agingNanos > 0 ? slotCounter.getAndAdd(batchSize) : 0L;
    }

    @Override
    protected boolean isAgingSlot(long slot) {
        return agingNanos > 0 && slot % agingServiceInterval == 0;
    }

    @Override
    protected Event<?> takeOne(long nowNanos, boolean agedAllowed) {
        for (;;) {
            if (agedAllowed) {
                int best = -1;
                long bestWait = agingNanos;
                for (int lvl = 1; lvl < levels.length; lvl++) {
                    Event<?> head = levels[lvl].peek();
                    if (head != null) {
                        long waited = nowNanos - head.ingestNanos();
                        if (waited > bestWait) {
                            bestWait = waited;
                            best = lvl;
                        }
                    }
                }
                if (best >= 0) {
                    Event<?> e = levels[best].poll();
                    if (e != null) {
                        aged.increment();
                        return e;
                    }
                }
            }
            for (int lvl = 0; lvl < levels.length; lvl++) {
                Event<?> e = levels[lvl].poll();
                if (e != null) {
                    return e;
                }
            }
            // Another consumer raced us for the element our permit refers to; it is now
            // in a different level or about to become visible. Retry.
            Thread.onSpinWait();
        }
    }

    @Override
    public QueueType type() {
        return QueueType.PRIORITY;
    }

    @Override
    public long agedDequeues() {
        return aged.sum();
    }
}
