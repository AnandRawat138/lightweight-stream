package lwspe.engine.backpressure;

import lwspe.engine.Event;
import lwspe.engine.SystemSignals;

/**
 * Backpressure disabled: every event is admitted immediately; what happens when the queue is
 * physically full is decided solely by the queue's overflow policy (block or tail-drop).
 */
public final class NoBackpressureController extends AbstractBackpressureController {

    @Override
    public BackpressureMode mode() {
        return BackpressureMode.DISABLED;
    }

    @Override
    public Admission beforeOffer(Event<?> event) {
        return Admission.ADMIT;
    }

    @Override
    protected BackpressureState evaluate(SystemSignals s) {
        return BackpressureState.NORMAL;
    }
}
