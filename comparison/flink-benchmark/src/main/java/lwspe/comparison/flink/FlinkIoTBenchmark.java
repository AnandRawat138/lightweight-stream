package lwspe.comparison.flink;

import java.io.Serializable;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.connector.source.util.ratelimit.RateLimiterStrategy;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.TaskManagerOptions;
import org.apache.flink.connector.datagen.source.DataGeneratorSource;
import org.apache.flink.connector.datagen.source.GeneratorFunction;
import org.apache.flink.core.execution.JobClient;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.streaming.api.functions.sink.SinkFunction;
import org.apache.flink.streaming.api.windowing.assigners.SlidingEventTimeWindows;
import org.apache.flink.util.Collector;

import lwspe.application.IoTAnomalyDetector;
import lwspe.application.IoTEvent;
import lwspe.application.IoTEventGenerator;
import lwspe.application.IoTPipeline;
import lwspe.application.SensorReading;
import lwspe.benchmark.CsvWriter;
import lwspe.engine.EventPriority;
import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.anomaly.Detection;
import lwspe.engine.config.Config;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.LatencyTracker;
import lwspe.engine.metrics.ResourceSampler;

/**
 * Runs the LWSPE IoT pipeline logic on Apache Flink (local MiniCluster, single JVM) and
 * measures throughput and latency with the same histogram implementation as LWSPE.
 *
 * <p>Equivalence: same seeded generator, validation, unit transformation, synthetic
 * per-event cost, hybrid detector (threshold + rolling z-score per series, via keyBy) and
 * keyed sliding event-time window statistics as a side branch. Differences that cannot be
 * removed are documented in comparison/README.md (e.g. the source is a Flink
 * DataGeneratorSource whose rate limiter replaces LWSPE's open-loop driver, and latency is
 * measured from event creation, not from a scheduled time).</p>
 *
 * <p>Arguments (key=value): parallelism, rate (0 = unthrottled), warmupSec, durationSec,
 * cost, devices, seed, out, label, bufferTimeoutMs (-1 = Flink default of 100 ms, 0 = flush
 * every record).</p>
 */
public final class FlinkIoTBenchmark {

    /** Shared (same-JVM) measurement state written by the sink. */
    static final AtomicLong SINK_COUNT = new AtomicLong();
    static final LatencyTracker LATENCY = new LatencyTracker("flink_e2e", 64);

    private FlinkIoTBenchmark() {
    }

    /** Event plus its creation time on the nanoTime clock. */
    public static final class Timed implements Serializable {
        private static final long serialVersionUID = 1L;
        public IoTEvent event;
        public SensorReading reading;
        public long createdNanos;

        public Timed() {
        }

        Timed(IoTEvent e, long created) {
            this.event = e;
            this.createdNanos = created;
        }
    }

    /** Generator function: each parallel subtask owns a disjoint device range. */
    static final class Gen implements GeneratorFunction<Long, Timed> {
        private static final long serialVersionUID = 1L;
        private final long seed;
        private final int devices;
        private transient IoTEventGenerator.Stream stream;
        private transient long base;

        Gen(long seed, int devices) {
            this.seed = seed;
            this.devices = devices;
        }

        @Override
        public void open(org.apache.flink.api.connector.source.SourceReaderContext ctx) {
            int n = ctx.currentParallelism();
            int i = ctx.getIndexOfSubtask();
            int per = Math.max(1, devices / n);
            IoTEventGenerator g = new IoTEventGenerator(new IoTEventGenerator.Settings(seed, 0.002, 0.0005, 0,
                    2000, List.of("eu-west", "us-east", "ap-south", "eu-north"), java.util.Set.of("us-east")));
            stream = g.stream(i, EventPriority.NORMAL, i * per, per);
            base = System.currentTimeMillis();
        }

        @Override
        public Timed map(Long index) {
            long now = System.nanoTime();
            return new Timed(stream.next(base + index), now);
        }
    }

    /** Hybrid detection per series (keyed); detectors are per subtask, keys are partitioned. */
    static final class Detect extends KeyedProcessFunction<String, Timed, Timed> {
        private static final long serialVersionUID = 1L;
        private transient AnomalyDetector<SensorReading> detector;
        private transient AtomicLong anomalies;

        @Override
        public void open(OpenContext ctx) {
            detector = IoTAnomalyDetector.create(IoTAnomalyDetector.fromConfig(Config.of(Map.of("anomaly.detector", "HYBRID"))));
            anomalies = new AtomicLong();
        }

        @Override
        public void processElement(Timed t, Context ctx, Collector<Timed> out) {
            Detection d = detector.detect(t.reading);
            if (d.isAnomaly()) {
                anomalies.incrementAndGet();
            }
            out.collect(t);
        }
    }

    /** Count/sum/min/max accumulator for the window branch. */
    static final class Stats implements AggregateFunction<Timed, double[], double[]> {
        private static final long serialVersionUID = 1L;

        @Override
        public double[] createAccumulator() {
            return new double[] {0, 0, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
        }

        @Override
        public double[] add(Timed t, double[] a) {
            double v = t.reading.value();
            a[0]++;
            a[1] += v;
            a[2] = Math.min(a[2], v);
            a[3] = Math.max(a[3], v);
            return a;
        }

        @Override
        public double[] getResult(double[] a) {
            return a;
        }

        @Override
        public double[] merge(double[] a, double[] b) {
            return new double[] {a[0] + b[0], a[1] + b[1], Math.min(a[2], b[2]), Math.max(a[3], b[3])};
        }
    }

