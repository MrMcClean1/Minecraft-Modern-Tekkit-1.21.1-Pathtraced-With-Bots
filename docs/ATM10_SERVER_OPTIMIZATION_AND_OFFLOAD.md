# ATM10 Server Optimization & Client Offloading Guide

This fork of **All the Mods 10 (ATM10 v8.7, Minecraft 1.21.1, NeoForge 21.1.268)** runs the full ~498-mod ATM10 experience on the client while aggressively optimizing and offloading server workloads so a **16 GB DDR3 dedicated server (i7-3820 + GTX 1060 6 GB)** stays smooth without OOM crashes or multi-second GC freezes.

## 4-Layer Offload & Optimization Architecture

### 1. Strict Client-Only Mod Stripping (`tools/optimize_atm10_server.py`)
The client runs all **498** ATM10 mods plus `moderntekkitpt-1.0.0.jar` (Vulkan Hardware-RT + SER) and Alpha/Beta nostalgia texture packs.
The dedicated server starts from ATM10 v8.7 `ServerFiles-8.7.zip` (468 jars) and automatically quarantines **9 additional client-only jars** (`BridgingMod`, `Controlling`, `ImmediatelyFast`, `IrisSearch`, `MouseTweaks`, `Searchables`, `ToastControl`, `better-advanced-tooltips`, `melody`) into `mods-client-offloaded/`, leaving **459** lean server jars + `moderntekkitbots-1.0.0.jar` + `rust_core.dll`.

### 2. Hybrid Client-Assisted Bot LLM Offload (`/bot offload`)
Running a 4B LLM on the same 16 GB DDR3 machine as a 459-mod JVM can push total system RAM close to 15-16 GB during chunk generation.
`OllamaAgent` now supports **2-tier client offload**:
1. On your RTX client gaming PC, run Ollama bound to LAN (`OLLAMA_HOST=0.0.0.0:11434`) with `ollama create atm10-qwen:4b -f tools/Modelfile.atm10-qwen4b`.
2. On the server (live, no restart required), run:
   ```text
   /bot offload http://<CLIENT_PC_IP>:11434 atm10-qwen:4b
   ```
   Or set `clientOffloadEnabled = true` and `clientOffloadUrl = "http://<CLIENT_PC_IP>:11434"` in `config/moderntekkitbots-common.toml`.
3. **Automatic Failover:** While your RTX client PC is online, 100% of bot LLM inference runs on the client GPU (0 MB RAM/VRAM used on the server). If the client PC goes offline, the server transparently falls back to local Ollama (`127.0.0.1:11434`) and then to the deterministic Rust FFM planner.

### 3. Native Rust FFM Off-Heap Engine (`rust_core.dll`)
All heavy bot math runs outside the JVM heap via Java 21 FFM (`java.lang.foreign`):
- **50,000+ ATM10 Recipe DAG (`bot-planner`):** Solves deep multi-mod crafting trees (Mekanism, AE2, Create, Modern Industrialization, Allthemodium, ATM Star) in sub-millisecond time with zero Java GC churn.
- **3D A* Navigation (`bot-nav`) & Episodic Spatial Memory (`bot-memory`):** Runs natively on Rust structs, keeping JVM pause times flat.

### 4. Java 21 Generational ZGC + Low-RAM ATM10 Tuning (`pack/server-optimized/`)
- **Generational ZGC (`user_jvm_args_zgc.txt`):** `-Xms6G -Xmx9G -XX:+UseZGC -XX:+ZGenerational -XX:SoftMaxHeapSize=7G` keeps GC pauses under ~2 ms while holding steady-state heap around 7 GB on a 16 GB system. (A tuned `-Xms6G -Xmx8G` G1GC fallback is also included in `user_jvm_args_g1gc.txt`.)
- **ModernFix Low-RAM Flags (`config/modernfix-mixins.properties`):** Enables `dynamic_resources`, `compact_bit_storage`, `release_protochunks`, `worldgen_allocation`, `deduplicate_location`, and `deduplicate_climate_parameters`.
- **AllTheLeaks (`config/alltheleaks.json`):** `ingredientDedupe=true` and `skipTickingUnloadedFluxNetworks=true`.
- **`server.properties`:** `view-distance=7`, `simulation-distance=5`, `entity-broadcast-range-percentage=75`, `network-compression-threshold=256`, `sync-chunk-writes=false`, `max-tick-time=180000`.
- **Pre-Generation Recommendation:** Drop `Chunky` (NeoForge 1.21.1) into `mods/` temporarily and pre-generate a 2,500-block radius before players fly with jetpacks to prevent live worldgen RAM spikes.

## Quick Deploy Command
```powershell
.\pack\install-pack.ps1 -ServerDir "C:\MinecraftServer\ATM10-PT" -GcProfile zgc -ClientOffloadUrl "http://<CLIENT_PC_IP>:11434"
```
