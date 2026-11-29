package lwspe.engine.anomaly;

/**
 * Outcome of evaluating one reading.
 *
 * @param severity alert level
 * @param score    detector-specific anomaly score (z-score for statistical detectors,
 *                 normalised exceedance for threshold detectors); higher = more anomalous
 * @param detector name of the detector that produced the decision
 * @param reason   short explanation (only populated for anomalies to avoid allocation)
 */
public record Detection(Severity severity, double score, String detector, String reason) {

    /**
     * @param score    score
     * @param detector detector name
     * @return a NORMAL detection
     */
    public static Detection normal(double score, String detector) {
        return new Detection(Severity.NORMAL, score, detector, null);
    }

    /** @return whether the reading was flagged */
    public boolean isAnomaly() {
        return severity.isAnomaly();
    }
}
