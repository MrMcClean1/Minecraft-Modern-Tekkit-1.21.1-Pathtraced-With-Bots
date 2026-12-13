#requires -Version 5.1
<#
.SYNOPSIS
    MCS - Unified Minecraft Server Manager for Windows (ported from Raspberry Pi mcs).
.DESCRIPTION
    Manages all Minecraft servers in C:\MinecraftServer (atm10, betapt, tekkit, classic) plus Ollama & ATM10 bots.
    Usage:
      mcs status
      mcs list
      mcs start <atm10|betapt|tekkit|classic>
      mcs stop [atm10|betapt|tekkit|classic|all]
      mcs restart <pack>
      mcs switch <pack>
      mcs logs [pack] [lines]
      mcs bots
      mcs offload <http://IP:11434|off> [model]
      mcs ollama [status|start|stop]
#>
param(
    [Parameter(Position = 0)]
    [string]$Command = "status",
    [Parameter(Position = 1)]
    [string]$Arg1 = "",
    [Parameter(Position = 2)]
    [string]$Arg2 = ""
)

$ErrorActionPreference = "Stop"
$BaseDir = if ($env:MCS_BASE_DIR) { $env:MCS_BASE_DIR } else { "C:\MinecraftServer" }

$Servers = [ordered]@{
    "atm10" = @{
        Name    = "ATM10 Path-Traced + AI Bots (1.21.1 NeoForge)"
        Dir     = Join-Path $BaseDir "ATM10-PT"
        Port    = 25565
        Match   = "ATM10-PT|neoforge[\\/\-]21\.1\.268|win_args\.txt"
        LogFile = Join-Path $BaseDir "ATM10-PT\logs\latest.log"
        Start   = Join-Path $BaseDir "ATM10-PT\start-atm10-detached.ps1"
    }
    "betapt" = @{
        Name    = "Beta 1.7.3 Industrial Exploration Modpack"
        Dir     = Join-Path $BaseDir "BetaPT-Modpack"
        Port    = 25565
        Match   = "BetaPT-Modpack|babric|fabric-server-launch"
        LogFile = Join-Path $BaseDir "BetaPT-Modpack\server.log"
        Start   = Join-Path $BaseDir "Start-BetaPT-Server.bat"
    }
    "tekkit" = @{
        Name    = "Tekkit SMP 1.12.2 + Bots"
        Dir     = Join-Path $BaseDir "TekkitSMP-J25"
        Port    = 25565
        Match   = "TekkitSMP-J25|1\.12\.2"
        LogFile = Join-Path $BaseDir "TekkitSMP-J25\logs\latest.log"
        Start   = Join-Path $BaseDir "TekkitSMP-J25\start-server.cmd"
    }
    "classic" = @{
        Name    = "Classic / Vanilla Companion Server"
        Dir     = Join-Path $BaseDir "Minecraft"
        Port    = 25565
        Match   = "\\Minecraft\\"
        LogFile = Join-Path $BaseDir "Minecraft\console.log"
        Start   = Join-Path $BaseDir "Minecraft\start-server.cmd"
    }
}

function Resolve-Pack([string]$Name) {
    $k = $Name.ToLower().Trim()
    switch ($k) {
        "atm10"       { return "atm10" }
        "atm10-pt"    { return "atm10" }
        "atm"         { return "atm10" }
        "moderntekkit"{ return "atm10" }
        "betapt"      { return "betapt" }
        "beta"        { return "betapt" }
        "modpack"     { return "betapt" }
        "mcs-modpack" { return "betapt" }
        "tekkit"      { return "tekkit" }
        "tekkitsmp"   { return "tekkit" }
        "classic"     { return "classic" }
        default       { return $null }
    }
}

function Get-JavaProcs {
    Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'" -ErrorAction SilentlyContinue
}

function Get-ServerProc([string]$Key) {
    $meta = $Servers[$Key]
    $procs = Get-JavaProcs
    foreach ($p in $procs) {
        $cl = [string]$p.CommandLine
        if ($cl -match $meta.Match) {
            return $p
        }
        # Fallback: check working directory via handle/dir hint or port if only one java exists
    }
    return $null
}

