package lwspe.workload;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.application.IoTEvent;
import lwspe.application.IoTEventGenerator;
import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.StreamProcessor;

/**
 * Open-loop load generator feeding a {@link StreamProcessor} with synthetic IoT events.
 *
 * <h2>Threads</h2>
 * One producer thread per priority class with a non-zero share (times
 * {@code sourceThreadsPerClass}). Each thread owns a disjoint set of devices and offers
 * {@code rate × share / threads} events/s. Separate producers model independent device
 * populations/connections, so a blocked low-priority producer does not hold back critical
 * traffic (no head-of-line blocking at the source).
 *
 * <h2>Timing</h2>
 * Event {@code k} of a phase is <em>scheduled</em> at {@code phaseStart + k/rate}; its
 * creation timestamp is that scheduled time, not the time it was actually handed to the
 * engine. If the engine blocks the producer, the delay therefore appears in the measured
 * latency (correction for coordinated omission). Producers stop at the end of the profile;
 * events scheduled but not yet submitted at that moment are reported as source backlog.
 * Sub-millisecond waits busy-spin when {@code spinWait} is set, because OS timer
 * granularity (up to ~15&nbsp;ms on Windows) would otherwise distort the schedule.
 */
public final class LoadDriver {

    private static final Logger LOG = Logger.getLogger(LoadDriver.class.getName());
    private static final long SPIN_THRESHOLD_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

    /**
     * Per-run producer statistics.
     *
     * @param scheduled          events whose scheduled time fell inside the profile
     * @param submitted          events handed to the engine
     * @param accepted           events accepted by the engine
     * @param dropped            events dropped by the engine
     * @param rejected           events rejected (engine not running)
     * @param generatorCpuNanos  CPU time consumed by producer threads (-1 if unavailable)
     * @param producerThreads    number of producer threads
     */
    public record Stats(long scheduled, long submitted, long accepted, long dropped, long rejected,
                        long generatorCpuNanos, int producerThreads) {
        /** @return events scheduled but never submitted (source backlog at the end) */
        public long sourceBacklog() {
            return scheduled - submitted;
        }
    }

    private final StreamProcessor<IoTEvent> engine;
    private final WorkloadConfig workload;
    private final IoTEventGenerator generator;
    private final long baseEpochMillis;
    private final List<Producer> producers = new ArrayList<>();
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private volatile boolean stopRequested;
    private long startNanos;

    /**
     * @param engine   target engine (must be started before {@link #start()})
     * @param workload workload definition
     */
    public LoadDriver(StreamProcessor<IoTEvent> engine, WorkloadConfig workload) {
        this.engine = engine;
        this.workload = workload;
        this.generator = new IoTEventGenerator(workload.generatorSettings());
        this.baseEpochMillis = System.currentTimeMillis(); // event-time origin only, not for latency
    }

