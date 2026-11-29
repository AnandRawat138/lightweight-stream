# Windows equivalent of scripts/run_<name>.sh
# Executes: java -jar target\lwspe.jar bench <Name> [extra --key=value overrides]
# Names: throughput latency scalability stress backpressure scaling priority ablation accuracy dataset all
# Example: powershell -ExecutionPolicy Bypass -File scripts\run_benchmark.ps1 ablation --bench.repetitions=1
param([Parameter(Mandatory = $true)][string]$Name, [Parameter(ValueFromRemainingArguments = $true)][string[]]$Rest)
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
if (-not (Test-Path "target\lwspe.jar")) { & mvn -q -B package -DskipTests; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }
Write-Host ">> $java -jar target\lwspe.jar bench $Name $Rest"
& $java -jar target\lwspe.jar bench $Name @Rest
exit $LASTEXITCODE
