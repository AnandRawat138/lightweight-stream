package lwspe.engine.config;

import java.util.LinkedHashMap;
import java.util.Map;

import lwspe.engine.ErrorPolicy;
import lwspe.engine.backpressure.BackpressureMode;
import lwspe.engine.queue.OverflowPolicy;
import lwspe.engine.queue.QueueType;
import lwspe.engine.scaling.WorkerMode;

/**
 * Immutable, validated configuration of a {@link lwspe.engine.StreamProcessor}.
 *
 * <p>Create with {@link #builder()} or {@link #fromConfig(Config)}; {@link Builder#build()}
 * validates all parameters and throws {@link ConfigurationException} on inconsistencies.
 * No benchmark parameter is hard-coded in the engine: everything is supplied here.</p>
 */
public final class EngineConfig {

    private final String name;
    // workers
    private final WorkerMode workerMode;
    private final int workers;
    private final int minWorkers;
    private final int maxWorkers;
    private final double scaleUpQueueThreshold;
    private final double scaleDownQueueThreshold;
    private final double targetUtilization;
    private final long scalingIntervalMs;
    private final long scalingCooldownMs;
    private final int scalingSustainTicks;
    private final int scaleUpStep;
    // queue
    private final QueueType queueType;
    private final int queueCapacity;
    private final long agingMs;
    private final int agingServiceInterval;
    private final double reservedFraction;
    private final OverflowPolicy overflowPolicy;
    // backpressure
    private final BackpressureMode backpressureMode;
    private final double lowWatermark;
    private final double highWatermark;
    private final double criticalWatermark;
    private final boolean sheddingEnabled;
    private final long predictionHorizonMs;
    private final long targetDelayMs;
    private final double throttleGain;
    private final double minThrottleFactor;
    private final int deescalateTicks;
    // execution
    private final long controlIntervalMs;
    private final long smoothingMs;
    private final int batchSize;
    private final long pollTimeoutMs;
    // metrics
    private final int latencySampleEvery;
    private final long timeSeriesIntervalMs;
    private final int timeSeriesMaxSamples;
    // errors & shutdown
    private final ErrorPolicy errorPolicy;
    private final int deadLetterCapacity;
    private final boolean drainOnShutdown;
    private final long shutdownTimeoutMs;

    private EngineConfig(Builder b) {
        this.name = b.name;
        this.workerMode = b.workerMode;
        this.workers = b.workers;
        this.minWorkers = b.minWorkers;
        this.maxWorkers = b.maxWorkers;
        this.scaleUpQueueThreshold = b.scaleUpQueueThreshold;
        this.scaleDownQueueThreshold = b.scaleDownQueueThreshold;
        this.targetUtilization = b.targetUtilization;
        this.scalingIntervalMs = b.scalingIntervalMs;
        this.scalingCooldownMs = b.scalingCooldownMs;
        this.scalingSustainTicks = b.scalingSustainTicks;
        this.scaleUpStep = b.scaleUpStep;
        this.queueType = b.queueType;
        this.queueCapacity = b.queueCapacity;
        this.agingMs = b.agingMs;
        this.agingServiceInterval = b.agingServiceInterval;
        this.reservedFraction = b.reservedFraction;
        this.overflowPolicy = b.overflowPolicy;
        this.backpressureMode = b.backpressureMode;
        this.lowWatermark = b.lowWatermark;
        this.highWatermark = b.highWatermark;
        this.criticalWatermark = b.criticalWatermark;
        this.sheddingEnabled = b.sheddingEnabled;
        this.predictionHorizonMs = b.predictionHorizonMs;
        this.targetDelayMs = b.targetDelayMs;
        this.throttleGain = b.throttleGain;
        this.minThrottleFactor = b.minThrottleFactor;
        this.deescalateTicks = b.deescalateTicks;
        this.controlIntervalMs = b.controlIntervalMs;
        this.smoothingMs = b.smoothingMs;
        this.batchSize = b.batchSize;
        this.pollTimeoutMs = b.pollTimeoutMs;
        this.latencySampleEvery = b.latencySampleEvery;
        this.timeSeriesIntervalMs = b.timeSeriesIntervalMs;
        this.timeSeriesMaxSamples = b.timeSeriesMaxSamples;
        this.errorPolicy = b.errorPolicy;
        this.deadLetterCapacity = b.deadLetterCapacity;
        this.drainOnShutdown = b.drainOnShutdown;
        this.shutdownTimeoutMs = b.shutdownTimeoutMs;
    }

