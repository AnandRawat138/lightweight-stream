package lwspe.engine.backpressure;

import java.util.concurrent.TimeUnit;

import lwspe.engine.Event;
import lwspe.engine.SystemSignals;
import lwspe.engine.queue.EventQueue;

/**
 * Conventional static-watermark backpressure (baseline).
 *
 * <p>When the queue reaches the high watermark, a gate closes and <em>all</em> producers
 * wait (on the queue's space condition, not by sleeping) until the queue has drained below
 * the low watermark. It uses a single signal (occupancy), ignores rates and priorities and
 * has no notion of graded states: it reports {@code NORMAL} while open and
 * {@code THROTTLED} while closed.</p>
 */
public final class FixedBackpressureController extends AbstractBackpressureController {

    private static final long WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(10);

    private final EventQueue queue;
    private final int highLimit;
    private final int lowLimit;
    private volatile boolean gateClosed;

    /**
     * @param queue         the regulated queue
     * @param lowWatermark  re-open fraction
     * @param highWatermark close fraction
     */
    public FixedBackpressureController(EventQueue queue, double lowWatermark, double highWatermark) {
        this.queue = queue;
        this.highLimit = Math.max(1, (int) (queue.capacity() * highWatermark));
        this.lowLimit = Math.max(1, (int) (queue.capacity() * lowWatermark));
    }

    @Override
    public BackpressureMode mode() {
        return BackpressureMode.FIXED;
    }

    @Override
    public Admission beforeOffer(Event<?> event) throws InterruptedException {
        if (!gateClosed) {
            if (queue.size() < highLimit) {
                return Admission.ADMIT;
            }
            gateClosed = true;
        }
        long start = System.nanoTime();
        while (!released && !queue.awaitSizeBelow(lowLimit, WAIT_SLICE_NANOS)) {
            // re-check release flag every slice
        }
        gateClosed = false;
        throttledEvents.increment();
        throttledNanos.add(System.nanoTime() - start);
        return Admission.ADMIT;
    }

    @Override
    protected BackpressureState evaluate(SystemSignals s) {
        return gateClosed ? BackpressureState.THROTTLED : BackpressureState.NORMAL;
    }
}
