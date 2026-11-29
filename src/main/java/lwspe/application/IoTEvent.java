package lwspe.application;

import lwspe.engine.EventPriority;

/**
 * Raw IoT sensor message as produced by a device (before validation).
 *
 * <p>{@code groundTruthAnomaly} and {@code anomalyType} are evaluation labels attached by
 * the synthetic generator or dataset loader. <strong>Detectors never read them</strong>: the
 * pipeline only passes them through to the evaluation sink.</p>
 *
 * @param deviceId           device identifier (null/blank = malformed)
 * @param sensorType         sensor kind (null = malformed)
 * @param timestampMillis    measurement time (epoch ms)
 * @param value              measured value in {@code unit}
 * @param unit               unit as reported by the device (may differ from canonical)
 * @param region             deployment region
 * @param priority           device criticality used as ingestion priority
 * @param groundTruthAnomaly evaluation label
 * @param anomalyType        evaluation label category
 * @param seriesKey          precomputed {@code deviceId|sensorType} key
 * @param sampleIndex        per-series sample number (or dataset row index)
 * @param padding            optional opaque payload to emulate larger messages (may be null)
 */
public record IoTEvent(String deviceId, SensorType sensorType, long timestampMillis, double value,
                       String unit, String region, EventPriority priority,
                       boolean groundTruthAnomaly, AnomalyType anomalyType, String seriesKey,
                       long sampleIndex, byte[] padding) {

    /** @return size of the opaque padding payload in bytes */
    public int paddingBytes() {
        return padding == null ? 0 : padding.length;
    }
}
