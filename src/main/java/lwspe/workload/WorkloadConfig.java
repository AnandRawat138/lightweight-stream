package lwspe.workload;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import lwspe.application.IoTEventGenerator;
import lwspe.engine.EventPriority;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;

/**
 * Workload parameters ({@code workload.*} keys). Kept separate from the engine
 * configuration: the engine never sees benchmark parameters.
 *
 * @param profile                 offered load over time
 * @param warmupMillis            warm-up before measurement starts (part of the profile)
 * @param seed                    random seed of the synthetic stream
 * @param devices                 number of simulated devices
 * @param payloadBytes            opaque payload per message
 * @param anomalyRate             anomaly-start probability per sample
 * @param malformedRate           malformed-message probability
 * @param priorityShares          share of devices (and load) per priority class
 * @param operatorCostIterations  synthetic CPU work per event in the transformation stage
 * @param sourceThreadsPerClass   producer threads per priority class with non-zero share
 * @param spinWait                busy-wait (instead of parking) for sub-millisecond pacing
 * @param regions                 region names
 * @param fahrenheitRegions       regions reporting °F
 * @param cyclePeriodSamples      period of the slow periodic signal component
 */
public record WorkloadConfig(RateProfile profile, long warmupMillis, long seed, int devices,
                             int payloadBytes, double anomalyRate, double malformedRate,
                             Map<EventPriority, Double> priorityShares, int operatorCostIterations,
                             int sourceThreadsPerClass, boolean spinWait, List<String> regions,
                             Set<String> fahrenheitRegions, int cyclePeriodSamples) {

    /**
     * Validates.
     *
     * @param profile                profile
     * @param warmupMillis           warm-up
     * @param seed                   seed
     * @param devices                devices
     * @param payloadBytes           payload
     * @param anomalyRate            anomaly rate
     * @param malformedRate          malformed rate
     * @param priorityShares         shares
     * @param operatorCostIterations cost
     * @param sourceThreadsPerClass  threads
     * @param spinWait               spin
     * @param regions                regions
     * @param fahrenheitRegions      °F regions
     * @param cyclePeriodSamples     period
     */
    public WorkloadConfig {
        if (devices < 1 || sourceThreadsPerClass < 1 || operatorCostIterations < 0 || warmupMillis < 0) {
            throw new ConfigurationException("invalid workload: devices>=1, sourceThreads>=1, cost>=0, warmup>=0 required");
        }
        if (warmupMillis >= profile.totalMillis()) {
            throw new ConfigurationException("workload.warmupSec must be shorter than the total profile duration");
        }
        double sum = 0;
        for (double v : priorityShares.values()) {
            if (v < 0) {
                throw new ConfigurationException("priority shares must be >= 0");
            }
            sum += v;
        }
        if (Math.abs(sum - 1.0) > 1e-6) {
            throw new ConfigurationException("workload.priorityDistribution must sum to 1 (was " + sum + ")");
        }
        priorityShares = Map.copyOf(new EnumMap<>(priorityShares));
        regions = List.copyOf(regions);
        fahrenheitRegions = Set.copyOf(fahrenheitRegions);
    }

    /**
     * Reads {@code workload.*} keys.
     *
     * <p>The offered load is either {@code workload.rateProfile} or a constant
     * {@code workload.rate} for {@code workload.warmupSec + workload.durationSec}.</p>
     *
     * @param c configuration
     * @return the workload
     */
    public static WorkloadConfig fromConfig(Config c) {
        double warmupSec = c.getDouble("workload.warmupSec", 2);
        RateProfile profile;
        String prof = c.getString("workload.rateProfile", "");
        if (!prof.isBlank()) {
            profile = RateProfile.parse(prof);
        } else {
            double rate = c.getDouble("workload.rate", 50_000);
            double durationSec = c.getDouble("workload.durationSec", 10);
            if (durationSec <= 0) {
                throw new ConfigurationException("workload.durationSec must be > 0");
            }
            profile = RateProfile.constant(rate, Math.round((warmupSec + durationSec) * 1000));
        }
        return new WorkloadConfig(profile, Math.round(warmupSec * 1000), c.getLong("workload.seed", 42),
                c.getInt("workload.devices", 1000), c.getInt("workload.payloadBytes", 0),
                c.getDouble("workload.anomalyRate", 0.002), c.getDouble("workload.malformedRate", 0.0005),
                parseShares(c.getString("workload.priorityDistribution", "NORMAL:1.0")),
                c.getInt("workload.operatorCostIterations", 0), c.getInt("workload.sourceThreadsPerClass", 1),
                c.getBoolean("workload.spinWait", true),
                c.getList("workload.regions", List.of("eu-west", "us-east", "ap-south", "eu-north")),
                Set.copyOf(c.getList("workload.fahrenheitRegions", List.of("us-east"))),
                c.getInt("workload.cyclePeriodSamples", 2000));
    }

    /**
     * Parses {@code CRITICAL:0.05,HIGH:0.15,NORMAL:0.6,LOW:0.2}.
     *
     * @param text distribution
     * @return shares per priority (absent classes = 0)
     */
    public static Map<EventPriority, Double> parseShares(String text) {
        Map<EventPriority, Double> m = new EnumMap<>(EventPriority.class);
        for (EventPriority p : EventPriority.values()) {
            m.put(p, 0.0);
        }
        for (String part : text.split(",")) {
            if (part.isBlank()) {
                continue;
            }
            String[] kv = part.split(":");
            if (kv.length != 2) {
                throw new ConfigurationException("priority distribution entry '" + part + "' must be PRIORITY:share");
            }
            try {
                m.put(EventPriority.parse(kv[0]), Double.parseDouble(kv[1].trim()));
            } catch (IllegalArgumentException e) {
                throw new ConfigurationException("invalid priority distribution entry '" + part + "'", e);
            }
        }
        return m;
    }

    /**
     * @param newProfile replacement profile
     * @param newWarmupMillis replacement warm-up
     * @return a copy with another load profile
     */
    public WorkloadConfig withProfile(RateProfile newProfile, long newWarmupMillis) {
        return new WorkloadConfig(newProfile, newWarmupMillis, seed, devices, payloadBytes, anomalyRate,
                malformedRate, priorityShares, operatorCostIterations, sourceThreadsPerClass, spinWait,
                regions, fahrenheitRegions, cyclePeriodSamples);
    }

    /**
     * @param shares replacement priority shares
     * @return a copy with another priority mix
     */
    public WorkloadConfig withShares(Map<EventPriority, Double> shares) {
        return new WorkloadConfig(profile, warmupMillis, seed, devices, payloadBytes, anomalyRate,
                malformedRate, shares, operatorCostIterations, sourceThreadsPerClass, spinWait,
                regions, fahrenheitRegions, cyclePeriodSamples);
    }

    /**
     * @param iterations replacement operator cost
     * @return a copy with another operator cost
     */
    public WorkloadConfig withOperatorCost(int iterations) {
        return new WorkloadConfig(profile, warmupMillis, seed, devices, payloadBytes, anomalyRate,
                malformedRate, priorityShares, iterations, sourceThreadsPerClass, spinWait,
                regions, fahrenheitRegions, cyclePeriodSamples);
    }

    /** @return generator settings derived from this workload */
    public IoTEventGenerator.Settings generatorSettings() {
        return new IoTEventGenerator.Settings(seed, anomalyRate, malformedRate, payloadBytes,
                cyclePeriodSamples, regions, fahrenheitRegions);
    }

    /** @return measured interval length (profile minus warm-up) */
    public long measuredMillis() {
        return profile.totalMillis() - warmupMillis;
    }

    /** @return {@code CRITICAL:0.05,...} */
    public String sharesText() {
        StringBuilder sb = new StringBuilder();
        for (EventPriority p : EventPriority.values()) {
            double v = priorityShares.getOrDefault(p, 0.0);
            if (v > 0) {
                if (sb.length() > 0) {
                    sb.append(';');
                }
                sb.append(p).append(':').append(String.format(Locale.ROOT, "%.3f", v));
            }
        }
        return sb.toString();
    }

    /** @return workload description for CSV output */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rate_profile", profile.toString());
        m.put("warmup_s", warmupMillis / 1000.0);
        m.put("measured_s", measuredMillis() / 1000.0);
        m.put("seed", seed);
        m.put("devices", devices);
        m.put("payload_bytes", payloadBytes);
        m.put("operator_cost_iter", operatorCostIterations);
        m.put("priority_mix", sharesText());
        m.put("anomaly_rate", anomalyRate);
        return m;
    }
}
