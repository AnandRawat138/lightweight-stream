package lwspe.application;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

import lwspe.engine.Event;
import lwspe.engine.Sink;
import lwspe.engine.anomaly.Detection;
import lwspe.engine.anomaly.DetectionResult;
import lwspe.engine.anomaly.Severity;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.LatencyTracker;

/**
 * Terminal stage of the IoT pipeline: generates alerts for anomalous readings, measures
 * alert-generation latency (event creation → alert creation) and feeds the accuracy
 * evaluator with every decision. Thread-safe.
 */
public final class AlertSink implements Sink<DetectionResult<SensorReading>> {

    private final AccuracyEvaluator evaluator;
    private final Consumer<IoTAlert> listener;
    private final int recentCapacity;
    private final ArrayDeque<IoTAlert> recent = new ArrayDeque<>();
    private final Map<Severity, LongAdder> bySeverity = new EnumMap<>(Severity.class);
    private final LatencyTracker alertLatency = new LatencyTracker("alert_latency", 32);

    /**
     * @param evaluator      accuracy accumulator (may be null)
     * @param listener       optional alert consumer, e.g. a CSV writer (may be null; must be thread-safe)
     * @param recentCapacity number of most recent alerts retained in memory
     */
    public AlertSink(AccuracyEvaluator evaluator, Consumer<IoTAlert> listener, int recentCapacity) {
        this.evaluator = evaluator;
        this.listener = listener;
        this.recentCapacity = recentCapacity;
        for (Severity s : Severity.values()) {
            bySeverity.put(s, new LongAdder());
        }
    }

    @Override
    public void accept(Event<DetectionResult<SensorReading>> event) {
        DetectionResult<SensorReading> r = event.payload();
        SensorReading reading = r.reading();
        Detection d = r.detection();
        bySeverity.get(d.severity()).increment();
        if (evaluator != null) {
            evaluator.record(reading.groundTruthAnomaly(), d.isAnomaly(), reading.anomalyType());
        }
        if (!d.isAnomaly()) {
            return;
        }
        long latency = System.nanoTime() - event.createdNanos();
        alertLatency.record(latency);
        IoTAlert alert = new IoTAlert(reading.deviceId(), reading.sensorType(), reading.region(),
                reading.timestampMillis(), reading.value(), d.severity(), event.priority(), d.score(),
                d.detector(), d.reason(), latency, reading.groundTruthAnomaly());
        if (recentCapacity > 0) {
            synchronized (recent) {
                if (recent.size() >= recentCapacity) {
                    recent.pollFirst();
                }
                recent.addLast(alert);
            }
        }
        if (listener != null) {
            listener.accept(alert);
        }
    }

    /**
     * @param s severity
     * @return number of decisions with that severity
     */
    public long count(Severity s) {
        return bySeverity.get(s).sum();
    }

    /** @return number of alerts (WARNING + CRITICAL) */
    public long alerts() {
        return count(Severity.WARNING) + count(Severity.CRITICAL);
    }

    /** @return alert generation latency (creation of the input event → alert) */
    public LatencyStats alertLatency() {
        return alertLatency.snapshot();
    }

    /** Clears the alert latency histogram (e.g. after warm-up). */
    public void resetLatency() {
        alertLatency.reset();
    }

    /** @return the most recent alerts (bounded) */
    public List<IoTAlert> recentAlerts() {
        synchronized (recent) {
            return new ArrayList<>(recent);
        }
    }
}
