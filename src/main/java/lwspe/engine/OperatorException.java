package lwspe.engine;

/**
 * Wraps a failure raised inside an operator, recording which operator failed.
 */
public class OperatorException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String operatorName;

    /**
     * @param operatorName name of the failing operator
     * @param cause        the original failure
     */
    public OperatorException(String operatorName, Throwable cause) {
        super("Operator '" + operatorName + "' failed: " + cause, cause);
        this.operatorName = operatorName;
    }

    /** @return the name of the failing operator */
    public String operatorName() {
        return operatorName;
    }
}