function Get-ActiveServerKey {
    foreach ($k in $Servers.Keys) {
        if (Get-ServerProc $k) { return $k }
    }
    return $null
}

function Show-Status {
    $ips = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -like "192.168.*" -or $_.IPAddress -like "10.*" } |
        Select-Object -ExpandProperty IPAddress) -join ", "
    Write-Host "=== MCS Server Status ($env:COMPUTERNAME | IP: $ips) ===" -ForegroundColor Cyan

    $anyMatched = @()
    foreach ($k in $Servers.Keys) {
        $meta = $Servers[$k]
        $exists = Test-Path $meta.Dir
        $proc = Get-ServerProc $k
        if ($proc) {
            $anyMatched += $proc.ProcessId
            $gp = Get-Process -Id $proc.ProcessId -ErrorAction SilentlyContinue
            $mb = if ($gp) { [math]::Round($gp.WorkingSet64 / 1MB, 0) } else { 0 }
            Write-Host ("  [{0,-7}] RUNNING  PID={1,-6} RAM={2,5} MB  Port={3}  ({4})" -f $k, $proc.ProcessId, $mb, $meta.Port, $meta.Name) -ForegroundColor Green
        } elseif ($exists) {
            Write-Host ("  [{0,-7}] stopped  ({1})" -f $k, $meta.Name) -ForegroundColor DarkGray
        } else {
            Write-Host ("  [{0,-7}] not installed  ({1})" -f $k, $meta.Dir) -ForegroundColor DarkGray
        }
    }

    # Show any unmatched java server processes too
    foreach ($p in (Get-JavaProcs)) {
        if ($anyMatched -notcontains $p.ProcessId) {
            $gp = Get-Process -Id $p.ProcessId -ErrorAction SilentlyContinue
            $mb = if ($gp) { [math]::Round($gp.WorkingSet64 / 1MB, 0) } else { 0 }
            Write-Host ("  [other  ] RUNNING  PID={0,-6} RAM={1,5} MB  Cmd={2}" -f $p.ProcessId, $mb, ([string]$p.CommandLine).Substring(0, [Math]::Min(70, ([string]$p.CommandLine).Length))) -ForegroundColor Yellow
        }
    }

    # Listening Minecraft ports
    $ports = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalPort -ge 25565 -and $_.LocalPort -le 25570 } |
        Select-Object -ExpandProperty LocalPort -Unique
    Write-Host ("  Listening MC Ports (25565-25570): " + $(if ($ports) { ($ports -join ", ") } else { "none" }))

    # Ollama status
    $ol = Get-Process ollama -ErrorAction SilentlyContinue
    if ($ol) {
        Write-Host ("  Ollama  : RUNNING (PID={0})" -f ($ol[0].Id)) -ForegroundColor Green
    } else {
        Write-Host "  Ollama  : stopped" -ForegroundColor DarkGray
    }

    # ATM10 bots summary
    $rosterFile = Join-Path $BaseDir "ATM10-PT\config\moderntekkit-roster.properties"
    if (Test-Path $rosterFile) {
        $botsLine = (Get-Content $rosterFile | Select-String "^bots=" | Select-Object -First 1)
        if ($botsLine) {
            Write-Host ("  ATM10 Persistent Bots: " + ($botsLine.Line -replace "^bots=", "")) -ForegroundColor Cyan
        }
    }
}

