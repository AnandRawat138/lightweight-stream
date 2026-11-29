package lwspe.application;

import lwspe.engine.EventPriority;
import lwspe.engine.anomaly.Severity;

/**
 * Alert emitted for an anomalous reading.
 *
 * @param deviceId               device
 * @param sensorType             sensor
 * @param region                 region
 * @param timestampMillis        measurement time
 * @param value                  value (canonical unit)
 * @param severity               WARNING or CRITICAL
 * @param priority               alert priority assigned by the pipeline
 * @param score                  detector score
 * @param detector               detector that raised the alert
 * @param reason                 explanation
 * @param alertLatencyNanos      time from event creation to alert generation
 * @param groundTruthAnomaly     evaluation label (for offline analysis only)
 */
public record IoTAlert(String deviceId, SensorType sensorType, String region, long timestampMillis,
                       double value, Severity severity, EventPriority priority, double score,
                       String detector, String reason, long alertLatencyNanos,
                       boolean groundTruthAnomaly) {
}
