package lwspe.engine.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import lwspe.engine.backpressure.BackpressureMode;
import lwspe.engine.queue.QueueType;
import lwspe.engine.scaling.WorkerMode;

class ConfigTest {

    @Test
    void commandLineOverridesDefaults() {
        Config c = Config.load(new String[] {"--engine.workers.fixed=3", "engine.queue.type=priority", "positional"});
        assertEquals(3, c.getInt("engine.workers.fixed", 1));
        EngineConfig e = EngineConfig.fromConfig(c);
        assertEquals(3, e.workers());
        assertEquals(QueueType.PRIORITY, e.queueType());
    }

    @Test
    void typedGettersRejectMalformedValues() {
        Config c = Config.of(Map.of("a", "x1", "b", "maybe", "m", "TURBO", "l", "1,2,x"));
        ConfigurationException ex = assertThrows(ConfigurationException.class, () -> c.getInt("a", 0));
        assertTrue(ex.getMessage().contains("'a'"));
        assertThrows(ConfigurationException.class, () -> c.getBoolean("b", false));
        assertThrows(ConfigurationException.class, () -> c.getEnum("m", WorkerMode.class, WorkerMode.FIXED));
        assertThrows(ConfigurationException.class, () -> c.getIntList("l", List.of()));
        assertThrows(ConfigurationException.class, () -> c.getString("missing"));
        assertEquals(7, c.getInt("absent", 7));
        assertEquals(List.of(1, 2), Config.of(Map.of("l", "1, 2,")).getIntList("l", List.of()));
    }

    @Test
    void engineConfigValidation() {
        assertThrows(ConfigurationException.class, () -> EngineConfig.builder().workers(0).build());
        assertThrows(ConfigurationException.class, () -> EngineConfig.builder().minWorkers(4).maxWorkers(2).build());
        assertThrows(ConfigurationException.class, () -> EngineConfig.builder().queueCapacity(1).build());
        assertThrows(ConfigurationException.class,
                () -> EngineConfig.builder().lowWatermark(0.9).highWatermark(0.8).build());
        assertThrows(ConfigurationException.class,
                () -> EngineConfig.builder().highWatermark(0.99).criticalWatermark(0.9).build());
        assertThrows(ConfigurationException.class, () -> EngineConfig.builder().reservedFraction(1.0).build());
        assertThrows(ConfigurationException.class, () -> EngineConfig.builder().latencySampleEvery(-1).build());
        assertThrows(ConfigurationException.class,
                () -> EngineConfig.builder().scaleUpQueueThreshold(0.1).scaleDownQueueThreshold(0.2).build());
        EngineConfig ok = EngineConfig.builder().workerMode(WorkerMode.ADAPTIVE).minWorkers(2).maxWorkers(6)
                .backpressureMode(BackpressureMode.ADAPTIVE).build();
        assertEquals(6, ok.threadPoolSize());
        assertEquals(2, ok.initialWorkers());
        assertEquals(ok.describe(), ok.toBuilder().build().describe());
    }

    @Test
    void fromConfigReportsOffendingKey() {
        Config c = Config.of(Map.of("engine.backpressure.lowWatermark", "abc"));
        ConfigurationException ex = assertThrows(ConfigurationException.class, () -> EngineConfig.fromConfig(c));
        assertTrue(ex.getMessage().contains("engine.backpressure.lowWatermark"));
    }
}
