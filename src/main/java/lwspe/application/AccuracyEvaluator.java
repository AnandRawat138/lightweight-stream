package lwspe.application;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe confusion-matrix accumulator comparing detector decisions with ground-truth
 * labels, at the granularity of individual readings (point-wise evaluation).
 */
public final class AccuracyEvaluator {

    private final LongAdder tp = new LongAdder();
    private final LongAdder fp = new LongAdder();
    private final LongAdder tn = new LongAdder();
    private final LongAdder fn = new LongAdder();
    private final Map<AnomalyType, LongAdder> labelled = new EnumMap<>(AnomalyType.class);
    private final Map<AnomalyType, LongAdder> detected = new EnumMap<>(AnomalyType.class);

    /** Creates an empty evaluator. */
    public AccuracyEvaluator() {
        for (AnomalyType t : AnomalyType.values()) {
            labelled.put(t, new LongAdder());
            detected.put(t, new LongAdder());
        }
    }

    /**
     * Records one decision.
     *
     * @param actual    ground-truth label
     * @param predicted detector decision
     * @param type      ground-truth anomaly category
     */
    public void record(boolean actual, boolean predicted, AnomalyType type) {
        if (actual) {
            labelled.get(type).increment();
            if (predicted) {
                tp.increment();
                detected.get(type).increment();
            } else {
                fn.increment();
            }
        } else if (predicted) {
            fp.increment();
        } else {
            tn.increment();
        }
    }

    /** @return the current metrics */
    public Report report() {
        Map<AnomalyType, double[]> perType = new EnumMap<>(AnomalyType.class);
        for (AnomalyType t : AnomalyType.values()) {
            long l = labelled.get(t).sum();
            if (l > 0) {
                long d = detected.get(t).sum();
                perType.put(t, new double[] {l, d, (double) d / l});
            }
        }
        return new Report(tp.sum(), fp.sum(), tn.sum(), fn.sum(), perType);
    }

    /**
     * Confusion matrix and derived metrics.
     *
     * @param tp      true positives
     * @param fp      false positives
     * @param tn      true negatives
     * @param fn      false negatives
     * @param perType per anomaly category: {labelled, detected, recall}
     */
    public record Report(long tp, long fp, long tn, long fn, Map<AnomalyType, double[]> perType) {

        /**
         * Builds a report from counts only.
         *
         * @param tp true positives
         * @param fp false positives
         * @param tn true negatives
         * @param fn false negatives
         * @return report without per-type breakdown
         */
        public static Report of(long tp, long fp, long tn, long fn) {
            return new Report(tp, fp, tn, fn, Map.of());
        }

        /** @return evaluated readings */
        public long total() {
            return tp + fp + tn + fn;
        }

        /** @return TP/(TP+FP), NaN if no positives were predicted */
        public double precision() {
            return tp + fp == 0 ? Double.NaN : (double) tp / (tp + fp);
        }

        /** @return TP/(TP+FN), NaN if no positives exist */
        public double recall() {
            return tp + fn == 0 ? Double.NaN : (double) tp / (tp + fn);
        }

        /** @return harmonic mean of precision and recall */
        public double f1() {
            double p = precision();
            double r = recall();
            if (Double.isNaN(p) || Double.isNaN(r) || p + r == 0) {
                return p + r == 0 ? 0 : Double.NaN;
            }
            return 2 * p * r / (p + r);
        }

        /** @return FP/(FP+TN) (false alarm rate) */
        public double falsePositiveRate() {
            return fp + tn == 0 ? Double.NaN : (double) fp / (fp + tn);
        }

        /** @return FN/(FN+TP) (missed alarm rate) */
        public double falseNegativeRate() {
            return fn + tp == 0 ? Double.NaN : (double) fn / (fn + tp);
        }

        /** @return (TP+TN)/total */
        public double accuracy() {
            return total() == 0 ? Double.NaN : (double) (tp + tn) / total();
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT,
                    "TP=%d FP=%d TN=%d FN=%d precision=%.4f recall=%.4f F1=%.4f FPR=%.5f FNR=%.4f",
                    tp, fp, tn, fn, precision(), recall(), f1(), falsePositiveRate(), falseNegativeRate());
        }
    }
}
