#requires -Version 5.1
<#
.SYNOPSIS
    Zero-prerequisite 1-Click Installer for All the Mods 10 Path-Traced + AI Bots (ATM10 v8.8, MC 1.21.1, NeoForge 21.1.268).
.DESCRIPTION
    Works both from a cloned repository (.\install.ps1 or double-click install.bat) and directly via PowerShell:
        irm https://raw.githubusercontent.com/MrMcClean1/Minecraft-Modern-Tekkit-1.21.1-Pathtraced-With-Bots/main/install.ps1 | iex

    Requires ZERO build tools (no Rust, no Gradle, no Python, no Git needed). Downloads prebuilt binaries,
    nostalgia texture packs, MultiMC/Prism templates, and the v2 atm10-qwen:4b Ollama model directly from
    GitHub Releases, plus official upstream ATM10 v8.8, Sodium 0.8.15, Simple Voice Chat 2.6.22,
    Distant Horizons 3.4.1, and Whisper.cpp (for live voice-to-bot commands).
.EXAMPLE
    .\install.ps1
.EXAMPLE
    .\install.ps1 -Mode Client -ClientDir "C:\MultiMC\instances\ATM10-PT"
.EXAMPLE
    .\install.ps1 -Mode Server -ServerDir "C:\MinecraftServer\ATM10-PT" -MaxRamGB 12
.EXAMPLE
    .\install.ps1 -Mode Model
.EXAMPLE
    .\install.ps1 -Mode All -ClientDir "C:\MultiMC\instances\ATM10-PT" -ServerDir "C:\MinecraftServer\ATM10-PT"
#>
param(
    [ValidateSet("Menu", "Client", "Server", "Model", "All")]
    [string]$Mode = "Menu",
    [string]$ClientDir = "",
    [string]$ServerDir = "",
    [int]$MaxRamGB = 12,
    [ValidateSet("zgc", "g1gc")]
    [string]$GcProfile = "zgc",
    [string]$ClientOffloadUrl = "",
    [string]$ReleaseTag = "v1.0.0-atm10-pt-v2",
    [switch]$SkipVoice,
    [switch]$SkipModel,
    [switch]$AcceptEula,
    [switch]$CheckOnly
)

$ErrorActionPreference = "Stop"

$RepoSlug      = "MrMcClean1/Minecraft-Modern-Tekkit-1.21.1-Pathtraced-With-Bots"
$ReleaseBase   = "https://github.com/$RepoSlug/releases/download/$ReleaseTag"
$ServerFilesUrl = "https://mediafilez.forgecdn.net/files/10433/928/ServerFiles-8.8.zip"
$SodiumUrl      = "https://cdn.modrinth.com/data/AANobbMI/versions/npJ9iftz/sodium-neoforge-0.8.15%2Bmc1.21.1.jar"
$VoiceChatUrl   = "https://cdn.modrinth.com/data/9eGKb6K1/versions/2s7zUspF/voicechat-neoforge-1.21.1-2.6.22.jar"
$DhUrl          = "https://cdn.modrinth.com/data/uCdwusMi/versions/BoqqUsRP/DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"
$ModernerBetaUrl = "https://cdn.modrinth.com/data/xkrdwmh2/versions/VHZeASxW/moderner-beta-neoforge-4.1.10%2B1.21.1.jar"
$WhisperBinUrl  = "https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-x64.zip"
$WhisperModelUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin"

$LocalRepoRoot = ""
if ($PSScriptRoot -and (Test-Path (Join-Path $PSScriptRoot "pack\manifest.json"))) {
    $LocalRepoRoot = $PSScriptRoot
}

$ClientOnlyPrefixes = @(
    "bridgingmod-", "controlling-", "immediatelyfast-", "irissearch-",
    "mousetweaks-", "searchables-", "toastcontrol-", "better-advanced-tooltips-",
    "melody_", "crashassistant-", "moderntekkitpt-", "sodium-", "iris-",
    "euphoria", "oculus-", "embeddium-", "fancymenu", "drippyloading", "betterf3-"
)

function Write-Banner {
    Write-Host ""
    Write-Host "========================================================================" -ForegroundColor Cyan
    Write-Host "  All the Mods 10 Path-Traced + Rust FFM AI Bots (ATM10 v8.8 / 1.21.1)" -ForegroundColor Cyan
    Write-Host "  Vulkan Hardware-RT + SER | 11-Tool Bots | Voice Chat | Distant Horizons" -ForegroundColor Gray
    Write-Host "  Release: $ReleaseTag" -ForegroundColor Gray
    Write-Host "========================================================================" -ForegroundColor Cyan
    Write-Host ""
}

