package lwspe.engine.backpressure;

import lwspe.engine.Event;
import lwspe.engine.SystemSignals;

/**
 * Regulates ingestion. Producers call {@link #beforeOffer(Event)} on every submission (hot
 * path); the control loop calls {@link #update(SystemSignals)} periodically (cold path).
 */
public interface BackpressureController {

    /** Decision returned to the submitting thread. */
    enum Admission {
        /** Enqueue the event now. */
        ADMIT,
        /** Discard the event (load shedding). */
        DROP
    }

    /** @return the strategy implemented */
    BackpressureMode mode();

    /**
     * Applies admission regulation; may delay the calling producer.
     *
     * @param event event about to be enqueued
     * @return whether to enqueue or drop it
     * @throws InterruptedException if interrupted while delayed
     */
    Admission beforeOffer(Event<?> event) throws InterruptedException;

    /**
     * Re-evaluates the controller state from fresh measurements.
     *
     * @param signals current measurements
     */
    void update(SystemSignals signals);

    /** @return the current state */
    BackpressureState state();

    /** @return the current admission rate limit (events/s) or 0 when not throttling */
    double throttleRate();

    /** @return cumulative statistics */
    BackpressureStats stats();

    /** Releases any producer waiting inside {@link #beforeOffer(Event)} (used at shutdown). */
    void release();
}
