package lwspe.engine.operators;

/**
 * Event-time window definition. Windows are aligned to the epoch:
 * window {@code k} covers {@code [k·slide, k·slide + size)}.
 *
 * <p>Tumbling windows have {@code slide == size}; sliding windows have {@code slide < size}
 * (each event then belongs to {@code ceil(size/slide)} windows). Internally events are
 * aggregated into non-overlapping <em>panes</em> of length {@code gcd(size, slide)}, so an
 * event updates exactly one pane regardless of the overlap factor.</p>
 *
 * @param sizeMillis  window length in ms
 * @param slideMillis distance between window starts in ms
 */
public record WindowSpec(long sizeMillis, long slideMillis) {

    /**
     * Validates the definition.
     *
     * @param sizeMillis  window length
     * @param slideMillis slide
     */
    public WindowSpec {
        if (sizeMillis <= 0 || slideMillis <= 0) {
            throw new IllegalArgumentException("window size and slide must be > 0");
        }
        if (slideMillis > sizeMillis) {
            throw new IllegalArgumentException("slide (" + slideMillis + ") must be <= size (" + sizeMillis
                    + "); hopping windows with gaps are not supported");
        }
    }

    /**
     * @param sizeMillis window length
     * @return a tumbling window
     */
    public static WindowSpec tumbling(long sizeMillis) {
        return new WindowSpec(sizeMillis, sizeMillis);
    }

    /**
     * @param sizeMillis  window length
     * @param slideMillis slide
     * @return a sliding window
     */
    public static WindowSpec sliding(long sizeMillis, long slideMillis) {
        return new WindowSpec(sizeMillis, slideMillis);
    }

    /** @return whether slide equals size */
    public boolean isTumbling() {
        return slideMillis == sizeMillis;
    }

    /** @return pane length {@code gcd(size, slide)} */
    public long paneMillis() {
        long a = sizeMillis;
        long b = slideMillis;
        while (b != 0) {
            long t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    /**
     * @param t event time
     * @return start of the earliest window containing {@code t}
     */
    public long firstWindowStart(long t) {
        return (Math.floorDiv(t - sizeMillis, slideMillis) + 1) * slideMillis;
    }
}
