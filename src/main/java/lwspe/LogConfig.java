package lwspe;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.ConsoleHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Configures {@code java.util.logging} with a compact single-line format on stderr.
 * The level is taken from the system property {@code lwspe.log.level} (default INFO).
 */
public final class LogConfig {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());
    private static volatile boolean initialised;

    private LogConfig() {
    }

    /** Installs the formatter once (idempotent). */
    public static synchronized void init() {
        if (initialised) {
            return;
        }
        Level level;
        try {
            level = Level.parse(System.getProperty("lwspe.log.level", "INFO"));
        } catch (IllegalArgumentException e) {
            level = Level.INFO;
        }
        Logger root = Logger.getLogger("");
        for (Handler h : root.getHandlers()) {
            root.removeHandler(h);
        }
        ConsoleHandler handler = new ConsoleHandler();
        handler.setLevel(level);
        handler.setFormatter(new Formatter() {
            @Override
            public String format(LogRecord r) {
                StringBuilder sb = new StringBuilder(160);
                sb.append(TIME.format(Instant.ofEpochMilli(r.getMillis()))).append(' ')
                        .append(String.format("%-7s", r.getLevel().getName())).append(' ')
                        .append(shortName(r.getLoggerName())).append(" - ").append(formatMessage(r))
                        .append(System.lineSeparator());
                if (r.getThrown() != null) {
                    java.io.StringWriter sw = new java.io.StringWriter();
                    r.getThrown().printStackTrace(new java.io.PrintWriter(sw));
                    sb.append(sw);
                }
                return sb.toString();
            }
        });
        root.addHandler(handler);
        root.setLevel(level);
        initialised = true;
    }

    private static String shortName(String name) {
        if (name == null) {
            return "";
        }
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(i + 1) : name;
    }
}
