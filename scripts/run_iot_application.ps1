# Windows equivalent of scripts/run_iot_application.sh
# Executes: java -jar target\lwspe.jar iot-demo [--key=value ...]   (Ctrl+C stops gracefully)
param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Rest)
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
if (-not (Test-Path "target\lwspe.jar")) { & mvn -q -B package -DskipTests; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }
& $java -jar target\lwspe.jar iot-demo @Rest
exit $LASTEXITCODE
