package lwspe.engine.operators;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAccumulator;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;

/**
 * Keyed running (unwindowed) aggregation: count, sum, average, minimum and maximum per key
 * since start. Events are forwarded unchanged; current aggregates are queried through
 * {@link #snapshot(String)} / {@link #snapshots()}.
 *
 * <p>The implementation is lock-free: per-key cells are striped adders/accumulators
 * ({@link LongAdder}, {@link DoubleAdder}, {@link DoubleAccumulator}), so concurrent workers
 * updating the same hot key do not serialise. A snapshot reads the cells individually and
 * is therefore only weakly consistent while updates are in flight (e.g. the average may
 * combine a sum and a count read microseconds apart); it is exact once the stream is
 * quiescent.</p>
 *
 * @param <T> payload type
 */
public final class AggregateOperator<T> implements Operator<T, T> {

    private final String name;
    private final Function<? super T, String> keyFunction;
    private final ToDoubleFunction<? super T> valueFunction;
    private final ConcurrentHashMap<String, Cell> cells = new ConcurrentHashMap<>();

    /**
     * @param name          operator name
     * @param keyFunction   grouping key; {@code null} uses {@link Event#key()}
     * @param valueFunction aggregated value
     */
    public AggregateOperator(String name, Function<? super T, String> keyFunction,
                             ToDoubleFunction<? super T> valueFunction) {
        this.name = Objects.requireNonNull(name, "name");
        this.keyFunction = keyFunction;
        this.valueFunction = Objects.requireNonNull(valueFunction, "valueFunction");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<T> event, Collector<T> out) {
        T p = event.payload();
        String key = keyFunction == null ? event.key() : keyFunction.apply(p);
        if (key == null) {
            throw new IllegalArgumentException("aggregation key must not be null");
        }
        cells.computeIfAbsent(key, k -> new Cell()).add(valueFunction.applyAsDouble(p));
        out.emit(event);
    }

    /**
     * @param key key
     * @return the key's aggregate, or {@code null} if never seen
     */
    public AggregateSnapshot snapshot(String key) {
        Cell c = cells.get(key);
        return c == null ? null : c.snapshot(key);
    }

    /** @return aggregates of all keys, sorted by key */
    public Map<String, AggregateSnapshot> snapshots() {
        Map<String, AggregateSnapshot> m = new TreeMap<>();
        cells.forEach((k, c) -> m.put(k, c.snapshot(k)));
        return m;
    }

    /**
     * Running aggregate of one key.
     *
     * @param key   key
     * @param count number of values
     * @param sum   sum
     * @param min   minimum
     * @param max   maximum
     */
    public record AggregateSnapshot(String key, long count, double sum, double min, double max) {
        /** @return average, NaN if empty */
        public double average() {
            return count == 0 ? Double.NaN : sum / count;
        }
    }

    private static final class Cell {
        final LongAdder count = new LongAdder();
        final DoubleAdder sum = new DoubleAdder();
        final DoubleAccumulator min = new DoubleAccumulator(Math::min, Double.POSITIVE_INFINITY);
        final DoubleAccumulator max = new DoubleAccumulator(Math::max, Double.NEGATIVE_INFINITY);

        void add(double v) {
            count.increment();
            sum.add(v);
            min.accumulate(v);
            max.accumulate(v);
        }

        AggregateSnapshot snapshot(String key) {
            return new AggregateSnapshot(key, count.sum(), sum.sum(), min.get(), max.get());
        }
    }
}
