package lwspe.engine.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Immutable, typed view over layered key/value configuration.
 *
 * <p>Layers, lowest precedence first:</p>
 * <ol>
 *   <li>{@code application.properties} on the classpath (defaults shipped with the jar)</li>
 *   <li>an optional external file given by {@code --config=path}</li>
 *   <li>command-line overrides {@code --key=value} (or {@code key=value})</li>
 * </ol>
 * <p>All typed getters throw {@link ConfigurationException} naming the key on failure, so
 * invalid configuration is never silently replaced by a default.</p>
 */
public final class Config {

    /** Classpath resource holding default values. */
    public static final String DEFAULT_RESOURCE = "/application.properties";

    private final Map<String, String> values;

    private Config(Map<String, String> values) {
        this.values = Collections.unmodifiableMap(new TreeMap<>(values));
    }

    /**
     * Creates a config from explicit values only (no defaults); mainly for tests.
     *
     * @param values key/value pairs
     * @return the config
     */
    public static Config of(Map<String, String> values) {
        return new Config(values);
    }

    /**
     * Loads defaults, optional external file and command-line overrides.
     *
     * @param args command-line arguments; {@code --config=path} selects an external file and
     *             {@code --key=value} entries override individual keys. Arguments without
     *             {@code '='} are ignored here (they are positional arguments).
     * @return the merged config
     * @throws ConfigurationException if a file cannot be read
     */
    public static Config load(String[] args) {
        Map<String, String> merged = new TreeMap<>();
        try (InputStream in = Config.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in != null) {
                Properties p = new Properties();
                p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
                p.forEach((k, v) -> merged.put(k.toString().trim(), v.toString().trim()));
            }
        } catch (IOException e) {
            throw new ConfigurationException("Cannot read classpath " + DEFAULT_RESOURCE, e);
        }
        Map<String, String> cli = parseArgs(args);
        String external = cli.remove("config");
        if (external != null) {
            Path path = Path.of(external);
            try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                Properties p = new Properties();
                p.load(r);
                p.forEach((k, v) -> merged.put(k.toString().trim(), v.toString().trim()));
            } catch (IOException e) {
                throw new ConfigurationException("Cannot read config file " + path.toAbsolutePath(), e);
            }
        }
        merged.putAll(cli);
        return new Config(merged);
    }

    /**
     * Extracts {@code key=value} pairs from command-line arguments.
     *
     * @param args arguments
     * @return mutable map of overrides
     */
    public static Map<String, String> parseArgs(String[] args) {
        Map<String, String> out = new TreeMap<>();
        if (args == null) {
            return out;
        }
        for (String a : args) {
            String s = a.startsWith("--") ? a.substring(2) : a;
            int eq = s.indexOf('=');
            if (eq > 0) {
                out.put(s.substring(0, eq).trim(), s.substring(eq + 1).trim());
            }
        }
        return out;
    }

    /**
     * Returns a copy with additional overrides applied.
     *
     * @param overrides key/value pairs taking precedence
     * @return a new config
     */
    public Config with(Map<String, String> overrides) {
        Map<String, String> m = new TreeMap<>(values);
        m.putAll(overrides);
        return new Config(m);
    }

    /**
     * Returns a copy with one override applied.
     *
     * @param key   key
     * @param value value
     * @return a new config
     */
    public Config with(String key, Object value) {
        Map<String, String> m = new TreeMap<>(values);
        m.put(key, String.valueOf(value));
        return new Config(m);
    }

    /** @return all key/value pairs (sorted, unmodifiable) */
    public Map<String, String> asMap() {
        return values;
    }

    /**
     * @param key key
     * @return whether the key is present
     */
    public boolean has(String key) {
        return values.containsKey(key);
    }

    /**
     * @param key key
     * @return the value
     * @throws ConfigurationException if absent
     */
    public String getString(String key) {
        String v = values.get(key);
        if (v == null) {
            throw new ConfigurationException("Missing required configuration key '" + key + "'");
        }
        return v;
    }

    /**
     * @param key key
     * @param def default when absent
     * @return the value or default
     */
    public String getString(String key, String def) {
        return values.getOrDefault(key, def);
    }

    /**
     * @param key key
     * @param def default when absent
     * @return parsed int
     */
    public int getInt(String key, int def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim().replace("_", ""));
        } catch (NumberFormatException e) {
            throw new ConfigurationException("Key '" + key + "' must be an integer but was '" + v + "'", e);
        }
    }

    /**
     * @param key key
     * @param def default when absent
     * @return parsed long
     */
    public long getLong(String key, long def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(v.trim().replace("_", ""));
        } catch (NumberFormatException e) {
            throw new ConfigurationException("Key '" + key + "' must be a long but was '" + v + "'", e);
        }
    }

    /**
     * @param key key
     * @param def default when absent
     * @return parsed double
     */
    public double getDouble(String key, double def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            throw new ConfigurationException("Key '" + key + "' must be a number but was '" + v + "'", e);
        }
    }

    /**
     * @param key key
     * @param def default when absent
     * @return parsed boolean ({@code true/false/yes/no/1/0})
     */
    public boolean getBoolean(String key, boolean def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true": case "yes": case "1": case "on":
                return true;
            case "false": case "no": case "0": case "off":
                return false;
            default:
                throw new ConfigurationException("Key '" + key + "' must be a boolean but was '" + v + "'");
        }
    }

    /**
     * @param key  key
     * @param type enum class
     * @param def  default when absent
     * @param <E>  enum type
     * @return parsed enum constant (case-insensitive)
     */
    public <E extends Enum<E>> E getEnum(String key, Class<E> type, E def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Enum.valueOf(type, v.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("Key '" + key + "' must be one of "
                    + java.util.Arrays.toString(type.getEnumConstants()) + " but was '" + v + "'", e);
        }
    }

    /**
     * @param key key
     * @param def default when absent
     * @return comma-separated list (trimmed, empty entries removed)
     */
    public List<String> getList(String key, List<String> def) {
        String v = values.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        List<String> out = new ArrayList<>();
        for (String s : v.split(",")) {
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    /**
     * @param key key
     * @param def default when absent
     * @return comma-separated list of integers
     */
    public List<Integer> getIntList(String key, List<Integer> def) {
        List<String> raw = getList(key, null);
        if (raw == null) {
            return def;
        }
        List<Integer> out = new ArrayList<>();
        for (String s : raw) {
            try {
                out.add(Integer.parseInt(s.replace("_", "")));
            } catch (NumberFormatException e) {
                throw new ConfigurationException("Key '" + key + "' must be a list of integers but contained '" + s + "'", e);
            }
        }
        return out;
    }

    /**
     * @param key key
     * @param def default when absent
     * @return comma-separated list of doubles
     */
    public List<Double> getDoubleList(String key, List<Double> def) {
        List<String> raw = getList(key, null);
        if (raw == null) {
            return def;
        }
        List<Double> out = new ArrayList<>();
        for (String s : raw) {
            try {
                out.add(Double.parseDouble(s));
            } catch (NumberFormatException e) {
                throw new ConfigurationException("Key '" + key + "' must be a list of numbers but contained '" + s + "'", e);
            }
        }
        return out;
    }
}