    /** Terminal sink recording end-to-end latency (creation → sink) in the shared histogram. */
    static final class LatencySink implements SinkFunction<Timed> {
        private static final long serialVersionUID = 1L;

        @Override
        public void invoke(Timed t, Context ctx) {
            LATENCY.record(System.nanoTime() - t.createdNanos);
            SINK_COUNT.incrementAndGet();
        }
    }

    /**
     * @param args key=value arguments
     * @throws Exception on failure
     */
    public static void main(String[] args) throws Exception {
        Config c = Config.of(Config.parseArgs(args));
        int parallelism = c.getInt("parallelism", 4);
        double rate = c.getDouble("rate", 0);
        double warmup = c.getDouble("warmupSec", 3);
        double duration = c.getDouble("durationSec", 10);
        int cost = c.getInt("cost", 0);
        int devices = c.getInt("devices", 1000);
        long seed = c.getLong("seed", 42);
        String label = c.getString("label", "flink");

        Configuration conf = new Configuration();
        conf.set(TaskManagerOptions.NUM_TASK_SLOTS, parallelism);
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createLocalEnvironment(parallelism, conf);
        env.getConfig().enableObjectReuse(); // LWSPE does not copy events between operators either
        long bufferTimeout = c.getLong("bufferTimeoutMs", -1);
        if (bufferTimeout >= 0) {
            env.setBufferTimeout(bufferTimeout); // 0 = flush after every record (Flink's low-latency setting)
        }

        DataGeneratorSource<Timed> source = new DataGeneratorSource<>(new Gen(seed, devices), Long.MAX_VALUE,
                rate > 0 ? RateLimiterStrategy.perSecond(rate) : RateLimiterStrategy.noOp(),
                TypeInformation.of(Timed.class));
        DataStream<Timed> readings = env.fromSource(source,
                        WatermarkStrategy.<Timed>forBoundedOutOfOrderness(Duration.ofMillis(200))
                                .withTimestampAssigner((t, ts) -> t.event.timestampMillis()), "generator")
                .filter(t -> IoTPipeline.isValid(t.event)).name("validate")
                .map(t -> {
                    t.reading = IoTPipeline.toReading(t.event, cost);
                    return t;
                }).name("transform");
        readings.keyBy(t -> t.reading.seriesKey())
                .window(SlidingEventTimeWindows.of(Duration.ofMillis(1000), Duration.ofMillis(500)))
                .aggregate(new Stats()).name("window-stats")
                .addSink(new SinkFunction<double[]>() {
                    private static final long serialVersionUID = 1L;
                }).name("window-sink");
        readings.keyBy(t -> t.reading.seriesKey())
                .process(new Detect()).name("detect")
                .addSink(new LatencySink()).name("alert-sink");

        ResourceSampler res = new ResourceSampler();
        JobClient job = env.executeAsync("lwspe-flink-iot");
        long t0 = System.nanoTime();
        sleep(t0 + (long) (warmup * 1e9));
        LATENCY.reset();
        long c0 = SINK_COUNT.get();
        long cpu0 = res.processCpuNanos();
        long tw = System.nanoTime();
        long peakHeap = 0;
        long end = tw + (long) (duration * 1e9);
        while (System.nanoTime() < end) {
            sleep(Math.min(end, System.nanoTime() + 100_000_000L));
            peakHeap = Math.max(peakHeap, res.heapUsed());
        }
        long te = System.nanoTime();
        long c1 = SINK_COUNT.get();
        long cpu1 = res.processCpuNanos();
        LatencyStats s = LATENCY.snapshot();
        job.cancel().get();

        double wall = (te - tw) / 1e9;
        BenchmarkResult r = new BenchmarkResult()
                .put("timestamp", Instant.now().toString()).put("system", "Apache Flink " + org.apache.flink.runtime.util.EnvironmentInformation.getVersion())
                .put("label", label).put("parallelism", parallelism).put("buffer_timeout_ms", bufferTimeout < 0 ? "default(100)" : Long.toString(bufferTimeout)).put("target_rate_eps", rate)
                .put("operator_cost_iter", cost).put("devices", devices).put("measured_s", wall)
                .put("processed", c1 - c0).put("throughput_eps", (c1 - c0) / wall)
                .put("latency_definition", "creation(source)->sink")
                .put("e2e_p50_us", s.p50() / 1e3).put("e2e_p95_us", s.p95() / 1e3).put("e2e_p99_us", s.p99() / 1e3)
                .put("e2e_max_us", s.max() / 1e3).put("cpu_cores_used", (cpu1 - cpu0) / 1e9 / wall)
                .put("heap_used_peak_mb", peakHeap / 1048576.0)
                .put("jvm", System.getProperty("java.version"));
        CsvWriter.append(Path.of(c.getString("out", "results/comparison_flink.csv")), r);
        System.out.println("RESULT " + r);
        System.exit(0);
    }

    private static void sleep(long deadline) {
        long rem;
        while ((rem = deadline - System.nanoTime()) > 0) {
            LockSupport.parkNanos(rem);
        }
    }
}
