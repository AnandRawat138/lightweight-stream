package lwspe.engine.backpressure;

/** Ingestion regulation strategy. */
public enum BackpressureMode {
    /** No regulation beyond the queue's {@link lwspe.engine.queue.OverflowPolicy}. */
    DISABLED,
    /** Static high/low watermark hysteresis: block above high until below low. */
    FIXED,
    /** Multi-signal adaptive controller with NORMAL/WARNING/THROTTLED/CRITICAL states. */
    ADAPTIVE
}
