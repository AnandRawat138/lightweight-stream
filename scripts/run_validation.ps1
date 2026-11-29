# Windows equivalent of scripts/run_validation.sh: build + tests, short IoT demo, reduced
# version of every benchmark (1 repetition, 2 s warm-up, 6 s measurement), then plots.
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
& mvn -B -q verify; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $java -jar target\lwspe.jar iot-demo --workload.durationSec=10 --workload.devices=200
$q = @("--bench.repetitions=1", "--bench.warmupSec=2", "--bench.durationSec=6")
foreach ($b in @("throughput", "scalability", "latency", "stress", "backpressure", "scaling", "priority", "ablation")) {
    & $java -jar target\lwspe.jar bench $b @q; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
& $java -jar target\lwspe.jar bench accuracy --bench.repetitions=1 --bench.accuracy.durationSec=20
if ((Test-Path datasets\skab) -or (Test-Path datasets\nab)) { & $java -jar target\lwspe.jar bench dataset }
& python scripts\plot_results.py --results results --figures figures
