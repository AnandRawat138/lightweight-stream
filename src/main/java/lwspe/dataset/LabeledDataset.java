package lwspe.dataset;

import java.util.List;

import lwspe.application.SensorType;

/**
 * A multichannel, labelled time series from a public benchmark (one experiment / file).
 *
 * @param dataset    dataset name (e.g. {@code SKAB}, {@code NAB})
 * @param name       file / experiment identifier
 * @param channels   channel names
 * @param types      sensor type per channel
 * @param timestamps row timestamps (epoch ms)
 * @param values     values indexed {@code [row][channel]}
 * @param labels     ground-truth anomaly label per row
 * @param trainRows  number of leading rows used only for calibration / warm-up; evaluation
 *                   starts at this row
 */
public record LabeledDataset(String dataset, String name, List<String> channels, List<SensorType> types,
                             long[] timestamps, double[][] values, boolean[] labels, int trainRows) {

    /**
     * Validates shapes.
     *
     * @param dataset    dataset
     * @param name       name
     * @param channels   channels
     * @param types      types
     * @param timestamps timestamps
     * @param values     values
     * @param labels     labels
     * @param trainRows  training rows
     */
    public LabeledDataset {
        if (channels.size() != types.size() || timestamps.length != values.length || values.length != labels.length) {
            throw new IllegalArgumentException("inconsistent dataset shape for " + name);
        }
        if (trainRows < 0 || trainRows >= values.length) {
            throw new IllegalArgumentException("trainRows out of range for " + name);
        }
        channels = List.copyOf(channels);
        types = List.copyOf(types);
    }

    /** @return number of rows */
    public int rows() {
        return values.length;
    }

    /** @return number of labelled rows in the evaluation part */
    public int anomalousEvalRows() {
        int n = 0;
        for (int i = trainRows; i < labels.length; i++) {
            if (labels[i]) {
                n++;
            }
        }
        return n;
    }

    /**
     * Mean and sample standard deviation of a channel over the training rows.
     *
     * @param channel channel index
     * @return {mean, std}
     */
    public double[] trainStats(int channel) {
        double sum = 0;
        double sq = 0;
        int n = 0;
        for (int i = 0; i < trainRows; i++) {
            double v = values[i][channel];
            if (Double.isFinite(v)) {
                sum += v;
                sq += v * v;
                n++;
            }
        }
        if (n < 2) {
            return new double[] {n == 1 ? sum : 0, 0};
        }
        double mean = sum / n;
        double var = Math.max(0, (sq - n * mean * mean) / (n - 1));
        return new double[] {mean, Math.sqrt(var)};
    }
}
