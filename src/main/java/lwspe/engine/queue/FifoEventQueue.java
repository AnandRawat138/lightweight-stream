package lwspe.engine.queue;

import java.util.Arrays;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

/**
 * Bounded first-in-first-out queue: event priority is ignored for scheduling and admission.
 * Baseline for the priority-scheduling experiments.
 */
public final class FifoEventQueue extends AbstractEventQueue {

    /**
     * @param capacity maximum number of queued events
     */
    public FifoEventQueue(int capacity) {
        super(1, capacity, filled(capacity));
    }

    private static int[] filled(int capacity) {
        int[] limits = new int[EventPriority.COUNT];
        Arrays.fill(limits, capacity);
        return limits;
    }

    @Override
    protected int levelOf(Event<?> event) {
        return 0;
    }

    @Override
    protected Event<?> takeOne(long nowNanos, boolean agedAllowed) {
        Event<?> e;
        while ((e = levels[0].poll()) == null) {
            Thread.onSpinWait(); // unreachable in practice: a permit guarantees an element
        }
        return e;
    }

    @Override
    public QueueType type() {
        return QueueType.FIFO;
    }

    @Override
    public long agedDequeues() {
        return 0;
    }
}
