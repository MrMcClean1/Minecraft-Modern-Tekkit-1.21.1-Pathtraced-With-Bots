<#
.SYNOPSIS
  Enable, disable, inspect, or run Modern Tekkit Overnight Recursive Sleep-Cycle Training.
.DESCRIPTION
  Manages both the local kill-switch (`sleep_config.local.json`, gitignored) and the optional
  Windows Scheduled Task (`ModernTekkit-Overnight-SleepTrain`) so overnight training can be
  turned ON or completely DISABLED in one command at any time.
.EXAMPLE
  .\manage_overnight_training.ps1 -Status
  .\manage_overnight_training.ps1 -Enable -Hour 3 -ServerReplayPath "\\<SERVER_IP>\c\MinecraftServer\ATM10-PT\moderntekkit-replay"
  .\manage_overnight_training.ps1 -Disable
  .\manage_overnight_training.ps1 -DryRun
#>
param(
    [switch]$Enable,
    [switch]$Disable,
    [switch]$Status,
    [switch]$RunNow,
    [switch]$DryRun,
    [int]$Hour = 3,
    [ValidateSet("0.8b", "4b", "both")]
    [string]$Target = "0.8b",
    [ValidateSet("sft", "sft_dpo", "grpo")]
    [string]$Mode = "sft_dpo",
    [string]$TrainingRoot = "G:\Archives\MinecraftBetaRaytracing\training",
    [string]$LocalReplayPath = "",
    [string]$ServerReplayPath = ""
)

$ErrorActionPreference = "Stop"
$TaskName = "ModernTekkit-Overnight-SleepTrain"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ExampleCfg = Join-Path $ScriptDir "sleep_config.example.json"
$LocalCfg = Join-Path $ScriptDir "sleep_config.local.json"
$TrainerPy = Join-Path $ScriptDir "sleep_train.py"
$VenvPy = Join-Path $TrainingRoot "venv\Scripts\python.exe"
if (-not (Test-Path $VenvPy)) { $VenvPy = "python" }

function Load-LocalConfig {
    $cfg = @{}
    if (Test-Path $ExampleCfg) {
        $raw = Get-Content $ExampleCfg -Raw | ConvertFrom-Json
        foreach ($p in $raw.PSObject.Properties) { $cfg[$p.Name] = $p.Value }
    }
    if (Test-Path $LocalCfg) {
        $raw2 = Get-Content $LocalCfg -Raw | ConvertFrom-Json
        foreach ($p in $raw2.PSObject.Properties) { $cfg[$p.Name] = $p.Value }
    }
    return $cfg
}

function Save-LocalConfig([hashtable]$cfg) {
    $json = $cfg | ConvertTo-Json -Depth 6
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($LocalCfg, $json, $utf8NoBom)
}

if ($Disable) {
    $cfg = Load-LocalConfig
    $cfg["enabled"] = $false
    Save-LocalConfig $cfg
    $existing = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    if ($existing) {
        Disable-ScheduledTask -TaskName $TaskName | Out-Null
        Write-Host "[OvernightTrain] Disabled Windows Scheduled Task '$TaskName' and set enabled=false in sleep_config.local.json."
    } else {
        Write-Host "[OvernightTrain] Set enabled=false in sleep_config.local.json (no Scheduled Task was registered)."
    }
    Write-Host "[OvernightTrain] Note: In-game server overnight bot play can also be toggled anytime with: /bot overnight false"
    exit 0
}

if ($Enable) {
    $cfg = Load-LocalConfig
    $cfg["enabled"] = $true
    $cfg["training_root"] = ($TrainingRoot -replace "\\", "/")
    $cfg["target"] = $Target
    $cfg["mode"] = $Mode

    $sources = New-Object System.Collections.Generic.List[string]
    if ($cfg.ContainsKey("replay_sources") -and $cfg["replay_sources"]) {
        foreach ($s in $cfg["replay_sources"]) {
            if ($s -and -not $sources.Contains([string]$s)) { $sources.Add([string]$s) }
        }
    }
    if ($LocalReplayPath -and -not $sources.Contains($LocalReplayPath)) { $sources.Add($LocalReplayPath) }
    if ($ServerReplayPath -and -not $sources.Contains($ServerReplayPath)) { $sources.Add($ServerReplayPath) }
    $cfg["replay_sources"] = @($sources)
    Save-LocalConfig $cfg

    $h = [Math]::Max(0, [Math]::Min(23, $Hour))
    $triggerTime = "{0:D2}:00" -f $h
    $action = New-ScheduledTaskAction -Execute $VenvPy -Argument "`"$TrainerPy`"" -WorkingDirectory $ScriptDir
    $trigger = New-ScheduledTaskTrigger -Daily -At $triggerTime
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 4)
    try {
        Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Description "Modern Tekkit Bots overnight recursive sleep-cycle trainer (disable anytime with manage_overnight_training.ps1 -Disable)" -Force | Out-Null
        Write-Host "[OvernightTrain] ENABLED! Daily sleep-cycle training scheduled at $triggerTime (target=$Target, mode=$Mode)."
        Write-Host "[OvernightTrain] Replay sources: $(($sources -join ', '))"
        Write-Host "[OvernightTrain] Disable anytime with: .\manage_overnight_training.ps1 -Disable"
    } catch {
        Write-Warning "Could not register Scheduled Task (run elevated if needed), but enabled=true was saved to sleep_config.local.json: $($_.Exception.Message)"
    }
    exit 0
}

if ($DryRun) {
    Write-Host "[OvernightTrain] Running sleep_train.py --dry-run ..."
    & $VenvPy $TrainerPy --dry-run --target $Target --mode $Mode
    exit $LASTEXITCODE
}

if ($RunNow) {
    Write-Host "[OvernightTrain] Running sleep_train.py --force now ..."
    & $VenvPy $TrainerPy --force --target $Target --mode $Mode
    exit $LASTEXITCODE
}

# Default: -Status
$cfg = Load-LocalConfig
$task = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
$taskState = if ($task) { $task.State } else { "NotRegistered" }
Write-Host "=== Modern Tekkit Overnight Recursive Training Status ==="
Write-Host "Config Kill-Switch (enabled): $($cfg['enabled'])"
Write-Host "Scheduled Task ($TaskName): $taskState"
Write-Host "Target Model: $($cfg['target'])  |  Mode: $($cfg['mode'])"
Write-Host "Replay Sources: $(($cfg['replay_sources'] -join ', '))"
& $VenvPy $TrainerPy --status
exit $LASTEXITCODE
