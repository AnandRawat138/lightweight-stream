package lwspe.engine.operators;

import java.util.Objects;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;
import lwspe.engine.OperatorException;
import lwspe.engine.Sink;

/**
 * Runs an inner operator as a <em>side branch</em>: every input event is forwarded unchanged
 * to the main chain, while the inner operator's outputs go to a side sink. This turns the
 * linear pipeline into a simple tree without extra queues, e.g. computing windowed
 * statistics for a dashboard while per-event anomaly detection continues downstream.
 *
 * @param <T> payload type of the main chain
 * @param <R> output type of the inner operator
 */
public final class TapOperator<T, R> implements Operator<T, T> {

    private final String name;
    private final Operator<T, R> inner;
    private final Sink<R> sideSink;
    private final Collector<R> sideCollector;

    /**
     * @param name     operator name
     * @param inner    operator computing the side output
     * @param sideSink receives the side output (must be thread-safe)
     */
    public TapOperator(String name, Operator<T, R> inner, Sink<R> sideSink) {
        this.name = Objects.requireNonNull(name, "name");
        this.inner = Objects.requireNonNull(inner, "inner");
        this.sideSink = Objects.requireNonNull(sideSink, "sideSink");
        this.sideCollector = e -> {
            try {
                sideSink.accept(e);
            } catch (Exception ex) {
                throw new OperatorException(name + "/side-sink", ex);
            }
        };
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void open() throws Exception {
        inner.open();
    }

    @Override
    public void process(Event<T> event, Collector<T> out) throws Exception {
        inner.process(event, sideCollector);
        out.emit(event);
    }

    @Override
    public void flush(Collector<T> out) throws Exception {
        inner.flush(sideCollector);
        sideSink.flush();
    }

    @Override
    public void close() {
        inner.close();
    }

    /** @return the wrapped operator (e.g. to query window results) */
    public Operator<T, R> inner() {
        return inner;
    }
}
