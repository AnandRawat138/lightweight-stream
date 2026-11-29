package lwspe.application;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.anomaly.CompositeAnomalyDetector;
import lwspe.engine.anomaly.ThresholdAnomalyDetector;
import lwspe.engine.anomaly.ThresholdAnomalyDetector.Thresholds;
import lwspe.engine.anomaly.ZScoreAnomalyDetector;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;

/**
 * Configures the IoT anomaly detectors ({@code anomaly.*} keys).
 *
 * <ul>
 *   <li>{@code THRESHOLD} – baseline static thresholds per sensor type;</li>
 *   <li>{@code ZSCORE} – rolling-window z-score per device × sensor series;</li>
 *   <li>{@code HYBRID} – both, most severe decision wins.</li>
 * </ul>
 * No machine learning is used.
 */
public final class IoTAnomalyDetector {

    /** Detector variant. */
    public enum Kind {
        /** Static thresholds. */
        THRESHOLD,
        /** Rolling z-score. */
        ZSCORE,
        /** Threshold + z-score. */
        HYBRID
    }

    /**
     * Detector parameters.
     *
     * @param kind               variant
     * @param thresholds         static thresholds per sensor type
     * @param zWindow            rolling window length (samples)
     * @param zMinSamples        warm-up samples per series
     * @param zWarn              WARNING z threshold
     * @param zCritical          CRITICAL z threshold
     * @param zExcludeAnomalies  keep flagged values out of the baseline
     * @param stdFloor           minimum std per sensor type (sensor-resolution guard)
     */
    public record Settings(Kind kind, Map<SensorType, Thresholds> thresholds, int zWindow, int zMinSamples,
                           double zWarn, double zCritical, boolean zExcludeAnomalies,
                           Map<SensorType, Double> stdFloor) {

        /**
         * Copies maps.
         *
         * @param kind              variant
         * @param thresholds        thresholds
         * @param zWindow           window
         * @param zMinSamples       warm-up
         * @param zWarn             warn z
         * @param zCritical         critical z
         * @param zExcludeAnomalies exclude flag
         * @param stdFloor          std floor
         */
        public Settings {
            thresholds = Map.copyOf(thresholds);
            stdFloor = Map.copyOf(stdFloor);
        }

        /**
         * @param newKind variant
         * @return copy with another variant
         */
        public Settings withKind(Kind newKind) {
            return new Settings(newKind, thresholds, zWindow, zMinSamples, zWarn, zCritical, zExcludeAnomalies, stdFloor);
        }

        /**
         * @param warn     WARNING z
         * @param critical CRITICAL z
         * @return copy with other z thresholds
         */
        public Settings withZ(double warn, double critical) {
            return new Settings(kind, thresholds, zWindow, zMinSamples, warn, critical, zExcludeAnomalies, stdFloor);
        }

        /**
         * @param exclude exclude flag
         * @return copy with another baseline policy
         */
        public Settings withExcludeAnomalies(boolean exclude) {
            return new Settings(kind, thresholds, zWindow, zMinSamples, zWarn, zCritical, exclude, stdFloor);
        }
    }

    private static final Map<SensorType, Double> DEFAULT_STD_FLOOR = Map.of(
            SensorType.TEMPERATURE, 0.05, SensorType.PRESSURE, 0.05,
            SensorType.VIBRATION, 0.02, SensorType.HUMIDITY, 0.1);

    private IoTAnomalyDetector() {
    }

    /**
     * Reads detector settings. Thresholds: {@code anomaly.threshold.<SENSOR>=critLow,warnLow,warnHigh,critHigh}
     * (use {@code -inf}/{@code inf} for open bounds).
     *
     * @param c configuration
     * @return settings
     */
    public static Settings fromConfig(Config c) {
        Map<SensorType, Thresholds> th = new EnumMap<>(SensorType.class);
        Map<SensorType, Double> floors = new EnumMap<>(SensorType.class);
        for (SensorType t : SensorType.values()) {
            String key = "anomaly.threshold." + t.name();
            if (c.has(key)) {
                th.put(t, parseThresholds(key, c.getString(key)));
            } else if (t.defaultThresholds() != null) {
                th.put(t, t.defaultThresholds());
            }
            floors.put(t, c.getDouble("anomaly.zscore.stdFloor." + t.name(), DEFAULT_STD_FLOOR.getOrDefault(t, 1e-9)));
        }
        Settings s = new Settings(c.getEnum("anomaly.detector", Kind.class, Kind.HYBRID), th,
                c.getInt("anomaly.zscore.window", 120), c.getInt("anomaly.zscore.minSamples", 30),
                c.getDouble("anomaly.zscore.warn", 4.0), c.getDouble("anomaly.zscore.critical", 6.0),
                c.getBoolean("anomaly.zscore.excludeAnomalies", false), floors);
        if (s.zMinSamples() < 2 || s.zMinSamples() > s.zWindow() || s.zWarn() <= 0 || s.zCritical() < s.zWarn()) {
            throw new ConfigurationException("invalid anomaly.zscore.* settings: need 2 <= minSamples <= window, 0 < warn <= critical");
        }
        return s;
    }

    static Thresholds parseThresholds(String key, String text) {
        String[] parts = text.split(",");
        if (parts.length != 4) {
            throw new ConfigurationException(key + " must be critLow,warnLow,warnHigh,critHigh");
        }
        double[] v = new double[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i].trim().toLowerCase(Locale.ROOT);
            try {
                v[i] = switch (p) {
                    case "-inf" -> Double.NEGATIVE_INFINITY;
                    case "inf", "+inf" -> Double.POSITIVE_INFINITY;
                    default -> Double.parseDouble(p);
                };
            } catch (NumberFormatException e) {
                throw new ConfigurationException(key + " contains non-numeric '" + parts[i] + "'", e);
            }
        }
        try {
            return new Thresholds(v[0], v[1], v[2], v[3]);
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException(key + ": " + e.getMessage(), e);
        }
    }

    /**
     * Builds the configured detector.
     *
     * @param s settings
     * @return a thread-safe detector over sensor readings
     */
    public static AnomalyDetector<SensorReading> create(Settings s) {
        return switch (s.kind()) {
            case THRESHOLD -> threshold(s);
            case ZSCORE -> zscore(s);
            case HYBRID -> new CompositeAnomalyDetector<>("hybrid", List.of(threshold(s), zscore(s)));
        };
    }

    private static AnomalyDetector<SensorReading> threshold(Settings s) {
        Map<SensorType, Thresholds> th = s.thresholds();
        return new ThresholdAnomalyDetector<>("threshold", SensorReading::value, r -> th.get(r.sensorType()));
    }

    private static AnomalyDetector<SensorReading> zscore(Settings s) {
        Map<SensorType, Double> floors = s.stdFloor();
        return new ZScoreAnomalyDetector<>("zscore", SensorReading::seriesKey, SensorReading::value,
                r -> floors.getOrDefault(r.sensorType(), 1e-9), s.zWindow(), s.zMinSamples(),
                s.zWarn(), s.zCritical(), s.zExcludeAnomalies());
    }
}
