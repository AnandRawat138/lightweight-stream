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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lwspe.application.SensorType;

/**
 * Loader for temperature-sensor series of the Numenta Anomaly Benchmark (NAB) with their
 * labelled anomaly windows.
 *
 * <p>Source: https://github.com/numenta/NAB (Lavin &amp; Ahmad, 2015; AGPL-3.0). Expected
 * layout: {@code <dir>/realKnownCause/<file>.csv} ({@code timestamp,value}) and
 * {@code <dir>/labels/combined_windows.json}. A row is labelled anomalous if it lies inside
 * one of the file's anomaly windows. Following NAB, the first 15&nbsp;% of each series is the
 * probationary period: replayed but not scored.</p>
 */
public final class NabLoader {

    /** Default temperature-sensor series used for validation. */
    public static final List<String> DEFAULT_FILES = List.of(
            "realKnownCause/machine_temperature_system_failure.csv",
            "realKnownCause/ambient_temperature_system_failure.csv");
    /** NAB probationary fraction. */
    public static final double PROBATIONARY_FRACTION = 0.15;

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter TS_FRACTION = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

    private NabLoader() {
    }

    /**
     * Loads the given NAB files that exist.
     *
     * @param dir   NAB root containing {@code realKnownCause/} and {@code labels/}
     * @param files relative file paths
     * @return datasets (missing files are skipped)
     */
    public static List<LabeledDataset> load(Path dir, List<String> files) {
        List<LabeledDataset> out = new ArrayList<>();
        Path windowsFile = dir.resolve("labels").resolve("combined_windows.json");
        if (!Files.exists(windowsFile)) {
            return out;
        }
        String json;
        try {
            json = Files.readString(windowsFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + windowsFile, e);
        }
        for (String f : files) {
            Path p = dir.resolve(f);
            if (Files.exists(p)) {
                out.add(loadFile(p, f, windowsFor(json, f)));
            }
        }
        return out;
    }

    /**
     * Extracts the windows of one file from {@code combined_windows.json}.
     *
     * @param json file content
     * @param file relative file name, e.g. {@code realKnownCause/x.csv}
     * @return list of {start, end} epoch-ms pairs
     */
    static List<long[]> windowsFor(String json, String file) {
        int k = json.indexOf("\"" + file + "\"");
        if (k < 0) {
            throw new IllegalArgumentException("No windows for " + file + " in combined_windows.json");
        }
        int open = json.indexOf('[', k);
        int depth = 0;
        int end = open;
        for (int i = open; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (ch == '[') {
                depth++;
            } else if (ch == ']') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        String block = json.substring(open, end + 1);
        Matcher m = Pattern.compile("\\[\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*]").matcher(block);
        List<long[]> windows = new ArrayList<>();
        while (m.find()) {
            windows.add(new long[] {parseTs(m.group(1)), parseTs(m.group(2))});
        }
        return windows;
    }

    private static long parseTs(String s) {
        String t = s.trim();
        LocalDateTime dt = t.contains(".") ? LocalDateTime.parse(t, TS_FRACTION) : LocalDateTime.parse(t, TS);
        return dt.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    /**
     * Parses one NAB series.
     *
     * @param file    CSV path
     * @param name    identifier
     * @param windows anomaly windows (epoch ms, inclusive)
     * @return the dataset
     */
    public static LabeledDataset loadFile(Path file, String name, List<long[]> windows) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        int n = 0;
        long[] ts = new long[lines.size()];
        double[][] vals = new double[lines.size()][1];
        boolean[] labels = new boolean[lines.size()];
        for (int i = 1; i < lines.size(); i++) {
            String l = lines.get(i).trim();
            if (l.isEmpty()) {
                continue;
            }
            int comma = l.indexOf(',');
            ts[n] = parseTs(l.substring(0, comma));
            vals[n][0] = Double.parseDouble(l.substring(comma + 1));
            for (long[] w : windows) {
                if (ts[n] >= w[0] && ts[n] <= w[1]) {
                    labels[n] = true;
                    break;
                }
            }
            n++;
        }
        long[] t2 = java.util.Arrays.copyOf(ts, n);
        double[][] v2 = java.util.Arrays.copyOf(vals, n);
        boolean[] l2 = java.util.Arrays.copyOf(labels, n);
        int train = (int) Math.floor(PROBATIONARY_FRACTION * n);
        return new LabeledDataset("NAB", name, List.of("value"), List.of(SensorType.TEMPERATURE), t2, v2, l2, train);
    }
}
