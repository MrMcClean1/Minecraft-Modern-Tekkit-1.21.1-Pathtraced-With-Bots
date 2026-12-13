#requires -Version 5.1
<#
.SYNOPSIS
    Turnkey installer for All the Mods 10 Path-Traced + AI Bots (ATM10 v8.7, Minecraft 1.21.1, NeoForge 21.1.268).
.DESCRIPTION
    Supports both:
      1. Optimized Dedicated Server deployment (`-ServerDir`): downloads official ATM10 v8.7 ServerFiles-8.7.zip
         (CurseForge File ID 10130202), applies our ATM10-PT server overlay, prunes client-only jars, installs
         moderntekkitbots-1.0.0.jar + rust_core.dll, configures Generational ZGC or G1GC for 16 GB RAM servers,
         and optionally configures Client RTX LLM Offload (`-ClientOffloadUrl`).
      2. Client MultiMC / Prism Launcher overlay (`-ClientInstanceDir`): overlays ATM10 v8.7 configs/kubejs/datapacks,
         installs moderntekkitpt-1.0.0.jar (Vulkan Hardware-RT + SER), moderntekkitbots-1.0.0.jar, rust_core.dll,
         and Alpha 1.1.2_01 / Beta 1.6.6 nostalgia texture packs.
.EXAMPLE
    .\pack\install-pack.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -GcProfile zgc -ClientOffloadUrl "http://192.0.2.50:11434"
.EXAMPLE
    .\pack\install-pack.ps1 -ClientInstanceDir "C:\MultiMC\instances\ATM10-PT"
