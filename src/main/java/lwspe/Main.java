package lwspe;

import java.util.Arrays;
import java.util.logging.Level;
import java.util.logging.Logger;

import lwspe.application.IoTApplication;
import lwspe.benchmark.BenchmarkRunner;
import lwspe.engine.config.Config;
import lwspe.engine.config.ConfigurationException;

/**
 * Command-line entry point.
 *
 * <pre>
 * java -jar target/lwspe.jar &lt;command&gt; [--config=file.properties] [--key=value ...]
 *
 * commands:
 *   iot-demo                     run the IoT anomaly-detection application
 *   bench &lt;name&gt;                 run a benchmark: throughput | latency | scalability | stress |
 *                                backpressure | scaling | priority | ablation | accuracy |
 *                                dataset | comparison | all
 *   version                      print the version
 * </pre>
 */
public final class Main {

    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    private Main() {
    }

    /**
     * @param args command and options
     */
    public static void main(String[] args) {
        LogConfig.init();
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            usage();
            return;
        }
        int exit = 0;
        try {
            String command = args[0];
            switch (command) {
                case "version" -> System.out.println(BenchmarkRunner.version());
                case "iot-demo" -> IoTApplication.run(Config.load(Arrays.copyOfRange(args, 1, args.length)));
                case "bench" -> {
                    if (args.length < 2 || args[1].contains("=")) {
                        throw new ConfigurationException("usage: bench <name> [--key=value ...]");
                    }
                    BenchmarkRunner.run(args[1], Config.load(Arrays.copyOfRange(args, 2, args.length)));
                }
                default -> throw new ConfigurationException("Unknown command '" + command + "'");
            }
        } catch (ConfigurationException e) {
            LOG.severe("Configuration error: " + e.getMessage());
            usage();
            exit = 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warning("Interrupted");
            exit = 130;
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Failed", e);
            exit = 1;
        }
        if (exit != 0) {
            System.exit(exit);
        }
    }

    private static void usage() {
        System.err.println(String.join(System.lineSeparator(),
                "LWSPE " + BenchmarkRunner.version() + " - lightweight stream processing engine (research prototype)",
                "usage: java -jar target/lwspe.jar <command> [--config=file.properties] [--key=value ...]",
                "  iot-demo                 run the real-time IoT edge anomaly-detection application",
                "  bench <name>             throughput | latency | scalability | stress | backpressure |",
                "                           scaling | priority | ablation | accuracy | dataset |",
                "                           comparison | all (all = everything except comparison)",
                "  version                  print the version",
                "Configuration keys and defaults: src/main/resources/application.properties"));
    }
}
