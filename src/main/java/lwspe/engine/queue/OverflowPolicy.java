package lwspe.engine.queue;

/** What the engine does when the bounded queue is physically full. */
public enum OverflowPolicy {
    /** The submitting thread waits (signalled, not polled) until space is available. */
    BLOCK,
    /** The event is rejected and counted as dropped (tail drop). */
    DROP
}
