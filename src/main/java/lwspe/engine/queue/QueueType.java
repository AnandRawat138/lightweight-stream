package lwspe.engine.queue;

/** Scheduling discipline of the engine's ingress queue. */
public enum QueueType {
    /** Single first-in-first-out level; priorities are ignored for scheduling. */
    FIFO,
    /** One level per {@link lwspe.engine.EventPriority}, strict priority with aging. */
    PRIORITY
}
