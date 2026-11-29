package lwspe.dataset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lwspe.application.SensorType;

class DatasetLoaderTest {

    @Test
    void parsesSkabFormat(@TempDir Path dir) throws Exception {
        Path v = Files.createDirectories(dir.resolve("valve1"));
        StringBuilder sb = new StringBuilder("datetime;Accelerometer1RMS;Accelerometer2RMS;Current;Pressure;"
                + "Temperature;Thermocouple;Voltage;Volume Flow RateRMS;anomaly;changepoint\n");
        for (int i = 0; i < 10; i++) {
            sb.append(String.format("2020-03-09 10:14:%02d;0.02;0.04;1.3;0.05;79.3;26.0;233.0;32.0;%s;0.0%n",
                    i, i >= 7 ? "1.0" : "0.0"));
        }
        Files.writeString(v.resolve("0.csv"), sb.toString());
        List<LabeledDataset> ds = SkabLoader.load(dir, 4);
        assertEquals(1, ds.size());
        LabeledDataset d = ds.get(0);
        assertEquals("valve1/0", d.name());
        assertEquals(8, d.channels().size());
        assertEquals(SensorType.VIBRATION, d.types().get(0));
        assertEquals(SensorType.PRESSURE, d.types().get(3));
        assertEquals(SensorType.TEMPERATURE, d.types().get(5));
        assertEquals(10, d.rows());
        assertEquals(4, d.trainRows());
        assertEquals(3, d.anomalousEvalRows());
        assertEquals(79.3, d.values()[2][4], 1e-9);
        assertEquals(1000, d.timestamps()[1] - d.timestamps()[0]);
        double[] st = d.trainStats(0);
        assertEquals(0.02, st[0], 1e-12);
        assertEquals(0.0, st[1], 1e-12);
    }

    @Test
    void parsesNabWindows(@TempDir Path dir) throws Exception {
        Path rk = Files.createDirectories(dir.resolve("realKnownCause"));
        Path labels = Files.createDirectories(dir.resolve("labels"));
        StringBuilder sb = new StringBuilder("timestamp,value\n");
        for (int i = 0; i < 20; i++) {
            sb.append(String.format("2013-12-02 21:%02d:00,%d%n", i, 50 + i));
        }
        Files.writeString(rk.resolve("t.csv"), sb.toString());
        Files.writeString(labels.resolve("combined_windows.json"), "{\n \"realKnownCause/other.csv\": [],\n"
                + " \"realKnownCause/t.csv\": [\n  [\n   \"2013-12-02 21:10:00.000000\",\n   \"2013-12-02 21:12:00.000000\"\n  ]\n ]\n}");
        List<LabeledDataset> ds = NabLoader.load(dir, List.of("realKnownCause/t.csv", "realKnownCause/missing.csv"));
        assertEquals(1, ds.size());
        LabeledDataset d = ds.get(0);
        assertEquals(20, d.rows());
        assertEquals(3, d.trainRows(), "15 % probationary period");
        assertFalse(d.labels()[9]);
        assertTrue(d.labels()[10] && d.labels()[11] && d.labels()[12]);
        assertFalse(d.labels()[13]);
    }

    @Test
    void segmentStatistics() {
        boolean[] labels = {false, false, true, true, true, false, false, true, true, false, false};
        double[][] v = new double[labels.length][1];
        long[] ts = new long[labels.length];
        LabeledDataset d = new LabeledDataset("X", "x", List.of("c"), List.of(SensorType.FLOW), ts, v, labels, 1);
        AtomicIntegerArray p = new AtomicIntegerArray(new int[] {0, 0, 0, 1, 0, 1, 1, 0, 0, 0, 1});
        DatasetBenchmark.Segments s = DatasetBenchmark.segments(d, p);
        assertEquals(2, s.segments);
        assertEquals(1, s.detected);
        assertEquals(1, s.delaySum);
        assertEquals(2, s.falseAlarmRuns);
        assertArrayEquals(new long[] {2, 1}, new long[] {s.segments, s.detected});
    }
}
