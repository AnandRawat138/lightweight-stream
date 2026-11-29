package lwspe.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import lwspe.engine.EventPriority;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;

class IoTApplicationUnitTest {

    private static IoTEventGenerator gen(double anomalyRate, double malformedRate) {
        return new IoTEventGenerator(new IoTEventGenerator.Settings(7, anomalyRate, malformedRate, 16, 2000,
                List.of("eu-west", "us-east"), Set.of("us-east")));
    }

    @Test
    void generatorIsDeterministicForAGivenSeed() {
        IoTEventGenerator.Stream a = gen(0.01, 0.001).stream(0, EventPriority.NORMAL, 0, 10);
        IoTEventGenerator.Stream b = gen(0.01, 0.001).stream(0, EventPriority.NORMAL, 0, 10);
        for (int i = 0; i < 5000; i++) {
            IoTEvent x = a.next(i);
            IoTEvent y = b.next(i);
            assertEquals(x.seriesKey(), y.seriesKey());
            assertEquals(Double.doubleToLongBits(x.value()), Double.doubleToLongBits(y.value()));
            assertEquals(x.groundTruthAnomaly(), y.groundTruthAnomaly());
        }
    }

    @Test
    void generatorProducesLabelsOfEveryTypeAndMalformedMessages() {
        IoTEventGenerator.Stream s = gen(0.01, 0.01).stream(1, EventPriority.HIGH, 0, 20);
        Map<AnomalyType, Integer> counts = new EnumMap<>(AnomalyType.class);
        int malformed = 0;
        int fahrenheit = 0;
        int n = 200_000;
        for (int i = 0; i < n; i++) {
            IoTEvent e = s.next(i);
            assertEquals(EventPriority.HIGH, e.priority());
            assertEquals(16, e.paddingBytes());
            if (!IoTPipeline.isValid(e)) {
                malformed++;
                assertFalse(e.groundTruthAnomaly(), "malformed messages carry no anomaly label");
                continue;
            }
            if ("F".equals(e.unit())) {
                fahrenheit++;
            }
            counts.merge(e.anomalyType(), 1, Integer::sum);
            assertEquals(e.anomalyType() != AnomalyType.NONE, e.groundTruthAnomaly());
        }
        for (AnomalyType t : List.of(AnomalyType.SPIKE, AnomalyType.THRESHOLD_BREACH,
                AnomalyType.VIBRATION_BURST, AnomalyType.RAPID_CHANGE)) {
            assertTrue(counts.getOrDefault(t, 0) > 50, t + " count " + counts.get(t));
        }
        double malformedRate = malformed / (double) n;
        assertTrue(malformedRate > 0.007 && malformedRate < 0.013, "malformed rate " + malformedRate);
        assertTrue(fahrenheit > 0, "us-east devices report Fahrenheit");
    }

    @Test
    void validationAndUnitNormalisation() {
        IoTEvent ok = new IoTEvent("d", SensorType.TEMPERATURE, 0, 77.0, "F", "us-east", EventPriority.NORMAL,
                false, AnomalyType.NONE, "d|TEMPERATURE", 0, null);
        assertTrue(IoTPipeline.isValid(ok));
        assertEquals(25.0, IoTPipeline.toReading(ok, 0).value(), 1e-9);
        assertFalse(IoTPipeline.isValid(new IoTEvent(null, SensorType.PRESSURE, 0, 100, "kPa", "r",
                EventPriority.NORMAL, false, AnomalyType.NONE, "k", 0, null)));
        assertFalse(IoTPipeline.isValid(new IoTEvent("d", null, 0, 100, "kPa", "r",
                EventPriority.NORMAL, false, AnomalyType.NONE, "k", 0, null)));
        assertFalse(IoTPipeline.isValid(new IoTEvent("d", SensorType.PRESSURE, 0, Double.NaN, "kPa", "r",
                EventPriority.NORMAL, false, AnomalyType.NONE, "k", 0, null)));
        assertFalse(IoTPipeline.isValid(new IoTEvent("d", SensorType.HUMIDITY, 0, -999, "%RH", "r",
                EventPriority.NORMAL, false, AnomalyType.NONE, "k", 0, null)), "sensor error code");
        assertFalse(IoTPipeline.isValid(new IoTEvent("d", SensorType.PRESSURE, 0, 100, "psi", "r",
                EventPriority.NORMAL, false, AnomalyType.NONE, "k", 0, null)), "unknown unit");
        assertNull(IoTPipeline.canonicalValue(SensorType.PRESSURE, 1, "bar"));
    }

    @Test
    void accuracyMetrics() {
        AccuracyEvaluator ev = new AccuracyEvaluator();
        for (int i = 0; i < 8; i++) {
            ev.record(true, true, AnomalyType.SPIKE);
        }
        for (int i = 0; i < 2; i++) {
            ev.record(true, false, AnomalyType.RAPID_CHANGE);
        }
        for (int i = 0; i < 4; i++) {
            ev.record(false, true, AnomalyType.NONE);
        }
        for (int i = 0; i < 86; i++) {
            ev.record(false, false, AnomalyType.NONE);
        }
        AccuracyEvaluator.Report r = ev.report();
        assertEquals(8.0 / 12, r.precision(), 1e-9);
        assertEquals(0.8, r.recall(), 1e-9);
        assertEquals(2 * (8.0 / 12) * 0.8 / (8.0 / 12 + 0.8), r.f1(), 1e-9);
        assertEquals(4.0 / 90, r.falsePositiveRate(), 1e-9);
        assertEquals(0.2, r.falseNegativeRate(), 1e-9);
        assertEquals(1.0, r.perType().get(AnomalyType.SPIKE)[2], 1e-9);
        assertEquals(0.0, r.perType().get(AnomalyType.RAPID_CHANGE)[2], 1e-9);
        assertTrue(Double.isNaN(AccuracyEvaluator.Report.of(0, 0, 5, 0).precision()));
    }

    @Test
    void detectorSettingsFromConfig() {
        IoTAnomalyDetector.Settings s = IoTAnomalyDetector.fromConfig(Config.of(Map.of(
                "anomaly.detector", "zscore", "anomaly.threshold.PRESSURE", "-inf,1,2,inf")));
        assertEquals(IoTAnomalyDetector.Kind.ZSCORE, s.kind());
        assertEquals(Double.NEGATIVE_INFINITY, s.thresholds().get(SensorType.PRESSURE).criticalLow());
        assertThrows(ConfigurationException.class, () -> IoTAnomalyDetector.fromConfig(Config.of(Map.of(
                "anomaly.threshold.PRESSURE", "1,2,3"))));
        assertThrows(ConfigurationException.class, () -> IoTAnomalyDetector.fromConfig(Config.of(Map.of(
                "anomaly.threshold.PRESSURE", "5,2,3,4"))));
        assertThrows(ConfigurationException.class, () -> IoTAnomalyDetector.fromConfig(Config.of(Map.of(
                "anomaly.zscore.minSamples", "500"))));
    }
}
