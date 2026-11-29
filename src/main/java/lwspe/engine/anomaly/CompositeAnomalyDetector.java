package lwspe.engine.anomaly;

import java.util.List;

/**
 * Combines detectors: every detector sees every reading (so stateful detectors keep their
 * state current) and the most severe decision wins.
 *
 * @param <T> reading type
 */
public final class CompositeAnomalyDetector<T> implements AnomalyDetector<T> {

    private final String name;
    private final List<AnomalyDetector<T>> detectors;

    /**
     * @param name      detector name
     * @param detectors detectors to combine (evaluated in order)
     */
    public CompositeAnomalyDetector(String name, List<AnomalyDetector<T>> detectors) {
        if (detectors.isEmpty()) {
            throw new IllegalArgumentException("at least one detector required");
        }
        this.name = name;
        this.detectors = List.copyOf(detectors);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Detection detect(T reading) {
        Detection best = null;
        for (AnomalyDetector<T> d : detectors) {
            Detection r = d.detect(reading);
            if (best == null || r.severity().ordinal() > best.severity().ordinal()
                    || (r.severity() == best.severity() && r.score() > best.score())) {
                best = r;
            }
        }
        return best;
    }
}
