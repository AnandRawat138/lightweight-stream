package lwspe.engine.operators;

import java.util.Objects;
import java.util.function.Predicate;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;

/**
 * Forwards only events whose payload satisfies a predicate. Stateless and thread-safe
 * provided the predicate is.
 *
 * @param <T> payload type
 */
public final class FilterOperator<T> implements Operator<T, T> {

    private final String name;
    private final Predicate<? super T> predicate;

    /**
     * @param name      operator name
     * @param predicate keep-condition; must be thread-safe
     */
    public FilterOperator(String name, Predicate<? super T> predicate) {
        this.name = Objects.requireNonNull(name, "name");
        this.predicate = Objects.requireNonNull(predicate, "predicate");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<T> event, Collector<T> out) {
        if (predicate.test(event.payload())) {
            out.emit(event);
        }
    }
}
