package lwspe.engine.metrics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One row of benchmark output: an ordered set of named columns. Values are stored as
 * already-formatted strings so that CSV output is locale-independent and reproducible.
 */
public final class BenchmarkResult {

    private final LinkedHashMap<String, String> columns = new LinkedHashMap<>();

    /**
     * Sets a column (replacing an existing value but keeping its position).
     *
     * @param name  column name
     * @param value value ({@code null} → empty; doubles formatted with up to 6 significant digits)
     * @return this
     */
    public BenchmarkResult put(String name, Object value) {
        columns.put(name, format(value));
        return this;
    }

    /**
     * Copies all entries of a map.
     *
     * @param values ordered values
     * @return this
     */
    public BenchmarkResult putAll(Map<String, ?> values) {
        values.forEach(this::put);
        return this;
    }

    /**
     * @param name column
     * @return value or {@code null}
     */
    public String get(String name) {
        return columns.get(name);
    }

    /**
     * @param name column
     * @return parsed double, NaN if absent or empty
     */
    public double getDouble(String name) {
        String v = columns.get(name);
        if (v == null || v.isEmpty()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** @return column names in order */
    public List<String> header() {
        return new ArrayList<>(columns.keySet());
    }

    /** @return values in column order */
    public List<String> values() {
        return new ArrayList<>(columns.values());
    }

    /** @return unmodifiable view */
    public Map<String, String> asMap() {
        return Collections.unmodifiableMap(columns);
    }

    /**
     * Rebuilds a row from header and values.
     *
     * @param header names
     * @param values values
     * @return the row
     */
    public static BenchmarkResult of(List<String> header, List<String> values) {
        BenchmarkResult r = new BenchmarkResult();
        for (int i = 0; i < header.size(); i++) {
            r.columns.put(header.get(i), i < values.size() ? values.get(i) : "");
        }
        return r;
    }

    /**
     * Formats a value for CSV.
     *
     * @param value value
     * @return string form
     */
    public static String format(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return "";
            }
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            String s = String.format(Locale.ROOT, "%.6g", d);
            if (s.contains("e") || s.contains("E")) {
                return s;
            }
            if (s.contains(".")) {
                s = s.replaceAll("0+$", "");
                if (s.endsWith(".")) {
                    s = s.substring(0, s.length() - 1);
                }
            }
            return s;
        }
        return value.toString();
    }

    @Override
    public String toString() {
        return columns.toString();
    }
}
