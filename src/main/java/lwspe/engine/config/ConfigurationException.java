package lwspe.engine.config;

/**
 * Thrown when a configuration value is missing, malformed or inconsistent.
 */
public class ConfigurationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message description of the problem (should name the offending key)
     */
    public ConfigurationException(String message) {
        super(message);
    }

    /**
     * @param message description of the problem
     * @param cause   underlying parse failure
     */
    public ConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
