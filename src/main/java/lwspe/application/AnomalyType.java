package lwspe.application;

/** Ground-truth category of an injected (or dataset-labelled) anomaly. */
public enum AnomalyType {
    /** Normal reading. */
    NONE,
    /** Single-sample sudden deviation (e.g. temperature spike). */
    SPIKE,
    /** Value pushed beyond the engineering limit for a few samples (e.g. over-pressure). */
    THRESHOLD_BREACH,
    /** Several consecutive samples with multiplied vibration amplitude. */
    VIBRATION_BURST,
    /** Abrupt level shift; the first samples after the shift are labelled. */
    RAPID_CHANGE,
    /** Label taken from a public dataset (type not specified by the dataset). */
    DATASET_LABEL
}
