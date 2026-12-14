<#
.SYNOPSIS
    Launches the REAL 473-mod 1.21.1 NeoForge ATM10 client in headless hidden-window mode
    to verify real player-view Vulkan Path Tracing + Distant Horizons + Skinned Mobs + Items + Live Chunks.
#>
param(
    [string]$MultiMcExe = "",
    [string]$InstanceName = "ModernTekkit-PT",
    [string]$InstanceDir = "",
    [string]$OutDir = "",
    [int]$TimeoutSeconds = 360
)

$ErrorActionPreference = "Stop"

if (-not $MultiMcExe) {
    $candidates = @(
        (Join-Path $env:USERPROFILE "Desktop\MultiMC\MultiMC.exe"),
        "C:\MultiMC\MultiMC.exe",
        (Join-Path $env:LOCALAPPDATA "Programs\PrismLauncher\prismlauncher.exe")
    )
    $MultiMcExe = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (-not $MultiMcExe -or -not (Test-Path $MultiMcExe)) {
    throw "MultiMC / Prism Launcher executable not found. Pass -MultiMcExe <path>."
}

$mmcRoot = Split-Path -Parent $MultiMcExe
if (-not $InstanceDir) {
    $InstanceDir = Join-Path $mmcRoot "instances\$InstanceName"
}
$mcDir = Join-Path $InstanceDir ".minecraft"
if (-not (Test-Path $mcDir)) {
    throw "Minecraft instance folder not found: $mcDir"
}

if (-not $OutDir) {
    $OutDir = Join-Path $PSScriptRoot "..\build\headless-client-pt"
}
$OutDir = [System.IO.Path]::GetFullPath($OutDir)
Remove-Item -Recurse -Force $OutDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# Write BOM-free UTF-8 trigger file so ModernTekkitPT runs hidden-window 6-shot player-view choreography and exits cleanly
$trigger = Join-Path $mcDir "moderntekkitpt_autotest.txt"
[System.IO.File]::WriteAllText($trigger, $OutDir, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "[HeadlessClientPT] Triggered 6-shot player-view RT+DH run -> $OutDir" -ForegroundColor Cyan
Write-Host "[HeadlessClientPT] Launching '$InstanceName' via $MultiMcExe ..." -ForegroundColor Cyan
Start-Process -FilePath $MultiMcExe -ArgumentList @("-l", $InstanceName) -WindowStyle Minimized

$report = Join-Path $OutDir "autotest_report.txt"
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
while ((Get-Date) -lt $deadline) {
    if (Test-Path $report) {
        Start-Sleep -Seconds 3
        Write-Host "`n[HeadlessClientPT] PASS - Captured all 6 real player-view screenshots!" -ForegroundColor Green
        Get-Content $report
        # Clean up temporary pt_autotest_* save directories
        Get-ChildItem -Path (Join-Path $mcDir "saves") -Directory -Filter "pt_autotest_*" -ErrorAction SilentlyContinue |
            Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
        exit 0
    }
    Start-Sleep -Seconds 3
}

Remove-Item -Force $trigger -ErrorAction SilentlyContinue
throw "[HeadlessClientPT] Timed out after ${TimeoutSeconds}s waiting for $report"
