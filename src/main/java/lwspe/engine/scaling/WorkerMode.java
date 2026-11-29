package lwspe.engine.scaling;

/** Worker pool sizing strategy. */
public enum WorkerMode {
    /** A constant number of active workers (baseline). */
    FIXED,
    /** Active worker count adjusted between min and max by {@link AdaptiveScalingController}. */
    ADAPTIVE
}
