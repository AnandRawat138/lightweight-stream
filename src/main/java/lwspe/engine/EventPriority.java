package lwspe.engine;

/**
 * Scheduling priority of an {@link Event}.
 *
 * <p>The declaration order is significant: a lower {@link #ordinal()} means a more urgent
 * event. Priority-aware queues serve {@code CRITICAL} first and use an aging mechanism so
 * that {@code LOW} events are never starved indefinitely.</p>
 */
public enum EventPriority {
    /** Safety-relevant events, e.g. readings from critical equipment. */
    CRITICAL,
    /** Important but not safety-relevant events. */
    HIGH,
    /** Default priority. */
    NORMAL,
    /** Best-effort events; the first candidates for load shedding. */
    LOW;

    private static final EventPriority[] VALUES = values();

    /** Number of priority levels. */
    public static final int COUNT = VALUES.length;

    /**
     * Returns the priority for a level index (0 = most urgent).
     *
     * @param level level index in {@code [0, COUNT)}
     * @return the priority
     */
    public static EventPriority ofLevel(int level) {
        return VALUES[level];
    }

    /**
     * Parses a priority name case-insensitively.
     *
     * @param name the name, e.g. {@code "critical"}
     * @return the priority
     * @throws IllegalArgumentException if the name is unknown
     */
    public static EventPriority parse(String name) {
        return valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
