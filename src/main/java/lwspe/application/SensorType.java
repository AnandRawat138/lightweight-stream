package lwspe.application;

import lwspe.engine.anomaly.ThresholdAnomalyDetector.Thresholds;

/**
 * Sensor kinds with canonical unit, physically valid range (used by validation) and the
 * parameters of the synthetic signal model.
 *
 * <p>The default static thresholds are illustrative engineering limits (e.g. vibration
 * limits are of the order of the ISO&nbsp;10816 zone boundaries for medium machines); they are
 * configurable and are not calibrated to any real installation.</p>
 */
public enum SensorType {
    /** Temperature in °C. */
    TEMPERATURE("C", -40, 125, 18, 26, 0.30, 2.0, new Thresholds(-10, 5, 35, 45)),
    /** Pressure in kPa. */
    PRESSURE("kPa", 0, 300, 98, 104, 0.20, 0.5, new Thresholds(80, 90, 110, 120)),
    /** Vibration velocity RMS in mm/s. */
    VIBRATION("mm/s", 0, 100, 1.0, 3.0, 0.15, 0.2, Thresholds.upper(7.1, 11.2)),
    /** Relative humidity in %. */
    HUMIDITY("%RH", 0, 100, 35, 55, 0.50, 3.0, new Thresholds(10, 15, 80, 90)),
    /** Electric current in A (public-dataset replay only). */
    CURRENT("A", -1e6, 1e6, 0, 0, 0, 0, null),
    /** Voltage in V (public-dataset replay only). */
    VOLTAGE("V", -1e6, 1e6, 0, 0, 0, 0, null),
    /** Volume flow (public-dataset replay only). */
    FLOW("l/min", -1e6, 1e6, 0, 0, 0, 0, null);

    private final String unit;
    private final double validMin;
    private final double validMax;
    private final double baseMin;
    private final double baseMax;
    private final double noiseSigma;
    private final double cycleAmplitude;
    private final Thresholds defaultThresholds;

    SensorType(String unit, double validMin, double validMax, double baseMin, double baseMax,
               double noiseSigma, double cycleAmplitude, Thresholds defaultThresholds) {
        this.unit = unit;
        this.validMin = validMin;
        this.validMax = validMax;
        this.baseMin = baseMin;
        this.baseMax = baseMax;
        this.noiseSigma = noiseSigma;
        this.cycleAmplitude = cycleAmplitude;
        this.defaultThresholds = defaultThresholds;
    }

    /** Sensor types produced by the synthetic generator. */
    public static final SensorType[] SYNTHETIC = {TEMPERATURE, PRESSURE, VIBRATION, HUMIDITY};

    /** @return canonical unit */
    public String unit() {
        return unit;
    }

    /**
     * @param v value in canonical unit
     * @return whether the value is physically plausible for this sensor
     */
    public boolean isPlausible(double v) {
        return v >= validMin && v <= validMax;
    }

    /** @return lower bound of per-device baseline levels */
    public double baseMin() {
        return baseMin;
    }

    /** @return upper bound of per-device baseline levels */
    public double baseMax() {
        return baseMax;
    }

    /** @return innovation standard deviation of the AR(1) noise */
    public double noiseSigma() {
        return noiseSigma;
    }

    /** @return amplitude of the slow periodic component */
    public double cycleAmplitude() {
        return cycleAmplitude;
    }

    /** @return default static thresholds, or {@code null} if none */
    public Thresholds defaultThresholds() {
        return defaultThresholds;
    }
}
