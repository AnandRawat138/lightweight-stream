package lwspe.engine.metrics;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Fixed-memory, log-linear latency histogram (HdrHistogram-style, implemented here to keep
 * the engine dependency-free).
 *
 * <p>Values below 64&nbsp;ns are stored exactly. Larger values fall into buckets whose width
 * is at most 1/64 of their lower bound, so every reported percentile has a relative error
 * of at most ~1.6&nbsp;%. Values are clamped to {@value #MAX_VALUE_NANOS}&nbsp;ns (~73
 * minutes). Memory is constant ({@value #BUCKETS} counters, ~19&nbsp;KB) regardless of the
 * number of recorded samples, which satisfies the "no unbounded sample storage"
 * requirement.</p>
 *
 * <p>Thread-safe; designed for one writer per instance (see {@link LatencyTracker}, which
 * stripes histograms per worker) but tolerates concurrent writers.</p>
 */
public final class LatencyHistogram {

    private static final int SUB_BITS = 6;
    private static final int SUB_COUNT = 1 << SUB_BITS; // 64
    /** Largest representable value; larger values are clamped. */
    public static final long MAX_VALUE_NANOS = (1L << 42) - 1;
    private static final int MAX_SHIFT = (63 - Long.numberOfLeadingZeros(MAX_VALUE_NANOS)) - SUB_BITS;
    /** Number of buckets. */
    public static final int BUCKETS = SUB_COUNT + (MAX_SHIFT + 1) * SUB_COUNT;

    private final AtomicLongArray counts = new AtomicLongArray(BUCKETS);
    private final AtomicLong totalCount = new AtomicLong();
    private final AtomicLong totalSum = new AtomicLong();
    private final AtomicLong min = new AtomicLong(Long.MAX_VALUE);
    private final AtomicLong max = new AtomicLong(Long.MIN_VALUE);

    /**
     * Maps a value to its bucket index.
     *
     * @param value non-negative value in ns
     * @return bucket index
     */
    static int indexOf(long value) {
        if (value < SUB_COUNT) {
            return (int) Math.max(0, value);
        }
        long v = Math.min(value, MAX_VALUE_NANOS);
        int msb = 63 - Long.numberOfLeadingZeros(v);
        int shift = msb - SUB_BITS;
        int mantissa = (int) (v >>> shift); // in [64, 128)
        return SUB_COUNT + shift * SUB_COUNT + (mantissa - SUB_COUNT);
    }

    /**
     * @param index bucket index
     * @return lowest value mapped to the bucket
     */
    static long lowerBound(int index) {
        if (index < SUB_COUNT) {
            return index;
        }
        int shift = (index - SUB_COUNT) / SUB_COUNT;
        long mantissa = SUB_COUNT + (index - SUB_COUNT) % SUB_COUNT;
        return mantissa << shift;
    }

    /**
     * @param index bucket index
     * @return representative (mid-point) value of the bucket
     */
    static long representative(int index) {
        if (index < SUB_COUNT) {
            return index;
        }
        int shift = (index - SUB_COUNT) / SUB_COUNT;
        long lo = lowerBound(index);
        long width = 1L << shift;
        return lo + (width - 1) / 2;
    }

    /**
     * Records one value. Negative values (which can only arise from clock misuse) are
     * recorded as 0.
     *
     * @param valueNanos latency in ns
     */
    public void record(long valueNanos) {
        long v = valueNanos < 0 ? 0 : valueNanos;
        counts.incrementAndGet(indexOf(v));
        totalCount.incrementAndGet();
        totalSum.addAndGet(v);
        long m;
        while (v < (m = min.get()) && !min.compareAndSet(m, v)) {
            // retry
        }
        while (v > (m = max.get()) && !max.compareAndSet(m, v)) {
            // retry
        }
    }

    /** Clears all recorded values. Concurrent records during a reset may be partially lost. */
    public void reset() {
        for (int i = 0; i < BUCKETS; i++) {
            counts.set(i, 0);
        }
        totalCount.set(0);
        totalSum.set(0);
        min.set(Long.MAX_VALUE);
        max.set(Long.MIN_VALUE);
    }

    /** @return number of recorded values */
    public long count() {
        return totalCount.get();
    }

    /**
     * Adds this histogram's buckets into an accumulator.
     *
     * @param acc accumulator
     */
    void addTo(Accumulator acc) {
        for (int i = 0; i < BUCKETS; i++) {
            long c = counts.get(i);
            if (c != 0) {
                acc.counts[i] += c;
            }
        }
        acc.sum += totalSum.get();
        acc.min = Math.min(acc.min, min.get());
        acc.max = Math.max(acc.max, max.get());
    }

    /** @return statistics of this histogram alone */
    public LatencyStats stats() {
        Accumulator acc = new Accumulator();
        addTo(acc);
        return acc.toStats();
    }

    /** Mutable merge buffer used to combine striped histograms. */
    static final class Accumulator {
        final long[] counts = new long[BUCKETS];
        long sum;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;

        LatencyStats toStats() {
            long n = 0;
            for (long c : counts) {
                n += c;
            }
            if (n == 0) {
                return LatencyStats.EMPTY;
            }
            return new LatencyStats(n, min, max, (double) sum / n,
                    percentile(n, 50.0), percentile(n, 90.0), percentile(n, 95.0),
                    percentile(n, 99.0), percentile(n, 99.9));
        }

        private long percentile(long n, double p) {
            long rank = Math.max(1, (long) Math.ceil(p / 100.0 * n));
            long cum = 0;
            for (int i = 0; i < BUCKETS; i++) {
                cum += counts[i];
                if (cum >= rank) {
                    long v = representative(i);
                    return Math.max(min, Math.min(max, v));
                }
            }
            return max;
        }
    }
}
