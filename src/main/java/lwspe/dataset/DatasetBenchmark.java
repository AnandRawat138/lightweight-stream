package lwspe.dataset;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.logging.Logger;

import lwspe.application.AccuracyEvaluator;
import lwspe.application.AnomalyType;
import lwspe.application.IoTEvent;
import lwspe.application.IoTPipeline;
import lwspe.application.SensorReading;
import lwspe.benchmark.Benchmark;
import lwspe.benchmark.CsvWriter;
import lwspe.benchmark.EnginePresets;
import lwspe.benchmark.ScenarioExecutor;
import lwspe.engine.Event;
import lwspe.engine.EventPriority;
import lwspe.engine.Pipeline;
import lwspe.engine.StreamProcessor;
import lwspe.engine.anomaly.AnomalyDetector;
import lwspe.engine.anomaly.CompositeAnomalyDetector;
import lwspe.engine.anomaly.DetectionResult;
import lwspe.engine.anomaly.ThresholdAnomalyDetector;
import lwspe.engine.anomaly.ThresholdAnomalyDetector.Thresholds;
import lwspe.engine.anomaly.ZScoreAnomalyDetector;
import lwspe.engine.config.EngineConfig;
import lwspe.engine.metrics.BenchmarkResult;
import lwspe.engine.metrics.LatencyStats;
import lwspe.engine.metrics.MetricsCollector;
import lwspe.engine.operators.AnomalyDetectionOperator;

/**
 * Validation on public, real-world labelled sensor data (SKAB and NAB), replayed through
 * the engine.
 *
 * <h2>Protocol</h2>
 * <ul>
 *   <li>Each experiment is replayed in row order; every channel value becomes one event
 *       (key = experiment|channel). Rows of the training part (SKAB: first 400 rows; NAB:
 *       15&nbsp;% probationary period) are processed but not scored.</li>
 *   <li>Static thresholds are calibrated per channel on the training part only:
 *       anomaly if {@code |x − μ| > k·σ} (WARNING) / {@code 2k·σ} (CRITICAL).</li>
 *   <li>The rolling z-score detector uses a window of {@code dataset.zscore.window} samples
 *       and a standard-deviation floor of {@code max(0.1·σ_train, 1e-3·|μ_train|)} per channel
 *       (guards quantised, nearly constant channels).</li>
 *   <li>A row is predicted anomalous if any of its channels is flagged. Metrics are
 *       point-wise over all evaluation rows (precision, recall, F1, FAR = FPR, MAR = FNR),
 *       plus segment-level recall (a contiguous labelled segment counts as detected if any
 *       of its rows is flagged), the number of false-alarm runs and the mean detection
 *       delay in rows.</li>
 *   <li>Each configuration is run with 1 worker (strict per-series order) and with N
 *       workers (parallel processing may reorder events of one series, which can affect
 *       order-sensitive detectors such as the rolling z-score).</li>
 * </ul>
 * <p>No threshold is tuned on the evaluation rows.</p>
 */
public final class DatasetBenchmark extends Benchmark {

    private static final Logger LOG = Logger.getLogger(DatasetBenchmark.class.getName());

    /** @param exec executor (its base configuration is used; scenarios run in-process) */
    public DatasetBenchmark(ScenarioExecutor exec) {
        super(exec);
    }

    @Override
    public String name() {
        return "dataset";
    }

    @Override
    public String csvFile() {
        return "dataset_accuracy.csv";
    }

