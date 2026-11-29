package lwspe.engine.metrics;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.util.List;

/**
 * Samples JVM resource usage through the standard management beans.
 *
 * <p><strong>Memory terminology</strong> (kept strictly separate in all outputs):</p>
 * <ul>
 *   <li><em>used heap</em> – bytes occupied by objects in the heap, including garbage not yet
 *       collected ({@link MemoryUsage#getUsed()});</li>
 *   <li><em>committed heap</em> – bytes the JVM has reserved from the OS for the heap
 *       ("JVM allocated memory", {@link MemoryUsage#getCommitted()});</li>
 *   <li><em>max heap</em> – the {@code -Xmx} limit.</li>
 * </ul>
 * <p>Peak values are maxima of periodic samples and can therefore miss short spikes between
 * samples; the sampling period is reported alongside.</p>
 *
 * <p>CPU utilisation is computed from the process CPU time
 * ({@code com.sun.management.OperatingSystemMXBean#getProcessCpuTime}) and is only available
 * on JVMs that expose that HotSpot extension; otherwise {@code -1} is reported.</p>
 */
public final class ResourceSampler {

    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();
    private final List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
    private final com.sun.management.OperatingSystemMXBean sunOs;
    private final int processors = Runtime.getRuntime().availableProcessors();

    /** Creates a sampler. */
    public ResourceSampler() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        this.sunOs = os instanceof com.sun.management.OperatingSystemMXBean
                ? (com.sun.management.OperatingSystemMXBean) os : null;
    }

    /** @return number of logical processors visible to the JVM */
    public int processors() {
        return processors;
    }

    /** @return currently used heap bytes */
    public long heapUsed() {
        return memoryBean.getHeapMemoryUsage().getUsed();
    }

    /** @return currently committed heap bytes (JVM-allocated) */
    public long heapCommitted() {
        return memoryBean.getHeapMemoryUsage().getCommitted();
    }

    /** @return maximum heap bytes, or -1 if undefined */
    public long heapMax() {
        return memoryBean.getHeapMemoryUsage().getMax();
    }

    /** @return used non-heap bytes (metaspace, code cache, ...) */
    public long nonHeapUsed() {
        return memoryBean.getNonHeapMemoryUsage().getUsed();
    }

    /** @return cumulative process CPU time in ns, or -1 if unavailable */
    public long processCpuNanos() {
        return sunOs == null ? -1 : sunOs.getProcessCpuTime();
    }

    /** @return cumulative number of garbage collections */
    public long gcCount() {
        long n = 0;
        for (GarbageCollectorMXBean b : gcBeans) {
            n += Math.max(0, b.getCollectionCount());
        }
        return n;
    }

    /** @return cumulative garbage-collection time in ms (as reported by the collectors) */
    public long gcTimeMillis() {
        long n = 0;
        for (GarbageCollectorMXBean b : gcBeans) {
            n += Math.max(0, b.getCollectionTime());
        }
        return n;
    }

    /**
     * Requests a full GC and returns the used heap afterwards. Only used to establish a
     * baseline before a measurement, never during one.
     *
     * @return used heap bytes after GC
     */
    public long baselineHeapUsedAfterGc() {
        System.gc();
        return heapUsed();
    }

    /**
     * Computes process CPU utilisation between two samples.
     *
     * @param cpuNanosDelta process CPU time difference
     * @param wallNanos     wall-clock difference
     * @return utilisation of the whole machine in [0,1], or -1 if unavailable
     */
    public double cpuUtilization(long cpuNanosDelta, long wallNanos) {
        if (cpuNanosDelta < 0 || wallNanos <= 0 || sunOs == null) {
            return -1;
        }
        return Math.min(1.0, (double) cpuNanosDelta / ((double) wallNanos * processors));
    }
}
