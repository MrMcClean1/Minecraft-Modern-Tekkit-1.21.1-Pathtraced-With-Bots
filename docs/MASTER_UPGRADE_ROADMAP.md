# Minecraft Path Tracing & Autonomous AI Bots: Master Upgrade, Architecture & Implementation Plan

> [!NOTE]
> Grounded against all 7 live repositories (`moderntekkit-pt`, `tekkitsmp-pt`, `betapt`, `modpack-repo`, `alphapt`, `classicpt`, and private `Dedicated Server PC-server-manager`), local MultiMC instances, Dedicated Server PC hardware (`i7-3820`, `16 GB RAM`, `GTX 1060 6GB`), RTX client hardware (`RTX 5070 Ti`), and 2026 Minecraft/rendering/local-LLM ecosystems.
> Nothing has been deleted from GitHub, Google Drive, or local archives.

---

## 0. Current Ecosystem Snapshot & Backup Status

All **7 Git repositories** are clean, verified, and backed up to GitHub:

| Repository | Era / Role | Latest Commit | Visibility | Parity Status |
|---|---|---|---|---|
| `moderntekkit-pt` | ATM10 v8.8 (`1.21.1` NeoForge, `501` mods, Rust FFM, Dual-Model AI, Vulkan PT) | `f2e6675` | Public (0 PII) | **Reference Flagship** |
| `tekkitsmp-pt` | Tekkit SMP (`1.12.2` Forge / Cleanroom Java 25, Vulkan PT + Bots) | `5ba064c` | Public (0 PII) | Smart threat ranges synced; needs deep unbury + sprint guard |
| `alphapt` | Alpha `1.1.2_01` (Ploceus/Loom, Vulkan PT + Selective Hybrid Bots) | `42c692e` | Public (0 PII) | Smart threat ranges synced; needs deep unbury + sprint guard |
| `betapt` | Beta `1.7.3` (Vulkan PT + `rr_guides.comp` / `NvFeatures` Streamline + Bots) | `355d0f3` | Public (0 PII) | **Has DLSS-RR prototype**; behind on smart combat ranges + unbury |
| `modpack-repo` | BetaPT Industrial Exploration Modpack (`b1.7.3`) | `1c4d730` | Public (0 PII) | Behind on smart combat ranges + unbury |
| `classicpt` | Classic `0.30` & Indev (`2009-2010`) Vulkan PT + Pure-AI Bots | `9712cd8` | Public (0 PII) | Oldest bot stack (Dec 4); needs 2-tier Pure-AI schema alignment |
| `Dedicated Server PC-server-manager` | Private Desktop Control Center (`tkinter` + SSH + live GPU/Ollama + server scripts backup) | Updated today | **Private** | Live GPU/Ollama telemetry; ready for bot telemetry & automation |

```mermaid
flowchart LR
    subgraph Client["RTX 5070 Ti Client PC"]
        MMC["MultiMC Instances (Classic -> ATM10 v8.8)"]
        VK["Vulkan HW Path Tracer (SVGF -> ReSTIR + DLSS-RR)"]
        GUI["Dedicated Server PC Server Manager (Private GUI)"]
        TRAIN["RTX LoRA Trainer (4B & 0.8B -> Q4_K_M GGUF)"]
    end

    subgraph Server["Dedicated Server PC (i7-3820 / 16GB / GTX 1060 6GB)"]
        ATM["ATM10 v8.8 Server (12GB max, Rust FFM 86k DAG)"]
        OLL["Ollama Dual-Pinned GPU (4B 3.1GB + 0.8B 651MB)"]
        SLEEP["3:00 AM Sleep-Shift Eval-Gated Trainer (D:\\AI\\sleep-trainer)"]
    end

    MMC <--> ATM
    ATM <--> OLL
    ATM --> SLEEP
    SLEEP --> OLL
    TRAIN -->|GGUF + Adapter Sync| SLEEP
    GUI <-->|SSH + Win32_Process| Server
```

---

## 1. New Minecraft Versions & Era Expansion

Current era coverage: **Classic (`0.24`/`0.30`) -> Indev -> Alpha (`1.1.2_01`) -> Beta (`1.7.3`) -> `1.12.2` (Tekkit SMP) -> `1.21.1` (ATM10 v8.8)**.

### 1.1 Priority 1: Minecraft `1.7.10` (Golden Age / GTNH or Tech-Magic PT Pack)

