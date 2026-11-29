package lwspe.engine.anomaly;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Baseline: static threshold detection. Stateless and therefore trivially thread-safe.
 *
 * <p>A reading outside {@code [warnLow, warnHigh]} is a WARNING, outside
 * {@code [criticalLow, criticalHigh]} a CRITICAL anomaly. Thresholds are looked up per
 * reading, e.g. per sensor type. The score is the normalised exceedance: 0 inside the
 * warning band, 1 at the critical limit.</p>
 *
 * @param <T> reading type
 */
public final class ThresholdAnomalyDetector<T> implements AnomalyDetector<T> {

    /**
     * Threshold band. Use infinities for one-sided bands.
     *
     * @param criticalLow  lower critical limit
     * @param warnLow      lower warning limit
     * @param warnHigh     upper warning limit
     * @param criticalHigh upper critical limit
     */
    public record Thresholds(double criticalLow, double warnLow, double warnHigh, double criticalHigh) {
        /**
         * Validates ordering.
         *
         * @param criticalLow  lower critical limit
         * @param warnLow      lower warning limit
         * @param warnHigh     upper warning limit
         * @param criticalHigh upper critical limit
         */
        public Thresholds {
            if (!(criticalLow <= warnLow && warnLow <= warnHigh && warnHigh <= criticalHigh)) {
                throw new IllegalArgumentException("thresholds must satisfy criticalLow <= warnLow <= warnHigh <= criticalHigh");
            }
        }

        /**
         * @param warnHigh     upper warning limit
         * @param criticalHigh upper critical limit
         * @return an upper-only band
         */
        public static Thresholds upper(double warnHigh, double criticalHigh) {
            return new Thresholds(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, warnHigh, criticalHigh);
        }
    }

    private final String name;
    private final ToDoubleFunction<? super T> valueFunction;
    private final Function<? super T, Thresholds> thresholdLookup;

    /**
     * @param name            detector name
     * @param valueFunction   extracts the measured value
     * @param thresholdLookup thresholds applicable to a reading ({@code null} = never anomalous)
     */
    public ThresholdAnomalyDetector(String name, ToDoubleFunction<? super T> valueFunction,
                                    Function<? super T, Thresholds> thresholdLookup) {
        this.name = Objects.requireNonNull(name, "name");
        this.valueFunction = Objects.requireNonNull(valueFunction, "valueFunction");
        this.thresholdLookup = Objects.requireNonNull(thresholdLookup, "thresholdLookup");
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Detection detect(T reading) {
        Thresholds th = thresholdLookup.apply(reading);
        double v = valueFunction.applyAsDouble(reading);
        if (th == null || Double.isNaN(v)) {
            return Detection.normal(0, name);
        }
        double score = 0;
        if (v > th.warnHigh()) {
            double span = th.criticalHigh() - th.warnHigh();
            score = span > 0 && Double.isFinite(span) ? (v - th.warnHigh()) / span : 1.0;
        } else if (v < th.warnLow()) {
            double span = th.warnLow() - th.criticalLow();
            score = span > 0 && Double.isFinite(span) ? (th.warnLow() - v) / span : 1.0;
        }
        if (v > th.criticalHigh() || v < th.criticalLow()) {
            return new Detection(Severity.CRITICAL, score, name,
                    String.format(Locale.ROOT, "value %.3f outside critical band [%.3f, %.3f]", v, th.criticalLow(), th.criticalHigh()));
        }
        if (v > th.warnHigh() || v < th.warnLow()) {
            return new Detection(Severity.WARNING, score, name,
                    String.format(Locale.ROOT, "value %.3f outside warning band [%.3f, %.3f]", v, th.warnLow(), th.warnHigh()));
        }
        return Detection.normal(score, name);
    }
}