#>
param(
    [string]$ServerDir = "",
    [string]$ClientInstanceDir = "",
    [ValidateSet("zgc", "g1gc")]
    [string]$GcProfile = "zgc",
    [string]$ClientOffloadUrl = "",
    [string]$ClientOffloadModel = "atm10-qwen:4b",
    [switch]$SkipBuild,
    [switch]$SkipServerDownload
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$ServerFilesUrl = "https://mediafilez.forgecdn.net/files/10130/202/ServerFiles-8.7.zip"
$VoiceChatUrl = "https://cdn.modrinth.com/data/9eGKb6K1/versions/2s7zUspF/voicechat-neoforge-1.21.1-2.6.22.jar"
$DistantHorizonsUrl = "https://cdn.modrinth.com/data/uCdwusMi/versions/BoqqUsRP/DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"

function Install-ExtraMods([string]$TargetModsDir) {
    $extras = @(
        @{ File = "voicechat-neoforge-1.21.1-2.6.22.jar"; Url = $VoiceChatUrl },
        @{ File = "DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"; Url = $DistantHorizonsUrl }
    )
    foreach ($ex in $extras) {
        $dst = Join-Path $TargetModsDir $ex.File
        if (-not (Test-Path $dst)) {
            Write-Host "  Downloading $($ex.File)..."
            curl.exe -sL --retry 3 -o $dst $ex.Url
        }
    }
}

if (-not $ServerDir -and -not $ClientInstanceDir) {
    Write-Host "Specify -ServerDir <path> and/or -ClientInstanceDir <path>." -ForegroundColor Yellow
    Write-Host "Example (Server): .\pack\install-pack.ps1 -ServerDir C:\MinecraftServer\ATM10-PT"
    Write-Host "Example (Client): .\pack\install-pack.ps1 -ClientInstanceDir C:\MultiMC\instances\ATM10-PT"
    exit 1
}

# 1. Build Rust FFM core & NeoForge 21.1.268 jars unless skipped
if (-not $SkipBuild) {
    Write-Host "[1/3] Building Rust native core (rust_core.dll)..." -ForegroundColor Cyan
    Push-Location (Join-Path $RepoRoot "rust-core")
    try {
        cargo build --release -p rust-core
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed" }
    } finally { Pop-Location }

    Write-Host "[2/3] Building NeoForge 21.1.268 jars (moderntekkitbots + moderntekkitpt)..." -ForegroundColor Cyan
    Push-Location $RepoRoot
    try {
        & (Join-Path $RepoRoot "gradlew.bat") :bots:jar :pathtracer:jar --no-daemon
        if ($LASTEXITCODE -ne 0) { throw "gradle jar build failed" }
    } finally { Pop-Location }
}

$BotsJar   = Join-Path $RepoRoot "bots\build\libs\moderntekkitbots-1.0.0.jar"
$PtJar     = Join-Path $RepoRoot "pathtracer\build\libs\moderntekkitpt-1.0.0.jar"
$RustDll   = Join-Path $RepoRoot "rust-core\target\release\rust_core.dll"

# 2. Dedicated Server Deployment
if ($ServerDir) {
    Write-Host "[3/3] Deploying Optimized ATM10 v8.7 Dedicated Server to $ServerDir..." -ForegroundColor Green
    New-Item -ItemType Directory -Force -Path $ServerDir | Out-Null

    $ZipPath = Join-Path $ServerDir "ServerFiles-8.7.zip"
    if (-not $SkipServerDownload -and -not (Test-Path (Join-Path $ServerDir "mods"))) {
        Write-Host "  Downloading official ATM10 v8.7 ServerFiles-8.7.zip (~1.18 GB)..."
        curl.exe -L --retry 3 -o $ZipPath $ServerFilesUrl
        if ($LASTEXITCODE -ne 0) { throw "Failed to download ServerFiles-8.7.zip" }
        Write-Host "  Extracting ServerFiles-8.7.zip..."
        Expand-Archive -Path $ZipPath -DestinationPath $ServerDir -Force
        Remove-Item -Force $ZipPath
    }

    # Sync our fork's upstream/optimized ATM10 overlays
    foreach ($sub in @("config", "defaultconfigs", "kubejs", "datapacks")) {
        $srcSub = Join-Path $RepoRoot $sub
        if (Test-Path $srcSub) {
            robocopy $srcSub (Join-Path $ServerDir $sub) /E /NFL /NDL /NJH /NJS | Out-Null
        }
    }

    # Run Python server optimizer (prunes client-only jars, installs bots + rust_core.dll, sets ZGC/G1GC + offload)
    $optArgs = @(
        (Join-Path $RepoRoot "tools\optimize_atm10_server.py"),
        "--server-dir", $ServerDir,
        "--gc", $GcProfile
    )
    if ($ClientOffloadUrl) {
        $optArgs += @("--client-offload-url", $ClientOffloadUrl, "--client-offload-model", $ClientOffloadModel)
    }
    python @optArgs
    if ($LASTEXITCODE -ne 0) { throw "optimize_atm10_server.py failed" }

    # Install Simple Voice Chat (UDP 25566) + Distant Horizons (3.4.1) on server
    Install-ExtraMods (Join-Path $ServerDir "mods")
    $vcCfgDir = Join-Path $ServerDir "config\voicechat"
    New-Item -ItemType Directory -Force -Path $vcCfgDir | Out-Null
    Copy-Item -Force (Join-Path $RepoRoot "pack\server-optimized\voicechat-server.properties") (Join-Path $vcCfgDir "voicechat-server.properties")
    $dhCfg = Join-Path $RepoRoot "pack\server-optimized\DistantHorizons.toml"
    if (Test-Path $dhCfg) { Copy-Item -Force $dhCfg (Join-Path $ServerDir "config\DistantHorizons.toml") }

    Write-Host "  Server ready! Launch with: $ServerDir\start-atm10-optimized.bat" -ForegroundColor Green
}

# 3. Client MultiMC / Prism Launcher Overlay
if ($ClientInstanceDir) {
    Write-Host "[3/3] Installing ATM10-PT Client Overlay into $ClientInstanceDir..." -ForegroundColor Green
    $mcDir = Join-Path $ClientInstanceDir ".minecraft"
    if (-not (Test-Path $mcDir)) { $mcDir = $ClientInstanceDir }
    $modsDir = Join-Path $mcDir "mods"
    $rpDir   = Join-Path $mcDir "resourcepacks"
    New-Item -ItemType Directory -Force -Path $modsDir, $rpDir | Out-Null

    if (Test-Path $BotsJar) { Copy-Item -Force $BotsJar (Join-Path $modsDir "moderntekkitbots-1.0.0.jar") }
    if (Test-Path $PtJar)   { Copy-Item -Force $PtJar   (Join-Path $modsDir "moderntekkitpt-1.0.0.jar") }
    if (Test-Path $RustDll) { Copy-Item -Force $RustDll (Join-Path $mcDir "rust_core.dll") }
    Install-ExtraMods $modsDir
    # Remove IrisSearch addon if Iris itself is not installed (Vulkan RT replaces shaderpack Iris)
    if (-not (Get-ChildItem -Path $modsDir -Filter "iris-*.jar" -ErrorAction SilentlyContinue)) {
        Get-ChildItem -Path $modsDir -Filter "IrisSearch-*.jar" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
    }

    # Overlay fork configs/kubejs/datapacks
    foreach ($sub in @("config", "defaultconfigs", "kubejs", "datapacks")) {
        $srcSub = Join-Path $RepoRoot $sub
        if (Test-Path $srcSub) {
            robocopy $srcSub (Join-Path $mcDir $sub) /E /NFL /NDL /NJH /NJS | Out-Null
        }
    }

    # Generate Alpha 1.1.2_01 & Beta 1.6.6 nostalgia texture packs if builder exists
    $nostalgiaScript = Join-Path $RepoRoot "tools\build_nostalgia_packs.py"
    if (Test-Path $nostalgiaScript) {
        python $nostalgiaScript --dest-121 $rpDir
    }

    # Ensure MultiMC/Prism instance.cfg includes LWJGL 512 KB stack for Vulkan Hardware-RT
    $instCfg = Join-Path $ClientInstanceDir "instance.cfg"
    if (Test-Path $instCfg) {
        $cfgTxt = Get-Content -Raw $instCfg
        if ($cfgTxt -notmatch "org\.lwjgl\.system\.stackSize") {
            if ($cfgTxt -match "(?m)^JvmArgs=(.*)$") {
                $cfgTxt = $cfgTxt -replace "(?m)^JvmArgs=(.*)$", 'JvmArgs=$1 -Dorg.lwjgl.system.stackSize=512'
            } else {
                $cfgTxt += "`nJvmArgs=-Dorg.lwjgl.system.stackSize=512`n"
            }
            if ($cfgTxt -match "(?m)^OverrideJavaArgs=.*$") {
                $cfgTxt = $cfgTxt -replace "(?m)^OverrideJavaArgs=.*$", "OverrideJavaArgs=true"
            } else {
                $cfgTxt += "`nOverrideJavaArgs=true`n"
            }
            Set-Content -Path $instCfg -Value $cfgTxt -NoNewline
        }
    }

    Write-Host "  Client overlay installed! Import official ATM10 v8.7 (pack\manifest.json) in Prism/MultiMC, then launch." -ForegroundColor Green
}