    /**
     * Starts producers. All producers share the same start instant.
     *
     * @return the common start time ({@link System#nanoTime()})
     */
    public long start() {
        List<EventPriority> classes = new ArrayList<>();
        for (EventPriority p : EventPriority.values()) {
            if (workload.priorityShares().getOrDefault(p, 0.0) > 0) {
                classes.add(p);
            }
        }
        int threadsPerClass = workload.sourceThreadsPerClass();
        int totalThreads = classes.size() * threadsPerClass;
        // Distribute devices proportionally to the class shares (at least one per thread).
        int firstDevice = 0;
        int streamId = 0;
        startNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5);
        for (EventPriority p : classes) {
            double share = workload.priorityShares().get(p);
            int classDevices = Math.max(threadsPerClass, (int) Math.round(workload.devices() * share));
            for (int t = 0; t < threadsPerClass; t++) {
                int devs = classDevices / threadsPerClass + (t < classDevices % threadsPerClass ? 1 : 0);
                IoTEventGenerator.Stream stream = generator.stream(streamId, p, firstDevice, devs);
                firstDevice += devs;
                Producer pr = new Producer(streamId, p, stream, share / threadsPerClass);
                Thread th = new Thread(pr, "producer-" + p + "-" + t);
                th.setDaemon(true);
                pr.thread = th;
                producers.add(pr);
                streamId++;
            }
        }
        for (Producer pr : producers) {
            pr.thread.start();
        }
        LOG.fine(() -> "Load driver started " + totalThreads + " producer threads, profile " + workload.profile());
        return startNanos;
    }

    /** @return the common start instant */
    public long startNanos() {
        return startNanos;
    }

    /**
     * Waits until all producers have finished the profile.
     *
     * @param timeoutMillis maximum wait
     * @return whether all producers finished
     * @throws InterruptedException if interrupted
     */
    public boolean await(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (Producer p : producers) {
            long rem = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            p.thread.join(Math.max(1, rem));
            if (p.thread.isAlive()) {
                return false;
            }
        }
        return true;
    }

    /** Asks producers to stop as soon as possible (e.g. on Ctrl+C). */
    public void stop() {
        stopRequested = true;
        for (Producer p : producers) {
            p.thread.interrupt();
        }
    }

    /** @return aggregated producer statistics */
    public Stats stats() {
        long sch = 0;
        long sub = 0;
        long acc = 0;
        long drop = 0;
        long rej = 0;
        long cpu = 0;
        for (Producer p : producers) {
            sch += p.scheduled.get();
            sub += p.submitted.get();
            acc += p.accepted.get();
            drop += p.dropped.get();
            rej += p.rejected.get();
            cpu = (cpu < 0 || p.cpuNanos < 0) ? -1 : cpu + p.cpuNanos;
        }
        return new Stats(sch, sub, acc, drop, rej, cpu, producers.size());
    }

    private final class Producer implements Runnable {
        final int id;
        final EventPriority priority;
        final IoTEventGenerator.Stream stream;
        final double share;
        final AtomicLong scheduled = new AtomicLong();
        final AtomicLong submitted = new AtomicLong();
        final AtomicLong accepted = new AtomicLong();
        final AtomicLong dropped = new AtomicLong();
        final AtomicLong rejected = new AtomicLong();
        volatile long cpuNanos = -1;
        Thread thread;
        long seq;

        Producer(int id, EventPriority priority, IoTEventGenerator.Stream stream, double share) {
            this.id = id;
            this.priority = priority;
            this.stream = stream;
            this.share = share;
        }

        @Override
        public void run() {
            long cpu0 = cpuTime();
            try {
                waitUntil(startNanos);
                long phaseStart = startNanos;
                long end = startNanos + TimeUnit.MILLISECONDS.toNanos(workload.profile().totalMillis());
                for (RateProfile.Phase ph : workload.profile().phases()) {
                    long phaseEnd = phaseStart + TimeUnit.MILLISECONDS.toNanos(ph.durationMillis());
                    double rate = ph.ratePerSecond() * share;
                    if (ph.ratePerSecond() <= 0) {
                        runUnthrottled(phaseEnd);
                    } else if (rate > 0) {
                        runPaced(phaseStart, phaseEnd, end, rate);
                    }
                    phaseStart = phaseEnd;
                    if (stopRequested) {
                        break;
                    }
                }
            } catch (InterruptedException e) {
                if (!stopRequested) {
                    LOG.warning("Producer " + id + " interrupted unexpectedly");
                }
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, "Producer " + id + " failed", e);
            } finally {
                long cpu1 = cpuTime();
                cpuNanos = (cpu0 < 0 || cpu1 < 0) ? -1 : cpu1 - cpu0;
            }
        }

        private void runPaced(long phaseStart, long phaseEnd, long profileEnd, double rate) throws InterruptedException {
            double intervalNanos = 1e9 / rate;
            for (long k = 0; !stopRequested; k++) {
                long sched = phaseStart + (long) (k * intervalNanos);
                if (sched >= phaseEnd) {
                    return;
                }
                long now = System.nanoTime();
                if (now >= profileEnd) {
                    // Time is up: count the events that should have been sent but were not.
                    long remaining = (long) Math.ceil((phaseEnd - sched) / intervalNanos);
                    scheduled.addAndGet(Math.max(0, remaining));
                    return;
                }
                scheduled.incrementAndGet();
                if (sched > now) {
                    waitUntil(sched);
                }
                submit(sched);
            }
        }

        private void runUnthrottled(long phaseEnd) throws InterruptedException {
            while (!stopRequested) {
                long now = System.nanoTime();
                if (now >= phaseEnd) {
                    return;
                }
                scheduled.incrementAndGet();
                submit(now);
            }
        }

        private void submit(long createdNanos) throws InterruptedException {
            long eventTime = baseEpochMillis + TimeUnit.NANOSECONDS.toMillis(createdNanos - startNanos);
            IoTEvent payload = stream.next(eventTime);
            Event<IoTEvent> e = Event.of(((long) id << 40) | seq++, payload.seriesKey(), payload,
                    priority, eventTime, createdNanos);
            submitted.incrementAndGet();
            switch (engine.submit(e)) {
                case ACCEPTED -> accepted.incrementAndGet();
                case DROPPED -> dropped.incrementAndGet();
                case REJECTED -> rejected.incrementAndGet();
                default -> throw new IllegalStateException();
            }
        }

        private void waitUntil(long deadline) throws InterruptedException {
            for (;;) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return;
                }
                if (workload.spinWait() && remaining < SPIN_THRESHOLD_NANOS) {
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(workload.spinWait() ? remaining - SPIN_THRESHOLD_NANOS / 2 : remaining);
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
                    }
                }
            }
        }

        private long cpuTime() {
            try {
                return threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
            } catch (UnsupportedOperationException e) {
                return -1;
            }
        }
    }
}