    /** @return a builder with documented defaults */
    public static Builder builder() {
        return new Builder();
    }

    /** @return a builder initialised with this configuration's values */
    public Builder toBuilder() {
        Builder b = new Builder();
        b.name = name;
        b.workerMode = workerMode;
        b.workers = workers;
        b.minWorkers = minWorkers;
        b.maxWorkers = maxWorkers;
        b.scaleUpQueueThreshold = scaleUpQueueThreshold;
        b.scaleDownQueueThreshold = scaleDownQueueThreshold;
        b.targetUtilization = targetUtilization;
        b.scalingIntervalMs = scalingIntervalMs;
        b.scalingCooldownMs = scalingCooldownMs;
        b.scalingSustainTicks = scalingSustainTicks;
        b.scaleUpStep = scaleUpStep;
        b.queueType = queueType;
        b.queueCapacity = queueCapacity;
        b.agingMs = agingMs;
        b.agingServiceInterval = agingServiceInterval;
        b.reservedFraction = reservedFraction;
        b.overflowPolicy = overflowPolicy;
        b.backpressureMode = backpressureMode;
        b.lowWatermark = lowWatermark;
        b.highWatermark = highWatermark;
        b.criticalWatermark = criticalWatermark;
        b.sheddingEnabled = sheddingEnabled;
        b.predictionHorizonMs = predictionHorizonMs;
        b.targetDelayMs = targetDelayMs;
        b.throttleGain = throttleGain;
        b.minThrottleFactor = minThrottleFactor;
        b.deescalateTicks = deescalateTicks;
        b.controlIntervalMs = controlIntervalMs;
        b.smoothingMs = smoothingMs;
        b.batchSize = batchSize;
        b.pollTimeoutMs = pollTimeoutMs;
        b.latencySampleEvery = latencySampleEvery;
        b.timeSeriesIntervalMs = timeSeriesIntervalMs;
        b.timeSeriesMaxSamples = timeSeriesMaxSamples;
        b.errorPolicy = errorPolicy;
        b.deadLetterCapacity = deadLetterCapacity;
        b.drainOnShutdown = drainOnShutdown;
        b.shutdownTimeoutMs = shutdownTimeoutMs;
        return b;
    }

