package lwspe.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Predicate;

import lwspe.engine.operators.FilterOperator;
import lwspe.engine.operators.MapOperator;

/**
 * An immutable, linear chain of operators executed as a single fused unit.
 *
 * <p>Operators are <em>chained</em> (comparable to operator chaining in Apache Flink): a
 * worker thread that dequeues an event invokes the whole chain synchronously, so no
 * intermediate queues, thread hand-offs or serialisation exist between operators. This is
 * the main source of the engine's low per-event overhead.</p>
 *
 * <p>Construct with the type-safe fluent {@link Builder}:</p>
 * <pre>{@code
 * Pipeline<Reading> p = Pipeline.<Reading>builder("demo")
 *         .filter("valid", Reading::isValid)
 *         .map("celsius", r -> r.toCelsius())
 *         .then(new WindowOperator<>(...))
 *         .sink("out", e -> handle(e));
 * }</pre>
 *
 * @param <I> payload type of events entering the pipeline
 */
public final class Pipeline<I> {

    private final String name;
    private final List<Operator<Object, Object>> operators;
    private final List<Stage> stages;
    private final Collector<I> head;

    @SuppressWarnings("unchecked")
    private Pipeline(String name, List<Operator<?, ?>> ops) {
        this.name = name;
        List<Operator<Object, Object>> list = new ArrayList<>(ops.size());
        for (Operator<?, ?> op : ops) {
            list.add((Operator<Object, Object>) op);
        }
        this.operators = Collections.unmodifiableList(list);
        // Build the fused chain back to front.
        Stage[] built = new Stage[list.size()];
        Collector<Object> next = Collector.discarding();
        for (int i = list.size() - 1; i >= 0; i--) {
            built[i] = new Stage(list.get(i), next);
            next = built[i];
        }
        this.stages = List.of(built);
        this.head = (Collector<I>) (Collector<?>) (built.length == 0 ? Collector.discarding() : built[0]);
    }

    /**
     * Starts building a pipeline.
     *
     * @param name pipeline name
     * @param <T>  input payload type
     * @return a builder
     */
    public static <T> Builder<T, T> builder(String name) {
        return new Builder<>(name, new ArrayList<>());
    }

    /** @return the pipeline name */
    public String name() {
        return name;
    }

    /** @return the operators in execution order */
    public List<Operator<Object, Object>> operators() {
        return operators;
    }

    /**
     * Runs one event through the whole chain on the calling thread.
     *
     * @param event the input event
     * @throws OperatorException if any operator fails
     */
    public void process(Event<I> event) {
        head.emit(event);
    }

    /**
     * Opens all operators in order.
     *
     * @throws OperatorException if an operator fails to open
     */
    public void open() {
        for (Operator<Object, Object> op : operators) {
            try {
                op.open();
            } catch (Exception e) {
                throw new OperatorException(op.name(), e);
            }
        }
    }

    /**
     * Signals end-of-stream: flushes each operator in order so that results emitted during a
     * flush still traverse the remaining downstream operators.
     *
     * @throws OperatorException if an operator fails to flush
     */
    public void flush() {
        for (Stage stage : stages) {
            try {
                stage.operator.flush(stage.next);
            } catch (OperatorException e) {
                throw e;
            } catch (Exception e) {
                throw new OperatorException(stage.operator.name(), e);
            }
        }
    }

