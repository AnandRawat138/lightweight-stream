package lwspe.engine.operators;

/**
 * Aggregate of one key over one window.
 *
 * @param key         grouping key
 * @param windowStart inclusive start (event time, ms)
 * @param windowEnd   exclusive end (event time, ms)
 * @param count       number of values
 * @param sum         sum
 * @param min         minimum
 * @param max         maximum
 */
public record WindowResult(String key, long windowStart, long windowEnd, long count,
                           double sum, double min, double max) {

    /** @return average value */
    public double average() {
        return count == 0 ? Double.NaN : sum / count;
    }
}