function Download-File([string]$Url, [string]$DestPath, [string]$Label = "") {
    $parent = Split-Path -Parent $DestPath
    if ($parent -and -not (Test-Path $parent)) {
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
    }
    $name = if ($Label) { $Label } else { Split-Path -Leaf $DestPath }
    Write-Host "  -> Downloading $name..." -ForegroundColor White
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl) {
        & curl.exe -fL --retry 3 --retry-delay 2 --progress-bar -o $DestPath $Url
        if ($LASTEXITCODE -ne 0) { throw "Download failed ($LASTEXITCODE): $Url" }
    } else {
        Invoke-WebRequest -Uri $Url -OutFile $DestPath -UseBasicParsing
    }
}

function Get-ReleaseAsset([string]$AssetName, [string]$DestPath, [string]$LocalCandidate = "") {
    if ($LocalCandidate -and (Test-Path $LocalCandidate)) {
        $parent = Split-Path -Parent $DestPath
        if ($parent -and -not (Test-Path $parent)) {
            New-Item -ItemType Directory -Force -Path $parent | Out-Null
        }
        Copy-Item -Force $LocalCandidate $DestPath
        Write-Host "  -> Using local built asset: $AssetName" -ForegroundColor DarkGray
        return
    }
    Download-File "$ReleaseBase/$AssetName" $DestPath $AssetName
}

function Expand-ZipFast([string]$ZipPath, [string]$DestDir) {
    New-Item -ItemType Directory -Force -Path $DestDir | Out-Null
    $tar = Get-Command tar.exe -ErrorAction SilentlyContinue
    if ($tar) {
        & tar.exe -xf $ZipPath -C $DestDir
        if ($LASTEXITCODE -eq 0) { return }
    }
    Expand-Archive -Path $ZipPath -DestinationPath $DestDir -Force
}

