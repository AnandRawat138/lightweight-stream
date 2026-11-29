package lwspe.engine.metrics;

/**
 * Exponentially time-weighted ratio estimator for irregularly sampled counters.
 *
 * <p>A naive EWMA over per-interval rates {@code Δcount/Δt} is biased when sampling
 * intervals vary: OS timer granularity (≈15.6&nbsp;ms on Windows) makes a 10&nbsp;ms periodic task
 * fire late and then catch up with near-zero {@code Δt}, producing huge spurious rates. This
 * estimator instead smooths numerator and denominator separately,
 * {@code rate = Σ w·Δcount / Σ w·Δt} with weights decaying as {@code exp(−age/τ)}, which is
 * insensitive to how the observation period is split into intervals.</p>
 *
 * <p>Not thread-safe; owned by the control thread.</p>
 */
public final class RateEstimator {

    private final double tauSeconds;
    private double numerator;
    private double denominator;

    /**
     * @param tauSeconds smoothing time constant (&gt; 0)
     */
    public RateEstimator(double tauSeconds) {
        if (!(tauSeconds > 0)) {
            throw new IllegalArgumentException("tau must be > 0");
        }
        this.tauSeconds = tauSeconds;
    }

    /**
     * Adds one observation.
     *
     * @param delta       increase of the numerator quantity during the interval
     * @param denominator increase of the denominator quantity (e.g. elapsed seconds)
     * @param dtSeconds   elapsed time of the interval (drives the decay)
     */
    public void add(double delta, double denominator, double dtSeconds) {
        double decay = Math.exp(-Math.max(0, dtSeconds) / tauSeconds);
        this.numerator = this.numerator * decay + delta;
        this.denominator = this.denominator * decay + denominator;
    }

    /** @return current estimate (0 before any observation) */
    public double value() {
        return denominator > 0 ? numerator / denominator : 0.0;
    }
}
