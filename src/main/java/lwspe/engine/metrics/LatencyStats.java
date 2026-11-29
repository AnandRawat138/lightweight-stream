package lwspe.engine.metrics;

/**
 * Summary of a latency distribution, all values in nanoseconds. Percentiles carry the
 * histogram's bounded relative error (at most ~1.6&nbsp;%); min, max and mean are exact.
 *
 * @param count number of samples
 * @param min   minimum
 * @param max   maximum
 * @param mean  arithmetic mean
 * @param p50   median
 * @param p90   90th percentile
 * @param p95   95th percentile
 * @param p99   99th percentile
 * @param p999  99.9th percentile
 */
public record LatencyStats(long count, long min, long max, double mean,
                           long p50, long p90, long p95, long p99, long p999) {

    /** Statistics of an empty distribution (all zero). */
    public static final LatencyStats EMPTY = new LatencyStats(0, 0, 0, 0, 0, 0, 0, 0, 0);

    /**
     * @param nanos nanoseconds
     * @return microseconds
     */
    public static double micros(double nanos) {
        return nanos / 1_000.0;
    }

    /** @return mean in microseconds */
    public double meanMicros() {
        return micros(mean);
    }

    /** @return p50 in microseconds */
    public double p50Micros() {
        return micros(p50);
    }

    /** @return p95 in microseconds */
    public double p95Micros() {
        return micros(p95);
    }

    /** @return p99 in microseconds */
    public double p99Micros() {
        return micros(p99);
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT,
                "n=%d mean=%.1fus p50=%.1fus p90=%.1fus p95=%.1fus p99=%.1fus p99.9=%.1fus min=%.1fus max=%.1fus",
                count, micros(mean), micros(p50), micros(p90), micros(p95), micros(p99), micros(p999),
                micros(min), micros(max));
    }
}
