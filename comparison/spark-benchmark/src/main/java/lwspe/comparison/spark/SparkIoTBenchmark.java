package lwspe.comparison.spark;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import org.apache.spark.TaskContext;
import org.apache.spark.api.java.function.MapPartitionsFunction;
import org.apache.spark.sql.Dataset;
import org.apache.spark.sql.Encoders;
import org.apache.spark.sql.ForeachWriter;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.sql.streaming.StreamingQuery;

import lwspe.application.IoTAnomalyDetector;
import lwspe.application.IoTEvent;
import lwspe.application.IoTEventGenerator;
import lwspe.application.IoTPipeline;
import lwspe.application.SensorReading;
import lwspe.benchmark.CsvWriter;
import lwspe.engine.EventPriority;
import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.config.Config;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.LatencyTracker;
import lwspe.engine.metrics.ResourceSampler;

/**
 * Runs the LWSPE IoT pipeline logic on Spark Structured Streaming (micro-batch, local[N]).
 *
 * <p>The built-in {@code rate} source drives the load; each partition maps its rows to
 * synthetic IoT readings with the same seeded generator, validates, transforms (same
 * synthetic cost) and applies the same hybrid detector. Generator and detector state is kept
 * per partition in JVM-static maps, which is valid only in local mode (single JVM) — a
 * documented simplification. Windowed statistics are not reproduced (a stateful
 * {@code groupBy(window)} would change the execution model); latency is measured from the
 * rate source's row timestamp (millisecond resolution) to the foreach sink.</p>
 *
 * <p>Arguments (key=value): parallelism, rate, warmupSec, durationSec, cost, devices, seed,
 * out, label.</p>
 */
public final class SparkIoTBenchmark {

    static final AtomicLong SINK_COUNT = new AtomicLong();
    static final LatencyTracker LATENCY = new LatencyTracker("spark_e2e", 64);
    static final Map<Integer, IoTEventGenerator.Stream> STREAMS = new ConcurrentHashMap<>();
    static final Map<Integer, AnomalyDetector<SensorReading>> DETECTORS = new ConcurrentHashMap<>();

    private SparkIoTBenchmark() {
    }

    /**
     * @param args key=value arguments
     * @throws Exception on failure
     */
    public static void main(String[] args) throws Exception {
        Config c = Config.of(Config.parseArgs(args));
        int parallelism = c.getInt("parallelism", 4);
        long requested = c.getLong("rate", 50_000);
        // the rate source has no "unthrottled" mode: 0 maps to a rate far above capacity
        long rate = requested > 0 ? requested : c.getLong("maxRate", 2_000_000);
        double warmup = c.getDouble("warmupSec", 5);
        double duration = c.getDouble("durationSec", 10);
        int cost = c.getInt("cost", 0);
        int devices = c.getInt("devices", 1000);
        long seed = c.getLong("seed", 42);

        SparkSession spark = SparkSession.builder().appName("lwspe-spark-iot")
                .master("local[" + parallelism + "]")
                .config("spark.sql.shuffle.partitions", parallelism)
                .config("spark.ui.enabled", "false")
                .getOrCreate();
        spark.sparkContext().setLogLevel("ERROR");

        Dataset<Row> source = spark.readStream().format("rate")
                .option("rowsPerSecond", rate).option("numPartitions", parallelism).load();
        MapPartitionsFunction<Row, Long> pipeline = rows -> {
            int part = TaskContext.getPartitionId();
            IoTEventGenerator.Stream stream = STREAMS.computeIfAbsent(part, p -> {
                IoTEventGenerator g = new IoTEventGenerator(new IoTEventGenerator.Settings(seed, 0.002, 0.0005, 0, 2000,
                        List.of("eu-west", "us-east", "ap-south", "eu-north"), Set.of("us-east")));
                int per = Math.max(1, devices / parallelism);
                return g.stream(p, EventPriority.NORMAL, p * per, per);
            });
            AnomalyDetector<SensorReading> det = DETECTORS.computeIfAbsent(part, p -> IoTAnomalyDetector.create(
                    IoTAnomalyDetector.fromConfig(Config.of(Map.of("anomaly.detector", "HYBRID")))));
            return new Iterator<Long>() {
                @Override
                public boolean hasNext() {
                    return rows.hasNext();
                }

                @Override
                public Long next() {
                    Row r = rows.next();
                    long createdMs = r.getTimestamp(0).getTime();
                    IoTEvent e = stream.next(createdMs);
                    if (IoTPipeline.isValid(e)) {
                        det.detect(IoTPipeline.toReading(e, cost));
                    }
                    return createdMs;
                }
            };
        };
        Dataset<Long> out = source.mapPartitions(pipeline, Encoders.LONG());
        StreamingQuery q = out.writeStream().foreach(new ForeachWriter<Long>() {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean open(long partitionId, long epochId) {
                return true;
            }

            @Override
            public void process(Long createdMs) {
                LATENCY.record((System.currentTimeMillis() - createdMs) * 1_000_000L);
                SINK_COUNT.incrementAndGet();
            }

            @Override
            public void close(Throwable error) {
            }
        }).start();

        ResourceSampler res = new ResourceSampler();
        sleepSeconds(warmup);
        LATENCY.reset();
        long c0 = SINK_COUNT.get();
        long cpu0 = res.processCpuNanos();
        long tw = System.nanoTime();
        sleepSeconds(duration);
        long te = System.nanoTime();
        long c1 = SINK_COUNT.get();
        long cpu1 = res.processCpuNanos();
        LatencyStats s = LATENCY.snapshot();
        q.stop();
        spark.stop();
        double wall = (te - tw) / 1e9;
        BenchmarkResult r = new BenchmarkResult()
                .put("timestamp", Instant.now().toString()).put("system", "Spark Structured Streaming " + spark.version())
                .put("label", c.getString("label", "spark")).put("parallelism", parallelism).put("target_rate_eps", rate)
                .put("operator_cost_iter", cost).put("devices", devices).put("requested_rate", requested)
                .put("measured_s", wall)
                .put("processed", c1 - c0).put("throughput_eps", (c1 - c0) / wall)
                .put("latency_definition", "rate-source timestamp(ms)->foreach sink")
                .put("e2e_p50_us", s.p50() / 1e3).put("e2e_p95_us", s.p95() / 1e3).put("e2e_p99_us", s.p99() / 1e3)
                .put("e2e_max_us", s.max() / 1e3).put("cpu_cores_used", (cpu1 - cpu0) / 1e9 / wall)
                .put("jvm", System.getProperty("java.version"));
        CsvWriter.append(Path.of(c.getString("out", "results/comparison_spark.csv")), r);
        System.out.println("RESULT " + r);
        System.exit(0);
    }

    private static void sleepSeconds(double s) {
        long deadline = System.nanoTime() + (long) (s * 1e9);
        long rem;
        while ((rem = deadline - System.nanoTime()) > 0) {
            LockSupport.parkNanos(rem);
        }
    }
}