function Find-DefaultLauncherInstancesDir {
    $candidates = @(
        (Join-Path $env:USERPROFILE "Desktop\MultiMC\instances"),
        (Join-Path $env:APPDATA "PrismLauncher\instances"),
        (Join-Path $env:LOCALAPPDATA "Programs\PrismLauncher\instances"),
        "C:\MultiMC\instances",
        "C:\PrismLauncher\instances"
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    return (Join-Path $env:USERPROFILE "ATM10-PT-Client")
}

function Test-ReleaseAssets {
    Write-Host "[CheckOnly] Verifying GitHub Release '$ReleaseTag' assets..." -ForegroundColor Cyan
    $required = @(
        "moderntekkitpt-1.0.0.jar",
        "moderntekkitbots-1.0.0.jar",
        "rust_core.dll",
        "Alpha-1.1.2_01-1.21.1.zip",
        "Beta-1.6.6-1.21.1.zip",
        "ATM10-PT-MultiMC-Template-1.21.1.zip",
        "atm10-qwen4b-v2-q4_k_m.gguf.part1",
        "atm10-qwen4b-v2-q4_k_m.gguf.part2",
        "atm10-qwen4b-v2-mmproj-f16.gguf",
        "Modelfile.gguf",
        "SHA256SUMS.txt"
    )
    $ok = 0
    foreach ($a in $required) {
        $url = "$ReleaseBase/$a"
        $code = & curl.exe -sIL -o NUL -w "%{http_code}" $url
        if ($code -eq "200") {
            Write-Host "  [OK] $a" -ForegroundColor Green
            $ok++
        } else {
            Write-Host "  [MISSING HTTP $code] $a ($url)" -ForegroundColor Red
        }
    }
    Write-Host "Release check: $ok / $($required.Count) assets live." -ForegroundColor Cyan
    if ($ok -ne $required.Count) { exit 1 }
}

function Install-Client([string]$TargetInstanceDir) {
    if (-not $TargetInstanceDir) {
        $base = Find-DefaultLauncherInstancesDir
        $defaultDir = if ($base -like "*instances") { Join-Path $base "ATM10-PT" } else { $base }
        $entered = Read-Host "Enter MultiMC/Prism instance folder [$defaultDir]"
        $TargetInstanceDir = if ($entered.Trim()) { $entered.Trim() } else { $defaultDir }
    }

    Write-Host "`n=== Installing ATM10 Path-Traced + AI Bots Client -> $TargetInstanceDir ===" -ForegroundColor Green
    $mcDir   = Join-Path $TargetInstanceDir ".minecraft"
    $modsDir = Join-Path $mcDir "mods"
    $rpDir   = Join-Path $mcDir "resourcepacks"
    $tmpDir  = Join-Path $env:TEMP ("atm10pt_client_" + [guid]::NewGuid().ToString("N").Substring(0, 8))
    New-Item -ItemType Directory -Force -Path $modsDir, $rpDir, $tmpDir | Out-Null

    try {
        # 1. MultiMC / Prism template (mmc-pack.json + instance.cfg for MC 1.21.1 + NeoForge 21.1.268)
        $tplZip = Join-Path $tmpDir "ATM10-PT-MultiMC-Template-1.21.1.zip"
        Get-ReleaseAsset "ATM10-PT-MultiMC-Template-1.21.1.zip" $tplZip
        $tplOut = Join-Path $tmpDir "tpl"
        Expand-ZipFast $tplZip $tplOut
        if (-not (Test-Path (Join-Path $TargetInstanceDir "mmc-pack.json"))) {
            Copy-Item -Force (Join-Path $tplOut "mmc-pack.json") (Join-Path $TargetInstanceDir "mmc-pack.json")
        }
        if (-not (Test-Path (Join-Path $TargetInstanceDir "instance.cfg"))) {
            Copy-Item -Force (Join-Path $tplOut "instance.cfg") (Join-Path $TargetInstanceDir "instance.cfg")
        }

        # 2. Download & extract official ATM10 v8.8 mods, configs, kubejs, datapacks
        $existingModCount = (Get-ChildItem -Path $modsDir -Filter "*.jar" -ErrorAction SilentlyContinue | Measure-Object).Count
        if ($existingModCount -lt 350) {
            Write-Host "  Fetching official ATM10 v8.8 modpack archive (~1.2 GB)..." -ForegroundColor Cyan
            $sfZip = Join-Path $tmpDir "ServerFiles-8.8.zip"
            Download-File $ServerFilesUrl $sfZip "ATM10 ServerFiles-8.8.zip"
            $sfOut = Join-Path $tmpDir "atm10_sf"
            Write-Host "  Extracting ATM10 v8.8 files..." -ForegroundColor Cyan
            Expand-ZipFast $sfZip $sfOut
            foreach ($sub in @("mods", "config", "defaultconfigs", "kubejs", "datapacks")) {
                $src = Join-Path $sfOut $sub
                if (Test-Path $src) {
                    Write-Host "  Syncing $sub..." -ForegroundColor DarkGray
                    robocopy $src (Join-Path $mcDir $sub) /E /NFL /NDL /NJH /NJS | Out-Null
                }
            }
        } else {
            Write-Host "  Detected $existingModCount existing mod jars; preserving base ATM10 install." -ForegroundColor DarkGray
        }

        # 3. Client rendering + voice + LOD mods (Sodium 0.8.15, Simple Voice Chat 2.6.22, Distant Horizons 3.4.1)
        $sodiumDst = Join-Path $modsDir "sodium-neoforge-0.8.15+mc1.21.1.jar"
        if (-not (Get-ChildItem -Path $modsDir -Filter "sodium-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $SodiumUrl $sodiumDst "sodium-neoforge-0.8.15+mc1.21.1.jar"
        }
        $vcDst = Join-Path $modsDir "voicechat-neoforge-1.21.1-2.6.22.jar"
        if (-not (Get-ChildItem -Path $modsDir -Filter "voicechat-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $VoiceChatUrl $vcDst "voicechat-neoforge-1.21.1-2.6.22.jar"
        }
        $dhDst = Join-Path $modsDir "DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"
        if (-not (Get-ChildItem -Path $modsDir -Filter "DistantHorizons-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $DhUrl $dhDst "DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"
        }
        $mbDst = Join-Path $modsDir "moderner-beta-neoforge-4.1.10+1.21.1.jar"
        if (-not (Get-ChildItem -Path $modsDir -Filter "moderner-beta-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $ModernerBetaUrl $mbDst "moderner-beta-neoforge-4.1.10+1.21.1.jar"
        }
        # Remove IrisSearch/EuphoriaPatcher when Iris is not installed (Vulkan RT replaces shaderpack Iris),
        # and remove FancyMenu/DrippyLoadingScreen when Konkrete is not installed.
        if (-not (Get-ChildItem -Path $modsDir -Filter "iris-*.jar" -ErrorAction SilentlyContinue)) {
            Get-ChildItem -Path $modsDir -Filter "IrisSearch-*.jar" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
            Get-ChildItem -Path $modsDir -Filter "EuphoriaPatcher-*.jar" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
        }
        if (-not (Get-ChildItem -Path $modsDir -Filter "konkrete*.jar" -ErrorAction SilentlyContinue)) {
            Get-ChildItem -Path $modsDir -Filter "fancymenu*.jar" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
            Get-ChildItem -Path $modsDir -Filter "drippyloadingscreen*.jar" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
        }

        # 4. Install our prebuilt Vulkan Hardware-RT mod, AI Bots mod, Rust FFM native core, and Nostalgia texture packs
        $localPt   = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "pathtracer\build\libs\moderntekkitpt-1.0.0.jar" } else { "" }
        $localBots = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "bots\build\libs\moderntekkitbots-1.0.0.jar" } else { "" }
        $localDll  = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "rust-core\target\release\rust_core.dll" } else { "" }

        Get-ReleaseAsset "moderntekkitpt-1.0.0.jar"   (Join-Path $modsDir "moderntekkitpt-1.0.0.jar")   $localPt
        Get-ReleaseAsset "moderntekkitbots-1.0.0.jar" (Join-Path $modsDir "moderntekkitbots-1.0.0.jar") $localBots
        Get-ReleaseAsset "rust_core.dll"              (Join-Path $mcDir   "rust_core.dll")              $localDll
        Get-ReleaseAsset "Alpha-1.1.2_01-1.21.1.zip"  (Join-Path $rpDir   "Alpha-1.1.2_01-1.21.1.zip")
        Get-ReleaseAsset "Beta-1.6.6-1.21.1.zip"      (Join-Path $rpDir   "Beta-1.6.6-1.21.1.zip")

        # Apply pack config overlays (Bots + Distant Horizons enabled by default for clients)
        $cfgOverlay = Join-Path $tplOut "server-optimized\moderntekkitbots-common.toml"
        if (Test-Path $cfgOverlay) {
            $dstCfg = Join-Path $mcDir "config\moderntekkitbots-common.toml"
            if (-not (Test-Path $dstCfg)) {
                New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dstCfg) | Out-Null
                Copy-Item -Force $cfgOverlay $dstCfg
            }
        }
        $dhOverlay = Join-Path $tplOut "server-optimized\DistantHorizons.toml"
        if (Test-Path $dhOverlay) {
            $dstDh = Join-Path $mcDir "config\DistantHorizons.toml"
            if (-not (Test-Path $dstDh)) {
                New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dstDh) | Out-Null
                Copy-Item -Force $dhOverlay $dstDh
            }
        }

        # Migrate legacy overlapping H keybind to zero-conflict semicolon (;) if present in existing options.txt
        $optsTxt = Join-Path $mcDir "options.txt"
        if (Test-Path $optsTxt) {
            $optsRaw = Get-Content -Raw $optsTxt
            if ($optsRaw -match "key_key\.moderntekkitbots\.wheel:key\.keyboard\.h") {
                $optsRaw = $optsRaw -replace "key_key\.moderntekkitbots\.wheel:key\.keyboard\.h", "key_key.moderntekkitbots.wheel:key.keyboard.semicolon"
                Set-Content -Path $optsTxt -Value $optsRaw -NoNewline -Encoding UTF8
            }
        }

        $finalCount = (Get-ChildItem -Path $modsDir -Filter "*.jar" -ErrorAction SilentlyContinue | Measure-Object).Count
        Write-Host "`n[CLIENT READY] Installed $finalCount mods + Vulkan Hardware-RT + AI Bots + Rust Core + Nostalgia Packs!" -ForegroundColor Green
        Write-Host "  Instance folder : $TargetInstanceDir" -ForegroundColor White
        Write-Host "  Controls        : F6 = Toggle Vulkan RT | Hold ; = Radial Wheel | Tap ; = Pack Options (zero-conflict)" -ForegroundColor White
        Write-Host "  Restart MultiMC / Prism Launcher and launch 'ATM10 PT + Bots (1.21.1)'." -ForegroundColor Yellow
    } finally {
        Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue
    }
}

