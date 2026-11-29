package lwspe.engine.operators;

import java.util.Objects;
import java.util.function.BiFunction;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.Operator;

/**
 * Re-assigns the priority of each event from its payload (and current priority), e.g. to
 * raise the priority of results that represent critical alerts. Stateless.
 *
 * @param <T> payload type
 */
public final class PriorityAssignmentOperator<T> implements Operator<T, T> {

    private final String name;
    private final BiFunction<? super T, EventPriority, EventPriority> assignment;

    /**
     * @param name       operator name
     * @param assignment maps (payload, current priority) to the new priority
     */
    public PriorityAssignmentOperator(String name, BiFunction<? super T, EventPriority, EventPriority> assignment) {
        this.name = Objects.requireNonNull(name, "name");
        this.assignment = Objects.requireNonNull(assignment, "assignment");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<T> event, Collector<T> out) {
        EventPriority p = assignment.apply(event.payload(), event.priority());
        out.emit(event.withPriority(p == null ? event.priority() : p));
    }
}
