package lwspe.engine;

import java.util.Objects;

/**
 * The unit of data flowing through the engine.
 *
 * <p>The identifying and data fields ({@code sequence}, {@code key}, {@code payload},
 * {@code priority}, {@code eventTimeMillis}) are immutable. Transformations create new
 * events via {@link #withPayload(Object)} / {@link #withPriority(EventPriority)}, which carry
 * over the latency timestamps of the original event.</p>
 *
 * <p>Latency instrumentation uses four monotonic {@link System#nanoTime()} timestamps:</p>
 * <ul>
 *   <li>{@code createdNanos} – when the event was created by its source. For rate-controlled
 *       load generators this is the <em>scheduled</em> emission time, which corrects for
 *       coordinated omission (a blocked source does not hide queueing delay).</li>
 *   <li>{@code ingestNanos} – when the event was admitted into the engine queue (after any
 *       backpressure delay).</li>
 *   <li>{@code dequeueNanos} – when a worker started processing it.</li>
 *   <li>{@code completeNanos} – when the whole operator chain finished processing it.</li>
 * </ul>
 * <p>The timestamps are written only by the engine (single writer per phase; publication
 * between threads is guaranteed by the concurrent queue's happens-before semantics).
 * Event-time ({@code eventTimeMillis}) is the application timestamp used by windows and is
 * unrelated to the nanosecond latency clock.</p>
 *
 * @param <T> payload type
 */
public final class Event<T> {

    private final long sequence;
    private final String key;
    private final T payload;
    private final EventPriority priority;
    private final long eventTimeMillis;

    private long createdNanos;
    private long ingestNanos;
    private long dequeueNanos;
    private long completeNanos;

    private Event(long sequence, String key, T payload, EventPriority priority,
                  long eventTimeMillis, long createdNanos) {
        this.sequence = sequence;
        this.key = key;
        this.payload = payload;
        this.priority = Objects.requireNonNull(priority, "priority");
        this.eventTimeMillis = eventTimeMillis;
        this.createdNanos = createdNanos;
    }

    /**
     * Creates an event whose creation timestamp is "now".
     *
     * @param sequence        source-assigned sequence number
     * @param key             partitioning/grouping key (may be {@code null})
     * @param payload         the payload (may be {@code null} only for malformed-input tests)
     * @param priority        scheduling priority
     * @param eventTimeMillis application event time in epoch milliseconds
     * @param <T>             payload type
     * @return a new event
     */
    public static <T> Event<T> of(long sequence, String key, T payload, EventPriority priority,
                                  long eventTimeMillis) {
        return new Event<>(sequence, key, payload, priority, eventTimeMillis, System.nanoTime());
    }

    /**
     * Creates an event with an explicit creation timestamp (e.g. the scheduled emission time
     * of an open-loop load generator).
     *
     * @param sequence        source-assigned sequence number
     * @param key             partitioning/grouping key
     * @param payload         the payload
     * @param priority        scheduling priority
     * @param eventTimeMillis application event time in epoch milliseconds
     * @param createdNanos    creation time on the {@link System#nanoTime()} clock
     * @param <T>             payload type
     * @return a new event
     */
    public static <T> Event<T> of(long sequence, String key, T payload, EventPriority priority,
                                  long eventTimeMillis, long createdNanos) {
        return new Event<>(sequence, key, payload, priority, eventTimeMillis, createdNanos);
    }

    /**
     * Derives a new event with a different payload, keeping all metadata and timestamps.
     *
     * @param newPayload the new payload
     * @param <R>        new payload type
     * @return derived event
     */
    public <R> Event<R> withPayload(R newPayload) {
        Event<R> e = new Event<>(sequence, key, newPayload, priority, eventTimeMillis, createdNanos);
        e.copyTimestampsFrom(this);
        return e;
    }

    /**
     * Derives a new event with a different priority, keeping payload and timestamps.
     *
     * @param newPriority the new priority
     * @return derived event (or {@code this} if the priority is unchanged)
     */
    public Event<T> withPriority(EventPriority newPriority) {
        if (newPriority == priority) {
            return this;
        }
        Event<T> e = new Event<>(sequence, key, payload, newPriority, eventTimeMillis, createdNanos);
        e.copyTimestampsFrom(this);
        return e;
    }

    private void copyTimestampsFrom(Event<?> other) {
        this.ingestNanos = other.ingestNanos;
        this.dequeueNanos = other.dequeueNanos;
        this.completeNanos = other.completeNanos;
    }

    /** @return the source-assigned sequence number */
    public long sequence() {
        return sequence;
    }

    /** @return the grouping key (may be {@code null}) */
    public String key() {
        return key;
    }

    /** @return the payload */
    public T payload() {
        return payload;
    }

    /** @return the scheduling priority */
    public EventPriority priority() {
        return priority;
    }

    /** @return application event time (epoch milliseconds) */
    public long eventTimeMillis() {
        return eventTimeMillis;
    }

    /** @return creation timestamp ({@link System#nanoTime()} clock) */
    public long createdNanos() {
        return createdNanos;
    }

    /** @return queue admission timestamp, or 0 if not yet ingested */
    public long ingestNanos() {
        return ingestNanos;
    }

    /** @return processing start timestamp, or 0 if not yet dequeued */
    public long dequeueNanos() {
        return dequeueNanos;
    }

    /** @return processing completion timestamp, or 0 if not yet completed */
    public long completeNanos() {
        return completeNanos;
    }

    /**
     * Engine-internal: records queue admission time.
     *
     * @param nanos {@link System#nanoTime()} value
     */
    public void markIngested(long nanos) {
        this.ingestNanos = nanos;
    }

    /**
     * Engine-internal: records processing start time.
     *
     * @param nanos {@link System#nanoTime()} value
     */
    public void markDequeued(long nanos) {
        this.dequeueNanos = nanos;
    }

    /**
     * Engine-internal: records processing completion time.
     *
     * @param nanos {@link System#nanoTime()} value
     */
    public void markCompleted(long nanos) {
        this.completeNanos = nanos;
    }

    /** @return time from creation to queue admission (includes backpressure delay), in ns */
    public long ingestionLatencyNanos() {
        return ingestNanos - createdNanos;
    }

    /** @return time spent waiting in the queue, in ns */
    public long queueingLatencyNanos() {
        return dequeueNanos - ingestNanos;
    }

    /** @return time spent in the operator chain, in ns */
    public long processingLatencyNanos() {
        return completeNanos - dequeueNanos;
    }

    /** @return time from creation to completion, in ns */
    public long endToEndLatencyNanos() {
        return completeNanos - createdNanos;
    }

    /** @return time from queue admission to completion (in-engine latency), in ns */
    public long inEngineLatencyNanos() {
        return completeNanos - ingestNanos;
    }

    @Override
    public String toString() {
        return "Event{seq=" + sequence + ", key=" + key + ", priority=" + priority
                + ", eventTime=" + eventTimeMillis + ", payload=" + payload + '}';
    }
}
