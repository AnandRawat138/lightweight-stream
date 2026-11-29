# Downloads the public labelled datasets used for validation into datasets\ (git-ignored).
# SKAB (GPL-3.0, https://github.com/waico/SKAB) and NAB temperature series
# (AGPL-3.0, https://github.com/numenta/NAB), pinned to fixed commits.
# Usage:  powershell -ExecutionPolicy Bypass -File scripts\download_datasets.ps1
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")

$SkabCommit = "b2c0d46c2971dcbfe71e26087b6d231998bb91c2"
$NabCommit  = "ea702d75cc2258d9d7dd35ca8e5e2539d71f3140"
$SkabRaw = "https://raw.githubusercontent.com/waico/SKAB/$SkabCommit/data"
$NabRaw  = "https://raw.githubusercontent.com/numenta/NAB/$NabCommit"

function Fetch($url, $target) {
    if ((Test-Path $target) -and ((Get-Item $target).Length -gt 0)) { Write-Host "  exists  $target"; return }
    New-Item -ItemType Directory -Force -Path (Split-Path $target) | Out-Null
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile "$target.part"
    Move-Item -Force "$target.part" $target
    Write-Host "  fetched $target"
}

Write-Host "SKAB @ $SkabCommit"
0..15 | ForEach-Object { Fetch "$SkabRaw/valve1/$_.csv" "datasets/skab/data/valve1/$_.csv" }
0..3  | ForEach-Object { Fetch "$SkabRaw/valve2/$_.csv" "datasets/skab/data/valve2/$_.csv" }
1..14 | ForEach-Object { Fetch "$SkabRaw/other/$_.csv"  "datasets/skab/data/other/$_.csv" }
Fetch "$SkabRaw/anomaly-free/anomaly-free.csv" "datasets/skab/data/anomaly-free/anomaly-free.csv"

Write-Host "NAB @ $NabCommit"
Fetch "$NabRaw/labels/combined_windows.json" "datasets/nab/labels/combined_windows.json"
foreach ($f in @("machine_temperature_system_failure", "ambient_temperature_system_failure")) {
    Fetch "$NabRaw/data/realKnownCause/$f.csv" "datasets/nab/realKnownCause/$f.csv"
}
"SKAB_COMMIT=$SkabCommit`nNAB_COMMIT=$NabCommit" | Out-File -Encoding ascii datasets/SOURCES.txt
Write-Host "Done."
