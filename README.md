# All the Mods 10 Path-Traced + Rust FFM AI Bots (Fork of AllTheMods/ATM-10)

A public fork of **[AllTheMods/ATM-10](https://github.com/AllTheMods/ATM-10)** (ATM10 **v8.7**, Minecraft **1.21.1**, NeoForge **21.1.268**, **498 mods**) extended with:

1. **Real-Time Vulkan Hardware Ray Tracing + SER (`pathtracer/` -> `moderntekkitpt-1.0.0.jar`):**
   - Client-only (`Dist.CLIENT`) Vulkan Hardware-RT pipeline (`VK_KHR_ray_tracing_pipeline` + NVIDIA Shader Execution Reordering) with OpenGL fallback, live `BakedModel` sprite atlas capture, entity/item RT capture, 5x5 bilateral denoiser + ACES tonemapper, and live resource-pack reload.
   - Zero fragile internal Minecraft mixins (`RenderLevelStageEvent.Stage.AFTER_LEVEL`), coexisting cleanly with ATM10's Sodium, Iris (`shaderPack=` off by default), Flywheel/Create 6, ModernFix, and FerriteCore.
   - Toggle in-game anytime with **`F6`**.
2. **Rust FFM Autonomous AI Companions & Pack Options (`bots/` + `rust-core/` -> `moderntekkitbots-1.0.0.jar` + `rust_core.dll`):**
   - Native Rust off-heap core via Java 21 Foreign Function & Memory (FFM) API: 3D A* pathfinding, 50,000+ recipe ATM10 crafting DAG solver, episodic spatial memory, and voice VAD/DSP.
   - **Hybrid Client/Server LLM Offload (`/bot offload <http://client-ip:11434>`):** Offloads 100% of bot LLM inference onto an RTX client gaming PC's Ollama server to save server RAM/VRAM, with seamless failover to server-local Ollama (`tools/Modelfile.atm10-qwen4b`) and deterministic Rust fallback.
   - **ATM10 Progression & Through-the-Ages Museum:** Tracks 25 ATM10 milestones (Create 6, Mekanism, AE2, Modern Industrialization, Mystical Agriculture, Productive Bees, Powah!, Industrial Foregoing, Forbidden & Arcanus, Ars Nouveau, Iron's Spells, Allthemodium, Vibranium, Unobtainium, Twilight Forest, The Aether, ATM Star, and the 6-Era History Museum).
   - **Controls & UI:** Hold **`H`** for the 8-wedge Radial Wheel, tap **`H`** (or click **`ATM10 PT...`** in Pause/Options) for Pack Options including independent Beta Survival toggles (`betaNoHunger`, `betaNoSprint`, `betaCombat`), Timber, Death Chest, World Amounts presets, and Essentials.
3. **16 GB Dedicated Server Optimization & Client Offloading (`pack/server-optimized/`, `tools/optimize_atm10_server.py`):**
   - Automatically strips 9 remaining client-only jars accidentally shipped in ATM10 `ServerFiles-8.7.zip` (468 -> 459 active server jars + `moderntekkitbots`), configures Java 21 Generational ZGC (`-Xms6G -Xmx9G -XX:SoftMaxHeapSize=7G`) or low-pause G1GC, enables ModernFix low-RAM mixins, and tunes `server.properties` for 4C/8T 16 GB DDR3 servers.
   - See [docs/ATM10_SERVER_OPTIMIZATION_AND_OFFLOAD.md](docs/ATM10_SERVER_OPTIMIZATION_AND_OFFLOAD.md).
4. **Alpha `1.1.2_01` & Beta `1.6.6` Nostalgia Texture Packs (`tools/build_nostalgia_packs.py`):**
   - Path-tracer-compatible nostalgia resource packs with automatic live texture reload into Vulkan RT.

## Quick Start

### Dedicated Server (Optimized ATM10 v8.7 + Bots)
```powershell
.\pack\install-pack.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -GcProfile zgc
# Optional: offload bot LLM to your RTX client PC:
.\pack\install-pack.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -GcProfile zgc -ClientOffloadUrl "http://<CLIENT_PC_IP>:11434"
```

### Client (MultiMC / Prism Launcher)
1. Import official ATM10 v8.7 using `pack/manifest.json` (CurseForge Project `925200`, File `10130060`, NeoForge `21.1.268`).
2. Run the client overlay installer to add `moderntekkitpt-1.0.0.jar`, `moderntekkitbots-1.0.0.jar`, `rust_core.dll`, and the Alpha/Beta nostalgia texture packs:
```powershell
.\pack\install-pack.ps1 -ClientInstanceDir "C:\Path\To\MultiMC\instances\ATM10-PT"
```

## Syncing Upstream ATM10 Updates
```bash
git fetch upstream
git merge upstream/main
```

## Credits & Upstream License
- All upstream ATM10 configs, KubeJS scripts, datapacks, quests, and modpack curation belong to the **[All The Mods Team (AllTheMods/ATM-10)](https://github.com/AllTheMods/ATM-10)**. Third-party mod jars are never bundled in this repository and are downloaded directly from CurseForge by your launcher or server installer.
- Custom modules (`pathtracer/`, `bots/`, `rust-core/`, `tools/`, `pack/server-optimized/`) are MIT licensed (see `LICENSE`).
- Contributions to `main` are accepted via pull request from forks only (see `CONTRIBUTING.md`).
