package lwspe.engine.anomaly;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Enhanced method: rolling-window statistical detection.
 *
 * <p>For every key (e.g. device × sensor) the detector keeps the last {@code window}
 * values in a ring buffer with running sum and sum of squares. A new value {@code x} is
 * scored against the statistics of the <em>preceding</em> values:
 * {@code z = |x − mean| / max(std, stdFloor)}. {@code z > warnZ} → WARNING,
 * {@code z > criticalZ} → CRITICAL. No decision is made until {@code minSamples} values
 * have been seen for a key (warm-up).</p>
 *
 * <p>If {@code excludeAnomalies} is set, flagged values are not added to the baseline, so a
 * spike does not inflate the standard deviation; a persistent level shift is then reported
 * until the window fills with normal values. The default (false) is the textbook rolling
 * z-score, which adapts to level shifts within one window.</p>
 *
 * <p>Thread-safety: per-key state in a {@link ConcurrentHashMap}; each update synchronises on
 * its key's state only. Running sums are recomputed exactly once per window to bound
 * floating-point drift.</p>
 *
 * @param <T> reading type
 */
public final class ZScoreAnomalyDetector<T> implements AnomalyDetector<T> {

    private final String name;
    private final Function<? super T, String> keyFunction;
    private final ToDoubleFunction<? super T> valueFunction;
    private final ToDoubleFunction<? super T> stdFloor;
    private final int window;
    private final int minSamples;
    private final double warnZ;
    private final double criticalZ;
    private final boolean excludeAnomalies;
    private final ConcurrentHashMap<String, RollingStats> states = new ConcurrentHashMap<>();

    /**
     * @param name             detector name
     * @param keyFunction      grouping key of independent series
     * @param valueFunction    measured value
     * @param stdFloor         minimum standard deviation for a reading (guards near-constant signals)
     * @param window           rolling window length (values)
     * @param minSamples       values required before scoring ({@code 2 <= minSamples <= window})
     * @param warnZ            WARNING z-score threshold
     * @param criticalZ        CRITICAL z-score threshold ({@code >= warnZ})
     * @param excludeAnomalies whether flagged values are kept out of the baseline
     */
    public ZScoreAnomalyDetector(String name, Function<? super T, String> keyFunction,
                                 ToDoubleFunction<? super T> valueFunction,
                                 ToDoubleFunction<? super T> stdFloor, int window, int minSamples,
                                 double warnZ, double criticalZ, boolean excludeAnomalies) {
        if (window < 2 || minSamples < 2 || minSamples > window) {
            throw new IllegalArgumentException("require 2 <= minSamples <= window");
        }
        if (warnZ <= 0 || criticalZ < warnZ) {
            throw new IllegalArgumentException("require 0 < warnZ <= criticalZ");
        }
        this.name = Objects.requireNonNull(name, "name");
        this.keyFunction = Objects.requireNonNull(keyFunction, "keyFunction");
        this.valueFunction = Objects.requireNonNull(valueFunction, "valueFunction");
        this.stdFloor = Objects.requireNonNull(stdFloor, "stdFloor");
        this.window = window;
        this.minSamples = minSamples;
        this.warnZ = warnZ;
        this.criticalZ = criticalZ;
        this.excludeAnomalies = excludeAnomalies;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Detection detect(T reading) {
        double x = valueFunction.applyAsDouble(reading);
        if (Double.isNaN(x) || Double.isInfinite(x)) {
            return Detection.normal(0, name);
        }
        RollingStats rs = states.computeIfAbsent(keyFunction.apply(reading), k -> new RollingStats(window));
        double floor = stdFloor.applyAsDouble(reading);
        synchronized (rs) {
            Detection d;
            if (rs.size < minSamples) {
                d = Detection.normal(0, name);
            } else {
                double mean = rs.mean();
                double std = Math.max(rs.std(), floor);
                double z = std > 0 ? Math.abs(x - mean) / std : 0;
                if (z > criticalZ) {
                    d = new Detection(Severity.CRITICAL, z, name,
                            String.format(Locale.ROOT, "z=%.2f (value %.3f, mean %.3f, std %.3f)", z, x, mean, std));
                } else if (z > warnZ) {
                    d = new Detection(Severity.WARNING, z, name,
                            String.format(Locale.ROOT, "z=%.2f (value %.3f, mean %.3f, std %.3f)", z, x, mean, std));
                } else {
                    d = Detection.normal(z, name);
                }
            }
            if (!excludeAnomalies || !d.isAnomaly()) {
                rs.add(x);
            }
            return d;
        }
    }

    /** @return number of tracked series */
    public int seriesCount() {
        return states.size();
    }

    /** Ring buffer with running moments; guarded by its own monitor. */
    static final class RollingStats {
        private final double[] values;
        private int next;
        int size;
        private double sum;
        private double sumSq;
        private int sinceRecompute;

        RollingStats(int window) {
            this.values = new double[window];
        }

        void add(double x) {
            if (size == values.length) {
                double old = values[next];
                sum -= old;
                sumSq -= old * old;
            } else {
                size++;
            }
            values[next] = x;
            sum += x;
            sumSq += x * x;
            next = (next + 1) % values.length;
            if (++sinceRecompute >= values.length) {
                recompute();
            }
        }

        private void recompute() {
            double s = 0;
            double sq = 0;
            for (int i = 0; i < size; i++) {
                s += values[i];
                sq += values[i] * values[i];
            }
            sum = s;
            sumSq = sq;
            sinceRecompute = 0;
        }

        double mean() {
            return sum / size;
        }

        double std() {
            if (size < 2) {
                return 0;
            }
            double m = sum / size;
            double var = (sumSq - size * m * m) / (size - 1);
            return var > 0 ? Math.sqrt(var) : 0;
        }
    }
}
