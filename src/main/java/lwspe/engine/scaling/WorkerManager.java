package lwspe.engine.scaling;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.engine.Event;
import lwspe.engine.queue.EventQueue;

/**
 * Owns a fixed set of pre-started worker threads and controls how many of them are
 * <em>active</em>.
 *
 * <p>Threads are created exactly once at {@link #start()}; scaling never creates or
 * destroys threads. Worker {@code i} is active iff {@code i < activeTarget}. Inactive
 * workers block on a {@link Condition} and are woken when the target increases; an active
 * worker that becomes inactive finishes its current batch first, so no event is lost or
 * duplicated by a scaling action.</p>
 */
public final class WorkerManager {

    private static final Logger LOG = Logger.getLogger(WorkerManager.class.getName());

    /** Processes one dequeued batch; must not throw (errors are handled inside). */
    @FunctionalInterface
    public interface BatchHandler {
        /**
         * @param batch       dequeued events (the list is reused after the call returns)
         * @param workerIndex index of the calling worker (used as metrics stripe)
         */
        void handle(List<Event<?>> batch, int workerIndex);
    }

    private final String name;
    private final EventQueue queue;
    private final int batchSize;
    private final long pollTimeoutNanos;
    private final BatchHandler handler;
    private final Worker[] workers;

    private final ReentrantLock activationLock = new ReentrantLock();
    private final Condition activationChanged = activationLock.newCondition();
    private volatile int activeTarget;
    private volatile boolean running;

    /**
     * @param name           thread name prefix
     * @param poolSize       number of threads to pre-start (max workers)
     * @param initialActive  initially active workers
     * @param queue          queue to drain
     * @param batchSize      max events per poll
     * @param pollTimeoutMs  idle poll timeout
     * @param handler        batch processor
     */
    public WorkerManager(String name, int poolSize, int initialActive, EventQueue queue,
                         int batchSize, long pollTimeoutMs, BatchHandler handler) {
        if (poolSize < 1 || initialActive < 1 || initialActive > poolSize) {
            throw new IllegalArgumentException("require 1 <= initialActive <= poolSize");
        }
        this.name = name;
        this.queue = queue;
        this.batchSize = batchSize;
        this.pollTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(pollTimeoutMs);
        this.handler = handler;
        this.workers = new Worker[poolSize];
        this.activeTarget = initialActive;
    }

    /** Starts all worker threads. */
    public synchronized void start() {
        if (running) {
            throw new IllegalStateException("already started");
        }
        running = true;
        for (int i = 0; i < workers.length; i++) {
            Worker w = new Worker(i);
            Thread t = new Thread(w, name + "-worker-" + i);
            t.setDaemon(false);
            t.setUncaughtExceptionHandler((th, ex) ->
                    LOG.log(Level.SEVERE, "Worker thread " + th.getName() + " terminated abnormally", ex));
            w.thread = t;
            workers[i] = w;
            t.start();
        }
        LOG.fine(() -> "Started " + workers.length + " worker threads, " + activeTarget + " active");
    }

    /**
     * Changes the number of active workers (clamped to {@code [1, poolSize]}).
     *
     * @param n desired active workers
     * @return the applied value
     */
    public int setActiveWorkers(int n) {
        int clamped = Math.max(1, Math.min(workers.length, n));
        activationLock.lock();
        try {
            activeTarget = clamped;
            activationChanged.signalAll();
        } finally {
            activationLock.unlock();
        }
        return clamped;
    }

    /** @return the current active-worker target */
    public int activeWorkers() {
        return activeTarget;
    }

    /** @return the number of pre-started threads */
    public int poolSize() {
        return workers.length;
    }

    /** @return cumulative time all workers spent processing batches, in ns */
    public long totalBusyNanos() {
        long sum = 0;
        for (Worker w : workers) {
            if (w != null) {
                sum += w.busyNanos;
            }
        }
        return sum;
    }

    /**
     * Total CPU time consumed by all worker threads (including time spent polling the queue
     * and parked-thread bookkeeping), or -1 if the JVM does not support thread CPU time.
     *
     * @return worker CPU time in ns
     */
    public long totalCpuNanos() {
        ThreadMXBean tb = ManagementFactory.getThreadMXBean();
        if (!tb.isThreadCpuTimeSupported()) {
            return -1;
        }
        long sum = 0;
        for (Worker w : workers) {
            if (w != null) {
                long t = tb.getThreadCpuTime(w.thread.getId());
                if (t > 0) {
                    sum += t;
                }
            }
        }
        return sum;
    }

    /** @return number of interruptions workers observed while running (and ignored) */
    public long unexpectedInterrupts() {
        long sum = 0;
        for (Worker w : workers) {
            if (w != null) {
                sum += w.unexpectedInterrupts;
            }
        }
        return sum;
    }

    /**
     * Stops all workers after their current batch and waits for them to terminate.
     * Workers still alive after the timeout are interrupted.
     *
     * @param timeoutMillis maximum wait
     * @return {@code true} if all workers terminated in time
     */
    public boolean stop(long timeoutMillis) {
        running = false;
        activationLock.lock();
        try {
            activationChanged.signalAll();
        } finally {
            activationLock.unlock();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        boolean all = true;
        for (Worker w : workers) {
            if (w == null) {
                continue;
            }
            try {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                w.thread.join(Math.max(1, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                all = false;
                break;
            }
            if (w.thread.isAlive()) {
                LOG.warning("Worker " + w.thread.getName() + " did not stop in time; interrupting");
                w.thread.interrupt();
                all = false;
            }
        }
        return all;
    }

    /**
     * Base class with leading padding so that the hot, single-writer counters of different
     * workers do not share a cache line (false sharing).
     */
    @SuppressWarnings("unused")
    private abstract static class PadLeft {
        long p01, p02, p03, p04, p05, p06, p07;
    }

    @SuppressWarnings("unused")
    private abstract static class Counters extends PadLeft {
        volatile long busyNanos;
        volatile long unexpectedInterrupts;
    }

    @SuppressWarnings("unused")
    private abstract static class PadRight extends Counters {
        long p11, p12, p13, p14, p15, p16, p17;
    }

    private final class Worker extends PadRight implements Runnable {
        private final int index;
        Thread thread;

        Worker(int index) {
            this.index = index;
        }

        @Override
        public void run() {
            List<Event<?>> batch = new ArrayList<>(batchSize);
            while (running) {
                try {
                    if (index >= activeTarget) {
                        awaitActivation();
                        continue;
                    }
                    int n = queue.pollBatch(batch, batchSize, pollTimeoutNanos);
                    if (n == 0) {
                        continue;
                    }
                    long start = System.nanoTime();
                    try {
                        handler.handle(batch, index);
                    } finally {
                        busyNanos += System.nanoTime() - start; // single writer
                        batch.clear();
                    }
                } catch (InterruptedException e) {
                    if (!running) {
                        break;
                    }
                    // Interrupts are only used by stop(); an unexpected one must not kill a
                    // worker silently (that would reduce capacity unnoticed).
                    unexpectedInterrupts++;
                    LOG.warning("Worker " + index + " interrupted while running; continuing");
                }
            }
            LOG.finer(() -> "Worker " + index + " exited");
        }

        private void awaitActivation() throws InterruptedException {
            activationLock.lockInterruptibly();
            try {
                while (running && index >= activeTarget) {
                    activationChanged.await();
                }
            } finally {
                activationLock.unlock();
            }
        }
    }
}
