package lwspe.engine;

/** Reaction of the engine to an exception raised by an operator. */
public enum ErrorPolicy {
    /** Count and log the failure, keep the event in the bounded dead-letter buffer, continue. */
    LOG_AND_CONTINUE,
    /** Count and log the failure, then stop accepting events and shut the engine down. */
    FAIL_FAST
}
