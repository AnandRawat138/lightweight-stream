package lwspe.engine;

/**
 * Receives the output of an {@link Operator} and forwards it to the next operator.
 *
 * @param <T> payload type
 */
@FunctionalInterface
public interface Collector<T> {

    /**
     * Emits an event downstream. Downstream failures propagate as {@link OperatorException}.
     *
     * @param event the event
     */
    void emit(Event<T> event);

    /**
     * Returns a collector that discards everything (used after terminal sinks).
     *
     * @param <T> payload type
     * @return the no-op collector
     */
    static <T> Collector<T> discarding() {
        return e -> { };
    }
}
