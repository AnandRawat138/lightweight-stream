package lwspe.workload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lwspe.benchmark.CsvWriter;
import lwspe.benchmark.EnginePresets;
import lwspe.engine.EventPriority;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.BenchmarkResult;

class WorkloadAndOutputTest {

    @Test
    void rateProfileParsingAndDerivedValues() {
        RateProfile p = RateProfile.parse("1000x2s, 5000x0.5s,0x1s");
        assertEquals(3, p.phases().size());
        assertEquals(3500, p.totalMillis());
        assertEquals(2000 + 2500, p.expectedEvents(), 1e-9);
        assertEquals(RateProfile.parse(p.toString()), p);
        assertEquals(2000, p.scaled(2).phases().get(0).ratePerSecond(), 1e-9);
        assertThrows(ConfigurationException.class, () -> RateProfile.parse("1000@2s"));
        assertThrows(ConfigurationException.class, () -> RateProfile.parse("abcx2s"));
        assertThrows(ConfigurationException.class, () -> RateProfile.parse(""));
    }

    @Test
    void workloadConfigValidatesShares() {
        Map<EventPriority, Double> s = WorkloadConfig.parseShares("critical:0.1,LOW:0.9");
        assertEquals(0.1, s.get(EventPriority.CRITICAL), 1e-9);
        assertEquals(0.0, s.get(EventPriority.HIGH), 1e-9);
        assertThrows(ConfigurationException.class, () -> WorkloadConfig.fromConfig(Config.of(Map.of(
                "workload.priorityDistribution", "NORMAL:0.5"))));
        assertThrows(ConfigurationException.class, () -> WorkloadConfig.fromConfig(Config.of(Map.of(
                "workload.warmupSec", "20", "workload.durationSec", "0"))));
        WorkloadConfig w = WorkloadConfig.fromConfig(Config.of(Map.of(
                "workload.rate", "100", "workload.warmupSec", "1", "workload.durationSec", "2")));
        assertEquals(3000, w.profile().totalMillis());
        assertEquals(2000, w.measuredMillis());
    }

    @Test
    void syntheticWorkIsDeterministic() {
        assertEquals(SyntheticWork.burn(1000, 5), SyntheticWork.burn(1000, 5));
        assertEquals(5, SyntheticWork.burn(0, 5));
    }

    @Test
    void benchmarkResultFormattingIsLocaleIndependent() {
        BenchmarkResult r = new BenchmarkResult().put("a", 1.0).put("b", 0.123456789).put("c", Double.NaN)
                .put("d", "x,y").put("e", 12345678.9).put("f", null);
        assertEquals("1", r.get("a"));
        assertEquals("0.123457", r.get("b"));
        assertEquals("", r.get("c"));
        assertEquals("1.23457e+07", r.get("e"));
        assertEquals(List.of("a", "b", "c", "d", "e", "f"), r.header());
    }

    @Test
    void csvRoundTripAndSchemaChange(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("out.csv");
        CsvWriter.append(f, new BenchmarkResult().put("x", 1).put("y", "a \"q\", b"));
        CsvWriter.append(f, new BenchmarkResult().put("x", 2).put("y", "plain"));
        List<BenchmarkResult> rows = CsvWriter.read(f);
        assertEquals(2, rows.size());
        assertEquals("a \"q\", b", rows.get(0).get("y"));
        assertEquals(2.0, rows.get(1).getDouble("x"), 0);
        CsvWriter.append(f, new BenchmarkResult().put("z", 3));
        assertEquals(1, CsvWriter.read(f).size(), "new schema starts a new file");
        try (var s = Files.list(dir)) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().endsWith(".bak")));
        }
    }

    @Test
    void presetsProduceValidEngineConfigs() {
        for (String id : EnginePresets.ALL) {
            EngineConfig c = EngineConfig.fromConfig(Config.of(EnginePresets.of(id, 4)));
            assertTrue(c.threadPoolSize() >= 1, id);
        }
        assertEquals(1, EngineConfig.fromConfig(Config.of(EnginePresets.of("A_base", 8))).workers());
        assertThrows(ConfigurationException.class, () -> EnginePresets.of("Z", 4));
    }
}
