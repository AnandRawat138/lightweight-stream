package lwspe.engine.operators;

import java.util.Objects;
import java.util.function.Function;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;

/**
 * Transforms each payload one-to-one. A {@code null} result drops the event (useful for
 * parse-or-discard transformations). Stateless and thread-safe provided the function is.
 *
 * @param <I> input payload type
 * @param <O> output payload type
 */
public final class MapOperator<I, O> implements Operator<I, O> {

    private final String name;
    private final Function<? super I, ? extends O> function;

    /**
     * @param name     operator name
     * @param function transformation; must be thread-safe
     */
    public MapOperator(String name, Function<? super I, ? extends O> function) {
        this.name = Objects.requireNonNull(name, "name");
        this.function = Objects.requireNonNull(function, "function");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<I> event, Collector<O> out) {
        O result = function.apply(event.payload());
        if (result != null) {
            out.emit(event.withPayload(result));
        }
    }
}
