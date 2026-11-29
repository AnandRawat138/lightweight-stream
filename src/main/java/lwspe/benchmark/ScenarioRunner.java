package lwspe.benchmark;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Logger;

import lwspe.application.AccuracyEvaluator;
import lwspe.application.IoTAnomalyDetector;
import lwspe.application.IoTEvent;
import lwspe.application.IoTPipeline;
import lwspe.engine.EventPriority;
import lwspe.engine.StreamProcessor;
import lwspe.engine.backpressure.BackpressureState;
import lwspe.engine.backpressure.BackpressureStats;
import lwspe.engine.config.Config;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.MetricsCollector;
import lwspe.engine.metrics.TimeSeriesSample;
import lwspe.engine.scaling.ScalingEvent;
import lwspe.workload.LoadDriver;
import lwspe.workload.WorkloadConfig;

/**
 * Executes one benchmark scenario in the current JVM and measures it.
 *
 * <h2>Protocol</h2>
 * <ol>
 *   <li>Build the IoT pipeline and engine from the configuration; start the engine.</li>
 *   <li>Run a full GC and record the idle heap baseline (only time a GC is requested).</li>
 *   <li>Start the open-loop load driver; after {@code workload.warmupSec} open the
 *       measurement interval (histograms and gauges reset, counters snapshotted).</li>
 *   <li>At the end of the load profile, snapshot throughput, CPU, memory and controller
 *       statistics for the measurement interval.</li>
 *   <li>Shut the engine down gracefully (drain). Latency percentiles are taken
 *       <em>after</em> draining so that events still queued at the end of the interval are
 *       included (excluding them would hide the worst latencies under overload).</li>
 * </ol>
 */
public final class ScenarioRunner {

    private static final Logger LOG = Logger.getLogger(ScenarioRunner.class.getName());
    private static final double MB = 1024.0 * 1024.0;

    /**
     * Result of one scenario.
     *
     * @param result        summary row
     * @param series        engine time series (time relative to load start)
     * @param seriesOffsetMillis offset to subtract from sample times to make them relative to load start
     * @param scalingEvents scaling actions
     * @param engineStartNanos engine start time
     */
    public record Outcome(BenchmarkResult result, List<TimeSeriesSample> series, long seriesOffsetMillis,
                          List<ScalingEvent> scalingEvents, long engineStartNanos) {
    }

    private ScenarioRunner() {
    }