    /**
     * Reads all {@code engine.*} keys; absent keys keep the builder defaults.
     *
     * @param c configuration
     * @return validated engine configuration
     */
    public static EngineConfig fromConfig(Config c) {
        Builder d = new Builder();
        Builder b = new Builder();
        b.name = c.getString("engine.name", d.name);
        b.workerMode = c.getEnum("engine.workers.mode", WorkerMode.class, d.workerMode);
        b.workers = c.getInt("engine.workers.fixed", d.workers);
        b.minWorkers = c.getInt("engine.workers.min", d.minWorkers);
        b.maxWorkers = c.getInt("engine.workers.max", d.maxWorkers);
        b.scaleUpQueueThreshold = c.getDouble("engine.scaling.upQueueThreshold", d.scaleUpQueueThreshold);
        b.scaleDownQueueThreshold = c.getDouble("engine.scaling.downQueueThreshold", d.scaleDownQueueThreshold);
        b.targetUtilization = c.getDouble("engine.scaling.targetUtilization", d.targetUtilization);
        b.scalingIntervalMs = c.getLong("engine.scaling.intervalMs", d.scalingIntervalMs);
        b.scalingCooldownMs = c.getLong("engine.scaling.cooldownMs", d.scalingCooldownMs);
        b.scalingSustainTicks = c.getInt("engine.scaling.sustainTicks", d.scalingSustainTicks);
        b.scaleUpStep = c.getInt("engine.scaling.upStep", d.scaleUpStep);
        b.queueType = c.getEnum("engine.queue.type", QueueType.class, d.queueType);
        b.queueCapacity = c.getInt("engine.queue.capacity", d.queueCapacity);
        b.agingMs = c.getLong("engine.queue.agingMs", d.agingMs);
        b.agingServiceInterval = c.getInt("engine.queue.agingServiceInterval", d.agingServiceInterval);
        b.reservedFraction = c.getDouble("engine.queue.reservedFraction", d.reservedFraction);
        b.overflowPolicy = c.getEnum("engine.queue.overflow", OverflowPolicy.class, d.overflowPolicy);
        b.backpressureMode = c.getEnum("engine.backpressure.mode", BackpressureMode.class, d.backpressureMode);
        b.lowWatermark = c.getDouble("engine.backpressure.lowWatermark", d.lowWatermark);
        b.highWatermark = c.getDouble("engine.backpressure.highWatermark", d.highWatermark);
        b.criticalWatermark = c.getDouble("engine.backpressure.criticalWatermark", d.criticalWatermark);
        b.sheddingEnabled = c.getBoolean("engine.backpressure.shedding", d.sheddingEnabled);
        b.predictionHorizonMs = c.getLong("engine.backpressure.horizonMs", d.predictionHorizonMs);
        b.targetDelayMs = c.getLong("engine.backpressure.targetDelayMs", d.targetDelayMs);
        b.throttleGain = c.getDouble("engine.backpressure.throttleGain", d.throttleGain);
        b.minThrottleFactor = c.getDouble("engine.backpressure.minThrottleFactor", d.minThrottleFactor);
        b.deescalateTicks = c.getInt("engine.backpressure.deescalateTicks", d.deescalateTicks);
        b.controlIntervalMs = c.getLong("engine.control.intervalMs", d.controlIntervalMs);
        b.smoothingMs = c.getLong("engine.control.smoothingMs", d.smoothingMs);
        b.batchSize = c.getInt("engine.batchSize", d.batchSize);
        b.pollTimeoutMs = c.getLong("engine.pollTimeoutMs", d.pollTimeoutMs);
        b.latencySampleEvery = c.getInt("engine.metrics.latencySampleEvery", d.latencySampleEvery);
        b.timeSeriesIntervalMs = c.getLong("engine.metrics.timeSeriesIntervalMs", d.timeSeriesIntervalMs);
        b.timeSeriesMaxSamples = c.getInt("engine.metrics.timeSeriesMaxSamples", d.timeSeriesMaxSamples);
        b.errorPolicy = c.getEnum("engine.errors.policy", ErrorPolicy.class, d.errorPolicy);
        b.deadLetterCapacity = c.getInt("engine.errors.deadLetterCapacity", d.deadLetterCapacity);
        b.drainOnShutdown = c.getBoolean("engine.shutdown.drain", d.drainOnShutdown);
        b.shutdownTimeoutMs = c.getLong("engine.shutdown.timeoutMs", d.shutdownTimeoutMs);
        return b.build();
    }

