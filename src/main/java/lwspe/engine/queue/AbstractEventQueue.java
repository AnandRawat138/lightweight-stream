package lwspe.engine.queue;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

/**
 * Shared mechanics of the FIFO and priority queues, so that comparing them isolates the
 * scheduling policy only.
 *
 * <ul>
 *   <li>Storage: one lock-free {@link ConcurrentLinkedQueue} per level.</li>
 *   <li>Capacity: a CAS-maintained size counter with per-priority admission limits.</li>
 *   <li>Consumers block on a {@link Semaphore} whose permits equal the number of queued
 *       events; batch draining acquires several permits at once.</li>
 *   <li>Producers waiting for space block on a {@link Condition}; consumers only touch the
 *       lock when a producer is actually waiting.</li>
 * </ul>
 */
abstract class AbstractEventQueue implements EventQueue {

    protected final ConcurrentLinkedQueue<Event<?>>[] levels;
    private final int capacity;
    private final int[] admissionLimits;
    private final AtomicInteger size = new AtomicInteger();
    private final Semaphore available = new Semaphore(0, false);

    private final ReentrantLock spaceLock = new ReentrantLock();
    private final Condition spaceAvailable = spaceLock.newCondition();
    private final AtomicInteger spaceWaiters = new AtomicInteger();
    private volatile int wakeThreshold;

    @SuppressWarnings("unchecked")
    AbstractEventQueue(int levelCount, int capacity, int[] admissionLimits) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.levels = new ConcurrentLinkedQueue[levelCount];
        for (int i = 0; i < levelCount; i++) {
            levels[i] = new ConcurrentLinkedQueue<>();
        }
        this.capacity = capacity;
        this.admissionLimits = admissionLimits.clone();
    }

    /** @return the storage level for an event */
    protected abstract int levelOf(Event<?> event);

    /**
     * Removes exactly one event; a semaphore permit guarantees one exists.
     *
     * @param nowNanos    timestamp taken once per batch
     * @param agedAllowed whether this dequeue slot may serve an aged lower-priority event
     * @return the event (never {@code null})
     */
    protected abstract Event<?> takeOne(long nowNanos, boolean agedAllowed);

    /**
     * @param batchSize number of events in the current batch
     * @return index of the first dequeue slot of this batch (for aging slots)
     */
    protected long reserveSlots(int batchSize) {
        return 0;
    }

    /** @return whether takeOne needs a timestamp */
    protected boolean needsClock() {
        return false;
    }

    @Override
    public final boolean offer(Event<?> event) {
        int limit = admissionLimits[event.priority().ordinal()];
        for (;;) {
            int s = size.get();
            if (s >= limit) {
                return false;
            }
            if (size.compareAndSet(s, s + 1)) {
                break;
            }
        }
        levels[levelOf(event)].offer(event);
        available.release();
        return true;
    }

    @Override
    public final boolean awaitSizeBelow(int threshold, long timeoutNanos) throws InterruptedException {
        if (size.get() < threshold) {
            return true;
        }
        spaceLock.lockInterruptibly();
        try {
            spaceWaiters.incrementAndGet();
            if (threshold > wakeThreshold) {
                wakeThreshold = threshold;
            }
            long nanos = timeoutNanos;
            while (size.get() >= threshold) {
                if (nanos <= 0L) {
                    return false;
                }
                nanos = spaceAvailable.awaitNanos(nanos);
            }
            return true;
        } finally {
            if (spaceWaiters.decrementAndGet() == 0) {
                wakeThreshold = 0;
            }
            spaceLock.unlock();
        }
    }

    @Override
    public final int pollBatch(List<Event<?>> out, int max, long timeoutNanos) throws InterruptedException {
        if (!available.tryAcquire(timeoutNanos, TimeUnit.NANOSECONDS)) {
            return 0;
        }
        int got = 1;
        int extra = Math.min(max - 1, available.availablePermits());
        if (extra > 0 && available.tryAcquire(extra)) {
            got += extra;
        }
        long now = needsClock() ? System.nanoTime() : 0L;
        long slot = reserveSlots(got);
        for (int i = 0; i < got; i++) {
            out.add(takeOne(now, isAgingSlot(slot + i)));
        }
        int newSize = size.addAndGet(-got);
        if (spaceWaiters.get() > 0 && newSize < wakeThreshold) {
            spaceLock.lock();
            try {
                spaceAvailable.signalAll();
            } finally {
                spaceLock.unlock();
            }
        }
        return got;
    }

    /**
     * @param slot global dequeue slot index
     * @return whether the slot may serve an aged event
     */
    protected boolean isAgingSlot(long slot) {
        return false;
    }

    @Override
    public final int admissionLimit(EventPriority priority) {
        return admissionLimits[priority.ordinal()];
    }

    @Override
    public final int size() {
        return size.get();
    }

    @Override
    public final int capacity() {
        return capacity;
    }
}
