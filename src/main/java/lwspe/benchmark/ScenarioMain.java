package lwspe.benchmark;

import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.LogConfig;
import lwspe.engine.config.Config;

/**
 * Child-JVM entry point used by {@link ScenarioExecutor} when {@code bench.fork=true}.
 * Runs exactly one scenario and writes its summary row to {@code bench.resultFile}.
 */
public final class ScenarioMain {

    private static final Logger LOG = Logger.getLogger(ScenarioMain.class.getName());

    private ScenarioMain() {
    }

    /**
     * @param args {@code --config=<scenario.properties>} plus {@code bench.*} identifiers
     */
    public static void main(String[] args) {
        LogConfig.init();
        int exit = 0;
        try {
            Config c = Config.load(args);
            String benchmark = c.getString("bench.benchmark");
            String scenario = c.getString("bench.scenario");
            int run = c.getInt("bench.run", 0);
            ScenarioRunner.Outcome o = ScenarioRunner.run(c, benchmark, scenario, run);
            ScenarioExecutor.writeSideOutputs(Path.of(c.getString("bench.outputDir", "results")), benchmark, scenario, run, o);
            CsvWriter.append(Path.of(c.getString("bench.resultFile")), o.result());
        } catch (Throwable t) {
            LOG.log(Level.SEVERE, "Scenario failed", t);
            exit = 1;
        }
        System.exit(exit);
    }
}
