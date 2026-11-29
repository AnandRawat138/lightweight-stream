package lwspe.workload;

/**
 * Deterministic CPU work used to emulate heavier operators (e.g. message decoding or feature
 * extraction) in benchmarks. The cost is controlled by an iteration count; the result is
 * folded into a field so the JIT cannot eliminate the loop.
 */
public final class SyntheticWork {

    @SuppressWarnings("unused")
    private static volatile long blackhole;

    private SyntheticWork() {
    }

    /**
     * Performs {@code iterations} rounds of xorshift mixing seeded by {@code seed}.
     *
     * @param iterations work amount ({@code <= 0} does nothing)
     * @param seed       input-dependent seed
     * @return the mixed value (callers may ignore it)
     */
    public static long burn(int iterations, long seed) {
        if (iterations <= 0) {
            return seed;
        }
        long x = seed | 1L;
        for (int i = 0; i < iterations; i++) {
            x ^= x << 13;
            x ^= x >>> 7;
            x ^= x << 17;
        }
        if (x == 42) {
            blackhole = x; // practically never taken, but prevents dead-code elimination
        }
        return x;
    }
}
