package lwspe.engine.scaling;

/**
 * One scaling action.
 *
 * @param nanoTime          when it happened ({@link System#nanoTime()})
 * @param fromWorkers       active workers before
 * @param toWorkers         active workers after
 * @param queueUtilization  queue utilisation at decision time
 * @param workerUtilization worker utilisation at decision time
 * @param reason            human-readable trigger
 */
public record ScalingEvent(long nanoTime, int fromWorkers, int toWorkers, double queueUtilization,
                           double workerUtilization, String reason) {

    /** @return whether this was a scale-up */
    public boolean isScaleUp() {
        return toWorkers > fromWorkers;
    }
}
