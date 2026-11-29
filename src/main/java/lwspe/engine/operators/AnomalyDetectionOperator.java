package lwspe.engine.operators;

import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;
import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.anomaly.Detection;
import lwspe.engine.anomaly.DetectionResult;

/**
 * Applies an {@link AnomalyDetector} to each event and emits a {@link DetectionResult}.
 *
 * @param <T> reading type
 */
public final class AnomalyDetectionOperator<T> implements Operator<T, DetectionResult<T>> {

    private final String name;
    private final AnomalyDetector<T> detector;
    private final boolean emitNormal;
    private final LongAdder evaluated = new LongAdder();
    private final LongAdder flagged = new LongAdder();

    /**
     * @param name       operator name
     * @param detector   detector (thread-safe)
     * @param emitNormal whether non-anomalous results are emitted too (needed for accuracy
     *                   evaluation); if false only anomalies are forwarded
     */
    public AnomalyDetectionOperator(String name, AnomalyDetector<T> detector, boolean emitNormal) {
        this.name = Objects.requireNonNull(name, "name");
        this.detector = Objects.requireNonNull(detector, "detector");
        this.emitNormal = emitNormal;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<T> event, Collector<DetectionResult<T>> out) {
        Detection d = detector.detect(event.payload());
        evaluated.increment();
        if (d.isAnomaly()) {
            flagged.increment();
        }
        if (emitNormal || d.isAnomaly()) {
            out.emit(event.withPayload(new DetectionResult<>(event.payload(), d)));
        }
    }

    /** @return the detector */
    public AnomalyDetector<T> detector() {
        return detector;
    }

    /** @return number of evaluated readings */
    public long evaluated() {
        return evaluated.sum();
    }

    /** @return number of flagged readings */
    public long flagged() {
        return flagged.sum();
    }
}
