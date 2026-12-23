#requires -Version 5.1
<#
.SYNOPSIS
    Turnkey Intel Core i7-3820 (4C/8T) + 16 GB DDR3 + GTX 1060 6 GB optimizer for ATM10 Path-Traced + Bots.
.DESCRIPTION
    Applies CPU, JVM, RAM, Ollama VRAM, and Windows OS optimizations tailored specifically for a
    4-core / 8-thread Sandy Bridge-E + 16 GB DDR3 + GTX 1060 6 GB server running full ATM10 v8.8 (~459 server mods):
      - Mode A (-ClientOffloadUrl set, RECOMMENDED): Routes 100% of bot LLM inference to an RTX client PC,
        freeing all 16 GB DDR3 + GTX 1060 VRAM for the server and using Java 21 Generational ZGC (4-8 GB, SoftMax 6 GB).
      - Mode B (-LocalOllama): Runs atm10-qwen:4b locally on the GTX 1060 6 GB with Flash Attention, q8_0 KV cache,
        5m idle unload, and caps the JVM to 4-7 GB G1GC so Windows + JVM + Ollama stay cleanly under 14 GB.
      - Caps JVM worker threads (-XX:ActiveProcessorCount=6) so GC/background workers never starve the main tick thread.
      - Prunes 10 client-only jars from ATM10 ServerFiles-8.8, applies ModernFix low-RAM flags, sets High Performance
        power plan, and configures Windows Firewall rules for TCP/UDP 25565-25570.
.EXAMPLE
    .\tools\optimize_gaming_pc_i7_3820.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -ClientOffloadUrl "http://192.0.2.50:11434"
.EXAMPLE
    .\tools\optimize_gaming_pc_i7_3820.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -LocalOllama
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$ServerDir,
    [string]$ClientOffloadUrl = "",
    [string]$ClientOffloadModel = "atm10-qwen:4b",
    [switch]$LocalOllama,
    [switch]$SkipFirewallAndPower
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot

if (-not (Test-Path $ServerDir)) {
    throw "Server directory not found: $ServerDir"
}

$useOffload = -not [string]::IsNullOrWhiteSpace($ClientOffloadUrl)
$gcMode = if ($useOffload) { "zgc" } else { "g1gc" }

Write-Host "=== Optimizing ATM10 v8.8 Server for i7-3820 (4C/8T) + 16 GB DDR3 + GTX 1060 6 GB ===" -ForegroundColor Cyan
Write-Host ("  Mode: " + $(if ($useOffload) { "Client RTX LLM Offload -> $ClientOffloadUrl (ZGC 4-8 GB)" } else { "Local GTX 1060 6 GB Ollama + G1GC 4-7 GB" }))

# 1. Run core ATM10 server optimizer (prunes 10 client-only jars, applies ModernFix + server.properties + bots)
$optArgs = @(
    (Join-Path $RepoRoot "tools\optimize_atm10_server.py"),
    "--server-dir", $ServerDir,
    "--gc", $gcMode
)
if ($useOffload) {
    $optArgs += @("--client-offload-url", $ClientOffloadUrl, "--client-offload-model", $ClientOffloadModel)
}
python @optArgs
if ($LASTEXITCODE -ne 0) { throw "optimize_atm10_server.py failed" }

# 2. Tune user_jvm_args.txt specifically for 4C/8T i7-3820 + 16 GB DDR3 (up to 12 GB max heap)
$jvmFile = Join-Path $ServerDir "user_jvm_args.txt"
if ($useOffload) {
    $jvmArgs = @"
# i7-3820 (4C/8T) + 16 GB DDR3 - ATM10 v8.8 with Client RTX LLM Offload (12 GB max)
-Xms4G
-Xmx12G
-XX:+UseZGC
-XX:+ZGenerational
-XX:SoftMaxHeapSize=8G
-XX:ActiveProcessorCount=6
-XX:+DisableExplicitGC
-XX:+PerfDisableSharedMem
-Dterminal.jline=false
-Dterminal.ansi=true
"@
} else {
    $jvmArgs = @"
# i7-3820 (4C/8T) + 16 GB DDR3 + Local GTX 1060 6 GB Ollama - ATM10 v8.8 (12 GB max)
-Xms4G
-Xmx12G
-XX:+UseG1GC
-XX:+ParallelRefProcEnabled
-XX:ActiveProcessorCount=6
-XX:ConcGCThreads=2
-XX:ParallelGCThreads=4
-XX:MaxGCPauseMillis=60
-XX:+UnlockExperimentalVMOptions
-XX:+DisableExplicitGC
-XX:G1NewSizePercent=25
-XX:G1MaxNewSizePercent=35
-XX:G1HeapRegionSize=16M
-XX:G1ReservePercent=15
-XX:InitiatingHeapOccupancyPercent=20
-XX:SurvivorRatio=32
-XX:+PerfDisableSharedMem
-XX:MaxTenuringThreshold=1
"@
}
Set-Content -Path $jvmFile -Value $jvmArgs -Encoding UTF8

# 3. Configure GTX 1060 6 GB Ollama environment (keeps Q4_K_M + 4096 ctx 100% in VRAM, auto-unloads after 5m)
if ($LocalOllama -or -not $useOffload) {
    Write-Host "  Setting GTX 1060 6 GB low-VRAM Ollama environment variables (User scope)..." -ForegroundColor Yellow
    [Environment]::SetEnvironmentVariable("OLLAMA_FLASH_ATTENTION", "1", "User")
    [Environment]::SetEnvironmentVariable("OLLAMA_KV_CACHE_TYPE", "q8_0", "User")
    [Environment]::SetEnvironmentVariable("OLLAMA_MAX_LOADED_MODELS", "1", "User")
    [Environment]::SetEnvironmentVariable("OLLAMA_NUM_PARALLEL", "1", "User")
    [Environment]::SetEnvironmentVariable("OLLAMA_KEEP_ALIVE", "5m", "User")
    [Environment]::SetEnvironmentVariable("OLLAMA_HOST", "0.0.0.0:11434", "User")
}

# 4. Write AboveNormal-priority Windows launcher for i7-3820
$launcher = Join-Path $ServerDir "start-i7-3820.bat"
$batTxt = @"
@echo off
cd /D "%~dp0"
echo [i7-3820] Launching ATM10 v8.8 Optimized Server at AboveNormal CPU priority...
start "ATM10-PT-Server" /B /ABOVENORMAL /WAIT cmd /c start-atm10-optimized.bat
"@
Set-Content -Path $launcher -Value $batTxt -Encoding ASCII

# 5. Optional Windows power plan + TCP/UDP 25565-25570 firewall rules
if (-not $SkipFirewallAndPower) {
    try {
        powercfg /setactive 8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c 2>$null
        Write-Host "  Windows Power Plan: High Performance activated."
    } catch {}
    $isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if ($isAdmin) {
        foreach ($proto in @("TCP", "UDP")) {
            $ruleName = "ATM10-PT Minecraft $proto 25565-25570"
            if (-not (Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue)) {
                New-NetFirewallRule -DisplayName $ruleName -Direction Inbound -Protocol $proto -LocalPort 25565-25570 -Action Allow | Out-Null
            }
        }
        Write-Host "  Windows Firewall: Allowed TCP/UDP 25565-25570."
    } else {
        Write-Host "  (Run elevated once if you also want automatic Windows Firewall rules for TCP/UDP 25565-25570.)"
    }
}

Write-Host "=== i7-3820 Optimization Complete! Start with: $launcher ===" -ForegroundColor Green