function Stop-Pack([string]$Target) {
    if (-not $Target -or $Target -eq "all") {
        $procs = Get-JavaProcs
        if (-not $procs) {
            Write-Host "[MCS] No Minecraft Java servers are running."
            return
        }
        # Clean stop BetaPT if running
        $betaStop = Join-Path $BaseDir "Stop-BetaPT-Server.cmd"
        if ((Get-ServerProc "betapt") -and (Test-Path $betaStop)) {
            cmd /c "`"$betaStop`"" | Out-Null
            Start-Sleep -Seconds 2
        }
        foreach ($p in (Get-JavaProcs)) {
            Write-Host "[MCS] Stopping Java server PID=$($p.ProcessId)..."
            Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
        }
        Start-Sleep -Seconds 2
        Write-Host "[MCS] All Minecraft servers stopped." -ForegroundColor Yellow
        return
    }

    $key = Resolve-Pack $Target
    if (-not $key) { throw "Unknown pack '$Target'. Valid: atm10, betapt, tekkit, classic, all" }
    $proc = Get-ServerProc $key
    if (-not $proc) {
        Write-Host "[MCS] '$key' is already stopped."
        return
    }
    if ($key -eq "betapt" -and (Test-Path (Join-Path $BaseDir "Stop-BetaPT-Server.cmd"))) {
        cmd /c "`"$(Join-Path $BaseDir 'Stop-BetaPT-Server.cmd')`"" | Out-Null
        Start-Sleep -Seconds 2
    }
    $still = Get-Process -Id $proc.ProcessId -ErrorAction SilentlyContinue
    if ($still) {
        Write-Host "[MCS] Stopping '$key' (PID=$($proc.ProcessId))..."
        Stop-Process -Id $proc.ProcessId -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 2
    }
    Write-Host "[MCS] Stopped '$key'." -ForegroundColor Yellow
}

function Start-Pack([string]$Target) {
    $key = Resolve-Pack $Target
    if (-not $key) { throw "Unknown pack '$Target'. Valid: atm10, betapt, tekkit, classic" }
    $meta = $Servers[$key]
    if (-not (Test-Path $meta.Dir)) {
        throw "Server directory not found: $($meta.Dir)"
    }
    $existing = Get-ServerProc $key
    if ($existing) {
        Write-Host "[MCS] '$key' is already running (PID=$($existing.ProcessId))." -ForegroundColor Yellow
        return
    }
    $other = Get-ActiveServerKey
    if ($other) {
        throw "Another server ('$other') is currently running on port 25565. Use 'mcs switch $key' or 'mcs stop' first."
    }

    Write-Host "[MCS] Starting '$key' ($($meta.Name))..." -ForegroundColor Green
    if ($key -eq "atm10" -and (Test-Path $meta.Start)) {
        powershell -NoProfile -ExecutionPolicy Bypass -File $meta.Start
    } elseif ($meta.Start.EndsWith(".bat") -or $meta.Start.EndsWith(".cmd")) {
        $res = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{
            CommandLine      = "cmd.exe /c `"$($meta.Start)`""
            CurrentDirectory = $meta.Dir
        }
        if ($res.ReturnValue -ne 0) { throw "Failed to spawn detached process (rc=$($res.ReturnValue))" }
    } else {
        throw "Launcher not found: $($meta.Start)"
    }
    Start-Sleep -Seconds 3
    Show-Status
}

function Show-Logs([string]$Target, [int]$Lines) {
    $key = if ($Target) { Resolve-Pack $Target } else { Get-ActiveServerKey }
    if (-not $key) { $key = "atm10" }
    $log = $Servers[$key].LogFile
    if (-not (Test-Path $log)) {
        Write-Host "[MCS] Log file not found: $log" -ForegroundColor Yellow
        return
    }
    Write-Host "=== Last $Lines lines of $log ===" -ForegroundColor Cyan
    Get-Content $log -Tail $Lines
}

function Show-Bots {
    $rosterFile = Join-Path $BaseDir "ATM10-PT\config\moderntekkit-roster.properties"
    Write-Host "=== ATM10 Persistent Bot Roster ===" -ForegroundColor Cyan
    if (Test-Path $rosterFile) {
        Get-Content $rosterFile
    } else {
        Write-Host "  (Roster will be created on first ATM10 boot: Ada, Steve, Brock)"
    }
    $log = $Servers["atm10"].LogFile
    if (Test-Path $log) {
        Write-Host "`n=== Recent ATM10 Bot Log Lines ===" -ForegroundColor Cyan
        Select-String -Path $log -Pattern "ModernTekkit|Auto-spawned|RustFFM|BotOffload|Client-Offload" -ErrorAction SilentlyContinue |
            Select-Object -Last 15 | ForEach-Object { $_.Line }
    }
}

function Set-Offload([string]$Url, [string]$Model) {
    $cfg = Join-Path $BaseDir "ATM10-PT\config\moderntekkitbots-common.toml"
    if (-not (Test-Path $cfg)) { throw "ATM10 bot config not found: $cfg" }
    $txt = Get-Content -Raw $cfg
    if ($Url -eq "off" -or -not $Url) {
        $txt = $txt -replace 'clientOffloadEnabled\s*=\s*true', 'clientOffloadEnabled = false'
        Set-Content -Path $cfg -Value $txt -NoNewline
        Write-Host "[MCS] Disabled Client LLM Offload (using local Ollama on Gaming-PC). Restart atm10 or run '/bot offload off' in-game." -ForegroundColor Yellow
    } else {
        $txt = $txt -replace 'clientOffloadEnabled\s*=\s*(true|false)', 'clientOffloadEnabled = true'
        $txt = $txt -replace 'clientOffloadUrl\s*=\s*"[^"]*"', "clientOffloadUrl = `"$Url`""
        if ($Model) {
            $txt = $txt -replace 'clientOffloadModel\s*=\s*"[^"]*"', "clientOffloadModel = `"$Model`""
        }
        Set-Content -Path $cfg -Value $txt -NoNewline
        Write-Host "[MCS] Enabled Client LLM Offload -> $Url (restart atm10 or run '/bot offload $Url' in-game)." -ForegroundColor Green
    }
}

function Manage-Ollama([string]$Sub) {
    $subCmd = if ($Sub) { $Sub.ToLower() } else { "status" }
    switch ($subCmd) {
        "status" {
            $ol = Get-Process ollama -ErrorAction SilentlyContinue
            Write-Host ("Ollama: " + $(if ($ol) { "RUNNING (PID=$($ol[0].Id))" } else { "stopped" }))
            if (Test-Path (Join-Path $BaseDir "ollama.exe")) {
                $env:OLLAMA_MODELS = Join-Path $BaseDir "models"
                & (Join-Path $BaseDir "ollama.exe") list 2>&1
            }
        }
        "start" {
            if (Get-Process ollama -ErrorAction SilentlyContinue) {
                Write-Host "[MCS] Ollama is already running."
                return
            }
            $cmdPath = Join-Path $BaseDir "start-ollama.cmd"
            Start-Process -FilePath "cmd.exe" -ArgumentList "/c `"$cmdPath`"" -WorkingDirectory $BaseDir -WindowStyle Hidden
            Start-Sleep -Seconds 2
            Write-Host "[MCS] Started Ollama." -ForegroundColor Green
        }
        "stop" {
            Get-Process ollama -ErrorAction SilentlyContinue | Stop-Process -Force
            Write-Host "[MCS] Stopped Ollama." -ForegroundColor Yellow
        }
        default { Write-Host "Usage: mcs ollama [status|start|stop]" }
    }
}

switch ($Command.ToLower()) {
    "status"  { Show-Status }
    "list"    {
        Write-Host "=== Available MCS Servers ($BaseDir) ===" -ForegroundColor Cyan
        foreach ($k in $Servers.Keys) {
            $m = $Servers[$k]
            Write-Host ("  {0,-8} port={1}  {2}  [{3}]" -f $k, $m.Port, $m.Name, $m.Dir)
        }
    }
    "start"   { Start-Pack $Arg1 }
    "stop"    { Stop-Pack $Arg1 }
    "restart" {
        $k = if ($Arg1) { $Arg1 } else { Get-ActiveServerKey }
        if (-not $k) { throw "Specify a server to restart (atm10, betapt, tekkit, classic)." }
        Stop-Pack $k
        Start-Pack $k
    }
    "switch"  {
        if (-not $Arg1) { throw "Usage: mcs switch <atm10|betapt|tekkit|classic>" }
        Stop-Pack "all"
        Start-Pack $Arg1
    }
    "logs"    {
        $n = if ($Arg2 -match '^\d+$') { [int]$Arg2 } else { 40 }
        Show-Logs $Arg1 $n
    }
    "bots"    { Show-Bots }
    "offload" { Set-Offload $Arg1 $Arg2 }
    "ollama"  { Manage-Ollama $Arg1 }
    default   {
        Write-Host "MCS - Minecraft Server Manager (Windows)" -ForegroundColor Cyan
        Write-Host "Commands: status | list | start <pack> | stop [pack|all] | restart <pack> | switch <pack> | logs [pack] [n] | bots | offload <url|off> | ollama [status|start|stop]"
        Write-Host "Packs:    atm10, betapt, tekkit, classic"
    }
}
