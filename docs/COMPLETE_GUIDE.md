# Complete Guide: All the Mods 10 Path-Traced + Pure-AI Recursive Bots (1.21.1 NeoForge)

This is the complete end-to-end user, server-admin, and AI-training guide for **All the Mods 10 Path-Traced + Bots** (`Minecraft 1.21.1`, `NeoForge 21.1.268`, fork of `AllTheMods/ATM-10` v8.7).

---

## Table of Contents

1. [Quick Start & 1-Click Install](#1-quick-start--1-click-install)
2. [Real-Time Vulkan Path Tracing & Nostalgia Texture Packs](#2-real-time-vulkan-path-tracing--nostalgia-texture-packs)
3. [In-Game Controls, Menus, & Pack Options](#3-in-game-controls-menus--pack-options)
4. [AI Companion Bots (Hybrid Rust+LLM & Voice Chat)](#4-ai-companion-bots-hybrid-rustllm--voice-chat)
5. [Pure-AI Raw Motor Mode & Verified Replay Recorder](#5-pure-ai-raw-motor-mode--verified-replay-recorder)
6. [Overnight Recursive "Learn While You Sleep" Training](#6-overnight-recursive-learn-while-you-sleep-training)
7. [Dedicated Server Tuning & Troubleshooting](#7-dedicated-server-tuning--troubleshooting)
8. [Developer Build & Verification Reference](#8-developer-build--verification-reference)

---

## 1. Quick Start & 1-Click Install

Run this single line in Windows PowerShell (no Rust, Gradle, Python, or Git needed):

```powershell
irm https://raw.githubusercontent.com/MrMcClean1/Minecraft-Modern-Tekkit-1.21.1-Pathtraced-With-Bots/main/install.ps1 | iex
```

Or clone the repository and double-click `install.bat`.

### Non-Interactive Install Modes

| Mode | Command | What It Installs |
| :--- | :--- | :--- |
| **Client** | `.\install.ps1 -Mode Client -ClientDir "C:\MultiMC\instances\ATM10-PT"` | MultiMC/Prism 1.21.1 NeoForge instance with ATM10 v8.7, Sodium, Distant Horizons, Simple Voice Chat, `moderntekkitpt-1.0.0.jar`, `moderntekkitbots-1.0.0.jar`, `rust_core.dll`, Alpha `1.1.2_01` and Beta `1.6.6` texture packs |
| **Server** | `.\install.ps1 -Mode Server -ServerDir "C:\MinecraftServer\ATM10-PT" -MaxRamGB 12 -AcceptEula` | Dedicated server with client-only mods quarantined, `moderntekkitbots-1.0.0.jar`, `rust_core.dll`, Simple Voice Chat (`UDP 25566`), Distant Horizons, Whisper CLI, Generational ZGC flags, and Beta No-Hunger + 3 persistent bots |
| **Model** | `.\install.ps1 -Mode Model` | Pre-trained `atm10-qwen:4b` Q4_K_M + `mmproj-f16` model into local Ollama |
| **All** | `.\install.ps1 -Mode All -ClientDir "..." -ServerDir "..." -AcceptEula` | Installs Client + Server + Model in one pass |

### Hardware Profiles
- **RTX 2060 / 3060 / 4070 / 5070 Ti (RT cores):** Uses **Path B** (`ModernTekkitPT` Vulkan Hardware Ray Tracing + NVIDIA SER + SVGF denoiser, toggle with `F6`). Built-in 512 KB LWJGL `MemoryStack` runs out-of-the-box on RTX 50-series GPUs.
- **GTX 1060 6GB / Non-RT GPUs:** Automatically detects `supports_hw_rt=false` via Rust `ash` and yields cleanly to vanilla/Sodium/Iris rendering while still running local Ollama (`minecraft-qwen:0.8b` or `atm10-qwen:4b`) and overnight training cleanly.

---

## 2. Real-Time Vulkan Path Tracing & Nostalgia Texture Packs

Press **`F6`** in-game to toggle or configure Path Tracing (or open `Path Tracer Options` from the Pause/Options menu).

### Path Tracer Features
- **Full Modded Geometry & Textures:** Uses `VoxelShape.toAabbs()` (up to 8 sub-boxes for pipes, cables, stairs, slabs, lanterns, torches) and live `BakedModel` 6-face sprite capture so all ~500 ATM10 mods render accurately.
- **Entities, Chests, Held Items, & Breaking Cracks:** Captures real `EntityRenderer` quads (vanilla + modded mobs, hurt red-flash, death animation), BlockEntityRenderers (chests, double chests, shulkers, signs), 2D/3D dropped items, dynamic held torches/lava/glowstone (including F5 third-person), and `destroy_stage_0..9` breaking cracks.
- **SVGF Temporal Denoiser + Entity Isolation:** Accumulates clean indirect bounces on static blocks while isolating moving entities (`geom.w >= 1.5`) so mobs and players stay sharp without ghosting.
- **Distant Horizons Depth Blend (`DH Blend`):** Sky-miss rays pass through cleanly to Distant Horizons LOD terrain beyond the ray-traced radius, with DH boxy clouds disabled in favor of volumetric Vulkan sky.
- **Per-Dimension Profiles:** Independent lighting, sky, and atmosphere presets for Overworld, The Nether, The End (void sky, no valley mist), Twilight Forest, and The Aether.
- **Effects Menu (`Effects...`):** Toggle Wet Surfaces, God Rays, Auto-Exposure, Cinematic Shader, Render Scale, Trace Distance, Style Presets, and Quality Presets.

### Alpha `1.1.2_01` & Beta `1.6.6` Nostalgia Texture Packs
- Included in the client install and rebuildable anytime with `python tools/build_nostalgia_packs.py`.
- Supports live hot-reload in Path Tracing mode (automatically clears biome tint caches and rebuilds the Vulkan atlas).
- Includes classic single & double chests, classic worn armor, transparent Alpha breaking cracks, 64x64 mirrored classic zombie skins, and Alpha grass/foliage color harmonization.

---

## 3. In-Game Controls, Menus, & Pack Options

All custom keybinds are chosen to have **zero overlap** across all ATM10 mod bindings:

| Key / Action | What It Opens |
| :--- | :--- |
| **Hold `;`** | 8-wedge **Radial Wheel** (quick bot orders, organize chests, home/spawn, pack menu) |
| **Tap `;`** | **Pack Options Screen** (full clickable UI for every pack feature and bot toggle) |
| **`F6`** | **Path Tracer Toggle / Options** |

### Pack Options & QoL Commands

| Feature | Command(s) | Notes |
| :--- | :--- | :--- |
| **Beta 1.7.3 Survival** | `/betasurvival`, `/betasurvival nohunger true\|false`, `/betasurvival nosprint true\|false`, `/betasurvival combat true\|false` | Hunger, sprinting, and combat are 100% independent toggles. Default on server: `betaNoHunger=true` (food heals hearts directly), `betaNoSprint=false` (sprinting enabled). |
| **Timber (Tree Felling)** | `/timber [always\|sneak\|off\|status]`, `/timber modded true\|false`, `/timber giant true\|false`, `/timber leaves true\|false`, `/timber houseguard true\|false` | Supports vanilla + modded ATM10 trees (including Twilight Forest, Aether, Regions Unexplored, Archwood, Menril, Willow). Giant 2x2+ / >64-log trees are OFF by default (opt-in). Hold Shift in `always` mode to chop a single log. |
| **World Amounts** | `/worldamounts`, `/worldamounts preset normal\|plenty\|hardcore`, `/worldamounts <key> <0.0..4.0>` | Scales ores, underground blocks, structures, mob spawns, and loot independently (also available in Create New World screen). |
| **Chest & Inventory Organizer** | `/sort`, `/deposit`, `/restock`, `/organize` | Component/NBT-safe sorting, optimal stack merging, hotbar `[0..8]` always protected, unsafe machine menus (furnace/anvil/brewing/etc.) guarded. |
| **Death Chest & Held Light** | Configured in `moderntekkitbots-common.toml` | Places a safe Death Chest on death; holding torches/glowstone/lava blocks nearby hostile spawns. |
| **JourneyMap Bot Markers** | Pack Options -> `Map: ON/OFF` & `Clear Death Marks` | Shows live bot markers on JourneyMap and includes a 1-click button to clear stuck death markers. |
| **Essentials & Factions** | `/sethome`, `/home`, `/back`, `/spawn`, `/tpa <player>`, `/tpaccept`, `/f info\|create\|claim\|unclaim` | Essentials enabled by default; Factions off by default. |
| **Goals & 6-Era Museum** | `/goals`, `/museum build` | Tracks Chapter 6 pack progression and builds the 6-Era Minecraft History Museum near you. |

---

## 4. AI Companion Bots (Hybrid Rust+LLM & Voice Chat)

Three persistent `FakePlayer` companions (**`Ada`**, **`Steve`**, **`Brock`**) auto-spawn on server startup and persist their positions across restarts in `config/moderntekkit-roster.properties`.

### Hybrid Mode Architecture (Default When Playing)
- **Rust FFM Core (`rust_core.dll`, Java 21 FFM API):**
  - `bot-nav`: Off-heap chunk section sync (strictly non-blocking `getChunkNow`, zero sync chunk-gen hitches) + async 3D A* pathfinding.
  - `bot-planner`: Streaming 85,500+ recipe ATM10 crafting DAG + EMC solver (`<0.05 ms` per query).
  - `bot-memory`: Episodic spatial memory, failure reflections, and skill macros.
  - `bot-voice`: 48 kHz -> 16 kHz FIR decimation + VAD for Simple Voice Chat.
- **Ollama Strategic Brain (`atm10-qwen:4b`):** Uses Ollama's native JSON Schema `format` grammar across 11 tools (`idle`, `follow`, `mine`, `craft_plan`, `inspect_machine`, `feed_machine`, `collect_machine`, `recall_memory`, `run_skill`, `defend`, `explore`).
- **Machine Doctor 2.0:** Universal NeoForge Capabilities inspector supporting Mekanism, Create 6, AE2, Modern Industrialization, Powah, Hephaestus Forge, and more.
- **Voice Orders:** Speak naturally via Simple Voice Chat (`UDP 25566`); audio is filtered by Rust VAD and transcribed locally by `whisper-cli.exe` straight into bot orders (say a bot's name or speak within 24 blocks).
- **Silent by Default:** Bots stay silent in chat unless you speak to them directly in chat or voice (toggleable in Pack Options or `/bot silent false`).

### Bot Commands

| Command | Description |
| :--- | :--- |
| `/bot status` | Shows Rust FFM status, recipe DAG count, active bots, LLM endpoint, and Pure-AI / Auto-Learn / Overnight status |
| `/bot spawn <name>` | Spawns a companion bot next to you |
| `/bot doctor` | Diagnoses the modded machine you are looking at (energy, fluids, items, multiblock issues) |
| `/bot feed [item]` / `/bot collect` | Feeds items into or collects finished outputs from the looked-at machine |
| `/bot plan <item> <count>` | Runs the Rust 85k-recipe DAG solver for any vanilla or ATM10 item |
| `/bot organize` | Organizes chests within 8 blocks |
| `/bot silent true\|false` | Keeps bots silent in chat unless spoken to (default `true`) |
| `/bot tablist true\|false` | Shows or hides bots in the multiplayer TAB player list (default `true`) |
| `/bot minimap true\|false` | Shows or hides bots on JourneyMap minimap/fullscreen map (default `true`) |
| `/bot offload <http://ip:11434> [model]` | Offloads bot LLM calls to another PC's Ollama GPU with automatic failover (`/bot offload off` disables) |

---

## 5. Pure-AI Raw Motor Mode & Verified Replay Recorder

Unlike Hybrid Mode (where Rust A* walks and mines), **Pure-AI Mode** (`PureAiController.java`) gives the AI model **direct raw controller inputs** with zero scripted pathfinding or combat loops.

### How Pure-AI Mode Sees and Acts
1. **Egocentric Observation (~150 tokens):**
   - Bot position, yaw/pitch, HP, food, ground/water state, held item, hotbar, goal, and previous step reward (`last_r`).
   - Raycast crosshair target (for example `LOOK oak_log@1.8` or `LOOK gravel@0.5`).
   - Compact 5x3x5 egocentric voxel grid rotated to the bot's facing direction (`.` air, `#` solid, `W` water, `L` lava, `O` ore, `T` log, `M` machine/chest, `H` hazard, `?` unloaded).
   - Nearest 6 entities within 14 blocks (`!` hostile, `$` dropped item, distance and relative angle).
2. **Strict JSON Raw Motor Output (via `minecraft-qwen:0.8b`):**
   `{forward, strafe, dyaw, dpitch, jump, sneak, sprint, attack, use, hotbar, duration_ticks, say}`
3. **Tick-by-Tick Physics Execution:** Smooth yaw/pitch rotation, walk/sprint/sneak physics, 1-block jump/step-up, gravity, item pickup magnet, melee combat, block harvesting, food eating, and block placement (all guarded by `level.isLoaded(pos)`).

### Verified-Reward Replay Recorder (`ReplayRecorder.java`)
Every completed motor chunk is scored objectively from real Minecraft server state deltas and streamed asynchronously (0 ms tick overhead) to `<server>/moderntekkit-replay/episodes-YYYY-MM-DD.jsonl`:

| Event | Verifiable Reward |
| :--- | :--- |
| Raw resource/block gained | `+1.0` each (cap `+4.0`/step) |
| Crafted/high-value/modded item gained | `+2.0` each (cap `+6.0`/step) |
| Experience level gained | `+3.0` per level (cap `+6.0`/step) |
| Attempted `attack` or `use` succeeded | `+0.50` |
| Meaningful movement (`>= 1.25` blocks) with no damage | `+0.25` |
| Attempted `attack` or `use` missed | `-0.35` |
| Stuck / zero progress | `-0.50` |
| Damage taken | `-1.50` per heart |
| Death | `-5.00` |

Episodes with `reward >= +0.45` are labeled **`win`**, `<= -0.35` are labeled **`fail`**, and human gameplay transitions (when `recordPlayerDemos = true`) are logged anonymously as **`human_demo`** (zero usernames/PII).

### Pure-AI & Learning Commands (Also Clickable in `;` Pack Options)
- `/bot pureai true|false` (switch live bots between Pure-AI raw motor control and Hybrid Rust+LLM mode)
- `/bot autolearn true|false` (enable or pause verified replay JSONL recording)
- `/bot overnight true|false` (enable or disable 0-player overnight server Pure-AI play; default `false` in tracked config)
- `/bot sleep` (flush replay buffer and write `sleep_trigger.json` to request a training cycle)

---

## 6. Overnight Recursive "Learn While You Sleep" Training

The recursive trainer ([tools/model-training/sleep_train.py](file:///C:/MinecraftBetaRaytracing/moderntekkit-pt/tools/model-training/sleep_train.py)) turns collected replay JSONL episodes into better models without forgetting ATM10:

### How Each Sleep Cycle Works
1. **Kill-Switch & Readiness Gate:** Exits immediately if `"enabled": false` or if fewer than `min_new_episodes` (default `24`) new episodes were collected.
2. **Deduplicated Ingestion:** Tracks episode hashes in `sleep_state.json` so old episodes are never redundantly re-trained.
3. **Anti-Forgetting 70/30 Mix + Multi-Objective Training:**
   - **Rejection-Sampled SFT:** Mixes **30%** verified winning replay episodes + human demos with **70%** core anchor examples (`pi-08b-train-v2.jsonl`, `atm10-train-v2.jsonl`, `planner-train-v3.jsonl`, `quest-train-v4.jsonl`).
   - **DPO (`--mode sft_dpo`, default):** Pairs winning actions against failing actions (for example mining a block within reach vs swinging out of reach or walking into a wall) so the model learns what to avoid.
   - **Optional GRPO (`--mode grpo`):** Generates 4 candidate motor completions per observation and optimizes directly against the deterministic physics/safety verifier.
   - **Hardware Auto-Detection:** Uses `BF16 + 4-bit NF4 QLoRA` on RTX 30/40/50 GPUs and automatically switches to `FP16 LoRA` (`batch=1`, `grad_accum=8`, `max_seq=768`, gradient checkpointing) on Pascal `sm_61` GPUs like the **GTX 1060 6GB**.
   - **Recursive Chaining:** Chains from the last promoted adapter (`vN` -> `v(N+1)`).
4. **Automated Eval Gate & Rollback Protection:**
   - Runs a deterministic held-out suite testing Pure-AI motor safety/skills (lava avoidance, mining logs/ores, eating when hurt, jumping ledges, fighting zombies) + ATM10 planner anchor holdout.
   - **Promotes ONLY if `candidate_score >= baseline_score` and `>= 0.80`**. On regression, rolls back automatically and leaves the previous model untouched.
5. **GGUF Export & Ollama Registration:** Merges LoRA -> FP16 -> `llama.cpp` `Q4_K_M` GGUF and registers the upgraded model into Ollama.

### Option A: Standalone Dedicated Server "Sleep Shift" (`sleep_shift_server.ps1`)
Ideal for a dedicated server PC with **16 GB RAM + GTX 1060 6GB** (runs 100% standalone so your main desktop can stay turned off at night):
1. All night until 3:00 AM: ATM10-PT runs with up to 2 Pure-AI bots at 1 Hz inside force-loaded 3x3 chunk arenas, collecting verified episodes (`moderntekkit-replay/`).
2. At 3:00 AM: `ModernTekkit-Server-SleepShift` checks that enough new episodes exist, pauses ATM10-PT and Ollama to free ~11 GB RAM and ~5.8 GB VRAM, runs `sleep_train.py --target 0.8b --mode sft_dpo`, and inside a guaranteed `finally` block restarts Ollama (registering any newly promoted `minecraft-qwen:0.8b`) and relaunches ATM10-PT before morning.

```powershell
# Enable daily 3:00 AM standalone Sleep Shift on the server
powershell -NoProfile -ExecutionPolicy Bypass -File D:\AI\sleep-trainer\scripts\sleep_shift_server.ps1 -Enable -Hour 3

# Disable anytime (1 command)
powershell -NoProfile -ExecutionPolicy Bypass -File D:\AI\sleep-trainer\scripts\sleep_shift_server.ps1 -Disable

# Check status, dry-run, or run immediately
powershell -NoProfile -ExecutionPolicy Bypass -File D:\AI\sleep-trainer\scripts\sleep_shift_server.ps1 -Status
powershell -NoProfile -ExecutionPolicy Bypass -File D:\AI\sleep-trainer\scripts\sleep_shift_server.ps1 -DryRun
powershell -NoProfile -ExecutionPolicy Bypass -File D:\AI\sleep-trainer\scripts\sleep_shift_server.ps1 -RunNow
```

### Option B: Separate RTX Training PC (`manage_overnight_training.ps1`)
Use this when you want a separate RTX 16 GB+ PC to pull replay episodes over LAN and train `0.8b`, `4b`, or `both` (including `--mode grpo`):

```powershell
# Enable on an RTX workstation (stores host paths in gitignored sleep_config.local.json)
powershell -NoProfile -ExecutionPolicy Bypass -File tools\model-training\manage_overnight_training.ps1 -Enable -Hour 3 -Target both -Mode sft_dpo -ServerReplayPath "\\<SERVER_IP>\c\MinecraftServer\ATM10-PT\moderntekkit-replay"

# Disable anytime (1 command)
powershell -NoProfile -ExecutionPolicy Bypass -File tools\model-training\manage_overnight_training.ps1 -Disable

# Trigger a manual 4B training run anytime
powershell -NoProfile -ExecutionPolicy Bypass -File tools\model-training\manage_overnight_training.ps1 -RunNow -Target 4b -Mode sft_dpo
```

---

## 7. Dedicated Server Tuning & Troubleshooting

- **16 GB RAM Server Memory Budget:** Generational ZGC (`-Xms4G -Xmx12G -XX:+UseZGC -XX:+ZGenerational`), `view-distance=8`, `simulation-distance=6`, Distant Horizons server generator capped at `SURFACE_ONLY` + `1` thread, and zero blocking `.getChunk()` calls in bot code.
- **Overnight Forced Chunks:** When `overnightTrainingEnabled = true` and 0 real players are online, active overnight bots force-load only a 3x3 chunk arena around their anchor; all chunk tickets are automatically released when overnight mode is disabled, when a human player joins, or on server shutdown.
- **Windows Ollama NTFS Junction Gotcha:** On Ollama `0.40+`, if `C:\Users\<user>\.ollama` is an NTFS junction/symlink to another drive (such as `D:\AI\ollama-c`), Ollama's manifest loader can log `bad manifest ... The system cannot find the path specified`. Fix by setting the real canonical path in `OLLAMA_MODELS` (for example `setx OLLAMA_MODELS "D:\AI\ollama-c\models"`).
- **Pascal GPU (`sm_61`, GTX 1060) PyTorch Note:** Newer PyTorch `cu128` wheels dropped `sm_61` kernels. Use Python `3.12` + `torch==2.6.0` from `--index-url https://download.pytorch.org/whl/cu124` for native GTX 1060 CUDA training.

---

## 8. Developer Build & Verification Reference

```powershell
# 1. Build native Rust FFM core
cd rust-core
cargo build --release -p rust-core
cd ..

# 2. Build NeoForge 21.1.268 jars
.\gradlew.bat :bots:jar :pathtracer:jar --no-daemon

# 3. Run all verification suites
python tools/verify_invariants.py   # 19/19 formal invariants
python tools/pbt_suite.py           # 30/30 property-based & regression suites
python tools/bench_100x.py          # Rust FFM & streaming DAG microbenchmarks
```

For headless muted live Vulkan Path Tracing regression screenshots:
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools/run_headless_client_pt_test.ps1
```
