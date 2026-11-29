package lwspe.engine.anomaly;

/**
 * Lightweight streaming anomaly detector. Implementations must be thread-safe because the
 * detection operator is invoked concurrently by several workers. No machine-learning model
 * is involved: the provided detectors are rule-based (threshold) and statistical
 * (rolling z-score).
 *
 * @param <T> reading type
 */
public interface AnomalyDetector<T> {

    /** @return detector name */
    String name();

    /**
     * Evaluates one reading (and, for stateful detectors, updates the state).
     *
     * @param reading the reading
     * @return the decision
     */
    Detection detect(T reading);
}
