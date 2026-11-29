package lwspe.benchmark;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import lwspe.engine.metrics.BenchmarkResult;

/**
 * Appends {@link BenchmarkResult} rows to CSV files (RFC&nbsp;4180 quoting). A header is
 * written for new files. If an existing file has a different header (schema change), it is
 * renamed with a timestamp suffix instead of being mixed with incompatible rows.
 */
public final class CsvWriter {

    private static final Logger LOG = Logger.getLogger(CsvWriter.class.getName());

    private CsvWriter() {
    }

    /**
     * Appends one row.
     *
     * @param file target file
     * @param row  the row
     */
    public static synchronized void append(Path file, BenchmarkResult row) {
        appendRows(file, row.header(), List.of(row.values()));
    }

    /**
     * Appends rows sharing one header.
     *
     * @param file   target file
     * @param header column names
     * @param rows   rows (values in header order)
     */
    public static synchronized void appendRows(Path file, List<String> header, List<List<String>> rows) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String headerLine = line(header);
            boolean writeHeader = true;
            if (Files.exists(file) && Files.size(file) > 0) {
                String existing;
                try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    existing = r.readLine();
                }
                if (headerLine.equals(existing)) {
                    writeHeader = false;
                } else {
                    String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
                    Path backup = file.resolveSibling(file.getFileName() + "." + stamp + ".bak");
                    Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
                    LOG.warning("CSV schema of " + file + " changed; previous file moved to " + backup);
                }
            }
            try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                if (writeHeader) {
                    w.write(headerLine);
                    w.newLine();
                }
                for (List<String> row : rows) {
                    w.write(line(row));
                    w.newLine();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    /**
     * Reads a CSV file written by this class.
     *
     * @param file file
     * @return rows (empty if the file does not exist)
     */
    public static List<BenchmarkResult> read(Path file) {
        List<BenchmarkResult> out = new ArrayList<>();
        if (!Files.exists(file)) {
            return out;
        }
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String h = r.readLine();
            if (h == null) {
                return out;
            }
            List<String> header = parseLine(h);
            String l;
            while ((l = r.readLine()) != null) {
                if (!l.isEmpty()) {
                    out.add(BenchmarkResult.of(header, parseLine(l)));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        return out;
    }

    static String line(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escape(values.get(i)));
        }
        return sb.toString();
    }

    static String escape(String v) {
        if (v == null) {
            return "";
        }
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
            return '"' + v.replace("\"", "\"\"") + '"';
        }
        return v;
    }

    static List<String> parseLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }
}
