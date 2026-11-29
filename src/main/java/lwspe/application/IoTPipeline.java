package lwspe.application;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

import lwspe.engine.EventPriority;
import lwspe.engine.Pipeline;
import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.anomaly.DetectionResult;
import lwspe.engine.anomaly.Severity;
import lwspe.engine.config.Config;
import lwspe.engine.operators.AnomalyDetectionOperator;
import lwspe.engine.operators.PriorityAssignmentOperator;
import lwspe.engine.operators.TapOperator;
import lwspe.engine.operators.WindowOperator;
import lwspe.engine.operators.WindowResult;
import lwspe.engine.operators.WindowSpec;
import lwspe.workload.SyntheticWork;

/**
 * The real-time IoT edge anomaly-detection pipeline:
 * <pre>
 *  1 ingestion (engine.submit)
 *  2 validate        drop malformed messages (missing ids, NaN, unknown unit, implausible value)
 *  3 filter          keep configured regions / sensor types
 *  4 transform       unit normalisation (°F → °C) → {@link SensorReading} (+ optional synthetic CPU cost)
 *  5 window          keyed tumbling/sliding window statistics per series (side output)
 *  6 detect          anomaly detection (threshold / z-score / hybrid)
 *  7 prioritise      CRITICAL alert → CRITICAL, WARNING → HIGH, otherwise device priority
 *  8 alert           alert generation, alert latency, accuracy evaluation
 * </pre>
 */
public final class IoTPipeline {

    /**
     * Pipeline parameters.
     *
     * @param window                 window definition for the statistics stage
     * @param allowedLatenessMillis  window lateness
     * @param operatorCostIterations synthetic CPU work per event in the transform stage
     * @param regionFilter           regions to keep (empty = all)
     * @param sensorFilter           sensor types to keep (empty = all)
     */
    public record Settings(WindowSpec window, long allowedLatenessMillis, int operatorCostIterations,
                           Set<String> regionFilter, Set<SensorType> sensorFilter) {
        /**
         * Copies sets.
         *
         * @param window                 window
         * @param allowedLatenessMillis  lateness
         * @param operatorCostIterations cost
         * @param regionFilter           regions
         * @param sensorFilter           sensors
         */
        public Settings {
            regionFilter = Set.copyOf(regionFilter);
            sensorFilter = sensorFilter.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(sensorFilter));
        }

