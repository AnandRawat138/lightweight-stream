package lwspe.application;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

import lwspe.engine.EventPriority;

/**
 * Deterministic synthetic IoT sensor stream with injected, ground-truth-labelled anomalies.
 *
 * <h2>Signal model (per device × sensor series)</h2>
 * <pre>
 *   x_t = base + A·sin(2π·t/P + φ) + n_t + shift_t,   n_t = 0.7·n_{t−1} + σ·ε_t,  ε ~ N(0,1)
 * </pre>
 * with a per-device baseline {@code base ~ U(baseMin, baseMax)}, random phase {@code φ}, a
 * slow periodic component of period {@code P} samples (e.g. a duty/day cycle compressed in
 * time) and AR(1) measurement noise. All randomness derives from the configured seed, so a
 * run is reproducible; the content of a series depends only on the seed and the
 * device-to-stream partitioning, not on the event rate.
 *
 * <h2>Injected anomalies (probability {@code anomalyRate} per normal sample)</h2>
 * <ul>
 *   <li>{@link AnomalyType#SPIKE}: one sample offset by ±U(6,12) stationary standard deviations;</li>
 *   <li>{@link AnomalyType#THRESHOLD_BREACH} (pressure): 1–5 samples at U(112,125) kPa;</li>
 *   <li>{@link AnomalyType#VIBRATION_BURST}: 3–8 samples multiplied by U(3,6);</li>
 *   <li>{@link AnomalyType#RAPID_CHANGE} (temperature/humidity): a level shift (and its later
 *       reversal after 50–200 samples); the first {@value #RAPID_CHANGE_LABELLED_SAMPLES}
 *       samples after each shift are labelled.</li>
 * </ul>
 * <p>Malformed messages (missing ids, NaN, sensor error codes) are injected with probability
 * {@code malformedRate}; they carry no anomaly label and must be removed by validation.
 * Devices in Fahrenheit regions report temperature in °F, which the transformation stage
 * converts.</p>
 */
public final class IoTEventGenerator {

    /** Number of labelled samples after an abrupt level shift. */
    public static final int RAPID_CHANGE_LABELLED_SAMPLES = 5;
    private static final double AR_COEFFICIENT = 0.7;
    private static final double STATIONARY_FACTOR = 1.0 / Math.sqrt(1 - AR_COEFFICIENT * AR_COEFFICIENT);
    private static final long GOLDEN = 0x9E3779B97F4A7C15L;

    /**
     * Generator settings.
     *
     * @param seed               master seed
     * @param anomalyRate        probability that a normal sample starts an anomaly
     * @param malformedRate      probability of a malformed message
     * @param payloadBytes       opaque padding per message
     * @param cyclePeriodSamples period of the slow periodic component (samples)
     * @param regions            region names assigned round-robin to devices
     * @param fahrenheitRegions  regions whose devices report temperature in °F
     */
    public record Settings(long seed, double anomalyRate, double malformedRate, int payloadBytes,
                           int cyclePeriodSamples, List<String> regions, Set<String> fahrenheitRegions) {
        /**
         * Validates.
         *
         * @param seed               master seed
         * @param anomalyRate        anomaly probability
         * @param malformedRate      malformed probability
         * @param payloadBytes       padding
         * @param cyclePeriodSamples period
         * @param regions            regions
         * @param fahrenheitRegions  °F regions
         */
        public Settings {
            if (anomalyRate < 0 || anomalyRate > 1 || malformedRate < 0 || malformedRate > 1) {
                throw new IllegalArgumentException("rates must be in [0,1]");
            }
            if (payloadBytes < 0 || cyclePeriodSamples < 2 || regions.isEmpty()) {
                throw new IllegalArgumentException("invalid generator settings");
            }
            regions = List.copyOf(regions);
            fahrenheitRegions = Set.copyOf(fahrenheitRegions);
        }
    }

    private final Settings settings;

