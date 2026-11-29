package lwspe.engine.operators;

/**
 * Mutable accumulator of count, sum, minimum and maximum (average derived). Not
 * thread-safe; callers synchronise on the owning per-key state.
 */
public final class WindowAggregate {

    private long count;
    private double sum;
    private double min = Double.POSITIVE_INFINITY;
    private double max = Double.NEGATIVE_INFINITY;

    /**
     * @param value value to add
     */
    public void add(double value) {
        count++;
        sum += value;
        if (value < min) {
            min = value;
        }
        if (value > max) {
            max = value;
        }
    }

    /**
     * @param other accumulator to merge into this one
     */
    public void merge(WindowAggregate other) {
        count += other.count;
        sum += other.sum;
        min = Math.min(min, other.min);
        max = Math.max(max, other.max);
    }

    /** @return number of values */
    public long count() {
        return count;
    }

    /** @return sum of values */
    public double sum() {
        return sum;
    }

    /** @return minimum (+inf if empty) */
    public double min() {
        return min;
    }

    /** @return maximum (-inf if empty) */
    public double max() {
        return max;
    }

    /** @return average, or NaN if empty */
    public double average() {
        return count == 0 ? Double.NaN : sum / count;
    }
}
