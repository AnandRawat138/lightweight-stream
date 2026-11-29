package lwspe.engine.anomaly;

/**
 * A reading together with its detection outcome.
 *
 * @param reading   the evaluated reading
 * @param detection the decision
 * @param <T>       reading type
 */
public record DetectionResult<T>(T reading, Detection detection) {
}