    @Override
    protected void runScenarios() throws InterruptedException {
        Path skabDir = Path.of(base.getString("dataset.skab.dir", "datasets/skab/data"));
        Path nabDir = Path.of(base.getString("dataset.nab.dir", "datasets/nab"));
        Map<String, List<LabeledDataset>> groups = new LinkedHashMap<>();
        List<LabeledDataset> skab = SkabLoader.load(skabDir, base.getInt("dataset.skab.trainRows", 400));
        if (!skab.isEmpty()) {
            groups.put("SKAB", skab);
        }
        List<LabeledDataset> nab = NabLoader.load(nabDir, base.getList("dataset.nab.files", NabLoader.DEFAULT_FILES));
        if (!nab.isEmpty()) {
            groups.put("NAB", nab);
        }
        if (groups.isEmpty()) {
            LOG.warning("No public dataset found under " + skabDir + " or " + nabDir
                    + ". Run scripts/download_datasets.sh (or .ps1) first. Skipping dataset benchmark.");
            return;
        }
        double k = base.getDouble("dataset.threshold.k", 3.0);
        List<Double> zs = base.getDoubleList("dataset.zscore.thresholds", List.of(3.0, 4.0, 5.0));
        List<Integer> workerCounts = base.getIntList("dataset.workers", List.of(1, workers));
        for (Map.Entry<String, List<LabeledDataset>> g : groups.entrySet()) {
            LOG.info(() -> String.format("Dataset %s: %d experiments, %d rows", g.getKey(), g.getValue().size(),
                    g.getValue().stream().mapToInt(LabeledDataset::rows).sum()));
            reference(g.getKey(), g.getValue());
            for (int w : workerCounts) {
                evaluate(g.getKey(), g.getValue(), "threshold", k, Double.NaN, w);
                for (double z : zs) {
                    evaluate(g.getKey(), g.getValue(), "zscore", k, z, w);
                }
                for (double z : zs) {
                    evaluate(g.getKey(), g.getValue(), "hybrid", k, z, w);
                }
            }
        }
    }