    /** Closes all operators; failures are collected and rethrown after all were attempted. */
    public void close() {
        RuntimeException first = null;
        for (Operator<Object, Object> op : operators) {
            try {
                op.close();
            } catch (RuntimeException e) {
                if (first == null) {
                    first = new OperatorException(op.name(), e);
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    /**
     * @return per-operator input/output counters, in execution order
     */
    public List<OperatorStats> operatorStats() {
        List<OperatorStats> out = new ArrayList<>(stages.size());
        for (int i = 0; i < stages.size(); i++) {
            Stage s = stages.get(i);
            long outCount = i + 1 < stages.size() ? stages.get(i + 1).in.sum() : s.terminalOut.sum();
            out.add(new OperatorStats(s.operator.name(), s.in.sum(), outCount));
        }
        return out;
    }

    /**
     * Input and output counts of one operator.
     *
     * @param operator operator name
     * @param in       events received
     * @param out      events emitted
     */
    public record OperatorStats(String operator, long in, long out) {
    }

    /** One fused stage: an operator plus a reference to the next stage. Thread-safe. */
    private static final class Stage implements Collector<Object> {
        final Operator<Object, Object> operator;
        final Collector<Object> next;
        final LongAdder in = new LongAdder();
        final LongAdder terminalOut = new LongAdder();
        private final Collector<Object> downstream;

        Stage(Operator<Object, Object> operator, Collector<Object> next) {
            this.operator = operator;
            this.next = next;
            // The last stage counts its output instead of forwarding it.
            this.downstream = next instanceof Stage ? next : e -> terminalOut.increment();
        }

        @Override
        public void emit(Event<Object> event) {
            in.increment();
            try {
                operator.process(event, downstream);
            } catch (OperatorException e) {
                throw e; // already attributed to the innermost failing operator
            } catch (Exception e) {
                throw new OperatorException(operator.name(), e);
            }
        }
    }

    /**
     * Type-safe fluent builder.
     *
     * @param <I> pipeline input type
     * @param <C> payload type at the current end of the chain
     */
    public static final class Builder<I, C> {
        private final String name;
        private final List<Operator<?, ?>> ops;

        private Builder(String name, List<Operator<?, ?>> ops) {
            this.name = Objects.requireNonNull(name, "name");
            this.ops = ops;
        }

        /**
         * Appends a filter.
         *
         * @param opName    operator name
         * @param predicate keep-condition
         * @return this builder
         */
        public Builder<I, C> filter(String opName, Predicate<? super C> predicate) {
            ops.add(new FilterOperator<C>(opName, predicate));
            return this;
        }

        /**
         * Appends a one-to-one transformation.
         *
         * @param opName   operator name
         * @param function transformation ({@code null} result drops the event)
         * @param <R>      result type
         * @return builder positioned at the new type
         */
        public <R> Builder<I, R> map(String opName, Function<? super C, ? extends R> function) {
            ops.add(new MapOperator<C, R>(opName, function));
            return new Builder<>(name, ops);
        }

        /**
         * Appends an arbitrary operator.
         *
         * @param operator the operator
         * @param <R>      output type
         * @return builder positioned at the new type
         */
        public <R> Builder<I, R> then(Operator<? super C, R> operator) {
            ops.add(Objects.requireNonNull(operator, "operator"));
            return new Builder<>(name, ops);
        }

        /**
         * Terminates the pipeline with a sink.
         *
         * @param opName sink name
         * @param sink   the sink
         * @return the pipeline
         */
        public Pipeline<I> sink(String opName, Sink<? super C> sink) {
            ops.add(new SinkOperator<C>(opName, sink));
            return new Pipeline<>(name, ops);
        }

        /**
         * Builds the pipeline without a sink (output is discarded).
         *
         * @return the pipeline
         */
        public Pipeline<I> build() {
            return new Pipeline<>(name, ops);
        }
    }

    /** Adapts a {@link Sink} to the operator interface. */
    private static final class SinkOperator<T> implements Operator<T, Void> {
        private final String name;
        private final Sink<? super T> sink;

        SinkOperator(String name, Sink<? super T> sink) {
            this.name = Objects.requireNonNull(name, "name");
            this.sink = Objects.requireNonNull(sink, "sink");
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void process(Event<T> event, Collector<Void> out) throws Exception {
            ((Sink<T>) sink).accept(event);
        }

        @Override
        public void flush(Collector<Void> out) throws Exception {
            sink.flush();
        }
    }
}