function Install-Server([string]$TargetServerDir) {
    if (-not $TargetServerDir) {
        $defaultSrv = "C:\MinecraftServer\ATM10-PT"
        $entered = Read-Host "Enter Dedicated Server folder [$defaultSrv]"
        $TargetServerDir = if ($entered.Trim()) { $entered.Trim() } else { $defaultSrv }
    }

    Write-Host "`n=== Installing Optimized ATM10 Path-Traced + AI Bots Dedicated Server -> $TargetServerDir ===" -ForegroundColor Green
    $modsDir = Join-Path $TargetServerDir "mods"
    $cfgDir  = Join-Path $TargetServerDir "config"
    $tmpDir  = Join-Path $env:TEMP ("atm10pt_server_" + [guid]::NewGuid().ToString("N").Substring(0, 8))
    New-Item -ItemType Directory -Force -Path $TargetServerDir, $modsDir, $cfgDir, $tmpDir | Out-Null

    try {
        # 1. Official ATM10 v8.8 ServerFiles
        $existingModCount = (Get-ChildItem -Path $modsDir -Filter "*.jar" -ErrorAction SilentlyContinue | Measure-Object).Count
        if ($existingModCount -lt 350) {
            Write-Host "  Fetching official ATM10 v8.8 ServerFiles-8.8.zip (~1.2 GB)..." -ForegroundColor Cyan
            $sfZip = Join-Path $tmpDir "ServerFiles-8.8.zip"
            Download-File $ServerFilesUrl $sfZip "ATM10 ServerFiles-8.8.zip"
            Write-Host "  Extracting ATM10 v8.8 dedicated server..." -ForegroundColor Cyan
            Expand-ZipFast $sfZip $TargetServerDir
        } else {
            Write-Host "  Detected $existingModCount existing server jars; updating overlays & bots..." -ForegroundColor DarkGray
        }

        # 2. Pure PowerShell client-only jar quarantine (zero Python required)
        $offloadDir = Join-Path $TargetServerDir "mods-client-offloaded"
        New-Item -ItemType Directory -Force -Path $offloadDir | Out-Null
        $pruned = 0
        Get-ChildItem -Path $modsDir -Filter "*.jar" -ErrorAction SilentlyContinue | ForEach-Object {
            $low = $_.Name.ToLowerInvariant()
            $isClient = $false
            foreach ($pfx in $ClientOnlyPrefixes) {
                if ($low.StartsWith($pfx)) { $isClient = $true; break }
            }
            if ($isClient) {
                Move-Item -Force $_.FullName (Join-Path $offloadDir $_.Name)
                $pruned++
            }
        }
        Write-Host "  Quarantined $pruned client-only jars into mods-client-offloaded/." -ForegroundColor DarkGray

        # 3. Install moderntekkitbots + rust_core.dll + Simple Voice Chat (UDP 25566) + Distant Horizons (3.4.1)
        $localBots = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "bots\build\libs\moderntekkitbots-1.0.0.jar" } else { "" }
        $localDll  = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "rust-core\target\release\rust_core.dll" } else { "" }
        Get-ReleaseAsset "moderntekkitbots-1.0.0.jar" (Join-Path $modsDir "moderntekkitbots-1.0.0.jar") $localBots
        Get-ReleaseAsset "rust_core.dll"              (Join-Path $TargetServerDir "rust_core.dll")      $localDll

        if (-not (Get-ChildItem -Path $modsDir -Filter "voicechat-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $VoiceChatUrl (Join-Path $modsDir "voicechat-neoforge-1.21.1-2.6.22.jar") "voicechat-neoforge-1.21.1-2.6.22.jar"
        }
        if (-not (Get-ChildItem -Path $modsDir -Filter "DistantHorizons-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $DhUrl (Join-Path $modsDir "DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar") "DistantHorizons-3.4.1-1.21.1-fabric-neoforge.jar"
        }
        if (-not (Get-ChildItem -Path $modsDir -Filter "moderner-beta-*.jar" -ErrorAction SilentlyContinue)) {
            Download-File $ModernerBetaUrl (Join-Path $modsDir "moderner-beta-neoforge-4.1.10+1.21.1.jar") "moderner-beta-neoforge-4.1.10+1.21.1.jar"
        }

        # 4. Pull server-optimized configs & mcs CLI from release template (or local repo)
        $tplZip = Join-Path $tmpDir "ATM10-PT-MultiMC-Template-1.21.1.zip"
        Get-ReleaseAsset "ATM10-PT-MultiMC-Template-1.21.1.zip" $tplZip
        $tplOut = Join-Path $tmpDir "tpl"
        Expand-ZipFast $tplZip $tplOut

        $optSrc = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "pack\server-optimized" } else { Join-Path $tplOut "server-optimized" }
        $vcCfgDir = Join-Path $cfgDir "voicechat"
        New-Item -ItemType Directory -Force -Path $vcCfgDir | Out-Null

        Copy-Item -Force (Join-Path $optSrc "voicechat-server.properties") (Join-Path $vcCfgDir "voicechat-server.properties")
        Copy-Item -Force (Join-Path $optSrc "DistantHorizons.toml")        (Join-Path $cfgDir "DistantHorizons.toml")
        Copy-Item -Force (Join-Path $optSrc "start-atm10-optimized.bat")   (Join-Path $TargetServerDir "start-atm10-optimized.bat")
        Copy-Item -Force (Join-Path $optSrc "start-atm10-optimized.sh")    (Join-Path $TargetServerDir "start-atm10-optimized.sh")
        if (-not (Test-Path (Join-Path $TargetServerDir "server.properties"))) {
            Copy-Item -Force (Join-Path $optSrc "server.properties") (Join-Path $TargetServerDir "server.properties")
        }

        # Configure moderntekkitbots-common.toml (Beta No-Hunger ON, Sprint ON, 3 persistent bots, optional client offload)
        $botsToml = Get-Content -Raw (Join-Path $optSrc "moderntekkitbots-common.toml")
        if ($ClientOffloadUrl) {
            $botsToml = $botsToml -replace 'clientOffloadEnabled\s*=\s*false', 'clientOffloadEnabled = true'
            $botsToml = $botsToml -replace 'clientOffloadUrl\s*=\s*"[^"]*"', "clientOffloadUrl = `"$ClientOffloadUrl`""
        }
        Set-Content -Path (Join-Path $cfgDir "moderntekkitbots-common.toml") -Value $botsToml -Encoding UTF8 -NoNewline

        # Tune JVM args for requested MaxRamGB
        $jvmSrc = if ($GcProfile -eq "g1gc") { "user_jvm_args_g1gc.txt" } else { "user_jvm_args_zgc.txt" }
        $jvmTxt = Get-Content -Raw (Join-Path $optSrc $jvmSrc)
        $minRam = [Math]::Max(4, [Math]::Min(6, $MaxRamGB - 2))
        $softRam = [Math]::Max($minRam, $MaxRamGB - 2)
        $jvmTxt = $jvmTxt -replace '-Xms\d+G', "-Xms${minRam}G"
        $jvmTxt = $jvmTxt -replace '-Xmx\d+G', "-Xmx${MaxRamGB}G"
        $jvmTxt = $jvmTxt -replace '-XX:SoftMaxHeapSize=\d+G', "-XX:SoftMaxHeapSize=${softRam}G"
        Set-Content -Path (Join-Path $TargetServerDir "user_jvm_args.txt") -Value $jvmTxt -Encoding ASCII -NoNewline

        # Copy mcs CLI scripts next to server root
        $mcsSrc = if ($LocalRepoRoot) { Join-Path $LocalRepoRoot "tools\mcs" } else { Join-Path $tplOut "mcs" }
        if (Test-Path $mcsSrc) {
            $parentDir = Split-Path -Parent $TargetServerDir
            Copy-Item -Force (Join-Path $mcsSrc "mcs.ps1") (Join-Path $parentDir "mcs.ps1") -ErrorAction SilentlyContinue
            Copy-Item -Force (Join-Path $mcsSrc "mcs.cmd") (Join-Path $parentDir "mcs.cmd") -ErrorAction SilentlyContinue
        }

        # 5. Install local Whisper.cpp + ggml-base.en.bin for live Simple Voice Chat -> Bot orders
        if (-not $SkipVoice) {
            $voiceDir = Join-Path $TargetServerDir "moderntekkit-voice"
            New-Item -ItemType Directory -Force -Path $voiceDir | Out-Null
            if (-not (Test-Path (Join-Path $voiceDir "whisper-cli.exe"))) {
                $wZip = Join-Path $tmpDir "whisper-bin-x64.zip"
                Download-File $WhisperBinUrl $wZip "whisper-bin-x64.zip"
                $wOut = Join-Path $tmpDir "whisper"
                Expand-ZipFast $wZip $wOut
                Get-ChildItem -Path $wOut -Recurse -File | Where-Object { $_.Extension -in @(".exe", ".dll") } | ForEach-Object {
                    Copy-Item -Force $_.FullName (Join-Path $voiceDir $_.Name)
                }
            }
            if (-not (Test-Path (Join-Path $voiceDir "ggml-base.en.bin"))) {
                Download-File $WhisperModelUrl (Join-Path $voiceDir "ggml-base.en.bin") "ggml-base.en.bin (148 MB)"
            }
        }

        # 6. EULA
        $eulaPath = Join-Path $TargetServerDir "eula.txt"
        if (-not (Test-Path $eulaPath) -or (Get-Content -Raw $eulaPath) -notmatch "eula=true") {
            if ($AcceptEula) {
                Set-Content -Path $eulaPath -Value "eula=true`n" -Encoding ASCII
            } else {
                $ans = Read-Host "Accept Minecraft EULA (https://aka.ms/MinecraftEULA)? [Y/n]"
                if (-not $ans -or $ans -match "^[Yy]") {
                    Set-Content -Path $eulaPath -Value "eula=true`n" -Encoding ASCII
                }
            }
        }

        $finalCount = (Get-ChildItem -Path $modsDir -Filter "*.jar" -ErrorAction SilentlyContinue | Measure-Object).Count
        Write-Host "`n[SERVER READY] Installed $finalCount server mods + Bots + Voice Chat (UDP 25566) + Whisper + Distant Horizons!" -ForegroundColor Green
        Write-Host "  Server folder : $TargetServerDir" -ForegroundColor White
        Write-Host "  RAM profile   : -Xms${minRam}G -Xmx${MaxRamGB}G ($GcProfile)" -ForegroundColor White
        Write-Host "  Start server  : $TargetServerDir\start-atm10-optimized.bat" -ForegroundColor Yellow
        Write-Host "  Ports         : TCP 25565 (Minecraft) + UDP 25566 (Simple Voice Chat)" -ForegroundColor White
    } finally {
        Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue
    }
}

