package lwspe.engine.metrics;

import lwspe.engine.backpressure.BackpressureState;

/**
 * One periodic sample of the engine's internal state.
 *
 * @param elapsedMillis     time since engine start
 * @param queueSize         events in the queue
 * @param queueUtilization  queue size / capacity
 * @param backpressureState backpressure controller state
 * @param activeWorkers     active worker count
 * @param arrivalRate       smoothed offered events/s
 * @param processingRate    smoothed processed events/s
 * @param workerUtilization smoothed busy fraction of active workers
 * @param processed         cumulative processed events
 * @param dropped           cumulative dropped events
 * @param throttleRate      admission rate limit in THROTTLED state (events/s), or 0
 * @param cpuUtilization    process CPU utilisation over the last interval (-1 if unknown)
 * @param heapUsedBytes     used heap
 * @param heapCommittedBytes committed heap
 */
public record TimeSeriesSample(long elapsedMillis, int queueSize, double queueUtilization,
                               BackpressureState backpressureState, int activeWorkers,
                               double arrivalRate, double processingRate, double workerUtilization,
                               long processed, long dropped, double throttleRate,
                               double cpuUtilization, long heapUsedBytes, long heapCommittedBytes) {
}
