package lwspe.engine.backpressure;

/**
 * Cumulative backpressure statistics.
 *
 * @param state            state at snapshot time
 * @param transitions      number of state changes
 * @param millisInState    time spent in each state, indexed by {@link BackpressureState#ordinal()}
 * @param throttledEvents  submissions that were delayed by regulation
 * @param throttledNanos   total delay imposed on producers by regulation
 * @param shedEvents       events dropped by load shedding
 * @param throttleRate     current admission rate limit (events/s), 0 if none
 */
public record BackpressureStats(BackpressureState state, long transitions, long[] millisInState,
                                long throttledEvents, long throttledNanos, long shedEvents,
                                double throttleRate) {

    /**
     * @param s state
     * @return milliseconds spent in that state
     */
    public long millisIn(BackpressureState s) {
        return millisInState[s.ordinal()];
    }

    /**
     * @param base earlier snapshot
     * @return difference {@code this - base} (state and rate taken from {@code this})
     */
    public BackpressureStats minus(BackpressureStats base) {
        long[] ms = new long[millisInState.length];
        for (int i = 0; i < ms.length; i++) {
            ms[i] = millisInState[i] - base.millisInState[i];
        }
        return new BackpressureStats(state, transitions - base.transitions, ms,
                throttledEvents - base.throttledEvents, throttledNanos - base.throttledNanos,
                shedEvents - base.shedEvents, throttleRate);
    }
}