    /**
     * Runs one scenario.
     *
     * @param c         full configuration of the scenario
     * @param benchmark benchmark name (for output only)
     * @param scenario  scenario name (for output only)
     * @param run       repetition index
     * @return the outcome
     * @throws InterruptedException if interrupted
     */
    public static Outcome run(Config c, String benchmark, String scenario, int run) throws InterruptedException {
        EngineConfig ec = EngineConfig.fromConfig(c);
        WorkloadConfig wc = WorkloadConfig.fromConfig(c);
        IoTAnomalyDetector.Settings ds = IoTAnomalyDetector.fromConfig(c);
        IoTPipeline.Settings ps = IoTPipeline.Settings.fromConfig(c, wc.operatorCostIterations());
        IoTPipeline iot = IoTPipeline.create(ps, IoTAnomalyDetector.create(ds), null, 0);
        StreamProcessor<IoTEvent> engine = StreamProcessor.create(ec, iot.pipeline());

        engine.start();
        long idleHeap = engine.metrics().resources().baselineHeapUsedAfterGc();
        LoadDriver driver = new LoadDriver(engine, wc);
        long t0 = driver.start();
        long tw = t0 + TimeUnit.MILLISECONDS.toNanos(wc.warmupMillis());
        long te = t0 + TimeUnit.MILLISECONDS.toNanos(wc.profile().totalMillis());

        sleepUntil(tw);
        engine.metrics().startMeasurement(false);
        iot.alerts().resetLatency();
        long busy0 = engine.workerBusyNanos();
        long wcpu0 = engine.workerCpuNanos();
        BackpressureStats bp0 = engine.backpressure().stats();
        long ups0 = engine.scaleUps();
        long downs0 = engine.scaleDowns();
        LoadDriver.Stats d0 = driver.stats();

        sleepUntil(te);
        MetricsCollector.Measurement m1 = engine.metrics().measurement();
        long busy1 = engine.workerBusyNanos();
        long wcpu1 = engine.workerCpuNanos();
        BackpressureStats bp = engine.backpressure().stats().minus(bp0);
        long ups = engine.scaleUps() - ups0;
        long downs = engine.scaleDowns() - downs0;

        if (!driver.await(10_000)) {
            LOG.warning("Producers still blocked 10 s after the end of the profile; stopping them");
            driver.stop();
            driver.await(5_000);
        }
        LoadDriver.Stats d1 = driver.stats();
        StreamProcessor.ShutdownReport sr = engine.shutdown();
        MetricsCollector.Measurement m2 = engine.metrics().measurement();

        BenchmarkResult r = new BenchmarkResult();
        r.put("timestamp", Instant.now().toString());
        r.put("benchmark", benchmark);
        r.put("scenario", scenario);
        r.put("run", run);
        r.putAll(ec.describe());
        r.putAll(wc.describe());
        double measuredSec = wc.measuredMillis() / 1000.0;
        double expected = expectedEventsInWindow(wc);
        r.put("target_rate_eps", expected / measuredSec);
        r.put("detector", ds.kind());
        r.put("cpus", Runtime.getRuntime().availableProcessors());
        r.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));

        long scheduled = d1.scheduled() - d0.scheduled();
        long submitted = d1.submitted() - d0.submitted();
        r.put("measured_wall_s", m1.wallNanos() / 1e9);
        r.put("scheduled", scheduled);
        r.put("submitted", submitted);
        r.put("accepted", m1.counts().accepted());
        r.put("processed", m1.counts().processed());
        r.put("failed", m1.counts().failed());
        r.put("dropped_bp", m1.counts().droppedBackpressure());
        r.put("dropped_overflow", m1.counts().droppedOverflow());
        r.put("rejected", m1.counts().rejected());
        r.put("source_backlog", d1.sourceBacklog());
        r.put("offered_rate_eps", submitted / (m1.wallNanos() / 1e9));
        r.put("throughput_eps", m1.throughputPerSecond());

        addLatency(r, "e2e", m2.endToEnd(), true);
        addLatency(r, "in_engine", m2.inEngine(), false);
        addLatency(r, "ingest", m2.ingestion(), false);
        addLatency(r, "queue", m2.queueing(), false);
        addLatency(r, "proc", m2.processing(), false);
        for (EventPriority p : EventPriority.values()) {
            LatencyStats s = m2.endToEnd(p);
            String k = p.name().toLowerCase(java.util.Locale.ROOT);
            r.put(k + "_count", s.count());
            r.put(k + "_e2e_p50_us", us(s.p50()));
            r.put(k + "_e2e_p95_us", us(s.p95()));
            r.put(k + "_e2e_p99_us", us(s.p99()));
            r.put(k + "_in_engine_p99_us", us(m2.inEngineByPriority().get(p.ordinal()).p99()));
        }
        LatencyStats al = iot.alerts().alertLatency();
        r.put("alerts", iot.alerts().alerts());
        r.put("alert_latency_p50_us", us(al.p50()));
        r.put("alert_latency_p99_us", us(al.p99()));

        // Workers busy >= 90 % of the time -> the engine limited throughput; otherwise the
        // workers waited for input (source-limited, or deliberately throttled/shed by the
        // adaptive controller, which keeps the queue short by design).
        double busyFraction = m1.activeWorkersAvg() > 0
                ? (busy1 - busy0) / (double) m1.wallNanos() / m1.activeWorkersAvg() : Double.NaN;
        r.put("worker_busy_fraction", busyFraction);
        r.put("bottleneck", busyFraction >= 0.9 ? "engine" : "input");
        r.put("queue_util_avg", m1.queueUtilizationAvg());
        r.put("queue_util_max", m1.queueUtilizationMax());
        r.put("workers_avg", m1.activeWorkersAvg());
        r.put("workers_max", m1.activeWorkersMax());
        r.put("scale_ups", ups);
        r.put("scale_downs", downs);
        r.put("cpu_util", m1.cpuUtilization());
        r.put("cpu_cores_used", m1.cpuCoresUsed());
        double genCores = d1.generatorCpuNanos() < 0 ? Double.NaN
                : d1.generatorCpuNanos() / (double) TimeUnit.MILLISECONDS.toNanos(wc.profile().totalMillis());
        r.put("generator_cpu_cores", genCores);
        // engine-side CPU without the load generator; busy = time inside the operator chain
        r.put("worker_cpu_cores", wcpu0 < 0 || wcpu1 < 0 ? Double.NaN : (wcpu1 - wcpu0) / (double) m1.wallNanos());
        r.put("worker_busy_cores", (busy1 - busy0) / (double) m1.wallNanos());
        r.put("producer_threads", d1.producerThreads());

        r.put("heap_idle_baseline_mb", idleHeap / MB);
        r.put("heap_used_avg_mb", m1.heapUsedAvg() / MB);
        r.put("heap_used_peak_mb", m1.heapUsedPeak() / MB);
        r.put("heap_committed_peak_mb", m1.heapCommittedPeak() / MB);
        r.put("heap_max_mb", m1.heapMax() / MB);
        r.put("nonheap_used_mb", m1.nonHeapUsed() / MB);
        r.put("gc_count", m1.gcCount());
        r.put("gc_time_ms", m1.gcTimeMillis());

        r.put("bp_state_final", bp.state());
        r.put("bp_transitions", bp.transitions());
        for (BackpressureState s : BackpressureState.values()) {
            r.put("bp_ms_" + s.name().toLowerCase(java.util.Locale.ROOT), bp.millisIn(s));
        }
        r.put("bp_throttled_events", bp.throttledEvents());
        r.put("bp_throttled_ms", bp.throttledNanos() / 1e6);
        r.put("bp_shed_events", bp.shedEvents());
        r.put("blocked_events", m1.counts().blockedEvents());
        r.put("blocked_ms", m1.counts().blockedNanos() / 1e6);

        AccuracyEvaluator.Report acc = iot.evaluator().report();
        r.put("tp", acc.tp());
        r.put("fp", acc.fp());
        r.put("tn", acc.tn());
        r.put("fn", acc.fn());
        r.put("precision", acc.precision());
        r.put("recall", acc.recall());
        r.put("f1", acc.f1());
        r.put("fpr", acc.falsePositiveRate());
        r.put("fnr", acc.falseNegativeRate());
        r.put("invalid_events", iot.invalidEvents());
        r.put("window_results", iot.windowResults());
        r.put("late_events", iot.window().lateEvents());
        r.put("drained", sr.drained());
        r.put("unprocessed_at_shutdown", sr.unprocessedEvents());
        r.put("errors", engine.errorCount());

        long offsetMs = TimeUnit.NANOSECONDS.toMillis(t0 - engine.startNanos());
        return new Outcome(r, engine.metrics().timeSeries().samples(), offsetMs, engine.scalingEvents(),
                engine.startNanos());
    }

    private static double expectedEventsInWindow(WorkloadConfig wc) {
        double events = 0;
        long t = 0;
        for (var ph : wc.profile().phases()) {
            long start = t;
            long end = t + ph.durationMillis();
            long from = Math.max(start, wc.warmupMillis());
            if (end > from) {
                events += ph.ratePerSecond() * (end - from) / 1000.0;
            }
            t = end;
        }
        return events;
    }

    private static void addLatency(BenchmarkResult r, String prefix, LatencyStats s, boolean full) {
        r.put(prefix + "_count", s.count());
        r.put(prefix + "_mean_us", us(s.mean()));
        if (full) {
            r.put(prefix + "_min_us", us(s.min()));
        }
        r.put(prefix + "_p50_us", us(s.p50()));
        if (full) {
            r.put(prefix + "_p90_us", us(s.p90()));
        }
        r.put(prefix + "_p95_us", us(s.p95()));
        r.put(prefix + "_p99_us", us(s.p99()));
        if (full) {
            r.put(prefix + "_p999_us", us(s.p999()));
        }
        r.put(prefix + "_max_us", us(s.max()));
    }

    private static double us(double nanos) {
        return nanos / 1000.0;
    }

    private static void sleepUntil(long deadlineNanos) throws InterruptedException {
        for (;;) {
            long rem = deadlineNanos - System.nanoTime();
            if (rem <= 0) {
                return;
            }
            LockSupport.parkNanos(rem);
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
        }
    }
}
