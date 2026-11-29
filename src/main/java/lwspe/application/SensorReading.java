package lwspe.application;

import lwspe.engine.EventPriority;

/**
 * Validated reading in canonical units, produced by the transformation stage.
 *
 * @param deviceId           device identifier
 * @param sensorType         sensor kind
 * @param region             region
 * @param timestampMillis    measurement time
 * @param value              value in the sensor type's canonical unit
 * @param seriesKey          {@code deviceId|sensorType}
 * @param sourcePriority     ingestion priority of the device
 * @param groundTruthAnomaly evaluation label (never read by detectors)
 * @param anomalyType        evaluation label category
 * @param sampleIndex        per-series sample number or dataset row index
 */
public record SensorReading(String deviceId, SensorType sensorType, String region, long timestampMillis,
                            double value, String seriesKey, EventPriority sourcePriority,
                            boolean groundTruthAnomaly, AnomalyType anomalyType, long sampleIndex) {
}
