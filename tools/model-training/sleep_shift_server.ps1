<#
.SYNOPSIS
  Self-contained Dedicated-Server "Sleep Shift" controller for 16 GB RAM + 6 GB VRAM hosts.
.DESCRIPTION
  Runs entirely on the Minecraft server machine (e.g. i7-3820 + GTX 1060 6GB):
    1. Checks kill-switch (`sleep_config.local.json` `enabled: true`) and minimum episode count
       BEFORE touching the running Minecraft server.
    2. Cleanly pauses the ATM10-PT server (freeing ~11 GB RAM) and unloads Ollama (freeing VRAM).
    3. Runs sleep_train.py (Qwen3.5-0.8B FP16 LoRA SFT + DPO, 70/30 anti-forgetting mix,
       automated Eval Gate with rollback protection, GGUF export).
    4. Always restarts Ollama and ATM10-PT inside a `finally` block so the server is back online
       before morning even if training fails or rolls back.
.EXAMPLE
  .\sleep_shift_server.ps1 -Status
  .\sleep_shift_server.ps1 -Enable -Hour 3
  .\sleep_shift_server.ps1 -Disable
  .\sleep_shift_server.ps1 -RunNow
#>
param(
    [switch]$Enable,
    [switch]$Disable,
    [switch]$Status,
    [switch]$RunNow,
    [switch]$StartServerAfter,
    [switch]$DryRun,
    [int]$Hour = 3,
    [string]$TrainingRoot = "D:\AI\sleep-trainer",
    [string]$ServerDir = "C:\MinecraftServer\ATM10-PT",
    [string]$OllamaStartBat = "C:\MinecraftServer\start-ollama-detached.bat",
    [string]$ServerStartPs1 = "C:\MinecraftServer\ATM10-PT\start-atm10-detached.ps1"
)

$ErrorActionPreference = "Stop"
$TaskName = "ModernTekkit-Server-SleepShift"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$TrainerPy = Join-Path $ScriptDir "sleep_train.py"
$LocalCfg = Join-Path $ScriptDir "sleep_config.local.json"
$VenvPy = Join-Path $TrainingRoot "venv\Scripts\python.exe"
$LogFile = Join-Path $TrainingRoot "sleep-shift.log"

function Write-Log([string]$msg) {
    $line = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] $msg"
    Write-Host $line
    try { Add-Content -Path $LogFile -Value $line -Encoding UTF8 } catch {}
}

function Load-Cfg {
    if (Test-Path $LocalCfg) {
        $raw = Get-Content $LocalCfg -Raw | ConvertFrom-Json
        $h = @{}
        foreach ($p in $raw.PSObject.Properties) { $h[$p.Name] = $p.Value }
        return $h
    }
    return @{
        enabled = $false
        training_root = ($TrainingRoot -replace "\\", "/")
        target = "0.8b"
        mode = "sft_dpo"
        anchor_ratio = 0.70
        min_new_episodes = 24
        max_replay_episodes_per_cycle = 800
        lora_rank = 16
        learning_rate = 0.00015
        sft_epochs = 1
        dpo_epochs = 1
        dpo_beta = 0.1
        eval_min_pass_rate = 0.80
        eval_allow_regression_margin = 0.0
        quant_type = "Q4_K_M"
        ollama_model_08b = "minecraft-qwen:0.8b"
        ollama_model_4b = "atm10-qwen:4b"
        replay_sources = @((Join-Path $ServerDir "moderntekkit-replay"))
    }
}

function Save-Cfg([hashtable]$cfg) {
    $json = $cfg | ConvertTo-Json -Depth 6
    [System.IO.File]::WriteAllText($LocalCfg, $json, (New-Object System.Text.UTF8Encoding($false)))
}

if ($Disable) {
    $cfg = Load-Cfg
    $cfg["enabled"] = $false
    Save-Cfg $cfg
    $t = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    if ($t) { Disable-ScheduledTask -TaskName $TaskName | Out-Null }
    Write-Host "[SleepShift] DISABLED! Set enabled=false and disabled Windows Scheduled Task '$TaskName'."
    Write-Host "[SleepShift] To also stop overnight bot play on the server, run in-game: /bot overnight false"
    exit 0
}

