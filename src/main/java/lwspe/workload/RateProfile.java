package lwspe.workload;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import lwspe.engine.config.ConfigurationException;

/**
 * Piecewise-constant offered load. A rate of {@code 0} means "unthrottled" (closed-loop,
 * as fast as the engine admits).
 *
 * <p>Textual form: comma-separated phases {@code <rate>x<seconds>s}, e.g.
 * {@code 20000x5s,120000x10s,20000x5s}.</p>
 *
 * @param phases ordered phases
 */
public record RateProfile(List<Phase> phases) {

    /**
     * One phase.
     *
     * @param ratePerSecond  offered events/s (0 = unthrottled)
     * @param durationMillis phase length
     */
    public record Phase(double ratePerSecond, long durationMillis) {
        /**
         * Validates.
         *
         * @param ratePerSecond  rate
         * @param durationMillis duration
         */
        public Phase {
            if (ratePerSecond < 0 || durationMillis <= 0) {
                throw new ConfigurationException("invalid rate phase " + ratePerSecond + "/s for " + durationMillis + " ms");
            }
        }
    }

    /**
     * Validates and copies.
     *
     * @param phases phases
     */
    public RateProfile {
        if (phases.isEmpty()) {
            throw new ConfigurationException("rate profile must have at least one phase");
        }
        phases = List.copyOf(phases);
    }

    /**
     * @param ratePerSecond  constant rate
     * @param durationMillis duration
     * @return single-phase profile
     */
    public static RateProfile constant(double ratePerSecond, long durationMillis) {
        return new RateProfile(List.of(new Phase(ratePerSecond, durationMillis)));
    }

    /**
     * Parses the textual form.
     *
     * @param text e.g. {@code 20000x5s,120000x10s}
     * @return the profile
     * @throws ConfigurationException on syntax errors
     */
    public static RateProfile parse(String text) {
        List<Phase> phases = new ArrayList<>();
        for (String part : text.split(",")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (p.isEmpty()) {
                continue;
            }
            int x = p.indexOf('x');
            if (x <= 0 || !p.endsWith("s")) {
                throw new ConfigurationException("rate profile phase '" + part + "' must look like <rate>x<seconds>s");
            }
            try {
                double rate = Double.parseDouble(p.substring(0, x).replace("_", ""));
                double sec = Double.parseDouble(p.substring(x + 1, p.length() - 1));
                phases.add(new Phase(rate, Math.round(sec * 1000)));
            } catch (NumberFormatException e) {
                throw new ConfigurationException("rate profile phase '" + part + "' is not numeric", e);
            }
        }
        return new RateProfile(phases);
    }

    /** @return total duration */
    public long totalMillis() {
        long t = 0;
        for (Phase p : phases) {
            t += p.durationMillis();
        }
        return t;
    }

    /**
     * @param factor multiplier
     * @return the profile with every rate scaled
     */
    public RateProfile scaled(double factor) {
        List<Phase> out = new ArrayList<>();
        for (Phase p : phases) {
            out.add(new Phase(p.ratePerSecond() * factor, p.durationMillis()));
        }
        return new RateProfile(out);
    }

    /** @return expected number of events (unthrottled phases count as 0) */
    public double expectedEvents() {
        double n = 0;
        for (Phase p : phases) {
            n += p.ratePerSecond() * p.durationMillis() / 1000.0;
        }
        return n;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (Phase p : phases) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.0fx%.1fs", p.ratePerSecond(), p.durationMillis() / 1000.0));
        }
        return sb.toString();
    }
}