    private void evaluate(String group, List<LabeledDataset> files, String kind, double k, double z, int nWorkers)
            throws InterruptedException {
        int window = base.getInt("dataset.zscore.window", 60);
        int minSamples = base.getInt("dataset.zscore.minSamples", 30);
        Map<String, Thresholds> thresholds = new HashMap<>();
        Map<String, Double> floors = new HashMap<>();
        Map<String, Integer> fileIndex = new HashMap<>();
        List<AtomicIntegerArray> predicted = new ArrayList<>();
        for (int f = 0; f < files.size(); f++) {
            LabeledDataset d = files.get(f);
            fileIndex.put(d.name(), f);
            predicted.add(new AtomicIntegerArray(d.rows()));
            for (int c = 0; c < d.channels().size(); c++) {
                double[] ms = d.trainStats(c);
                double sd = ms[1] > 0 ? ms[1] : Math.max(1e-3 * Math.abs(ms[0]), 1e-9);
                thresholds.put(key(d, c), new Thresholds(ms[0] - 2 * k * sd, ms[0] - k * sd, ms[0] + k * sd, ms[0] + 2 * k * sd));
                floors.put(key(d, c), Math.max(Math.max(0.1 * ms[1], 1e-3 * Math.abs(ms[0])), 1e-9));
            }
        }
        AnomalyDetector<SensorReading> th = new ThresholdAnomalyDetector<>("threshold", SensorReading::value,
                r -> thresholds.get(r.seriesKey()));
        AnomalyDetector<SensorReading> detector = th;
        if (!kind.equals("threshold")) {
            AnomalyDetector<SensorReading> zd = new ZScoreAnomalyDetector<>("zscore", SensorReading::seriesKey,
                    SensorReading::value, r -> floors.get(r.seriesKey()), window, minSamples, z, Math.max(z, 2 * z), false);
            detector = kind.equals("zscore") ? zd : new CompositeAnomalyDetector<>("hybrid", List.of(th, zd));
        }
        Pipeline<IoTEvent> pipeline = Pipeline.<IoTEvent>builder("dataset-" + group)
                .filter("validate", IoTPipeline::isValid)
                .map("transform", e -> IoTPipeline.toReading(e, 0))
                .then(new AnomalyDetectionOperator<>("detect", detector, true))
                .sink("evaluate", (Event<DetectionResult<SensorReading>> e) -> {
                    DetectionResult<SensorReading> r = e.payload();
                    if (r.detection().isAnomaly()) {
                        predicted.get(fileIndex.get(r.reading().deviceId())).set((int) r.reading().sampleIndex(), 1);
                    }
                });
        Map<String, String> o = new LinkedHashMap<>(EnginePresets.of("B_multithread", nWorkers));
        o.put("engine.metrics.latencySampleEvery", "1");
        o.put("engine.name", "dataset");
        EngineConfig ec = EngineConfig.fromConfig(base.with(o));
        StreamProcessor<IoTEvent> engine = StreamProcessor.create(ec, pipeline).start();
        long seq = 0;
        long t0 = System.nanoTime();
        for (LabeledDataset d : files) {
            for (int row = 0; row < d.rows(); row++) {
                for (int c = 0; c < d.channels().size(); c++) {
                    String sk = key(d, c);
                    IoTEvent ev = new IoTEvent(d.name(), d.types().get(c), d.timestamps()[row], d.values()[row][c],
                            null, "lab", EventPriority.NORMAL, d.labels()[row],
                            d.labels()[row] ? AnomalyType.DATASET_LABEL : AnomalyType.NONE, sk, row, null);
                    engine.submit(Event.of(seq++, sk, ev, EventPriority.NORMAL, d.timestamps()[row]));
                }
            }
        }
        StreamProcessor.ShutdownReport sr = engine.shutdown();
        double wall = (System.nanoTime() - t0) / 1e9;
        MetricsCollector.Measurement m = engine.metrics().measurement();

        long tp = 0;
        long fp = 0;
        long tn = 0;
        long fn = 0;
        Segments total = new Segments();
        for (int f = 0; f < files.size(); f++) {
            LabeledDataset d = files.get(f);
            AtomicIntegerArray p = predicted.get(f);
            long[] cm = new long[4];
            for (int row = d.trainRows(); row < d.rows(); row++) {
                boolean pred = p.get(row) == 1;
                boolean act = d.labels()[row];
                cm[act ? (pred ? 0 : 3) : (pred ? 1 : 2)]++;
            }
            tp += cm[0];
            fp += cm[1];
            tn += cm[2];
            fn += cm[3];
            Segments s = segments(d, p);
            total.add(s);
            AccuracyEvaluator.Report fr = AccuracyEvaluator.Report.of(cm[0], cm[1], cm[2], cm[3]);
            BenchmarkResult fileRow = row(group, kind, k, z, nWorkers, fr, s)
                    .put("file", d.name()).put("rows", d.rows()).put("train_rows", d.trainRows());
            CsvWriter.append(outputDir().resolve("dataset_accuracy_files.csv"), fileRow);
        }
        AccuracyEvaluator.Report rep = AccuracyEvaluator.Report.of(tp, fp, tn, fn);
        LatencyStats lat = m.endToEnd();
        BenchmarkResult r = row(group, kind, k, z, nWorkers, rep, total)
                .put("files", files.size())
                .put("rows_evaluated", rep.total())
                .put("events", m.counts().processed())
                .put("throughput_eps", m.counts().processed() / wall)
                .put("e2e_p50_us", lat.p50() / 1e3)
                .put("e2e_p99_us", lat.p99() / 1e3)
                .put("wall_s", wall)
                .put("drained", sr.drained())
                .put("errors", engine.errorCount());
        CsvWriter.append(outputDir().resolve(csvFile()), r);
        LOG.info(String.format(Locale.ROOT, "[dataset] %s %-9s z=%-4s workers=%d: P=%.3f R=%.3f F1=%.3f FAR=%.4f MAR=%.3f seg-recall=%.3f (%d/%d) false-alarm-runs=%d, %.0f ev/s",
                group, kind, Double.isNaN(z) ? "-" : BenchmarkResult.format(z), nWorkers, rep.precision(), rep.recall(),
                rep.f1(), rep.falsePositiveRate(), rep.falseNegativeRate(), total.recall(), total.detected,
                total.segments, total.falseAlarmRuns, m.counts().processed() / wall));
    }

