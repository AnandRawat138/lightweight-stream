package lwspe.engine.metrics;

import java.util.ArrayList;
import java.util.List;

import lwspe.engine.Event;
import lwspe.engine.EventPriority;

/**
 * Central registry of all engine measurements.
 *
 * <ul>
 *   <li>Per-event latencies are recorded by workers into striped histograms
 *       ({@link #recordCompletion(Event, int)}). Only every {@code sampleEvery}-th event is
 *       recorded (decided by the worker) to bound instrumentation overhead in throughput
 *       benchmarks; {@code sampleEvery = 0} disables latency recording entirely.</li>
 *   <li>Gauges (queue utilisation, active workers, heap) are sampled by the control loop
 *       ({@link #onControlSample}) and aggregated as time averages and maxima.</li>
 *   <li>{@link #startMeasurement(boolean)} opens a measurement interval (e.g. after warm-up);
 *       {@link #measurement()} reports everything since then.</li>
 * </ul>
 */
public final class MetricsCollector {

    private final int sampleEvery;
    private final LatencyTracker endToEnd;
    private final LatencyTracker ingestion;
    private final LatencyTracker queueing;
    private final LatencyTracker processing;
    private final LatencyTracker inEngine;
    private final LatencyTracker[] endToEndByPriority = new LatencyTracker[EventPriority.COUNT];
    private final LatencyTracker[] inEngineByPriority = new LatencyTracker[EventPriority.COUNT];
    private final ThroughputTracker throughput = new ThroughputTracker();
    private final ResourceSampler resources = new ResourceSampler();
    private final TimeSeriesRecorder timeSeries;

    // Measurement interval state (written by control thread / measurement owner).
    private long startNanos;
    private long startCpuNanos;
    private long startGcCount;
    private long startGcMillis;
    private long baselineHeapUsed;
    private ThroughputTracker.Counts startCounts = ThroughputTracker.Counts.ZERO;

    // Gauge aggregation (guarded by this).
    private long gaugeSamples;
    private double queueUtilSum;
    private double queueUtilMax;
    private double workersSum;
    private int workersMax;
    private double heapUsedSum;
    private long heapUsedMax;
    private long heapCommittedMax;

    /**
     * @param stripes            number of latency stripes (max workers + 1 is a good choice)
     * @param sampleEvery        record every n-th event's latency (0 = disabled)
     * @param timeSeriesCapacity bound on retained time-series samples
     */
    public MetricsCollector(int stripes, int sampleEvery, int timeSeriesCapacity) {
        this.sampleEvery = sampleEvery;
        this.endToEnd = new LatencyTracker("end_to_end", stripes);
        this.ingestion = new LatencyTracker("ingestion", stripes);
        this.queueing = new LatencyTracker("queueing", stripes);
        this.processing = new LatencyTracker("processing", stripes);
        this.inEngine = new LatencyTracker("in_engine", stripes);
        for (EventPriority p : EventPriority.values()) {
            endToEndByPriority[p.ordinal()] = new LatencyTracker("end_to_end_" + p, stripes);
            inEngineByPriority[p.ordinal()] = new LatencyTracker("in_engine_" + p, stripes);
        }
        this.timeSeries = new TimeSeriesRecorder(timeSeriesCapacity);
        startMeasurement(false);
    }

    /** @return the latency sampling interval (0 = disabled) */
    public int sampleEvery() {
        return sampleEvery;
    }

    /** @return the event counters */
    public ThroughputTracker throughput() {
        return throughput;
    }

    /** @return the resource sampler */
    public ResourceSampler resources() {
        return resources;
    }

    /** @return the time-series store */
    public TimeSeriesRecorder timeSeries() {
        return timeSeries;
    }

    /**
     * Records all latency components of a completed event.
     *
     * @param e      completed event (all four timestamps set)
     * @param stripe recording stripe (worker index)
     */
    public void recordCompletion(Event<?> e, int stripe) {
        long e2e = e.endToEndLatencyNanos();
        long inEng = e.inEngineLatencyNanos();
        int p = e.priority().ordinal();
        endToEnd.record(stripe, e2e);
        ingestion.record(stripe, e.ingestionLatencyNanos());
        queueing.record(stripe, e.queueingLatencyNanos());
        processing.record(stripe, e.processingLatencyNanos());
        inEngine.record(stripe, inEng);
        endToEndByPriority[p].record(stripe, e2e);
        inEngineByPriority[p].record(stripe, inEng);
    }

    /**
     * Aggregates one control-loop sample of the gauges.
     *
     * @param queueUtilization queue utilisation
     * @param activeWorkers    active workers
     * @param heapUsed         used heap bytes
     * @param heapCommitted    committed heap bytes
     */
    public synchronized void onControlSample(double queueUtilization, int activeWorkers,
                                             long heapUsed, long heapCommitted) {
        gaugeSamples++;
        queueUtilSum += queueUtilization;
        queueUtilMax = Math.max(queueUtilMax, queueUtilization);
        workersSum += activeWorkers;
        workersMax = Math.max(workersMax, activeWorkers);
        heapUsedSum += heapUsed;
        heapUsedMax = Math.max(heapUsedMax, heapUsed);
        heapCommittedMax = Math.max(heapCommittedMax, heapCommitted);
    }