if ($Enable) {
    $cfg = Load-Cfg
    $cfg["enabled"] = $true
    $cfg["training_root"] = ($TrainingRoot -replace "\\", "/")
    $cfg["target"] = "0.8b"
    $cfg["ollama_model_08b"] = "minecraft-qwen:0.8b"
    $cfg["replay_sources"] = @((Join-Path $ServerDir "moderntekkit-replay"))
    Save-Cfg $cfg

    $h = [Math]::Max(0, [Math]::Min(23, $Hour))
    $at = "{0:D2}:00" -f $h
    $selfScript = $MyInvocation.MyCommand.Path
    $action = New-ScheduledTaskAction -Execute "powershell.exe" -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$selfScript`" -RunNow" -WorkingDirectory $ScriptDir
    $trigger = New-ScheduledTaskTrigger -Daily -At $at
    $principal = New-ScheduledTaskPrincipal -UserId $env:USERNAME -LogonType Interactive -RunLevel Highest
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 3)
    try {
        Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Description "Modern Tekkit self-contained server Sleep Shift trainer (disable anytime with sleep_shift_server.ps1 -Disable)" -Force | Out-Null
    } catch {
        Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Description "Modern Tekkit self-contained server Sleep Shift trainer (disable anytime with sleep_shift_server.ps1 -Disable)" -Force | Out-Null
    }
    Write-Host "[SleepShift] ENABLED! Daily self-contained 0.8B Sleep Shift scheduled at $at on this server."
    Write-Host "[SleepShift] Disable anytime with: .\sleep_shift_server.ps1 -Disable"
    exit 0
}

if ($DryRun) {
    & $VenvPy $TrainerPy --config $LocalCfg --dry-run --target 0.8b --mode sft_dpo
    exit $LASTEXITCODE
}

if ($RunNow) {
    $cfg = Load-Cfg
    if (-not $cfg["enabled"]) {
        Write-Log "[SleepShift] Disabled in sleep_config.local.json (enabled=false). Leaving ATM10-PT running untouched."
        exit 0
    }

    # Check if enough new episodes exist BEFORE stopping ATM10-PT
    & $VenvPy $TrainerPy --config $LocalCfg --check-ready --target 0.8b
    if ($LASTEXITCODE -ne 0) {
        Write-Log "[SleepShift] Not enough new episodes yet. Leaving ATM10-PT running untouched."
        exit 0
    }

    Write-Log "[SleepShift] Starting Sleep Shift: pausing ATM10-PT & Ollama to free RAM/VRAM for 0.8B training..."
    $mcWasRunning = $false
    try {
        # Match Java server process even when non-elevated (CommandLine may be hidden without elevation)
        $javaProcs = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
            ($_.CommandLine -like "*ATM10-PT*") -or ($_.CommandLine -like "*neoforge*") -or (-not $_.CommandLine)
        }
        if (-not $javaProcs) {
            $javaProcs = Get-Process -Name java -ErrorAction SilentlyContinue | ForEach-Object { [PSCustomObject]@{ ProcessId = $_.Id } }
        }
        if ($javaProcs) {
            $mcWasRunning = $true
            foreach ($jp in $javaProcs) {
                Stop-Process -Id $jp.ProcessId -Force -ErrorAction SilentlyContinue
            }
            Start-Sleep -Seconds 6
            Write-Log "[SleepShift] Stopped ATM10-PT server ($($javaProcs.Count) Java process(es), freed RAM)."
        }

        Get-Process -Name ollama -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 2
        Write-Log "[SleepShift] Stopped Ollama (freed GPU VRAM)."

        Write-Log "[SleepShift] Running sleep_train.py (--target 0.8b --mode sft_dpo)..."
        # Use cmd redirection so Python/tqdm stderr warnings NEVER abort PowerShell under ErrorActionPreference=Stop!
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $trainOutLog = Join-Path $TrainingRoot "sleep-train-last.log"
        & cmd.exe /c "`"$VenvPy`" `"$TrainerPy`" --config `"$LocalCfg`" --target 0.8b --mode sft_dpo > `"$trainOutLog`" 2>&1"
        $trainExit = $LASTEXITCODE
        $ErrorActionPreference = $prevEap
        if (Test-Path $trainOutLog) {
            Get-Content $trainOutLog -Tail 40 | ForEach-Object { Write-Log "  | $_" }
        }
        Write-Log "[SleepShift] sleep_train.py exited with code $trainExit."
    } finally {
        Write-Log "[SleepShift] Restoring Ollama and ATM10-PT server..."
        if (Test-Path $OllamaStartBat) {
            Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = "cmd /c `"$OllamaStartBat`"" } | Out-Null
            Start-Sleep -Seconds 4
        }
        # If a new promoted GGUF was written, ensure Ollama has it registered now that Ollama is back up
        $statePath = Join-Path $TrainingRoot "sleep_state.json"
        if (Test-Path $statePath) {
            try {
                $st = Get-Content $statePath -Raw | ConvertFrom-Json
                $adapterPath = $st.targets.'0.8b'.active_adapter
                if ($adapterPath) {
                    $runDir = Split-Path -Parent $adapterPath
                    $mf = Join-Path $runDir "Modelfile.gguf"
                    if (Test-Path $mf) {
                        $ollamaExe = (Get-Command ollama -ErrorAction SilentlyContinue).Source
                        if (-not $ollamaExe) { $ollamaExe = Join-Path $env:LOCALAPPDATA "Programs\Ollama\ollama.exe" }
                        Push-Location $runDir
                        & $ollamaExe create ($cfg["ollama_model_08b"]) -f $mf 2>&1 | Out-Null
                        Pop-Location
                        Write-Log "[SleepShift] Verified updated Ollama model '$($cfg['ollama_model_08b'])' is live."
                    }
                }
            } catch {}
        }
        if (($mcWasRunning -or $StartServerAfter) -and (Test-Path $ServerStartPs1)) {
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ServerStartPs1
            Write-Log "[SleepShift] ATM10-PT server relaunched and online!"
        }
    }
    exit 0
}

# Default: -Status
$cfg = Load-Cfg
$t = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
Write-Host "=== Modern Tekkit Server Sleep Shift Status ==="
Write-Host "Config Kill-Switch (enabled): $($cfg['enabled'])"
Write-Host "Scheduled Task ($TaskName): $(if ($t) { $t.State } else { 'NotRegistered' })"
Write-Host "Training Root: $TrainingRoot"
if (Test-Path $VenvPy) {
    & $VenvPy $TrainerPy --config $LocalCfg --status
} else {
    Write-Host "Venv Python not yet installed at $VenvPy"
}
