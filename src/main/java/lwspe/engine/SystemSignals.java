package lwspe.engine;

/**
 * Measured state of the engine at one control-loop tick, consumed by the backpressure and
 * scaling controllers. Rates are exponentially smoothed by the control loop.
 *
 * @param nowNanos          sample time ({@link System#nanoTime()})
 * @param queueSize         events in the queue
 * @param queueCapacity     queue capacity
 * @param queueGrowthRate   smoothed d(queueSize)/dt in events/s (negative when draining)
 * @param arrivalRate       smoothed offered events/s (attempted submissions)
 * @param processingRate    smoothed processed events/s
 * @param workerUtilization smoothed fraction of time active workers spent processing, [0,1]
 * @param activeWorkers     current active worker count
 * @param maxWorkers        upper bound of active workers (equal to {@code activeWorkers} for a
 *                          fixed pool); {@code activeWorkers < maxWorkers} means capacity can
 *                          still be added by scaling
 */
public record SystemSignals(long nowNanos, int queueSize, int queueCapacity, double queueGrowthRate,
                            double arrivalRate, double processingRate, double workerUtilization,
                            int activeWorkers, int maxWorkers) {

    /**
     * Signals of a fixed-size pool (no scaling headroom).
     *
     * @param nowNanos          time
     * @param queueSize         size
     * @param queueCapacity     capacity
     * @param queueGrowthRate   growth
     * @param arrivalRate       arrival
     * @param processingRate    processing
     * @param workerUtilization utilisation
     * @param activeWorkers     workers
     */
    public SystemSignals(long nowNanos, int queueSize, int queueCapacity, double queueGrowthRate,
                         double arrivalRate, double processingRate, double workerUtilization, int activeWorkers) {
        this(nowNanos, queueSize, queueCapacity, queueGrowthRate, arrivalRate, processingRate,
                workerUtilization, activeWorkers, activeWorkers);
    }

    /** @return whether more workers could still be activated */
    public boolean hasScalingHeadroom() {
        return activeWorkers < maxWorkers;
    }

    /**
     * Estimated service rate of one fully busy worker, {@code μ / (n·ρ)} (events/s), or NaN
     * if it cannot be estimated (no processing or idle workers).
     *
     * @return per-worker capacity estimate
     */
    public double perWorkerCapacity() {
        double busyWorkers = activeWorkers * workerUtilization;
        return processingRate > 0 && busyWorkers > 0.05 ? processingRate / busyWorkers : Double.NaN;
    }

    /** @return queue size / capacity */
    public double queueUtilization() {
        return queueCapacity == 0 ? 0 : (double) queueSize / queueCapacity;
    }
}
