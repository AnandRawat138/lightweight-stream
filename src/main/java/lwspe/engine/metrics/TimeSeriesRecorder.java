package lwspe.engine.metrics;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded store of {@link TimeSeriesSample}s. Once {@code maxSamples} is reached, further
 * samples are counted but not retained, so memory use is bounded.
 */
public final class TimeSeriesRecorder {

    private final int maxSamples;
    private final List<TimeSeriesSample> samples = new ArrayList<>();
    private long discarded;

    /**
     * @param maxSamples retention bound
     */
    public TimeSeriesRecorder(int maxSamples) {
        this.maxSamples = maxSamples;
    }

    /**
     * @param sample sample to append
     */
    public synchronized void add(TimeSeriesSample sample) {
        if (samples.size() < maxSamples) {
            samples.add(sample);
        } else {
            discarded++;
        }
    }

    /** @return a copy of the retained samples */
    public synchronized List<TimeSeriesSample> samples() {
        return new ArrayList<>(samples);
    }

    /** @return number of samples dropped because the bound was reached */
    public synchronized long discarded() {
        return discarded;
    }

    /** Removes all samples. */
    public synchronized void clear() {
        samples.clear();
        discarded = 0;
    }
}
