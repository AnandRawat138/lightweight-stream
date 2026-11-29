package lwspe.engine;

/**
 * Terminal operator of a pipeline.
 *
 * <p>Like all operators, sinks are invoked concurrently by multiple workers and must be
 * thread-safe.</p>
 *
 * @param <T> payload type
 */
@FunctionalInterface
public interface Sink<T> {

    /**
     * Consumes one event.
     *
     * @param event the event
     * @throws Exception on failure (routed to the engine error policy)
     */
    void accept(Event<T> event) throws Exception;

    /**
     * Called once at end-of-stream.
     *
     * @throws Exception on failure
     */
    default void flush() throws Exception {
    }
}