function Join-BinaryParts([string[]]$PartPaths, [string]$OutPath) {
    $buf = New-Object byte[] (4 * 1024 * 1024)
    $outStream = [System.IO.File]::Open($OutPath, [System.IO.FileMode]::Create, [System.IO.FileAccess]::Write)
    try {
        foreach ($p in $PartPaths) {
            $inStream = [System.IO.File]::OpenRead($p)
            try {
                while (($read = $inStream.Read($buf, 0, $buf.Length)) -gt 0) {
                    $outStream.Write($buf, 0, $read)
                }
            } finally {
                $inStream.Close()
            }
        }
    } finally {
        $outStream.Close()
    }
}

function Install-AiModel {
    Write-Host "`n=== Installing Pre-Trained ATM10 v2 AI Model (atm10-qwen:4b, 98.3% held-out, GTX 1060 6GB+) ===" -ForegroundColor Green
    $ollama = Get-Command ollama -ErrorAction SilentlyContinue
    if (-not $ollama) {
        Write-Host "  Ollama is not installed on PATH yet." -ForegroundColor Yellow
        Write-Host "  Install Ollama first from: https://ollama.com/download/OllamaSetup.exe" -ForegroundColor White
        Write-Host "  Then re-run: .\install.ps1 -Mode Model" -ForegroundColor White
        return
    }

    $tmpDir = Join-Path $env:TEMP ("atm10pt_model_" + [guid]::NewGuid().ToString("N").Substring(0, 8))
    New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null

    try {
        $p1   = Join-Path $tmpDir "atm10-qwen4b-v2-q4_k_m.gguf.part1"
        $p2   = Join-Path $tmpDir "atm10-qwen4b-v2-q4_k_m.gguf.part2"
        $mm   = Join-Path $tmpDir "mmproj-f16.gguf"
        $mf   = Join-Path $tmpDir "Modelfile.gguf"
        $sums = Join-Path $tmpDir "SHA256SUMS.txt"
        $gguf = Join-Path $tmpDir "model-q4_k_m.gguf"

        Download-File "$ReleaseBase/SHA256SUMS.txt" $sums "SHA256SUMS.txt"
        Download-File "$ReleaseBase/Modelfile.gguf" $mf "Modelfile.gguf"
        Download-File "$ReleaseBase/atm10-qwen4b-v2-mmproj-f16.gguf" $mm "mmproj-f16.gguf (641 MB)"
        Download-File "$ReleaseBase/atm10-qwen4b-v2-q4_k_m.gguf.part1" $p1 "model-q4_k_m.gguf part 1/2 (1.28 GB)"
        Download-File "$ReleaseBase/atm10-qwen4b-v2-q4_k_m.gguf.part2" $p2 "model-q4_k_m.gguf part 2/2 (1.28 GB)"

        Write-Host "  Reassembling model-q4_k_m.gguf..." -ForegroundColor Cyan
        Join-BinaryParts @($p1, $p2) $gguf
        Remove-Item -Force $p1, $p2 -ErrorAction SilentlyContinue

        # Verify SHA256 against release manifest
        $expected = @{}
        Get-Content $sums | ForEach-Object {
            if ($_ -match "^([0-9a-fA-F]{64})\s+\*?(.+)$") {
                $expected[$Matches[2].Trim()] = $Matches[1].ToLowerInvariant()
            }
        }
        foreach ($pair in @(@("model-q4_k_m.gguf", $gguf), @("atm10-qwen4b-v2-mmproj-f16.gguf", $mm))) {
            $key = $pair[0]; $path = $pair[1]
            if ($expected.ContainsKey($key)) {
                Write-Host "  Verifying SHA256 for $key..." -ForegroundColor DarkGray
                $actual = (Get-FileHash -Algorithm SHA256 -Path $path).Hash.ToLowerInvariant()
                if ($actual -ne $expected[$key]) {
                    throw "SHA256 mismatch on $key! Expected $($expected[$key]), got $actual"
                }
            }
        }
        Write-Host "  SHA256 verified! Importing into Ollama as atm10-qwen:4b..." -ForegroundColor Cyan
        Push-Location $tmpDir
        try {
            & ollama create atm10-qwen:4b -f .\Modelfile.gguf
            if ($LASTEXITCODE -ne 0) { throw "ollama create failed ($LASTEXITCODE)" }
        } finally {
            Pop-Location
        }
        Write-Host "`n[MODEL READY] Registered 'atm10-qwen:4b' (3.41 GB Q4_K_M, num_ctx=4096) in Ollama!" -ForegroundColor Green
    } finally {
        Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue
    }
}