    /**
     * Writes the trivial "every row is anomalous" reference. With a high anomaly base rate
     * (SKAB: about one third of the rows) F1 alone is misleading; this row gives its floor.
     */
    private void reference(String group, List<LabeledDataset> files) {
        long tp = 0;
        long fp = 0;
        Segments total = new Segments();
        for (LabeledDataset d : files) {
            AtomicIntegerArray all = new AtomicIntegerArray(d.rows());
            for (int row = 0; row < d.rows(); row++) {
                all.set(row, 1);
                if (row >= d.trainRows()) {
                    if (d.labels()[row]) {
                        tp++;
                    } else {
                        fp++;
                    }
                }
            }
            total.add(segments(d, all));
        }
        AccuracyEvaluator.Report rep = AccuracyEvaluator.Report.of(tp, fp, 0, 0);
        CsvWriter.append(outputDir().resolve(csvFile()), row(group, "all_anomalous_reference", Double.NaN, Double.NaN, 0, rep, total)
                .put("files", files.size()).put("rows_evaluated", rep.total()).put("events", 0)
                .put("throughput_eps", null).put("e2e_p50_us", null).put("e2e_p99_us", null).put("wall_s", null)
                .put("drained", null).put("errors", null));
        LOG.info(String.format(Locale.ROOT, "[dataset] %s reference 'flag every row': P=%.3f R=1 F1=%.3f FAR=1",
                group, rep.precision(), rep.f1()));
    }

    private static String key(LabeledDataset d, int channel) {
        return d.name() + "|" + d.channels().get(channel);
    }

    private static BenchmarkResult row(String group, String kind, double k, double z, int w,
                                       AccuracyEvaluator.Report rep, Segments s) {
        BenchmarkResult r = new BenchmarkResult();
        r.put("timestamp", Instant.now().toString());
        r.put("dataset", group);
        r.put("detector", kind);
        r.put("threshold_k", kind.equals("zscore") || Double.isNaN(k) ? null : k);
        r.put("z_warn", Double.isNaN(z) ? null : z);
        r.put("workers", w);
        r.put("tp", rep.tp());
        r.put("fp", rep.fp());
        r.put("tn", rep.tn());
        r.put("fn", rep.fn());
        r.put("precision", rep.precision());
        r.put("recall", rep.recall());
        r.put("f1", rep.f1());
        r.put("far", rep.falsePositiveRate());
        r.put("mar", rep.falseNegativeRate());
        r.put("segments", s.segments);
        r.put("segments_detected", s.detected);
        r.put("segment_recall", s.recall());
        r.put("false_alarm_runs", s.falseAlarmRuns);
        r.put("mean_detection_delay_rows", s.detected == 0 ? Double.NaN : (double) s.delaySum / s.detected);
        return r;
    }

    /** Segment-level statistics over the evaluation part. */
    static final class Segments {
        long segments;
        long detected;
        long delaySum;
        long falseAlarmRuns;

        void add(Segments o) {
            segments += o.segments;
            detected += o.detected;
            delaySum += o.delaySum;
            falseAlarmRuns += o.falseAlarmRuns;
        }

        double recall() {
            return segments == 0 ? Double.NaN : (double) detected / segments;
        }
    }

    static Segments segments(LabeledDataset d, AtomicIntegerArray predicted) {
        Segments s = new Segments();
        int n = d.rows();
        int row = d.trainRows();
        while (row < n) {
            if (d.labels()[row]) {
                int start = row;
                int first = -1;
                while (row < n && d.labels()[row]) {
                    if (first < 0 && predicted.get(row) == 1) {
                        first = row;
                    }
                    row++;
                }
                s.segments++;
                if (first >= 0) {
                    s.detected++;
                    s.delaySum += first - start;
                }
            } else {
                if (predicted.get(row) == 1) {
                    s.falseAlarmRuns++;
                    while (row < n && !d.labels()[row] && predicted.get(row) == 1) {
                        row++;
                    }
                } else {
                    row++;
                }
            }
        }
        return s;
    }
}
