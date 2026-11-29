package lwspe.engine.anomaly;

/** Alert level of a detection, ordered by severity. */
public enum Severity {
    /** No anomaly. */
    NORMAL,
    /** Moderate deviation. */
    WARNING,
    /** Severe deviation. */
    CRITICAL;

    /**
     * @param other another severity
     * @return the more severe of the two
     */
    public Severity max(Severity other) {
        return other.ordinal() > ordinal() ? other : this;
    }

    /** @return whether this severity denotes an anomaly */
    public boolean isAnomaly() {
        return this != NORMAL;
    }
}