    /**
     * Opens a new measurement interval: clears latency histograms and gauge aggregates and
     * snapshots counters, CPU time and GC statistics.
     *
     * @param gcBaseline whether to run a GC to obtain a clean heap baseline (only do this
     *                   outside measured intervals)
     */
    public synchronized void startMeasurement(boolean gcBaseline) {
        endToEnd.reset();
        ingestion.reset();
        queueing.reset();
        processing.reset();
        inEngine.reset();
        for (int i = 0; i < EventPriority.COUNT; i++) {
            endToEndByPriority[i].reset();
            inEngineByPriority[i].reset();
        }
        baselineHeapUsed = gcBaseline ? resources.baselineHeapUsedAfterGc() : resources.heapUsed();
        gaugeSamples = 0;
        queueUtilSum = 0;
        queueUtilMax = 0;
        workersSum = 0;
        workersMax = 0;
        heapUsedSum = 0;
        heapUsedMax = 0;
        heapCommittedMax = 0;
        startCounts = throughput.snapshot();
        startCpuNanos = resources.processCpuNanos();
        startGcCount = resources.gcCount();
        startGcMillis = resources.gcTimeMillis();
        startNanos = System.nanoTime();
    }

    /** @return all measurements since the last {@link #startMeasurement(boolean)} */
    public synchronized Measurement measurement() {
        long now = System.nanoTime();
        long wall = now - startNanos;
        long cpu = resources.processCpuNanos();
        long cpuDelta = (cpu < 0 || startCpuNanos < 0) ? -1 : cpu - startCpuNanos;
        List<LatencyStats> e2eByP = new ArrayList<>(EventPriority.COUNT);
        List<LatencyStats> inEngByP = new ArrayList<>(EventPriority.COUNT);
        for (int i = 0; i < EventPriority.COUNT; i++) {
            e2eByP.add(endToEndByPriority[i].snapshot());
            inEngByP.add(inEngineByPriority[i].snapshot());
        }
        double samples = Math.max(1, gaugeSamples);
        return new Measurement(
                wall,
                throughput.snapshot().minus(startCounts),
                endToEnd.snapshot(), ingestion.snapshot(), queueing.snapshot(), processing.snapshot(),
                inEngine.snapshot(), List.copyOf(e2eByP), List.copyOf(inEngByP),
                gaugeSamples == 0 ? 0 : queueUtilSum / samples, queueUtilMax,
                gaugeSamples == 0 ? 0 : workersSum / samples, workersMax,
                resources.cpuUtilization(cpuDelta, wall),
                cpuDelta < 0 ? -1 : (double) cpuDelta / wall,
                baselineHeapUsed,
                gaugeSamples == 0 ? resources.heapUsed() : (long) (heapUsedSum / samples),
                Math.max(heapUsedMax, 0),
                heapCommittedMax,
                resources.heapMax(),
                resources.nonHeapUsed(),
                resources.gcCount() - startGcCount,
                resources.gcTimeMillis() - startGcMillis);
    }

    /**
     * Everything measured during one interval. Latencies in ns, memory in bytes.
     *
     * @param wallNanos              interval length
     * @param counts                 counter deltas
     * @param endToEnd               creation → completion
     * @param ingestion              creation → queue admission (includes backpressure delay)
     * @param queueing               admission → dequeue
     * @param processing             dequeue → completion
     * @param inEngine               admission → completion
     * @param endToEndByPriority     end-to-end per priority (indexed by ordinal)
     * @param inEngineByPriority     in-engine latency per priority
     * @param queueUtilizationAvg    time-averaged queue utilisation
     * @param queueUtilizationMax    maximum sampled queue utilisation
     * @param activeWorkersAvg       time-averaged active workers
     * @param activeWorkersMax       maximum active workers
     * @param cpuUtilization         process CPU / (wall × processors), -1 if unknown
     * @param cpuCoresUsed           process CPU / wall (average busy cores), -1 if unknown
     * @param heapBaselineUsed       used heap at interval start (after GC if requested)
     * @param heapUsedAvg            average sampled used heap
     * @param heapUsedPeak           maximum sampled used heap
     * @param heapCommittedPeak      maximum sampled committed heap (JVM-allocated)
     * @param heapMax                -Xmx limit
     * @param nonHeapUsed            used non-heap memory at the end of the interval
     * @param gcCount                garbage collections during the interval
     * @param gcTimeMillis           GC time during the interval
     */
    public record Measurement(long wallNanos, ThroughputTracker.Counts counts,
                              LatencyStats endToEnd, LatencyStats ingestion, LatencyStats queueing,
                              LatencyStats processing, LatencyStats inEngine,
                              List<LatencyStats> endToEndByPriority, List<LatencyStats> inEngineByPriority,
                              double queueUtilizationAvg, double queueUtilizationMax,
                              double activeWorkersAvg, int activeWorkersMax,
                              double cpuUtilization, double cpuCoresUsed,
                              long heapBaselineUsed, long heapUsedAvg, long heapUsedPeak,
                              long heapCommittedPeak, long heapMax, long nonHeapUsed,
                              long gcCount, long gcTimeMillis) {

        /** @return processed events per second over the interval */
        public double throughputPerSecond() {
            return wallNanos <= 0 ? 0 : counts.processed() * 1e9 / wallNanos;
        }

        /**
         * @param p priority
         * @return end-to-end latency of that class
         */
        public LatencyStats endToEnd(EventPriority p) {
            return endToEndByPriority.get(p.ordinal());
        }
    }
}