        /**
         * Reads {@code pipeline.*} keys.
         *
         * @param c                      configuration
         * @param operatorCostIterations synthetic cost from the workload
         * @return settings
         */
        public static Settings fromConfig(Config c, int operatorCostIterations) {
            long size = c.getLong("pipeline.window.sizeMs", 1000);
            long slide = c.getLong("pipeline.window.slideMs", size);
            Set<SensorType> sensors = EnumSet.noneOf(SensorType.class);
            for (String s : c.getList("pipeline.filter.sensors", java.util.List.of())) {
                sensors.add(SensorType.valueOf(s.trim().toUpperCase(java.util.Locale.ROOT)));
            }
            return new Settings(new WindowSpec(size, slide), c.getLong("pipeline.window.allowedLatenessMs", 200),
                    operatorCostIterations, Set.copyOf(c.getList("pipeline.filter.regions", java.util.List.of())), sensors);
        }
    }

    private final Pipeline<IoTEvent> pipeline;
    private final WindowOperator<SensorReading> window;
    private final AnomalyDetectionOperator<SensorReading> detection;
    private final AlertSink alerts;
    private final AccuracyEvaluator evaluator;
    private final LongAdder invalid = new LongAdder();
    private final LongAdder filtered = new LongAdder();
    private final LongAdder windowResults = new LongAdder();

    private IoTPipeline(Settings s, AnomalyDetector<SensorReading> detector, Consumer<IoTAlert> listener,
                        int recentAlerts) {
        this.evaluator = new AccuracyEvaluator();
        this.alerts = new AlertSink(evaluator, listener, recentAlerts);
        this.window = new WindowOperator<>("window-stats", s.window(), SensorReading::seriesKey,
                SensorReading::value, s.allowedLatenessMillis());
        this.detection = new AnomalyDetectionOperator<>("detect-" + detector.name(), detector, true);
        int cost = s.operatorCostIterations();
        Set<String> regions = s.regionFilter();
        Set<SensorType> sensors = s.sensorFilter();
        this.pipeline = Pipeline.<IoTEvent>builder("iot-anomaly")
                .filter("validate", e -> {
                    boolean ok = isValid(e);
                    if (!ok) {
                        invalid.increment();
                    }
                    return ok;
                })
                .filter("filter", e -> {
                    boolean keep = (regions.isEmpty() || regions.contains(e.region()))
                            && (sensors.isEmpty() || sensors.contains(e.sensorType()));
                    if (!keep) {
                        filtered.increment();
                    }
                    return keep;
                })
                .map("transform", e -> toReading(e, cost))
                .then(new TapOperator<SensorReading, WindowResult>("window", window, r -> windowResults.increment()))
                .then(detection)
                .then(new PriorityAssignmentOperator<DetectionResult<SensorReading>>("prioritise", IoTPipeline::alertPriority))
                .sink("alert", alerts);
    }

    /**
     * Builds the pipeline.
     *
     * @param s            settings
     * @param detector     anomaly detector
     * @param listener     optional alert consumer (thread-safe; may be null)
     * @param recentAlerts number of recent alerts kept in memory
     * @return the pipeline and its handles
     */
    public static IoTPipeline create(Settings s, AnomalyDetector<SensorReading> detector,
                                     Consumer<IoTAlert> listener, int recentAlerts) {
        return new IoTPipeline(s, detector, listener, recentAlerts);
    }

    /**
     * Validation rule of stage 2.
     *
     * @param e raw message
     * @return whether the message is well-formed and physically plausible
     */
    public static boolean isValid(IoTEvent e) {
        if (e == null || e.deviceId() == null || e.deviceId().isBlank() || e.sensorType() == null) {
            return false;
        }
        double v = e.value();
        if (!Double.isFinite(v)) {
            return false;
        }
        Double canonical = canonicalValue(e.sensorType(), v, e.unit());
        return canonical != null && e.sensorType().isPlausible(canonical);
    }

    /**
     * Unit normalisation.
     *
     * @param type  sensor type
     * @param value reported value
     * @param unit  reported unit
     * @return value in the canonical unit, or {@code null} for an unknown unit
     */
    static Double canonicalValue(SensorType type, double value, String unit) {
        if (unit == null || unit.equals(type.unit())) {
            return value;
        }
        if (type == SensorType.TEMPERATURE && unit.equals("F")) {
            return (value - 32.0) * 5.0 / 9.0;
        }
        return null;
    }

    /**
     * Transformation of stage 4 (input already validated).
     *
     * @param e    raw message
     * @param cost synthetic CPU work iterations
     * @return the canonical reading
     */
    public static SensorReading toReading(IoTEvent e, int cost) {
        if (cost > 0) {
            SyntheticWork.burn(cost, Double.doubleToRawLongBits(e.value()) ^ e.sampleIndex());
        }
        double v = canonicalValue(e.sensorType(), e.value(), e.unit());
        return new SensorReading(e.deviceId(), e.sensorType(), e.region(), e.timestampMillis(), v,
                e.seriesKey(), e.priority(), e.groundTruthAnomaly(), e.anomalyType(), e.sampleIndex());
    }

    private static EventPriority alertPriority(DetectionResult<SensorReading> r, EventPriority current) {
        Severity s = r.detection().severity();
        return switch (s) {
            case CRITICAL -> EventPriority.CRITICAL;
            case WARNING -> current.ordinal() < EventPriority.HIGH.ordinal() ? current : EventPriority.HIGH;
            default -> current;
        };
    }

    /** @return the engine pipeline */
    public Pipeline<IoTEvent> pipeline() {
        return pipeline;
    }

    /** @return the window statistics operator (query API for window results) */
    public WindowOperator<SensorReading> window() {
        return window;
    }

    /** @return the detection operator */
    public AnomalyDetectionOperator<SensorReading> detection() {
        return detection;
    }

    /** @return the alert sink */
    public AlertSink alerts() {
        return alerts;
    }

    /** @return the accuracy evaluator */
    public AccuracyEvaluator evaluator() {
        return evaluator;
    }

    /** @return messages rejected by validation */
    public long invalidEvents() {
        return invalid.sum();
    }

    /** @return messages removed by the region/sensor filter */
    public long filteredEvents() {
        return filtered.sum();
    }

    /** @return emitted window results */
    public long windowResults() {
        return windowResults.sum();
    }
}
