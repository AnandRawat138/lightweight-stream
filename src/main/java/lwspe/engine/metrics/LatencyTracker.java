package lwspe.engine.metrics;

/**
 * A latency metric striped over several {@link LatencyHistogram}s so that concurrent
 * workers never contend on the same counters (each worker writes its own stripe; the
 * stripes are merged only when a snapshot is taken).
 */
public final class LatencyTracker {

    private final String name;
    private final LatencyHistogram[] stripes;

    /**
     * @param name    metric name
     * @param stripes number of stripes (typically the maximum worker count + 1)
     */
    public LatencyTracker(String name, int stripes) {
        if (stripes < 1) {
            throw new IllegalArgumentException("stripes must be >= 1");
        }
        this.name = name;
        this.stripes = new LatencyHistogram[stripes];
        for (int i = 0; i < stripes; i++) {
            this.stripes[i] = new LatencyHistogram();
        }
    }

    /** @return metric name */
    public String name() {
        return name;
    }

    /**
     * Records a latency on a given stripe.
     *
     * @param stripe     stripe index (e.g. worker index); reduced modulo the stripe count
     * @param valueNanos latency in ns
     */
    public void record(int stripe, long valueNanos) {
        stripes[Math.floorMod(stripe, stripes.length)].record(valueNanos);
    }

    /**
     * Records a latency from an arbitrary thread (stripe chosen by thread id).
     *
     * @param valueNanos latency in ns
     */
    public void record(long valueNanos) {
        record((int) Thread.currentThread().getId(), valueNanos);
    }

    /** @return merged statistics over all stripes */
    public LatencyStats snapshot() {
        LatencyHistogram.Accumulator acc = new LatencyHistogram.Accumulator();
        for (LatencyHistogram h : stripes) {
            h.addTo(acc);
        }
        return acc.toStats();
    }

    /** Clears all stripes. */
    public void reset() {
        for (LatencyHistogram h : stripes) {
            h.reset();
        }
    }
}