    /** @return the configuration as ordered key/value pairs (for CSV/documentation) */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("worker_mode", workerMode);
        m.put("workers_fixed", workers);
        m.put("workers_min", minWorkers);
        m.put("workers_max", maxWorkers);
        m.put("queue_type", queueType);
        m.put("queue_capacity", queueCapacity);
        m.put("overflow", overflowPolicy);
        m.put("bp_mode", backpressureMode);
        m.put("bp_low", lowWatermark);
        m.put("bp_high", highWatermark);
        m.put("bp_critical", criticalWatermark);
        m.put("bp_target_delay_ms", targetDelayMs);
        m.put("shedding", sheddingEnabled);
        m.put("aging_ms", agingMs);
        m.put("batch_size", batchSize);
        m.put("latency_sample_every", latencySampleEvery);
        return m;
    }

    // ----------------------------------------------------------------------------- getters

    /** @return engine instance name (used in thread names and logs) */
    public String name() { return name; }
    /** @return worker pool sizing strategy */
    public WorkerMode workerMode() { return workerMode; }
    /** @return worker count in FIXED mode */
    public int workers() { return workers; }
    /** @return lower bound of active workers in ADAPTIVE mode */
    public int minWorkers() { return minWorkers; }
    /** @return upper bound of active workers in ADAPTIVE mode */
    public int maxWorkers() { return maxWorkers; }
    /** @return queue utilisation above which the scaler considers scaling up */
    public double scaleUpQueueThreshold() { return scaleUpQueueThreshold; }
    /** @return queue utilisation below which the scaler considers scaling down */
    public double scaleDownQueueThreshold() { return scaleDownQueueThreshold; }
    /** @return per-worker busy fraction the scaler aims for */
    public double targetUtilization() { return targetUtilization; }
    /** @return period of scaling decisions */
    public long scalingIntervalMs() { return scalingIntervalMs; }
    /** @return minimum time between two scaling actions */
    public long scalingCooldownMs() { return scalingCooldownMs; }
    /** @return consecutive scaling ticks a condition must hold */
    public int scalingSustainTicks() { return scalingSustainTicks; }
    /** @return minimum number of workers added per scale-up */
    public int scaleUpStep() { return scaleUpStep; }
    /** @return ingress queue discipline */
    public QueueType queueType() { return queueType; }
    /** @return total queue capacity (events) */
    public int queueCapacity() { return queueCapacity; }
    /** @return waiting time after which a lower-priority head event is served first */
    public long agingMs() { return agingMs; }
    /** @return every n-th dequeue may serve an aged lower-priority event (anti-starvation share = 1/n) */
    public int agingServiceInterval() { return agingServiceInterval; }
    /** @return fraction of capacity reserved for CRITICAL/HIGH events (PRIORITY queue only) */
    public double reservedFraction() { return reservedFraction; }
    /** @return behaviour when the queue is physically full */
    public OverflowPolicy overflowPolicy() { return overflowPolicy; }
    /** @return ingestion regulation strategy */
    public BackpressureMode backpressureMode() { return backpressureMode; }
    /** @return low occupancy watermark (fraction of capacity) */
    public double lowWatermark() { return lowWatermark; }
    /** @return high occupancy watermark (fraction of capacity) */
    public double highWatermark() { return highWatermark; }
    /** @return critical occupancy watermark (fraction of capacity) */
    public double criticalWatermark() { return criticalWatermark; }
    /** @return whether the adaptive controller may drop LOW/NORMAL events in CRITICAL state */
    public boolean sheddingEnabled() { return sheddingEnabled; }
    /** @return look-ahead used for predictive (growth-rate based) throttling */
    public long predictionHorizonMs() { return predictionHorizonMs; }
    /** @return queueing-delay set-point of the adaptive controller (target size = processing rate x delay) */
    public long targetDelayMs() { return targetDelayMs; }
    /** @return proportional gain of the throttle rate controller */
    public double throttleGain() { return throttleGain; }
    /** @return lower bound of throttle rate as a fraction of the processing rate */
    public double minThrottleFactor() { return minThrottleFactor; }
    /** @return consecutive calm ticks required before de-escalating one state */
    public int deescalateTicks() { return deescalateTicks; }
    /** @return period of the control loop (backpressure evaluation) */
    public long controlIntervalMs() { return controlIntervalMs; }
    /** @return time constant of the rate/utilisation estimators used by the controllers */
    public long smoothingMs() { return smoothingMs; }
    /** @return maximum events a worker drains from the queue per poll */
    public int batchSize() { return batchSize; }
    /** @return how long an idle worker waits on the queue before re-checking its state */
    public long pollTimeoutMs() { return pollTimeoutMs; }
    /** @return record latency of every n-th event (1 = all, 0 = latency disabled) */
    public int latencySampleEvery() { return latencySampleEvery; }
    /** @return period of time-series sampling */
    public long timeSeriesIntervalMs() { return timeSeriesIntervalMs; }
    /** @return bound on retained time-series samples */
    public int timeSeriesMaxSamples() { return timeSeriesMaxSamples; }
    /** @return reaction to operator exceptions */
    public ErrorPolicy errorPolicy() { return errorPolicy; }
    /** @return number of recent failed events retained */
    public int deadLetterCapacity() { return deadLetterCapacity; }
    /** @return whether shutdown processes queued events before stopping */
    public boolean drainOnShutdown() { return drainOnShutdown; }
    /** @return maximum time a graceful shutdown waits for draining */
    public long shutdownTimeoutMs() { return shutdownTimeoutMs; }

    /** @return number of worker threads that are pre-started */
    public int threadPoolSize() {
        return workerMode == WorkerMode.FIXED ? workers : maxWorkers;
    }

    /** @return initially active workers */
    public int initialWorkers() {
        return workerMode == WorkerMode.FIXED ? workers : minWorkers;
    }

    @Override
    public String toString() {
        return "EngineConfig" + describe();
    }

    /** Mutable builder with defaults; {@link #build()} validates. */
    public static final class Builder {
        private String name = "lwspe";
        private WorkerMode workerMode = WorkerMode.FIXED;
        private int workers = 4;
        private int minWorkers = 1;
        private int maxWorkers = 8;
        private double scaleUpQueueThreshold = 0.25;
        private double scaleDownQueueThreshold = 0.05;
        private double targetUtilization = 0.75;
        private long scalingIntervalMs = 50;
        private long scalingCooldownMs = 300;
        private int scalingSustainTicks = 2;
        private int scaleUpStep = 1;
        private QueueType queueType = QueueType.FIFO;
        private int queueCapacity = 65_536;
        private long agingMs = 100;
        private int agingServiceInterval = 4;
        private double reservedFraction = 0.10;
        private OverflowPolicy overflowPolicy = OverflowPolicy.BLOCK;
        private BackpressureMode backpressureMode = BackpressureMode.DISABLED;
        private double lowWatermark = 0.50;
        private double highWatermark = 0.80;
        private double criticalWatermark = 0.95;
        private boolean sheddingEnabled = false;
        private long predictionHorizonMs = 200;
        private long targetDelayMs = 50;
        private double throttleGain = 1.0;
        private double minThrottleFactor = 0.25;
        private int deescalateTicks = 5;
        private long controlIntervalMs = 10;
        private long smoothingMs = 50;
        private int batchSize = 64;
        private long pollTimeoutMs = 50;
        private int latencySampleEvery = 1;
        private long timeSeriesIntervalMs = 100;
        private int timeSeriesMaxSamples = 100_000;
        private ErrorPolicy errorPolicy = ErrorPolicy.LOG_AND_CONTINUE;
        private int deadLetterCapacity = 100;
        private boolean drainOnShutdown = true;
        private long shutdownTimeoutMs = 30_000;

        private Builder() {
        }

        /** @param v name @return this */
        public Builder name(String v) { name = v; return this; }
        /** @param v mode @return this */
        public Builder workerMode(WorkerMode v) { workerMode = v; return this; }
        /** @param v fixed worker count @return this */
        public Builder workers(int v) { workers = v; return this; }
        /** @param v min workers @return this */
        public Builder minWorkers(int v) { minWorkers = v; return this; }
        /** @param v max workers @return this */
        public Builder maxWorkers(int v) { maxWorkers = v; return this; }
        /** @param v threshold @return this */
        public Builder scaleUpQueueThreshold(double v) { scaleUpQueueThreshold = v; return this; }
        /** @param v threshold @return this */
        public Builder scaleDownQueueThreshold(double v) { scaleDownQueueThreshold = v; return this; }
        /** @param v utilisation @return this */
        public Builder targetUtilization(double v) { targetUtilization = v; return this; }
        /** @param v ms @return this */
        public Builder scalingIntervalMs(long v) { scalingIntervalMs = v; return this; }
        /** @param v ms @return this */
        public Builder scalingCooldownMs(long v) { scalingCooldownMs = v; return this; }
        /** @param v ticks @return this */
        public Builder scalingSustainTicks(int v) { scalingSustainTicks = v; return this; }
        /** @param v step @return this */
        public Builder scaleUpStep(int v) { scaleUpStep = v; return this; }
        /** @param v type @return this */
        public Builder queueType(QueueType v) { queueType = v; return this; }
        /** @param v capacity @return this */
        public Builder queueCapacity(int v) { queueCapacity = v; return this; }
        /** @param v ms @return this */
        public Builder agingMs(long v) { agingMs = v; return this; }
        /** @param v interval @return this */
        public Builder agingServiceInterval(int v) { agingServiceInterval = v; return this; }
        /** @param v fraction @return this */
        public Builder reservedFraction(double v) { reservedFraction = v; return this; }
        /** @param v policy @return this */
        public Builder overflowPolicy(OverflowPolicy v) { overflowPolicy = v; return this; }
        /** @param v mode @return this */
        public Builder backpressureMode(BackpressureMode v) { backpressureMode = v; return this; }
        /** @param v fraction @return this */
        public Builder lowWatermark(double v) { lowWatermark = v; return this; }
        /** @param v fraction @return this */
        public Builder highWatermark(double v) { highWatermark = v; return this; }
        /** @param v fraction @return this */
        public Builder criticalWatermark(double v) { criticalWatermark = v; return this; }
        /** @param v enabled @return this */
        public Builder sheddingEnabled(boolean v) { sheddingEnabled = v; return this; }
        /** @param v ms @return this */
        public Builder predictionHorizonMs(long v) { predictionHorizonMs = v; return this; }
        /** @param v ms @return this */
        public Builder targetDelayMs(long v) { targetDelayMs = v; return this; }
        /** @param v gain @return this */
        public Builder throttleGain(double v) { throttleGain = v; return this; }
        /** @param v factor @return this */
        public Builder minThrottleFactor(double v) { minThrottleFactor = v; return this; }
        /** @param v ticks @return this */
        public Builder deescalateTicks(int v) { deescalateTicks = v; return this; }
        /** @param v ms @return this */
        public Builder controlIntervalMs(long v) { controlIntervalMs = v; return this; }
        /** @param v ms @return this */
        public Builder smoothingMs(long v) { smoothingMs = v; return this; }
        /** @param v batch size @return this */
        public Builder batchSize(int v) { batchSize = v; return this; }
        /** @param v ms @return this */
        public Builder pollTimeoutMs(long v) { pollTimeoutMs = v; return this; }
        /** @param v every n-th event; 0 disables @return this */
        public Builder latencySampleEvery(int v) { latencySampleEvery = v; return this; }
        /** @param v ms @return this */
        public Builder timeSeriesIntervalMs(long v) { timeSeriesIntervalMs = v; return this; }
        /** @param v samples @return this */
        public Builder timeSeriesMaxSamples(int v) { timeSeriesMaxSamples = v; return this; }
        /** @param v policy @return this */
        public Builder errorPolicy(ErrorPolicy v) { errorPolicy = v; return this; }
        /** @param v capacity @return this */
        public Builder deadLetterCapacity(int v) { deadLetterCapacity = v; return this; }
        /** @param v drain @return this */
        public Builder drainOnShutdown(boolean v) { drainOnShutdown = v; return this; }
        /** @param v ms @return this */
        public Builder shutdownTimeoutMs(long v) { shutdownTimeoutMs = v; return this; }

        /**
         * Validates and builds.
         *
         * @return the configuration
         * @throws ConfigurationException if any parameter is invalid
         */
        public EngineConfig build() {
            require(name != null && !name.isBlank(), "engine.name must not be blank");
            require(workerMode != null && queueType != null && overflowPolicy != null
                    && backpressureMode != null && errorPolicy != null, "enum parameters must not be null");
            require(workers >= 1, "engine.workers.fixed must be >= 1 (was " + workers + ")");
            require(minWorkers >= 1, "engine.workers.min must be >= 1 (was " + minWorkers + ")");
            require(maxWorkers >= minWorkers, "engine.workers.max (" + maxWorkers
                    + ") must be >= engine.workers.min (" + minWorkers + ")");
            require(maxWorkers <= 1024 && workers <= 1024, "worker counts must be <= 1024");
            requireFraction(scaleUpQueueThreshold, "engine.scaling.upQueueThreshold");
            requireFraction(scaleDownQueueThreshold, "engine.scaling.downQueueThreshold");
            require(scaleDownQueueThreshold < scaleUpQueueThreshold,
                    "engine.scaling.downQueueThreshold must be < engine.scaling.upQueueThreshold");
            require(targetUtilization > 0 && targetUtilization <= 1, "engine.scaling.targetUtilization must be in (0,1]");
            require(scalingIntervalMs >= 1, "engine.scaling.intervalMs must be >= 1");
            require(scalingCooldownMs >= 0, "engine.scaling.cooldownMs must be >= 0");
            require(scalingSustainTicks >= 1, "engine.scaling.sustainTicks must be >= 1");
            require(scaleUpStep >= 1, "engine.scaling.upStep must be >= 1");
            require(queueCapacity >= 2, "engine.queue.capacity must be >= 2 (was " + queueCapacity + ")");
            require(agingMs >= 0, "engine.queue.agingMs must be >= 0");
            require(agingServiceInterval >= 1, "engine.queue.agingServiceInterval must be >= 1");
            require(reservedFraction >= 0 && reservedFraction < 1, "engine.queue.reservedFraction must be in [0,1)");
            requireFraction(lowWatermark, "engine.backpressure.lowWatermark");
            requireFraction(highWatermark, "engine.backpressure.highWatermark");
            requireFraction(criticalWatermark, "engine.backpressure.criticalWatermark");
            require(lowWatermark < highWatermark && highWatermark <= criticalWatermark,
                    "watermarks must satisfy low < high <= critical (were " + lowWatermark + ", "
                            + highWatermark + ", " + criticalWatermark + ")");
            require(predictionHorizonMs >= 1, "engine.backpressure.horizonMs must be >= 1");
            require(targetDelayMs >= 1, "engine.backpressure.targetDelayMs must be >= 1");
            require(throttleGain > 0, "engine.backpressure.throttleGain must be > 0");
            require(minThrottleFactor > 0 && minThrottleFactor <= 1, "engine.backpressure.minThrottleFactor must be in (0,1]");
            require(deescalateTicks >= 1, "engine.backpressure.deescalateTicks must be >= 1");
            require(controlIntervalMs >= 1, "engine.control.intervalMs must be >= 1");
            require(smoothingMs >= 1, "engine.control.smoothingMs must be >= 1");
            require(batchSize >= 1, "engine.batchSize must be >= 1");
            require(pollTimeoutMs >= 1, "engine.pollTimeoutMs must be >= 1");
            require(latencySampleEvery >= 0, "engine.metrics.latencySampleEvery must be >= 0");
            require(timeSeriesIntervalMs >= 1, "engine.metrics.timeSeriesIntervalMs must be >= 1");
            require(timeSeriesMaxSamples >= 1, "engine.metrics.timeSeriesMaxSamples must be >= 1");
            require(deadLetterCapacity >= 0, "engine.errors.deadLetterCapacity must be >= 0");
            require(shutdownTimeoutMs >= 0, "engine.shutdown.timeoutMs must be >= 0");
            return new EngineConfig(this);
        }

        private static void requireFraction(double v, String key) {
            require(v > 0 && v <= 1, key + " must be in (0,1] (was " + v + ")");
        }

        private static void require(boolean cond, String message) {
            if (!cond) {
                throw new ConfigurationException(message);
            }
        }
    }
}
