package lwspe.engine.queue;

import java.util.List;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

/**
 * Bounded, multi-producer/multi-consumer ingress queue of the engine.
 *
 * <p>Producers use the non-blocking {@link #offer(Event)} and, when regulation requires it,
 * {@link #awaitSizeBelow(int, long)}, which waits on a condition that consumers signal
 * (no polling or sleeping). Consumers drain in batches with {@link #pollBatch(List, int, long)}
 * to amortise synchronisation.</p>
 */
public interface EventQueue {

    /**
     * Attempts to enqueue without blocking.
     *
     * @param event event to enqueue
     * @return {@code false} if the admission limit for the event's priority is reached
     */
    boolean offer(Event<?> event);

    /**
     * Waits until the queue size is strictly below {@code threshold} or the timeout expires.
     *
     * @param threshold    size bound
     * @param timeoutNanos maximum wait
     * @return {@code true} if the size is below the threshold
     * @throws InterruptedException if interrupted while waiting
     */
    boolean awaitSizeBelow(int threshold, long timeoutNanos) throws InterruptedException;

    /**
     * Removes up to {@code max} events, waiting up to {@code timeoutNanos} for the first one.
     *
     * @param out          destination list (appended to)
     * @param max          maximum number of events
     * @param timeoutNanos maximum wait for the first event
     * @return number of events added to {@code out}
     * @throws InterruptedException if interrupted while waiting
     */
    int pollBatch(List<Event<?>> out, int max, long timeoutNanos) throws InterruptedException;

    /**
     * @param priority event priority
     * @return the maximum queue size at which an event of this priority is still admitted
     */
    int admissionLimit(EventPriority priority);

    /** @return current number of queued events */
    int size();

    /** @return total capacity */
    int capacity();

    /** @return {@code size() / capacity()} */
    default double utilization() {
        return (double) size() / capacity();
    }

    /** @return the scheduling discipline */
    QueueType type();

    /** @return number of dequeues that served an aged lower-priority event ahead of order */
    long agedDequeues();
}
