package lwspe.benchmark;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lwspe.engine.config.ConfigurationException;

/**
 * Engine configurations of the ablation study. Every variant from C to F adds exactly one
 * mechanism to the multi-threaded baseline B; G combines all of them.
 *
 * <pre>
 *  A_base             1 worker,  FIFO,     backpressure DISABLED (bounded queue blocks when full)
 *  B_multithread      N workers, FIFO,     DISABLED            (Baseline 2)
 *  C_fixed_bp         N workers, FIFO,     FIXED watermarks    (Baseline 3)
 *  D_adaptive_bp      N workers, FIFO,     ADAPTIVE + shedding
 *  E_adaptive_scaling 1..N adaptive, FIFO, DISABLED
 *  F_priority         N workers, PRIORITY, DISABLED
 *  G_full             1..N adaptive, PRIORITY, ADAPTIVE + shedding (proposed)
 * </pre>
 * <p>Adaptive scaling uses the same maximum N as the fixed pool, i.e. the comparison is
 * resource-equivalent at peak.</p>
 */
public final class EnginePresets {

    /** All preset identifiers in ablation order. */
    public static final List<String> ALL = List.of("A_base", "B_multithread", "C_fixed_bp", "D_adaptive_bp",
            "E_adaptive_scaling", "F_priority", "G_full");

    private EnginePresets() {
    }

    /**
     * @param id preset identifier
     * @param n  worker count N (fixed pool size / adaptive maximum)
     * @return engine configuration overrides
     */
    public static Map<String, String> of(String id, int n) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("engine.workers.mode", "FIXED");
        m.put("engine.workers.fixed", Integer.toString(n));
        m.put("engine.workers.min", "1");
        m.put("engine.workers.max", Integer.toString(n));
        m.put("engine.queue.type", "FIFO");
        m.put("engine.queue.overflow", "BLOCK");
        m.put("engine.backpressure.mode", "DISABLED");
        m.put("engine.backpressure.shedding", "false");
        switch (id) {
            case "A_base" -> m.put("engine.workers.fixed", "1");
            case "B_multithread" -> { }
            case "C_fixed_bp" -> m.put("engine.backpressure.mode", "FIXED");
            case "D_adaptive_bp" -> {
                m.put("engine.backpressure.mode", "ADAPTIVE");
                m.put("engine.backpressure.shedding", "true");
            }
            case "E_adaptive_scaling" -> m.put("engine.workers.mode", "ADAPTIVE");
            case "F_priority" -> m.put("engine.queue.type", "PRIORITY");
            case "G_full" -> {
                m.put("engine.workers.mode", "ADAPTIVE");
                m.put("engine.queue.type", "PRIORITY");
                m.put("engine.backpressure.mode", "ADAPTIVE");
                m.put("engine.backpressure.shedding", "true");
            }
            default -> throw new ConfigurationException("Unknown engine preset '" + id + "'; known: " + ALL);
        }
        return m;
    }
}
