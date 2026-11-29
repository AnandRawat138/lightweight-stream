package lwspe.engine.backpressure;

import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.engine.SystemSignals;

/**
 * Common state bookkeeping: current state, transitions, time in each state and counters.
 * State changes happen only on the control thread; producers read the volatile state.
 */
abstract class AbstractBackpressureController implements BackpressureController {

    private static final Logger LOG = Logger.getLogger(BackpressureController.class.getName());

    protected volatile BackpressureState state = BackpressureState.NORMAL;
    protected volatile boolean released;

    private final long[] nanosInState = new long[BackpressureState.values().length];
    private long lastUpdateNanos = -1;
    private long transitions;

    protected final LongAdder throttledEvents = new LongAdder();
    protected final LongAdder throttledNanos = new LongAdder();
    protected final LongAdder shedEvents = new LongAdder();

    @Override
    public final synchronized void update(SystemSignals s) {
        if (lastUpdateNanos >= 0) {
            nanosInState[state.ordinal()] += s.nowNanos() - lastUpdateNanos;
        }
        lastUpdateNanos = s.nowNanos();
        BackpressureState next = evaluate(s);
        if (next != state) {
            transitions++;
            if (LOG.isLoggable(Level.FINE)) {
                LOG.fine(String.format("Backpressure %s -> %s (queue %.1f%%, arrival %.0f/s, processing %.0f/s, util %.2f)",
                        state, next, 100 * s.queueUtilization(), s.arrivalRate(), s.processingRate(),
                        s.workerUtilization()));
            }
            state = next;
        }
    }

    /**
     * Computes the next state (control thread only).
     *
     * @param s measurements
     * @return next state
     */
    protected abstract BackpressureState evaluate(SystemSignals s);

    @Override
    public final BackpressureState state() {
        return state;
    }

    @Override
    public double throttleRate() {
        return 0;
    }

    @Override
    public void release() {
        released = true;
    }

    @Override
    public final synchronized BackpressureStats stats() {
        long[] ms = new long[nanosInState.length];
        for (int i = 0; i < ms.length; i++) {
            ms[i] = nanosInState[i] / 1_000_000L;
        }
        return new BackpressureStats(state, transitions, ms, throttledEvents.sum(),
                throttledNanos.sum(), shedEvents.sum(), throttleRate());
    }
}
