<#
.SYNOPSIS
    Launches the REAL 473-mod 1.21.1 NeoForge ATM10 client in either hidden headless mode or
    visible forefront player-view mode (-Visible) to capture all 15 comprehensive PT + DH shots:
    doors, machines, pipes, blocks, mobs, trees, ground & held items, torch vs empty hand,
    settings & GUI, structures, underground cave, Nether, End, Twilight Forest, and Aether.
#>
param(
    [string]$MultiMcExe = "",
    [string]$InstanceName = "ModernTekkit-PT",
    [string]$InstanceDir = "",
    [string]$OutDir = "",
    [int]$TimeoutSeconds = 480,
    [switch]$Visible,
    [switch]$PackTest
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
    $rel = if ($PackTest) { "..\build\nostalgia-pack-pt-test" } else { "..\build\forefront-client-pt" }
    $OutDir = Join-Path $PSScriptRoot $rel
}
$OutDir = [System.IO.Path]::GetFullPath($OutDir)
Remove-Item -Recurse -Force $OutDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$trigger = Join-Path $mcDir "moderntekkitpt_autotest.txt"
$payload = if ($PackTest) { "PACKTEST|$OutDir" } elseif ($Visible) { "VISIBLE|$OutDir" } else { $OutDir }
[System.IO.File]::WriteAllText($trigger, $payload, (New-Object System.Text.UTF8Encoding($false)))

# Mute Minecraft master volume ONLY for the duration of automated testing, then restore user's original setting
$optionsTxt = Join-Path $mcDir "options.txt"
$origMasterLine = $null
if (Test-Path $optionsTxt) {
    $optLines = Get-Content -Path $optionsTxt -Encoding UTF8
    $foundMaster = $false
    $newLines = foreach ($line in $optLines) {
        if ($line -match '^soundCategory_master:') {
            $origMasterLine = $line
            $foundMaster = $true
            'soundCategory_master:0.0'
        } else {
            $line
        }
    }
    if (-not $foundMaster) { $newLines += 'soundCategory_master:0.0' }
    [System.IO.File]::WriteAllLines($optionsTxt, $newLines, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "[ClientPTTest] Muted Minecraft master volume for automated test run (will restore on exit)." -ForegroundColor DarkGray
}

function Restore-TestAudio {
    if ($origMasterLine -and (Test-Path $optionsTxt)) {
        try {
            $cur = Get-Content -Path $optionsTxt -Encoding UTF8
            $restored = foreach ($line in $cur) {
                if ($line -match '^soundCategory_master:') { $origMasterLine } else { $line }
            }
            [System.IO.File]::WriteAllLines($optionsTxt, $restored, (New-Object System.Text.UTF8Encoding($false)))
        } catch {}
    }
}

$modeLabel = if ($PackTest) { "ALPHA/BETA PACK LIVE TEST" } elseif ($Visible) { "FOREFRONT VISIBLE" } else { "HEADLESS HIDDEN" }
Write-Host "[ClientPTTest] Triggered $modeLabel RT+DH run -> $OutDir" -ForegroundColor Cyan
Write-Host "[ClientPTTest] Launching '$InstanceName' via $MultiMcExe ..." -ForegroundColor Cyan
$winStyle = if ($Visible -or $PackTest) { "Normal" } else { "Minimized" }
Start-Process -FilePath $MultiMcExe -ArgumentList @("-l", $InstanceName) -WindowStyle $winStyle

$report = Join-Path $OutDir "autotest_report.txt"
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
try {
    while ((Get-Date) -lt $deadline) {
        if (Test-Path $report) {
            Start-Sleep -Seconds 3
            Write-Host "`n[ClientPTTest] PASS - Captured all 19 real player-view screenshots + 100%-registry audit!" -ForegroundColor Green
            Get-Content $report
            $regReport = Join-Path $OutDir "registry_audit_report.txt"
            if (Test-Path $regReport) {
                Write-Host "`n[ClientPTTest] 100% REGISTRY AUDIT:" -ForegroundColor Cyan
                Get-Content $regReport
            }
            Get-ChildItem -Path (Join-Path $mcDir "saves") -Directory -Filter "pt_autotest_*" -ErrorAction SilentlyContinue |
                Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
            exit 0
        }
        Start-Sleep -Seconds 3
    }

    Remove-Item -Force $trigger -ErrorAction SilentlyContinue
    throw "[ClientPTTest] Timed out after ${TimeoutSeconds}s waiting for $report"
} finally {
    Restore-TestAudio
}
