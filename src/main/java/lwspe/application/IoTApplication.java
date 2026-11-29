package lwspe.application;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import lwspe.benchmark.CsvWriter;
import lwspe.engine.EventPriority;
import lwspe.engine.StreamProcessor;
import lwspe.engine.config.Config;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.MetricsCollector;
import lwspe.engine.operators.WindowResult;
import lwspe.workload.LoadDriver;
import lwspe.workload.WorkloadConfig;

/**
 * Real-time IoT edge anomaly detection: a self-contained, local demonstration of the engine.
 *
 * <p>Simulated devices stream temperature, pressure, vibration and humidity readings with
 * injected anomalies; the {@link IoTPipeline} validates, filters, normalises, aggregates in
 * windows, detects anomalies, assigns alert priorities and generates alerts. Progress is
 * logged every second; alerts are written to {@code iot.alertsFile} and a summary (incl.
 * precision/recall against the generator's ground truth) to {@code iot.summaryFile}.
 * Ctrl+C stops the run gracefully.</p>
 */
public final class IoTApplication {

    private static final Logger LOG = Logger.getLogger(IoTApplication.class.getName());

    private IoTApplication() {
    }

    /**
     * Runs the demonstration.
     *
     * @param c configuration
     * @return summary row
     * @throws InterruptedException if interrupted
     */
    public static BenchmarkResult run(Config c) throws InterruptedException {
        EngineConfig ec = EngineConfig.fromConfig(c);
        WorkloadConfig wc = WorkloadConfig.fromConfig(c);
        IoTAnomalyDetector.Settings ds = IoTAnomalyDetector.fromConfig(c);
        IoTPipeline.Settings ps = IoTPipeline.Settings.fromConfig(c, wc.operatorCostIterations());
        Path alertsFile = Path.of(c.getString("iot.alertsFile", "results/iot_alerts.csv"));
        long maxAlertRows = c.getLong("iot.maxAlertRows", 100_000);
        AlertWriter writer = new AlertWriter(alertsFile, maxAlertRows);
        IoTPipeline iot = IoTPipeline.create(ps, IoTAnomalyDetector.create(ds), writer, 20);
        StreamProcessor<IoTEvent> engine = StreamProcessor.create(ec, iot.pipeline());
        LoadDriver driver = new LoadDriver(engine, wc);

        Thread hook = new Thread(() -> {
            LOG.warning("Interrupt received: stopping producers and shutting down gracefully");
            driver.stop();
            engine.shutdown();
            writer.close();
        }, "iot-shutdown-hook");
        Runtime.getRuntime().addShutdownHook(hook);

        LOG.info(() -> "IoT demo: " + wc.devices() + " devices x 4 sensors, profile " + wc.profile()
                + ", detector " + ds.kind() + ", engine " + ec.describe());
        engine.start();
        long t0 = driver.start();
        long end = t0 + TimeUnit.MILLISECONDS.toNanos(wc.profile().totalMillis());
        long lastProcessed = 0;
        long lastTick = System.nanoTime();
        while (System.nanoTime() < end) {
            Thread.sleep(Math.min(1000, Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()))));
            long now = System.nanoTime();
            long processed = engine.metrics().throughput().snapshot().processed();
            double rate = (processed - lastProcessed) / ((now - lastTick) / 1e9);
            lastProcessed = processed;
            lastTick = now;
            LOG.info(String.format(Locale.ROOT,
                    "t=%5.1fs processed=%,d (%,.0f ev/s) alerts=%,d [crit %,d] queue=%.1f%% workers=%d bp=%s",
                    (now - t0) / 1e9, processed, rate, iot.alerts().alerts(),
                    iot.alerts().count(lwspe.engine.anomaly.Severity.CRITICAL),
                    100 * engine.queue().utilization(), engine.activeWorkers(), engine.backpressure().state()));
        }
        driver.await(10_000);
        StreamProcessor.ShutdownReport sr = engine.shutdown();
        writer.close();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // JVM already shutting down
        }

        MetricsCollector.Measurement m = engine.metrics().measurement();
        AccuracyEvaluator.Report acc = iot.evaluator().report();
        LoadDriver.Stats ds2 = driver.stats();
        LatencyStats alertLat = iot.alerts().alertLatency();
        BenchmarkResult r = new BenchmarkResult();
        r.put("timestamp", Instant.now().toString());
        r.putAll(ec.describe());
        r.putAll(wc.describe());
        r.put("detector", ds.kind());
        r.put("submitted", ds2.submitted());
        r.put("processed", m.counts().processed());
        r.put("throughput_eps", m.throughputPerSecond());
        r.put("invalid_events", iot.invalidEvents());
        r.put("window_results", iot.windowResults());
        r.put("alerts", iot.alerts().alerts());
        r.put("e2e_p50_us", m.endToEnd().p50() / 1e3);
        r.put("e2e_p99_us", m.endToEnd().p99() / 1e3);
        r.put("alert_latency_p50_us", alertLat.p50() / 1e3);
        r.put("alert_latency_p99_us", alertLat.p99() / 1e3);
        r.put("critical_e2e_p99_us", m.endToEnd(EventPriority.CRITICAL).p99() / 1e3);
        r.put("tp", acc.tp());
        r.put("fp", acc.fp());
        r.put("tn", acc.tn());
        r.put("fn", acc.fn());
        r.put("precision", acc.precision());
        r.put("recall", acc.recall());
        r.put("f1", acc.f1());
        r.put("fpr", acc.falsePositiveRate());
        r.put("fnr", acc.falseNegativeRate());
        r.put("drained", sr.drained());
        Path summary = Path.of(c.getString("iot.summaryFile", "results/iot_demo_summary.csv"));
        CsvWriter.append(summary, r);
        writeWindowSample(Path.of(c.getString("iot.windowFile", "results/iot_window_stats.csv")), iot.window().latestResults());

        LOG.info(String.format(Locale.ROOT, "Done: %,d events processed, %,d invalid dropped, %,d alerts (%d written to %s)",
                m.counts().processed(), iot.invalidEvents(), iot.alerts().alerts(), writer.written(), alertsFile));
        LOG.info("Detection vs ground truth: " + acc);
        for (Map.Entry<AnomalyType, double[]> e : acc.perType().entrySet()) {
            LOG.info(String.format(Locale.ROOT, "  recall %-17s %6.0f labelled, %6.0f detected, recall %.3f",
                    e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        }
        LOG.info("End-to-end latency: " + m.endToEnd());
        LOG.info("Alert generation latency: " + alertLat);
        for (IoTAlert a : iot.alerts().recentAlerts().subList(0, Math.min(5, iot.alerts().recentAlerts().size()))) {
            LOG.info("  example alert: " + a.severity() + " " + a.deviceId() + " " + a.sensorType() + " value="
                    + String.format(Locale.ROOT, "%.2f", a.value()) + " [" + a.detector() + ": " + a.reason() + "]");
        }
        return r;
    }

    private static void writeWindowSample(Path file, Map<String, WindowResult> latest) {
        List<List<String>> rows = new ArrayList<>();
        int n = 0;
        for (WindowResult w : latest.values()) {
            if (n++ >= 200) {
                break;
            }
            rows.add(List.of(w.key(), Long.toString(w.windowStart()), Long.toString(w.windowEnd()),
                    Long.toString(w.count()), BenchmarkResult.format(w.average()), BenchmarkResult.format(w.min()),
                    BenchmarkResult.format(w.max())));
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CsvWriter.appendRows(file, List.of("series", "window_start", "window_end", "count", "avg", "min", "max"), rows);
    }

    /** Thread-safe, bounded CSV writer for alerts. */
    private static final class AlertWriter implements java.util.function.Consumer<IoTAlert> {
        private final long maxRows;
        private final AtomicLong written = new AtomicLong();
        private BufferedWriter out;

        AlertWriter(Path file, long maxRows) {
            this.maxRows = maxRows;
            try {
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                out = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
                out.write("timestamp_ms,device,sensor,region,value,severity,priority,score,detector,alert_latency_us,ground_truth,reason");
                out.newLine();
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot open alert file " + file, e);
            }
        }

        @Override
        public synchronized void accept(IoTAlert a) {
            if (out == null || written.get() >= maxRows) {
                return;
            }
            try {
                out.write(a.timestampMillis() + "," + a.deviceId() + "," + a.sensorType() + "," + a.region() + ","
                        + BenchmarkResult.format(a.value()) + "," + a.severity() + "," + a.priority() + ","
                        + BenchmarkResult.format(a.score()) + "," + a.detector() + ","
                        + BenchmarkResult.format(a.alertLatencyNanos() / 1e3) + "," + a.groundTruthAnomaly() + ",\""
                        + (a.reason() == null ? "" : a.reason().replace("\"", "'")) + "\"");
                out.newLine();
                written.incrementAndGet();
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write alert", e);
            }
        }

        long written() {
            return written.get();
        }

        synchronized void close() {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } finally {
                    out = null;
                }
            }
        }
    }
}
