package lwspe.engine;

/**
 * A processing step of a {@link Pipeline}.
 *
 * <p>Operators are chained (fused) and executed synchronously by whichever worker thread
 * dequeued the input event. Consequently <strong>an operator instance is invoked
 * concurrently by several workers</strong> and must be thread-safe. Stateless operators are
 * trivially safe; stateful operators keep per-key state in concurrent structures.</p>
 *
 * @param <I> input payload type
 * @param <O> output payload type
 */
public interface Operator<I, O> {

    /** @return a human-readable operator name, used in logs, metrics and errors */
    String name();

    /**
     * Processes one event and emits zero or more results downstream.
     *
     * @param event the input event
     * @param out   the downstream collector
     * @throws Exception any failure; the engine wraps it into an {@link OperatorException}
     *                   and routes it to the configured error policy (never swallowed)
     */
    void process(Event<I> event, Collector<O> out) throws Exception;

    /**
     * Called once before the first event.
     *
     * @throws Exception if initialisation fails (engine start fails)
     */
    default void open() throws Exception {
    }

    /**
     * Called once at end-of-stream during graceful shutdown, after all in-flight events have
     * been processed. Stateful operators emit pending results (e.g. incomplete windows) here.
     *
     * @param out the downstream collector
     * @throws Exception on failure
     */
    default void flush(Collector<O> out) throws Exception {
    }

    /** Releases resources. Called once after {@link #flush(Collector)}. */
    default void close() {
    }
}
