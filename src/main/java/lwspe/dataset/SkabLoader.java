package lwspe.dataset;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import lwspe.application.SensorType;

/**
 * Loader for the Skoltech Anomaly Benchmark (SKAB), an industrial IoT testbed (water
 * circulation system) with vibration, pressure, temperature, current, voltage and flow
 * sensors sampled at 1&nbsp;Hz and point-wise anomaly labels.
 *
 * <p>Source: https://github.com/waico/SKAB (Katser &amp; Kozitsin, 2020; GPL-3.0). Files are
 * expected under {@code <dir>/{valve1,valve2,other}/*.csv} in the original format
 * ({@code ;}-separated, columns {@code datetime;Accelerometer1RMS;Accelerometer2RMS;Current;
 * Pressure;Temperature;Thermocouple;Voltage;Volume Flow RateRMS;anomaly;changepoint}).
 * The {@code anomaly-free} recording is not used for evaluation.</p>
 *
 * <p>Following the SKAB evaluation convention, the first {@code trainRows} (default 400)
 * rows of each experiment are treated as the normal training part; they are replayed
 * (to warm up stateful detectors) but not scored.</p>
 */
public final class SkabLoader {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<String> SUBSETS = List.of("valve1", "valve2", "other");

    private SkabLoader() {
    }

    /**
     * @param channel SKAB column name
     * @return mapped sensor type
     */
    static SensorType typeOf(String channel) {
        String c = channel.toLowerCase(java.util.Locale.ROOT);
        if (c.startsWith("accelerometer")) {
            return SensorType.VIBRATION;
        }
        if (c.equals("pressure")) {
            return SensorType.PRESSURE;
        }
        if (c.equals("temperature") || c.equals("thermocouple")) {
            return SensorType.TEMPERATURE;
        }
        if (c.equals("current")) {
            return SensorType.CURRENT;
        }
        if (c.equals("voltage")) {
            return SensorType.VOLTAGE;
        }
        return SensorType.FLOW;
    }

    /**
     * Loads all experiments.
     *
     * @param dir       SKAB {@code data} directory
     * @param trainRows leading rows per file excluded from scoring
     * @return experiments sorted by subset and file number (empty if the directory is missing)
     */
    public static List<LabeledDataset> load(Path dir, int trainRows) {
        List<LabeledDataset> out = new ArrayList<>();
        for (String subset : SUBSETS) {
            Path d = dir.resolve(subset);
            if (!Files.isDirectory(d)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> s = Files.list(d)) {
                files = s.filter(p -> p.toString().endsWith(".csv"))
                        .sorted(Comparator.comparingInt(SkabLoader::fileNumber)).toList();
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot list " + d, e);
            }
            for (Path f : files) {
                out.add(loadFile(f, subset + "/" + f.getFileName().toString().replace(".csv", ""), trainRows));
            }
        }
        return out;
    }

    private static int fileNumber(Path p) {
        String n = p.getFileName().toString().replace(".csv", "");
        try {
            return Integer.parseInt(n);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * Parses one SKAB file.
     *
     * @param file      CSV file
     * @param name      experiment identifier
     * @param trainRows training rows
     * @return the dataset
     */
    public static LabeledDataset loadFile(Path file, String name, int trainRows) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        if (lines.size() < 2) {
            throw new IllegalArgumentException("Empty SKAB file " + file);
        }
        String[] header = lines.get(0).split(";");
        int anomalyCol = Arrays.asList(header).indexOf("anomaly");
        if (!header[0].equals("datetime") || anomalyCol < 0) {
            throw new IllegalArgumentException("Unexpected SKAB header in " + file + ": " + lines.get(0));
        }
        List<String> channels = new ArrayList<>();
        List<SensorType> types = new ArrayList<>();
        for (int c = 1; c < anomalyCol; c++) {
            channels.add(header[c]);
            types.add(typeOf(header[c]));
        }
        int n = lines.size() - 1;
        long[] ts = new long[n];
        double[][] vals = new double[n][channels.size()];
        boolean[] labels = new boolean[n];
        int row = 0;
        for (int i = 1; i < lines.size(); i++) {
            String l = lines.get(i);
            if (l.isBlank()) {
                continue;
            }
            String[] p = l.split(";");
            ts[row] = LocalDateTime.parse(p[0].trim(), TS).toInstant(ZoneOffset.UTC).toEpochMilli();
            for (int c = 0; c < channels.size(); c++) {
                vals[row][c] = Double.parseDouble(p[c + 1]);
            }
            labels[row] = Double.parseDouble(p[anomalyCol]) > 0.5;
            row++;
        }
        if (row != n) {
            ts = Arrays.copyOf(ts, row);
            vals = Arrays.copyOf(vals, row);
            labels = Arrays.copyOf(labels, row);
        }
        return new LabeledDataset("SKAB", name, channels, types, ts, vals, labels, Math.min(trainRows, row - 1));
    }
}