    /**
     * @param settings generator settings
     */
    public IoTEventGenerator(Settings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** @return the settings */
    public Settings settings() {
        return settings;
    }

    /**
     * Creates an independent stream over a contiguous range of devices. Streams are not
     * thread-safe; use one per producer thread.
     *
     * @param streamId    stream identifier (seeds the stream's noise)
     * @param priority    priority of all devices in this stream
     * @param firstDevice index of the first device
     * @param deviceCount number of devices
     * @return the stream
     */
    public Stream stream(int streamId, EventPriority priority, int firstDevice, int deviceCount) {
        if (deviceCount < 1) {
            throw new IllegalArgumentException("deviceCount must be >= 1");
        }
        return new Stream(streamId, priority, firstDevice, deviceCount);
    }

    /** A deterministic sequence of IoT events for a set of devices (round-robin over sensors). */
    public final class Stream {
        private final SplittableRandom rng;
        private final EventPriority priority;
        private final Device[] devices;
        private int deviceCursor;
        private int sensorCursor;

        private Stream(int streamId, EventPriority priority, int firstDevice, int deviceCount) {
            this.rng = new SplittableRandom(settings.seed() ^ (GOLDEN * (streamId + 1L)));
            this.priority = priority;
            this.devices = new Device[deviceCount];
            for (int i = 0; i < deviceCount; i++) {
                devices[i] = new Device(firstDevice + i);
            }
        }

        /** @return number of devices in this stream */
        public int deviceCount() {
            return devices.length;
        }

        /**
         * Produces the next reading (round-robin over devices and sensors).
         *
         * @param timestampMillis measurement time to stamp on the reading
         * @return the event
         */
        public IoTEvent next(long timestampMillis) {
            Device d = devices[deviceCursor];
            int sIdx = sensorCursor;
            if (++sensorCursor == SensorType.SYNTHETIC.length) {
                sensorCursor = 0;
                if (++deviceCursor == devices.length) {
                    deviceCursor = 0;
                }
            }
            SensorType type = SensorType.SYNTHETIC[sIdx];
            Series s = d.series[sIdx];
            long sample = s.sampleIndex++;
            byte[] padding = settings.payloadBytes() > 0 ? new byte[settings.payloadBytes()] : null;

            if (settings.malformedRate() > 0 && rng.nextDouble() < settings.malformedRate()) {
                return malformed(d, type, s, timestampMillis, sample, padding);
            }

            // Reversal of an earlier level shift is itself an abrupt change.
            if (s.shift != 0 && --s.revertIn <= 0 && s.activeAnomalySamples() == 0) {
                s.shift = 0;
                s.changeLabelRemaining = RAPID_CHANGE_LABELLED_SAMPLES;
            }
            s.ar = AR_COEFFICIENT * s.ar + type.noiseSigma() * rng.nextGaussian();
            double cycle = type.cycleAmplitude()
                    * Math.sin(2 * Math.PI * sample / settings.cyclePeriodSamples() + s.phase);
            double normal = s.base + cycle + s.ar + s.shift;

            double value;
            AnomalyType label = AnomalyType.NONE;
            if (s.burstRemaining > 0) {
                s.burstRemaining--;
                value = normal * s.burstFactor;
                label = AnomalyType.VIBRATION_BURST;
            } else if (s.breachRemaining > 0) {
                s.breachRemaining--;
                value = s.breachLevel + type.noiseSigma() * rng.nextGaussian();
                label = AnomalyType.THRESHOLD_BREACH;
            } else if (s.changeLabelRemaining > 0) {
                s.changeLabelRemaining--;
                value = normal;
                label = AnomalyType.RAPID_CHANGE;
            } else if (settings.anomalyRate() > 0 && rng.nextDouble() < settings.anomalyRate()) {
                label = startAnomaly(type, s);
                value = switch (label) {
                    // vibration RMS spikes are upward only (a negative RMS is physically impossible)
                    case SPIKE -> normal + (type == SensorType.VIBRATION || rng.nextBoolean() ? 1 : -1)
                            * (6 + 6 * rng.nextDouble()) * type.noiseSigma() * STATIONARY_FACTOR;
                    case VIBRATION_BURST -> {
                        s.burstRemaining--;
                        yield normal * s.burstFactor;
                    }
                    case THRESHOLD_BREACH -> {
                        s.breachRemaining--;
                        yield s.breachLevel + type.noiseSigma() * rng.nextGaussian();
                    }
                    case RAPID_CHANGE -> {
                        s.changeLabelRemaining--;
                        yield s.base + cycle + s.ar + s.shift;
                    }
                    default -> normal;
                };
            } else {
                value = normal;
            }
            if (type == SensorType.VIBRATION && value < 0) {
                value = 0; // RMS amplitude cannot be negative
            }
            boolean anomalous = label != AnomalyType.NONE;
            return emit(d, type, timestampMillis, value, anomalous, label, s, sample, padding);
        }

        private AnomalyType startAnomaly(SensorType type, Series s) {
            double u = rng.nextDouble();
            switch (type) {
                case TEMPERATURE:
                    if (u < 0.6) {
                        return AnomalyType.SPIKE;
                    }
                    return startShift(s, 4 + 4 * rng.nextDouble());
                case PRESSURE:
                    if (u < 0.7) {
                        s.breachLevel = 112 + 13 * rng.nextDouble();
                        s.breachRemaining = 1 + rng.nextInt(5);
                        return AnomalyType.THRESHOLD_BREACH;
                    }
                    return AnomalyType.SPIKE;
                case VIBRATION:
                    if (u < 0.8) {
                        s.burstFactor = 3 + 3 * rng.nextDouble();
                        s.burstRemaining = 3 + rng.nextInt(6);
                        return AnomalyType.VIBRATION_BURST;
                    }
                    return AnomalyType.SPIKE;
                case HUMIDITY:
                    if (u < 0.5) {
                        return startShift(s, 15 + 10 * rng.nextDouble());
                    }
                    return AnomalyType.SPIKE;
                default:
                    return AnomalyType.SPIKE;
            }
        }

        private AnomalyType startShift(Series s, double magnitude) {
            if (s.shift != 0) {
                return AnomalyType.SPIKE; // one shift at a time
            }
            s.shift = (rng.nextBoolean() ? 1 : -1) * magnitude;
            s.revertIn = 50 + rng.nextInt(151);
            s.changeLabelRemaining = RAPID_CHANGE_LABELLED_SAMPLES;
            return AnomalyType.RAPID_CHANGE;
        }

        private IoTEvent malformed(Device d, SensorType type, Series s, long ts, long sample, byte[] padding) {
            int kind = rng.nextInt(4);
            String id = kind == 0 ? null : d.id;
            SensorType st = kind == 1 ? null : type;
            double v = kind == 2 ? Double.NaN : (kind == 3 ? -999.0 : s.base);
            return new IoTEvent(id, st, ts, v, type.unit(), d.region, priority, false, AnomalyType.NONE,
                    s.key, sample, padding);
        }

        private IoTEvent emit(Device d, SensorType type, long ts, double canonicalValue, boolean anomalous,
                              AnomalyType label, Series s, long sample, byte[] padding) {
            double v = canonicalValue;
            String unit = type.unit();
            if (type == SensorType.TEMPERATURE && d.fahrenheit) {
                v = canonicalValue * 9.0 / 5.0 + 32.0;
                unit = "F";
            }
            return new IoTEvent(d.id, type, ts, v, unit, d.region, priority, anomalous, label, s.key, sample, padding);
        }
    }

    /** Static per-device properties, derived from the seed and device index only. */
    private final class Device {
        final String id;
        final String region;
        final boolean fahrenheit;
        final Series[] series = new Series[SensorType.SYNTHETIC.length];

        Device(int index) {
            SplittableRandom r = new SplittableRandom(settings.seed() * 31 + GOLDEN * (index + 7L));
            this.id = String.format("dev-%05d", index);
            this.region = settings.regions().get(index % settings.regions().size());
            this.fahrenheit = settings.fahrenheitRegions().contains(region);
            for (int i = 0; i < series.length; i++) {
                SensorType t = SensorType.SYNTHETIC[i];
                Series s = new Series(id + "|" + t.name());
                s.base = t.baseMin() + (t.baseMax() - t.baseMin()) * r.nextDouble();
                s.phase = 2 * Math.PI * r.nextDouble();
                series[i] = s;
            }
        }
    }

    /** Mutable state of one device × sensor series. */
    private static final class Series {
        final String key;
        double base;
        double phase;
        double ar;
        double shift;
        int revertIn;
        long sampleIndex;
        int burstRemaining;
        double burstFactor;
        int breachRemaining;
        double breachLevel;
        int changeLabelRemaining;

        Series(String key) {
            this.key = key;
        }

        int activeAnomalySamples() {
            return burstRemaining + breachRemaining + changeLabelRemaining;
        }
    }
}