# --- Entrypoint ---
Write-Banner
if ($CheckOnly) {
    Test-ReleaseAssets
    exit 0
}

if ($Mode -eq "Menu") {
    Write-Host "Choose what to install:" -ForegroundColor Yellow
    Write-Host "  [1] Client (MultiMC / Prism Launcher - 472-mod ATM10 + Vulkan RT + AI Bots + Nostalgia Packs)"
    Write-Host "  [2] Dedicated Server (Optimized 461-mod ATM10 + AI Bots + Simple Voice Chat + Whisper + Distant Horizons)"
    Write-Host "  [3] AI Companion Model (atm10-qwen:4b v2 for Ollama - 3.4 GB, fits GTX 1060 6GB+)"
    Write-Host "  [4] Full Stack (Client + Dedicated Server + AI Model)"
    Write-Host "  [Q] Quit"
    Write-Host ""
    $pick = Read-Host "Select option [1-4, Q]"
    switch ($pick.Trim().ToUpperInvariant()) {
        "1" { $Mode = "Client" }
        "2" { $Mode = "Server" }
        "3" { $Mode = "Model" }
        "4" { $Mode = "All" }
        default { Write-Host "Cancelled."; exit 0 }
    }
}

if ($Mode -eq "Client" -or $Mode -eq "All") { Install-Client $ClientDir }
if ($Mode -eq "Server" -or $Mode -eq "All") { Install-Server $ServerDir }
if (($Mode -eq "Model" -or $Mode -eq "All") -and -not $SkipModel) { Install-AiModel }

Write-Host "`nAll selected installations complete! Have fun in ATM10 Path-Traced!" -ForegroundColor Green