- **Why it wins:** `1.7.10` is the single largest gap in your timeline (*Thaumcraft 4*, *Witchery*, *Tinkers' Construct 1*, *RotaryCraft*, *IndustrialCraft 2 Experimental*, *Galacticraft*, *GregTech: New Horizons*).
- **2026 Technical Blueprint:**
  - **Runtime:** Java 21 or Java 25 via **`lwjgl3ify` (3.0.25+)** instead of legacy Java 8/LWJGL 2. This unlocks LWJGL 3 Vulkan bindings directly (matching your `TekkitSMP-J25` architecture) and eliminates Java 8 GC pauses.
  - **Rendering Compatibility:** Use **Angelica** (GTNH's Sodium/Iris backport with OpenGL 3.3 Core Profile FFP emulation; do NOT install OptiFine) as the vanilla/modded compatibility layer, OR hook your Vulkan `VkLive` tracer directly at the chunk-mesher / world-capture boundary (just like `tekkitsmp-pt` does on 1.12.2) while letting Angelica handle HUD/GUI and modded TESR capture.
  - **Bot Architecture:** Reuse `tekkitsmp-pt`'s Forge `FakePlayer` + **3-Layer Chain-of-Action** (`atm10-qwen:4b` or a fine-tuned `gtnh-qwen:4b` + shared `minecraft-qwen:0.8b` motor controller). For GTNH specifically, export GregTech's massive recipe graph (`100k+` recipes) via streaming JSON into your existing **Rust FFM Recipe DAG** (`rust_core.dll`) so bots solve multi-tier GregTech crafting trees in `< 1 ms`!
- **Estimated Effort & Risk:** Medium-High (2-3 focused sessions for a clean `1.7.10` tech-magic pack; extra recipe-hook work if targeting full GTNH). Low runtime risk because `lwjgl3ify` + Java 21/25 is battle-tested in 2026.

### 1.2 Priority 2: Minecraft `1.2.5` (Tekkit Classic PT)

- **Why it wins:** Bridges `Beta 1.7.3` and `1.12.2` with the iconic *Equivalent Exchange 2* (original EMC loops), *RedPower 2*, *IC2*, *BuildCraft 3*, and *ComputerCraft*.
- **2026 Technical Blueprint (Two Viable Paths):**
  - **Path A (Authentic `1.2.5` Jar Instance):** Runs strictly on **Java 8 + LWJGL 2** (closed-source *RedPower 2* blocks clean LWJGL 3 / Java 21 migration). Because LWJGL 2 lacks native Vulkan bindings, our path tracer would either use a **small native C/Rust Vulkan sidecar DLL (`pt_native.dll`)** called over JNI (keeping LWJGL 2 untouched while rendering via external Vulkan shared texture!) OR stay OpenGL compute-shader path tracing.
  - **Path B (Faithful Modern Remake on `1.21.1` NeoForge / `1.12.2` Cleanroom):** Build a curated lightweight "Tekkit Classic PT" pack (~40 mods: *ProjectE*, *IC2 Classic / Tech Reborn*, *BuildCraft / Pipez*, *CC: Tweaked*, *ProjectRed*) on top of your already-proven `moderntekkit-pt` or `tekkitsmp-pt` engine. Gives instant hardware RT, DLSS-RR, Rust FFM bots, and Java 25 with 10x less maintenance.
- **Recommendation:** Do **Path A** only if you specifically want authentic untouched 2012 *RedPower 2* / *EE2* mechanics (using a tiny JNI Vulkan bridge); otherwise **Path B** delivers 95% of the nostalgia in a single session with zero legacy JVM friction.

### 1.3 Priority 3: Minecraft Alpha `a1.0.16` (Over-the-Shoulder F5 Era & Alphaver History)

- **Why it is special:** Released in September 2010 (and already present in your MultiMC folder at `instances/a1.0.16`), **Alpha `a1.0.16`** sits in the unique window (`a1.0.11` through `a1.0.16`, before `a1.0.17` re-centered it) where **F5 third-person mode shifted the player ~1 block to the left**, creating Minecraft's original **over-the-shoulder camera**. It also predates Sneak, Compasses, and Fishing Rods, keeps pure pre-Halloween neon-green Alpha generation, and is the historical fork point for the `a1.0.16_02` / *Lilypad* ("Alphaver") branch.
- **2026 Technical Blueprint (Two Complementary Options):**
  - **Option A (Dedicated `AlphaPT-1.0.16` Build):** Your existing `alphapt` (`a1.1.2_01`) already runs on **Ornithe + Ploceus** (Fabric Loom for legacy versions). Because Ornithe's *Calamus* intermediary mappings support `a1.0.16`, porting `alphapt` to a sibling Gradle target `a1.0.16` is straightforward (replacing `LWJGL 2.9.4` in your current `a1.0.16/mmc-pack.json` with Ornithe + LWJGL 3 + Java 21, giving full Vulkan hardware path tracing and Selective Hybrid bots inside authentic `a1.0.16`).
  - **Option B (Universal "Alpha 1.0.16 Shoulder F5" Camera Option Across ALL Packs - Recommended Even If Doing Option A):** Implement a native, configurable over-the-shoulder F5 camera mode directly in our path-tracer/client mod across `moderntekkit-pt`, `tekkitsmp-pt`, `betapt`, `alphapt`, and `classicpt` (detailed in **Section 2.5** below). That way you get the authentic `a1.0.16` over-the-shoulder look (plus modern aiming & smooth transitions) in **every** Minecraft era, including ATM10 v8.8!

### 1.4 Priority 4: Minecraft `26.1.2` (ATM11 / Next-Gen NeoForge) - Watch & Prototype Later

- **2026 Status:** ATM11 is live in early beta on NeoForge `26.1.2` (*AE2*, *Powah*, *Ender IO*, *Theurgy* are porting; *Mekanism* and *Create* are still in transition). Mojang's *Vibrant Visuals* backend refactors are also shifting internal Java rendering classes.
- **Recommendation:** Keep **ATM10 v8.8 (`1.21.1`)** as your primary server and training flagship. Create a minimal `26.1.2` NeoForge bot + path-tracer branch only after *Mekanism*, *Create*, and *Distant Horizons* ship stable `26.1.2` releases.

---

## 2. ADD: High-Impact New Capabilities

### 2.1 Graphics Leap: ReSTIR GI/DI + NVIDIA DLSS 4 Ray Reconstruction (RR)

> [!IMPORTANT]
> Your `betapt` repository ALREADY contains a working foundation for DLSS-RR:
> - `rr_guides.comp` computes world-space normal + linear roughness (`outNormalRough`) and NVIDIA's Ray Tracing Gems Ch. 32 `envBrdfApprox` specular albedo (`outSpecular`).
> - `NvFeatures.java` already implements `Streamline 2.14.16` `libffi` bindings including `FEATURE_DLSS_RR = 1001`, `BUF_ALBEDO = 7`, `BUF_SPECULAR_ALBEDO = 8`, and `BUF_NORMAL_ROUGHNESS = 14`.
> - Local `nvidia/bin` currently ships `sl.dlss.dll` (DLSS Super Resolution) and `sl.reflex.dll`, and only needs **`sl.dlss_d.dll` + `nvngx_dlssd.dll`** from the Streamline SDK to enable DLSS-RR!

#### Implementation Plan: ReSTIR GI/DI + DLSS-RR Pipeline

```mermaid
flowchart LR
    G["1. Primary Ray / G-Buffer Pass<br/>(Albedo, Normal+Rough, Depth, MVec, Emissive)"] --> R1["2. ReSTIR DI/GI Initial RIS<br/>(Emissive Voxels + 1-2 Bounce GI)"]
    R1 --> R2["3. Temporal Reservoir Reuse<br/>(MVec Reproject + Visibility Check + Clamp M<=20)"]
    R2 --> R3["4. Spatial Reservoir Reuse<br/>(5-tap Disk + Jacobian + Pairwise MIS)"]
    R3 --> S["5. Final Shading + Guide Pack<br/>(rr_guides.comp: Diffuse/Spec Albedo, HitDist)"]
    S --> RR{"RTX DLSS-RR<br/>Available?"}
    RR -->|Yes| DLSS["6a. Streamline DLSS-RR<br/>(sl.dlss_d.dll: Denoise + Upscale)"]
    RR -->|No / Fallback| SVGF["6b. Existing SVGF<br/>(Temporal + Atrous Filter)"]
    DLSS --> DH["7. Distant Horizons Composite + Present"]
    SVGF --> DH
```

1. **Stage A: ReSTIR DI for Modded Emissives (`pt_light.glsl` / `vkpath_body.glsl`):**
   - Build a compact GPU emissive-voxel list during `ChunkMesher` upload (every torch, glowstone, lava, Mekanism/Create glowing machine face writes `(ivec3 pos, uint packedColorAndPower)` into an SSBO).
   - Store a compact 32-byte `Reservoir { uint lightId; float W; float wSum; uint M; }` per pixel (double-buffered for ping-pong temporal reuse).
   - Run 1 temporal reuse pass (reprojected via existing `uCamBlock`-relative motion vectors, `M` clamped to `20`) + 1 spatial pass (4-5 neighbors within 16px, normal/depth similarity gate, unbiased pairwise MIS + 1 visibility ray).
   - **Expected Gain:** Near-instant convergence in dark caves, Nether fortresses, and torch-lit modded bases at **1 spp** (5-10x less noise before denoising).
2. **Stage B: DLSS Ray Reconstruction Integration (`Streamline 2.14.16+`):**
   - Drop `sl.dlss_d.dll` + `nvngx_dlssd.dll` alongside `sl.interposer.dll` in `nvidia/bin/`.
   - Port `rr_guides.comp` into `moderntekkit-pt/pathtracer/src/main/resources/assets/moderntekkitpt/shaders/vk/` and add `RESOURCE_SPECULAR_HITDISTANCE` (`R16F`) from the first specular bounce length.
   - Ensure `RESOURCE_MOTIONVECTOR` is `VK_FORMAT_R16G16_SFLOAT` (never 8-bit!) and uses `uCamBlock`-relative deltas to avoid far-coordinate float precision jitter.
   - Gate cleanly behind `PtSettings121.dlssRayReconstruction` with automatic fallback to existing SVGF if the DLLs are absent or fail startup (preserving crash-guard safety and updating `27_pbt_no_dead_bloat_regression` deliberately when re-introducing `NvFeatures`).
3. **Stage C: ReSTIR GI (World-Space Hash Grid for Multi-Bounce):**
   - Add a 3D world-space spatial hash table (`1M` cells, 1-block or 0.5-block voxel quantized around `uCamBlock`) caching indirect radiance reservoirs so multi-bounce indirect light bounces cleanly around corners even across disocclusions.

---

### 2.2 Unified Shared Vulkan Renderer Core (End Cross-Repo Shader Duplication)

- **Problem:** Fixing a rendering bug (water fresnel, torch emissive tint, held light, mob skin UV clamping, Distant Horizons depth composite) currently requires manually patching `moderntekkit-pt`, `tekkitsmp-pt`, `betapt`, `alphapt`, and `classicpt`.
- **Implementation Plan:**
  1. Create a standalone repository **`mc-vk-pathtracer-core`** (pure Java + GLSL/SPIR-V, **zero Minecraft imports**).
  2. Expose a clean version-agnostic interface:
     - `ChunkMeshUpload(sectionKey, packedVoxels, emissiveList)`
     - `EntityMeshUpload(camRelativeAabbs, skinAtlasQuadBuffer)`
     - `FrameUniforms(camBlock, camFrac, viewProj, prevViewProj, sunDir, dimProfile, dhDepthTex)`
  3. Each Minecraft modpack (`1.21.1`, `1.12.2`, `1.7.10`, `b1.7.3`, `a1.1.2_01`, `c0.30`) becomes a thin ~500-line adapter feeding that shared core.
  4. Include the existing **19 formal invariants + headless visual test harness** inside the shared core so one test run protects every Minecraft era.

---

### 2.3 Pure-AI `minecraft-qwen:0.8b` v2 Training Expansion (`6/7 -> 7/7+` Native)

Our live test showed `minecraft-qwen:0.8b` (`3b4345218d95`) hit **`6/7` live** (including aiming `+5d/+8d` to deflect an incoming Ghast fireball!), with only two micro-edge cases:
1. `eat_food` when `hp <= 8` and `goal=survive` (no `"eat"` hint in `NEXT:`).
2. `forward=0, sprint=true` when `TARGETS:` had exact `(+0d)` at `dist > 3.5m` (currently mitigated by the Java sprint-intent guard).

**Implementation Plan (`train_pureai_08b.py` v2):**
- Add **600 new targeted synthetic scenarios** to `train_pureai_08b.py`:
  - `150` **Low-HP Emergency Eat** rows (`hp=2..10/20`, varied `goal` strings, food in hotbar slots `0..8`) -> switch `hotbar=foodSlot`, `use=true`, `forward=-1` if hostile nearby.
  - `150` **Dead-Ahead Long-Range Approach (`+0d` at `4m..12m`)** -> `forward=1, sprint=true, dyaw=0.0`.
  - `150` **Long-Range Ghast / Blaze / Fireball Deflection & Dodge** (`!!fireball@3..15m`, `!!ghast@30..75m`) -> punch-deflect when `dist <= 5m`, strafe + sprint cover when `dist > 5m`.
  - `150` **Boss Kiting (`!!warden@18m`, `!!wither@28m`, `!!naga@20m`)** -> strafe + maintain spacing + attack/bow timing.
- Blend **300 real winning post-restart episodes** from Dedicated Server PC `<ai-root>\\sleep-trainer\replay\episodes-*.jsonl` (`outcome == "win"`, `dist_moved > 0.5`) so the model trains on authentic live ATM10 terrain!
- Retrain on RTX 5070 Ti (~14 min), verify **8/8** eval (adding `eat_food`, `dead_ahead_approach`, `ghast_fireball_deflect`, and `boss_kite`), export `Q4_K_M`, deploy to Dedicated Server PC, and chain `sleep_state.json`.

---

### 2.4 Cross-Pack Voice Chat + Bot Telemetry + Automated Backups & MultiMC Sync

1. **Cross-Pack Voice Bridge:**
   - Port the clean Whisper STT + Rust 3:1 FIR resampler/VAD (`VoiceChatBridge`) pattern to `tekkitsmp-pt` and `betapt`/`alphapt` (with `voiceChat=false` default so it stays zero-overhead until enabled).
2. **`Dedicated Server PC Server Manager` v2 Upgrades (`Dedicated Server PC-server-manager`):**
   - **Live Bot Telemetry Strip:** Poll the latest 5 lines of `<ai-root>\\sleep-trainer\replay\episodes-*.jsonl` via SSH to display `Ada / Steve / Brock` live `(x, y, z)`, current 4B goal, win rate, and average `dist_moved`.
   - **1-Click Ollama Control:** Add `Restart Ollama (Clean VRAM)` button (evicts stale hashes and warms `4B` + `0.8B` at `3072`/`2048`).
   - **1-Click Sleep-Shift Trigger:** Add `Run Sleep-Shift Now` button + live progress tail of `sleep_train_last.log`.
   - **RAM / Port Guard:** Warn or auto-stop conflicting heavy servers (e.g. SPT vs ATM10 vs TekkitSMP) before booting so Dedicated Server PC's `16 GB RAM` never OOMs.
   - **ATM10 Version Watcher:** Check CurseForge/GitHub release feed for ATM10 `8.9+` and display an update badge.
3. **Dedicated Server PC Automated Backups & Log Rotation:**
   - Rotate `<server-root>\\ollama.log` (currently `64 MB` unbounded) in `start-ollama-detached.bat` (keep last 3 logs, max 10 MB).
   - Register a daily Windows Scheduled Task (e.g. `2:45 AM`, right before the `3:00 AM` Sleep-Shift) to zip `<server-root>\\ATM10-PT\world` + `moderntekkit-roster.properties` to `<archive-root>\\World-Backups\` (retaining the last 7 daily zips).
4. **1-Click MultiMC Client Sync Tool:**
   - Add a `sync_multimc.ps1` script (and a button in `Dedicated Server PC Server Manager`) that deploys the latest built bot + pathtracer jars and matching `moderntekkitbots-common.toml` / `classicbots.properties` to all active MultiMC instances in one click.

---

### 2.5 Alpha 1.0.16 Over-the-Shoulder F5 / Third-Person Camera (All Eras + Path Tracer Sync)

Bringing back the iconic **Alpha `a1.0.11` to `a1.0.16` off-center over-the-shoulder F5 camera** (and enhancing it with modern *Shoulder Surfing Reloaded* ergonomics) is a huge visual win for path tracing because you see your player model casting real-time shadows and reflections while keeping an unobstructed view of the crosshair!

#### Camera Modes & User Controls
- **Mode Cycle (`F5` or Video / Path Tracer Options):**
  1. `First Person`
  2. `Alpha 1.0.16 Shoulder` (authentic preset: camera shifted `+0.85` to `+1.0` blocks right so the player stands left of center, `4.0`-block follow distance, optional classic flat-offset feel)
  3. `Modern Shoulder` (configurable `offsetX`, `offsetY`, `distance`, smooth spring damping, dynamic zoom)
  4. `Vanilla Centered Rear` & `Front`
- **Quick Hotkeys (zero keybind conflicts):** Swap shoulder (`Left / Right` flip), nudge zoom in/out, and toggle shoulder mode directly in the Path Tracer Options screen.

#### Exact Implementation & Path-Tracer Invariants
1. **Wall-Collision Pull-In (No Block Clipping):**
   - Cast a 2-stage collision ray from the player's eye position: first laterally along `camRight * offsetX + camUp * offsetY` (with a `0.15`-block margin), then backward along `-camForward * distance`. Pull the camera smoothly to the first hit distance so the shoulder camera never clips inside cave walls or ceilings.
2. **Accurate Crosshair Aiming (Fixes Classic 1.0.16 Parallax Miss):**
   - In vanilla `a1.0.16`, shifting the camera 1 block right without adjusting raycasts caused the crosshair to miss nearby blocks and mobs.
   - Fix: Cast an aim ray from the **offset shoulder camera** straight through screen center (`reach + distance`) to locate the exact world target point `P`, then compute the player interaction ray from `playerEye -> P` (clamped to legal reach). Mining, block placement, bow shots, and melee hits land dead-center on the crosshair.
   - Include a toggle **`Authentic 1.0.16 Parallax` (`false` default)** if you ever want pure historical 2010 behavior.
3. **Vulkan Path Tracer & Held-Light Synchronization (Critical):**
   - Feed the **offset shoulder camera's** exact world coordinates (`uCamBlock` + `uCamFrac`) and `prevViewProj` into `VulkanHardwareTracer` / `VkLive` so SVGF/DLSS-RR motion vectors, reflections, and Distant Horizons depth compositing stay 100% locked with zero swimming or F5 chest glitching (preserving our existing `29_pbt_cam_origin_sync_and_packs` invariant!).
   - Keep **held torch / lantern emissive light** anchored to the **player entity's actual hand coordinates** (NOT the floating camera behind their shoulder!), so your character physically carries the light source through dark caves in third person.
   - Automatically render the local player's full 3D skin mesh into `EntityAndItemCapture121` / `MobMesher` whenever shoulder F5 is active (and hide/fade the player mesh only if wall pull-in pushes the camera closer than `0.85` blocks).
4. **Cross-Era Deployment Strategy:**
   - **Native Implementation (`moderntekkit-pt`, `tekkitsmp-pt`, `betapt`, `alphapt`, `classicpt`):** ~150-200 lines per renderer adapter via a single camera-offset mixin/hook (`Camera.setup` in `1.21.1` NeoForge, `EntityRenderer.orientCamera` in `1.12.2`, `GameRenderer.setupCamera` in `b1.7.3` / `a1.1.2_01` / `a1.0.16`). Native integration is strongly preferred over installing *Shoulder Surfing Reloaded* as an external mod because it works identically on every version from `a1.0.16` to `1.21.1` and guarantees exact `uCamBlock` + held-light sync with our Vulkan path tracer!
   - *(Optional alternative for `1.21.1` ATM10 only: `Shoulder Surfing Reloaded` has an official 1.21.1 NeoForge build if you also want its extra free-look / elytra / archery presets; if bundled, verify our `ModernTekkitPT` reads the post-mixin `Camera.getPosition()` so path-tracer `uCamBlock` follows it automatically.)*

---

### 2.6 Universal Spectate Bots & World Mode (All Eras) + Fixing ATM10 Invisible Bots/Entities

#### A. Root-Cause Diagnosis: Why ATM10 v8.8 Bots & Some Modded Entities Do Not Show Up
Direct code audit of `CompanionManager.java` and `EntityAndItemCapture121.java` identified **three concrete bugs** causing missing bots and entities in ATM10 v8.8:

1. **Bug 1 (Invisible AI Bots): `FakePlayer` Is Never Spawned/Tracked on Clients (`CompanionManager.java` lines 293-315):**
   - `FakePlayerFactory.get(level, profile)` creates a **server-only** `FakePlayer` that is never registered in `ChunkMap` entity tracking and never sends entity spawn/movement packets to real clients.
   - Because `CompanionManager` only sends `ClientboundPlayerInfoUpdatePacket` (TAB list) and `BotPositionsPayload` (JourneyMap markers) plus `END_ROD` spectator particles, **no `RemotePlayer` entity ever exists inside `ClientLevel`**, so neither vanilla rendering nor our path tracer can draw Ada, Steve, or Brock!
   - **Exact Fix:** Add a lightweight per-player bot entity tracker inside `CompanionManager`:
     - Send `ClientboundPlayerInfoUpdatePacket` (already done) **followed by** `ClientboundAddEntityPacket(bot.player, 0, bot.player.blockPosition())`, `ClientboundSetEntityDataPacket` (player outer-skin layer bitmask `0x7F`), and `ClientboundSetEquipmentPacket` (mainhand, offhand, armor) whenever a player logs in, changes dimension, or comes within `128` blocks of a bot.
     - Broadcast `ClientboundTeleportEntityPacket` + `ClientboundRotateHeadPacket` whenever a bot moves/turns (throttled every 2 ticks) and `ClientboundAnimatePacket` on attack/mine swings, plus `ClientboundRemoveEntitiesPacket` when out of range.
     - This keeps `FakePlayer` 100% crash-safe with all 501 mods while making every bot appear as a full 3D player with skin, armor, held tools, nametag, and real-time path-traced shadows!
2. **Bug 2 (Missing Modded Entities in Path Tracing): Quad Budget Exhaustion & Silent `RenderType` Drops (`EntityAndItemCapture121.java` lines 225-320):**
   - `MAX_QUADS = 32768` can saturate in dense ATM10 bases (chests + machines + mobs), silently skipping remaining entities once `quadCount >= MAX_QUADS - 32`.
   - `captureRealEntityQuads` wraps `renderer.render(...)` in `catch (Throwable ignored)`, and `rtInfoCache` returns `RT_SKIP` (`-2`) for custom modded `RenderType` subclasses (such as GeckoLib/AzureLib/Cataclysm/Ice and Fire multi-texture or custom-shader layers), silently making those mobs vanish with zero fallback!
   - Fixed `72m` cull distance also hides distant large entities (Ghasts, Dragons, distant bots in Spectate World mode).
   - **Exact Fix:**
     - Raise `MAX_QUADS` to `65536` and capture **nearby players/bots/living entities BEFORE distant BlockEntities** so chests can never starve mobs out of the quad buffer.
     - Track `int startQuads = quadCount;` around `captureRealEntityQuads(...)`: if a modded `EntityRenderer` throws or emits `0` quads, fall back to a clean **textured/tinted 3D mob fallback box** using `renderer.getTextureLocation(e)` (and log once per `EntityType` for diagnostics) so **no living entity or bot can ever turn invisible**.
     - Scale capture radius dynamically up to `128m` for `Player`, bosses (`bbWidth >= 2.0`), long-range flyers (Ghasts/Dragons), and whenever Spectate Mode is active.
3. **Bug 3 (First-Person Bot POV & Spectator Chunk Sync):**
   - `/bot spectate` currently warps the admin near the bot with `END_ROD` particles, without a smooth **Chase-Cam**, **Bot First-Person POV**, or **Free World Observer** mode.

#### B. Universal "Spectate Bots & World Mode" Design Across ALL Versions

| Era / Repo | Vanilla Spectator? | Spectate Bot Modes | Spectate World (Free-Cam) | Implementation Hook |
|---|:---:|---|---|---|
| **ATM10 v8.8 (`1.21.1`, `moderntekkit-pt`)** | Yes | Chase-Shoulder, 1st-Person POV (`setCamera`), Free-Orbit, Auto-Tour | Native `GameType.SPECTATOR` + speed boost + `/spectate world` & `/spectate return` | Visible `FakePlayer` entity packets + `CompanionManager` + `Camera.setup` |
| **Tekkit SMP (`1.12.2`, `tekkitsmp-pt`)** | Yes | Chase-Shoulder, 1st-Person POV (`setSpectatingEntity`), Free-Orbit, Auto-Tour | Native `GameType.SPECTATOR` + saved Survival return | `BotManager` + `EntityRenderer.orientCamera` |
| **`1.7.10` (Planned Golden Age / GTNH)** | No (added in 1.8) | Virtual Spectator + Bot Follow / POV / Auto-Tour | Noclip flying, invulnerable, mob-ignored, block-interact blocked | Virtual Spectator player state + camera mixin |
| **Beta `1.7.3` (`betapt` / `modpack-repo`)** | No | Bot Follow (Chase-Shoulder / 1st-Person / Auto-Tour) | Detached Free-Cam (`WASD` + `Space/Shift` + wheel speed), player body protected at anchor | `GameRenderer.setupCamera` + `BotEntity` hook + `VkLive` `uCamBlock` sync |
| **Alpha `1.1.2_01` & `a1.0.16` (`alphapt`)** | No | Bot Follow (Chase-Shoulder / 1st-Person / Auto-Tour) | Detached Free-Cam, player body protected at anchor | `GameRenderer.setupCamera` + `BotEntity` hook + `VkLive` `uCamBlock` sync |
| **Classic `0.30` / Indev (`classicpt`)** | No | Bot Follow (Chase-Shoulder / Auto-Tour) | Detached Free-Cam fly-through across the finite island/world | Classic camera hook + `VkLive` sync |

#### C. Unified UX & Controls (Same Across Every Era)
- **Commands & Pause/Bot Menu Buttons:**
  - `/bot spectate <name|next|auto>` (or click a bot in the Bot Menu / `H` radial menu): jumps straight to that bot. `auto` cycles smoothly between bots every `45s` (great for watching bots build, mine, and fight autonomously like a live simulation!).
  - `/spectate world` (or Pause Menu -> **"Spectate World"**): detaches into smooth noclip Free-Cam (mouse wheel adjusts fly speed `0.2x` to `5.0x`, `V` toggles HUD for clean cinematic path-traced shots).
  - `/spectate cam <chase|shoulder|pov|free>`: switches live between Over-the-Shoulder Chase, First-Person Bot POV, and Free-Orbit.
  - `/spectate return` (or `/bot return`): cleanly restores original position, dimension, rotation, and Survival gamemode (also auto-restores safely on disconnect so players are never stranded in Spectator mode!).
- **Live Observer HUD (toggleable):** Minimal top/actionbar readout showing `[Spectating: Ada | HP 20/20 | Goal: mine_osmium | Motor: 0.8b fwd+turnR (+0.50) | Cam: Shoulder | /spectate next | /spectate return]`.
- **Singleplayer & Multiplayer Safety:** Works in Singleplayer for everyone (no OP hassle!) and is OP-gated (or configurable `allowNonOpSpectate`) on dedicated multiplayer servers so Survival fairness is protected.

---

## 3. CHANGE / UPGRADE: Existing Projects Parity & Tuning

### 3.1 Backport Today's ATM10 Bot Fixes Across Every Repo

| Fix / Upgrade | `moderntekkit-pt` | `tekkitsmp-pt` | `alphapt` | `betapt` | `modpack-repo` | `classicpt` |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| Smart variable combat range (`8/16/32/64m` + LOS) | Done | Done | Done | **Todo** | **Todo** | **Todo** |
| Incoming fireball/projectile radar + deflection | Done | Done | Done (radar) | **Todo** | **Todo** | N/A |
| Deep 32-block + 5x5 spiral auto-unbury | Done | **Todo** | **Todo** | **Todo** | **Todo** | **Todo** |
| `keep_alive="30m"` + `num_predict=180` | Done | **Todo** | **Todo** | **Todo** | **Todo** | **Todo** |
| Sprint-intent guard + stuck deadlock breaker | Done | **Todo** | **Todo** | **Todo** | **Todo** | **Todo** |
| Unified `SELF/LOOK/NEXT/HIST/VOXELS/TARGETS/ENTITIES/HOTBAR` | Done | Done | Done | Done | Done | **Todo** |

**Plan:** Execute one single parity sweep touching `tekkitsmp-pt`, `alphapt`, `betapt`, `modpack-repo`, and `classicpt` so every Minecraft era shares the exact same observation format, physics guards, and `minecraft-qwen:0.8b` compatibility.

### 3.2 Optional Client RTX 5070 Ti Offload Mode (`qwen3.5:9b` / `14b`)

- **Current State:** Dedicated Server PC GTX 1060 6GB runs `atm10-qwen:4b` (`0.78s-1.34s` warm) + `minecraft-qwen:0.8b` (`1.31s-1.42s` warm) at `4.2 / 6.1 GB` VRAM. This is already optimal when Dedicated Server PC runs standalone.
- **Upgrade:** When you are actively playing on your RTX 5070 Ti (`16 GB VRAM`), your existing `clientOffloadEnabled` hook in `BotConfig.java` can route Tier-1 strategic planning to a local `qwen3.5:9b` (or fine-tuned `atm10-qwen:9b`) on your RTX PC with automatic 8-second failover back to Dedicated Server PC's `atm10-qwen:4b` the instant you close your PC.
- **Action:** Add a 1-click **"Client RTX Offload ON/OFF"** toggle to `Dedicated Server PC Server Manager` that sets `clientOffloadEnabled` + your local LAN endpoint in `moderntekkitbots-common.toml` or via `/bot offload`.

---

## 4. SAFE NON-DESTRUCTIVE ARCHIVAL & CLEANUP PLAN

> [!CAUTION]
> **Strict Rule:** Nothing is deleted from GitHub or Google Drive. Before pruning ANY local or Dedicated Server PC file, verify its backup status first (or move it into a dated `_staging_cleanup` folder for 7 days before deletion).

### 4.1 Dedicated Server PC `D:\` Audit (~288 GB of Legacy/Duplicate AI Data Identified)

| Path on Dedicated Server PC | Measured Size | Status | Recommended Safe Action |
|---|---:|---|---|
| `<ai-root>\\sleep-trainer` | `9.9 GB` | **ACTIVE** (live Sleep-Shift adapters, replays, `pureai-08b-v8.8`) | **KEEP** |
| `<ai-root>\\.ollama` | `93.0 GB` | **MIXED** (active `4B`+`0.8B` only need `~3.5 GB`; ~`89 GB` stale blobs) | Run `ollama list`, back up any custom Modelfiles, remove only unreferenced/superseded tags (`moderntekkit-qwen:4b`, `minecraft-qwen:4b`, etc.) |
| `<ai-root>\\models` | `125.9 GB` | **AUDIT** (old HF caches / base weights; verify which base model `sleep_train.py` points to!) | Keep ONLY the active `Qwen3.5-0.8B` & `Qwen3.5-4B` HF base checkpoints needed by `sleep_train.py`; archive/remove obsolete checkpoints |
| `<ai-root>\\basalt` | `44.3 GB` | **LEGACY** (old BASALT dataset) | Archive to Google Drive / external `G:\` if wanted, then reclaim from Dedicated Server PC `D:\` |
| `<ai-root>\\ollama-c` | `12.2 GB` | **DUPLICATE** (pre-migration C: Ollama store) | Confirm `OLLAMA_MODELS` points strictly to `<ai-root>\\.ollama`, then reclaim `12.2 GB` |
| `<archive-root>\\models` | `12.3 GB` | **DUPLICATE** (old GGUF copies) | Cross-check hashes against `<external-archive>\\` / Google Drive, then reclaim |
| `<archive-root>\\tekkitbots-before-stuck-fix-*.jar` & loose `.cmd` | `< 10 MB` | **LEGACY** | Group into `<archive-root>\\_legacy_2026_11\` |

### 4.2 Local RTX PC Cleanup Candidates (`` & MultiMC)

- `modpack` (`373.7 MB`): Verify superseded by `modpack-repo` before archiving to `<external-archive>\\`.
- Empty folders: `DLSS` (`0 MB`), `sync` (`0 MB`), `tools` (`0 MB`).
- Legacy prototype: `legacy-aibots-dir` (`3.5 MB`, Nov 2026) -> zip to `<external-archive>\\` or push to a private archive repo if you want history preserved.
- MultiMC launcher clutter: Move unused historical Indev snapshots (`in-20091223` .. `in-20100219`), `_LAUNCHER_TEMP`, `CompanionLab`, and `babric-b1.7.3` into a collapsed MultiMC group (`Archive`) so your active playable instances (including `a1.0.16`) stay front and center without deleting anything.

---

## 5. Phased Execution Roadmap & Priority Matrix

| Phase | Scope | Impact | Effort | Dependencies |
|---|---|---:|---:|---|
| **Phase 1 (Quick Wins, 1 session)** | Backport deep unbury, variable combat ranges, `keep_alive`, `num_predict=180`, & deadlock breaker to `betapt`, `modpack-repo`, `classicpt`, `tekkitsmp-pt`, `alphapt` + retrain `0.8b` v2 (`8/8` native) | Very High | Low | None |
| **Phase 2 (Ops, Visibility, Spectate, Shoulder F5 & Polish, 1-2 sessions)** | Fix **ATM10 v8.8 invisible bots/entities** (`FakePlayer` client spawn/move/equipment packets + `EntityAndItemCapture121` `65k` quad budget, entity-first priority, & fallback renderer), add **Universal Spectate Bots & World Mode** + native **Alpha 1.0.16 Over-the-Shoulder F5 camera** across all eras + upgrade `Dedicated Server PC Server Manager` (live bot telemetry, clean Ollama restart, Sleep-Shift button, RAM/port guard, ATM10 version watcher) + automated daily world backups + `ollama.log` rotation + `sync_multimc.ps1` | Very High | Medium | None |
| **Phase 3 (Storage & Google Drive Backup, 30 min)** | Connect Google Drive plugin for cloud archive of trained GGUFs/adapters + world backups; safely reclaim `~200+ GB` of duplicate/stale caches on Dedicated Server PC `D:\` | High | Low | Google Drive plugin sign-in |
| **Phase 4 (Graphics Leap, 2-3 sessions)** | Port `rr_guides.comp` + `Streamline 2.14.16` DLSS-RR (`sl.dlss_d.dll`) + ReSTIR DI/GI emissive resampling into `moderntekkit-pt` and extract shared `mc-vk-pathtracer-core` | Transformative | High | Streamline SDK `sl.dlss_d.dll` |
| **Phase 5 (New Eras, 2-4 sessions)** | Launch **`Alpha a1.0.16` PT** (Ornithe/Ploceus sibling target with authentic `a1.0.16` shoulder F5), **`1.7.10` Golden Age / GTNH PT** (`lwjgl3ify` Java 21/25 + Angelica + Rust FFM DAG + Vulkan PT), and **`1.2.5` Tekkit Classic PT** (Path B modern remake or Path A JNI sidecar); monitor `26.1.2` ATM11 | High | Medium-High | Phase 4 shared core makes this 3x faster |

---

## 6. Verification Gates for Every Future Upgrade

Every phase above should pass these non-negotiable gates before deployment:
1. **Zero PII Gate:** `git grep` check on all public repos before every push; `GamingPC-Server-Manager` verified `PRIVATE`.
2. **Formal & Property Gate:** `verify_invariants.py` (`19/19+`) and `pbt_suite.py` (`34/34+`) green on `moderntekkit-pt` (and shared core once extracted).
3. **Live Dual-Model VRAM Gate:** `ollama ps` confirms both `4B` and `0.8B` at `100% GPU` on Dedicated Server PC GTX 1060 (`< 5.2 GB` VRAM, `< 65C`, zero HDD reloads).
4. **Live Replay Physics Gate:** Post-restart episodes show `dist_moved > 0`, `Y+0` open air, and positive shaped rewards within 60 seconds of server boot.
5. **Visual Regression Gate:** Headless + foreground path-tracing captures verified across Default, Alpha, and Beta texture packs with Distant Horizons enabled.
