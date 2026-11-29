package lwspe.engine.operators;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import lwspe.engine.Collector;
import lwspe.engine.Event;
import lwspe.engine.Operator;

/**
 * Keyed event-time window aggregation (tumbling or sliding) computing count, sum, average,
 * minimum and maximum.
 *
 * <h2>Algorithm</h2>
 * <ul>
 *   <li>Each key owns a small state object holding pane aggregates (pane length
 *       {@code gcd(size, slide)}), its maximum event time and the start of the next window
 *       to emit.</li>
 *   <li>An event updates exactly one pane (O(log panes)).</li>
 *   <li>Per-key watermark = max event time of the key − allowed lateness. Every window whose
 *       end is {@code <=} the watermark is emitted by merging its panes, then panes no
 *       longer needed are evicted. State per key is therefore bounded by
 *       {@code (size + lateness) / pane} panes.</li>
 *   <li>Events older than the next window to emit cannot contribute to any open window;
 *       they are counted as late and discarded.</li>
 *   <li>At end-of-stream ({@link #flush(Collector)}) all remaining non-empty windows are
 *       emitted.</li>
 * </ul>
 *
 * <h2>Concurrency</h2>
 * Per-key state lives in a {@link ConcurrentHashMap}; updates synchronise only on the state
 * object of the event's own key, so workers processing different keys never contend.
 * Results are emitted outside the lock.
 *
 * @param <T> input payload type
 */
public final class WindowOperator<T> implements Operator<T, WindowResult> {

    private static final long UNSET = Long.MIN_VALUE;

    private final String name;
    private final WindowSpec spec;
    private final long pane;
    private final Function<? super T, String> keyFunction;
    private final ToDoubleFunction<? super T> valueFunction;
    private final long allowedLatenessMillis;
    private final ConcurrentHashMap<String, KeyState> states = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WindowResult> latest = new ConcurrentHashMap<>();
    private final LongAdder lateEvents = new LongAdder();
    private final LongAdder emittedWindows = new LongAdder();

    /**
     * @param name                  operator name
     * @param spec                  window definition
     * @param keyFunction           extracts the grouping key; {@code null} uses {@link Event#key()}
     * @param valueFunction         extracts the aggregated value
     * @param allowedLatenessMillis how long a window waits for out-of-order events
     */
    public WindowOperator(String name, WindowSpec spec, Function<? super T, String> keyFunction,
                          ToDoubleFunction<? super T> valueFunction, long allowedLatenessMillis) {
        this.name = Objects.requireNonNull(name, "name");
        this.spec = Objects.requireNonNull(spec, "spec");
        this.pane = spec.paneMillis();
        this.keyFunction = keyFunction;
        this.valueFunction = Objects.requireNonNull(valueFunction, "valueFunction");
        if (allowedLatenessMillis < 0) {
            throw new IllegalArgumentException("allowedLatenessMillis must be >= 0");
        }
        this.allowedLatenessMillis = allowedLatenessMillis;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void process(Event<T> event, Collector<WindowResult> out) {
        T payload = event.payload();
        String key = keyFunction == null ? event.key() : keyFunction.apply(payload);
        if (key == null) {
            throw new IllegalArgumentException("window key must not be null");
        }
        double value = valueFunction.applyAsDouble(payload);
        long t = event.eventTimeMillis();
        KeyState ks = states.computeIfAbsent(key, KeyState::new);
        List<WindowResult> ready;
        synchronized (ks) {
            if (ks.nextWindowStart == UNSET) {
                ks.nextWindowStart = spec.firstWindowStart(t);
            }
            if (t < ks.nextWindowStart) {
                lateEvents.increment();
                return;
            }
            long paneStart = Math.floorDiv(t, pane) * pane;
            ks.panes.computeIfAbsent(paneStart, p -> new WindowAggregate()).add(value);
            if (t > ks.maxEventTime) {
                ks.maxEventTime = t;
            }
            ready = ks.fire(ks.maxEventTime - allowedLatenessMillis, false);
        }
        emit(event, ready, out);
    }

    @Override
    public void flush(Collector<WindowResult> out) {
        for (KeyState ks : states.values()) {
            List<WindowResult> ready;
            synchronized (ks) {
                ready = ks.fire(Long.MAX_VALUE, true);
            }
            for (WindowResult r : ready) {
                latest.put(r.key(), r);
                emittedWindows.increment();
                out.emit(Event.of(0, r.key(), r, lwspe.engine.EventPriority.NORMAL, r.windowEnd()));
            }
        }
    }

    private void emit(Event<T> cause, List<WindowResult> ready, Collector<WindowResult> out) {
        if (ready.isEmpty()) {
            return;
        }
        for (WindowResult r : ready) {
            latest.put(r.key(), r);
            emittedWindows.increment();
            out.emit(cause.withPayload(r));
        }
    }

    /**
     * @param key grouping key
     * @return the most recently emitted window result for the key, or {@code null}
     */
    public WindowResult latestResult(String key) {
        return latest.get(key);
    }

    /** @return the most recently emitted result of every key (snapshot copy) */
    public Map<String, WindowResult> latestResults() {
        return Collections.unmodifiableMap(new TreeMap<>(latest));
    }

    /** @return events discarded because they arrived after their windows were emitted */
    public long lateEvents() {
        return lateEvents.sum();
    }

    /** @return number of emitted window results */
    public long emittedWindows() {
        return emittedWindows.sum();
    }

    /** @return number of keys with state */
    public int keyCount() {
        return states.size();
    }

    /** @return the window definition */
    public WindowSpec spec() {
        return spec;
    }

    /** Per-key window state; guarded by its own monitor. */
    private final class KeyState {
        final String key;
        final TreeMap<Long, WindowAggregate> panes = new TreeMap<>();
        long maxEventTime = Long.MIN_VALUE;
        long nextWindowStart = UNSET;

        KeyState(String key) {
            this.key = key;
        }

        /**
         * Emits all windows ending at or before the watermark.
         *
         * @param watermark event-time watermark
         * @param endOfStream emit every window that still holds data
         */
        List<WindowResult> fire(long watermark, boolean endOfStream) {
            List<WindowResult> out = null;
            long size = spec.sizeMillis();
            long slide = spec.slideMillis();
            while (!panes.isEmpty()) {
                long firstPane = panes.firstKey();
                // Skip windows that cannot contain data (gaps in the stream).
                long earliestUseful = spec.firstWindowStart(firstPane);
                if (earliestUseful > nextWindowStart) {
                    nextWindowStart = earliestUseful;
                }
                long end = nextWindowStart + size;
                if (!endOfStream && end > watermark) {
                    break;
                }
                NavigableMap<Long, WindowAggregate> in = panes.subMap(nextWindowStart, true, end, false);
                if (!in.isEmpty()) {
                    WindowAggregate agg = new WindowAggregate();
                    for (WindowAggregate p : in.values()) {
                        agg.merge(p);
                    }
                    if (out == null) {
                        out = new ArrayList<>(2);
                    }
                    out.add(new WindowResult(key, nextWindowStart, end, agg.count(), agg.sum(), agg.min(), agg.max()));
                }
                nextWindowStart += slide;
                panes.headMap(nextWindowStart, false).clear();
            }
            return out == null ? List.of() : out;
        }
    }
}
