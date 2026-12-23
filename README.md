# All the Mods 10 Path-Traced + Rust FFM AI Bots (Fork of AllTheMods/ATM-10)

A public fork of **[AllTheMods/ATM-10](https://github.com/AllTheMods/ATM-10)** (ATM10 **v8.8**, Minecraft **1.21.1**, NeoForge **21.1.268**, **498 mods**; v8.7 backup preserved on `backup/atm10-8.7` / `v8.7-backup`) extended with real-time Vulkan Hardware Ray Tracing, native Rust FFM autonomous AI companions, Pure-AI raw-motor recursive self-learning, live Simple Voice Chat + Whisper voice commands, Distant Horizons, Beta 1.7.3 survival toggles, and Alpha/Beta nostalgia texture packs.

> **Full Documentation:** See **[docs/COMPLETE_GUIDE.md](docs/COMPLETE_GUIDE.md)** for the complete user, Path Tracing, AI Bot, Pure-AI Recursive Sleep-Training, Server Setup, and Troubleshooting guide.

## 1-Click Easy Install (Zero Build Tools Required)

Run this single line in Windows PowerShell (no Rust, Gradle, Python, or Git needed):

```powershell
irm https://raw.githubusercontent.com/MrMcClean1/Minecraft-Modern-Tekkit-1.21.1-Pathtraced-With-Bots/main/install.ps1 | iex
```

Or clone/download this repository and double-click **`install.bat`**.

The interactive installer sets up any combination of:
1. **Client (MultiMC / Prism Launcher):** Builds a ready-to-launch 477-mod `ATM10 PT + Bots (1.21.1)` instance with official ATM10 v8.8 + Sodium `0.8.15` + Distant Horizons `3.4.1` + Simple Voice Chat `2.6.22` + `moderntekkitpt-1.0.0.jar` + `moderntekkitbots-1.0.0.jar` + `rust_core.dll` + Alpha `1.1.2_01` and Beta `1.6.6` nostalgia texture packs.
2. **Dedicated Server (Optimized for 16 GB RAM):** Downloads ATM10 v8.8 `ServerFiles-8.8.zip`, quarantines client-only jars, installs `moderntekkitbots-1.0.0.jar` + `rust_core.dll` + Simple Voice Chat (`UDP 25566`) + Distant Horizons (`3.4.1`) + local `whisper-cli.exe` (`ggml-base.en.bin`), enables Beta No-Hunger + Sprinting + 3 persistent bots (`Ada`, `Steve`, `Brock`), tunes Generational ZGC (`-Xms4G -Xmx12G`), and installs the `mcs` CLI.
3. **Pre-Trained AI Model (`atm10-qwen:4b` v2):** Downloads the Qwen3.5-4B Q4_K_M + `mmproj-f16` model (`3.41 GB`, `num_ctx=4096`, `98.3%` held-out accuracy vs `49.2%` base, fits GTX 1060 6 GB+) from GitHub Releases, verifies SHA256, and registers `atm10-qwen:4b` in Ollama.

### Non-Interactive CLI Examples

```powershell
# Client MultiMC / Prism install
.\install.ps1 -Mode Client -ClientDir "C:\MultiMC\instances\ATM10-PT"

# Optimized 12 GB RAM Dedicated Server + Voice Chat + Whisper
.\install.ps1 -Mode Server -ServerDir "C:\MinecraftServer\ATM10-PT" -MaxRamGB 12 -AcceptEula

# Pre-trained atm10-qwen:4b v2 model into Ollama
.\install.ps1 -Mode Model

# Full stack (Client + Server + Model)
.\install.ps1 -Mode All -ClientDir "C:\MultiMC\instances\ATM10-PT" -ServerDir "C:\MinecraftServer\ATM10-PT" -AcceptEula
```

## Key Features

1. **Real-Time Vulkan Hardware Ray Tracing + SER (`pathtracer/` -> `moderntekkitpt-1.0.0.jar`):**
   - Client-only (`Dist.CLIENT`) Vulkan Hardware-RT pipeline (`VK_KHR_ray_tracing_pipeline` + NVIDIA Shader Execution Reordering) with real `VoxelShape.toAabbs()` non-cube modded block geometry (`2,048` box slots), live `BakedModel` sprite atlas capture, entity/item RT capture, dynamic held-item lighting, 5x5 bilateral denoiser + ACES tonemapper, and live resource-pack reload.
   - Coexists cleanly with Sodium `0.8.15`, Distant Horizons `3.4.1` (sky-miss pass-through reveals far LOD terrain behind foreground RT chunks), Flywheel/Create 6, ModernFix, and FerriteCore.
   - Includes a dedicated 512 KB Vulkan `MemoryStack` (`VkBase.runWithBigLwjglStack`) so RTX 50-series GPUs work out of the box with zero special launcher JVM flags.
   - Toggle in-game anytime with **`F6`**.

2. **Rust FFM Autonomous AI Companions (`bots/` + `rust-core/` -> `moderntekkitbots-1.0.0.jar` + `rust_core.dll`):**
   - Native Rust off-heap core via Java 21 Foreign Function & Memory (FFM) API: 3D A* pathfinding, 85,500+ recipe streaming ATM10 crafting DAG solver (`<0.05 ms` queries), episodic spatial memory, and 48 kHz -> 16 kHz voice VAD/FIR DSP.
   - **11-Tool Autonomy + Machine Doctor 2.0:** Universal NeoForge Capabilities (`feed_machine`, `collect_machine`, `inspect_machine`, `/bot feed [item]`, `/bot collect`) with 100% item conservation and 5x5x5 multiblock diagnostics (Mekanism Fission/Turbine/SPS, MI Blast Furnace, Hephaestus Forge, Powah Energizing Orb, Create Mixer/Press, AE2 Inscriber).
   - **Live Simple Voice Chat -> Rust VAD -> Whisper:** `@ForgeVoicechatPlugin` (`UDP 25566`) decodes 48 kHz Opus mic packets into Rust VAD and local `whisper-cli.exe` to issue natural voice orders straight to `Ada`, `Steve`, and `Brock`.
   - **Hybrid Client/Server LLM Offload (`/bot offload <http://client-ip:11434>`):** Offloads bot LLM inference onto an RTX client PC's Ollama server with automatic failover to server-local Ollama (`atm10-qwen:4b`) and deterministic Rust fallback.
   - **Controls & UI (Zero-Conflict Defaults):** Hold **`;`** for the 8-wedge Radial Wheel, tap **`;`** (or click **`ATM10 PT...`** in Pause/Options) for Pack Options including independent Beta 1.7.3 Survival toggles (`betaNoHunger`, `betaNoSprint`, `betaCombat`), Timber (enabled for vanilla & modded trees; extra-large 2x2+ / >64-log trees skipped by default with an opt-in toggle), Death Chest, World Amounts presets, Essentials, Factions, and the 6-Era History Museum. Both **`;`** and **`F6`** have zero keybind overlaps across all 573 ATM10 bindings.

3. **Pure-AI Raw Motor Mode & Recursive "Learn While You Sleep" Training (`PureAiController` + `ReplayRecorder` + `tools/model-training/sleep_train.py`):**
   - Toggleable raw-motor Pure-AI mode (`/bot pureai true|false`) driven directly from egocentric 5x3x5 voxel slices + entity radar with zero scripted A* navigation.
   - Lock-free `ReplayRecorder` scoring every action with objective Minecraft-verified rewards (`+1` raw items, `+2` crafted/modded items, `+3` XP, `-0.5` stuck, `-1.5/heart` damage, `-5` death) plus anonymized human gameplay demos.
   - Toggleable overnight server collection (`/bot overnight true|false`) + standalone `sleep_shift_server.ps1` (fits 16 GB RAM / GTX 1060 6GB via `FP16` LoRA) and dual-PC `manage_overnight_training.ps1` (RTX `BF16` 4-bit QLoRA SFT/DPO/GRPO, 70/30 anti-forgetting anchor mix, Eval Gate with automatic rollback, GGUF export to Ollama).

4. **Alpha `1.1.2_01` & Beta `1.6.6` Nostalgia Texture Packs:**
   - Path-tracer-compatible nostalgia resource packs included in the GitHub Release and rebuildable via [tools/build_nostalgia_packs.py](tools/build_nostalgia_packs.py).

## Building From Source (Developers)

```powershell
# 1. Build native Rust FFM core
cd rust-core
cargo build --release -p rust-core
cd ..

# 2. Build NeoForge 21.1.268 jars
.\gradlew.bat :bots:jar :pathtracer:jar --no-daemon

# 3. Run formal invariants (19/19) + PBT & Rust FFI regression suite (30/30) + live Vulkan test
python tools/verify_invariants.py
python tools/pbt_suite.py
.\gradlew.bat :pathtracer:runPtLiveTest --no-daemon
```

## Syncing Upstream ATM10 Updates

```bash
git fetch upstream
git merge upstream/main
```

## Credits & Upstream License
- All upstream ATM10 configs, KubeJS scripts, datapacks, quests, and modpack curation belong to the **[All The Mods Team (AllTheMods/ATM-10)](https://github.com/AllTheMods/ATM-10)**. Third-party mod jars are never bundled in this repository and are downloaded directly from CurseForge/Modrinth by the installer.
- Custom modules (`pathtracer/`, `bots/`, `rust-core/`, `tools/`, `pack/server-optimized/`, `install.ps1`, `install.bat`) are MIT licensed (see `LICENSE`).
- Contributions to `main` are accepted via pull request from forks only (see `CONTRIBUTING.md`).
