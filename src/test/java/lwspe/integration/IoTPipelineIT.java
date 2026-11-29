package lwspe.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import lwspe.application.AnomalyType;
import lwspe.application.IoTAlert;
import lwspe.application.IoTAnomalyDetector;
import lwspe.application.IoTEvent;
import lwspe.application.IoTPipeline;
import lwspe.application.SensorType;
import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.StreamProcessor;
import lwspe.engine.anomaly.Severity;
import lwspe.engine.config.Config;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.operators.WindowSpec;
import lwspe.workload.LoadDriver;
import lwspe.workload.WorkloadConfig;

/** IoT event → validation → detection → alert, through a running engine. */
class IoTPipelineIT {

    private static IoTEvent reading(String dev, SensorType t, long ts, double v, boolean label) {
        return new IoTEvent(dev, t, ts, v, t.unit(), "eu-west", EventPriority.LOW, label,
                label ? AnomalyType.SPIKE : AnomalyType.NONE, dev + "|" + t, ts, null);
    }

    @Test
    void spikeProducesCriticalAlertAndMalformedEventsAreDropped() throws Exception {
        List<IoTAlert> alerts = Collections.synchronizedList(new ArrayList<>());
        IoTAnomalyDetector.Settings ds = IoTAnomalyDetector.fromConfig(Config.of(Map.of(
                "anomaly.detector", "HYBRID", "anomaly.zscore.window", "50", "anomaly.zscore.minSamples", "20")));
        IoTPipeline iot = IoTPipeline.create(new IoTPipeline.Settings(WindowSpec.tumbling(1000), 0, 0, Set.of(), Set.of()),
                IoTAnomalyDetector.create(ds), alerts::add, 100);
        // single worker: strict per-series order for a deterministic z-score
        StreamProcessor<IoTEvent> engine = StreamProcessor.create(EngineConfig.builder().workers(1).build(),
                iot.pipeline()).start();
        long seq = 0;
        for (int i = 0; i < 100; i++) {
            double v = 22.0 + 0.1 * Math.sin(i);
            engine.submit(Event.of(seq++, "d1", reading("d1", SensorType.TEMPERATURE, i * 100L, v, false),
                    EventPriority.LOW, i * 100L));
        }
        // malformed: missing id, NaN
        engine.submit(Event.of(seq++, "x", reading(null, SensorType.TEMPERATURE, 0, 1, false), EventPriority.LOW, 0));
        engine.submit(Event.of(seq++, "x", reading("d1", SensorType.TEMPERATURE, 0, Double.NaN, false), EventPriority.LOW, 0));
        // spike: +3 °C on a series with std ~0.07 -> z >> 6 (CRITICAL by z-score, normal by thresholds)
        engine.submit(Event.of(seq++, "d1", reading("d1", SensorType.TEMPERATURE, 10_100, 25.0, true),
                EventPriority.LOW, 10_100));
        // over-pressure: CRITICAL by static threshold
        engine.submit(Event.of(seq++, "d2", reading("d2", SensorType.PRESSURE, 10_200, 125.0, true),
                EventPriority.LOW, 10_200));
        engine.shutdown();

        assertEquals(2, iot.invalidEvents());
        assertEquals(2, alerts.size(), "alerts: " + alerts);
        for (IoTAlert a : alerts) {
            assertEquals(Severity.CRITICAL, a.severity());
            assertEquals(EventPriority.CRITICAL, a.priority(), "priority assignment stage");
            assertTrue(a.groundTruthAnomaly());
            assertTrue(a.alertLatencyNanos() > 0);
        }
        assertTrue(alerts.stream().anyMatch(a -> a.detector().equals("zscore")));
        assertTrue(alerts.stream().anyMatch(a -> a.detector().equals("threshold")));
        var acc = iot.evaluator().report();
        assertEquals(2, acc.tp());
        assertEquals(0, acc.fp());
        assertEquals(100, acc.tn());
        assertTrue(iot.windowResults() > 0, "window statistics emitted");
        assertTrue(iot.window().latestResult("d1|TEMPERATURE") != null);
    }

    @Test
    void loadDriverRunsSyntheticWorkloadThroughFullEngine() throws Exception {
        Config c = Config.of(Map.of("workload.rate", "20000", "workload.warmupSec", "0.2", "workload.durationSec", "1",
                "workload.devices", "50", "workload.priorityDistribution", "CRITICAL:0.1,NORMAL:0.9",
                "workload.anomalyRate", "0.01"));
        WorkloadConfig wc = WorkloadConfig.fromConfig(c);
        IoTPipeline iot = IoTPipeline.create(IoTPipeline.Settings.fromConfig(c, 0),
                IoTAnomalyDetector.create(IoTAnomalyDetector.fromConfig(c)), null, 10);
        StreamProcessor<IoTEvent> engine = StreamProcessor.create(EngineConfig.fromConfig(Config.load(new String[0])),
                iot.pipeline()).start();
        LoadDriver driver = new LoadDriver(engine, wc);
        driver.start();
        assertTrue(driver.await(10_000));
        engine.shutdown();
        LoadDriver.Stats s = driver.stats();
        assertEquals(2, s.producerThreads(), "one producer per non-zero priority class");
        assertEquals(s.submitted(), s.accepted());
        assertTrue(s.submitted() > 20_000 * 1.2 * 0.9, "submitted " + s.submitted());
        assertEquals(s.submitted(), engine.metrics().measurement().counts().processed());
        assertTrue(engine.metrics().measurement().endToEnd(EventPriority.CRITICAL).count() > 0);
        assertTrue(iot.evaluator().report().total() > 0);
    }
}
