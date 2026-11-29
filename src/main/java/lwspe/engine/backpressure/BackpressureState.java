package lwspe.engine.backpressure;

/**
 * Health state of the ingestion path, ordered by severity.
 */
public enum BackpressureState {
    /** Healthy: events are admitted without any regulation. */
    NORMAL,
    /** Pressure is building (occupancy above low watermark or arrival exceeds service). No
     *  throttling yet; this is the signal for the scaling controller to add workers. */
    WARNING,
    /** Ingestion of non-critical events is rate-limited to a target derived from the
     *  measured processing rate so the queue drains towards the low watermark. */
    THROTTLED,
    /** The queue is nearly full: non-critical events wait for space or, if shedding is
     *  enabled, LOW/NORMAL events are dropped. */
    CRITICAL;

    private static final BackpressureState[] VALUES = values();

    /**
     * @param ordinal ordinal
     * @return the state with that ordinal
     */
    public static BackpressureState ofOrdinal(int ordinal) {
        return VALUES[ordinal];
    }
}
