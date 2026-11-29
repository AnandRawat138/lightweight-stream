package lwspe.engine.scaling;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import lwspe.engine.SystemSignals;

/**
 * Decides the number of active workers from queue pressure and worker utilisation.
 *
 * <p>The policy combines two rules:</p>
 * <ol>
 *   <li><b>Rate-based demand estimate</b> (in the spirit of DS2, Kalavri et al., OSDI 2018):
 *       the service capacity of one busy worker is estimated as {@code c = μ / (n·ρ)} from
 *       the measured processing rate {@code μ} and busy fraction {@code ρ} of the {@code n}
 *       active workers; the workers needed to serve the arrival rate {@code λ} at the target
 *       utilisation {@code ρ*} are {@code desired = ceil(λ / (c·ρ*)) = ceil(n·ρ·(λ/μ)/ρ*)}.
 *       Unlike pure utilisation tracking ({@code ceil(n·ρ/ρ*)}, as in the Kubernetes HPA),
 *       this does not saturate at {@code ρ = 1}, so an overloaded pool is resized in one
 *       step. Without a usable rate estimate it falls back to utilisation tracking. Actions
 *       are taken only when {@code desired/n} leaves a ±{@value #TOLERANCE} band.</li>
 *   <li><b>Queue pressure</b>: if queue utilisation exceeds {@code upQueueThreshold}, add at
 *       least {@code step} workers even if utilisation looks moderate (e.g. due to bursts).</li>
 * </ol>
 * <p>Scale-down removes one worker at a time and only if the queue is nearly empty and the
 * <em>projected</em> utilisation after removal, {@code n·ρ·(λ/μ)/(n−1)}, stays below
 * {@code ρ*·(1−tolerance)} — this prevents the classic up/down oscillation. Conditions must
 * hold for {@code sustainTicks} consecutive decisions (scale-down: three times as many) and
 * actions are separated by a cooldown period.</p>
 *
 * <p>The class is pure decision logic (no threads), which makes it unit-testable with
 * synthetic {@link SystemSignals}.</p>
 */
public final class AdaptiveScalingController {

    /** Relative dead band around the target utilisation. */
    public static final double TOLERANCE = 0.10;
    private static final int DOWN_SUSTAIN_MULTIPLIER = 3;
    private static final int MAX_RECORDED_EVENTS = 10_000;

    private final int minWorkers;
    private final int maxWorkers;
    private final double upQueueThreshold;
    private final double downQueueThreshold;
    private final double targetUtilization;
    private final long cooldownNanos;
    private final int sustainTicks;
    private final int step;

    private int upTicks;
    private int downTicks;
    private long lastActionNanos = Long.MIN_VALUE / 2;
    private long scaleUps;
    private long scaleDowns;
    private final List<ScalingEvent> events = new ArrayList<>();

    /**
     * @param minWorkers         lower bound
     * @param maxWorkers         upper bound
     * @param upQueueThreshold   queue utilisation that forces a scale-up
     * @param downQueueThreshold queue utilisation below which scale-down is allowed
     * @param targetUtilization  desired worker busy fraction
     * @param cooldownMillis     minimum time between actions
     * @param sustainTicks       consecutive decisions a condition must hold
     * @param step               minimum workers added on queue pressure
     */
    public AdaptiveScalingController(int minWorkers, int maxWorkers, double upQueueThreshold,
                                     double downQueueThreshold, double targetUtilization,
                                     long cooldownMillis, int sustainTicks, int step) {
        if (minWorkers < 1 || maxWorkers < minWorkers) {
            throw new IllegalArgumentException("require 1 <= minWorkers <= maxWorkers");
        }
        this.minWorkers = minWorkers;
        this.maxWorkers = maxWorkers;
        this.upQueueThreshold = upQueueThreshold;
        this.downQueueThreshold = downQueueThreshold;
        this.targetUtilization = targetUtilization;
        this.cooldownNanos = TimeUnit.MILLISECONDS.toNanos(cooldownMillis);
        this.sustainTicks = sustainTicks;
        this.step = step;
    }

    /**
     * Evaluates one decision tick.
     *
     * @param s current measurements ({@code activeWorkers} is the current count)
     * @return the desired active worker count (equal to the current one if unchanged)
     */
    public synchronized int decide(SystemSignals s) {
        int n = s.activeWorkers();
        double u = s.queueUtilization();
        double rho = s.workerUtilization();
        // busy-worker demand: n·ρ scaled by the arrival/processing ratio when it is measurable
        double load = n * rho;
        if (s.processingRate() > 0 && s.arrivalRate() > 0 && rho > 0.05) {
            load *= s.arrivalRate() / s.processingRate();
        }
        double ratio = load / (n * targetUtilization);

        boolean queuePressure = u >= upQueueThreshold;
        boolean overUtilized = ratio > 1.0 + TOLERANCE;
        boolean wantUp = (queuePressure || overUtilized) && n < maxWorkers;
        boolean wantDown = !queuePressure && !overUtilized && n > minWorkers
                && u <= downQueueThreshold
                && load / (n - 1) < targetUtilization * (1.0 - TOLERANCE);

        upTicks = wantUp ? upTicks + 1 : 0;
        downTicks = wantDown ? downTicks + 1 : 0;

        boolean cooledDown = s.nowNanos() - lastActionNanos >= cooldownNanos;
        if (!cooledDown) {
            return n;
        }
        if (upTicks >= sustainTicks) {
            int byUtil = (int) Math.ceil(n * ratio);
            int desired = Math.max(n + 1, byUtil);
            if (queuePressure) {
                desired = Math.max(desired, n + step);
            }
            desired = Math.min(maxWorkers, desired);
            String reason = String.format(java.util.Locale.ROOT,
                    "demand %.2f busy workers (rho %.2f, lambda/mu %.2f), queue %.1f%%", load, rho,
                    s.processingRate() > 0 ? s.arrivalRate() / s.processingRate() : Double.NaN, 100 * u);
            return record(s, n, desired, reason);
        }
        if (downTicks >= sustainTicks * DOWN_SUSTAIN_MULTIPLIER) {
            String reason = String.format(java.util.Locale.ROOT,
                    "projected utilisation %.2f < target %.2f", load / (n - 1), targetUtilization);
            return record(s, n, n - 1, reason);
        }
        return n;
    }

    private int record(SystemSignals s, int from, int to, String reason) {
        if (to == from) {
            return from;
        }
        lastActionNanos = s.nowNanos();
        upTicks = 0;
        downTicks = 0;
        if (to > from) {
            scaleUps++;
        } else {
            scaleDowns++;
        }
        if (events.size() < MAX_RECORDED_EVENTS) {
            events.add(new ScalingEvent(s.nowNanos(), from, to, s.queueUtilization(), s.workerUtilization(), reason));
        }
        return to;
    }

    /** @return number of scale-up actions */
    public synchronized long scaleUps() {
        return scaleUps;
    }

    /** @return number of scale-down actions */
    public synchronized long scaleDowns() {
        return scaleDowns;
    }

    /** @return recorded scaling actions (bounded) */
    public synchronized List<ScalingEvent> events() {
        return new ArrayList<>(events);
    }
}
